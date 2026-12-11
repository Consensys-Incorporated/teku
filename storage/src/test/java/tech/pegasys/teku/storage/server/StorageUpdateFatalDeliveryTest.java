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
import static org.junit.jupiter.api.Named.named;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.async.DelayedExecutorAsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.events.ChannelExceptionHandler;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.exceptions.FatalServiceFailureException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.storage.api.CombinedStorageChannel;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.UpdateResult;
import tech.pegasys.teku.storage.api.WeakSubjectivityUpdate;
import tech.pegasys.teku.storage.store.AbstractStoreTest;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

/**
 * Follows a failing storage update along the path a running node uses: a store transaction commit
 * that does not wait for the database, the asynchronous storage event channel, and the retrying
 * update channel in front of a failing storage delegate. The fatal handler is the one the node
 * gives both the event channel and the delivering thread; here it records what reaches it.
 */
class StorageUpdateFatalDeliveryTest extends AbstractStoreTest {
  private static final Duration WAIT = Duration.ofSeconds(30);

  private final StorageUpdateChannel delegate = mock(StorageUpdateChannel.class);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(100);
  private final AtomicInteger pauses = new AtomicInteger(0);
  private final List<Throwable> fatalFailures = new CopyOnWriteArrayList<>();
  private final SafeFuture<Throwable> firstFatalFailure = new SafeFuture<>();

  private EventChannels eventChannels;
  private CombinedStorageChannel storageChannel;
  private UpdatableStore store;

  @BeforeEach
  void setUp() {
    final ChannelExceptionHandler channelExceptionHandler =
        (error, subscriber, invokedMethod, args) -> onFatalFailure(error);
    eventChannels = new EventChannels(channelExceptionHandler, new StubMetricsSystem(), false);
    final RetryingStorageUpdateChannel retryingChannel =
        new RetryingStorageUpdateChannel(
            delegate, timeProvider, () -> true, this::pauseBeforeRetry, this::onFatalFailure);
    eventChannels.subscribe(
        CombinedStorageChannel.class,
        new CombinedStorageChannelSplitter(
            SYNC_RUNNER, retryingChannel, mock(StorageQueryChannel.class)));
    storageChannel =
        eventChannels.getPublisher(
            CombinedStorageChannel.class, DelayedExecutorAsyncRunner.create());
    store = createGenesisStore();
    when(delegate.onWeakSubjectivityUpdate(any())).thenReturn(SafeFuture.COMPLETE);
  }

  @AfterEach
  void tearDown() {
    assertThat(eventChannels.stop()).succeedsWithin(WAIT);
  }

  static Stream<Arguments> retriedFailures() {
    return Stream.of(
        Arguments.of(named("transient failure", new RuntimeException("transient failure"))),
        // Unrecoverable for the database, but not a confirmed inconsistency of the stored data
        Arguments.of(
            named(
                "unrecoverable storage I/O error",
                DatabaseStorageException.unrecoverable("I/O error"))));
  }

  @ParameterizedTest
  @MethodSource("retriedFailures")
  void failureIsRetriedAndSucceedsWithoutReachingTheFatalHandler(final Throwable failure) {
    when(delegate.onStorageUpdate(any()))
        .thenReturn(SafeFuture.failedFuture(failure))
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));

    final SignedBlockAndState block = commitNextBlock();

    awaitEarlierUpdates();
    verify(delegate, times(2)).onStorageUpdate(any());
    assertThat(pauses).hasValue(1);
    assertThat(fatalFailures).isEmpty();
    assertThat(store.containsBlock(block.getRoot())).isTrue();
  }

  @Test
  void retryExhaustionDeliversTerminalFailureToTheFatalHandler() {
    final RuntimeException failure = new RuntimeException("write keeps failing");
    when(delegate.onStorageUpdate(any()))
        .thenAnswer(
            invocation -> {
              timeProvider.advanceTimeBySeconds(31);
              return SafeFuture.failedFuture(failure);
            });

    commitNextBlock();

    assertThat(firstFatalFailure)
        .succeedsWithin(WAIT)
        .asInstanceOf(THROWABLE)
        .isInstanceOf(FatalServiceFailureException.class)
        .hasRootCause(failure);
    // Started at 100s: fails at 131s and retries after a pause, fails at 162.5s and gives up
    verify(delegate, times(2)).onStorageUpdate(any());
    assertThat(pauses).hasValue(1);

    // Later updates are rejected without reaching storage or being reported again
    assertThat(awaitLaterUpdate())
        .failsWithin(WAIT)
        .withThrowableThat()
        .withRootCauseInstanceOf(ShuttingDownException.class);
    verify(delegate, times(2)).onStorageUpdate(any());
    assertThat(fatalFailures).hasSize(1);
  }

  @Test
  void confirmedInconsistencyReachesTheFatalHandlerWithoutRetrying() {
    final DatabaseInconsistencyException inconsistency =
        new DatabaseInconsistencyException("stored record is inconsistent");
    when(delegate.onStorageUpdate(any())).thenReturn(SafeFuture.failedFuture(inconsistency));
    final UInt64 startTime = timeProvider.getTimeInMillis();

    commitNextBlock();

    assertThat(firstFatalFailure)
        .succeedsWithin(WAIT)
        .asInstanceOf(THROWABLE)
        .isInstanceOf(FatalServiceFailureException.class)
        .hasRootCause(inconsistency);
    verify(delegate, times(1)).onStorageUpdate(any());
    assertThat(pauses).hasValue(0);
    assertThat(timeProvider.getTimeInMillis()).isEqualTo(startTime);
  }

  @Test
  void updateAfterAConfirmedInconsistencyNeverReachesStorage() {
    when(delegate.onStorageUpdate(any()))
        .thenReturn(
            SafeFuture.failedFuture(
                new DatabaseInconsistencyException("stored record is inconsistent")))
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));

    commitNextBlock();
    commitNextBlock();

    assertThat(awaitLaterUpdate())
        .failsWithin(WAIT)
        .withThrowableThat()
        .withRootCauseInstanceOf(ShuttingDownException.class);
    verify(delegate, times(1)).onStorageUpdate(any());
    verify(delegate, never()).onWeakSubjectivityUpdate(any());
    assertThat(fatalFailures).hasSize(1);
  }

  private SignedBlockAndState commitNextBlock() {
    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    final StoreTransaction transaction = store.startTransaction(storageChannel);
    transaction.putBlockAndState(block, spec.calculateBlockCheckpoints(block.getState()));
    // The ordinary path: the commit completes without waiting for the storage update
    assertThat(transaction.commit()).isCompleted();
    return block;
  }

  /** Waits for every update sent before it, as the channel delivers updates in order. */
  private void awaitEarlierUpdates() {
    assertThat(awaitLaterUpdate()).succeedsWithin(WAIT);
  }

  private SafeFuture<Void> awaitLaterUpdate() {
    return storageChannel.onWeakSubjectivityUpdate(
        WeakSubjectivityUpdate.clearWeakSubjectivityCheckpoint());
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
