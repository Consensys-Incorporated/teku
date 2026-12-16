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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.ShrinkingMode;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.RandomSszDataGenerator;
import tech.pegasys.teku.infrastructure.ssz.SszContainerMutator;
import tech.pegasys.teku.infrastructure.ssz.SszTestUtils;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.SupernodeSource;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffApplier;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/**
 * Diffs random changes of random beacon states and checks that applying the stored form of each
 * diff rebuilds the changed state exactly: its hash tree root and its SSZ bytes, which also tell
 * apart trees that share a root. Every try draws a new seed, unlike {@code
 * BeaconStateDiffFuzzTest}, which repeats the same inputs on every run; a failure reports the seed
 * to run again with. A seed has no smaller form worth looking for, so shrinking is off.
 *
 * <p>The changes come from {@link SszContainerMutator}, which names no field: it changes the fields
 * the state schema of the milestone lists, so the fields of a new milestone are changed without a
 * change here, and a field a milestone has deprecated is not addressed. The milestones are Electra,
 * the first with front shift fields, and every later one, a new one included as soon as it exists.
 *
 * <p>The states and the changes are those of a running node. Every state is read from its SSZ
 * bytes, so its validators are packed into supernodes, and the mutator changes it the way the state
 * transition does, which keeps them packed and leaves no other supernode in the tree. A state that
 * holds a value read from a packed validator as it is, which the state transition never writes, is
 * the case of {@code BeaconStateDiffSupportTest} and {@code TreeDifferSupernodeViewTest}.
 */
public class BeaconStateDiffPropertyTest {

  private static final int TRIES = 200;
  // Around the 256 validators of a supernode, so that appended validators start a second one
  private static final int MIN_VALIDATOR_COUNT = 250;
  private static final int VALIDATOR_COUNT_RANGE = 12;
  private static final int MAX_LIST_ITEMS = 40;
  private static final int MAX_MUTATIONS = 20;
  private static final int CHAIN_LENGTH = 10;
  private static final int COVERAGE_MUTATIONS = 2000;
  private static final int COVERAGE_SHIFTS = 20;
  private static final int COVERAGE_CHANGES = 40;

  private static final List<Spec> SPECS =
      SpecMilestone.getAllMilestonesFrom(SpecMilestone.ELECTRA).stream()
          .map(TestSpecFactory::createMinimal)
          .toList();

  @Property(tries = TRIES, shrinking = ShrinkingMode.OFF)
  void diffRebuildsTheChangedState(@ForAll final int seed) {
    for (final Spec spec : SPECS) {
      final Trial trial = new Trial(spec, seed);
      final BeaconState base = trial.randomState();
      final BeaconState target = trial.change(base);

      final TreeNode rebuilt = trial.apply(base.getBackingNode(), trial.storedDiff(base, target));

      trial.assertSameState(rebuilt, target, "changed state");
    }
  }

  @Property(tries = TRIES, shrinking = ShrinkingMode.OFF)
  void chainOfDiffsRebuildsEveryState(@ForAll final int seed) {
    for (final Spec spec : SPECS) {
      final Trial trial = new Trial(spec, seed);
      final List<BeaconState> states = new ArrayList<>();
      states.add(trial.randomState());
      for (int i = 1; i < CHAIN_LENGTH; i++) {
        states.add(trial.change(states.get(i - 1)));
      }
      // The chain starts from a snapshot, so every diff is applied to a tree that shares no node
      // with the states it was made from, as when it is rebuilt from disk
      final TreeNode empty = trial.schema.getDefaultTree();
      final List<TreeDiff> diffs = new ArrayList<>();
      // Link by link, as a base cache hit at every node would apply them. A diff is applied as
      // soon as it is made, when the supernodes stored are its own and those of the links before
      // it: one a later link stores cannot stand in for one this link failed to
      TreeNode current = empty;
      for (int i = 0; i < CHAIN_LENGTH; i++) {
        final TreeNode from = i == 0 ? empty : states.get(i - 1).getBackingNode();
        final TreeDiff diff = trial.storedDiff(from, states.get(i).getBackingNode());
        diffs.add(diff);
        current = trial.apply(current, diff);
        trial.assertSameState(current, states.get(i), "chain state " + i);
      }
      // And folded in one application, as a reconstruction from the snapshot applies them
      final TreeDiffApplier.ChainApplication folded = trial.startChain(empty);
      diffs.forEach(folded::apply);
      trial.assertSameState(folded.finish(), states.getLast(), "folded chain");
    }
  }

  /** Pins what the two properties rely on: the random changes leave no field out. */
  @Example
  void changesReachEveryFieldOfEveryMilestone() {
    for (final Spec spec : SPECS) {
      final Trial trial = new Trial(spec, 1);
      final int fieldCount = trial.schema.getFieldsCount();
      final Set<String> unchanged = new TreeSet<>(trial.schema.getFieldNames());
      BeaconState state = trial.randomState();
      for (int i = 0; i < COVERAGE_MUTATIONS && !unchanged.isEmpty(); i++) {
        final BeaconState changed =
            SszContainerMutator.mutate(state, trial.donor, trial.frontShiftFields, trial.rng);
        for (int field = 0; field < fieldCount; field++) {
          if (!changed.get(field).hashTreeRoot().equals(state.get(field).hashTreeRoot())) {
            unchanged.remove(trial.schema.getFieldNames().get(field));
          }
        }
        state = changed;
      }
      assertThat(unchanged).describedAs("%s: fields no change reached", trial).isEmpty();
    }
  }

  /** Pins that the differ finds the front shifts the random changes make, in every such field. */
  @Example
  void frontShiftsOfEveryFrontShiftFieldAreStoredAsCopies() {
    for (final Spec spec : SPECS) {
      final Trial trial = new Trial(spec, 1);
      assertThat(trial.frontShiftFields).describedAs("%s: front shift fields", trial).isNotEmpty();
      for (final int field : trial.frontShiftFields) {
        final long fieldGIndex = trial.schema.getChildGeneralizedIndex(field);
        BeaconState state = trial.randomOfSchema(MAX_LIST_ITEMS);
        int withCopies = 0;
        for (int i = 0; i < COVERAGE_SHIFTS; i++) {
          final BeaconState shifted =
              SszContainerMutator.shiftFront(state, trial.donor, field, trial.rng);
          final TreeDiff diff = trial.storedDiff(state, shifted);
          trial.assertSameState(
              trial.apply(state.getBackingNode(), diff), shifted, "shifted state");
          if (diff.copied().stream().anyMatch(copy -> isBelow(copy.targetGIndex(), fieldGIndex))) {
            withCopies++;
          }
          state = shifted;
        }
        assertThat(withCopies)
            .describedAs(
                "%s: shifts of %s stored as copies", trial, trial.schema.getFieldNames().get(field))
            .isPositive();
      }
    }
  }

  /**
   * Pins that the changes are those of a running node: the changed states hold the trees a state
   * has, with no supernode but the packed nodes of the validators, and the changes to the
   * validators are written both as patches of their supernodes and as whole supernodes.
   */
  @Example
  void changesAreThoseOfTheStateTransition() {
    for (final Spec spec : SPECS) {
      final Trial trial = new Trial(spec, 1);
      BeaconState state = trial.randomState();
      int patches = 0;
      int supernodes = 0;
      for (int i = 0; i < COVERAGE_CHANGES; i++) {
        final BeaconState changed = trial.change(state);
        assertThat(SszTestUtils.hasDepthZeroSupernode(changed.getBackingNode()))
            .describedAs("%s: a supernode that packs nothing after change %s", trial, i)
            .isFalse();
        final TreeDiff diff = trial.storedDiff(state, changed);
        patches += diff.patches().size();
        supernodes += diff.supernodes().size();
        state = changed;
      }
      assertThat(patches).describedAs("%s: patches", trial).isPositive();
      assertThat(supernodes).describedAs("%s: supernode entries", trial).isPositive();
    }
  }

  private static boolean isBelow(final long gIndex, final long ancestor) {
    final int levels = Long.numberOfLeadingZeros(ancestor) - Long.numberOfLeadingZeros(gIndex);
    return levels > 0 && gIndex >>> levels == ancestor;
  }

  /** The states, changes and diffs of one seed on one milestone. */
  private static final class Trial {
    private final Spec spec;
    private final int seed;
    private final Random rng;
    private final DataStructureUtil dataStructureUtil;
    private final BeaconStateDiffSupport support;
    private final BeaconStateSchema<?, ?> schema;
    private final List<Integer> frontShiftFields;
    private final BeaconState donor;
    private final Map<Bytes32, Bytes> supernodes = new HashMap<>();
    private final SupernodeSource supernodeSource =
        hashes ->
            hashes.stream()
                .filter(supernodes::containsKey)
                .collect(Collectors.toMap(hash -> hash, supernodes::get));

    private Trial(final Spec spec, final int seed) {
      this.spec = spec;
      this.seed = seed;
      this.rng = new Random(seed);
      this.dataStructureUtil = new DataStructureUtil(seed, spec);
      this.support = new BeaconStateDiffSupport(spec);
      this.schema = support.schemaFor(slot());
      this.frontShiftFields =
          support.frontShiftFieldIndices(schema).intStream().sorted().boxed().toList();
      // The source of every new value: a state with at least one element in each of its lists
      this.donor = randomOfSchema(rng.nextInt(MAX_LIST_ITEMS) + 1);
    }

    /**
     * A state with lists of a random length: half of the time one as the tests of the state
     * transition use, whose queues are empty and whose validators fill one supernode or reach into
     * a second, else one with random content in every field.
     */
    private BeaconState randomState() {
      final int listSize = rng.nextInt(MAX_LIST_ITEMS + 1);
      return rng.nextBoolean()
          ? loaded(
              dataStructureUtil.randomBeaconState(
                  MIN_VALIDATOR_COUNT + rng.nextInt(VALIDATOR_COUNT_RANGE), listSize))
          : randomOfSchema(listSize);
    }

    /** Random content in every field the schema lists, {@code listSize} elements in every list. */
    private BeaconState randomOfSchema(final int listSize) {
      return loaded(new RandomSszDataGenerator(rng, listSize).randomData(schema));
    }

    /**
     * {@code state} read from its SSZ bytes, as a node reads every state it starts from. Its
     * validators are packed into supernodes, and the states derived from it keep them packed.
     */
    private BeaconState loaded(final BeaconState state) {
      return schema.sszDeserialize(state.sszSerialize());
    }

    /** Up to {@code MAX_MUTATIONS} changes, each of a random kind to a random field. */
    private BeaconState change(final BeaconState state) {
      final int mutations = rng.nextInt(MAX_MUTATIONS) + 1;
      BeaconState changed = state;
      for (int i = 0; i < mutations; i++) {
        changed = SszContainerMutator.mutate(changed, donor, frontShiftFields, rng);
      }
      return changed;
    }

    private TreeDiff storedDiff(final BeaconState base, final BeaconState target) {
      return storedDiff(base.getBackingNode(), target.getBackingNode());
    }

    /** The diff as a reader gets it: encoded and decoded, the two encodings equal. */
    private TreeDiff storedDiff(final TreeNode base, final TreeNode target) {
      final TreeDiff diff = support.differFor(slot()).diff(base, target, supernodes::putIfAbsent);
      final Bytes encoded = TreeDiffCodec.encode(diff, 0).payload();
      final TreeDiff decoded = TreeDiffCodec.deserialize(encoded);
      assertThat(TreeDiffCodec.encode(decoded, 0).payload())
          .describedAs("%s: encoding of the decoded diff", this)
          .isEqualTo(encoded);
      return decoded;
    }

    private TreeNode apply(final TreeNode base, final TreeDiff diff) {
      final TreeDiffApplier.ChainApplication chain = startChain(base);
      chain.apply(diff);
      return chain.finish();
    }

    private TreeDiffApplier.ChainApplication startChain(final TreeNode base) {
      return support.applierFor(slot()).startChain(base, supernodeSource);
    }

    private void assertSameState(
        final TreeNode rebuilt, final BeaconState expected, final String what) {
      assertThat(rebuilt.hashTreeRoot())
          .describedAs("%s: hash tree root of the %s", this, what)
          .isEqualTo(expected.hashTreeRoot());
      assertThat(schema.createFromBackingNode(rebuilt).sszSerialize())
          .describedAs("%s: SSZ bytes of the %s", this, what)
          .isEqualTo(expected.sszSerialize());
    }

    // Every slot of these specs is of one milestone, so any slot picks its schema and differ
    private static UInt64 slot() {
      return UInt64.ZERO;
    }

    @Override
    public String toString() {
      return spec.getForkSchedule().getHighestSupportedMilestone() + " with seed " + seed;
    }
  }
}
