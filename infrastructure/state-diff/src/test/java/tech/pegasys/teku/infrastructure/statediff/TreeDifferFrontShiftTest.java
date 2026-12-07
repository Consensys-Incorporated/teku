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

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.SszCollectionSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;

/**
 * Diffs of a field declared a front shift field: a list popped at the front and appended to at the
 * end, or a vector whose elements move towards its front.
 */
class TreeDifferFrontShiftTest {

  private static final int FIELD = 1;

  private static final SszContainerSchema<SszContainerImpl> ELEMENT_SCHEMA =
      SszContainerSchema.create(
          List.of(SszPrimitiveSchemas.BYTES32_SCHEMA, SszPrimitiveSchemas.UINT64_SCHEMA),
          SszContainerImpl::new);

  /** A state of a counter and a collection: a bounded list, a progressive list or a vector. */
  private record Fixture(String name, SszContainerSchema<SszContainerImpl> schema) {

    private static Fixture of(
        final String name, final SszCollectionSchema<SszContainerImpl, ?> list) {
      return new Fixture(
          name,
          SszContainerSchema.create(
              List.of(SszPrimitiveSchemas.UINT64_SCHEMA, list), SszContainerImpl::new));
    }

    @SuppressWarnings("unchecked")
    private SszCollectionSchema<SszContainerImpl, ?> listSchema() {
      return (SszCollectionSchema<SszContainerImpl, ?>) schema.getChildSchema(FIELD);
    }

    private long fieldGIndex() {
      return schema.getChildGeneralizedIndex(FIELD);
    }

    /**
     * A state whose collection holds one element per id, round tripped through SSZ so that no two
     * states share a node, as states read from disk do not. Id 0 makes an element of zeros, whose
     * root is that of a zero tree.
     */
    private TreeNode state(final long... ids) {
      final List<SszContainerImpl> elements = new ArrayList<>();
      for (final long id : ids) {
        final Bytes ssz =
            Bytes.concatenate(Bytes32.leftPad(Bytes.ofUnsignedLong(id)), Bytes.ofUnsignedLong(id));
        elements.add(ELEMENT_SCHEMA.sszDeserialize(ssz));
      }
      final TreeNode tree =
          schema
              .getDefaultTree()
              .updated(fieldGIndex(), listSchema().createTreeFromElements(elements));
      return schema.sszDeserialize(ssz(tree)).getBackingNode();
    }

    private Bytes ssz(final TreeNode tree) {
      return schema.createFromBackingNode(tree).sszSerialize();
    }

    private TreeDiff diff(
        final IntSet frontShiftFields, final TreeNode base, final TreeNode target) {
      return new TreeDiffer(schema, IntSet.of(), frontShiftFields)
          .diff(
              base,
              target,
              (hash, content) -> {
                throw new AssertionError("The field holds no supernode");
              });
    }

    /** Applies {@code diff} to {@code base} after a round trip through its payload. */
    private TreeNode apply(final TreeNode base, final TreeDiff diff) {
      return TestTreeDiffs.apply(
          new TreeDiffApplier(schema),
          base,
          TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff)),
          hashes -> Map.of());
    }

    @Override
    public String toString() {
      return name;
    }
  }

  private static final Fixture BOUNDED =
      Fixture.of("bounded list", SszListSchema.create(ELEMENT_SCHEMA, 1 << 10));
  private static final List<Fixture> FIXTURES =
      List.of(
          BOUNDED, Fixture.of("progressive list", SszListSchema.createProgressive(ELEMENT_SCHEMA)));

  private static final Fixture VECTOR =
      Fixture.of("vector", SszVectorSchema.create(ELEMENT_SCHEMA, 8));

  /**
   * The list before, the list after, and the positions its elements moved towards the front where
   * the diff copies the ones left, 0 where it is the diff of a field that is not declared.
   */
  static Stream<Arguments> changes() {
    final long[] ten = ids(1, 10);
    return FIXTURES.stream()
        .flatMap(
            fixture ->
                Stream.of(
                    Arguments.of(fixture, "pure pop", ten, ids(4, 10), 3),
                    Arguments.of(fixture, "pop and append", ten, ids(4, 12), 3),
                    Arguments.of(fixture, "more popped than kept", ten, ids(9, 10), 8),
                    Arguments.of(fixture, "more popped than kept, appended", ten, ids(9, 14), 8),
                    Arguments.of(
                        fixture,
                        "pop off elements of zeros",
                        ids(0, 0, 5, 0, 0),
                        ids(5, 0, 0, 0),
                        2),
                    Arguments.of(fixture, "one of many popped", ids(1, 300), ids(2, 300), 1),
                    Arguments.of(fixture, "append only", ten, ids(1, 12), 0),
                    Arguments.of(fixture, "emptied", ten, new long[0], 0),
                    Arguments.of(fixture, "emptied and refilled", ten, ids(11, 14), 0),
                    Arguments.of(fixture, "filled from empty", new long[0], ten, 0),
                    Arguments.of(
                        fixture,
                        "element changed in place",
                        ten,
                        ids(1, 2, 99, 4, 5, 6, 7, 8, 9, 10),
                        0),
                    Arguments.of(
                        fixture, "elements swapped", ten, ids(2, 1, 3, 4, 5, 6, 7, 8, 9, 10), 0),
                    Arguments.of(
                        fixture, "popped and the rest changed", ten, ids(4, 5, 99, 7, 8, 9, 10), 0),
                    // Only the last element is left: one copy moves it
                    Arguments.of(
                        fixture,
                        "little left in place of much unchanged",
                        ids(1, 6),
                        ids(6, 2, 3, 4, 5, 9),
                        5),
                    // Every element left equals the base element at its position: nothing to copy
                    Arguments.of(
                        fixture, "one of equal elements popped", ids(7, 7, 7, 7), ids(7, 7, 7), 0),
                    // The shifts before the right one fail only where the equal elements end
                    Arguments.of(
                        fixture,
                        "popped off a run of equal elements, appended",
                        ids(7, 7, 7, 7, 5, 6),
                        ids(7, 7, 5, 6, 8, 9),
                        2)));
  }

  @ParameterizedTest(name = "{0}: {1}")
  @MethodSource("changes")
  void diffsChangesOfAFrontShiftField(
      final Fixture fixture,
      final String name,
      final long[] baseIds,
      final long[] targetIds,
      final int shift) {
    final TreeNode base = fixture.state(baseIds);
    final TreeNode target = fixture.state(targetIds);
    final TreeDiff plain = fixture.diff(IntSet.of(), base, target);

    final TreeDiff diff = fixture.diff(IntSet.of(FIELD), base, target);

    if (shift == 0) {
      // Not a shift, or one that moves nothing: exactly the diff of a field not declared
      assertThat(diff).isEqualTo(plain);
    } else {
      // Every element left is copied from where the base holds it, unless the base holds an equal
      // element at its position
      assertThat(diff.copied())
          .containsExactlyElementsOf(
              IntStream.range(shift, baseIds.length)
                  .filter(i -> baseIds[i - shift] != baseIds[i])
                  .mapToObj(
                      i ->
                          new CopiedEntry(
                              elementGIndex(fixture, i - shift), elementGIndex(fixture, i)))
                  .toList());
      assertThat(diff.leaves().size()).isLessThan(plain.leaves().size());
      assertThat(TestTreeDiffs.serialize(diff).size())
          .isLessThan(TestTreeDiffs.serialize(plain).size());
    }
    final TreeNode applied = fixture.apply(base, diff);
    assertThat(applied.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
    assertThat(fixture.ssz(applied)).isEqualTo(fixture.ssz(target));
  }

  @ParameterizedTest
  @MethodSource("fixtures")
  void findsAShiftAcrossARunOfEqualElementsWithinItsComparisons(final Fixture fixture) {
    // 20 shifts fail before the right one, each 40 comparisons in, where the equal elements end
    final TreeNode base = fixture.state(runThenOne(59).toArray());
    final TreeNode target = fixture.state(LongStream.concat(runThenOne(39), newIds(20)).toArray());

    final TreeDiff diff = fixture.diff(IntSet.of(FIELD), base, target);

    // Only the element after the run moved to a position that held another
    assertThat(diff.copied())
        .containsExactly(new CopiedEntry(elementGIndex(fixture, 39), elementGIndex(fixture, 59)));
    final TreeNode applied = fixture.apply(base, diff);
    assertThat(applied.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
    assertThat(fixture.ssz(applied)).isEqualTo(fixture.ssz(target));
  }

  @ParameterizedTest
  @MethodSource("fixtures")
  void givesUpAShiftThatTakesTooManyComparisonsToFind(final Fixture fixture) {
    // 200 shifts fail before the right one, each 400 comparisons in, where the equal elements end
    final TreeNode base = fixture.state(runThenOne(599).toArray());
    final TreeNode target =
        fixture.state(LongStream.concat(runThenOne(399), newIds(200)).toArray());

    final TreeDiff diff = fixture.diff(IntSet.of(FIELD), base, target);

    // Exactly the diff of a field not declared: larger, and it applies to the same tree
    assertThat(diff).isEqualTo(fixture.diff(IntSet.of(), base, target));
    final TreeNode applied = fixture.apply(base, diff);
    assertThat(applied.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
    assertThat(fixture.ssz(applied)).isEqualTo(fixture.ssz(target));
  }

  @Test
  void copiesTheElementsLeftOfAVectorWhoseElementsMoveToItsFront() {
    final TreeNode base = VECTOR.state(ids(1, 8));
    final TreeNode target = VECTOR.state(ids(4, 11));

    final TreeDiff diff = VECTOR.diff(IntSet.of(FIELD), base, target);

    assertThat(diff.copied())
        .containsExactlyElementsOf(
            IntStream.range(3, 8)
                .mapToObj(
                    i -> new CopiedEntry(elementGIndex(VECTOR, i - 3), elementGIndex(VECTOR, i)))
                .toList());
    assertThat(diff.leaves().size())
        .isLessThan(VECTOR.diff(IntSet.of(), base, target).leaves().size());
    final TreeNode applied = VECTOR.apply(base, diff);
    assertThat(applied.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
    assertThat(VECTOR.ssz(applied)).isEqualTo(VECTOR.ssz(target));
  }

  @Test
  void diffsAVectorChangedInPlaceAsAFieldThatIsNotDeclared() {
    final TreeNode base = VECTOR.state(ids(1, 8));
    final TreeNode target = VECTOR.state(ids(1, 2, 99, 4, 5, 6, 7, 8));

    assertThat(VECTOR.diff(IntSet.of(FIELD), base, target))
        .isEqualTo(VECTOR.diff(IntSet.of(), base, target));
  }

  @ParameterizedTest
  @MethodSource("fixtures")
  void shiftedListSharesTheElementNodesOfTheBase(final Fixture fixture) {
    final TreeNode base = fixture.state(ids(1, 10));
    final TreeNode target = fixture.state(ids(4, 10));

    final TreeNode applied = fixture.apply(base, fixture.diff(IntSet.of(FIELD), base, target));

    for (int i = 0; i < 7; i++) {
      assertThat(element(fixture, applied, i)).isSameAs(element(fixture, base, i + 3));
    }
  }

  @ParameterizedTest
  @MethodSource("fixtures")
  void appliesAChainOfShiftsWithoutHashingBetweenThem(final Fixture fixture) {
    final List<TreeNode> states =
        List.of(
            fixture.state(ids(1, 20)),
            fixture.state(ids(6, 23)),
            fixture.state(ids(22, 23)),
            fixture.state(ids(23, 40)));
    final TreeDiffApplier.ChainApplication chain =
        new TreeDiffApplier(fixture.schema()).startChain(states.getFirst(), hashes -> Map.of());

    for (int i = 1; i < states.size(); i++) {
      final TreeDiff diff = fixture.diff(IntSet.of(FIELD), states.get(i - 1), states.get(i));
      assertThat(diff.copied()).isNotEmpty();
      chain.apply(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff)));
    }

    final TreeNode applied = chain.finish();
    assertThat(applied.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
    assertThat(fixture.ssz(applied)).isEqualTo(fixture.ssz(states.getLast()));
  }

  @ParameterizedTest
  @MethodSource("fixtures")
  void appliesAChainOfDiffsMadeWithAndWithoutTheDeclaration(final Fixture fixture) {
    final List<TreeNode> states =
        List.of(
            fixture.state(ids(1, 20)),
            fixture.state(ids(6, 23)),
            fixture.state(ids(10, 25)),
            fixture.state(ids(12, 30)));
    final List<IntSet> declarations = List.of(IntSet.of(FIELD), IntSet.of(), IntSet.of(FIELD));
    final TreeDiffApplier.ChainApplication chain =
        new TreeDiffApplier(fixture.schema()).startChain(states.getFirst(), hashes -> Map.of());

    for (int i = 1; i < states.size(); i++) {
      final TreeDiff diff = fixture.diff(declarations.get(i - 1), states.get(i - 1), states.get(i));
      // Copies are all that tells the two kinds of diff apart
      assertThat(diff.copied().isEmpty()).isEqualTo(declarations.get(i - 1).isEmpty());
      chain.apply(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff)));
    }

    final TreeNode applied = chain.finish();
    assertThat(applied.hashTreeRoot()).isEqualTo(states.getLast().hashTreeRoot());
    assertThat(fixture.ssz(applied)).isEqualTo(fixture.ssz(states.getLast()));
  }

  @Test
  void rejectsFrontShiftFieldsThatAreNoListsOfElementNodes() {
    assertThatThrownBy(() -> new TreeDiffer(BOUNDED.schema(), IntSet.of(), IntSet.of(0)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Front shift field 0 is not a list or vector of element nodes");
    assertThatThrownBy(() -> new TreeDiffer(BOUNDED.schema(), IntSet.of(), IntSet.of(2)))
        .isInstanceOf(IllegalArgumentException.class);
    // A packed uint64 list and a list held in supernodes have no node per element
    for (final int field : List.of(SyntheticState.BALANCES, SyntheticState.VALIDATORS)) {
      assertThatThrownBy(() -> new TreeDiffer(SyntheticState.SCHEMA, IntSet.of(), IntSet.of(field)))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  static Stream<Fixture> fixtures() {
    return FIXTURES.stream();
  }

  private static TreeNode element(final Fixture fixture, final TreeNode state, final int index) {
    return state.get(elementGIndex(fixture, index));
  }

  private static long elementGIndex(final Fixture fixture, final int index) {
    return GIndexUtil.gIdxCompose(
        fixture.fieldGIndex(), fixture.listSchema().getChildGeneralizedIndex(index));
  }

  /** {@code runLength} equal ids, then another. */
  private static LongStream runThenOne(final int runLength) {
    return LongStream.concat(LongStream.generate(() -> 7).limit(runLength), LongStream.of(5));
  }

  /** {@code count} ids no run holds. */
  private static LongStream newIds(final int count) {
    return LongStream.rangeClosed(1001, 1000 + count);
  }

  /** The ids {@code first} to {@code last} when two are given, else the ids given. */
  private static long[] ids(final long... ids) {
    return ids.length == 2 ? LongStream.rangeClosed(ids[0], ids[1]).toArray() : ids;
  }
}
