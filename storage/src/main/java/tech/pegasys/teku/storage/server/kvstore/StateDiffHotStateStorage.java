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

package tech.pegasys.teku.storage.server.kvstore;

import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.storage.server.kvstore.StateDiffStableRead.readAtStableCheckpoint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.HotState;
import tech.pegasys.teku.storage.api.HotStateNodeInfo;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.StateDiffDagConfig;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.FinalizedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdaterSource;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.FinalizedRetention;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDagTransaction;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffVerificationException;

/**
 * Hot states and the finalized checkpoint block state stored as nodes of the state diff DAG, on a
 * database carrying the state diff mode marker.
 *
 * <p>In prune and minimal mode, a finalization keeps exactly the chains of the finalized anchor and
 * of the hot blocks that stay hot. On an archive database the DAG also holds the finalized states:
 * every finalized node is kept and named by the slot index, from the anchor at which the database
 * started or switched to archive mode; only the nodes of pruned fork blocks are deleted.
 *
 * <p>The reads of node data a running node makes, which race the finalizations, are each a {@link
 * StateDiffStableRead}.
 *
 * <p>Writes have one owner and need no lock: on a running node, the nodes, the supernode reference
 * counts, the slot index and what the retention reads (the hot block index and the finalized
 * checkpoint) are changed only by the storage update channel and, before it is used, by the node
 * start. Everything else that writes to the database meanwhile (votes, sidecars, light client data,
 * deposits, the pruners) changes other columns. The offline commands run on a stopped node. A new
 * writer of any of these must go through the storage update channel.
 */
class StateDiffHotStateStorage implements HotStateStorage {
  private static final Logger LOG = LogManager.getLogger();

  /** The state diff mode marker this build writes and reads: the format of the nodes. */
  private static final Bytes STATE_DIFF_MODE_MARKER = Bytes.of(3);

  /**
   * Ends each node start refusal that sends the operator to {@code prune-state-diffs}: a run that
   * stopped at a damaged node stops there again.
   */
  static final String PRUNE_STOPPED_AT_A_NODE_NOTE =
      " If the command stops at a node it cannot delete, running it again does not help: its"
          + " message says what to do instead.";

  static final String DRAINING_MESSAGE =
      "State diff storage was left half pruned by an interrupted prune-state-diffs. Stop the node"
          + " and run `teku debug-tools db prune-state-diffs --data-path=<data path>"
          + " --network=<network>` until it completes, then start again."
          + PRUNE_STOPPED_AT_A_NODE_NOTE;

  private final KvStoreCombinedDao dao;
  private final StateDiffDag dag;
  private final boolean storesFinalizedStates;

  /**
   * The finalized anchor state reconstructed from the state diff DAG when the store was loaded,
   * reused while the finalized checkpoint keeps its block root and cleared when an update sets a
   * finalized checkpoint.
   */
  private volatile Optional<ReconstructedAnchor> reconstructedAnchor = Optional.empty();

  StateDiffHotStateStorage(
      final KvStoreCombinedDao dao, final StateDiffDag dag, final boolean storesFinalizedStates) {
    this.dao = dao;
    this.dag = dag;
    this.storesFinalizedStates = storesFinalizedStates;
  }

  @Override
  public boolean isStateDiffStorage() {
    return true;
  }

  /** Whether finalized states are stored, served by the slot index: archive mode. */
  boolean storesFinalizedStates() {
    return storesFinalizedStates;
  }

  /**
   * {@inheritDoc}
   *
   * <p>On an archive database, the state of the node that the slot index names at the greatest slot
   * at or before {@code maxSlot}, which the caller replays blocks from; empty below the first entry
   * of the index, the start of history. The lookup and the reconstruction are one {@link
   * StateDiffStableRead}: a read across a finalization is made again, the lookup included. A
   * failure is counted only when it is kept, seen under a finalized checkpoint that did not move.
   *
   * @throws StateDiffVerificationException when the entry's node is missing or cannot be
   *     reconstructed, or holds a state at another slot than the entry's. No earlier entry is tried
   */
  @Override
  public Optional<BeaconState> getLatestAvailableFinalizedState(final UInt64 maxSlot) {
    if (!storesFinalizedStates) {
      return dao.getLatestAvailableFinalizedState(maxSlot);
    }
    try {
      return readAtStableCheckpoint(
          () -> "finalized state at or before slot " + maxSlot,
          dao::getFinalizedCheckpoint,
          __ -> indexedFinalizedStateAtOrBefore(maxSlot));
    } catch (final StateDiffVerificationException e) {
      // Kept: seen under a finalized checkpoint that did not move
      dag.reportVerificationFailure();
      throw e;
    }
  }

  private Optional<BeaconState> indexedFinalizedStateAtOrBefore(final UInt64 maxSlot) {
    final Optional<ColumnEntry<UInt64, Bytes32>> entry =
        dao.getStateDiffFinalizedNodeAtOrBefore(maxSlot);
    if (entry.isEmpty()) {
      return Optional.empty();
    }
    final UInt64 entrySlot = entry.get().getKey();
    final Bytes32 entryRoot = entry.get().getValue();
    final Optional<BeaconState> nodeState;
    try {
      nodeState = dag.reconstructUnreported(dao, entryRoot);
    } catch (final StateDiffVerificationException e) {
      throw new StateDiffVerificationException(
          "Cannot reconstruct the node of the finalized node index entry at slot "
              + entrySlot
              + ", block root "
              + entryRoot
              + ": "
              + e.getMessage(),
          e);
    }
    final BeaconState state =
        nodeState.orElseThrow(
            () ->
                new StateDiffVerificationException(
                    "No state diff node for the finalized node index entry at slot "
                        + entrySlot
                        + ", block root "
                        + entryRoot));
    if (!state.getSlot().equals(entrySlot)) {
      throw new StateDiffVerificationException(
          "The finalized node index entry at slot "
              + entrySlot
              + " names block root "
              + entryRoot
              + ", whose node holds the state at slot "
              + state.getSlot());
    }
    return Optional.of(state);
  }

  /**
   * {@inheritDoc}
   *
   * <p>The reconstructed anchor node.
   *
   * @throws DatabaseStorageException an unrecoverable one naming the way out when the anchor node
   *     cannot be reconstructed
   */
  @Override
  public Optional<BeaconState> getLatestFinalizedState() {
    return dao.getFinalizedCheckpoint().map(checkpoint -> finalizedState(checkpoint, false));
  }

  /**
   * {@inheritDoc}
   *
   * <p>The reconstructed anchor node, which is also put in the DAG's base cache: the first nodes
   * written after a restart diff against it or reconstruct their base from it.
   *
   * @throws DatabaseStorageException an unrecoverable one naming the way out when the anchor node
   *     cannot be reconstructed
   */
  @Override
  public Optional<BeaconState> loadLatestFinalizedState() {
    final Optional<Checkpoint> finalizedCheckpoint = dao.getFinalizedCheckpoint();
    final Optional<BeaconState> finalizedState =
        finalizedCheckpoint.map(checkpoint -> finalizedState(checkpoint, true));
    finalizedState.ifPresent(
        state ->
            reconstructedAnchor =
                Optional.of(
                    new ReconstructedAnchor(finalizedCheckpoint.orElseThrow().getRoot(), state)));
    return finalizedState;
  }

  /**
   * The memoized anchor state when it is the state of {@code checkpoint}, or else reconstructs it.
   */
  private BeaconState finalizedState(final Checkpoint checkpoint, final boolean cacheAsDiffBase) {
    return reconstructedAnchor
        .filter(reconstructed -> reconstructed.blockRoot().equals(checkpoint.getRoot()))
        .map(ReconstructedAnchor::state)
        .orElseGet(() -> reconstructFinalizedState(checkpoint, cacheAsDiffBase));
  }

  private BeaconState reconstructFinalizedState(
      final Checkpoint checkpoint, final boolean cacheAsDiffBase) {
    try {
      return (cacheAsDiffBase
              ? dag.reconstructAndCache(dao, checkpoint.getRoot())
              : dag.reconstruct(dao, checkpoint.getRoot()))
          .orElseThrow(
              () ->
                  new StateDiffVerificationException(
                      "No state diff node for the finalized checkpoint root "
                          + checkpoint.getRoot()));
    } catch (final StateDiffVerificationException e) {
      throw DatabaseStorageException.unrecoverable(
          "State diff storage cannot reconstruct the finalized state (epoch "
              + checkpoint.getEpoch()
              + ", block root "
              + checkpoint.getRoot()
              + "): "
              + e.getMessage()
              + ". Run `teku debug-tools db verify-state-diffs --data-path=<data path>"
              + " --network=<network>` to inspect; recover by re-syncing from a checkpoint into a"
              + " fresh data directory.",
          e);
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>Refuses a database carrying the draining marker, in every mode. Then, on an archive database
   * whose slot index is empty (a database switched to archive mode from prune or minimal mode, or
   * one drained by {@code prune-state-diffs}), puts the entry of the finalized anchor's node, by
   * the slot of its state, in one transaction, and nothing else: served history starts at that
   * anchor. The nodes stored below it get no entry. When the anchor's node is missing or its
   * metadata cannot be decoded nothing is written, and loading the anchor's state fails next,
   * naming the node: the start is refused there, with the error every mode gives.
   *
   * @return empty: the storage stays this one
   * @throws DatabaseStorageException unrecoverable, naming {@code prune-state-diffs}, when the
   *     draining marker is present
   */
  @Override
  public Optional<HotStateStorage> prepareForNodeStart(final HotUpdaterSource hotUpdaters) {
    if (dao.isStateDiffDraining()) {
      throw DatabaseStorageException.unrecoverable(DRAINING_MESSAGE);
    }
    if (storesFinalizedStates && dao.getEarliestStateDiffFinalizedNode().isEmpty()) {
      dao.getFinalizedCheckpoint().ifPresent(anchor -> indexAnchor(hotUpdaters, anchor));
    }
    return Optional.empty();
  }

  /** Puts the slot index entry of the node of {@code anchor}, when it has a readable one. */
  private void indexAnchor(final HotUpdaterSource hotUpdaters, final Checkpoint anchor) {
    try (final HotUpdater updater = hotUpdaters.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      final boolean indexed;
      try {
        indexed = transaction.indexFinalizedNode(anchor.getRoot());
      } catch (final DatabaseInconsistencyException e) {
        // The anchor's metadata cannot be decoded. Nothing is written, and loading the anchor's
        // state, which follows, refuses the start naming the node
        return;
      }
      if (!indexed) {
        return;
      }
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
    LOG.info(
        "State diff storage serves finalized states from the finalized checkpoint {} on: no"
            + " earlier finalized state is served",
        anchor);
  }

  @Override
  public boolean holdsFinalizedStates() {
    return storesFinalizedStates;
  }

  /**
   * {@inheritDoc}
   *
   * <p>Writes nothing: the finalized states of an archive database are the DAG's nodes.
   */
  @Override
  public void addFinalizedState(
      final FinalizedUpdater updater, final Bytes32 blockRoot, final BeaconState state) {
    checkState(storesFinalizedStates, "Not the state diff storage of an archive database");
  }

  @Override
  public InitialAnchorStorage storeInitialAnchor(
      final HotUpdater updater, final Checkpoint anchorCheckpoint, final BeaconState anchorState) {
    final StateDiffDagTransaction anchorSnapshot =
        writeAnchorSnapshot(updater, anchorCheckpoint, anchorState);
    return new InitialAnchorStorage(this, anchorSnapshot::publishAfterCommit);
  }

  /**
   * What an operator does with a database on which state diff storage found an inconsistency: the
   * database is kept for inspection, then restored from a backup or replaced by a new sync. On an
   * {@code archive} database a fresh checkpoint sync does not bring back the history stored before
   * its checkpoint.
   */
  static String recoveryAdvice(final boolean archive) {
    return "The database is kept as it is for inspection, not wiped: inspect it with `teku"
        + " debug-tools db verify-state-diffs --data-path=<data path> --network=<network>`, then"
        + " restore a backup of the data directory or sync again into a fresh data directory."
        + (archive
            ? " This is an archive database: a backup restores its history, while a fresh"
                + " checkpoint sync starts history at its checkpoint and does not bring back the"
                + " finalized states stored before it."
            : "");
  }

  /**
   * Rejects the database carrying the state diff mode {@code marker} unless this build reads its
   * nodes.
   *
   * @throws DatabaseStorageException unrecoverable, for a marker written by another build
   */
  static void checkStateDiffMode(final Bytes marker) {
    if (!marker.equals(STATE_DIFF_MODE_MARKER)) {
      throw DatabaseStorageException.unrecoverable(
          "Unknown state diff storage format "
              + marker
              + ": the database was written by another build of Teku");
    }
  }

  /**
   * Rejects prune and minimal mode for a database whose state diff storage holds the finalized
   * states kept in archive mode, known by its slot index, whose first key is {@code
   * firstIndexedSlot}: their retention keeps only the anchor's and the hot blocks' chains, and
   * would delete that history at the first finalization.
   *
   * @throws DatabaseStorageException unrecoverable, naming the way out
   */
  static void checkStorageMode(
      final StateStorageMode storageMode, final Optional<UInt64> firstIndexedSlot) {
    if (!storageMode.storesFinalizedStates() && firstIndexedSlot.isPresent()) {
      throw DatabaseStorageException.unrecoverable(
          "State diff storage holds finalized states kept in archive mode (from slot "
              + firstIndexedSlot.get()
              + "), which "
              + storageMode
              + " mode does not keep. Stop the node and run `teku debug-tools db prune-state-diffs"
              + " --data-path=<data path> --network=<network>` to delete them, then start again;"
              + " or keep running with --data-storage-mode=archive."
              + PRUNE_STOPPED_AT_A_NODE_NOTE);
    }
  }

  /**
   * Rejects a limited number of retained finalized states, {@code retainedSlots} other than 0, in a
   * mode that stores finalized states: state diff storage keeps every finalized state from the
   * start of its history.
   *
   * @throws InvalidConfigurationException naming the option to remove
   */
  static void checkRetainedSlots(final StateStorageMode storageMode, final long retainedSlots) {
    if (storageMode.storesFinalizedStates() && retainedSlots > 0) {
      throw new InvalidConfigurationException(StateDiffDagConfig.RETAINED_SLOTS_MESSAGE);
    }
  }

  /**
   * Writes the state diff mode marker and {@code anchor} as a snapshot node to {@code updater}; on
   * an archive database also the anchor's entry of the slot index, by the slot of {@code
   * anchorState}, where its served history starts.
   *
   * @return the DAG transaction of the snapshot, flushed to {@code updater}: the caller publishes
   *     it with {@link StateDiffDagTransaction#publishAfterCommit()} once it has committed {@code
   *     updater}
   */
  StateDiffDagTransaction writeAnchorSnapshot(
      final HotUpdater updater, final Checkpoint anchor, final BeaconState anchorState) {
    final StateDiffDagTransaction transaction = dag.begin(dao, updater);
    transaction.writeNode(
        anchor.getRoot(), anchorState, anchor.getEpoch(), anchor.getEpoch(), List.of(), true);
    if (storesFinalizedStates) {
      transaction.indexFinalizedNode(anchor.getRoot());
    }
    transaction.flushToUpdater();
    updater.setStateDiffMode(STATE_DIFF_MODE_MARKER);
    return transaction;
  }

  @Override
  public HotStateUpdate startUpdate(final StorageUpdate update) {
    // The anchor being replaced, read before the new finalized checkpoint is written
    final Optional<Checkpoint> previousAnchor = dao.getFinalizedCheckpoint();
    if (update.getFinalizedCheckpoint().isPresent()) {
      reconstructedAnchor = Optional.empty();
    }
    return new HotStateUpdate() {
      // The DAG changes flushed to the hot updater by writeHotStates, published after its commit
      private StateDiffDagTransaction stagedTransaction;

      @Override
      public void writeLatestFinalizedState(final HotUpdater updater) {
        // The finalized checkpoint block state is its node, ensured by writeHotStates
      }

      @Override
      public void writeHotStates(final HotUpdater updater) {
        stagedTransaction = updateStateDiffDag(updater, update, previousAnchor);
      }

      @Override
      public String describeHotStatesWriteTime(final long millis) {
        return String.format(", state diff time: %d ms", millis);
      }

      @Override
      public void publishAfterCommit() {
        checkState(stagedTransaction != null, "No state diff DAG changes were written");
        stagedTransaction.publishAfterCommit();
      }
    };
  }

  /**
   * {@inheritDoc}
   *
   * <p>The nodes of the blocks, except those that a remaining node is reconstructed from ({@link
   * StateDiffDagTransaction#deleteNodesOfBlocksAndFlush}). On an archive database no later
   * finalization would delete them: it deletes only the nodes of the fork blocks it prunes itself.
   *
   * @throws DatabaseInconsistencyException when a stored node or count is too damaged to tell what
   *     can be deleted; the caller must not commit
   */
  @Override
  public Runnable deleteHotStates(final HotUpdater updater, final Set<Bytes32> blockRoots) {
    final Bytes32 anchorRoot = dao.getFinalizedCheckpoint().orElseThrow().getRoot();
    final StateDiffDagTransaction transaction = dag.begin(dao, updater);
    try {
      transaction.deleteNodesOfBlocksAndFlush(anchorRoot, blockRoots);
    } catch (final StateDiffVerificationException e) {
      throw new DatabaseInconsistencyException(
          "Cannot delete the state diff nodes of hot blocks: the chain of the finalized anchor "
              + anchorRoot
              + " is broken ("
              + e.getMessage()
              + "). Run verify-state-diffs to inspect the database",
          e);
    }
    return transaction::publishAfterCommit;
  }

  /**
   * Applies the state diff DAG changes of {@code update} to the hot transaction: writes the nodes
   * of the hot states, then on finalization moves the DAG's anchor, creating its node late when it
   * has none, and applies the finalized retention, which also deletes the nodes of pruned fork
   * blocks. Nothing is deleted before the anchor moves. The supernode reference changes are written
   * to {@code updater} before it is committed.
   *
   * @return the DAG transaction, flushed to {@code updater}, to publish once {@code updater} is
   *     committed
   * @throws DatabaseInconsistencyException when the stored nodes are found inconsistent: the
   *     anchor's node exists and its chain is broken, a node to delete fails the delete rule, a
   *     stored reference count is missing or would go below zero, or a newly finalized root's
   *     metadata cannot be decoded on an archive database. It is raised before {@code updater} is
   *     committed, so the update commits nothing of the hot transaction
   */
  private StateDiffDagTransaction updateStateDiffDag(
      final HotUpdater updater,
      final StorageUpdate update,
      final Optional<Checkpoint> previousAnchor) {
    final Optional<Bytes32> previousAnchorRoot = previousAnchor.map(Checkpoint::getRoot);
    final StateDiffDagTransaction transaction = dag.begin(dao, updater);
    // Oldest first, so a node can be the previous node of a later one in the same update
    update.getHotStates().entrySet().stream()
        .sorted(Comparator.comparing(entry -> entry.getValue().state().getSlot()))
        .forEach(entry -> writeHotStateNode(transaction, entry.getKey(), entry.getValue()));
    update
        .getFinalizedCheckpoint()
        .ifPresent(
            checkpoint ->
                transaction.onAnchorFinalized(
                    checkpoint.getRoot(),
                    update.getLatestFinalizedState().orElseThrow(),
                    checkpoint.getEpoch(),
                    getFinalizedAncestorRoots(
                        update.getFinalizedChildToParentMap(),
                        checkpoint.getRoot(),
                        previousAnchorRoot),
                    retentionRule(update, checkpoint.getRoot())));
    transaction.flushToUpdater();
    return transaction;
  }

  /**
   * The retention rule of a finalization that moves the anchor to {@code anchorRoot}: in prune and
   * minimal mode, the chains of the anchor and of the hot roots that stay hot; on an archive
   * database, the history: the blocks this update finalizes are indexed, the fork blocks it prunes
   * lose their nodes.
   */
  private FinalizedRetention retentionRule(final StorageUpdate update, final Bytes32 anchorRoot) {
    if (storesFinalizedStates) {
      final Map<Bytes32, Bytes32> finalizedChildToParent = update.getFinalizedChildToParentMap();
      return FinalizedRetention.history(
          finalizedChildToParent.keySet(),
          prunedForkRoots(update, finalizedChildToParent, anchorRoot));
    }
    return FinalizedRetention.anchorAndHotChains(hotRootsAfter(update, anchorRoot));
  }

  /**
   * The fork blocks {@code update} prunes: the hot blocks it deletes, minus the blocks of the
   * finalized chain it carries, children and parents, minus the anchor. The update deletes every
   * hot block at or below the finalized slot but the anchor, the canonical ones included.
   *
   * <p>The finalized chain comes from {@link StorageUpdate#getFinalizedChildToParentMap()}, never
   * from {@link StorageUpdate#getFinalizedBlocks()}: the latter holds only the finalized blocks
   * found in the store's block cache, so it misses some, and their canonical nodes would be taken
   * for fork nodes and deleted.
   */
  private static Set<Bytes32> prunedForkRoots(
      final StorageUpdate update,
      final Map<Bytes32, Bytes32> finalizedChildToParent,
      final Bytes32 anchorRoot) {
    final Set<Bytes32> forkRoots = new HashSet<>(update.getDeletedHotBlocks().keySet());
    forkRoots.removeAll(finalizedChildToParent.keySet());
    forkRoots.removeAll(finalizedChildToParent.values());
    forkRoots.remove(anchorRoot);
    return forkRoots;
  }

  /**
   * Hot roots after this update: the stored hot block index, plus the update's hot blocks, minus
   * the hot blocks it deletes, minus the anchor.
   */
  private Set<Bytes32> hotRootsAfter(final StorageUpdate update, final Bytes32 anchorRoot) {
    final Set<Bytes32> hotRoots = storedHotRoots();
    hotRoots.addAll(update.getHotBlocks().keySet());
    hotRoots.removeAll(update.getDeletedHotBlocks().keySet());
    hotRoots.remove(anchorRoot);
    return hotRoots;
  }

  /** The roots of the stored hot block index. Most hot blocks have no node. */
  private Set<Bytes32> storedHotRoots() {
    final Set<Bytes32> hotRoots = new HashSet<>();
    try (final Stream<Map.Entry<Bytes32, BlockCheckpoints>> stored = dao.streamBlockCheckpoints()) {
      stored.forEach(entry -> hotRoots.add(entry.getKey()));
    }
    return hotRoots;
  }

  /**
   * Writes the node of the hot state of {@code blockRoot}.
   *
   * @throws IllegalStateException when the state has no place in the DAG, which a store persisting
   *     checkpoint block states always gives
   */
  private static void writeHotStateNode(
      final StateDiffDagTransaction transaction, final Bytes32 blockRoot, final HotState hotState) {
    final BeaconState state = hotState.state();
    final HotStateNodeInfo nodeInfo =
        hotState
            .nodeInfo()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The state of block "
                            + blockRoot
                            + " at slot "
                            + state.getSlot()
                            + " has no place in the state diff DAG: the store does not persist"
                            + " checkpoint block states"));
    transaction.writeNodeOrSnapshot(
        blockRoot,
        state,
        nodeInfo.firstEpoch(),
        nodeInfo.lastEpoch(),
        nodeInfo.ancestorCheckpointRoots());
  }

  /**
   * The roots of the ancestors of the new anchor {@code anchorRoot} finalized by this update,
   * nearest first, followed by the previous anchor.
   */
  private static List<Bytes32> getFinalizedAncestorRoots(
      final Map<Bytes32, Bytes32> finalizedChildToParent,
      final Bytes32 anchorRoot,
      final Optional<Bytes32> previousAnchorRoot) {
    final List<Bytes32> ancestorRoots = new ArrayList<>();
    Bytes32 current = anchorRoot;
    // Bounded by the map size, so a malformed map cannot loop
    for (int i = 0; i < finalizedChildToParent.size(); i++) {
      final Bytes32 parent = finalizedChildToParent.get(current);
      if (parent == null || previousAnchorRoot.map(parent::equals).orElse(false)) {
        break;
      }
      ancestorRoots.add(parent);
      current = parent;
    }
    previousAnchorRoot.ifPresent(ancestorRoots::add);
    return ancestorRoots;
  }

  /**
   * {@inheritDoc}
   *
   * <p>A node that cannot be reconstructed is reported as absent, so the state is regenerated by
   * replaying blocks from an earlier state, unless it is the finalized anchor's node, which has no
   * fallback. A root without a node answers from the legacy hot state column, or no state, unless
   * it is the finalized anchor's, which always has a node. The read is a {@link
   * StateDiffStableRead}: whether {@code root} is the anchor is decided by the finalized checkpoint
   * of each attempt, and a read across a finalization is made again. A failure is counted, and for
   * a node other than the anchor's logged, only when it is kept: one seen while the finalized
   * checkpoint moved is dropped with its attempt.
   *
   * @throws StateDiffVerificationException when the finalized anchor has no node or its node cannot
   *     be reconstructed
   */
  @Override
  public Optional<BeaconState> getHotState(final Bytes32 root) {
    final HotRead hotRead;
    try {
      hotRead =
          readAtStableCheckpoint(
                  () -> "hot state of block " + root,
                  dao::getFinalizedCheckpoint,
                  finalizedCheckpoint -> Optional.of(readHotState(root, finalizedCheckpoint)))
              .orElse(HotRead.NONE);
    } catch (final StateDiffVerificationException e) {
      // Kept: the anchor's node failed under a finalized checkpoint that did not move
      dag.reportVerificationFailure();
      throw e;
    }
    hotRead.failure().ifPresent(failure -> dag.reportReconstructionFailure(root, failure));
    return hotRead.state();
  }

  /**
   * One attempt of {@link #getHotState}: reconstructs the node of {@code root}, reporting nothing.
   * The anchor's failure is raised, and so is a missing anchor node: every transaction that sets
   * the finalized checkpoint writes the anchor's node. Any other node's failure is returned with no
   * state, its caller replaying blocks instead; any other root without a node answers from the
   * legacy hot state column.
   */
  private HotRead readHotState(final Bytes32 root, final Optional<Checkpoint> finalizedCheckpoint) {
    final boolean finalizedAnchor =
        finalizedCheckpoint.map(Checkpoint::getRoot).map(root::equals).orElse(false);
    Optional<BeaconState> nodeState;
    Optional<StateDiffVerificationException> failure = Optional.empty();
    try {
      nodeState = dag.reconstructUnreported(dao, root);
    } catch (final StateDiffVerificationException e) {
      if (finalizedAnchor) {
        throw e;
      }
      nodeState = Optional.empty();
      failure = Optional.of(e);
    }
    if (finalizedAnchor && nodeState.isEmpty()) {
      throw new StateDiffVerificationException(
          "No state diff node for the finalized checkpoint's block " + root);
    }
    // States of hot blocks written before the switch to state diffs stay in the legacy column until
    // their blocks are pruned; the anchor's state is always its node
    return new HotRead(nodeState.or(() -> dao.getHotState(root)), failure);
  }

  /**
   * {@inheritDoc}
   *
   * <p>The nodes retained for themselves, whose reconstruction chains are the retained nodes: the
   * finalized checkpoint's, the hot blocks', and on an archive database every node the slot index
   * names.
   */
  @Override
  public StateDiffVerificationReport verify() {
    return dag.verify(dao, () -> Optional.of(retentionSeeds()));
  }

  /**
   * The stored nodes that the finalized retention keeps for themselves: the finalized checkpoint's
   * node, named by the checkpoint since its block may be absent, the nodes of the hot blocks, and
   * on an archive database the nodes the slot index names. Most hot blocks have no node.
   */
  private Set<Bytes32> retentionSeeds() {
    final Set<Bytes32> seeds = storedHotRoots();
    dao.getFinalizedCheckpoint().map(Checkpoint::getRoot).ifPresent(seeds::add);
    if (storesFinalizedStates) {
      try (final Stream<ColumnEntry<UInt64, Bytes32>> index =
          dao.streamStateDiffFinalizedNodesBySlot()) {
        index.forEach(entry -> seeds.add(entry.getValue()));
      }
    }
    return seeds;
  }

  /**
   * {@inheritDoc}
   *
   * <p>The DAG's drain ({@link StateDiffDag#drain}), with the finalized checkpoint's root and the
   * roots of the stored hot block index. It rebuilds the anchor's state before it writes anything.
   *
   * @throws DatabaseStorageException unrecoverable, naming {@code verify-state-diffs}, when the
   *     anchor's state cannot be rebuilt; nothing is written in that case
   * @throws DatabaseInconsistencyException when the stored nodes or supernode counts are found
   *     damaged. A node to delete that fails the delete rule is found before anything is written.
   *     Damaged counts are found by the batch that changes them, which commits nothing, while the
   *     batches before it stay committed and the draining marker stays set. The message is the
   *     failed check's, followed by what this run wrote and what the operator does next; the failed
   *     check is its cause
   */
  @Override
  public StateDiffPruneReport pruneNodes(
      final HotUpdaterSource hotUpdaters, final Consumer<StateDiffPruneReport> progress) {
    final Bytes32 anchorRoot =
        dao.getFinalizedCheckpoint()
            .orElseThrow(() -> new IllegalStateException("No finalized checkpoint"))
            .getRoot();
    // The totals of the batches committed so far
    final AtomicLong deletedNodes = new AtomicLong();
    try {
      return dag.drain(
          dao,
          hotUpdaters,
          anchorRoot,
          storedHotRoots(),
          report -> {
            deletedNodes.set(report.deletedNodes());
            progress.accept(report);
          });
    } catch (final StateDiffVerificationException e) {
      throw DatabaseStorageException.unrecoverable(
          "Cannot prune state diff storage: "
              + e.getMessage()
              + ". Nothing was written. Run `teku debug-tools db verify-state-diffs"
              + " --data-path=<data path> --network=<network>` to inspect.",
          e);
    } catch (final DatabaseInconsistencyException e) {
      // The marker is the first write of a run: without it, this run and every one before it wrote
      // nothing
      throw new DatabaseInconsistencyException(
          dao.isStateDiffDraining()
              ? drainStoppedMessage(e.getMessage(), deletedNodes.get())
              : drainRefusedMessage(e.getMessage()),
          e);
    }
  }

  /** The message of a drain refused by {@code failure} before the draining marker was set. */
  private String drainRefusedMessage(final String failure) {
    return failure
        + ". Nothing was written"
        + (storesFinalizedStates
            ? ": a node still starts on this database with --data-storage-mode=archive."
            : ".")
        + " Running prune-state-diffs again stops at the same node. "
        + recoveryAdvice(storesFinalizedStates);
  }

  /**
   * The message of a drain stopped by {@code failure} with the draining marker set, by this run or
   * an earlier one, after the batches this run committed deleted {@code deletedNodes} nodes.
   */
  private String drainStoppedMessage(final String failure, final long deletedNodes) {
    return failure
        + ". prune-state-diffs stopped after deleting "
        + (deletedNodes == 1 ? "1 node" : deletedNodes + " nodes")
        + " in this run. The draining marker stays set, so no node starts on this database, and"
        + " running the command again stops at the same place."
        + (storesFinalizedStates
            ? " The archive may be partly drained: the finalized states of the nodes that this or"
                + " an earlier run deleted are gone."
            : "")
        + " "
        + recoveryAdvice(storesFinalizedStates);
  }

  private record ReconstructedAnchor(Bytes32 blockRoot, BeaconState state) {}

  /**
   * What one attempt of {@link #getHotState} answers: the state, and the failure of a node other
   * than the anchor's that answered no state, to report once the attempt is kept.
   */
  private record HotRead(
      Optional<BeaconState> state, Optional<StateDiffVerificationException> failure) {
    static final HotRead NONE = new HotRead(Optional.empty(), Optional.empty());
  }
}
