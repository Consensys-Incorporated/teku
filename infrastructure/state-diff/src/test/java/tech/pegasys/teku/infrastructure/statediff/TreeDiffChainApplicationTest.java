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
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.BALANCES;
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.PREV;
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.SCHEMA;
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.VALIDATOR_EFFECTIVE_BALANCE;
import static tech.pegasys.teku.infrastructure.statediff.SyntheticState.fieldGIndex;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.crypto.Sha256;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.DeltaEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;

class TreeDiffChainApplicationTest {

  private static final int VALIDATOR_COUNT = 300;
  private static final int LINKS = 10;

  private final Random random = new Random(5);
  private final Map<Bytes32, Bytes> supernodeStore = new HashMap<>();
  private final TreeDiffer differ =
      new TreeDiffer(SCHEMA, SyntheticState.DELTA_FIELDS, IntSet.of());
  private final SupernodeSource source = TestTreeDiffs.source(supernodeStore);
  private final TreeDiffApplier applier = new TreeDiffApplier(SCHEMA);

  @Test
  void foldedChainEqualsPerLinkApplicationAndBuildsEachListOnce() {
    final List<TreeNode> states = new ArrayList<>();
    TreeNode state = SyntheticState.create(random, VALIDATOR_COUNT);
    for (int link = 0; link < LINKS; link++) {
      states.add(state);
      state = evolve(state, link);
    }
    final List<TreeDiff> diffs = chainDiffs(states);

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    diffs.forEach(chain::apply);
    final TreeNode folded = chain.finish();

    final TreeNode perLink = applyPerLink(diffs);
    assertThat(perLink.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
    assertThat(folded.hashTreeRoot()).isEqualTo(perLink.hashTreeRoot());
    assertThat(SyntheticState.serialize(folded)).isEqualTo(SyntheticState.serialize(perLink));
    assertThat(chain.listBuilds()).isEqualTo(1);
    assertThat(diffs).allSatisfy(diff -> assertThat(diff.deltas()).hasSize(1));
    // Patches apply link by link, against the tree of the previous link
    assertThat(diffs).anySatisfy(diff -> assertThat(diff.patches()).isNotEmpty());
  }

  @Test
  void foldedChainFromALiveBaseTreeSeedsDeltaFieldsFromTheBase() {
    final List<TreeNode> states = new ArrayList<>();
    TreeNode state = SyntheticState.create(random, VALIDATOR_COUNT);
    for (int link = 0; link < LINKS; link++) {
      states.add(state);
      state = evolve(state, link);
    }
    final List<TreeDiff> diffs = chainDiffs(states);
    final int baseIndex = LINKS / 2;

    // The base is the state tree the diffs were taken against, not one rebuilt from diffs
    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(states.get(baseIndex), source);
    diffs.subList(baseIndex + 1, LINKS).forEach(chain::apply);
    final TreeNode folded = chain.finish();

    assertThat(folded.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
    assertThat(SyntheticState.serialize(folded))
        .isEqualTo(SyntheticState.serialize(states.getLast()));
    assertThat(chain.listBuilds()).isEqualTo(1);
  }

  @Test
  void rejectsDiffAddressingDeltaField() {
    final TreeNode s0 = SyntheticState.create(random, VALIDATOR_COUNT);
    final TreeNode s1 = SyntheticState.setBalance(s0, 3, 1234);
    final TreeNode s2 = SyntheticState.setBalance(s1, 4, 5678);
    final List<TreeDiff> diffs = chainDiffs(List.of(s0, s1));
    // Copies the balances of s1 into another field: a fold would still see those of s0
    final TreeDiff copyFromPending =
        new TreeDiff(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(new CopiedEntry(fieldGIndex(PREV), fieldGIndex(BALANCES))),
            List.of());
    // Writes a leaf below the balances it also carries deltas for
    final TreeDiff leafInOwnDeltaField =
        new TreeDiff(
            List.of(new LeafEntry(fieldGIndex(BALANCES) * 2, Bytes.wrap(new byte[32]))),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            diff(s1, s2).deltas());

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    diffs.forEach(chain::apply);
    assertThatThrownBy(() -> chain.apply(copyFromPending))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("delta field");
    assertThatThrownBy(
            () -> applier.startChain(SCHEMA.getDefaultTree(), source).apply(leafInOwnDeltaField))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("delta field");
  }

  @Test
  void chainAppliesWhenAFieldBecomesADeltaField() {
    final TreeDiffer undeclared = new TreeDiffer(SCHEMA, IntSet.of(), IntSet.of());
    final TreeNode s0 = SyntheticState.create(random, VALIDATOR_COUNT);
    final TreeNode s1 = SyntheticState.setBalance(s0, 3, 1234);
    final TreeNode s2 = SyntheticState.setBalance(s1, 4, 5678);
    final TreeDiff snapshot = undeclared.diff(SCHEMA.getDefaultTree(), s0, supernodeStore::put);
    final TreeDiff asLeaves = undeclared.diff(s0, s1, supernodeStore::put);
    final TreeDiff asDeltas = diff(s1, s2);
    assertThat(snapshot.deltas()).isEmpty();
    assertThat(asLeaves.deltas()).isEmpty();
    assertThat(asDeltas.deltas()).hasSize(1);

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    List.of(snapshot, asLeaves, asDeltas).forEach(chain::apply);
    final TreeNode applied = chain.finish();

    assertThat(applied.hashTreeRoot()).isEqualTo(s2.hashTreeRoot());
    assertThat(SyntheticState.serialize(applied)).isEqualTo(SyntheticState.serialize(s2));
  }

  @Test
  void chainIsRejectedWhenADeltaFieldStopsBeingOne() {
    final TreeDiffer undeclared = new TreeDiffer(SCHEMA, IntSet.of(), IntSet.of());
    final TreeNode s0 = SyntheticState.create(random, VALIDATOR_COUNT);
    final TreeNode s1 = SyntheticState.setBalance(s0, 3, 1234);
    final List<TreeDiff> asDeltas = chainDiffs(List.of(s0));
    final TreeDiff asLeaves = undeclared.diff(s0, s1, supernodeStore::put);
    assertThat(asLeaves.deltas()).isEmpty();
    assertThat(asLeaves.leaves()).isNotEmpty();

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    asDeltas.forEach(chain::apply);

    // The leaves are those of the balances, which the chain still holds as pending deltas
    assertThatThrownBy(() -> chain.apply(asLeaves))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("delta field");
    // On its own, as a chain of one, the same diff applies
    final TreeNode applied = TestTreeDiffs.apply(applier, s0, asLeaves, source);
    assertThat(applied.hashTreeRoot()).isEqualTo(s1.hashTreeRoot());
  }

  @Test
  void rejectsDuplicateDeltaField() {
    final TreeNode s0 = SyntheticState.create(random, VALIDATOR_COUNT);
    final DeltaEntry delta = diff(SCHEMA.getDefaultTree(), s0).deltas().getFirst();
    final TreeDiff duplicate = TestTreeDiffs.onlyDeltas(delta, delta);

    assertThatThrownBy(() -> applier.startChain(SCHEMA.getDefaultTree(), source).apply(duplicate))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void finishHashesTheSupernodesOfAChainThatRebuildsMany() {
    final List<TreeNode> states = statesRebuildingManySupernodes();
    final List<TreeDiff> diffs = chainDiffs(states);
    assertThat(diffs.get(0).supernodes())
        .hasSizeGreaterThan(TreeDiffApplier.PARALLEL_HASH_THRESHOLD);
    assertThat(diffs.get(1).supernodes().size() + diffs.get(1).patches().size()).isEqualTo(2);

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    diffs.forEach(chain::apply);
    final TreeNode folded = chain.finish();

    // Asked before any root of the result is: the supernodes in the result have their roots, the
    // two the second diff rebuilt included
    assertThat(digestsLeftToHashSupernodes(folded, diffs.get(0).supernodes())).isZero();
    assertThat(folded.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
    assertThat(SyntheticState.serialize(folded))
        .isEqualTo(SyntheticState.serialize(states.getLast()));
  }

  @Test
  void finishLeavesTheSupernodesToTheRootCheckWhileAnotherChainHashesIts() {
    final List<TreeNode> states = statesRebuildingManySupernodes();
    final List<TreeDiff> diffs = chainDiffs(states);
    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    diffs.forEach(chain::apply);

    final TreeNode folded;
    assertThat(TreeDiffApplier.PARALLEL_HASH_PERMIT.tryAcquire()).isTrue();
    try {
      folded = chain.finish();
    } finally {
      TreeDiffApplier.PARALLEL_HASH_PERMIT.release();
    }

    assertThat(digestsLeftToHashSupernodes(folded, diffs.get(0).supernodes())).isPositive();
    assertThat(folded.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
  }

  @Test
  void finishLeavesTheSupernodesOfAShortChainToTheRootCheck() {
    final TreeNode s0 = SyntheticState.create(random, VALIDATOR_COUNT);
    final List<TreeDiff> diffs = chainDiffs(List.of(s0));
    assertThat(diffs.get(0).supernodes())
        .isNotEmpty()
        .hasSizeLessThan(TreeDiffApplier.PARALLEL_HASH_THRESHOLD);

    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    diffs.forEach(chain::apply);
    final TreeNode folded = chain.finish();

    assertThat(digestsLeftToHashSupernodes(folded, diffs.get(0).supernodes())).isPositive();
    assertThat(folded.hashTreeRoot()).isEqualTo(s0.hashTreeRoot());
  }

  @Test
  void rejectsUseAfterFinish() {
    final TreeDiffApplier.ChainApplication chain =
        applier.startChain(SCHEMA.getDefaultTree(), source);
    chain.finish();

    assertThatThrownBy(chain::finish).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> chain.apply(TestTreeDiffs.EMPTY))
        .isInstanceOf(IllegalStateException.class);
  }

  /** Balance changes every link, plus a validator, fixed field or appended element on some. */
  private TreeNode evolve(final TreeNode state, final int link) {
    TreeNode next = state;
    for (int i = 0; i < 20; i++) {
      next = SyntheticState.setBalance(next, random.nextInt(VALIDATOR_COUNT), random.nextLong());
    }
    next = SyntheticState.setA(next, link);
    if (link % 3 == 0) {
      next =
          SyntheticState.setRandomValidatorField(
              next, random, random.nextInt(VALIDATOR_COUNT), VALIDATOR_EFFECTIVE_BALANCE);
    }
    if (link % 4 == 1) {
      next = SyntheticState.appendBalances(next, random, 3);
    }
    if (link % 2 == 1) {
      next = SyntheticState.rotateFlags(next);
    }
    return next;
  }

  /**
   * Two states: one of two more supernodes than the threshold, the last partly filled, and one that
   * changes a validator in its first and in its last supernode.
   */
  private List<TreeNode> statesRebuildingManySupernodes() {
    final int supernodeCount = TreeDiffApplier.PARALLEL_HASH_THRESHOLD + 2;
    final int validatorCount = supernodeCount * (1 << SyntheticState.SUPERNODE_DEPTH) - 100;
    final TreeNode s0 = SyntheticState.create(random, validatorCount);
    final TreeNode s1 =
        SyntheticState.setRandomValidatorField(
            SyntheticState.setRandomValidatorField(s0, random, 3, VALIDATOR_EFFECTIVE_BALANCE),
            random,
            validatorCount - 1,
            VALIDATOR_EFFECTIVE_BALANCE);
    return List.of(s0, s1);
  }

  /**
   * The digests it takes to get the roots of the supernodes of {@code tree} at the places of {@code
   * entries}: none when every one has its root already.
   */
  private static int digestsLeftToHashSupernodes(
      final TreeNode tree, final List<SupernodeEntry> entries) {
    final Sha256 sha256 = spy(Hash.getSha256Instance());
    for (final SupernodeEntry entry : entries) {
      final TreeNode node = tree.get(entry.gIndex());
      assertThat(node).isInstanceOf(SszSuperNode.class);
      node.hashTreeRoot(sha256);
    }
    return mockingDetails(sha256).getInvocations().size();
  }

  private List<TreeDiff> chainDiffs(final List<TreeNode> states) {
    final List<TreeDiff> diffs = new ArrayList<>();
    TreeNode base = SCHEMA.getDefaultTree();
    for (final TreeNode state : states) {
      diffs.add(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff(base, state))));
      base = state;
    }
    return diffs;
  }

  private TreeDiff diff(final TreeNode base, final TreeNode target) {
    return differ.diff(base, target, supernodeStore::putIfAbsent);
  }

  private TreeNode applyPerLink(final List<TreeDiff> diffs) {
    TreeNode tree = SCHEMA.getDefaultTree();
    for (final TreeDiff diff : diffs) {
      tree = TestTreeDiffs.apply(applier, tree, diff, source);
    }
    return tree;
  }
}
