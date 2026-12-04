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

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.ssz.RandomSszDataGenerator;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchemaHints;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafNode;
import tech.pegasys.teku.infrastructure.ssz.tree.SszNodeTemplate;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;

/**
 * Diffs of a tree that holds a supernode which is no packed node of a list: a value read out of an
 * element of a packed list and put somewhere else as it is. Reading a value of more than one chunk
 * out of a packed element returns a supernode of depth 0, and so does reading the element.
 *
 * <p>Run on two elements, as what the differ unpacks depends on the padding of the value: one whose
 * tree and key have a leaf of padding, one where both have a branch of padding too.
 */
class TreeDifferSupernodeViewTest {

  private static final int PACKED = 0;
  private static final int QUEUE = 1;
  private static final int KEY = 0;
  private static final int AMOUNT = 2;
  private static final long MAX_LENGTH = 1L << 20;
  private static final SszNodeTemplate UINT64_TEMPLATE =
      SszNodeTemplate.createFromType(SszPrimitiveSchemas.UINT64_SCHEMA);

  enum Element {
    /**
     * Three fields in four leaf positions, the last a leaf of padding, and a key of two chunks, as
     * a validator or a pending deposit has.
     */
    WITH_A_LEAF_OF_PADDING(
        SszByteVectorSchema.create(48),
        SszPrimitiveSchemas.BYTES32_SCHEMA,
        SszPrimitiveSchemas.UINT64_SCHEMA),
    /**
     * Five fields in eight leaf positions and a key of five chunks in eight: in both the sixth is a
     * leaf of padding and the last two are a branch of padding, which holds none of the bytes.
     */
    WITH_A_BRANCH_OF_PADDING(
        SszByteVectorSchema.create(160),
        SszPrimitiveSchemas.BYTES32_SCHEMA,
        SszPrimitiveSchemas.UINT64_SCHEMA,
        SszPrimitiveSchemas.UINT64_SCHEMA,
        SszPrimitiveSchemas.UINT64_SCHEMA);

    private final SszContainerSchema<SszContainerImpl> schema;

    Element(final SszSchema<?>... fields) {
      this.schema = SszContainerSchema.create(List.of(fields), SszContainerImpl::new);
    }
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void storesAValueReadFromAPackedElementAsLeaves(final Element element) {
    final Trees trees = new Trees(element);
    final SszContainerImpl queued = trees.elementWithKey(trees.packedElement(0).get(KEY));
    assertThat(queued.getBackingNode().get(trees.elementSchema.getChildGeneralizedIndex(KEY)))
        .isInstanceOfSatisfying(
            SszSuperNode.class, superNode -> assertThat(superNode.packsElements()).isFalse());
    final TreeNode target = trees.withQueue(queued);

    final TreeDiff diff = trees.diff(trees.base, target);

    assertThat(diff.supernodes()).isEmpty();
    assertThat(trees.supernodeStore).isEmpty();
    trees.assertRebuilds(trees.base, diff, target);
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void storesAPackedElementPutIntoAnotherListAsLeaves(final Element element) {
    final Trees trees = new Trees(element);
    final SszContainerImpl queued = trees.packedElement(1);
    assertThat(queued.getBackingNode()).isInstanceOf(SszSuperNode.class);
    final TreeNode target = trees.withQueue(queued);

    final TreeDiff diff = trees.diff(trees.base, target);

    assertThat(diff.supernodes()).isEmpty();
    assertThat(trees.supernodeStore).isEmpty();
    trees.assertRebuilds(trees.base, diff, target);
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void storesNothingForAValueTheBaseHoldsAsLeaves(final Element element) {
    final Trees trees = new Trees(element);
    final SszContainerImpl read = trees.elementWithKey(trees.packedElement(0).get(KEY));
    final SszContainerImpl madeAnew = trees.elementSchema.sszDeserialize(read.sszSerialize());
    final TreeNode withLeaves = trees.withQueue(madeAnew);
    final TreeNode withSupernode = trees.withQueue(read);

    assertThat(trees.diff(withLeaves, withSupernode)).isEqualTo(TestTreeDiffs.EMPTY);
    // The other way the walk has no branch of the base to compare with and writes the leaves again
    trees.assertRebuilds(withSupernode, trees.diff(withSupernode, withLeaves), withLeaves);
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void storesAValueReplacedByAnotherReadFromAPackedElement(final Element element) {
    final Trees trees = new Trees(element);
    final TreeNode before = trees.withQueue(trees.elementWithKey(trees.packedElement(0).get(KEY)));
    final TreeNode after = trees.withQueue(trees.elementWithKey(trees.packedElement(1).get(KEY)));

    final TreeDiff diff = trees.diff(before, after);

    assertThat(diff.supernodes()).isEmpty();
    trees.assertRebuilds(before, diff, after);
    // And on a base rebuilt from its diff, which holds leaves where the differ saw a supernode
    final TreeNode rebuiltBefore =
        TestTreeDiffs.apply(
            trees.applier,
            trees.base,
            trees.diff(trees.base, before),
            TestTreeDiffs.source(trees.supernodeStore));
    trees.assertRebuilds(rebuiltBefore, diff, after);
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void storesAValueOfOneLeafHeldAsASupernodeAsThatLeaf(final Element element) {
    final Trees trees = new Trees(element);
    final SszContainerImpl plain = trees.random.randomData(trees.elementSchema);
    final long amountGIndex = trees.elementSchema.getChildGeneralizedIndex(AMOUNT);
    final Bytes amount = ((LeafNode) plain.getBackingNode().get(amountGIndex)).getData();
    // Nothing that reads a tree returns a supernode for one leaf: it is built here
    final SszSuperNode view = new SszSuperNode(0, UINT64_TEMPLATE, amount);
    final TreeNode target =
        trees.withQueue(
            trees.elementSchema.createFromBackingNode(
                plain.getBackingNode().updated(amountGIndex, view)));

    final TreeDiff diff = trees.diff(trees.base, target);

    assertThat(diff.supernodes()).isEmpty();
    assertThat(trees.supernodeStore).isEmpty();
    // The eight bytes, not a chunk of 32
    assertThat(diff.leaves()).extracting(LeafEntry::data).contains(amount);
    trees.assertRebuilds(trees.base, diff, trees.withQueue(plain));
  }

  @ParameterizedTest
  @EnumSource(Element.class)
  void keepsStoringThePackedNodesOfAListAsSupernodes(final Element element) {
    final Trees trees = new Trees(element);
    final TreeDiff snapshot = trees.diff(trees.schema.getDefaultTree(), trees.base);

    assertThat(snapshot.supernodes()).isNotEmpty();
    // Nothing of the packed elements is a leaf: the only one is the length of their list
    assertThat(snapshot.leaves())
        .extracting(LeafEntry::gIndex)
        .containsExactly(GIndexUtil.gIdxRightGIndex(trees.schema.getChildGeneralizedIndex(PACKED)));
    trees.assertRebuilds(trees.schema.getDefaultTree(), snapshot, trees.base);
  }

  /**
   * A container of a list packed into supernodes, as the validators are, and a list that is not,
   * with its differ, its applier and the supernodes the differ stored.
   */
  private static class Trees {
    private final RandomSszDataGenerator random = new RandomSszDataGenerator(new Random(7), 6);
    private final Map<Bytes32, Bytes> supernodeStore = new HashMap<>();
    private final SszContainerSchema<SszContainerImpl> elementSchema;
    private final SszListSchema<SszContainerImpl, ?> queueSchema;
    private final SszContainerSchema<SszContainerImpl> schema;
    private final TreeDiffer differ;
    private final TreeDiffApplier applier;
    private final SszContainerImpl baseContainer;
    private final TreeNode base;

    Trees(final Element element) {
      elementSchema = element.schema;
      final SszListSchema<SszContainerImpl, ?> packedSchema =
          SszListSchema.create(elementSchema, MAX_LENGTH, SszSchemaHints.sszSuperNode(2));
      queueSchema = SszListSchema.create(elementSchema, MAX_LENGTH);
      schema = SszContainerSchema.create(List.of(packedSchema, queueSchema), SszContainerImpl::new);
      differ = new TreeDiffer(schema, IntSet.of(), IntSet.of());
      applier = new TreeDiffApplier(schema);
      // Read from its bytes, as a state loaded from disk: six packed elements and an empty queue
      baseContainer =
          schema.sszDeserialize(
              schema
                  .createFromFieldValues(
                      List.of(random.randomData(packedSchema), queueSchema.getDefault()))
                  .sszSerialize());
      base = baseContainer.getBackingNode();
    }

    SszContainerImpl packedElement(final int index) {
      final SszList<SszContainerImpl> packed = baseContainer.getAny(PACKED);
      return packed.get(index);
    }

    /** A new element holding {@code key} as it is, tree included. */
    SszContainerImpl elementWithKey(final SszData key) {
      final SszContainerImpl other = random.randomData(elementSchema);
      final List<SszData> fields = new ArrayList<>();
      for (int field = 0; field < elementSchema.getFieldsCount(); field++) {
        fields.add(field == KEY ? key : other.get(field));
      }
      return elementSchema.createFromFieldValues(fields);
    }

    /** The base with {@code element}, tree included, as the only one of its queue. */
    TreeNode withQueue(final SszContainerImpl element) {
      return base.updated(
          schema.getChildGeneralizedIndex(QUEUE),
          queueSchema.createFromElements(List.of(element)).getBackingNode());
    }

    /** The diff as a reader gets it: encoded and decoded. */
    TreeDiff diff(final TreeNode from, final TreeNode to) {
      return TreeDiffCodec.deserialize(
          TestTreeDiffs.serialize(differ.diff(from, to, supernodeStore::put)));
    }

    void assertRebuilds(final TreeNode from, final TreeDiff diff, final TreeNode expected) {
      final TreeNode rebuilt =
          TestTreeDiffs.apply(applier, from, diff, TestTreeDiffs.source(supernodeStore));
      assertThat(rebuilt.hashTreeRoot()).isEqualTo(expected.hashTreeRoot());
      assertThat(schema.createFromBackingNode(rebuilt).sszSerialize())
          .isEqualTo(schema.createFromBackingNode(expected).sszSerialize());
    }
  }
}
