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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 *       wrote, and the metrics of its node writes and deletions and supernode changes.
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
 */
public class StateDiffDagTransaction {

  private static final Logger LOG = LogManager.getLogger();

  private final StateDiffDag dag;
  private final KvStoreCombinedDao dao;
  private final KvStoreCombinedDao.HotUpdater updater;
  private final NodeReader reader;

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
   * Nodes written in this transaction by root, in the order of their writes. A root is written at
   * most once: a node that exists is not written again, and one this transaction deleted cannot be.
   * Their state trees are visible within the transaction only, as the diff bases of its later nodes
   * and the start of the reconstructions through them. Their base cache entries and metrics are
   * published by {@link #publishAfterCommit()}, so a transaction whose updater is not committed
   * neither caches nor counts them.
   */
  private final Map<Bytes32, WrittenNode> writtenNodes = new LinkedHashMap<>();

  // Outcomes of this transaction, counted by publishAfterCommit
  private int deletedNodes;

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
    checkOpen();
    // Before any work: the write could not be sent anyway
    checkState(
        !isDeleted(blockRoot),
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
    hashes.forEach(hash -> addRefCountDelta(hash, -1));
  }

  /**
   * The delete rule: the supernode hashes the node of {@code blockRoot}, which exists as this
   * transaction sees it, holds one reference each, as every path that deletes a node releases them.
   * Its metadata must decode, and its reference list must be present, a whole number of 32-byte
   * hashes, and match the checksum of the metadata. Reads the metadata, unless this transaction has
   * read it already, and the reference list; never the payload.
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
    final Optional<Bytes> refs = getRefs(blockRoot);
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
   * Stages the remaining changes of this transaction in the updater, which is not committed, so
   * nothing is durable yet: inserts the SSZ of supernodes gaining their first reference, updates
   * counts, and deletes supernodes whose count reaches zero. Every count change is checked before
   * any is staged. Ends the changes of this transaction: once called, whether or not it succeeds,
   * no operation changing the transaction is accepted and it cannot be called again.
   *
   * <p>It reads the counts of the supernodes whose count changes, and no other; the checks below
   * add no read. Each of these finds the stored counts inconsistent and fails the flush:
   *
   * <ul>
   *   <li>A net release of a supernode whose count is missing.
   *   <li>A supernode whose stored count is 0, whatever the sign of its net change: a count that
   *       reaches zero is deleted together with the supernode's bytes, so a stored 0 says nothing
   *       about how many nodes reference the supernode. A net release from a stored 0 fails this
   *       check, not the next one.
   *   <li>A net release that would take a supernode's count below zero.
   *   <li>A supernode whose count is missing although this transaction released a reference to it
   *       from a node stored before the transaction: a stored node had its counts stored with it,
   *       so the count was lost, and treating the supernode as new would count only this
   *       transaction's references. This holds at a positive net change too, as when one stored
   *       node referencing the supernode is deleted and two new ones reference it.
   * </ul>
   *
   * <p>Two cases of a damaged count stay undetected, since telling them needs a read the flush does
   * not make:
   *
   * <ul>
   *   <li>A net change of 0: the count is not read, so a lost count stays lost and a stored 0 stays
   *       stored.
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
    refCountDeltas.values().removeIf(delta -> delta == 0);
    final Map<Bytes32, UInt64> currentCounts =
        dao.getStateSupernodeRefCounts(refCountDeltas.keySet());
    final List<Runnable> writes = new ArrayList<>();
    final List<Integer> insertedBytes = new ArrayList<>();
    int incremented = 0;
    int deleted = 0;
    for (final Map.Entry<Bytes32, Long> entry : refCountDeltas.entrySet()) {
      final Bytes32 hash = entry.getKey();
      final long delta = entry.getValue();
      final Optional<UInt64> current = Optional.ofNullable(currentCounts.get(hash));
      if (delta < 0 && current.isEmpty()) {
        throw new DatabaseInconsistencyException(
            "Releasing "
                + -delta
                + " references of supernode "
                + hash
                + ": its reference count is missing. Run verify-state-diffs");
      }
      if (current.isPresent() && current.get().isZero()) {
        throw new DatabaseInconsistencyException(
            "Supernode "
                + hash
                + " has a stored reference count of 0: a stored count is never zero, so how many"
                + " nodes reference it is unknown. Run verify-state-diffs");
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
   * and deletions and supernode changes. Must not be called when the commit failed or was not made,
   * as from a {@code finally} block: the outcomes are then dropped with the transaction.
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

  /**
   * Puts the three values of a node, each over its key. The caller has checked that this
   * transaction has not deleted that node.
   */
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
  boolean hasNode(final Bytes32 blockRoot) {
    return reader.getEncodedMeta(blockRoot).isPresent();
  }

  /**
   * The reference list of the node of {@code blockRoot} as this transaction sees it: the one it
   * wrote, none for a node it deleted, otherwise the committed one, read each time.
   */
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

    /** The bytes of the three values together. */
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
