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

package tech.pegasys.teku.spec.util.pq;

import static tech.pegasys.teku.spec.constants.PqConstants.VRF_LEAF_DOMAIN;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_TREE_DEPTH;

import com.google.common.base.Suppliers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.logic.common.helpers.MathHelpers;
import tech.pegasys.teku.xmss.Vrf;

/**
 * The spec's placeholder VRF trees (helpers/keys.py of consensus-specs {@code pq-orbit}): every
 * validator's tree shares a subtree that commits to secrets for the first 2^16 slots, and has its
 * own siblings above it, so it has its own root. A full tree takes billions of hashes.
 */
public final class PqTestVrfTrees {
  public static final int SUBTREE_DEPTH = 16;
  private static final int NODE_SIZE = Vrf.NODE_SIZE;
  private static final Bytes SECRET_DOMAIN = ascii("vrf secret");
  private static final Bytes NODE_DOMAIN = ascii("vrf node");

  private static final Supplier<List<List<Bytes>>> SUBTREE_LEVELS =
      Suppliers.memoize(PqTestVrfTrees::computeSubtreeLevels);

  private PqTestVrfTrees() {}

  /** get_vrf_secret: the secret for {@code slot} of every placeholder tree. */
  public static Bytes getSecret(final long slot) {
    return hash(Bytes.concatenate(SECRET_DOMAIN, MathHelpers.uint64ToBytes(slot)));
  }

  /** get_vrf_root: the VRF root of the validator at {@code index}. */
  public static Bytes getRoot(final int index) {
    Bytes node = SUBTREE_LEVELS.get().getLast().getFirst();
    for (final Bytes sibling : getUpperBranch(index)) {
      node = hash(Bytes.concatenate(node, sibling));
    }
    return node;
  }

  /** get_vrf_proof: the proof of the validator at {@code index} for {@code slot}. */
  public static List<Bytes> getProof(final int index, final UInt64 slot) {
    if (slot.isGreaterThanOrEqualTo(1L << SUBTREE_DEPTH)) {
      throw new IllegalArgumentException("Placeholder VRF trees cover slots below 2^16: " + slot);
    }
    final int position = slot.intValue();
    final List<List<Bytes>> levels = SUBTREE_LEVELS.get();
    final List<Bytes> proof = new ArrayList<>(VRF_TREE_DEPTH + 1);
    proof.add(getSecret(position));
    for (int height = 0; height < SUBTREE_DEPTH; height++) {
      proof.add(levels.get(height).get((position >> height) ^ 1));
    }
    proof.addAll(getUpperBranch(index));
    return proof;
  }

  private static List<Bytes> getUpperBranch(final int index) {
    final List<Bytes> branch = new ArrayList<>(VRF_TREE_DEPTH - SUBTREE_DEPTH);
    for (int height = SUBTREE_DEPTH; height < VRF_TREE_DEPTH; height++) {
      branch.add(
          hash(
              Bytes.concatenate(
                  NODE_DOMAIN,
                  MathHelpers.uint64ToBytes(index),
                  MathHelpers.uint64ToBytes(height))));
    }
    return branch;
  }

  private static List<List<Bytes>> computeSubtreeLevels() {
    final List<List<Bytes>> levels = new ArrayList<>(SUBTREE_DEPTH + 1);
    final List<Bytes> leaves = new ArrayList<>(1 << SUBTREE_DEPTH);
    for (long slot = 0; slot < 1L << SUBTREE_DEPTH; slot++) {
      leaves.add(
          hash(
              Bytes.concatenate(
                  VRF_LEAF_DOMAIN, getSecret(slot), MathHelpers.uint64ToBytes(slot))));
    }
    levels.add(leaves);
    while (levels.getLast().size() > 1) {
      final List<Bytes> level = levels.getLast();
      final List<Bytes> parents = new ArrayList<>(level.size() / 2);
      for (int i = 0; i < level.size(); i += 2) {
        parents.add(hash(Bytes.concatenate(level.get(i), level.get(i + 1))));
      }
      levels.add(parents);
    }
    return levels;
  }

  private static Bytes hash(final Bytes data) {
    return Hash.shake256(data, NODE_SIZE);
  }

  private static Bytes ascii(final String text) {
    return Bytes.wrap(text.getBytes(StandardCharsets.US_ASCII));
  }
}
