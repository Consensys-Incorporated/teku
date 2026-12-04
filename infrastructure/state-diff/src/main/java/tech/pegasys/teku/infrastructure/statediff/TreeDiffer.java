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

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongMaps;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.schema.ListSchemaUtil;
import tech.pegasys.teku.infrastructure.ssz.schema.SszCollectionSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.BranchNode;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafDataNode;
import tech.pegasys.teku.infrastructure.ssz.tree.SszNodeTemplate;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeUtil;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.DeltaEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.PatchEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.ZeroedEntry;

/**
 * Computes the {@link TreeDiff} between two trees of the same container schema by comparing cached
 * hashes along changed paths. Nothing is serialized: both trees are expected to be hashed already.
 *
 * <p>Per container field: a delta field (a packed uint64 list) is emitted as element deltas; a
 * field whose new subtree equals the base subtree of another field of the same schema is emitted as
 * a copy (list rotation); anything else is walked. The walk emits a zeroed entry for a subtree that
 * is the zero tree, a patch or a supernode reference for an {@link SszSuperNode} that packs
 * elements, the data of any other leaf, and recurses into branches. A supernode that packs none
 * (see {@link SszSuperNode#packsElements()}) is one value held as bytes, and is walked as the
 * branches and leaves it stands for.
 *
 * <p>A front shift field is a list or vector the differ checks for elements that moved towards its
 * front. The walk compares two trees position by position, so to it a list that lost its first
 * element changed in every position, and it emits every element again although none is new. When
 * the target is exactly the base less its first elements, followed by anything, the walk of the
 * field instead stops at each element left and emits it as a copy of its subtree in the base, two
 * generalized indexes whatever the size of the element, or as nothing when the base holds an equal
 * element at that position. The appended elements, the vacated end and the length are walked as for
 * other fields.
 *
 * <p>What this stores well, at one copy per element left:
 *
 * <ul>
 *   <li>a queue consumed from its front, whether or not elements were appended at its end;
 *   <li>a window: a vector whose first elements leave, whose other elements move down by as many
 *       positions and whose end is filled again;
 *   <li>large elements above all, since the copy takes the place of every leaf of the element.
 * </ul>
 *
 * <p>What it does not help. Each of these is diffed by the plain walk, correctly but position by
 * position:
 *
 * <ul>
 *   <li>elements that moved towards the end (an insertion at the front), were removed from the
 *       middle or were reordered;
 *   <li>a shift in which any of the elements left changed as well, because the shift is found only
 *       when all of them equal the base's. A window whose entries are written while they wait is
 *       such a field;
 *   <li>a field that only grew, was emptied or was replaced, where nothing is left to copy.
 * </ul>
 *
 * <p>A list of basic values or one with a supernode layout has no tree node per element and cannot
 * be a front shift field; the constructor rejects it.
 *
 * <p>The two declarations commit to different things. A delta field is part of the format: it is
 * written as a delta entry, whatever its values did, and a chain that holds a delta entry for a
 * field rejects a later diff writing that field any other way (see {@link
 * TreeDiffApplier.ChainApplication}). Between two diffs of a chain a field may thus become a delta
 * field but may not stop being one. A front shift field is a hint: it is written with the entries
 * of any other field, a copy only for an element found equal to one of the base, and exactly as a
 * field that is not declared when no shift is found, which includes a shift the differ gives up
 * looking for (see {@link #FRONT_SHIFT_COMPARISONS_PER_ELEMENT}). An applier knows nothing of it,
 * and diffs made with and without it apply in one chain.
 *
 * <p>A changed supernode whose base is a non-empty supernode of the same depth, and which has at
 * least as many elements, is compared element by element and emitted as a patch of the changed and
 * appended elements when that takes fewer bytes than a whole reference: the reference's 32-byte
 * hash plus the supernode's content, which the reference adds to the supernode store. Otherwise,
 * and always for a snapshot (its base, a default tree, holds no non-empty supernode), the supernode
 * is emitted as a whole reference and its bytes handed to the supernode sink.
 *
 * <p>Equal roots do not imply equal trees. A leaf's root is its data zero-padded to 32 bytes and a
 * supernode's root ignores trailing zero elements, so appending a zero element to a packed list or
 * resetting a list to zeros can leave a data subtree's root unchanged while the leaf data lengths
 * the schema reads and serializes do change. A subtree is therefore skipped outright only when the
 * base and target hold the very same node instance, which is the common case for state trees
 * derived from one another. A pair with equal roots but distinct instances is walked without
 * hashing and only leaves whose data length differs are emitted, so the applier reproduces the
 * target's exact leaf data rather than just its root.
 */
public final class TreeDiffer {

  /**
   * The element comparisons spent looking for the shift of a front shift field, per element of the
   * base. A base of distinct elements takes at most two each: one for each shift that fails at its
   * first element, and one for each element left. Equal elements in a row take more, as a shift
   * between two of them fails only where they end, and without a limit as many as the square of
   * their number.
   */
  private static final int FRONT_SHIFT_COMPARISONS_PER_ELEMENT = 16;

  private final SszContainerSchema<?> schema;
  private final IntSet deltaFieldIndices;
  private final IntSet frontShiftFieldIndices;
  private final long[] fieldGIndices;
  private final int[][] copySourceCandidates;

  public TreeDiffer(
      final SszContainerSchema<?> schema,
      final IntSet deltaFieldIndices,
      final IntSet frontShiftFieldIndices) {
    this.schema = schema;
    this.deltaFieldIndices = IntSets.unmodifiable(new IntOpenHashSet(deltaFieldIndices));
    this.frontShiftFieldIndices = IntSets.unmodifiable(new IntOpenHashSet(frontShiftFieldIndices));
    final int fieldCount = schema.getFieldsCount();
    this.frontShiftFieldIndices.forEach(
        (final int fieldIndex) -> {
          if (fieldIndex < 0
              || fieldIndex >= fieldCount
              || !(schema.getChildSchema(fieldIndex)
                  instanceof SszCollectionSchema<?, ?> collection)
              || collection.getElementSchema().isPrimitive()
              || collection.getSuperNodeLayout().isPresent()) {
            throw new IllegalArgumentException(
                "Front shift field "
                    + fieldIndex
                    + " is not a list or vector of element nodes of "
                    + schema);
          }
        });
    this.deltaFieldIndices.forEach(
        (final int fieldIndex) -> {
          if (fieldIndex < 0
              || fieldIndex >= fieldCount
              || !(schema.getChildSchema(fieldIndex) instanceof SszUInt64ListSchema<?>)) {
            throw new IllegalArgumentException(
                "Delta field " + fieldIndex + " is not a uint64 list field of " + schema);
          }
        });
    this.fieldGIndices = new long[fieldCount];
    this.copySourceCandidates = new int[fieldCount][];
    for (int i = 0; i < fieldCount; i++) {
      fieldGIndices[i] = schema.getChildGeneralizedIndex(i);
      copySourceCandidates[i] = sameSchemaFields(i);
    }
  }

  /**
   * Fields that may serve as copy sources for field {@code fieldIndex}. Only fields of an equal
   * schema qualify, so a copied subtree always has the leaf layout the target field expects. Delta
   * fields never do: a chain application folds their values and cannot serve them as a copy source.
   */
  private int[] sameSchemaFields(final int fieldIndex) {
    final SszSchema<?> fieldSchema = schema.getChildSchema(fieldIndex);
    return IntStream.range(0, schema.getFieldsCount())
        .filter(
            j ->
                j != fieldIndex
                    && !deltaFieldIndices.contains(j)
                    && schema.getChildSchema(j).equals(fieldSchema))
        .toArray();
  }

  @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
  public TreeDiff diff(
      final TreeNode base, final TreeNode target, final BiConsumer<Bytes32, Bytes> sink) {
    final Collector collector = new Collector(sink);
    for (int fieldIndex = 0; fieldIndex < fieldGIndices.length; fieldIndex++) {
      final long fieldGIndex = fieldGIndices[fieldIndex];
      final TreeNode baseNode = base.get(fieldGIndex);
      final TreeNode targetNode = target.get(fieldGIndex);
      if (baseNode == targetNode) {
        continue;
      }
      final Bytes32 targetRoot = targetNode.hashTreeRoot();
      final boolean sameRoot = baseNode.hashTreeRoot().equals(targetRoot);
      if (deltaFieldIndices.contains(fieldIndex)) {
        // Equal roots mean equal values, and the applier rebuilds delta fields from values alone
        if (!sameRoot) {
          collector.deltas.add(deltaEntry(fieldIndex, baseNode, targetNode));
        }
        continue;
      }
      if (!sameRoot) {
        final int copySource = findCopySource(base, fieldIndex, targetNode, targetRoot);
        if (copySource >= 0) {
          collector.copied.add(new CopiedEntry(fieldGIndex, fieldGIndices[copySource]));
          continue;
        }
        if (frontShiftFieldIndices.contains(fieldIndex)) {
          collector.diffFrontShift(fieldIndex, fieldGIndex, baseNode, targetNode);
          continue;
        }
      }
      collector.diffSubtree(fieldIndex, fieldGIndex, baseNode, targetNode);
    }
    return collector.toTreeDiff();
  }

  private DeltaEntry deltaEntry(
      final int fieldIndex, final TreeNode baseNode, final TreeNode targetNode) {
    final SszUInt64ListSchema<?> listSchema =
        (SszUInt64ListSchema<?>) schema.getChildSchema(fieldIndex);
    return new DeltaEntry(
        fieldIndex,
        UInt64DeltaCodec.encode(
            PackedUInt64Lists.read(listSchema, baseNode),
            PackedUInt64Lists.read(listSchema, targetNode)));
  }

  private int findCopySource(
      final TreeNode base,
      final int fieldIndex,
      final TreeNode targetNode,
      final Bytes32 targetRoot) {
    for (final int candidate : copySourceCandidates[fieldIndex]) {
      final TreeNode candidateNode = base.get(fieldGIndices[candidate]);
      if (candidateNode.hashTreeRoot().equals(targetRoot)
          && sameLeafData(candidateNode, targetNode)) {
        return candidate;
      }
    }
    return -1;
  }

  /**
   * By how many positions the elements of {@code baseElements} moved towards the front to make
   * {@code targetElements}: the fewest first elements to drop for which the target starts with all
   * the base elements after them, compared by root and leaf data; 0 when nothing moved or none of
   * the base is left. Also 0 when the search takes more than {@link
   * #FRONT_SHIFT_COMPARISONS_PER_ELEMENT} comparisons per base element: the field is then diffed as
   * one that is not declared, which costs bytes but is as correct.
   */
  private static int shiftedBy(
      final List<TreeNode> baseElements, final List<TreeNode> targetElements) {
    final int baseCount = baseElements.size();
    long comparisonsLeft = (long) FRONT_SHIFT_COMPARISONS_PER_ELEMENT * baseCount;
    for (int shift = Math.max(0, baseCount - targetElements.size()); shift < baseCount; shift++) {
      int kept = 0;
      while (shift + kept < baseCount) {
        if (comparisonsLeft-- == 0) {
          return 0;
        }
        if (!sameElement(baseElements.get(shift + kept), targetElements.get(kept))) {
          break;
        }
        kept++;
      }
      if (shift + kept == baseCount) {
        return shift;
      }
    }
    return 0;
  }

  private static List<TreeNode> elements(
      final SszCollectionSchema<?, ?> collectionSchema, final TreeNode collection) {
    final int length =
        collectionSchema instanceof SszVectorSchema<?, ?> vectorSchema
            ? vectorSchema.getLength()
            : ListSchemaUtil.getLength(collection);
    final List<TreeNode> elements = new ArrayList<>(length);
    for (int i = 0; i < length; i++) {
      elements.add(collection.get(collectionSchema.getChildGeneralizedIndex(i)));
    }
    return elements;
  }

  private static boolean sameElement(final TreeNode a, final TreeNode b) {
    return a.hashTreeRoot().equals(b.hashTreeRoot()) && sameLeafData(a, b);
  }

  /**
   * Whether two trees already known to share a root also hold leaves of the same data length, and
   * hence the same data. Shared instances answer immediately.
   */
  @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
  private static boolean sameLeafData(final TreeNode a, final TreeNode b) {
    if (a == b) {
      return true;
    }
    if (a instanceof SszSuperNode superA) {
      return b instanceof SszSuperNode superB
          && superA.getDepth() == superB.getDepth()
          && superA.getData().size() == superB.getData().size();
    }
    if (a instanceof LeafDataNode leafA) {
      return b instanceof LeafDataNode leafB
          && !(b instanceof SszSuperNode)
          && leafA.getData().size() == leafB.getData().size();
    }
    return a instanceof BranchNode branchA
        && b instanceof BranchNode branchB
        && sameLeafData(branchA.left(), branchB.left())
        && ((hasSharedChildren(branchA) && hasSharedChildren(branchB))
            || sameLeafData(branchA.right(), branchB.right()));
  }

  /**
   * Whether {@code node} carries exactly the data of the canonical zero tree {@code zeroTree}: same
   * shape down to leaves without data. A subtree holding zero-valued data leaves (a list reset to
   * zeros) hashes the same but must not be replaced by data-less leaves, so it is walked instead.
   * An empty {@link SszSuperNode} only pads a list beyond its length and counts as zero.
   */
  @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
  private static boolean isZeroTree(final TreeNode node, final TreeNode zeroTree) {
    if (node == zeroTree) {
      return true;
    }
    if (node instanceof SszSuperNode superNode) {
      return superNode.getData().isEmpty();
    }
    if (zeroTree instanceof BranchNode zeroBranch) {
      return node instanceof BranchNode branch
          && isZeroTree(branch.left(), zeroBranch.left())
          && ((hasSharedChildren(branch) && hasSharedChildren(zeroBranch))
              || isZeroTree(branch.right(), zeroBranch.right()));
    }
    return node instanceof LeafDataNode leaf && leaf.getData().isEmpty();
  }

  /**
   * Whether both sides of {@code branch} are one node instance. Zero trees and other trees built by
   * sharing (list padding, default vectors) are, and checking such a side once instead of twice
   * keeps the walks over them linear in depth rather than in leaf count.
   */
  @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
  private static boolean hasSharedChildren(final BranchNode branch) {
    return branch.left() == branch.right();
  }

  /**
   * The patch turning {@code baseNode} into {@code target}, the nodes at {@code gIndex} of field
   * {@code fieldIndex}, or {@code null} when a whole reference to {@code target} is the cheaper
   * entry or a patch cannot express the change (no base supernode, another depth, an empty or a
   * longer base).
   */
  private PatchEntry patch(
      final int fieldIndex, final long gIndex, final TreeNode baseNode, final SszSuperNode target) {
    if (!(baseNode instanceof SszSuperNode base)) {
      return null;
    }
    final Bytes baseData = base.getData();
    final Bytes targetData = target.getData();
    final Optional<SszNodeTemplate> template =
        TreeDiffApplier.supernodeTemplate(schema, fieldIndex);
    if (base.getDepth() != target.getDepth()
        || target.getDepth() > PatchEntry.MAX_DEPTH
        || baseData.isEmpty()
        || targetData.size() < baseData.size()
        || template.isEmpty()) {
      return null;
    }
    final int elementSize = template.get().getSszLength();
    if (baseData.size() % elementSize != 0 || targetData.size() % elementSize != 0) {
      return null;
    }
    final int baseCount = baseData.size() / elementSize;
    final int targetCount = targetData.size() / elementSize;
    // Both entries carry a gIndex and a depth; a reference adds its hash and the content it stores
    final long referenceBytes = (long) Bytes32.SIZE + targetData.size();
    long patchBytes = TreeDiffCodec.patchEntryBytes(elementSize, targetCount);
    final byte[] baseBytes = baseData.toArrayUnsafe();
    final byte[] targetBytes = targetData.toArrayUnsafe();
    final IntList written = new IntArrayList();
    int previous = -1;
    for (int i = 0; i < targetCount; i++) {
      final int from = i * elementSize;
      final int to = from + elementSize;
      if (i < baseCount && Arrays.equals(baseBytes, from, to, targetBytes, from, to)) {
        continue;
      }
      patchBytes += TreeDiffCodec.patchElementBytes(i - previous - 1, elementSize);
      if (patchBytes >= referenceBytes) {
        return null;
      }
      written.add(i);
      previous = i;
    }
    final byte[] elements = new byte[written.size() * elementSize];
    for (int i = 0; i < written.size(); i++) {
      System.arraycopy(
          targetBytes, written.getInt(i) * elementSize, elements, i * elementSize, elementSize);
    }
    return new PatchEntry(
        fieldIndex,
        gIndex,
        target.getDepth(),
        targetCount,
        elementSize,
        written,
        Bytes.wrap(elements));
  }

  private final class Collector {
    private final BiConsumer<Bytes32, Bytes> sink;
    private final List<LeafEntry> leaves = new ArrayList<>();
    private final List<SupernodeEntry> supernodes = new ArrayList<>();
    private final List<PatchEntry> patches = new ArrayList<>();
    private final List<ZeroedEntry> zeroed = new ArrayList<>();
    private final List<CopiedEntry> copied = new ArrayList<>();
    private final List<DeltaEntry> deltas = new ArrayList<>();

    /**
     * While a front shift field found shifted is walked: the generalized index in the base of each
     * element left, by its generalized index in the target. Empty otherwise.
     */
    private Long2LongMap movedElementSources = Long2LongMaps.EMPTY_MAP;

    private Collector(final BiConsumer<Bytes32, Bytes> sink) {
      this.sink = sink;
    }

    /**
     * Emits the entries that turn {@code baseNode}, the front shift field {@code fieldIndex} at
     * {@code gIndex}, into {@code targetNode}: the walk of the field, told where in the base each
     * element left sits when the elements moved, so that it emits those as copies.
     */
    private void diffFrontShift(
        final int fieldIndex,
        final long gIndex,
        final TreeNode baseNode,
        final TreeNode targetNode) {
      final SszCollectionSchema<?, ?> collectionSchema =
          (SszCollectionSchema<?, ?>) schema.getChildSchema(fieldIndex);
      final List<TreeNode> baseElements = elements(collectionSchema, baseNode);
      final int shift = shiftedBy(baseElements, elements(collectionSchema, targetNode));
      if (shift > 0) {
        final Long2LongMap sources = new Long2LongOpenHashMap(baseElements.size() - shift);
        for (int i = shift; i < baseElements.size(); i++) {
          sources.put(
              GIndexUtil.gIdxCompose(gIndex, collectionSchema.getChildGeneralizedIndex(i - shift)),
              GIndexUtil.gIdxCompose(gIndex, collectionSchema.getChildGeneralizedIndex(i)));
        }
        movedElementSources = sources;
      }
      diffSubtree(fieldIndex, gIndex, baseNode, targetNode);
      movedElementSources = Long2LongMaps.EMPTY_MAP;
    }

    /**
     * Emits the entries that turn {@code baseNode} into {@code targetNode} at {@code gIndex}, where
     * the two are distinct instances. {@code baseNode} is {@code null} when the base has no
     * matching branch at this position, in which case the whole target subtree is emitted.
     */
    private void diffSubtree(
        final int fieldIndex,
        final long gIndex,
        final TreeNode baseNode,
        final TreeNode targetNode) {
      final long movedFrom = movedElementSources.get(gIndex);
      if (movedFrom != 0) {
        // No generalized index is 0, the value a map returns for a key it does not hold
        if (baseNode == null || !sameElement(baseNode, targetNode)) {
          copied.add(new CopiedEntry(gIndex, movedFrom));
        }
        return;
      }
      final Bytes32 targetRoot = targetNode.hashTreeRoot();
      final boolean sameRoot = baseNode != null && baseNode.hashTreeRoot().equals(targetRoot);
      final TreeNode zeroTree = TreeUtil.ZERO_TREES_BY_ROOT.get(targetRoot);
      if (zeroTree != null && isZeroTree(targetNode, zeroTree)) {
        if (!sameRoot || !isZeroTree(baseNode, zeroTree)) {
          zeroed.add(new ZeroedEntry(gIndex, targetRoot));
        }
      } else if (targetNode instanceof SszSuperNode superNode) {
        if (!sameRoot || !sameLeafData(baseNode, targetNode)) {
          if (!superNode.packsElements()) {
            // One value held as bytes, which may have been read out of another field. An applier
            // reads the content of a supernode entry as elements of the list of the entry's
            // field, which this value need not be, and one value kept packed saves nothing: it is
            // walked as the branches and leaves it stands for
            diffSubtree(fieldIndex, gIndex, baseNode, superNode.unpacked());
            return;
          }
          final PatchEntry patch = patch(fieldIndex, gIndex, baseNode, superNode);
          if (patch != null) {
            patches.add(patch);
          } else {
            supernodes.add(
                new SupernodeEntry(fieldIndex, gIndex, superNode.getDepth(), targetRoot));
            sink.accept(targetRoot, superNode.getData());
          }
        }
      } else if (targetNode instanceof LeafDataNode leaf) {
        if (!sameRoot || !sameLeafData(baseNode, targetNode)) {
          leaves.add(new LeafEntry(gIndex, leaf.getData()));
        }
      } else if (targetNode instanceof BranchNode targetBranch) {
        final BranchNode baseBranch = baseNode instanceof BranchNode branch ? branch : null;
        diffChild(
            fieldIndex,
            GIndexUtil.gIdxLeftGIndex(gIndex),
            baseBranch == null ? null : baseBranch.left(),
            targetBranch.left());
        diffChild(
            fieldIndex,
            GIndexUtil.gIdxRightGIndex(gIndex),
            baseBranch == null ? null : baseBranch.right(),
            targetBranch.right());
      } else {
        throw new IllegalArgumentException(
            "Unsupported tree node type " + targetNode.getClass().getName() + " at " + gIndex);
      }
    }

    @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
    private void diffChild(
        final int fieldIndex, final long gIndex, final TreeNode baseChild, final TreeNode target) {
      if (baseChild != target) {
        diffSubtree(fieldIndex, gIndex, baseChild, target);
      }
    }

    private TreeDiff toTreeDiff() {
      return new TreeDiff(leaves, supernodes, patches, zeroed, copied, deltas);
    }
  }
}
