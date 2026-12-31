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
import static java.nio.charset.StandardCharsets.US_ASCII;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.ethereum.ethxmssvrf.EthXmssVrf;
import org.ethereum.ethxmssvrf.EthXmssVrfException;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/** leanXMSS signing and verification, through the eth-xmss-vrf bindings. */
public final class Xmss {

  // The input of a key's SHAKE256 is "leanXMSS", four zero bytes, its first and last leaves, the
  // address of type KEYS, then the seed
  private static final Bytes KEYS_DOMAIN =
      Bytes.concatenate(Bytes.wrap("leanXMSS".getBytes(US_ASCII)), Bytes.wrap(new byte[4]));
  private static final Bytes KEYS_ADDRESS =
      Bytes.fromHexString("0x" + "00".repeat(9) + "09" + "00".repeat(12));

  private Xmss() {}

  /**
   * Builds {@code secretKey} over the leaves {@code firstLeafIndex} to {@code lastLeafIndex}, both
   * included, for signing there. They must be the leaves 0 to 2^n - 1 for some n ({@link
   * #checkLeafRange}). Building hashes every leaf, on every core, and the public key depends on the
   * range. The caller must close the returned key.
   */
  public static XmssSigningKey loadSigningKey(
      final XmssSecretKey secretKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    return new XmssSigningKey(secretKey, firstLeafIndex, lastLeafIndex);
  }

  /**
   * Loads {@code secretKey} from a cache of its tree ({@link XmssSigningKey#cacheToBytes()}),
   * hashing no leaf. Empty unless the cache is of this key and leads to {@code publicKey}, which
   * must come from a trusted source: the cache proves no more than that it fits that public key.
   */
  public static Optional<XmssSigningKey> loadSigningKey(
      final XmssSecretKey secretKey, final XmssPublicKey publicKey, final Bytes cache) {
    return XmssSigningKey.fromCache(secretKey, publicKey, cache);
  }

  /** Derives the public key of {@code secretKey} over a range of leaves, by building the key. */
  public static XmssPublicKey derivePublicKey(
      final XmssSecretKey secretKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    try (XmssSigningKey signingKey = loadSigningKey(secretKey, firstLeafIndex, lastLeafIndex)) {
      return signingKey.getPublicKey();
    }
  }

  /**
   * Derives the public parameter of {@code secretKey} over a range of leaves, without building the
   * key: the first {@value XmssConstants#PUBLIC_PARAMETER_SIZE} bytes of its public key.
   */
  public static Bytes derivePublicParameter(
      final XmssSecretKey secretKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    checkLeafRange(firstLeafIndex, lastLeafIndex);
    return Hash.shake256(
        Bytes.concatenate(
            KEYS_DOMAIN,
            Bytes.ofUnsignedInt(firstLeafIndex.longValue()),
            Bytes.ofUnsignedInt(lastLeafIndex.longValue()),
            KEYS_ADDRESS,
            secretKey.toBytes()),
        XmssConstants.PUBLIC_PARAMETER_SIZE);
  }

  /**
   * The spec's xmss_verify: {@code signature} verifies at the leaf it carries, whichever it is.
   * {@code message} is the 40 bytes the spec signs, never a 32-byte root.
   */
  public static boolean verify(
      final XmssPublicKey publicKey, final Bytes message, final XmssSignature signature) {
    checkMessage(message);
    try {
      return EthXmssVrf.xmssVerify(
          publicKey.toBytes().toArrayUnsafe(),
          message.toArrayUnsafe(),
          signature.toBytes().toArrayUnsafe());
    } catch (final EthXmssVrfException e) {
      return false;
    }
  }

  /**
   * Checks that a key can be built over the leaves {@code firstLeafIndex} to {@code lastLeafIndex}:
   * leanXMSS only has keys over their first 2^n leaves.
   *
   * @throws IllegalArgumentException if it can't
   */
  public static void checkLeafRange(final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    XmssSigningKey.leafCountExponent(firstLeafIndex, lastLeafIndex);
  }

  static void checkMessage(final Bytes message) {
    checkArgument(
        message.size() == XmssConstants.MESSAGE_SIZE,
        "Expected %s bytes for an XMSS message but got %s",
        XmssConstants.MESSAGE_SIZE,
        message.size());
  }
}
