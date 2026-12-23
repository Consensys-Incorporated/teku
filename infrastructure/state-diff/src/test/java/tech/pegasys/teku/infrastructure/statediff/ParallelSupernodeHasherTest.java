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

package tech.pegasys.teku.infrastructure.statediff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.SCHEMA;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Semaphore;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.crypto.Sha256;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;

class ParallelSupernodeHasherTest {

  private final Random random = new Random(11);
  private final Map<Bytes32, Bytes> supernodeStore = new HashMap<>();
  private final TreeDiffer differ =
      new TreeDiffer(SCHEMA, SyntheticState.DELTA_FIELDS, IntSet.of());
  private final TreeDiffApplier applier = new TreeDiffApplier(SCHEMA);

  /** One chunk, a few, and more chunks than there are supernodes. */
  @ParameterizedTest
  @ValueSource(ints = {1, 3, 100})
  void hashesTheSupernodesFromTheThresholdUp(final int chunks) {
    final Rebuilt rebuilt = rebuild(10);

    new ParallelSupernodeHasher(10, chunks).hash(rebuilt.supernodes());

    assertThat(digestsLeftToHash(rebuilt.supernodes())).isZero();
    assertThat(rebuilt.tree().hashTreeRoot()).isEqualTo(rebuilt.target().hashTreeRoot());
  }

  @Test
  void leavesFewerSupernodesThanTheThresholdAsTheyAre() {
    final Rebuilt rebuilt = rebuild(10);

    new ParallelSupernodeHasher(11, 3).hash(rebuilt.supernodes());

    assertThat(digestsLeftToHash(rebuilt.supernodes())).isPositive();
  }

  @Test
  void leavesTheSupernodesAsTheyAreWhileAnotherCallIsHashing() {
    final Rebuilt rebuilt = rebuild(10);
    final Semaphore heldPermit = new Semaphore(0);

    new ParallelSupernodeHasher(1, 3, heldPermit).hash(rebuilt.supernodes());

    assertThat(digestsLeftToHash(rebuilt.supernodes())).isPositive();
    assertThat(heldPermit.availablePermits()).isZero();
  }

  @Test
  void hashesAgainOnceACallHasReturned() {
    final ParallelSupernodeHasher hasher = new ParallelSupernodeHasher(1, 3);
    final Rebuilt first = rebuild(4);
    final Rebuilt second = rebuild(4);

    hasher.hash(first.supernodes());
    hasher.hash(second.supernodes());

    assertThat(digestsLeftToHash(first.supernodes())).isZero();
    assertThat(digestsLeftToHash(second.supernodes())).isZero();
  }

  @Test
  void hasherOnHalfTheCommonPoolHashesFromTheDefaultThreshold() {
    final ParallelSupernodeHasher hasher = ParallelSupernodeHasher.createOnHalfTheCommonPool();
    final Rebuilt many = rebuild(ParallelSupernodeHasher.DEFAULT_THRESHOLD);
    final Rebuilt fewer = rebuild(ParallelSupernodeHasher.DEFAULT_THRESHOLD - 1);

    hasher.hash(many.supernodes());
    hasher.hash(fewer.supernodes());

    assertThat(digestsLeftToHash(many.supernodes())).isZero();
    assertThat(digestsLeftToHash(fewer.supernodes())).isPositive();
    assertThat(many.tree().hashTreeRoot()).isEqualTo(many.target().hashTreeRoot());
  }

  @Test
  void rejectsAThresholdOrChunksBelowOne() {
    assertThatThrownBy(() -> new ParallelSupernodeHasher(0, 2))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ParallelSupernodeHasher(64, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** A state rebuilt from its snapshot, and the supernodes the chain built for it. */
  private record Rebuilt(TreeNode tree, TreeNode target, Collection<SszSuperNode> supernodes) {}

  /** Rebuilds a state of {@code supernodeCount} supernodes, the last partly filled. */
  private Rebuilt rebuild(final int supernodeCount) {
    final TreeNode target =
        SyntheticState.create(random, supernodeCount * (1 << SyntheticState.SUPERNODE_DEPTH) - 100);
    final TreeDiff diff =
        TreeDiffCodec.deserialize(
            TestTreeDiffs.serialize(
                differ.diff(SCHEMA.getDefaultTree(), target, supernodeStore::putIfAbsent)));
    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), TestTreeDiffs.source(supernodeStore));
    chain.apply(diff);
    final TreeNode tree = chain.finish();
    assertThat(chain.rebuiltSupernodes()).hasSize(supernodeCount);
    return new Rebuilt(tree, target, chain.rebuiltSupernodes());
  }

  /**
   * The digests it takes to get the roots of {@code supernodes}: none when every one has its root
   * already. Asked before any root of the tree they are in is.
   */
  private static int digestsLeftToHash(final Collection<SszSuperNode> supernodes) {
    final Sha256 sha256 = spy(Hash.getSha256Instance());
    supernodes.forEach(node -> node.hashTreeRoot(sha256));
    return mockingDetails(sha256).getInvocations().size();
  }
}
