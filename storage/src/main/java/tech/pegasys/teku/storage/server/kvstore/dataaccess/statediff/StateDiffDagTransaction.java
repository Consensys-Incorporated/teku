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

import com.google.common.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 * <p>A node is written as three values, its metadata, its payload and its reference list, and
 * deleted as three. Node writes and deletions go to the updater immediately and are mirrored in
 * memory, so later operations of the same transaction see them, for each of the three values,
 * although the DAO only reads committed data. Supernode reference count changes are accumulated in
 * memory per hash.
 *
 * <p>The transaction ends in two phases around the commit of the updater, which its caller owns:
 *
 * <ol>
 *   <li>{@link #flushToUpdater()} stages the remaining changes, the supernode reference counts, in
 *       the updater. Nothing is durable yet.
 *   <li>The caller commits the updater.
 *   <li>Only once that commit has succeeded, the caller calls {@link #publishAfterCommit()}, which
 *       makes the transaction's outcomes visible outside it: the base cache entries of the nodes it
 *       wrote, and the metrics of its node writes and deletions, supernode changes, anchor
 *       creations and repairs.
 * </ol>
 *
 * <p>If any operation, {@link #flushToUpdater()} included, throws, or the commit of the updater
 * fails, the updater holds a change set that must be discarded (closed without committing),
 * together with this transaction: its writes, deletions and outcomes are then dropped unpublished.
 * A discarded transaction does not undo what reading had already done: base cache hits and misses,
 * reconstruction failures, and the base cache entry of a stored node reconstructed as a diff base.
 *
 * <p>A node references each distinct supernode hash of its payload once, so a supernode's count is
 * the number of stored nodes whose payload references it.
 *
 * <p>Anchor recovery and finalized retention ({@link #onAnchorFinalized}) are delegated to a {@link
 * FinalizedChainMaintenance}, which reads and changes nodes only through this transaction: the
 * prune scan ({@link #scanNodes}), the deletions and the slot index puts ({@link
 * #indexFinalizedNode}).
 */
public class StateDiffDagTransaction {

  private static final Logger LOG = LogManager.getLogger();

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

  /**
   * Metadata decoded in this transaction, absent ones included. When this transaction writes a
   * node, its entry is replaced by the metadata written; when it deletes one, its entry is dropped,
   * so the next read finds the node absent.
   */
  private final Map<Bytes32, Optional<StateDiffNodeMeta>> decodedMeta = new HashMap<>();

  /**
   * The roots whose node deletion this transaction has sent to the updater. None of them may be
   * written again in this transaction: a delete and a put of one key in one batch are refused.
   */
  private final Set<Bytes32> deletedRoots = new HashSet<>();

  /** SSZ of the supernodes referenced by nodes written in this transaction. */
  private final Map<Bytes32, Bytes> pendingSupernodes = new HashMap<>();

  /** Net reference count change per supernode hash, in first-touched order. */
  private final Map<Bytes32, Long> refCountDeltas = new LinkedHashMap<>();

  /**
   * The supernode hashes this transaction released a reference to from a node that was stored
   * before it: a count {@link #flushToUpdater()} reads for one of them must exist. A release from a
   * node this transaction wrote is not recorded: it takes back a reference the same transaction
   * added, which says nothing about a stored count.
   */
  private final Set<Bytes32> releasedFromStoredNodes = new HashSet<>();

  /**
   * The supernode hashes the snapshots written by {@link #replaceNodeWithSnapshot} reference, with
   * the root of the repaired node: {@link #flushToUpdater()} reads their counts even at a net
   * change of 0, and fails for one without a count. Empty in a transaction that repairs nothing. A
   * repaired node's marks are dropped when this transaction releases its references again.
   */
  private final Map<Bytes32, Bytes32> repairedSnapshotHashes = new HashMap<>();

  /**
   * Nodes written in this transaction by root, in the order of their latest write. Their state
   * trees are visible within the transaction only, as the diff bases of its later nodes and the
   * start of the reconstructions through them. Their base cache entries and metrics are published
   * by {@link #publishAfterCommit()}, so a transaction whose updater is not committed neither
   * caches nor counts them. A node written twice, as an anchor created late and then repaired, is
   * published once, as last written.
   */
  private final Map<Bytes32, WrittenNode> writtenNodes = new LinkedHashMap<>();

  // Outcomes of this transaction, counted by publishAfterCommit
  private int deletedNodes;
  private int anchorsCreatedLate;
  private int anchorsRepaired;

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
          public Optional<Bytes> getRefs(final Bytes32 blockRoot) {
            final Optional<NodeValues> changed = changedNodes.get(blockRoot);
            if (changed != null) {
              return changed.map(NodeValues::refs);
            }
            return dao.getStateDiffNodeRefs(blockRoot);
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
   * forceSnapshot}, at the coarsest level (a periodic snapshot, which bounds every reconstruction
   * chain), without such a parent, or when the parent's state is from another milestone, the node
   * is a snapshot.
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
        Optional.of(firstEpoch + ".." + lastEpoch),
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
   * @param servedEpochs the epochs the node serves, for the logs only; empty when unknown
   * @throws IllegalStateException when this transaction has deleted the node of {@code blockRoot}
   */
  void writeNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final Optional<String> servedEpochs,
      final int level,
      final List<Bytes32> ancestorCheckpointRoots,
      final boolean forceSnapshot) {
    checkOpen();
    // Before any work: the write could not be sent anyway
    checkState(
        !deletedRoots.contains(blockRoot),
        "Cannot write state diff node %s: this transaction has deleted it, and a delete and a put"
            + " of one key in one batch are refused",
        blockRoot);
    // A node that exists is left as it is: nothing of it changes, nothing is counted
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
            "Writing state diff node {}{} as a snapshot: no parent node could be resolved from its"
                + " {} ancestor checkpoint roots (previous node {})",
            blockRoot,
            describeEpochs(servedEpochs),
            ancestorCheckpointRoots.size(),
            prev.map(link -> link.root().toHexString()).orElse("none"));
      }
    } else if (!dag.support().sameMilestone(state.getSlot(), parent.get().meta().stateSlot())) {
      snapshotReason = Optional.of(SnapshotReason.MILESTONE);
    } else {
      snapshotReason = Optional.empty();
    }
    final boolean snapshot = snapshotReason.isPresent();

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

    // Removed first so that a rewritten node moves to the end of the write order
    writtenNodes.remove(blockRoot);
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
   * Moves the finalized anchor to {@code anchorRoot} and applies {@code retention}: creates the
   * anchor's node late when it has none, checks the anchor's chain by metadata, repairs the anchor
   * as a snapshot of {@code anchorState} when that chain is broken or the node cannot be created or
   * decoded, unless the anchor's own stored node fails the delete rule, which aborts, then, after a
   * repair too, keeps in prune and minimal mode exactly the chains of the anchor and of the hot
   * roots, or in archive mode everything but the pruned fork nodes, indexing the finalized nodes by
   * state slot. See {@link FinalizedChainMaintenance#onAnchorFinalized} for the rules. Reads no
   * payload unless it writes a node.
   *
   * <p>Counts {@code nodes_total{state=anchor_created_late}} when the anchor node is created here
   * and {@code nodes_total{state=anchor_repaired}} when it is repaired, on publication.
   *
   * @param anchorEpoch the epoch served by the anchor node when it has to be written
   * @param finalizedAncestorRoots the anchor's ancestors finalized by this move, nearest first,
   *     followed by the previous anchor: the ancestors a node created late is chained through, its
   *     parent being the nearest of them that has a node
   * @param retention the retention rule of the database's mode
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
   * Every stored node root with its encoded metadata, as this transaction would leave them: one
   * stream of the stored metadata, merged with this transaction's own changes, a node it wrote with
   * the metadata it wrote and a node it deleted left out. Decodes nothing.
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
   * Puts state slot → root for a stored node: the slot index entry of the node of {@code
   * blockRoot}, under the slot of its state, never of its block, as this transaction sees the node,
   * so a node it wrote or repaired is indexed at its new state slot. Reads the node's metadata,
   * once per transaction.
   *
   * @return false when the root has no node
   * @throws StateDiffVerificationException when the node's metadata cannot be decoded; nothing is
   *     put
   */
  public boolean indexFinalizedNode(final Bytes32 blockRoot) {
    checkOpen();
    final Optional<StateDiffNodeMeta> meta = reader.getMeta(blockRoot);
    meta.ifPresent(found -> updater.putStateDiffFinalizedNodeBySlot(found.stateSlot(), blockRoot));
    return meta.isPresent();
  }

  /** See {@link FinalizedChainMaintenance#ensureNode}. */
  @VisibleForTesting
  boolean ensureNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    checkOpen();
    return maintenance.ensureNode(blockRoot, state, epoch, ancestorCheckpointRoots);
  }

  /**
   * Deletes the nodes stored for {@code blockRoots} as {@link #deleteExistingNode} does, by the
   * delete rule of {@link #checkedReferences}. Roots without a node, that is without metadata, are
   * ignored: each costs one read, of its metadata.
   *
   * <p>No production path calls it: node data is deleted only by a transaction that moves the
   * finalized checkpoint ({@link #onAnchorFinalized}) or by the offline drain, through {@link
   * #deleteNodeWithMeta} and {@link #deleteNodeIfStored}. It is the package entry the tests use to
   * exercise the delete rule on the nodes they choose.
   *
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does
   */
  @VisibleForTesting
  void deleteNodes(final Collection<Bytes32> blockRoots) {
    checkOpen();
    for (final Bytes32 blockRoot : blockRoots) {
      if (hasNode(blockRoot)) {
        deleteExistingNode(blockRoot);
      }
    }
  }

  /**
   * Deletes the node of {@code blockRoot} as {@link #deleteExistingNode} does, by the delete rule
   * of {@link #checkedReferences}, if it has one: if its metadata exists. Reads its metadata, and
   * only when that exists its reference list. A root without metadata has no node: nothing else is
   * read, released or deleted, even when a payload or a reference list is stored under it.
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
   * Deletes the stored node of {@code blockRoot} as {@link #deleteExistingNode} does, by the delete
   * rule of {@link #checkedReferences}, given its metadata {@code encodedMeta} as the caller has
   * read it, so it is not read again: reads its reference list only.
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
   * Deletes the three values of the node of {@code blockRoot}, which exists as this transaction
   * sees it, releasing one reference of each hash of its reference list, as checked by {@link
   * #checkedReferences}, the delete rule. Every path that deletes a node comes here.
   *
   * <p>A node this transaction wrote can be deleted too: its puts are followed by deletes of the
   * same keys, which every store resolves as deleted, and the references it added are released, so
   * a supernode only it referenced is never stored. A node this transaction deleted cannot be
   * written again in it.
   *
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does, before anything of
   *     the node is released or deleted
   */
  private void deleteExistingNode(final Bytes32 blockRoot) {
    releaseReferences(blockRoot);
    setNode(blockRoot, Optional.empty());
    updater.deleteStateDiffNode(blockRoot);
    deletedRoots.add(blockRoot);
    deletedNodes++;
  }

  /**
   * Releases one reference of each supernode hash of the node of {@code blockRoot}, which exists as
   * this transaction sees it, as {@link #checkedReferences} gives them.
   *
   * @throws DatabaseInconsistencyException as {@link #checkedReferences} does, before anything is
   *     released
   */
  private void releaseReferences(final Bytes32 blockRoot) {
    final List<Bytes32> hashes = checkedReferences(blockRoot);
    // A node this transaction has not changed is the one stored before it
    if (!changedNodes.containsKey(blockRoot)) {
      releasedFromStoredNodes.addAll(hashes);
    }
    // A repaired node released again no longer holds what its snapshot references
    repairedSnapshotHashes.values().removeIf(blockRoot::equals);
    hashes.forEach(hash -> addRefCountDelta(hash, -1));
  }

  /**
   * The delete rule: the supernode hashes the node of {@code blockRoot}, which exists as this
   * transaction sees it, holds one reference each, as every path that deletes or replaces a node
   * releases them. Its metadata must decode, and its reference list must be present, a whole number
   * of 32-byte hashes, and match the checksum of the metadata. Reads the metadata, unless this
   * transaction has read it already, and the reference list; never the payload.
   *
   * <p>A node that fails any of these checks is a confirmed inconsistency of the stored data: which
   * references it holds cannot be told without guessing from damaged values, so the write that
   * meets it stops rather than releasing or deleting anything of it.
   *
   * @throws DatabaseInconsistencyException naming the node, the failed check and {@code
   *     verify-state-diffs}, when its metadata cannot be decoded, or its reference list is missing,
   *     malformed, or fails the checksum of its metadata. Nothing has been released or deleted
   */
  private List<Bytes32> checkedReferences(final Bytes32 blockRoot) {
    final StateDiffNodeMeta meta;
    try {
      meta =
          reader
              .getMeta(blockRoot)
              .orElseThrow(
                  () ->
                      new IllegalStateException("No state diff node " + blockRoot + " to delete"));
    } catch (final StateDiffVerificationException e) {
      throw refuseDelete(blockRoot, "its metadata cannot be decoded (" + e.getMessage() + ")", e);
    }
    final Optional<Bytes> refs = reader.getRefs(blockRoot);
    if (refs.isEmpty()) {
      throw refuseDelete(blockRoot, "its reference list is missing", null);
    }
    if (refs.get().size() % Bytes32.SIZE != 0) {
      throw refuseDelete(
          blockRoot,
          "its reference list is malformed: "
              + refs.get().size()
              + " bytes, not a whole number of 32-byte hashes",
          null);
    }
    if (StateDiffNodeRefs.checksum(refs.get()) != meta.refsChecksum()) {
      throw refuseDelete(
          blockRoot,
          "its reference list fails the checksum of its metadata (checksum mismatch)",
          null);
    }
    return StateDiffNodeRefs.hashes(refs.get());
  }

  /** The failure of the delete rule for the node of {@code blockRoot}, as {@code check} says. */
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
   * Rewrites the node of {@code blockRoot} as a snapshot of {@code state} at {@code level}. The
   * supernode references of the node it replaces are released by the delete rule of {@link
   * #checkedReferences}; its three values are not deleted but put over.
   *
   * <p>The supernodes the new snapshot references are marked, so that {@link #flushToUpdater()}
   * fails for one whose count was lost, with or without its bytes, rather than guess how many nodes
   * reference it. The released reference of the old node and the new snapshot's reference of such a
   * supernode cancel out, so the repair would otherwise commit a node referencing a supernode with
   * no count, and maybe no bytes. The marks go when the repaired node is deleted or repaired again
   * in this transaction.
   *
   * @throws IllegalStateException when this transaction has deleted the node of {@code blockRoot}
   * @throws DatabaseInconsistencyException when the node it replaces fails the delete rule of
   *     {@link #checkedReferences}; nothing of it is released or rewritten then
   */
  void replaceNodeWithSnapshot(final Bytes32 blockRoot, final BeaconState state, final int level) {
    checkOpen();
    if (hasNode(blockRoot)) {
      releaseReferences(blockRoot);
      // Forgotten rather than deleted, since its three values are put again below, each over its
      // key: a delete followed by a put of one key in one batch loses the put in the in-memory
      // store, which applies its deletes last (RocksDB and LevelDB apply a batch in order)
      setNode(blockRoot, Optional.empty());
    }
    writeNode(blockRoot, state, Optional.empty(), level, List.of(), true);
    final NodeValues snapshot = changedNodes.get(blockRoot).orElseThrow();
    StateDiffNodeRefs.hashes(snapshot.refs())
        .forEach(hash -> repairedSnapshotHashes.put(hash, blockRoot));
  }

  /**
   * Stages the remaining changes of this transaction in the updater, which is not committed, so
   * nothing is durable yet: inserts the SSZ of supernodes gaining their first reference, updates
   * counts, and deletes supernodes whose count reaches zero. Every count change is checked before
   * any is staged. Ends the changes of this transaction: once called, whether or not it succeeds,
   * no operation changing the transaction is accepted and it cannot be called again.
   *
   * <p>It reads the counts of the supernodes whose count changes, and of those a snapshot written
   * by {@link #replaceNodeWithSnapshot} references, and no other; the checks below add no read.
   * Each of these finds the stored counts inconsistent and fails the flush:
   *
   * <ul>
   *   <li>A net release of a supernode whose count is missing, or whose count it would take below
   *       zero.
   *   <li>A supernode whose count is missing although this transaction released a reference to it
   *       from a node stored before the transaction: a stored node had its counts stored with it,
   *       so the count was lost, and treating the supernode as new would count only this
   *       transaction's references. This holds at a positive net change too, as when one stored
   *       node referencing the supernode is deleted and two new ones reference it.
   *   <li>A supernode that a snapshot written by {@link #replaceNodeWithSnapshot} references, whose
   *       count changes by 0 and is missing: the repair cannot tell how many nodes reference it.
   * </ul>
   *
   * <p>Two cases of a lost count stay undetected, since telling them needs a read the flush does
   * not make:
   *
   * <ul>
   *   <li>A net change of 0, outside a repair: the count is not read, so a lost count stays lost.
   *   <li>A positive net change with no release from a node stored before the transaction: the
   *       supernode is taken as new, its bytes are put again and its count is created from this
   *       transaction's references alone. A lost count cannot be told from a new supernode without
   *       reading its bytes.
   * </ul>
   *
   * @throws DatabaseInconsistencyException naming the supernode, the failed check and {@code
   *     verify-state-diffs}, when the stored counts fail a check above; nothing is staged, and the
   *     transaction can be neither flushed again nor published
   * @throws IllegalStateException when this transaction was flushed already
   */
  public void flushToUpdater() {
    checkPhase(Phase.OPEN, "flush");
    // Until it succeeds the flush has failed: neither a retry nor a publication is allowed
    phase = Phase.FLUSH_FAILED;
    final Set<Bytes32> touchedHashes = new LinkedHashSet<>();
    refCountDeltas.forEach(
        (hash, delta) -> {
          if (delta != 0) {
            touchedHashes.add(hash);
          }
        });
    touchedHashes.addAll(repairedSnapshotHashes.keySet());
    final Map<Bytes32, UInt64> currentCounts = dao.getStateSupernodeRefCounts(touchedHashes);
    final List<Runnable> writes = new ArrayList<>();
    final List<Integer> insertedBytes = new ArrayList<>();
    int incremented = 0;
    int deleted = 0;
    for (final Map.Entry<Bytes32, Long> entry : refCountDeltas.entrySet()) {
      final Bytes32 hash = entry.getKey();
      final long delta = entry.getValue();
      if (delta == 0) {
        final Bytes32 repairedRoot = repairedSnapshotHashes.get(hash);
        if (repairedRoot != null && !currentCounts.containsKey(hash)) {
          throw new DatabaseInconsistencyException(
              "Repairing state diff node "
                  + repairedRoot
                  + ": the reference count of supernode "
                  + hash
                  + ", which its snapshot references, is missing, so the repair cannot tell how"
                  + " many nodes reference it. Run verify-state-diffs");
        }
        continue;
      }
      final Optional<UInt64> current = Optional.ofNullable(currentCounts.get(hash));
      if (delta < 0 && current.isEmpty()) {
        throw new DatabaseInconsistencyException(
            "Releasing "
                + -delta
                + " references of supernode "
                + hash
                + ": its reference count is missing. Run verify-state-diffs");
      }
      final long newCount = current.map(UInt64::longValue).orElse(0L) + delta;
      if (newCount < 0) {
        throw new DatabaseInconsistencyException(
            "Releasing "
                + -delta
                + " references of supernode "
                + hash
                + ": its reference count "
                + current.get()
                + " would go below zero. Run verify-state-diffs");
      }
      if (current.isEmpty() && releasedFromStoredNodes.contains(hash)) {
        throw new DatabaseInconsistencyException(
            "Supernode "
                + hash
                + " has no reference count although this transaction releases a reference to it"
                + " from a stored node: its count was lost, so how many nodes reference it is"
                + " unknown. Run verify-state-diffs");
      }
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
        deleted++;
      } else {
        writes.add(() -> updater.setStateSupernodeRefCount(hash, UInt64.valueOf(newCount)));
      }
    }
    writes.forEach(Runnable::run);
    stagedSupernodeChanges = new SupernodeChanges(insertedBytes, incremented, deleted);
    phase = Phase.FLUSHED;
  }

  /**
   * Publishes the outcomes of this transaction once the caller has committed its updater: puts the
   * nodes it wrote, unless it deleted them afterwards, in the base cache and counts its node writes
   * and deletions, supernode changes, anchor creations and repairs. Must not be called when the
   * commit failed or was not made, as from a {@code finally} block: the outcomes are then dropped
   * with the transaction.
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
    for (int i = 0; i < anchorsRepaired; i++) {
      metrics.onAnchorRepaired();
    }
  }

  /** Counts, on publication, an anchor node created on finalization. */
  void recordAnchorCreatedLate() {
    anchorsCreatedLate++;
  }

  /** Counts, on publication, an anchor node repaired on finalization. */
  void recordAnchorRepaired() {
    anchorsRepaired++;
  }

  private void recordWritten(final Bytes32 blockRoot, final WrittenNode node) {
    final StateDiffNodeMeta meta = node.meta();
    // A node deleted later in this transaction is not cached. One rewritten, as by an anchor
    // repair, is recorded once as last written and has the same state either way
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
          "Wrote state diff node {}{} at level {} as {}: {} bytes, section bytes leaves {},"
              + " supernodes {}, patches {}, zeroed {}, copied {}, deltas {} ({} compressed)",
          blockRoot,
          describeEpochs(node.servedEpochs()),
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

  /** The served epochs for a log line, nothing when they are unknown. */
  private static String describeEpochs(final Optional<String> servedEpochs) {
    return servedEpochs.map(epochs -> " for epochs " + epochs).orElse("");
  }

  /**
   * Puts the three values of a node, each over its key. The caller has checked that this
   * transaction has not deleted that node.
   */
  private void putNode(final Bytes32 blockRoot, final NodeValues values) {
    setNode(blockRoot, Optional.of(values));
    updater.putStateDiffNode(blockRoot, values.meta(), values.payload(), values.refs());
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
   * <p>Parent pointers, not previous-node pointers: a parent is the nearest earlier node at least
   * as coarse as its child, so the parent chain skips only nodes too fine to qualify and reaches
   * the same nearest qualifying ancestor. It also stays inside reconstruction chains, which
   * retention keeps, whereas the finer nodes between them are deleted and would dead-end a
   * previous-node walk. The walk ends at a snapshot, which always qualifies, so it fails only on a
   * missing parent node. Reads metadata only.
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
        writtenTree(parent.root()).or(() -> dag.baseCache().find(parent.root()));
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
   * The metadata is read through the transaction, so a later operation of the transaction on that
   * node does not read it again.
   */
  @VisibleForTesting
  boolean hasNode(final Bytes32 blockRoot) {
    return reader.getEncodedMeta(blockRoot).isPresent();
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

    /** The bytes of the three values together. */
    int size() {
      return meta.size() + payload.size() + refs.size();
    }
  }

  /**
   * A node written in this transaction.
   *
   * @param servedEpochs the epochs the node serves, for the logs only; empty when unknown
   * @param storedBytes the bytes of its three values together
   */
  private record WrittenNode(
      BeaconState state,
      StateDiffNodeMeta meta,
      Optional<String> servedEpochs,
      Optional<SnapshotReason> snapshotReason,
      int storedBytes,
      DiffSectionSizes sections,
      WritePhaseNanos phaseNanos) {}
}
