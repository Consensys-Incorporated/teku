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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszCollectionSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchemaHints;
import tech.pegasys.teku.infrastructure.ssz.schema.SszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszContainerSchema.NamedSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.ProgressiveTreeUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * A supernode entry is applied only at a position where its field packs a supernode of the entry's
 * depth: in a bounded list or a vector, which pack supernodes of one depth, and in a progressive
 * list, whose levels pack supernodes of different depths.
 */
class TreeDiffApplierSupernodePositionTest {

  private static final int PACKED = 0;
  private static final int OTHER = 1;
  private static final int SUPERNODE_DEPTH = 4;
  private static final int ELEMENTS_PER_SUPERNODE = 1 << SUPERNODE_DEPTH;

  private static final SszContainerSchema<SszContainerImpl> ELEMENT_SCHEMA =
      SszContainerSchema.create(
          List.of(SszPrimitiveSchemas.UINT64_SCHEMA, SszPrimitiveSchemas.BYTES32_SCHEMA),
          SszContainerImpl::new);
  private static final SszSchemaHints HINTS = SszSchemaHints.sszSuperNode(SUPERNODE_DEPTH);

  // 600 elements at most: 38 supernodes, the last of 8 elements, in a data tree with room for 64
  private static final long LIST_LIMIT = 600;
  private static final int LIST_SUPERNODES = 38;

  static Stream<Arguments> packedFields() {
    return Stream.of(
        Arguments.of("bounded list", SszListSchema.create(ELEMENT_SCHEMA, LIST_LIMIT, HINTS), 100),
        Arguments.of("vector", SszVectorSchema.create(ELEMENT_SCHEMA, 40, HINTS), 40),
        Arguments.of(
            "progressive list", SszProgressiveListSchema.create(ELEMENT_SCHEMA, HINTS), 100));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packedFields")
  void appliesEverySupernodeTheDifferWrites(
      final String name,
      final SszCollectionSchema<SszContainerImpl, ?> fieldSchema,
      final int elementCount) {
    final Packed packed = new Packed(fieldSchema, elementCount);

    assertThat(packed.snapshot.supernodes()).isNotEmpty();
    final TreeNode rebuilt =
        TestTreeDiffs.apply(packed.applier, packed.defaultTree, packed.snapshot, packed.source());
    assertThat(rebuilt.hashTreeRoot()).isEqualTo(packed.target.hashTreeRoot());
  }

  @Test
  void progressiveListPacksSupernodesOfADepthPerLevel() {
    // 100 elements: level 1 is one supernode of 4 elements, the levels above have supernodes of 16
    final Packed packed = new Packed(SszProgressiveListSchema.create(ELEMENT_SCHEMA, HINTS), 100);

    assertThat(packed.snapshot.supernodes().stream().map(SupernodeEntry::depth).distinct())
        .containsExactlyInAnyOrder(2, SUPERNODE_DEPTH);
    assertThat(packed.snapshot.supernodes().stream().filter(entry -> entry.depth() == 2))
        .hasSize(1);
  }

  @Test
  void validatesASupernodeWhoseElementsAreTooDeepForAnAbsoluteGIndex() {
    final boolean[] active = new boolean[86];
    active[85] = true;
    final var list = SszProgressiveListSchema.create(ELEMENT_SCHEMA, HINTS);
    final var schema =
        SszContainerSchema.createProgressive(
            "DeepField", active, List.of(NamedSchema.of("packed", list)));
    final TreeDiffApplier applier = new TreeDiffApplier(schema);
    // Group 16 has 32 levels below its root. Its elements are at depth 64 in this container,
    // but its first packed supernode is only at depth 60.
    final long dataRoot = GIndexUtil.gIdxLeftGIndex(schema.getChildGeneralizedIndex(0));
    final long groupRoot = GIndexUtil.gIdxCompose(dataRoot, ProgressiveTreeUtil.spineGIndex(16));
    final long first = groupRoot << (32 - SUPERNODE_DEPTH);
    final SupernodeEntry entry = new SupernodeEntry(0, first, SUPERNODE_DEPTH, Bytes32.ZERO);
    final Bytes content = ELEMENT_SCHEMA.getDefault().sszSerialize();
    assertThatCode(() -> applier.computeSupernodeRoot(entry, content)).doesNotThrowAnyException();
    assertThatThrownBy(() -> applier.computeSupernodeRoot(withGIndex(entry, first - 1), content))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsInAProgressiveListADepthThatAnotherLevelPacks() {
    final Packed packed = new Packed(SszProgressiveListSchema.create(ELEMENT_SCHEMA, HINTS), 100);
    final SupernodeEntry levelOne = packed.firstEntryOfDepth(2);
    final SupernodeEntry levelTwo = packed.firstEntryOfDepth(SUPERNODE_DEPTH);

    // Each depth is one the field packs, at the positions of another level
    packed.assertRejected(withDepth(levelOne, SUPERNODE_DEPTH));
    packed.assertRejected(withDepth(levelTwo, 2));
    packed.assertRejected(withGIndex(levelOne, levelTwo.gIndex()));
    packed.assertRejected(withGIndex(levelTwo, levelOne.gIndex()));
  }

  @Test
  void rejectsInAProgressiveListAPositionPastTheLastElementItCanHold() {
    // 30 elements at most: level 3 starts at element 21, so only its first supernode has elements
    final Packed packed =
        new Packed(SszProgressiveListSchema.create(ELEMENT_SCHEMA, HINTS, 30), 30);
    final SupernodeEntry last =
        packed.snapshot.supernodes().stream()
            .max((a, b) -> Long.compareUnsigned(a.gIndex(), b.gIndex()))
            .orElseThrow();
    assertThat(last.depth()).isEqualTo(SUPERNODE_DEPTH);

    packed.assertAccepted(last);
    packed.assertRejected(withGIndex(last, last.gIndex() + 1));
  }

  @Test
  void rejectsAPositionThatIsNotASupernodeOfTheField() {
    final Packed packed = new Packed(SszListSchema.create(ELEMENT_SCHEMA, LIST_LIMIT, HINTS), 100);
    final SupernodeEntry first = packed.firstEntryOfDepth(SUPERNODE_DEPTH);
    final long fieldGIndex = packed.schema.getChildGeneralizedIndex(PACKED);

    // Above and below the supernodes, the list and its length, another field, the container
    packed.assertRejected(withGIndex(first, first.gIndex() >>> 1));
    packed.assertRejected(withGIndex(first, GIndexUtil.gIdxLeftGIndex(first.gIndex())));
    packed.assertRejected(withGIndex(first, fieldGIndex));
    packed.assertRejected(withGIndex(first, GIndexUtil.gIdxRightGIndex(fieldGIndex)));
    packed.assertRejected(withGIndex(first, packed.schema.getChildGeneralizedIndex(OTHER)));
    packed.assertRejected(withGIndex(first, GIndexUtil.SELF_G_INDEX));
    // The supernode before the first is not of this list
    packed.assertRejected(withGIndex(first, first.gIndex() - 1));
    // No generalized index, and one of the deepest level a tree can have
    packed.assertRejected(withGIndex(first, 0));
    packed.assertRejected(withGIndex(first, -1));
    packed.assertRejected(withGIndex(first, Long.MIN_VALUE));
  }

  @Test
  void rejectsAPositionPastTheLastElementAListCanHold() {
    final Packed packed = new Packed(SszListSchema.create(ELEMENT_SCHEMA, LIST_LIMIT, HINTS), 100);
    final SupernodeEntry first = packed.firstEntryOfDepth(SUPERNODE_DEPTH);
    assertThat((LIST_LIMIT + ELEMENTS_PER_SUPERNODE - 1) / ELEMENTS_PER_SUPERNODE)
        .isEqualTo(LIST_SUPERNODES);

    packed.assertAccepted(withGIndex(first, first.gIndex() + LIST_SUPERNODES - 1));
    // The data tree has these positions, the list has no elements for them
    packed.assertRejected(withGIndex(first, first.gIndex() + LIST_SUPERNODES));
    packed.assertRejected(withGIndex(first, first.gIndex() + 63));
  }

  @Test
  void rejectsAPositionOfAnotherFieldOfTheSameSchema() {
    final Packed packed = new Packed(SszListSchema.create(ELEMENT_SCHEMA, LIST_LIMIT, HINTS), 100);
    final SupernodeEntry first = packed.firstEntryOfDepth(SUPERNODE_DEPTH);

    packed.assertRejected(new SupernodeEntry(OTHER, first.gIndex(), first.depth(), first.hash()));
  }

  private static SupernodeEntry withDepth(final SupernodeEntry entry, final int depth) {
    return new SupernodeEntry(entry.fieldIndex(), entry.gIndex(), depth, entry.hash());
  }

  private static SupernodeEntry withGIndex(final SupernodeEntry entry, final long gIndex) {
    return new SupernodeEntry(entry.fieldIndex(), gIndex, entry.depth(), entry.hash());
  }

  private static List<SszContainerImpl> elements(final int count) {
    final List<SszContainerImpl> elements = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      elements.add(
          ELEMENT_SCHEMA.createFromFieldValues(
              List.of(
                  SszUInt64.of(UInt64.valueOf(i + 1)),
                  SszBytes32.of(Bytes32.leftPad(Bytes.ofUnsignedInt(i + 1))))));
    }
    return elements;
  }

  /**
   * A container of two fields of {@code fieldSchema}, the first holding elements and read from its
   * bytes, as a state loaded from disk, with the snapshot diff that builds it from the default
   * tree.
   */
  private static final class Packed {
    private final Map<Bytes32, Bytes> supernodeStore = new HashMap<>();
    private final SszContainerSchema<SszContainerImpl> schema;
    private final TreeDiffApplier applier;
    private final TreeNode defaultTree;
    private final TreeNode target;
    private final TreeDiff snapshot;

    Packed(final SszCollectionSchema<SszContainerImpl, ?> fieldSchema, final int elementCount) {
      schema = SszContainerSchema.create(List.of(fieldSchema, fieldSchema), SszContainerImpl::new);
      applier = new TreeDiffApplier(schema);
      defaultTree = schema.getDefaultTree();
      target =
          schema
              .sszDeserialize(
                  schema
                      .createFromFieldValues(
                          List.of(
                              fieldSchema.createFromElements(elements(elementCount)),
                              fieldSchema.getDefault()))
                      .sszSerialize())
              .getBackingNode();
      snapshot =
          TreeDiffCodec.deserialize(
              TestTreeDiffs.serialize(
                  new TreeDiffer(schema, IntSet.of(), IntSet.of())
                      .diff(defaultTree, target, supernodeStore::put)));
    }

    SupernodeSource source() {
      return TestTreeDiffs.source(supernodeStore);
    }

    /** The entry of {@code depth} at the first position, in the order of the tree. */
    SupernodeEntry firstEntryOfDepth(final int depth) {
      return snapshot.supernodes().stream()
          .filter(entry -> entry.fieldIndex() == PACKED && entry.depth() == depth)
          .min((a, b) -> Long.compareUnsigned(a.gIndex(), b.gIndex()))
          .orElseThrow();
    }

    void assertAccepted(final SupernodeEntry entry) {
      assertThatCode(() -> apply(entry)).doesNotThrowAnyException();
    }

    void assertRejected(final SupernodeEntry entry) {
      assertThatThrownBy(() -> apply(entry))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Field %d has no supernode of depth %d at gIndex %d",
              entry.fieldIndex(), entry.depth(), entry.gIndex());
    }

    private TreeNode apply(final SupernodeEntry entry) {
      return TestTreeDiffs.apply(
          applier,
          defaultTree,
          new TreeDiff(List.of(), List.of(entry), List.of(), List.of(), List.of(), List.of()),
          source());
    }
  }
}
