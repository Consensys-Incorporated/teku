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

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;

import com.google.common.collect.Iterables;
import com.google.common.collect.Sets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.NodeReader;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffMetrics.SnapshotReason;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffMetrics.WritePhaseNanos;

/**
 * The state diff DAG changes made within one {@link KvStoreCombinedDao.HotUpdater} transaction.
 *
 * <p>Node writes and deletions go to the updater immediately and are mirrored in memory, so later
 * operations of the same transaction see them although the DAO only reads committed data. Supernode
 * reference count changes are accumulated per hash: a node references each distinct supernode hash
 * of its payload once, so a supernode's count is the number of stored nodes whose payload
 * references it.
 *
 * <p>The caller owns the commit. It calls {@link #flushToUpdater()}, commits the updater and, only
 * once that commit has succeeded, calls {@link #publishAfterCommit()}, which makes the base cache
 * entries and the metrics of this transaction visible outside it.
 *
 * <p>If any operation, {@link #flushToUpdater()} included, throws, or the commit fails, the updater
 * must be closed without committing and this transaction discarded with it. That does not undo what
 * reading had already done: base cache hits and misses, reconstruction failures, and the base cache
 * entry of a stored node reconstructed as a diff base.
 *
 * <p>Finalization ({@link #onAnchorFinalized}) is delegated to a {@link FinalizedChainMaintenance},
 * which reads and changes nodes only through this transaction.
 */
public class StateDiffDagTransaction {

  private static final Logger LOG = LogManager.getLogger();

  /** The most supernode counts {@link #checkDeletable} reads at once. */
  private static final int CHECK_COUNTS_BATCH_SIZE = 1024;

  private final StateDiffDag dag;
  private final KvStoreCombinedDao dao;
  private final KvStoreCombinedDao.HotUpdater updater;
  private final NodeReader reader;
  private final FinalizedChainMaintenance maintenance;

  /**
   * The nodes written (present) or deleted (empty) in this transaction by block root, with their
   * three values: what this transaction reads for those roots, whatever is committed.
   */
  private final Map<Bytes32, Optional<NodeValues>> changedNodes = new HashMap<>();

  /**
   * Committed metadata read in this transaction for roots it has not changed, absent ones included,
   * so that a chain walked by several operations is read once. Payloads and reference lists are not
   * kept: each is read when needed.
   */
  private final Map<Bytes32, Optional<Bytes>> committedMeta = new HashMap<>();

  /** Metadata decoded in this transaction, absent ones included. */
  private final Map<Bytes32, Optional<StateDiffNodeMeta>> decodedMeta = new HashMap<>();

  /** SSZ of the supernodes referenced by nodes written in this transaction. */
  private final Map<Bytes32, Bytes> pendingSupernodes = new HashMap<>();

  /** Net reference count change per supernode hash, in first-touched order. */
  private final Map<Bytes32, Long> refCountDeltas = new LinkedHashMap<>();

  /** Lower bound on each stored count, excluding writes undone in this transaction. */
  private final Map<Bytes32, Long> releasesFromStoredNodes = new HashMap<>();

  /**
   * Nodes written in this transaction by root, in the order of their writes. Until {@link
   * #publishAfterCommit}, their state trees are visible within the transaction only, as diff bases
   * of its later nodes and starts of reconstructions.
   */
  private final Map<Bytes32, WrittenNode> writtenNodes = new LinkedHashMap<>();

  // Outcomes of this transaction, counted by publishAfterCommit
  private int deletedNodes;
  private int anchorsCreatedLate;

  /** The supernode changes staged by {@link #flushToUpdater()}, counted after the commit. */
  private SupernodeChanges stagedSupernodeChanges = SupernodeChanges.NONE;

  private Phase phase = Phase.OPEN;

  StateDiffDagTransaction(
      final StateDiffDag dag,
      final KvStoreCombinedDao dao,
      final KvStoreCombinedDao.HotUpdater updater) {
    this.dag = dag;
    this.dao = dao;
    this.updater = updater;
    this.reader =
        new NodeReader() {
          @Override
          public Optional<Bytes> getEncodedMeta(final Bytes32 blockRoot) {
            final Optional<NodeValues> changed = changedNodes.get(blockRoot);
            if (changed != null) {
              return changed.map(NodeValues::meta);
            }
            return committedMeta.computeIfAbsent(blockRoot, dao::getStateDiffNodeMeta);
          }

          @Override
          public Optional<Bytes> getPayload(final Bytes32 blockRoot) {
            final Optional<NodeValues> changed = changedNodes.get(blockRoot);
            if (changed != null) {
              return changed.map(NodeValues::payload);
            }
            return dao.getStateDiffNodePayload(blockRoot);
          }

          @Override
          public Optional<StateDiffNodeMeta> getMeta(final Bytes32 blockRoot) {
            final Optional<StateDiffNodeMeta> decoded = decodedMeta.get(blockRoot);
            if (decoded != null) {
              return decoded;
            }
            // Not memoized when decoding throws, so a later read fails the same way
            final Optional<StateDiffNodeMeta> meta =
                getEncodedMeta(blockRoot).map(encoded -> NodeReader.decodeMeta(blockRoot, encoded));
            decodedMeta.put(blockRoot, meta);
            return meta;
          }

          @Override
          public Map<Bytes32, Bytes> loadAll(final Collection<Bytes32> hashes) {
            final Map<Bytes32, Bytes> loaded = new HashMap<>();
            final List<Bytes32> committed = new ArrayList<>();
            for (final Bytes32 hash : hashes) {
              final Bytes pending = pendingSupernodes.get(hash);
              if (pending != null) {
                loaded.put(hash, pending);
              } else {
                committed.add(hash);
              }
            }
            if (!committed.isEmpty()) {
              loaded.putAll(dao.getStateSupernodes(committed));
            }
            return loaded;
          }
        };
    this.maintenance = new FinalizedChainMaintenance(dag, this);
  }

  /**
   * Writes the node of the checkpoint block {@code blockRoot}, whose post-state is {@code state},
   * serving epochs {@code firstEpoch..lastEpoch}.
   *
   * <p>If a node for {@code blockRoot} already exists, that is if its metadata does, nothing is
   * written: the epochs a node serves are not stored. Otherwise the node's level is the coarsest
   * level of its served epochs; its previous node is the first of {@code ancestorCheckpointRoots}
   * that has a node; its parent is the nearest node reached from the previous node (inclusive)
   * through parent pointers that is a snapshot or has a level at least as coarse. With {@code
   * forceSnapshot}, at the coarsest level (a periodic snapshot), without such a parent, or when the
   * parent's state is from another milestone, the node is a snapshot.
   *
   * <p>A node keeps the level of the epochs it was known to serve when it was first written. If a
   * later block shows that it also serves empty epochs of a coarser level, the node of that level,
   * a periodic snapshot included, is missing. Reconstruction stays correct, but chains can be
   * longer until the next periodic snapshot.
   *
   * @param ancestorCheckpointRoots checkpoint block roots of the ancestors, nearest first
   */
  public void writeNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 firstEpoch,
      final UInt64 lastEpoch,
      final List<Bytes32> ancestorCheckpointRoots,
      final boolean forceSnapshot) {
    checkOpen();
    checkArgument(
        firstEpoch.isLessThanOrEqualTo(lastEpoch),
        "First epoch %s is after last epoch %s",
        firstEpoch,
        lastEpoch);
    writeNode(
        blockRoot,
        state,
        firstEpoch + ".." + lastEpoch,
        dag.levels().maxLevelInRange(firstEpoch, lastEpoch),
        ancestorCheckpointRoots,
        forceSnapshot);
  }

  /**
   * Writes the node of the checkpoint block {@code blockRoot} as {@link #writeNode} does without
   * forcing a snapshot, but writes it as a snapshot, logging at ERROR, when an earlier node's
   * metadata cannot be read or its diff base, an earlier node, cannot be reconstructed. Failing
   * instead would fail block import on every retry; a snapshot reads no earlier node and later
   * nodes chain to it.
   *
   * @param ancestorCheckpointRoots checkpoint block roots of the ancestors, nearest first
   */
  public void writeNodeOrSnapshot(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 firstEpoch,
      final UInt64 lastEpoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    try {
      writeNode(blockRoot, state, firstEpoch, lastEpoch, ancestorCheckpointRoots, false);
    } catch (final StateDiffVerificationException e) {
      // writeNode reads everything it needs before it writes, so nothing of the failed attempt is
      // in the transaction
      LOG.error(
          "Cannot reconstruct the diff base of the state diff node of block {} at slot {}; writing"
              + " it as a snapshot",
          blockRoot,
          state.getSlot(),
          e);
      writeNode(blockRoot, state, firstEpoch, lastEpoch, ancestorCheckpointRoots, true);
    }
  }

  /**
   * Writes the node of {@code blockRoot} at {@code level}, unless it already exists, as {@link
   * #writeNode(Bytes32, BeaconState, UInt64, UInt64, List, boolean)} does. A node whose metadata
   * cannot be decoded exists too: it is left alone, logged at ERROR.
   *
   * @param servedEpochs the epochs the node serves, as {@code first..last}, for the logs only
   * @throws IllegalStateException when this transaction has deleted the node of {@code blockRoot}
   */
  void writeNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final String servedEpochs,
      final int level,
      final List<Bytes32> ancestorCheckpointRoots,
      final boolean forceSnapshot) {
    writeNode(blockRoot, state, servedEpochs, level, ancestorCheckpointRoots, forceSnapshot, false);
  }

  /**
   * Writes the node of {@code blockRoot} at {@code level}, unless it already exists, as {@link
   * #writeNode(Bytes32, BeaconState, String, int, List, boolean)} does without forcing a snapshot,
   * and writes it as a diff only on a parent whose chain loads by metadata down to its snapshot.
   * The parent's chain is walked before its diff base is looked up, so a base served from the cache
   * or from this transaction does not hide a broken link below it.
   *
   * @param servedEpochs the epochs the node serves, as {@code first..last}, for the logs only
   * @throws StateDiffVerificationException when an earlier node's metadata cannot be decoded, a
   *     link of the parent's chain is missing or cannot be decoded, or the diff base cannot be
   *     reconstructed. Nothing of the attempt is in the transaction then
   * @throws IllegalStateException when this transaction has deleted the node of {@code blockRoot}
   */
  void writeNodeOnLoadableChain(
      final Bytes32 blockRoot,
      final BeaconState state,
      final String servedEpochs,
      final int level,
      final List<Bytes32> ancestorCheckpointRoots) {
    writeNode(blockRoot, state, servedEpochs, level, ancestorCheckpointRoots, false, true);
  }

  private void writeNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final String servedEpochs,
      final int level,
      final List<Bytes32> ancestorCheckpointRoots,
      final boolean forceSnapshot,
      final boolean requireLoadableParentChain) {
    checkOpen();
    // Before any work: the write could not be sent anyway
    checkState(
        !isDeleted(blockRoot),
        "Cannot write state diff node %s: this transaction has deleted it, and a delete and a put"
            + " of one key in one batch are refused",
        blockRoot);
    if (hasNode(blockRoot)) {
      try {
        reader.getMeta(blockRoot);
      } catch (final StateDiffVerificationException e) {
        LOG.error(
            "Leaving the state diff node of block {} at slot {} as it is although its metadata"
                + " cannot be decoded",
            blockRoot,
            state.getSlot(),
            e);
      }
      return;
    }

    final long start = System.nanoTime();
    final boolean periodic = dag.levels().isCoarsest(level);
    // A snapshot needs no parent, so no earlier node is read for it: unreadable earlier metadata
    // must not fail a write that does not depend on it
    final Optional<ChainLink> prev =
        forceSnapshot || periodic ? Optional.empty() : findPrev(ancestorCheckpointRoots);
    final Optional<ChainLink> parent = prev.flatMap(link -> resolveParent(link, level));
    final Optional<SnapshotReason> snapshotReason;
    if (forceSnapshot) {
      snapshotReason = Optional.of(SnapshotReason.FORCED);
    } else if (periodic) {
      snapshotReason = Optional.of(SnapshotReason.PERIODIC);
    } else if (parent.isEmpty()) {
      snapshotReason = Optional.of(SnapshotReason.NO_PARENT);
      if (!ancestorCheckpointRoots.isEmpty()) {
        LOG.warn(
            "Writing state diff node {} for epochs {} as a snapshot: no parent node could be"
                + " resolved from its {} ancestor checkpoint roots (previous node {})",
            blockRoot,
            servedEpochs,
            ancestorCheckpointRoots.size(),
            prev.map(link -> link.root().toHexString()).orElse("none"));
      }
    } else if (!dag.support().sameMilestone(state.getSlot(), parent.get().meta().stateSlot())) {
      snapshotReason = Optional.of(SnapshotReason.MILESTONE);
    } else {
      snapshotReason = Optional.empty();
    }
    final boolean snapshot = snapshotReason.isPresent();
    if (!snapshot && requireLoadableParentChain) {
      // Fails on a missing or undecodable link before anything is written
      dag.loadChain(reader, parent.get().root());
    }

    final TreeNode base =
        snapshot
            ? dag.support().schemaFor(state.getSlot()).getDefaultTree()
            : diffBase(parent.get());
    final long walkStart = System.nanoTime();
    final Map<Bytes32, Bytes> referencedSupernodes = new LinkedHashMap<>();
    final TreeDiff diff =
        dag.support()
            .differFor(state.getSlot())
            .diff(base, state.getBackingNode(), referencedSupernodes::putIfAbsent);
    final long encodeStart = System.nanoTime();
    final TreeDiffCodec.Encoded encodedDiff = TreeDiffCodec.encode(diff, 0);

    final long storeStart = System.nanoTime();
    // With no prefix the encoded bytes are the payload, an array of its exact size
    final Bytes payload = encodedDiff.bytes();
    final Bytes refs = StateDiffNodeRefs.canonical(referencedSupernodes.keySet());
    final StateDiffNodeMeta meta =
        new StateDiffNodeMeta(
            state.getSlot(),
            state.hashTreeRoot(),
            level,
            snapshot ? Bytes32.ZERO : parent.get().root(),
            StateDiffNodeRefs.checksum(refs));
    final NodeValues values = new NodeValues(StateDiffNodeMetaCodec.encode(meta), payload, refs);
    putNode(blockRoot, values);
    decodedMeta.put(blockRoot, Optional.of(meta));
    referencedSupernodes.forEach(
        (hash, ssz) -> {
          pendingSupernodes.putIfAbsent(hash, ssz);
          addRefCountDelta(hash, 1);
        });

    final long end = System.nanoTime();

    writtenNodes.put(
        blockRoot,
        new WrittenNode(
            state,
            meta,
            servedEpochs,
            snapshotReason,
            values.size(),
            DiffSectionSizes.of(diff, encodedDiff.sectionBytes()),
            new WritePhaseNanos(
                walkStart - start,
                encodeStart - walkStart,
                storeStart - encodeStart,
                end - storeStart)));
  }

  /**
   * Moves the finalized anchor to {@code anchorRoot} and applies {@code retention}, by the rules of
   * {@link FinalizedChainMaintenance#onAnchorFinalized}.
   *
   * @param anchorState written as the anchor's node when it has none
   * @param anchorEpoch the epoch served by the anchor node when it has to be written
   * @param finalizedAncestorRoots the anchor's ancestors finalized by this move, nearest first,
   *     followed by the previous anchor
   * @param retention the retention rule of the database's mode
   * @throws DatabaseInconsistencyException when the stored nodes are too damaged to finalize on
   */
  public void onAnchorFinalized(
      final Bytes32 anchorRoot,
      final BeaconState anchorState,
      final UInt64 anchorEpoch,
      final List<Bytes32> finalizedAncestorRoots,
      final FinalizedRetention retention) {
    checkOpen();
    maintenance.onAnchorFinalized(
        anchorRoot, anchorState, anchorEpoch, finalizedAncestorRoots, retention);
  }

  /**
   * Every stored node root with its encoded metadata, as this transaction would leave them. Decodes
   * nothing.
   */
  Map<Bytes32, Bytes> scanNodes() {
    final Map<Bytes32, Bytes> nodes = new LinkedHashMap<>();
    try (final Stream<ColumnEntry<Bytes32, Bytes>> stored = dao.streamStateDiffNodeMeta()) {
      stored.forEach(entry -> nodes.put(entry.getKey(), entry.getValue()));
    }
    changedNodes.forEach(
        (blockRoot, values) ->
            values.ifPresentOrElse(
                written -> nodes.put(blockRoot, written.meta()), () -> nodes.remove(blockRoot)));
    return nodes;
  }

  /**
   * Puts the slot index entry of the node of {@code blockRoot}, under the slot of its state, never
   * of its block. A root without metadata has no node and gets no entry.
   *
   * <p>Metadata that cannot be decoded stops the write. Leaving the node out of the index would not
   * only leave its slot unserved: a read by slot takes the nearest entry at or below the slot, so
   * reads would silently start from an older base.
   *
   * @return false when the root has no node
   * @throws DatabaseInconsistencyException when the node's metadata cannot be decoded
   */
  public boolean indexFinalizedNode(final Bytes32 blockRoot) {
    checkOpen();
    final Optional<StateDiffNodeMeta> meta;
    try {
      meta = reader.getMeta(blockRoot);
    } catch (final StateDiffVerificationException e) {
      throw new DatabaseInconsistencyException(
          "Cannot index the state diff node of finalized block "
              + blockRoot
              + " by slot: its metadata cannot be decoded ("
              + e.getMessage()
              + "), so its state slot is unknown and reads by slot would start from an older"
              + " base. Run verify-state-diffs to inspect the database",
          e);
    }
    meta.ifPresent(found -> updater.putStateDiffFinalizedNodeBySlot(found.stateSlot(), blockRoot));
    return meta.isPresent();
  }

  /**
   * Deletes the nodes of {@code blockRoots}, blocks deleted offline, outside a finalization, except
   * those that a node staying in the store is reconstructed from: the anchor's node and the nodes
   * of all other blocks stay, with their chains. A node kept for another one stays until the
   * finalized retention or an offline drain deletes it. Then stages the supernode changes as {@link
   * #flushToUpdater()} does.
   *
   * <p>A supernode whose count would reach zero is first looked for in the reference lists of the
   * nodes that stay, so a count stored too low does not delete data they need. Only those
   * supernodes are checked: a wrong count that stays above zero is left for {@code
   * verify-state-diffs} to report. A node that stays and whose metadata cannot be decoded is not
   * looked at, since its state cannot be rebuilt in any case.
   *
   * @param anchorRoot the root of the finalized checkpoint
   * @throws StateDiffVerificationException when the anchor's chain cannot be loaded
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} and {@link
   *     #flushToUpdater()} do, and when a node that stays references a supernode about to be
   *     deleted, or has a reference list that does not check out
   */
  public void deleteNodesOfBlocksAndFlush(final Bytes32 anchorRoot, final Set<Bytes32> blockRoots) {
    checkOpen();
    final Map<Bytes32, Bytes> nodes = scanNodes();
    final Set<Bytes32> retained =
        dag.retainedRoots(nodes, anchorRoot, Sets.difference(nodes.keySet(), blockRoots));
    for (final Bytes32 root : blockRoots) {
      final Bytes encodedMeta = nodes.get(root);
      if (encodedMeta != null && !retained.contains(root)) {
        deleteNodeWithMeta(root, encodedMeta);
        nodes.remove(root);
      }
    }
    flushToUpdater(supernodes -> checkNotReferenced(supernodes, nodes));
  }

  /**
   * Checks that no node of {@code remainingNodes}, given with their encoded metadata, references
   * one of {@code supernodes}. Reads one reference list at a time, and none without supernodes.
   */
  private void checkNotReferenced(
      final Set<Bytes32> supernodes, final Map<Bytes32, Bytes> remainingNodes) {
    if (supernodes.isEmpty()) {
      return;
    }
    for (final Map.Entry<Bytes32, Bytes> node : remainingNodes.entrySet()) {
      final Bytes32 root = node.getKey();
      final StateDiffNodeMeta meta;
      try {
        meta = NodeReader.decodeMeta(root, node.getValue());
      } catch (final StateDiffVerificationException e) {
        // Its state cannot be rebuilt in any case: it must not stop the recovery
        continue;
      }
      final List<Bytes32> references;
      try {
        references = readReferences(root, meta);
      } catch (final StateDiffVerificationException e) {
        throw new DatabaseInconsistencyException(
            "Cannot delete supernodes: whether the remaining state diff node "
                + root
                + " needs them is unknown, as "
                + e.getMessage()
                + ". Run verify-state-diffs to inspect the database",
            e);
      }
      for (final Bytes32 hash : references) {
        if (supernodes.contains(hash)) {
          throw new DatabaseInconsistencyException(
              "Cannot delete supernode "
                  + hash
                  + ": its reference count would reach zero but the remaining state diff node "
                  + root
                  + " still references it. Run verify-state-diffs to inspect the database");
        }
      }
    }
  }

  /**
   * Deletes the node of {@code blockRoot} if it has one, that is if its metadata exists. Without
   * metadata nothing is read, released or deleted, even when a payload or a reference list is
   * stored under the root.
   *
   * @return whether a node was deleted
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does
   */
  boolean deleteNodeIfStored(final Bytes32 blockRoot) {
    checkOpen();
    if (!hasNode(blockRoot)) {
      return false;
    }
    deleteExistingNode(blockRoot);
    return true;
  }

  /**
   * Deletes the stored node of {@code blockRoot} given its metadata {@code encodedMeta} as the
   * caller has read it, so it is not read again.
   *
   * <p>The metadata must still be the stored one. A finalization passes what its own scan read; the
   * offline drain passes what its scan read before earlier batches committed, which holds only
   * because nothing else writes the database while it runs.
   *
   * @return whether a node was deleted: false when this transaction has deleted it already
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does
   */
  boolean deleteNodeWithMeta(final Bytes32 blockRoot, final Bytes encodedMeta) {
    checkOpen();
    if (!memoizeMeta(blockRoot, encodedMeta)) {
      return false;
    }
    deleteExistingNode(blockRoot);
    return true;
  }

  /**
   * Checks, without changing anything, that the stored nodes {@code nodes} can all be deleted, in
   * one or more transactions: each passes the delete rule, the stored counts cover the references
   * the nodes release together, and no supernode whose count would then reach zero is referenced by
   * one of {@code remainingNodes}. Both are given with their encoded metadata as the caller has
   * read it. Holds one count per released supernode, and no node, so any number of nodes can be
   * checked.
   *
   * @throws DatabaseInconsistencyException as {@link #checkedReferences}, {@link #flushToUpdater()}
   *     and {@link #checkNotReferenced} do
   */
  void checkDeletable(
      final Collection<Map.Entry<Bytes32, Bytes>> nodes, final Map<Bytes32, Bytes> remainingNodes) {
    checkOpen();
    final Map<Bytes32, Long> releases = new HashMap<>();
    for (final Map.Entry<Bytes32, Bytes> node : nodes) {
      checkedReferences(node.getKey(), () -> NodeReader.decodeMeta(node.getKey(), node.getValue()))
          .forEach(hash -> releases.merge(hash, 1L, Long::sum));
    }
    final Set<Bytes32> deletedSupernodes = new HashSet<>();
    for (final List<Bytes32> hashes :
        Iterables.partition(releases.keySet(), CHECK_COUNTS_BATCH_SIZE)) {
      final Map<Bytes32, UInt64> counts = dao.getStateSupernodeRefCounts(hashes);
      for (final Bytes32 hash : hashes) {
        final long released = releases.get(hash);
        final long count =
            checkedCount(hash, Optional.ofNullable(counts.get(hash)), -released, released);
        if (count == released) {
          deletedSupernodes.add(hash);
        }
      }
    }
    checkNotReferenced(deletedSupernodes, remainingNodes);
  }

  /**
   * Records {@code encodedMeta}, just read by the caller, as the committed metadata of {@code
   * blockRoot}, unless this transaction has changed that node.
   *
   * @return whether the node exists as this transaction sees it
   */
  private boolean memoizeMeta(final Bytes32 blockRoot, final Bytes encodedMeta) {
    if (!changedNodes.containsKey(blockRoot)) {
      committedMeta.putIfAbsent(blockRoot, Optional.of(encodedMeta));
    }
    return hasNode(blockRoot);
  }

  /**
   * Deletes the node of {@code blockRoot}, which exists as this transaction sees it, releasing its
   * references. Every path that deletes a node comes here.
   *
   * <p>A node this transaction wrote can be deleted too: every store resolves a put followed by a
   * delete of the same key as deleted, and a supernode only that node referenced is never stored.
   *
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does, before anything of
   *     the node is released or deleted
   */
  private void deleteExistingNode(final Bytes32 blockRoot) {
    releaseReferences(blockRoot);
    setNode(blockRoot, Optional.empty());
    updater.deleteStateDiffNode(blockRoot);
    deletedNodes++;
  }

  private void releaseReferences(final Bytes32 blockRoot) {
    final List<Bytes32> hashes = checkedReferences(blockRoot);
    // A node this transaction has not changed is the one stored before it
    if (!changedNodes.containsKey(blockRoot)) {
      hashes.forEach(hash -> releasesFromStoredNodes.merge(hash, 1L, Long::sum));
    }
    hashes.forEach(hash -> addRefCountDelta(hash, -1));
  }

  /**
   * The delete rule: the supernode hashes the node of {@code blockRoot}, which exists as this
   * transaction sees it, holds one reference each. Reads its metadata and its reference list, never
   * its payload.
   *
   * <p>When the two do not check out, which references the node holds cannot be told without
   * guessing from damaged values, so the write stops rather than releasing or deleting anything of
   * it.
   *
   * @throws DatabaseInconsistencyException when the metadata cannot be decoded, or the reference
   *     list is missing, malformed, or fails the checksum of the metadata
   */
  private List<Bytes32> checkedReferences(final Bytes32 blockRoot) {
    return checkedReferences(
        blockRoot,
        () ->
            reader
                .getMeta(blockRoot)
                .orElseThrow(
                    () ->
                        new IllegalStateException(
                            "No state diff node " + blockRoot + " to delete")));
  }

  private List<Bytes32> checkedReferences(
      final Bytes32 blockRoot, final Supplier<StateDiffNodeMeta> metaReader) {
    final StateDiffNodeMeta meta;
    try {
      meta = metaReader.get();
    } catch (final StateDiffVerificationException e) {
      throw refuseDelete(blockRoot, "its metadata cannot be decoded (" + e.getMessage() + ")", e);
    }
    try {
      return readReferences(blockRoot, meta);
    } catch (final StateDiffVerificationException e) {
      throw refuseDelete(blockRoot, e.getMessage(), e);
    }
  }

  /**
   * The reference list of the node of {@code blockRoot}, checked against its metadata {@code meta}.
   *
   * @throws StateDiffVerificationException saying which check failed, when the list is missing,
   *     malformed, not canonical, or fails the checksum of the metadata
   */
  private List<Bytes32> readReferences(final Bytes32 blockRoot, final StateDiffNodeMeta meta) {
    final Bytes refs =
        getRefs(blockRoot)
            .orElseThrow(() -> new StateDiffVerificationException("its reference list is missing"));
    if (refs.size() % Bytes32.SIZE != 0) {
      throw new StateDiffVerificationException(
          "its reference list is malformed: "
              + refs.size()
              + " bytes, not a whole number of 32-byte hashes");
    }
    if (StateDiffNodeRefs.checksum(refs) != meta.refsChecksum()) {
      throw new StateDiffVerificationException(
          "its reference list fails the checksum of its metadata (checksum mismatch)");
    }
    final List<Bytes32> hashes = StateDiffNodeRefs.hashes(refs);
    if (!StateDiffNodeRefs.isCanonical(hashes)) {
      throw new StateDiffVerificationException("its reference hashes are not strictly ascending");
    }
    return hashes;
  }

  private static DatabaseInconsistencyException refuseDelete(
      final Bytes32 blockRoot, final String check, final Throwable cause) {
    return new DatabaseInconsistencyException(
        "Cannot delete state diff node "
            + blockRoot
            + ": "
            + check
            + ". Which supernodes it references is unknown, so nothing of it is released or"
            + " deleted. Run verify-state-diffs to inspect the database",
        cause);
  }

  /**
   * Stages the supernode changes of this transaction in the updater, without committing it: inserts
   * the SSZ of supernodes gaining their first reference, updates counts, and deletes supernodes
   * whose count reaches zero. Every change is checked before any is staged. No operation changing
   * the transaction is accepted afterwards, whether or not the flush succeeds.
   *
   * <p>Only the counts that change are read, so two cases of a damaged count stay undetected:
   *
   * <ul>
   *   <li>A net change of 0: the count is not read, so a lost count stays lost and a stored 0 stays
   *       stored.
   *   <li>A positive net change with no release from a node stored before the transaction: a lost
   *       count cannot be told from a new supernode without reading its bytes, so the count is
   *       created from this transaction's references alone.
   * </ul>
   *
   * @throws DatabaseInconsistencyException when a count that changes is stored as 0, exceeds the
   *     signed long range before or after the change, or cannot cover the references released from
   *     stored nodes; nothing is staged
   * @throws IllegalStateException when this transaction was flushed already
   */
  public void flushToUpdater() {
    flushToUpdater(__ -> {});
  }

  /**
   * @param deletionCheck given the supernodes whose count reaches zero before any change is staged,
   *     throws when one of them must not be deleted
   */
  private void flushToUpdater(final Consumer<Set<Bytes32>> deletionCheck) {
    checkPhase(Phase.OPEN, "flush");
    // Until it succeeds the flush has failed: neither a retry nor a publication is allowed
    phase = Phase.FLUSH_FAILED;
    refCountDeltas.values().removeIf(delta -> delta == 0);
    final Map<Bytes32, UInt64> currentCounts =
        dao.getStateSupernodeRefCounts(refCountDeltas.keySet());
    final List<Runnable> writes = new ArrayList<>();
    final List<Integer> insertedBytes = new ArrayList<>();
    int incremented = 0;
    final Set<Bytes32> deletedSupernodes = new HashSet<>();
    for (final Map.Entry<Bytes32, Long> entry : refCountDeltas.entrySet()) {
      final Bytes32 hash = entry.getKey();
      final long delta = entry.getValue();
      final Optional<UInt64> current = Optional.ofNullable(currentCounts.get(hash));
      final long count =
          checkedCount(hash, current, delta, releasesFromStoredNodes.getOrDefault(hash, 0L));
      final long newCount = count + delta;
      if (current.isEmpty()) {
        // An absent count with no release from a stored node is taken as a new supernode: a count
        // lost alone cannot be told from that without reading the bytes, and rewriting immutable,
        // content-addressed bytes is harmless
        final Bytes ssz = pendingSupernodes.get(hash);
        checkState(ssz != null, "No SSZ for new supernode %s", hash);
        writes.add(() -> updater.putStateSupernode(hash, ssz));
        insertedBytes.add(ssz.size());
      } else if (delta > 0) {
        incremented++;
      }
      if (newCount == 0) {
        writes.add(() -> updater.deleteStateSupernode(hash));
        deletedSupernodes.add(hash);
      } else {
        writes.add(() -> updater.setStateSupernodeRefCount(hash, UInt64.valueOf(newCount)));
      }
    }
    deletionCheck.accept(deletedSupernodes);
    writes.forEach(Runnable::run);
    stagedSupernodeChanges =
        new SupernodeChanges(insertedBytes, incremented, deletedSupernodes.size());
    phase = Phase.FLUSHED;
  }

  /**
   * The count of the supernode {@code hash}, stored as {@code current}, 0 when it is not stored.
   *
   * @param delta the net change of the count
   * @param releases the references released from stored nodes, which the count has to cover
   * @throws DatabaseInconsistencyException when the count is stored as 0, exceeds the signed long
   *     range before or after the change, or is lower than {@code releases}
   */
  private static long checkedCount(
      final Bytes32 hash, final Optional<UInt64> current, final long delta, final long releases) {
    if (current.isPresent() && current.get().isZero()) {
      throw new DatabaseInconsistencyException(
          "Supernode "
              + hash
              + " has a stored reference count of 0: a stored count is never zero, so how many"
              + " nodes reference it is unknown. Run verify-state-diffs");
    }
    // Both the stored count and the result must fit in a signed long.
    final UInt64 count = current.orElse(UInt64.ZERO);
    if (count.isGreaterThan(Long.MAX_VALUE - Math.max(0L, delta))) {
      throw new DatabaseInconsistencyException(
          "Supernode "
              + hash
              + ": reference count "
              + count
              + " with delta "
              + delta
              + " exceeds the supported range. Run verify-state-diffs");
    }
    if (count.isLessThan(releases)) {
      throw new DatabaseInconsistencyException(
          "Releasing "
              + releases
              + " references of supernode "
              + hash
              + ": its reference count is "
              + current.map(UInt64::toString).orElse("missing")
              + ". Run verify-state-diffs");
    }
    return count.longValue();
  }

  /**
   * Publishes the outcomes of this transaction, its base cache entries and its metrics. Must only
   * be called once the commit of the updater has succeeded, so never from a {@code finally} block.
   *
   * @throws IllegalStateException unless this transaction was flushed successfully and not
   *     published yet
   */
  public void publishAfterCommit() {
    checkPhase(Phase.FLUSHED, "publish");
    phase = Phase.PUBLISHED;
    final StateDiffMetrics metrics = dag.metrics();
    stagedSupernodeChanges.insertedBytes().forEach(metrics::onSupernodeInserted);
    for (int i = 0; i < stagedSupernodeChanges.incremented(); i++) {
      metrics.onSupernodeIncremented();
    }
    for (int i = 0; i < stagedSupernodeChanges.deleted(); i++) {
      metrics.onSupernodeDeleted();
    }
    for (int i = 0; i < deletedNodes; i++) {
      metrics.onNodeDeleted();
    }
    writtenNodes.forEach(this::recordWritten);
    for (int i = 0; i < anchorsCreatedLate; i++) {
      metrics.onAnchorCreatedLate();
    }
  }

  /** Counted on publication. */
  void recordAnchorCreatedLate() {
    anchorsCreatedLate++;
  }

  private void recordWritten(final Bytes32 blockRoot, final WrittenNode node) {
    final StateDiffNodeMeta meta = node.meta();
    // A node deleted later in this transaction is not cached
    if (changedNodes.getOrDefault(blockRoot, Optional.empty()).isPresent()) {
      dag.baseCache().put(LevelBaseCache.cacheLevel(meta), blockRoot, node.state());
    }
    dag.metrics().onNodeWritten(meta.level(), meta.snapshot(), node.storedBytes());
    node.snapshotReason().ifPresent(reason -> dag.metrics().onSnapshotWritten(reason));
    dag.metrics().onSections(node.sections());
    dag.metrics().onWrite(node.phaseNanos().total());
    dag.metrics().onWritePhases(node.phaseNanos());
    if (LOG.isDebugEnabled()) {
      final DiffSectionSizes sections = node.sections();
      LOG.debug(
          "Wrote state diff node {} for epochs {} at level {} as {}: {} bytes, section bytes"
              + " leaves {}, supernodes {}, patches {}, zeroed {}, copied {}, deltas {} ({}"
              + " compressed)",
          blockRoot,
          node.servedEpochs(),
          meta.level(),
          node.snapshotReason().map(reason -> "snapshot (" + reason.label() + ")").orElse("diff"),
          node.storedBytes(),
          sections.leaves().bytes(),
          sections.supernodes().bytes(),
          sections.patches().bytes(),
          sections.zeroed().bytes(),
          sections.copied().bytes(),
          sections.deltas().bytes(),
          sections.deltasCompressed().bytes());
    }
  }

  private void checkOpen() {
    checkPhase(Phase.OPEN, "change");
  }

  private void checkPhase(final Phase expected, final String action) {
    checkState(
        phase == expected,
        "Cannot %s a state diff DAG transaction that is %s",
        action,
        phase.description);
  }

  /** The caller has checked that this transaction has not deleted the node. */
  private void putNode(final Bytes32 blockRoot, final NodeValues values) {
    setNode(blockRoot, Optional.of(values));
    updater.putStateDiffNode(blockRoot, values.meta(), values.payload(), values.refs());
  }

  /** Whether this transaction has deleted the node of {@code blockRoot}. */
  private boolean isDeleted(final Bytes32 blockRoot) {
    return Optional.empty().equals(changedNodes.get(blockRoot));
  }

  /** Records a write (present) or deletion (empty) of a node, superseding any value read. */
  private void setNode(final Bytes32 blockRoot, final Optional<NodeValues> values) {
    changedNodes.put(blockRoot, values);
    committedMeta.remove(blockRoot);
    decodedMeta.remove(blockRoot);
  }

  private void addRefCountDelta(final Bytes32 hash, final long delta) {
    refCountDeltas.merge(hash, delta, Long::sum);
  }

  private Optional<ChainLink> findPrev(final List<Bytes32> ancestorCheckpointRoots) {
    for (final Bytes32 root : ancestorCheckpointRoots) {
      final Optional<StateDiffNodeMeta> meta = reader.getMeta(root);
      if (meta.isPresent()) {
        return Optional.of(new ChainLink(root, meta.get()));
      }
    }
    return Optional.empty();
  }

  /**
   * Walks parent pointers from {@code prev} (inclusive) to the first node that can be the diff base
   * of a node at {@code level}: a snapshot or a node of that level or a coarser one.
   *
   * <p>Parent pointers, not previous-node pointers: the parent chain skips only nodes too fine to
   * qualify, so it reaches the same ancestor, and it stays inside reconstruction chains, which
   * retention keeps, whereas a previous-node walk would dead-end at a deleted finer node.
   */
  private Optional<ChainLink> resolveParent(final ChainLink prev, final int level) {
    ChainLink link = prev;
    for (int steps = 0; steps < StateDiffDag.MAX_WALK_LENGTH; steps++) {
      if (isParentCandidate(link.meta(), level)) {
        return Optional.of(link);
      }
      final Bytes32 parentRoot = link.meta().parentNodeRoot();
      final Optional<StateDiffNodeMeta> meta = reader.getMeta(parentRoot);
      if (meta.isEmpty()) {
        return Optional.empty();
      }
      link = new ChainLink(parentRoot, meta.get());
    }
    return Optional.empty();
  }

  private static boolean isParentCandidate(final StateDiffNodeMeta meta, final int level) {
    return meta.snapshot() || meta.level() <= level;
  }

  /**
   * The state tree of {@code parent}: written in this transaction, cached, or else reconstructed
   * from the nearest node of its chain that is either, and then cached.
   */
  private TreeNode diffBase(final ChainLink parent) {
    final Optional<TreeNode> cached =
        writtenTree(parent.root())
            .or(() -> dag.baseCache().find(parent.root()))
            .filter(tree -> tree.hashTreeRoot().equals(parent.meta().stateRoot()));
    if (cached.isPresent()) {
      dag.metrics().onBaseCacheHit();
      return cached.get();
    }
    dag.metrics().onBaseCacheMiss();
    final BeaconState parentState =
        dag.reconstruct(reader, parent.root(), this::writtenTree)
            .orElseThrow(
                () -> new StateDiffVerificationException("Missing parent node " + parent.root()));
    dag.baseCache().put(LevelBaseCache.cacheLevel(parent.meta()), parent.root(), parentState);
    return parentState.getBackingNode();
  }

  private Optional<TreeNode> writtenTree(final Bytes32 blockRoot) {
    return Optional.ofNullable(writtenNodes.get(blockRoot))
        .map(node -> node.state().getBackingNode());
  }

  /**
   * Whether {@code blockRoot} has a node as this transaction sees it: whether its metadata exists.
   */
  boolean hasNode(final Bytes32 blockRoot) {
    return reader.getEncodedMeta(blockRoot).isPresent();
  }

  /** The reference list of the node of {@code blockRoot} as this transaction sees it. */
  Optional<Bytes> getRefs(final Bytes32 blockRoot) {
    final Optional<NodeValues> changed = changedNodes.get(blockRoot);
    if (changed != null) {
      return changed.map(NodeValues::refs);
    }
    return dao.getStateDiffNodeRefs(blockRoot);
  }

  /** Reads nodes and supernodes as this transaction sees them, its own writes included. */
  NodeReader reader() {
    return reader;
  }

  private enum Phase {
    OPEN("open"),
    FLUSH_FAILED("poisoned by a failed flush"),
    FLUSHED("flushed"),
    PUBLISHED("published");

    private final String description;

    Phase(final String description) {
      this.description = description;
    }
  }

  /** Supernode changes staged in the updater, counted on publication. */
  private record SupernodeChanges(List<Integer> insertedBytes, int incremented, int deleted) {
    static final SupernodeChanges NONE = new SupernodeChanges(List.of(), 0, 0);
  }

  /** The three values of a node as written. */
  private record NodeValues(Bytes meta, Bytes payload, Bytes refs) {
    int size() {
      return meta.size() + payload.size() + refs.size();
    }
  }

  /**
   * A node written in this transaction.
   *
   * @param servedEpochs the epochs the node serves, as {@code first..last}, for the logs only
   * @param storedBytes the bytes of its three values together
   */
  private record WrittenNode(
      BeaconState state,
      StateDiffNodeMeta meta,
      String servedEpochs,
      Optional<SnapshotReason> snapshotReason,
      int storedBytes,
      DiffSectionSizes sections,
      WritePhaseNanos phaseNanos) {}
}
