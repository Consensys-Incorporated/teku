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

package tech.pegasys.teku.storage.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.THROWABLE;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.DelayedExecutorAsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.events.ChannelExceptionHandler;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.exceptions.FatalServiceFailureException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.storage.api.CombinedStorageChannel;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.WeakSubjectivityUpdate;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.server.kvstore.StateDiffStorageFaults;
import tech.pegasys.teku.storage.storageSystem.FileBackedStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

/**
 * Follows a storage update that finds a state diff RocksDB database inconsistent along the path a
 * running node uses: a store transaction commit that does not wait for the database, the
 * asynchronous storage event channel, the retrying update channel, and the chain storage in front
 * of the database. The fatal handler is the one the node gives both the event channel and the
 * delivering thread; here it records what reaches it.
 */
class StateDiffInconsistencyFatalDeliveryTest {
  private static final Duration WAIT = Duration.ofSeconds(30);

  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(100);
  private final AtomicInteger pauses = new AtomicInteger(0);
  private final List<Throwable> fatalFailures = new CopyOnWriteArrayList<>();
  private final SafeFuture<Throwable> firstFatalFailure = new SafeFuture<>();

  @TempDir private Path dataDir;

  private StorageSystem storageSystem;
  private StorageUpdateChannel database;
  private EventChannels eventChannels;
  private CombinedStorageChannel storageChannel;

  @BeforeEach
  void setUp() {
    storageSystem =
        FileBackedStorageSystemBuilder.create()
            .specProvider(spec)
            .dataDir(dataDir)
            .version(DatabaseVersion.V6)
            .storageMode(StateStorageMode.PRUNE)
            .stateDiffsEnabled(true)
            .build();
    // The chain storage in front of the database, counting the updates that reach it
    database = mock(StorageUpdateChannel.class, delegatesTo(storageSystem.chainStorage()));
    final ChannelExceptionHandler channelExceptionHandler =
        (error, subscriber, invokedMethod, args) -> onFatalFailure(error);
    eventChannels = new EventChannels(channelExceptionHandler, new StubMetricsSystem(), false);
    eventChannels.subscribe(
        CombinedStorageChannel.class,
        new CombinedStorageChannelSplitter(
            SYNC_RUNNER,
            new RetryingStorageUpdateChannel(
                database, timeProvider, () -> true, this::pauseBeforeRetry, this::onFatalFailure),
            storageSystem.chainStorage()));
    storageChannel =
        eventChannels.getPublisher(
            CombinedStorageChannel.class, DelayedExecutorAsyncRunner.create());
  }

  @AfterEach
  void tearDown() throws Exception {
    assertThat(eventChannels.stop()).succeedsWithin(WAIT);
    storageSystem.close();
  }

  @Test
  void brokenAnchorChainReachesTheFatalHandlerAtOnceAndStopsLaterUpdates() {
    final ChainUpdater chainUpdater = storageSystem.chainUpdater();
    chainUpdater.initializeGenesis();
    // One block per epoch, on its start slot: each has a node, a diff on the one before
    for (int epoch = 1; epoch <= 4; epoch++) {
      chainUpdater.advanceChain(spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    }
    final SignedBlockAndState anchor =
        storageSystem.chainBuilder().getLatestBlockAndStateAtEpochBoundary(3);
    final Bytes32 lostLink =
        StateDiffStorageFaults.parentNodeRoot(storageSystem.database(), anchor.getRoot());
    final Optional<Checkpoint> storedCheckpoint = storageSystem.database().getFinalizedCheckpoint();
    // The node of epoch 2, on the chain of the next anchor's node, is lost
    StateDiffStorageFaults.deleteNode(storageSystem.database(), lostLink);
    final UpdatableStore store = storageSystem.recentChainData().getStore();

    final StoreTransaction finalization = store.startTransaction(storageChannel);
    finalization.setFinalizedCheckpoint(new Checkpoint(UInt64.valueOf(3), anchor.getRoot()), false);
    // The ordinary path: the commit completes without waiting for the storage update
    assertThat(finalization.commit()).isCompleted();

    assertThat(firstFatalFailure)
        .succeedsWithin(WAIT)
        .asInstanceOf(THROWABLE)
        .isInstanceOf(FatalServiceFailureException.class);
    final DatabaseInconsistencyException inconsistency =
        ExceptionUtil.getCause(
                firstFatalFailure.getImmediately(), DatabaseInconsistencyException.class)
            .orElseThrow();
    assertThat(inconsistency)
        .hasMessageContaining(
            "Cannot finalize the state diff node of anchor "
                + anchor.getRoot()
                + ": node "
                + lostLink
                + " of its chain is broken, it is missing")
        .hasMessageContaining("verify-state-diffs")
        .hasMessageContaining("not wiped");
    // One attempt, no retry pause
    verify(database, times(1)).onStorageUpdate(any());
    assertThat(pauses).hasValue(0);
    assertThat(storageSystem.database().getFinalizedCheckpoint()).isEqualTo(storedCheckpoint);

    // A later update never reaches the database
    final SignedBlockAndState nextBlock =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(5)));
    final StoreTransaction later = store.startTransaction(storageChannel);
    later.putBlockAndState(nextBlock, spec.calculateBlockCheckpoints(nextBlock.getState()));
    assertThat(later.commit()).isCompleted();
    assertThat(
            storageChannel.onWeakSubjectivityUpdate(
                WeakSubjectivityUpdate.clearWeakSubjectivityCheckpoint()))
        .failsWithin(WAIT)
        .withThrowableThat()
        .withRootCauseInstanceOf(ShuttingDownException.class);
    verify(database, times(1)).onStorageUpdate(any());
    assertThat(storageSystem.database().getHotBlock(nextBlock.getRoot())).isEmpty();
    assertThat(fatalFailures).hasSize(1);
  }

  /** Stands in for the retry delay: counts the pauses and lets the delay elapse. */
  private void pauseBeforeRetry() {
    pauses.incrementAndGet();
    timeProvider.advanceTimeByMillis(RetryingStorageUpdateChannel.RETRY_DELAY_MS);
  }

  private void onFatalFailure(final Throwable error) {
    fatalFailures.add(error);
    firstFatalFailure.complete(error);
  }
}
