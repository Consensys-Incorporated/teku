/*
 * Copyright (c) 2026 Consensys Incorporated. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package tech.pegasys.teku.xmss;

import static com.google.common.base.Preconditions.checkArgument;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.ethereum.ethxmssvrf.EthXmssVrfException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * A leanXMSS key loaded into the native library, ready to sign. A key is one tree over the leaves
 * it was built for, and building hashes every one of them, so keep one open per key and close it
 * when done.
 *
 * <p>A key built for a range of leaves signs only inside it, and its public key is not that of the
 * same seed over another range. The range is the leaves 0 to 2^n - 1, for some n up to 32.
 *
 * <p>The tree holds no secret. {@link #cacheToBytes()} saves it, and a key loaded from it hashes no
 * leaf.
 *
 * <p>It signs at whatever leaf of its range it is given. Two different messages signed at one leaf
 * let anyone forge there, so the caller must record a leaf as used before publishing its signature.
 *
 * <p>Safe to share between threads. A signature needs the bottom tree its leaf is in, which the
 * native library keeps for the two used last: the first signature in another one builds it, hashing
 * its {@value #CACHE_BOTTOM_TREE_LEAVES} leaves.
 */
public final class XmssSigningKey implements AutoCloseable {

  /** The level of the tree whose nodes the {@link #cacheToBytes() cache} holds. Leaves are 0. */
  public static final int CACHE_LEVEL = 13;

  // The layout of eth-xmss-vrf's cache, which cacheSize follows
  private static final int CACHE_HEADER_SIZE = 2 * XmssConstants.LEAF_INDEX_SIZE;
  private static final int CACHE_ROOT_SIZE = 20;
  static final int CACHE_BOTTOM_TREE_LEAVES = 1 << CACHE_LEVEL;

  private final org.ethereum.ethxmssvrf.XmssSecretKey key;
  private final XmssPublicKey publicKey;
  private final UInt64 firstLeafIndex;
  private final UInt64 lastLeafIndex;

  XmssSigningKey(
      final XmssSecretKey secretKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    this(
        org.ethereum.ethxmssvrf.XmssSecretKey.fromSeed(
            secretKey.toBytes().toArray(), leafCountExponent(firstLeafIndex, lastLeafIndex)));
  }

  private XmssSigningKey(final org.ethereum.ethxmssvrf.XmssSecretKey key) {
    this.key = key;
    this.publicKey = XmssPublicKey.fromBytes(Bytes.wrap(key.publicKey()));
    this.firstLeafIndex = UInt64.valueOf(key.firstLeafIndex());
    this.lastLeafIndex = UInt64.valueOf(key.lastLeafIndex());
  }

  // Empty if the cache is malformed, or isn't of this seed and public key
  static Optional<XmssSigningKey> fromCache(
      final XmssSecretKey secretKey, final XmssPublicKey publicKey, final Bytes cache) {
    try {
      return Optional.of(
          new XmssSigningKey(
              org.ethereum.ethxmssvrf.XmssSecretKey.fromCacheBytes(
                  secretKey.toBytes().toArray(),
                  publicKey.toBytes().toArray(),
                  cache.toArrayUnsafe())));
    } catch (final EthXmssVrfException e) {
      return Optional.empty();
    }
  }

  public XmssPublicKey getPublicKey() {
    return publicKey;
  }

  /** The first leaf this key can sign at. */
  public UInt64 getFirstLeafIndex() {
    return firstLeafIndex;
  }

  /** The last leaf this key can sign at. */
  public UInt64 getLastLeafIndex() {
    return lastLeafIndex;
  }

  /**
   * The size of the {@link #cacheToBytes() cache} of a key over the leaves {@code firstLeafIndex}
   * to {@code lastLeafIndex}: the two leaves, each a little-endian uint32, then the root of each
   * bottom tree of {@value #CACHE_BOTTOM_TREE_LEAVES} leaves, or of the only one if the range is
   * smaller. A file of caches of one range, such as a devnet's, holds them at multiples of this
   * size.
   */
  public static int cacheSize(final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    final long leaves = 1L << leafCountExponent(firstLeafIndex, lastLeafIndex);
    final long bottomTrees = Math.max(1, leaves / CACHE_BOTTOM_TREE_LEAVES);
    return Math.toIntExact(CACHE_HEADER_SIZE + bottomTrees * CACHE_ROOT_SIZE);
  }

  /** The key's tree, to load it from later. */
  public Bytes cacheToBytes() {
    return Bytes.wrap(key.cacheToBytes());
  }

  /** Signs the 40-byte {@code message} at {@code leafIndex}, which must be in the key's range. */
  public XmssSignature sign(final UInt64 leafIndex, final Bytes message) {
    Xmss.checkMessage(message);
    checkArgument(
        leafIndex.isGreaterThanOrEqualTo(firstLeafIndex)
            && leafIndex.isLessThanOrEqualTo(lastLeafIndex),
        "XMSS leaf index %s is outside the key's leaves %s to %s",
        leafIndex,
        firstLeafIndex,
        lastLeafIndex);
    return XmssSignature.fromBytes(Bytes.wrap(key.sign(message.toArray(), leafIndex.longValue())));
  }

  @Override
  public void close() {
    key.close();
  }

  /** The n of a key over the leaves 0 to 2^n - 1, the only ones leanXMSS builds a key over. */
  static int leafCountExponent(final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    checkArgument(
        lastLeafIndex.isLessThanOrEqualTo(XmssConstants.MAX_LEAF_INDEX),
        "XMSS leaf index %s is above %s",
        lastLeafIndex,
        XmssConstants.MAX_LEAF_INDEX);
    final long leaves = lastLeafIndex.longValue() + 1;
    checkArgument(
        firstLeafIndex.isZero() && Long.bitCount(leaves) == 1,
        "A leanXMSS key is built over the leaves 0 to 2^n - 1, such as 0:1048575, not over %s:%s",
        firstLeafIndex,
        lastLeafIndex);
    return Long.numberOfTrailingZeros(leaves);
  }
}
