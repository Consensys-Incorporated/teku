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
import static com.google.common.base.Preconditions.checkState;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.ethereum.ethxmssvrf.EthXmssVrfException;
import org.ethereum.ethxmssvrf.VrfSecretKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * A validator's VRF tree, which the spec derives from a secret seed: a Merkle tree hashed with
 * SHAKE256, with a leaf for each slot committing to the seed's secret for that slot. Its root is
 * the validator's VRF root, and its proof for a slot is the validator's RANDAO reveal there.
 *
 * <p>Deriving a full tree hashes every one of its 2^32 slots, which takes minutes. Its cache holds
 * no secret and loads in milliseconds. Close the tree when done.
 */
public final class VrfTree implements AutoCloseable {

  private static final long LAST_SLOT = (1L << Vrf.TREE_DEPTH) - 1;

  private final VrfSecretKey key;
  private final Bytes root;

  private VrfTree(final VrfSecretKey key) {
    this.key = key;
    this.root = Bytes.wrap(key.publicKey());
  }

  /**
   * The tree of the spec's compute_vrf_root. Anyone who learns {@code seed} can make its proofs.
   */
  public static VrfTree derive(final Bytes32 seed) {
    return derive(seed, 0, LAST_SLOT);
  }

  /**
   * A tree with leaves for the slots {@code firstSlot} to {@code lastSlot} only, which proves only
   * those slots. Its root is not compute_vrf_root's, so only a network whose genesis registers that
   * root can use it.
   */
  public static VrfTree derive(final Bytes32 seed, final long firstSlot, final long lastSlot) {
    checkArgument(
        0 <= firstSlot && firstSlot <= lastSlot, "VRF slots %s to %s", firstSlot, lastSlot);
    return new VrfTree(VrfSecretKey.fromSeed(seed.toArray(), firstSlot, lastSlot));
  }

  /**
   * Loads a tree from its cache ({@link #cacheToBytes()}), hashing no slot. Empty unless the cache
   * is of this seed and leads to {@code root}.
   */
  public static Optional<VrfTree> fromCache(
      final Bytes32 seed, final Bytes root, final Bytes cache) {
    if (root.size() != Vrf.NODE_SIZE) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          new VrfTree(
              VrfSecretKey.fromCacheBytes(seed.toArray(), root.toArray(), cache.toArrayUnsafe())));
    } catch (final EthXmssVrfException e) {
      return Optional.empty();
    }
  }

  /** The spec's VRF root of this tree, 40 bytes. */
  public Bytes getRoot() {
    return root;
  }

  /** The spec's compute_vrf_proof: the secret for {@code slot}, then its leaf's Merkle branch. */
  public List<Bytes> computeProof(final UInt64 slot) {
    final Bytes proof;
    try {
      proof = Bytes.wrap(key.prove(slot.longValue()));
    } catch (final EthXmssVrfException e) {
      throw new IllegalArgumentException(
          "No VRF proof for slot " + slot + ": " + e.getMessage(), e);
    }
    checkState(
        proof.size() == Vrf.PROOF_LENGTH * Vrf.NODE_SIZE,
        "Expected a VRF proof of %s bytes but got %s",
        Vrf.PROOF_LENGTH * Vrf.NODE_SIZE,
        proof.size());
    return IntStream.range(0, Vrf.PROOF_LENGTH)
        .mapToObj(i -> proof.slice(i * Vrf.NODE_SIZE, Vrf.NODE_SIZE))
        .toList();
  }

  /** The tree's cache, to load it from later. */
  public Bytes cacheToBytes() {
    return Bytes.wrap(key.cacheToBytes());
  }

  @Override
  public void close() {
    key.close();
  }
}
