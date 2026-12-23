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

import com.google.errorprone.annotations.MustBeClosed;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.FinalizedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdaterSource;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDagTransaction;

/**
 * Stores each selected hot state and the state of the finalized checkpoint block in full. When
 * state diff storage is requested, this database switches to it once it has a finalized state to
 * start the DAG from.
 */
class FullHotStateStorage implements HotStateStorage {
  private static final Logger LOG = LogManager.getLogger();

  private final KvStoreCombinedDao dao;
  private final Optional<StateDiffHotStateStorage> requestedStateDiffStorage;

  /** {@code requestedStateDiffStorage} is the state diff storage to switch to, when requested. */
  FullHotStateStorage(
      final KvStoreCombinedDao dao,
      final Optional<StateDiffHotStateStorage> requestedStateDiffStorage) {
    this.dao = dao;
    this.requestedStateDiffStorage = requestedStateDiffStorage;
  }

  @Override
  public boolean isStateDiffStorage() {
    return false;
  }

  @Override
  public Optional<BeaconState> getLatestAvailableFinalizedState(final UInt64 maxSlot) {
    return dao.getLatestAvailableFinalizedState(maxSlot);
  }

  @Override
  @MustBeClosed
  public Stream<UInt64> streamFinalizedStateSlots(final UInt64 startSlot, final UInt64 endSlot) {
    return dao.streamFinalizedStateSlots(startSlot, endSlot);
  }

  @Override
  public Optional<BeaconState> getLatestFinalizedState() {
    return dao.getLatestFinalizedState();
  }

  @Override
  public Optional<BeaconState> loadLatestFinalizedState() {
    return dao.getLatestFinalizedState();
  }

  /**
   * {@inheritDoc}
   *
   * <p>When state diff storage is requested and the database has a full finalized state: write the
   * finalized anchor as a snapshot node, set the mode marker and delete the full state, all in one
   * transaction, then publish the snapshot's outcomes once that transaction is committed. On an
   * archive database that transaction also puts the anchor's entry of the slot index, and the
   * switch is logged as a warning: the finalized states the archive stored before it are no longer
   * served. A database without a finalized state switches when its initial anchor is stored.
   */
  @Override
  public Optional<HotStateStorage> prepareForNodeStart(final HotUpdaterSource hotUpdaters) {
    if (requestedStateDiffStorage.isEmpty()) {
      return Optional.empty();
    }
    final Optional<BeaconState> latestFinalizedState = dao.getLatestFinalizedState();
    if (latestFinalizedState.isEmpty()) {
      return Optional.empty();
    }
    final Checkpoint finalizedCheckpoint = dao.getFinalizedCheckpoint().orElseThrow();
    final StateDiffHotStateStorage stateDiffStorage = requestedStateDiffStorage.get();
    try (final HotUpdater updater = hotUpdaters.hotUpdater()) {
      final StateDiffDagTransaction anchorSnapshot =
          stateDiffStorage.writeAnchorSnapshot(
              updater, finalizedCheckpoint, latestFinalizedState.get());
      updater.deleteLatestFinalizedState();
      updater.commit();
      anchorSnapshot.publishAfterCommit();
    }
    if (stateDiffStorage.storesFinalizedStates()) {
      // A read by slot now uses the slot index only, which starts at the anchor, and nothing
      // deletes the legacy finalized states: the switch cannot be undone
      LOG.warn(
          "Switched the archive database to state diff storage at finalized checkpoint {}:"
              + " finalized states are served from slot {} on. The finalized states stored"
              + " before the switch are no longer served and stay on disk.",
          finalizedCheckpoint,
          latestFinalizedState.get().getSlot());
    } else {
      LOG.info(
          "Switched the database to state diff storage at finalized checkpoint {}",
          finalizedCheckpoint);
    }
    return Optional.of(stateDiffStorage);
  }

  /**
   * {@inheritDoc}
   *
   * <p>A new database created with state diff storage requested writes its anchor as a snapshot
   * node and uses state diff storage from then on.
   */
  @Override
  public InitialAnchorStorage storeInitialAnchor(
      final HotUpdater updater, final Checkpoint anchorCheckpoint, final BeaconState anchorState) {
    if (requestedStateDiffStorage.isPresent()) {
      return requestedStateDiffStorage
          .get()
          .storeInitialAnchor(updater, anchorCheckpoint, anchorState);
    }
    updater.setLatestFinalizedState(anchorState);
    return new InitialAnchorStorage(this, () -> {});
  }

  @Override
  public boolean holdsFinalizedStates() {
    return false;
  }

  @Override
  public void addFinalizedState(
      final FinalizedUpdater updater, final Bytes32 blockRoot, final BeaconState state) {
    updater.addFinalizedState(blockRoot, state);
  }

  @Override
  public HotStateUpdate startUpdate(final StorageUpdate update) {
    return new HotStateUpdate() {
      @Override
      public void writeLatestFinalizedState(final HotUpdater updater) {
        update.getLatestFinalizedState().ifPresent(updater::setLatestFinalizedState);
      }

      @Override
      public void writeHotStates(final HotUpdater updater) {
        final Map<Bytes32, BeaconState> hotStates =
            update.getHotStates().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().state()));
        updater.addHotStates(hotStates);
      }

      @Override
      public String describeHotStatesWriteTime(final long millis) {
        return "";
      }

      @Override
      public void publishAfterCommit() {
        // Full states have no outcomes to publish
      }
    };
  }

  /**
   * {@inheritDoc}
   *
   * <p>Nothing to do: the DAO deletes a full state with its block.
   */
  @Override
  public Runnable deleteHotStates(final HotUpdater updater, final Set<Bytes32> blockRoots) {
    return () -> {};
  }

  @Override
  public Optional<BeaconState> getHotState(final Bytes32 root) {
    return dao.getHotState(root);
  }

  @Override
  public StateDiffVerificationReport verify() {
    throw new IllegalStateException("State diff storage is not active");
  }

  @Override
  public StateDiffPruneReport pruneNodes(
      final HotUpdaterSource hotUpdaters, final Consumer<StateDiffPruneReport> progress) {
    throw new IllegalStateException("State diff storage is not active");
  }
}
