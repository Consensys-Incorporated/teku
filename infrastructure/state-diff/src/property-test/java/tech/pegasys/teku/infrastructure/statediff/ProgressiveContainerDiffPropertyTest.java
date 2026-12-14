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

import static com.google.common.base.Preconditions.checkArgument;
import static org.assertj.core.api.Assertions.assertThat;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.ShrinkingMode;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.RandomSszDataGenerator;
import tech.pegasys.teku.infrastructure.ssz.SszContainer;
import tech.pegasys.teku.infrastructure.ssz.SszContainerMutator;
import tech.pegasys.teku.infrastructure.ssz.SszTestUtils;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchemaHints;
import tech.pegasys.teku.infrastructure.ssz.schema.SszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszContainerSchema.NamedSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;

/**
 * Diffs random changes of a progressive container that has deprecated fields, as a beacon state of
 * a later milestone may have: slots of its tree that are kept so the fields after them stay where
 * they are, hold nothing, and that its schema no longer lists. The container has a field of each
 * kind the differ treats in its own way, spread over three levels of the progressive tree with
 * deprecated slots before, between and after them. Applying the stored form of each diff has to
 * rebuild the changed container exactly: its hash tree root and its SSZ bytes.
 *
 * <p>Every try draws a new seed and a failure reports it. A seed has no smaller form worth looking
 * for, so shrinking is off.
 */
public class ProgressiveContainerDiffPropertyTest {

  private static final int TRIES = 200;
  private static final int MAX_LIST_ITEMS = 40;
  private static final int MAX_MUTATIONS = 20;
  private static final int CHAIN_LENGTH = 10;
  private static final long MAX_LIST_LENGTH = 1L << 20;
  private static final int WINDOW_LENGTH = 8;
  private static final int COVERAGE_CHANGES = 40;

  private static final SszContainerSchema<SszContainerImpl> ELEMENT_SCHEMA =
      SszContainerSchema.create(
          List.of(
              SszByteVectorSchema.create(48),
              SszPrimitiveSchemas.BYTES32_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA),
          SszContainerImpl::new);
  private static final SszListSchema<SszContainerImpl, ?> QUEUE_SCHEMA =
      SszListSchema.create(ELEMENT_SCHEMA, MAX_LIST_LENGTH);
  private static final SszByteListSchema<?> FLAGS_SCHEMA =
      SszByteListSchema.create(MAX_LIST_LENGTH);

  // The slots of the container: false is a deprecated field. The schema lists and numbers only the
  // others, so the indices below are not slots
  private static final boolean[] ACTIVE_FIELDS = {
    true, false, true, true, false, true, true, false, true, true, false, true, true
  };
  private static final int QUEUE = 2;
  private static final int AMOUNTS = 4;
  private static final int WINDOW = 5;

  private static final SszContainerSchema<SszContainer> SCHEMA =
      SszContainerSchema.createProgressive(
          "StateWithDeprecatedFields",
          ACTIVE_FIELDS,
          List.of(
              NamedSchema.of("slot", SszPrimitiveSchemas.UINT64_SCHEMA),
              NamedSchema.of("root", SszPrimitiveSchemas.BYTES32_SCHEMA),
              NamedSchema.of("queue", QUEUE_SCHEMA),
              // Packed into supernodes of four elements once read from SSZ bytes
              NamedSchema.of(
                  "validators",
                  SszListSchema.create(
                      ELEMENT_SCHEMA, MAX_LIST_LENGTH, SszSchemaHints.sszSuperNode(2))),
              NamedSchema.of("amounts", SszUInt64ListSchema.create(MAX_LIST_LENGTH)),
              NamedSchema.of("window", SszVectorSchema.create(ELEMENT_SCHEMA, WINDOW_LENGTH)),
              // Of the schema of the queue and of each other: a field can get the other's content
              NamedSchema.of("other_queue", QUEUE_SCHEMA),
              NamedSchema.of("flags", FLAGS_SCHEMA),
              NamedSchema.of("previous_flags", FLAGS_SCHEMA)));

  private static final IntSet DELTA_FIELDS = IntSet.of(AMOUNTS);
  private static final List<Integer> FRONT_SHIFT_FIELDS = List.of(QUEUE, WINDOW);

  private static final TreeDiffer DIFFER =
      new TreeDiffer(SCHEMA, DELTA_FIELDS, IntSet.of(QUEUE, WINDOW));
  private static final TreeDiffApplier APPLIER = new TreeDiffApplier(SCHEMA);

  @Property(tries = TRIES, shrinking = ShrinkingMode.OFF)
  void diffRebuildsTheChangedContainer(@ForAll final int seed) {
    final Trial trial = new Trial(seed);
    final SszContainer base = trial.randomContainer();
    final SszContainer target = trial.change(base);

    final TreeNode rebuilt =
        trial.apply(base.getBackingNode(), trial.storedDiff(base.getBackingNode(), target));

    trial.assertSame(rebuilt, target, "changed container");
  }

  @Property(tries = TRIES, shrinking = ShrinkingMode.OFF)
  void chainOfDiffsRebuildsEveryContainer(@ForAll final int seed) {
    final Trial trial = new Trial(seed);
    final List<SszContainer> containers = new ArrayList<>();
    containers.add(trial.randomContainer());
    for (int i = 1; i < CHAIN_LENGTH; i++) {
      containers.add(trial.change(containers.get(i - 1)));
    }
    // The chain starts from a snapshot, so every diff is applied to a tree that shares no node
    // with the containers it was made from, as when it is rebuilt from disk
    final TreeNode empty = SCHEMA.getDefaultTree();
    final List<TreeDiff> diffs = new ArrayList<>();
    // A diff is applied as soon as it is made, when the supernodes stored are its own and those
    // of the links before it: one a later link stores cannot stand in for one this link failed to
    TreeNode current = empty;
    for (int i = 0; i < CHAIN_LENGTH; i++) {
      final TreeNode from = i == 0 ? empty : containers.get(i - 1).getBackingNode();
      final TreeDiff diff = trial.storedDiff(from, containers.get(i));
      diffs.add(diff);
      current = trial.apply(current, diff);
      trial.assertSame(current, containers.get(i), "chain container " + i);
    }
    final TreeDiffApplier.ChainApplication folded = APPLIER.startChain(empty, trial.source);
    diffs.forEach(folded::apply);
    trial.assertSame(folded.finish(), containers.getLast(), "folded chain");
  }

  /**
   * Pins that the container tested is the one described: slots without a field, which every diff
   * leaves alone and which are empty in every rebuilt container. The positions of the slots are not
   * asked of the schema, which the differ and the changes use too, but written out from the shape
   * of the tree (see {@link #slotGIndex}).
   */
  @Example
  void deprecatedSlotsHoldNoFieldAndStayEmpty() {
    final List<Integer> activeSlots =
        IntStream.range(0, ACTIVE_FIELDS.length)
            .filter(slot -> ACTIVE_FIELDS[slot])
            .boxed()
            .toList();
    assertThat(activeSlots).hasSize(SCHEMA.getFieldsCount()).hasSizeLessThan(ACTIVE_FIELDS.length);

    final Trial trial = new Trial(1);
    SszContainer container = trial.randomContainer();
    TreeNode rebuilt =
        trial.apply(SCHEMA.getDefaultTree(), trial.storedDiff(SCHEMA.getDefaultTree(), container));
    for (int i = 0; i < COVERAGE_CHANGES; i++) {
      final SszContainer changed = trial.change(container);
      final TreeDiff diff = trial.storedDiff(container.getBackingNode(), changed);

      // Every position the diff writes is at or below a slot that has a field
      final List<Long> written = new ArrayList<>();
      diff.forEachGIndex(written::add);
      assertThat(written)
          .describedAs("positions written by change %s", i)
          .allMatch(
              gIndex ->
                  activeSlots.stream().anyMatch(slot -> isAtOrBelow(gIndex, slotGIndex(slot))),
              "at or below a slot that has a field");

      rebuilt = trial.apply(rebuilt, diff);
      for (int slot = 0; slot < ACTIVE_FIELDS.length; slot++) {
        final TreeNode node = rebuilt.get(slotGIndex(slot));
        if (ACTIVE_FIELDS[slot]) {
          // The slots written out are those of the fields, in their order
          assertThat(node.hashTreeRoot())
              .describedAs("slot %s after change %s", slot, i)
              .isEqualTo(changed.get(activeSlots.indexOf(slot)).hashTreeRoot());
        } else {
          assertThat(node)
              .describedAs("deprecated slot %s after change %s", slot, i)
              .isEqualTo(LeafNode.EMPTY_LEAF);
        }
      }
      container = changed;
    }
  }

  /**
   * The position of a slot in the tree of the container, from the shape of that tree alone. The
   * container is a branch of its slots, on the left, and the bits of its active fields. The slots
   * form a progressive tree: on the left of its root one slot, on the left of the right child four,
   * on the left of the child right of that sixteen.
   */
  private static long slotGIndex(final int slot) {
    checkArgument(slot >= 0 && slot < 21, "No slot %s in the first three levels", slot);
    if (slot == 0) {
      return 0b1_0_0L;
    }
    if (slot < 5) {
      return 0b1_0_10_00L + (slot - 1);
    }
    return 0b1_0_110_0000L + (slot - 5);
  }

  /**
   * Pins that the changes are those of a running node: the changed containers hold no supernode but
   * the packed nodes of the validators, and the changes to the validators are written both as
   * patches of their supernodes and as whole supernodes.
   */
  @Example
  void changesAreThoseOfTheStateTransition() {
    final Trial trial = new Trial(1);
    SszContainer container = trial.randomContainer();
    int patches = 0;
    int supernodes = 0;
    for (int i = 0; i < COVERAGE_CHANGES; i++) {
      final SszContainer changed = trial.change(container);
      assertThat(SszTestUtils.hasDepthZeroSupernode(changed.getBackingNode()))
          .describedAs("a supernode that packs nothing after change %s", i)
          .isFalse();
      final TreeDiff diff = trial.storedDiff(container.getBackingNode(), changed);
      patches += diff.patches().size();
      supernodes += diff.supernodes().size();
      container = changed;
    }
    assertThat(patches).isPositive();
    assertThat(supernodes).isPositive();
  }

  private static boolean isAtOrBelow(final long gIndex, final long ancestor) {
    final int levels = Long.numberOfLeadingZeros(ancestor) - Long.numberOfLeadingZeros(gIndex);
    return levels >= 0 && gIndex >>> levels == ancestor;
  }

  /** The containers, changes and diffs of one seed. */
  private static final class Trial {
    private final int seed;
    private final Random rng;
    private final SszContainer donor;
    private final Map<Bytes32, Bytes> supernodes = new HashMap<>();
    private final SupernodeSource source =
        hashes ->
            hashes.stream()
                .filter(supernodes::containsKey)
                .collect(Collectors.toMap(hash -> hash, supernodes::get));

    private Trial(final int seed) {
      this.seed = seed;
      this.rng = new Random(seed);
      // The source of every new value: a container with at least one element in each of its lists
      this.donor = random(rng.nextInt(MAX_LIST_ITEMS) + 1);
    }

    /** A container with lists of a random length. */
    private SszContainer randomContainer() {
      return random(rng.nextInt(MAX_LIST_ITEMS + 1));
    }

    /**
     * Random content in every field, read from its SSZ bytes as a node reads every state it starts
     * from: its validators are packed into supernodes of four, and the containers derived from it
     * keep them packed.
     */
    private SszContainer random(final int listSize) {
      return SCHEMA.sszDeserialize(
          new RandomSszDataGenerator(rng, listSize).randomData(SCHEMA).sszSerialize());
    }

    private SszContainer change(final SszContainer container) {
      final int mutations = rng.nextInt(MAX_MUTATIONS) + 1;
      SszContainer changed = container;
      for (int i = 0; i < mutations; i++) {
        changed = SszContainerMutator.mutate(changed, donor, FRONT_SHIFT_FIELDS, rng);
      }
      return changed;
    }

    /** The diff as a reader gets it: encoded and decoded, the two encodings equal. */
    private TreeDiff storedDiff(final TreeNode base, final SszContainer target) {
      return storedDiff(base, target.getBackingNode());
    }

    private TreeDiff storedDiff(final TreeNode base, final TreeNode target) {
      final TreeDiff diff = DIFFER.diff(base, target, supernodes::putIfAbsent);
      final Bytes encoded = TreeDiffCodec.encode(diff, 0).payload();
      final TreeDiff decoded = TreeDiffCodec.deserialize(encoded);
      assertThat(TreeDiffCodec.encode(decoded, 0).payload())
          .describedAs("seed %s: encoding of the decoded diff", seed)
          .isEqualTo(encoded);
      return decoded;
    }

    private TreeNode apply(final TreeNode base, final TreeDiff diff) {
      final TreeDiffApplier.ChainApplication chain = APPLIER.startChain(base, source);
      chain.apply(diff);
      return chain.finish();
    }

    private void assertSame(
        final TreeNode rebuilt, final SszContainer expected, final String what) {
      assertThat(rebuilt.hashTreeRoot())
          .describedAs("seed %s: hash tree root of the %s", seed, what)
          .isEqualTo(expected.hashTreeRoot());
      assertThat(SCHEMA.createFromBackingNode(rebuilt).sszSerialize())
          .describedAs("seed %s: SSZ bytes of the %s", seed, what)
          .isEqualTo(expected.sszSerialize());
    }
  }
}
