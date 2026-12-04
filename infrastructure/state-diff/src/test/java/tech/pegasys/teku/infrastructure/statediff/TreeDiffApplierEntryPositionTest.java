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
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeUtil;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.ZeroedEntry;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * The positions {@link TreeDiffApplier} takes entries at: the gIndex of a field of its schema, or
 * one below a field.
 */
class TreeDiffApplierEntryPositionTest {

  private static final TreeNode BASE = SyntheticState.create(new Random(1), 300);
  private static final Bytes32 ZERO_ROOT = TreeUtil.ZERO_TREES[3].hashTreeRoot();

  private final TreeDiffApplier applier = new TreeDiffApplier(SyntheticState.SCHEMA);

  /**
   * The six fields of the synthetic state are the nodes 8 to 13: the nodes above them, the two
   * beside them that pad the container, a node below the padding, and no node of a tree at all.
   */
  static Stream<Arguments> positionsOfNoField() {
    final long padding = SyntheticState.fieldGIndex(SyntheticState.PREV) + 1;
    return Stream.of(
            LongStream.rangeClosed(1, 7),
            LongStream.of(padding, padding + 1, GIndexUtil.gIdxLeftGIndex(padding)),
            LongStream.of(0, -1, Long.MIN_VALUE, Long.MIN_VALUE + 8))
        .flatMapToLong(positions -> positions)
        .boxed()
        .flatMap(
            gIndex ->
                Stream.of(
                    Arguments.of("leaf", gIndex, leaf(gIndex)),
                    Arguments.of("zeroed", gIndex, zeroed(gIndex)),
                    Arguments.of("copy target", gIndex, copied(gIndex, fieldGIndex())),
                    Arguments.of("copy source", gIndex, copied(fieldGIndex(), gIndex))));
  }

  @ParameterizedTest(name = "{0} at {1}")
  @MethodSource("positionsOfNoField")
  void rejectsAnEntryThatIsNotAtOrBelowAField(
      final String name, final long gIndex, final TreeDiff diff) {
    assertThatThrownBy(() -> TestTreeDiffs.apply(applier, BASE, diff, hashes -> Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Diff entry at gIndex " + gIndex + " is not at or below a field");
  }

  @Test
  void appliesEntriesAtAndBelowAField() {
    final long field = fieldGIndex();
    final long source = SyntheticState.fieldGIndex(SyntheticState.PREV);
    final long belowField = GIndexUtil.gIdxLeftGIndex(source);
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(SyntheticState.fieldGIndex(SyntheticState.A), Bytes32.ZERO)),
            List.of(),
            List.of(),
            List.of(new ZeroedEntry(belowField, ZERO_ROOT)),
            List.of(new CopiedEntry(field, source)),
            List.of());

    final TreeNode applied = TestTreeDiffs.apply(applier, BASE, diff, hashes -> Map.of());

    assertThat(applied.get(field)).isSameAs(BASE.get(source));
    assertThat(applied.get(belowField).hashTreeRoot()).isEqualTo(ZERO_ROOT);
    assertThat(applied.get(SyntheticState.fieldGIndex(SyntheticState.A)).hashTreeRoot())
        .isEqualTo(Bytes32.ZERO);
  }

  @Test
  void theOnlyFieldOfAContainerOfOneIsItsRoot() {
    final SszContainerSchema<SszContainerImpl> schema =
        SszContainerSchema.create(
            List.of(SszPrimitiveSchemas.UINT64_SCHEMA), SszContainerImpl::new);
    assertThat(schema.getChildGeneralizedIndex(0)).isEqualTo(GIndexUtil.SELF_G_INDEX);
    final TreeNode base = schema.getDefaultTree();
    final TreeNode target = SszUInt64.of(UInt64.valueOf(42)).getBackingNode();

    final TreeDiff diff =
        new TreeDiffer(schema, IntSet.of(), IntSet.of())
            .diff(
                base,
                target,
                (hash, content) -> {
                  throw new AssertionError("The field holds no supernode");
                });

    assertThat(diff.leaves())
        .containsExactly(new LeafEntry(GIndexUtil.SELF_G_INDEX, leafData(target)));
    final TreeNode applied =
        TestTreeDiffs.apply(
            new TreeDiffApplier(schema),
            base,
            TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff)),
            hashes -> Map.of());
    assertThat(applied.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
  }

  private static long fieldGIndex() {
    return SyntheticState.fieldGIndex(SyntheticState.FLAGS);
  }

  private static Bytes leafData(final TreeNode leaf) {
    return ((LeafNode) leaf).getData();
  }

  private static TreeDiff leaf(final long gIndex) {
    return new TreeDiff(
        List.of(new LeafEntry(gIndex, Bytes32.ZERO)),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of());
  }

  private static TreeDiff zeroed(final long gIndex) {
    return new TreeDiff(
        List.of(),
        List.of(),
        List.of(),
        List.of(new ZeroedEntry(gIndex, ZERO_ROOT)),
        List.of(),
        List.of());
  }

  private static TreeDiff copied(final long targetGIndex, final long sourceGIndex) {
    return new TreeDiff(
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(new CopiedEntry(targetGIndex, sourceGIndex)),
        List.of());
  }
}
