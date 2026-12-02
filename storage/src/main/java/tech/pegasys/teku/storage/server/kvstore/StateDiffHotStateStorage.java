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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.HotState;
import tech.pegasys.teku.storage.api.HotStateNodeInfo;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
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
 * <p>On an archive database the DAG also holds the finalized states: every finalized node from the
 * window start on is kept and served, either all of them since the switch (no retention window) or
 * those of the last {@code retainedSlots} slots before the finalized checkpoint plus the
 * reconstruction chain of the oldest one (decision 43).
 *
 * <p>Only an archive database has a window start. One that has it is refused in prune and minimal
 * mode ({@link #checkStorageMode}), whose retention would never delete those finalized nodes:
 * {@link #pruneNodes} deletes them, offline, and removes the start (decisions log entry 98).
 */
class StateDiffHotStateStorage implements HotStateStorage {
  private static final Logger LOG = LogManager.getLogger();

  /** The state diff mode marker this build writes and reads: the format of the nodes. */
  private static final Bytes STATE_DIFF_MODE_MARKER = Bytes.of(2);

  /**
   * How far the window start moves at one finalization, so that a backlog (a lowered window, or a
   * database that kept everything) is deleted in bounded steps.
   */
  static final int MAX_WINDOW_STEP_EPOCHS = 256;

  private final KvStoreCombinedDao dao;
  private final StateDiffDag dag;
  private final Spec spec;
  private final boolean storesFinalizedStates;
  private final long retainedSlots;

  /**
   * The finalized anchor state reconstructed from the state diff DAG when the store was loaded,
   * reused while the finalized checkpoint keeps its block root and cleared when an update sets a
   * finalized checkpoint.
   */
  private volatile Optional<ReconstructedAnchor> reconstructedAnchor = Optional.empty();

  StateDiffHotStateStorage(
      final KvStoreCombinedDao dao,
      final StateDiffDag dag,
      final Spec spec,
      final boolean storesFinalizedStates,
      final long retainedSlots) {
    this.dao = dao;
    this.dag = dag;
    this.spec = spec;
    this.storesFinalizedStates = storesFinalizedStates;
    this.retainedSlots = retainedSlots;
  }

  @Override
  public boolean isStateDiffStorage() {
    return true;
  }

  /**
   * {@inheritDoc}
   *
   * <p>On an archive database, the state of the node of the checkpoint block of {@code maxSlot}'s
   * epoch (the latest finalized block at or before the epoch's start slot), or of the latest
   * earlier checkpoint block with a node when that node was skipped (decision 54); empty before the
   * window start (history before the switch to state diff storage is not served, decision 13, and
   * {@code --reconstruct-historic-states} is rejected with state diffs, decision 62). When the
   * window start epoch's own node was skipped, the oldest retained node lies below the start
   * (decision 62): the fallback reaches the one checkpoint block before the start epoch's.
   *
   * @throws StateDiffVerificationException when the node cannot be reconstructed
   */
  @Override
  public Optional<BeaconState> getLatestAvailableFinalizedState(final UInt64 maxSlot) {
    if (!storesFinalizedStates) {
      return dao.getLatestAvailableFinalizedState(maxSlot);
    }
    final UInt64 epoch = spec.computeEpochAtSlot(maxSlot);
    final Optional<UInt64> windowStart = dao.getStateDiffWindowStart();
    if (windowStart.isEmpty()) {
      // Without a recorded start, only the checkpoint block of the epoch itself is looked up
      return checkpointBlock(epoch).flatMap(block -> dag.reconstruct(dao, block.getRoot()));
    }
    if (epoch.isLessThan(windowStart.get())) {
      return Optional.empty();
    }
    return findCheckpointNode(epoch, windowStart.get(), root -> dag.reconstruct(dao, root));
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
    if (storesFinalizedStates) {
      dao.getStateDiffWindowStart().ifPresent(dag::recordWindowStart);
    }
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
              + ". Run `teku debug-tools db verify-state-diffs --data-path=<data path>` to"
              + " inspect; recover by re-syncing from a checkpoint into a fresh data directory.",
          e);
    }
  }

  @Override
  public Optional<HotStateStorage> activateIfRequested(final HotUpdaterSource hotUpdaters) {
    return Optional.empty();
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
   * states kept in archive mode, recorded by the window start {@code windowStart}: their retention
   * keeps the finalized anchor's chain and would never delete them.
   *
   * @throws DatabaseStorageException unrecoverable, naming the way out
   */
  static void checkStorageMode(
      final StateStorageMode storageMode, final Optional<UInt64> windowStart) {
    if (!storageMode.storesFinalizedStates() && windowStart.isPresent()) {
      throw DatabaseStorageException.unrecoverable(
          "State diff storage holds finalized states kept in archive mode (from epoch "
              + windowStart.get()
              + "), which "
              + storageMode
              + " mode does not keep. Stop the node and run `teku debug-tools db prune-state-diffs"
              + " --data-path=<data path> --network=<network>` to delete them, then start again;"
              + " or keep running with --data-storage-mode=archive.");
    }
  }

  /**
   * Writes the state diff mode marker and {@code anchor} as a snapshot node to {@code updater}; on
   * an archive database, the finalized history served from the DAG starts at the anchor's epoch.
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
      transaction.setWindowStart(anchor.getEpoch());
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
   * Applies the state diff DAG changes of {@code update} to the hot transaction: writes the nodes
   * of the hot states, then on finalization moves the DAG's anchor (which repairs the anchor node
   * when its chain cannot be loaded) and applies the finalized retention, then deletes the nodes of
   * pruned fork blocks. The supernode reference changes are written to {@code updater} before it is
   * committed.
   *
   * @return the DAG transaction, flushed to {@code updater}, to publish once {@code updater} is
   *     committed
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
                    previousAnchorRoot,
                    checkpoint.getRoot(),
                    update.getLatestFinalizedState().orElseThrow(),
                    checkpoint.getEpoch(),
                    getFinalizedAncestorRoots(
                        update.getFinalizedChildToParentMap(),
                        checkpoint.getRoot(),
                        previousAnchorRoot),
                    update.getFinalizedChildToParentMap().keySet(),
                    finalizedRetention(transaction, previousAnchor, checkpoint.getEpoch())));
    transaction.deleteNodes(getPrunedForkBlockRoots(update));
    transaction.flushToUpdater();
    return transaction;
  }

  /**
   * The finalized nodes to keep when the anchor moves to {@code anchorEpoch}: the anchor's chain in
   * prune mode; on an archive database every node without a retention window, else the window of
   * the configured slots before the anchor, whose start moves by at most {@value
   * #MAX_WINDOW_STEP_EPOCHS} epochs at a time. The window's checkpoint roots are read from the
   * finalized blocks, which the update has already written.
   *
   * <p>An archive database without a recorded window start (switched to archive mode, or to state
   * diff storage before windows existed) kept no finalized node before the previous anchor's chain:
   * its history is recorded to start at the previous anchor, and nothing is deleted this time.
   */
  private FinalizedRetention finalizedRetention(
      final StateDiffDagTransaction transaction,
      final Optional<Checkpoint> previousAnchor,
      final UInt64 anchorEpoch) {
    if (!storesFinalizedStates) {
      return FinalizedRetention.anchorChain();
    }
    final Optional<UInt64> recordedStart = dao.getStateDiffWindowStart();
    if (recordedStart.isEmpty()) {
      final UInt64 start = previousAnchor.map(Checkpoint::getEpoch).orElse(anchorEpoch);
      LOG.info(
          "State diff storage serves finalized states from epoch {}: no earlier finalized state was"
              + " kept",
          start);
      transaction.setWindowStart(start);
      return FinalizedRetention.all();
    }
    final UInt64 previousStart = recordedStart.get();
    if (retainedSlots == 0) {
      return FinalizedRetention.all();
    }
    final UInt64 targetStart =
        anchorEpoch.minusMinZero(retainedSlots / spec.slotsPerEpoch(anchorEpoch));
    if (!targetStart.isGreaterThan(previousStart)) {
      // Nothing left the window, or it was widened: history already deleted cannot come back
      return FinalizedRetention.all();
    }
    final UInt64 newStart = targetStart.min(previousStart.plus(MAX_WINDOW_STEP_EPOCHS));
    if (newStart.isLessThan(targetStart)) {
      LOG.info(
          "Deleting finalized states before epoch {} from state diff storage, {} epochs at a time:"
              + " the retention window starts at epoch {} now and at epoch {} once caught up",
          newStart,
          MAX_WINDOW_STEP_EPOCHS,
          newStart,
          targetStart);
    }
    return FinalizedRetention.window(
        newStart,
        findCheckpointNode(
            previousStart,
            UInt64.ZERO,
            root -> transaction.hasNode(root) ? Optional.of(root) : Optional.empty()),
        checkpointRoots(previousStart, newStart));
  }

  /**
   * Looks up the node of the checkpoint block of {@code epoch} with {@code load}, or when it has
   * none, of the latest earlier checkpoint block that has one, down to the checkpoint block of
   * {@code lowestEpoch} and then the one checkpoint block before it: the oldest retained node of a
   * window whose start epoch's node was skipped (decisions 54 and 62). A skipped node is the only
   * reason a checkpoint block from {@code lowestEpoch} on has no node; below it, nodes are also
   * deleted, so the walk stops there rather than reaching an older node far below.
   */
  private <T> Optional<T> findCheckpointNode(
      final UInt64 epoch, final UInt64 lowestEpoch, final Function<Bytes32, Optional<T>> load) {
    UInt64 current = epoch;
    while (true) {
      final Optional<SignedBeaconBlock> checkpointBlock = checkpointBlock(current);
      if (checkpointBlock.isEmpty()) {
        return Optional.empty();
      }
      final Optional<T> loaded = load.apply(checkpointBlock.get().getRoot());
      if (loaded.isPresent()) {
        return loaded;
      }
      if (current.isLessThan(lowestEpoch)) {
        return Optional.empty();
      }
      // The next earlier checkpoint block is the one of this block's epoch, or of the epoch before
      // when this block sits on its epoch's start slot
      final UInt64 blockSlot = checkpointBlock.get().getSlot();
      final UInt64 blockEpoch = spec.computeEpochAtSlot(blockSlot);
      final boolean onStartSlot = spec.computeStartSlotAtEpoch(blockEpoch).equals(blockSlot);
      if (onStartSlot && blockEpoch.isZero()) {
        return Optional.empty();
      }
      current = onStartSlot ? blockEpoch.decrement() : blockEpoch;
    }
  }

  /** The distinct checkpoint block roots of the epochs {@code fromEpoch..toEpoch}, oldest first. */
  private List<Bytes32> checkpointRoots(final UInt64 fromEpoch, final UInt64 toEpoch) {
    final List<Bytes32> roots = new ArrayList<>();
    for (UInt64 epoch = fromEpoch; epoch.isLessThanOrEqualTo(toEpoch); epoch = epoch.increment()) {
      checkpointBlock(epoch)
          .map(SignedBeaconBlock::getRoot)
          .filter(root -> roots.isEmpty() || !roots.getLast().equals(root))
          .ifPresent(roots::add);
    }
    return roots;
  }

  /** The latest finalized block at or before the start slot of {@code epoch}. */
  private Optional<SignedBeaconBlock> checkpointBlock(final UInt64 epoch) {
    return dao.getLatestFinalizedBlockAtSlot(spec.computeStartSlotAtEpoch(epoch));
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

  /** The pruned hot blocks that are not on the finalized chain. */
  private static Set<Bytes32> getPrunedForkBlockRoots(final StorageUpdate update) {
    if (update.getDeletedHotBlocks().isEmpty()) {
      return Set.of();
    }
    final Map<Bytes32, Bytes32> finalizedChildToParent = update.getFinalizedChildToParentMap();
    final Set<Bytes32> finalizedRoots = new HashSet<>(finalizedChildToParent.keySet());
    finalizedRoots.addAll(finalizedChildToParent.values());
    return update.getDeletedHotBlocks().keySet().stream()
        .filter(root -> !finalizedRoots.contains(root))
        .collect(Collectors.toSet());
  }

  /**
   * {@inheritDoc}
   *
   * <p>A node that cannot be reconstructed is reported as absent, so the state is regenerated by
   * replaying blocks from an earlier state, unless it is the finalized anchor's node, which has no
   * fallback.
   *
   * @throws StateDiffVerificationException when the finalized anchor's node cannot be reconstructed
   */
  @Override
  public Optional<BeaconState> getHotState(final Bytes32 root) {
    final boolean finalizedAnchor =
        dao.getFinalizedCheckpoint().map(Checkpoint::getRoot).orElse(Bytes32.ZERO).equals(root);
    final Optional<BeaconState> nodeState =
        finalizedAnchor ? dag.reconstruct(dao, root) : dag.reconstructOrEmpty(dao, root);
    // States written before the switch to state diffs stay in the legacy column until pruned
    return nodeState.or(() -> dao.getHotState(root));
  }

  @Override
  public StateDiffVerificationReport verify() {
    return dag.verify(dao, this::retentionSeeds);
  }

  /**
   * The stored nodes, of {@code nodeRoots}, that the finalized retention keeps for themselves; the
   * retained nodes are these and their reconstruction chains (decisions log entry 96):
   *
   * <ul>
   *   <li>the finalized checkpoint's node, named by the checkpoint since its block may be absent;
   *   <li>the nodes of the hot blocks;
   *   <li>on an archive database, the nodes of the finalized blocks after the window start, and the
   *       oldest retained node, found by the retention's own walk from the start.
   * </ul>
   *
   * @return empty on an archive database without a recorded window start, whose retained nodes are
   *     decided at its next finalization
   */
  private Optional<Set<Bytes32>> retentionSeeds(final Set<Bytes32> nodeRoots) {
    final Set<Bytes32> seeds = new HashSet<>();
    if (storesFinalizedStates) {
      final Optional<UInt64> windowStart = dao.getStateDiffWindowStart();
      if (windowStart.isEmpty()) {
        return Optional.empty();
      }
      final UInt64 startSlot = spec.computeStartSlotAtEpoch(windowStart.get());
      nodeRoots.stream()
          .filter(
              root ->
                  dao.getSlotForFinalizedBlockRoot(root)
                      .filter(slot -> slot.isGreaterThan(startSlot))
                      .isPresent())
          .forEach(seeds::add);
      findCheckpointNode(
              windowStart.get(), UInt64.ZERO, root -> Optional.of(root).filter(nodeRoots::contains))
          .ifPresent(seeds::add);
    }
    seeds.addAll(anchorAndHotBlockRoots());
    return Optional.of(seeds);
  }

  /**
   * The roots whose nodes every mode keeps, and whose reconstruction chains are all that prune and
   * minimal mode keep: the finalized checkpoint's, named by the checkpoint since its block may be
   * absent, and the hot blocks'. Most hot blocks have no node.
   */
  private Set<Bytes32> anchorAndHotBlockRoots() {
    final Set<Bytes32> roots = new HashSet<>();
    dao.getFinalizedCheckpoint().map(Checkpoint::getRoot).ifPresent(roots::add);
    try (final Stream<Map.Entry<Bytes, Bytes>> hotBlocks = dao.streamHotBlocksAsSsz()) {
      hotBlocks.map(hotBlock -> Bytes32.wrap(hotBlock.getKey())).forEach(roots::add);
    }
    return roots;
  }

  /**
   * {@inheritDoc}
   *
   * <p>The window start is first moved to the finalized checkpoint's epoch, whose node is kept: an
   * archive database opened after an interrupted run serves no epoch whose nodes may be gone, and
   * prune and minimal mode stay refused until a later run has deleted the rest and removed the
   * start.
   *
   * @throws DatabaseStorageException unrecoverable, when the chain of a node to keep cannot be
   *     loaded; nothing is deleted in that case
   */
  @Override
  public StateDiffPruneReport pruneNodes(
      final HotUpdaterSource hotUpdaters, final Consumer<StateDiffPruneReport> progress) {
    final Checkpoint anchor =
        dao.getFinalizedCheckpoint()
            .orElseThrow(() -> new IllegalStateException("No finalized checkpoint"));
    final Set<Bytes32> retainedRoots = rootsToKeep(anchor);
    final Optional<UInt64> windowStart = dao.getStateDiffWindowStart();
    if (windowStart.filter(start -> !start.equals(anchor.getEpoch())).isPresent()) {
      updateWindowStart(hotUpdaters, transaction -> transaction.setWindowStart(anchor.getEpoch()));
    }
    final StateDiffPruneReport report =
        dag.deleteNodesExcept(dao, hotUpdaters, retainedRoots, progress);
    if (windowStart.isPresent()) {
      updateWindowStart(hotUpdaters, StateDiffDagTransaction::clearWindowStart);
    }
    return report;
  }

  /**
   * The roots of the nodes {@link #pruneNodes} keeps: the reconstruction chains of the anchor's
   * node and of the hot nodes.
   *
   * @throws DatabaseStorageException unrecoverable, when a chain cannot be loaded or the anchor has
   *     no node, since without its chain every finalized node would be deleted
   */
  private Set<Bytes32> rootsToKeep(final Checkpoint anchor) {
    final Set<Bytes32> retainedRoots;
    try {
      retainedRoots = dag.chainRoots(dao, anchorAndHotBlockRoots());
    } catch (final StateDiffVerificationException e) {
      throw cannotTellNodesToKeep(e.getMessage(), e);
    }
    if (!retainedRoots.contains(anchor.getRoot())) {
      throw cannotTellNodesToKeep(
          "No state diff node for the finalized checkpoint root " + anchor.getRoot(), null);
    }
    return retainedRoots;
  }

  private static DatabaseStorageException cannotTellNodesToKeep(
      final String reason, final Throwable cause) {
    return DatabaseStorageException.unrecoverable(
        "Cannot tell the state diff nodes to keep: "
            + reason
            + ". Nothing was deleted. Run `teku debug-tools db verify-state-diffs"
            + " --data-path=<data path>` to inspect.",
        cause);
  }

  private void updateWindowStart(
      final HotUpdaterSource hotUpdaters, final Consumer<StateDiffDagTransaction> change) {
    try (final HotUpdater updater = hotUpdaters.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      change.accept(transaction);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
  }

  private record ReconstructedAnchor(Bytes32 blockRoot, BeaconState state) {}
}
