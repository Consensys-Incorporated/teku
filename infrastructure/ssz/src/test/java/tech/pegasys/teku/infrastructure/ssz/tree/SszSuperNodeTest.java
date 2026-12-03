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

package tech.pegasys.teku.infrastructure.ssz.tree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;

class SszSuperNodeTest {

  private static final SszNodeTemplate UINT64_TEMPLATE =
      SszNodeTemplate.createFromType(SszPrimitiveSchemas.UINT64_SCHEMA);

  /**
   * Five fields take eight leaf positions. The sixth is a leaf of padding, the last two a branch of
   * padding: neither holds any of the bytes.
   */
  private static final SszContainerSchema<SszContainerImpl> FIVE_FIELDS_SCHEMA =
      SszContainerSchema.create(
          List.of(
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.BYTES32_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA),
          SszContainerImpl::new);

  private static final SszNodeTemplate FIVE_FIELDS_TEMPLATE =
      SszNodeTemplate.createFromType(FIVE_FIELDS_SCHEMA);
  private static final long PADDING_LEAF = 0b1101;
  private static final long PADDING_BRANCH = 0b111;

  private final SszSuperNode superNode =
      new SszSuperNode(2, UINT64_TEMPLATE, Bytes.random(3 * Long.BYTES));
  private final SszSuperNode replacement =
      new SszSuperNode(2, UINT64_TEMPLATE, Bytes.random(4 * Long.BYTES));

  @Test
  void exposesDepth() {
    assertThat(superNode.getDepth()).isEqualTo(2);
  }

  @Test
  void packsElementsByItsDepthWhateverItHolds() {
    assertThat(superNode.packsElements()).isTrue();
    assertThat(new SszSuperNode(2, UINT64_TEMPLATE, Bytes.random(Long.BYTES)).packsElements())
        .isTrue();
    assertThat(new SszSuperNode(2, UINT64_TEMPLATE, Bytes.EMPTY).packsElements()).isTrue();
    assertThat(new SszSuperNode(0, UINT64_TEMPLATE, Bytes.random(Long.BYTES)).packsElements())
        .isFalse();
  }

  @Test
  void updatedAtSelfReturnsNewNode() {
    assertThat(superNode.updated(GIndexUtil.SELF_G_INDEX, replacement)).isSameAs(replacement);
  }

  @Test
  void batchUpdateThroughParentReplacesWholeNode() {
    final TreeNode parent = BranchNode.create(superNode, LeafNode.EMPTY_LEAF);

    final TreeNode updated =
        parent.updated(
            new TreeUpdates(List.of(GIndexUtil.LEFT_CHILD_G_INDEX), List.of(replacement)));

    assertThat(updated.get(GIndexUtil.LEFT_CHILD_G_INDEX)).isSameAs(replacement);
    assertThat(updated.hashTreeRoot())
        .isEqualTo(BranchNode.create(replacement, LeafNode.EMPTY_LEAF).hashTreeRoot());
  }

  @Test
  void rejectsReadAboveTheElements() {
    // The left half of the four element positions: two elements, not a node of either
    assertThatThrownBy(() -> superNode.get(GIndexUtil.LEFT_CHILD_G_INDEX))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("above the elements");
    assertThatThrownBy(
            () ->
                new SszSuperNode(2, FIVE_FIELDS_TEMPLATE, Bytes.random(elementsSize(3)))
                    .get(GIndexUtil.RIGHT_CHILD_G_INDEX))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("above the elements");
  }

  @Test
  void rejectsUpdateAboveTheElements() {
    final TreeUpdates aboveElements =
        new TreeUpdates(List.of(GIndexUtil.LEFT_CHILD_G_INDEX), List.of(LeafNode.EMPTY_LEAF));

    assertThatThrownBy(() -> superNode.updated(aboveElements))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("above the elements");
  }

  @Test
  void readsAndUpdatesAtTheElements() {
    final long secondElement = GIndexUtil.gIdxChildGIndex(GIndexUtil.SELF_G_INDEX, 1, 2);
    final LeafNode newValue = LeafNode.create(Bytes.random(Long.BYTES));

    final TreeNode updated = superNode.updated(secondElement, newValue);

    assertThat(((LeafNode) superNode.get(secondElement)).getData())
        .isEqualTo(superNode.getData().slice(Long.BYTES, Long.BYTES));
    assertThat(((LeafNode) updated.get(secondElement)).getData()).isEqualTo(newValue.getData());
  }

  @Test
  void knownRootIsReturnedWithoutHashing() {
    final Bytes32 seeded = Bytes32.fromHexString("0x01");

    final SszSuperNode node =
        SszSuperNode.createWithKnownRoot(2, UINT64_TEMPLATE, superNode.getData(), seeded);

    assertThat(node.hashTreeRoot()).isEqualTo(seeded);
    assertThat(node.getData()).isEqualTo(superNode.getData());
  }

  @Test
  void knownRootOfContentEqualsLazilyComputedRoot() {
    final Bytes ssz = superNode.getData();
    final Bytes32 computed = new SszSuperNode(2, UINT64_TEMPLATE, ssz).hashTreeRoot();

    final SszSuperNode node = SszSuperNode.createWithKnownRoot(2, UINT64_TEMPLATE, ssz, computed);

    assertThat(node.hashTreeRoot()).isEqualTo(computed);
    assertThat(BranchNode.create(node, LeafNode.EMPTY_LEAF).hashTreeRoot())
        .isEqualTo(BranchNode.create(superNode, LeafNode.EMPTY_LEAF).hashTreeRoot());
  }

  @Test
  void readsEveryNodeOfAPackedElementIncludingItsPadding() {
    final int elementSize = FIVE_FIELDS_TEMPLATE.getSszLength();
    final Bytes ssz = Bytes.random(3 * elementSize);
    final SszSuperNode packed = new SszSuperNode(2, FIVE_FIELDS_TEMPLATE, ssz);

    for (int element = 0; element < 3; element++) {
      final TreeNode expected =
          FIVE_FIELDS_SCHEMA
              .sszDeserialize(ssz.slice(element * elementSize, elementSize))
              .getBackingNode();
      final long elementGIndex = GIndexUtil.gIdxChildGIndex(GIndexUtil.SELF_G_INDEX, element, 2);
      // Every node of the element: its root, three levels of branches and eight leaf positions
      for (long gIndex = 1; gIndex < 16; gIndex++) {
        assertThat(packed.get(GIndexUtil.gIdxCompose(elementGIndex, gIndex)).hashTreeRoot())
            .describedAs("node %s of element %s", Long.toBinaryString(gIndex), element)
            .isEqualTo(expected.get(gIndex).hashTreeRoot());
      }
    }
  }

  @Test
  void readsPaddingAsOrdinaryNodes() {
    final SszSuperNode element =
        new SszSuperNode(
            0, FIVE_FIELDS_TEMPLATE, Bytes.random(FIVE_FIELDS_TEMPLATE.getSszLength()));

    assertThat(element.get(PADDING_LEAF)).isEqualTo(LeafNode.EMPTY_LEAF);
    // A supernode cannot hold a branch that has no bytes: it is the one of the template
    assertThat(element.get(PADDING_BRANCH))
        .isInstanceOf(BranchNode.class)
        .isNotInstanceOf(SszSuperNode.class);
    assertThat(element.get(PADDING_BRANCH).hashTreeRoot())
        .isEqualTo(TreeUtil.ZERO_TREES[1].hashTreeRoot());
    // And so is what is read through the branch above it, which holds the last field
    assertThat(element.get(0b11).get(0b11).hashTreeRoot())
        .isEqualTo(TreeUtil.ZERO_TREES[1].hashTreeRoot());
  }

  @Test
  void unpacksAValueOfOneLeafAsALeafOfItsBytes() {
    final Bytes ssz = Bytes.random(Long.BYTES);

    final TreeNode unpacked = new SszSuperNode(0, UINT64_TEMPLATE, ssz).unpacked();

    // The eight bytes, not a chunk of 32: a padded leaf has the same root and other bytes
    assertThat(unpacked)
        .isInstanceOfSatisfying(LeafNode.class, leaf -> assertThat(leaf.getData()).isEqualTo(ssz));
  }

  @Test
  void unpacksAValueOfSeveralLeavesAsTheNodesOfItsSchema() {
    final Bytes ssz = Bytes.random(FIVE_FIELDS_TEMPLATE.getSszLength());
    final TreeNode expected = FIVE_FIELDS_SCHEMA.sszDeserialize(ssz).getBackingNode();

    final TreeNode unpacked = new SszSuperNode(0, FIVE_FIELDS_TEMPLATE, ssz).unpacked();

    assertThat(unpacked.hashTreeRoot()).isEqualTo(expected.hashTreeRoot());
    // Branches down to the eight leaf positions, each a leaf of the same bytes
    for (long gIndex = 1; gIndex < 8; gIndex++) {
      assertThat(unpacked.get(gIndex))
          .describedAs("node %s", Long.toBinaryString(gIndex))
          .isInstanceOf(BranchNode.class)
          .isNotInstanceOf(SszSuperNode.class);
    }
    for (long gIndex = 8; gIndex < 16; gIndex++) {
      final Bytes expectedData = ((LeafNode) expected.get(gIndex)).getData();
      assertThat(unpacked.get(gIndex))
          .describedAs("leaf %s", Long.toBinaryString(gIndex))
          .isInstanceOfSatisfying(
              LeafNode.class, leaf -> assertThat(leaf.getData()).isEqualTo(expectedData));
    }
    assertThat(FIVE_FIELDS_SCHEMA.createFromBackingNode(unpacked).sszSerialize()).isEqualTo(ssz);
  }

  @Test
  void unpacksAnEmptyValueAsTheEmptyLeaf() {
    assertThat(new SszSuperNode(0, UINT64_TEMPLATE, Bytes.EMPTY).unpacked())
        .isEqualTo(LeafNode.EMPTY_LEAF);
  }

  @Test
  void doesNotUnpackANodeThatPacksElements() {
    assertThatThrownBy(superNode::unpacked).isInstanceOf(IllegalStateException.class);
  }

  private static int elementsSize(final int count) {
    return count * FIVE_FIELDS_TEMPLATE.getSszLength();
  }
}
