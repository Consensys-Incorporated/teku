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

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Semaphore;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import tech.pegasys.teku.infrastructure.ssz.schema.SszCollectionSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSuperNodeLayout;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.BranchNode;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil.NodeRelation;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafNode;
import tech.pegasys.teku.infrastructure.ssz.tree.SszNodeTemplate;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeUpdates;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeUtil;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.DeltaEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.PatchEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.ZeroedEntry;

/**
 * Applies a {@link TreeDiff} produced by {@link TreeDiffer} to a base tree of the same container
 * schema. Applying a diff taken against {@code schema.getDefaultTree()} rebuilds a snapshot.
 *
 * <p>Diffs are applied as a chain ({@link #startChain}). The entries of each diff other than its
 * deltas are applied in the order copied, zeroed, supernodes and patches, leaves; copy sources and
 * patched supernodes are read from the tree the diff applies to. Within each section the updates
 * are grouped by tree depth, since {@link TreeUpdates} rejects mixed depths, and applied deepest
 * first. Delta sections are folded per field and written when the chain is finished.
 *
 * <p>An entry is applied only at the gIndex of a field of the schema or below one, and a supernode
 * only where its field packs one of its depth; a diff with an entry anywhere else is rejected. The
 * positions below a field are otherwise not checked against what the field holds: an entry
 * misplaced there is left for a caller's check of the root of the result to find.
 *
 * <p>The supernodes a diff references are loaded from the {@link SupernodeSource} passed with each
 * application, all those of one diff in one {@link SupernodeSource#loadAll} call. A supernode is
 * stored under its hash tree root, but a rebuilt supernode is not given that root: like every other
 * node it has none until one is computed over the tree, from its content. A caller that checks the
 * root of the result against the root it expects therefore checks the content of every supernode
 * too, at the cost of hashing it. An applier holds no per-application state and can be shared by
 * any number of sources.
 */
public final class TreeDiffApplier {

  /**
   * The rebuilt supernodes from which a chain hashes them in parallel when it is finished; fewer
   * are left to whoever first asks the root of the result.
   */
  static final int PARALLEL_HASH_THRESHOLD = 64;

  /**
   * The chunks the rebuilt supernodes are hashed in: half the threads the common pool gives a
   * parallel stream, the calling thread among them, and at least two. On a common pool of one
   * worker the two are the caller and that worker, which is the whole of it. The size of the common
   * pool is read once: it is set when the JVM starts and nothing here changes it afterwards.
   */
  private static final int PARALLEL_HASH_CHUNKS =
      Math.max(2, (ForkJoinPool.getCommonPoolParallelism() + 1) / 2);

  /**
   * Held by the one chain that is hashing its supernodes in parallel. A chain finished meanwhile
   * leaves its own to whoever first asks the root of its result, so that no more than {@link
   * #PARALLEL_HASH_CHUNKS} threads do this hashing however many chains are applied at a time.
   */
  static final Semaphore PARALLEL_HASH_PERMIT = new Semaphore(1);

  /** The elements of a collection have {@code int} indices, so it holds no more than this. */
  private static final long MAX_ELEMENT_COUNT = 1L << 31;

  private final SszContainerSchema<?> schema;

  /** The gIndexes of the fields of the schema, and the depths they are at, each once. */
  private final LongSet fieldGIndices = new LongOpenHashSet();

  private final int[] fieldDepths;

  public TreeDiffApplier(final SszContainerSchema<?> schema) {
    this.schema = schema;
    final IntSet depths = new IntOpenHashSet();
    for (int fieldIndex = 0; fieldIndex < schema.getFieldsCount(); fieldIndex++) {
      final long fieldGIndex = schema.getChildGeneralizedIndex(fieldIndex);
      fieldGIndices.add(fieldGIndex);
      depths.add(GIndexUtil.gIdxGetDepth(fieldGIndex));
    }
    this.fieldDepths = depths.toIntArray();
  }

  /** Replaces the uint64 list field {@code fieldIndex} of {@code tree} by {@code values}. */
  private TreeNode applyDeltaValues(
      final TreeNode tree, final int fieldIndex, final long[] values) {
    final TreeNode listNode = PackedUInt64Lists.write(uint64ListSchema(fieldIndex), values);
    return tree.updated(schema.getChildGeneralizedIndex(fieldIndex), listNode);
  }

  /** The values of the uint64 list field {@code fieldIndex} of {@code tree}. */
  private long[] readDeltaValues(final TreeNode tree, final int fieldIndex) {
    return PackedUInt64Lists.read(
        uint64ListSchema(fieldIndex), tree.get(schema.getChildGeneralizedIndex(fieldIndex)));
  }

  /**
   * Starts applying a chain of diffs to {@code base}, each diff taken against the result of the
   * previous one; a single diff is a chain of one. Delta sections compose: they are folded into one
   * value array per field and each such field is built once, by {@link ChainApplication#finish()},
   * instead of once per diff. A folded field starts from its values in {@code base}, which can be
   * any tree of the schema, a live state's included. The supernodes of every diff of the chain are
   * loaded from {@code source}.
   */
  public ChainApplication startChain(final TreeNode base, final SupernodeSource source) {
    return new ChainApplication(base, source);
  }

  /**
   * Applies the sections of {@code diff} other than its deltas to {@code base}, leaving the delta
   * fields of {@code base} as they are for the chain application folding them. Every supernode it
   * builds is put in {@code rebuilt}, by gIndex.
   */
  private TreeNode applySectionsExceptDeltas(
      final TreeNode base,
      final TreeDiff diff,
      final SupernodeSource source,
      final Long2ObjectMap<SszSuperNode> rebuilt) {
    TreeNode tree = base;

    final UpdatesByDepth copied = new UpdatesByDepth();
    for (final CopiedEntry entry : diff.copied()) {
      copied.put(entry.targetGIndex(), base.get(entry.sourceGIndex()));
    }
    tree = copied.applyTo(tree);

    final UpdatesByDepth zeroed = new UpdatesByDepth();
    for (final ZeroedEntry entry : diff.zeroed()) {
      final TreeNode zeroTree = TreeUtil.ZERO_TREES_BY_ROOT.get(entry.zeroRoot());
      if (zeroTree == null) {
        throw new IllegalArgumentException("Not a zero tree root: " + entry.zeroRoot());
      }
      zeroed.put(entry.gIndex(), zeroTree);
    }
    tree = zeroed.applyTo(tree);

    final UpdatesByDepth superNodes = new UpdatesByDepth();
    final Map<Bytes32, Bytes> loaded = loadSupernodes(diff.supernodes(), source);
    for (final SupernodeEntry entry : diff.supernodes()) {
      final Bytes ssz = loaded.get(entry.hash());
      if (ssz == null) {
        throw new MissingSupernodeException(entry.hash());
      }
      final SszSuperNode node = referencedSupernode(entry, ssz);
      superNodes.put(entry.gIndex(), node);
      rebuilt.put(entry.gIndex(), node);
    }
    for (final PatchEntry entry : diff.patches()) {
      final SszSuperNode node = patchedSupernode(base, entry);
      superNodes.put(entry.gIndex(), node);
      rebuilt.put(entry.gIndex(), node);
    }
    tree = superNodes.applyTo(tree);

    final UpdatesByDepth leaves = new UpdatesByDepth();
    for (final LeafEntry entry : diff.leaves()) {
      leaves.put(entry.gIndex(), LeafNode.create(entry.data()));
    }
    return leaves.applyTo(tree);
  }

  /**
   * The supernode {@code entry} makes of the supernode at its gIndex in {@code base}. Like that of
   * a referenced supernode, its root is computed from its content when first needed.
   *
   * @throws IllegalArgumentException when {@code base} holds no supernode of the entry's depth
   *     there, the entry would shrink it or its elements do not have the field's element size
   */
  private SszSuperNode patchedSupernode(final TreeNode base, final PatchEntry entry) {
    final SszNodeTemplate template = supernodeTemplate(entry.fieldIndex());
    final int elementSize = template.getSszLength();
    if (entry.elementSize() != elementSize) {
      throw new IllegalArgumentException(
          "Patch at gIndex "
              + entry.gIndex()
              + " has elements of "
              + entry.elementSize()
              + " bytes but field "
              + entry.fieldIndex()
              + " has elements of "
              + elementSize);
    }
    if (!(base.get(entry.gIndex()) instanceof SszSuperNode baseSuperNode)
        || baseSuperNode.getDepth() != entry.depth()) {
      throw new IllegalArgumentException(
          "Patch at gIndex "
              + entry.gIndex()
              + " has no base supernode of depth "
              + entry.depth()
              + " to patch");
    }
    final Bytes baseData = baseSuperNode.getData();
    // The element count fits in an int, the bytes of that many elements need not
    final long size = (long) entry.elementCount() * elementSize;
    if (size > VarInts.MAX_ARRAY_LENGTH) {
      throw new IllegalArgumentException(
          "Patch at gIndex "
              + entry.gIndex()
              + " has "
              + entry.elementCount()
              + " elements of "
              + elementSize
              + " bytes, too many to build");
    }
    if (size < baseData.size()) {
      throw new IllegalArgumentException(
          "Patch at gIndex "
              + entry.gIndex()
              + " shrinks its base supernode of "
              + baseData.size()
              + " bytes to "
              + entry.elementCount()
              + " elements");
    }
    final MutableBytes data = MutableBytes.create((int) size);
    baseData.copyTo(data, 0);
    for (int i = 0; i < entry.elementIndices().size(); i++) {
      entry
          .elements()
          .slice(i * elementSize, elementSize)
          .copyTo(data, entry.elementIndices().getInt(i) * elementSize);
    }
    return new SszSuperNode(entry.depth(), template, data);
  }

  private SszUInt64ListSchema<?> uint64ListSchema(final int fieldIndex) {
    if (schema.getChildSchema(checkFieldIndex(fieldIndex))
        instanceof SszUInt64ListSchema<?> listSchema) {
      return listSchema;
    }
    throw new IllegalArgumentException("Field " + fieldIndex + " is not a uint64 list");
  }

  /**
   * The hash tree root of {@code ssz} as the content of the supernode {@code entry} references,
   * computed from the content. A store holding the content under {@code entry.hash()} is consistent
   * exactly when the two are equal.
   *
   * @throws IllegalArgumentException when {@code ssz} cannot be the content of such a supernode
   */
  public Bytes32 computeSupernodeRoot(final SupernodeEntry entry, final Bytes ssz) {
    return referencedSupernode(entry, ssz).hashTreeRoot();
  }

  /**
   * The supernode {@code entry} references, holding {@code ssz}. Its root is computed from its
   * content when first needed, never taken from the entry.
   *
   * <p>The field of the entry must pack a supernode of the entry's depth at the entry's gIndex: the
   * supernode of elements the field can hold, in a group of its layout that has supernodes of that
   * depth. A supernode anywhere else, or of another depth there, is not part of a tree of the
   * schema. Hashing a supernode also takes time that doubles with each level of its depth, whatever
   * it holds, so a depth the field does not pack must not reach one.
   *
   * @throws IllegalArgumentException when the field of the entry packs no supernode of the entry's
   *     depth at the entry's gIndex, or {@code ssz} is not a whole number of elements or more than
   *     such a supernode holds
   */
  private SszSuperNode referencedSupernode(final SupernodeEntry entry, final Bytes ssz) {
    final int fieldIndex = checkFieldIndex(entry.fieldIndex());
    if (!(schema.getChildSchema(fieldIndex) instanceof SszCollectionSchema<?, ?> collectionSchema)
        || !packsSupernodeAt(
            collectionSchema,
            schema.getChildGeneralizedIndex(fieldIndex),
            entry.gIndex(),
            entry.depth())) {
      throw new IllegalArgumentException(
          "Field "
              + fieldIndex
              + " has no supernode of depth "
              + entry.depth()
              + " at gIndex "
              + entry.gIndex());
    }
    return new SszSuperNode(entry.depth(), collectionSchema.getSupernodeElementTemplate(), ssz);
  }

  /**
   * Whether {@code collectionSchema}, the schema of the field at {@code fieldGIndex}, packs a
   * supernode of {@code depth} at {@code gIndex}.
   */
  private static boolean packsSupernodeAt(
      final SszCollectionSchema<?, ?> collectionSchema,
      final long fieldGIndex,
      final long gIndex,
      final int depth) {
    final Optional<SszSuperNodeLayout> maybeLayout = collectionSchema.getSuperNodeLayout();
    final long elementLimit = Math.min(collectionSchema.getMaxLength(), MAX_ELEMENT_COUNT);
    if (maybeLayout.isEmpty() || elementLimit <= 0 || depth <= 0) {
      // The elements of a group of depth 0 have nodes of their own
      return false;
    }
    final SszSuperNodeLayout layout = maybeLayout.get();
    final int lastGroup = layout.groupOf((int) (elementLimit - 1));
    for (int group = 0; group <= lastGroup; group++) {
      if (layout.superNodeDepth(group) != depth) {
        continue;
      }
      final long groupStart = layout.groupStart(group);
      final long groupEnd = group < lastGroup ? layout.groupStart(group + 1) : elementLimit;
      // The supernodes of a group are side by side at one level of the tree: the group has one at
      // every gIndex from that of its first element to that of the last it can hold
      final long first = supernodeGIndex(collectionSchema, fieldGIndex, groupStart, depth);
      final long last = supernodeGIndex(collectionSchema, fieldGIndex, groupEnd - 1, depth);
      if (Long.compareUnsigned(gIndex, first) >= 0 && Long.compareUnsigned(gIndex, last) <= 0) {
        return true;
      }
    }
    return false;
  }

  /**
   * The gIndex of the supernode of {@code depth} holding the element {@code elementIndex} of the
   * field at {@code fieldGIndex}: the node {@code depth} levels above the element.
   */
  private static long supernodeGIndex(
      final SszCollectionSchema<?, ?> collectionSchema,
      final long fieldGIndex,
      final long elementIndex,
      final int depth) {
    // The absolute supernode index can fit even when the absolute element index does not.
    final long relativeSupernode =
        collectionSchema.getChildGeneralizedIndex(elementIndex) >>> depth;
    return GIndexUtil.gIdxCompose(fieldGIndex, relativeSupernode);
  }

  private static Map<Bytes32, Bytes> loadSupernodes(
      final List<SupernodeEntry> entries, final SupernodeSource source) {
    if (entries.isEmpty()) {
      return Map.of();
    }
    final Set<Bytes32> hashes = new LinkedHashSet<>();
    entries.forEach(entry -> hashes.add(entry.hash()));
    return source.loadAll(hashes);
  }

  private SszNodeTemplate supernodeTemplate(final int fieldIndex) {
    return supernodeTemplate(schema, checkFieldIndex(fieldIndex))
        .orElseThrow(
            () -> new IllegalArgumentException("Field " + fieldIndex + " is not a collection"));
  }

  /**
   * The template of the supernode elements of the field {@code fieldIndex} of {@code schema}, empty
   * when that field is not a collection.
   */
  static Optional<SszNodeTemplate> supernodeTemplate(
      final SszContainerSchema<?> schema, final int fieldIndex) {
    return schema.getChildSchema(fieldIndex) instanceof SszCollectionSchema<?, ?> collectionSchema
        ? Optional.of(collectionSchema.getSupernodeElementTemplate())
        : Optional.empty();
  }

  /**
   * Checks that every entry of {@code diff} other than its supernodes and deltas is at the gIndex
   * of a field or below one, a copied entry at both its gIndexes. A supernode entry is checked
   * against the layout of its field when it is applied, and a delta entry names its field.
   */
  private void checkEntryPositions(final TreeDiff diff) {
    for (final CopiedEntry entry : diff.copied()) {
      checkAtOrBelowField(entry.targetGIndex());
      checkAtOrBelowField(entry.sourceGIndex());
    }
    for (final ZeroedEntry entry : diff.zeroed()) {
      checkAtOrBelowField(entry.gIndex());
    }
    for (final PatchEntry entry : diff.patches()) {
      checkAtOrBelowField(entry.gIndex());
    }
    for (final LeafEntry entry : diff.leaves()) {
      checkAtOrBelowField(entry.gIndex());
    }
  }

  /**
   * Checks that {@code gIndex} is that of a field of the schema or of a node below one, the only
   * positions an entry of a diff addresses: the nodes above the fields are made of them, and any
   * other is no node of a tree of the schema. An entry elsewhere would otherwise be applied, to be
   * found only by a caller that checks the root of the result. What a field holds below its gIndex
   * is not checked here.
   */
  private void checkAtOrBelowField(final long gIndex) {
    if (gIndex >= 1) {
      final int depth = GIndexUtil.gIdxGetDepth(gIndex);
      for (final int fieldDepth : fieldDepths) {
        if (fieldDepth <= depth && fieldGIndices.contains(gIndex >>> (depth - fieldDepth))) {
          return;
        }
      }
    }
    throw new IllegalArgumentException(
        "Diff entry at gIndex " + gIndex + " is not at or below a field");
  }

  private int checkFieldIndex(final int fieldIndex) {
    if (fieldIndex < 0 || fieldIndex >= schema.getFieldsCount()) {
      throw new IllegalArgumentException("Invalid field index " + fieldIndex);
    }
    return fieldIndex;
  }

  /**
   * A chain of diffs being applied with folded delta sections; see {@link #startChain}. Not
   * thread-safe.
   *
   * <p>A diff's delta entries are folded into the pending values of their fields, in place, and its
   * other sections are applied at once. A diff with another entry addressing a delta field (pending
   * or its own) would observe or overwrite values not yet written, so it is rejected; {@link
   * TreeDiffer} never produces one. After a diff fails to apply, the application is not to be used
   * further.
   */
  public final class ChainApplication {
    private final Int2ObjectMap<long[]> pending = new Int2ObjectLinkedOpenHashMap<>();
    private final SupernodeSource source;

    /**
     * The supernodes this chain built, by gIndex, so that one a later diff rebuilds replaces the
     * earlier, which is no longer in the tree. One whose place a later diff zeroes or copies over
     * stays here and is hashed for nothing: no walk of the result looks for those.
     */
    private final Long2ObjectMap<SszSuperNode> rebuiltSupernodes = new Long2ObjectOpenHashMap<>();

    private TreeNode tree;
    private int listBuilds;
    private boolean finished;

    private ChainApplication(final TreeNode base, final SupernodeSource source) {
      this.tree = base;
      this.source = source;
    }

    /** Applies the next diff of the chain. */
    public void apply(final TreeDiff diff) {
      checkNotFinished();
      checkEntryPositions(diff);
      final IntSet fields = new IntOpenHashSet();
      for (final DeltaEntry entry : diff.deltas()) {
        if (!fields.add(entry.fieldIndex())) {
          throw new IllegalArgumentException(
              "Duplicate update at gIndex " + schema.getChildGeneralizedIndex(entry.fieldIndex()));
        }
      }
      checkNoEntryAddressesDeltaFields(diff);
      for (final DeltaEntry entry : diff.deltas()) {
        final int fieldIndex = entry.fieldIndex();
        final long[] current = pending.get(fieldIndex);
        // The pending values, or those just read, belong to this chain: folded over in place
        pending.put(
            fieldIndex,
            UInt64DeltaCodec.applyInPlace(
                current != null ? current : readDeltaValues(tree, fieldIndex),
                entry.encodedDeltas()));
      }
      tree = applySectionsExceptDeltas(tree, diff, source, rebuiltSupernodes);
    }

    /**
     * Writes the folded delta fields and returns the tree of the last diff applied. The roots of
     * the supernodes the chain rebuilt are computed here, on part of the common pool, when there
     * are many and no other chain is doing the same: they are most of the hashing a root check of
     * the result takes.
     */
    public TreeNode finish() {
      checkNotFinished();
      finished = true;
      writePending();
      hashRebuiltSupernodes();
      return tree;
    }

    /**
     * Hashes the rebuilt supernodes in {@link #PARALLEL_HASH_CHUNKS} chunks. One chunk is one task,
     * so no more threads than chunks hash at a time and the rest of the common pool is left to its
     * other users. One chain does this at a time, see {@link #PARALLEL_HASH_PERMIT}.
     */
    private void hashRebuiltSupernodes() {
      if (rebuiltSupernodes.size() >= PARALLEL_HASH_THRESHOLD
          && PARALLEL_HASH_PERMIT.tryAcquire()) {
        try {
          final List<SszSuperNode> nodes = List.copyOf(rebuiltSupernodes.values());
          final int chunkSize = (nodes.size() + PARALLEL_HASH_CHUNKS - 1) / PARALLEL_HASH_CHUNKS;
          IntStream.range(0, PARALLEL_HASH_CHUNKS)
              .parallel()
              .forEach(
                  chunk ->
                      nodes
                          .subList(
                              Math.min(chunk * chunkSize, nodes.size()),
                              Math.min((chunk + 1) * chunkSize, nodes.size()))
                          // A lambda, not a method reference: resolving the reference needs the
                          // Sha256 overload's parameter type, which this module does not depend on
                          .forEach(node -> node.hashTreeRoot()));
        } finally {
          PARALLEL_HASH_PERMIT.release();
        }
      }
      rebuiltSupernodes.clear();
    }

    /**
     * The uint64 lists built so far: one per folded field. Read by tests, to pin that a chain
     * builds each list once however many links it has.
     */
    int listBuilds() {
      return listBuilds;
    }

    private void writePending() {
      for (final Int2ObjectMap.Entry<long[]> entry : pending.int2ObjectEntrySet()) {
        tree = applyDeltaValues(tree, entry.getIntKey(), entry.getValue());
        listBuilds++;
      }
      pending.clear();
    }

    private void checkNoEntryAddressesDeltaFields(final TreeDiff diff) {
      final LongList deltaFieldGIndices = new LongArrayList();
      pending.keySet().forEach((final int field) -> deltaFieldGIndices.add(fieldGIndex(field)));
      diff.deltas().forEach(entry -> deltaFieldGIndices.add(fieldGIndex(entry.fieldIndex())));
      if (deltaFieldGIndices.isEmpty()) {
        return;
      }
      diff.forEachGIndex(
          gIndex -> {
            for (int i = 0; i < deltaFieldGIndices.size(); i++) {
              final NodeRelation relation =
                  GIndexUtil.gIdxCompare(gIndex, deltaFieldGIndices.getLong(i));
              if (relation != NodeRelation.LEFT && relation != NodeRelation.RIGHT) {
                throw new IllegalArgumentException(
                    "Diff entry at gIndex "
                        + gIndex
                        + " addresses delta field gIndex "
                        + deltaFieldGIndices.getLong(i)
                        + ", which a chain application cannot fold");
              }
            }
          });
    }

    private long fieldGIndex(final int fieldIndex) {
      return schema.getChildGeneralizedIndex(checkFieldIndex(fieldIndex));
    }

    private void checkNotFinished() {
      if (finished) {
        throw new IllegalStateException("Chain application already finished");
      }
    }
  }

  /** Updates keyed by depth, then gIndex, so each depth becomes one ordered {@link TreeUpdates}. */
  private static final class UpdatesByDepth {
    private final NavigableMap<Integer, NavigableMap<Long, TreeNode>> byDepth = new TreeMap<>();

    private void put(final long gIndex, final TreeNode node) {
      final TreeNode previous =
          byDepth
              .computeIfAbsent(GIndexUtil.gIdxGetDepth(gIndex), __ -> new TreeMap<>())
              .put(gIndex, node);
      if (previous != null) {
        throw new IllegalArgumentException("Duplicate update at gIndex " + gIndex);
      }
    }

    private TreeNode applyTo(final TreeNode tree) {
      TreeNode result = tree;
      for (final Map.Entry<Integer, NavigableMap<Long, TreeNode>> depthUpdates :
          byDepth.descendingMap().entrySet()) {
        final NavigableMap<Long, TreeNode> updates = depthUpdates.getValue();
        result = expandNonBranchAncestors(result, updates.keySet(), depthUpdates.getKey());
        result =
            result.updated(
                new TreeUpdates(
                    new ArrayList<>(updates.keySet()), new ArrayList<>(updates.values())));
      }
      return result;
    }

    /**
     * Replaces any non-branch node on the path to one of {@code gIndices} (all at {@code depth})
     * with a zero tree reaching that depth, since {@link TreeUpdates} cannot descend through a
     * leaf. This happens where the target holds a branch over a leaf of the base, such as a list
     * element appended over the zero leaf of an empty list's data tree. The differ emits such a
     * branch with no base to compare against, so its entries cover every position below the leaf
     * and the placeholder zero tree is entirely overwritten once all sections are applied.
     */
    private static TreeNode expandNonBranchAncestors(
        final TreeNode tree, final Iterable<Long> gIndices, final int depth) {
      TreeNode result = tree;
      for (final long gIndex : gIndices) {
        TreeNode node = result;
        for (int ancestorDepth = 0; ancestorDepth < depth; ancestorDepth++) {
          if (node instanceof BranchNode branch) {
            final boolean right = ((gIndex >>> (depth - ancestorDepth - 1)) & 1) == 1;
            node = right ? branch.right() : branch.left();
          } else {
            final int height = depth - ancestorDepth;
            result =
                result.updated(
                    gIndex >>> height,
                    TreeUtil.createDefaultTree(1L << height, LeafNode.EMPTY_LEAF));
            break;
          }
        }
      }
      return result;
    }
  }
}
