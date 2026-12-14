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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;
import static tech.pegasys.teku.storage.server.RetryingStorageUpdateChannel.MAX_RETRY_TIME;

import com.google.common.util.concurrent.Uninterruptibles;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.ethereum.pow.api.DepositTreeSnapshot;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.events.ChannelExceptionHandler;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.exceptions.FatalServiceFailureException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.UpdateResult;
import tech.pegasys.teku.storage.api.WeakSubjectivityUpdate;

class RetryingStorageUpdateChannelTest {
  private final StorageUpdateChannel delegate = mock(StorageUpdateChannel.class);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(100);
  private final AtomicInteger pauses = new AtomicInteger(0);
  private final AtomicBoolean storageServiceRunning = new AtomicBoolean(true);
  private final List<Throwable> fatalFailures = new ArrayList<>();
  private final RetryingStorageUpdateChannel retryingChannel =
      new RetryingStorageUpdateChannel(
          delegate,
          timeProvider,
          storageServiceRunning::get,
          pauses::incrementAndGet,
          fatalFailures::add);

  @Test
  void databaseClosingDuringServiceStopDoesNotTriggerFatalExit() {
    final StorageUpdate event = mock(StorageUpdate.class);
    final ShuttingDownException closed = new ShuttingDownException();
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              storageServiceRunning.set(false);
              timeProvider.advanceTimeBySeconds(1000);
              return SafeFuture.failedFuture(closed);
            });

    assertThatSafeFuture(retryingChannel.onStorageUpdate(event))
        .isCompletedExceptionallyWith(closed);
    assertThatSafeFuture(retryingChannel.onStorageUpdate(event))
        .isCompletedExceptionallyWith(ShuttingDownException.class);
    verify(delegate).onStorageUpdate(event);
    assertThat(pauses).hasValue(0);
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void unexpectedDatabaseClosureWhileServiceIsRunningStillRetries() {
    final StorageUpdate event = mock(StorageUpdate.class);
    when(delegate.onStorageUpdate(event))
        .thenThrow(new ShuttingDownException())
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));

    assertThat(retryingChannel.onStorageUpdate(event)).isCompletedWithValue(UpdateResult.EMPTY);
    assertThat(pauses).hasValue(1);
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void onStorageUpdate_shouldRetryUntilSuccess() {
    final StorageUpdate event = mock(StorageUpdate.class);
    when(delegate.onStorageUpdate(event))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 1")))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 2")))
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));

    final SafeFuture<UpdateResult> result = retryingChannel.onStorageUpdate(event);

    assertThat(result).isCompletedWithValue(UpdateResult.EMPTY);
    verify(delegate, times(3)).onStorageUpdate(event);
    assertThat(pauses).hasValue(2);
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void onFinalizedBlocks_shouldRetryUntilSuccess() {
    final List<SignedBeaconBlock> blocks = Collections.emptyList();
    final Map<SlotAndBlockRoot, List<BlobSidecar>> blobSidecarsBySlot = Map.of();
    when(delegate.onFinalizedBlocks(blocks, blobSidecarsBySlot, Map.of(), Optional.empty()))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 1")))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 2")))
        .thenReturn(SafeFuture.completedFuture(null));

    final SafeFuture<Void> result =
        retryingChannel.onFinalizedBlocks(blocks, blobSidecarsBySlot, Map.of(), Optional.empty());

    assertThat(result).isCompleted();
    verify(delegate, times(3))
        .onFinalizedBlocks(blocks, blobSidecarsBySlot, Map.of(), Optional.empty());
  }

  @Test
  void onWeakSubjectivityUpdate_shouldRetryUntilSuccess() {
    final WeakSubjectivityUpdate update = mock(WeakSubjectivityUpdate.class);
    when(delegate.onWeakSubjectivityUpdate(update))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 1")))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("Failed 2")))
        .thenReturn(SafeFuture.completedFuture(null));

    final SafeFuture<Void> result = retryingChannel.onWeakSubjectivityUpdate(update);

    assertThat(result).isCompleted();
    verify(delegate, times(3)).onWeakSubjectivityUpdate(update);
  }

  @Test
  void onChainInitialized_shouldRetryUntilSuccess() {
    final AnchorPoint update = mock(AnchorPoint.class);
    final AtomicInteger callCount = new AtomicInteger(0);
    doAnswer(
            invocation -> {
              final int count = callCount.incrementAndGet();
              if (count < 3) {
                throw new RuntimeException("Failed");
              }
              return null;
            })
        .when(delegate)
        .onChainInitialized(update);

    retryingChannel.onChainInitialized(update);

    verify(delegate, times(3)).onChainInitialized(update);
  }

  @Test
  void shouldReportFatalFailureWhenUpdateFailsForTooLong() {
    final int timeAdvanceSecondsPerRetry = 10;
    final StorageUpdate event = mock(StorageUpdate.class);
    final RuntimeException failure = new RuntimeException("Failed");
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              // Increase time a bit on each call
              timeProvider.advanceTimeBySeconds(timeAdvanceSecondsPerRetry);
              return SafeFuture.failedFuture(failure);
            });

    final SafeFuture<UpdateResult> result = retryingChannel.onStorageUpdate(event);

    assertThatSafeFuture(result).isCompletedExceptionallyWith(FatalServiceFailureException.class);
    final int expectedRetries = (int) (MAX_RETRY_TIME.toSeconds() / timeAdvanceSecondsPerRetry + 1);
    verify(delegate, times(expectedRetries)).onStorageUpdate(event);
    assertThat(pauses).hasValue(expectedRetries - 1);
    assertThat(fatalFailures).hasSize(1);
    assertThat(fatalFailures.getFirst())
        .isInstanceOf(FatalServiceFailureException.class)
        .hasRootCause(failure);
  }

  @ParameterizedTest
  @MethodSource("updateMethods")
  void shouldReportFatalFailureFromEveryUpdateMethodThatReturnsAFuture(
      final Function<StorageUpdateChannel, SafeFuture<?>> updateMethod) {
    when(updateMethod.apply(delegate))
        .thenAnswer(
            invocation -> {
              // Increase time so the retry times out.
              timeProvider.advanceTimeBySeconds(1000);
              return SafeFuture.failedFuture(new RuntimeException("Failed"));
            });

    final SafeFuture<?> result = updateMethod.apply(retryingChannel);

    assertThatSafeFuture(result).isCompletedExceptionallyWith(FatalServiceFailureException.class);
    assertThat(fatalFailures).hasSize(1);
    assertThat(fatalFailures.getFirst()).isInstanceOf(FatalServiceFailureException.class);
  }

  static Stream<Arguments> updateMethods() {
    final StorageUpdate storageUpdate = mock(StorageUpdate.class);
    final BeaconState state = mock(BeaconState.class);
    final DepositTreeSnapshot depositTreeSnapshot = mock(DepositTreeSnapshot.class);
    final WeakSubjectivityUpdate weakSubjectivityUpdate =
        WeakSubjectivityUpdate.clearWeakSubjectivityCheckpoint();
    return Stream.of(
        updateMethod("onStorageUpdate", channel -> channel.onStorageUpdate(storageUpdate)),
        updateMethod(
            "onFinalizedBlocks",
            channel ->
                channel.onFinalizedBlocks(
                    Collections.emptyList(), Map.of(), Map.of(), Optional.empty())),
        updateMethod(
            "onReconstructedFinalizedState",
            channel -> channel.onReconstructedFinalizedState(state, Bytes32.ZERO)),
        updateMethod(
            "onWeakSubjectivityUpdate",
            channel -> channel.onWeakSubjectivityUpdate(weakSubjectivityUpdate)),
        updateMethod(
            "onFinalizedDepositSnapshot",
            channel -> channel.onFinalizedDepositSnapshot(depositTreeSnapshot)));
  }

  private static Arguments updateMethod(
      final String name, final Function<StorageUpdateChannel, SafeFuture<?>> updateMethod) {
    return Arguments.of(Named.of(name, updateMethod));
  }

  @Test
  void onChainInitialized_shouldThrowFatalFailureForTheEventChannelToReport() {
    final AnchorPoint anchor = mock(AnchorPoint.class);
    doAnswer(
            invocation -> {
              timeProvider.advanceTimeBySeconds(1000);
              throw new RuntimeException("Failed");
            })
        .when(delegate)
        .onChainInitialized(anchor);

    assertThatThrownBy(() -> retryingChannel.onChainInitialized(anchor))
        .isInstanceOf(FatalServiceFailureException.class);

    // Not reported here as well: the event channel passes the exception to its handler
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void storageReaderCanStopWhileItsUncaughtExceptionHandlerIsStillRunning() {
    final Duration timeout = Duration.ofSeconds(5);
    final EventChannels channels =
        new EventChannels(mock(ChannelExceptionHandler.class), new StubMetricsSystem(), false);
    final RetryingStorageUpdateChannel defaultChannel =
        new RetryingStorageUpdateChannel(delegate, timeProvider, storageServiceRunning::get);
    channels.subscribe(StorageUpdateChannel.class, defaultChannel);
    final StorageUpdateChannel publisher =
        channels.getPublisher(StorageUpdateChannel.class, SYNC_RUNNER);
    final StorageUpdate event = mock(StorageUpdate.class);
    final SafeFuture<Throwable> reported = new SafeFuture<>();
    final SafeFuture<Boolean> correctThreadContext = new SafeFuture<>();
    final CountDownLatch releaseHandler = new CountDownLatch(1);
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              final Thread reader = Thread.currentThread();
              reader.setUncaughtExceptionHandler(
                  (origin, failure) -> {
                    correctThreadContext.complete(
                        origin.equals(reader) && !Thread.currentThread().isDaemon());
                    reported.complete(failure);
                    // System.exit does not return while the shutdown hook waits for the reader.
                    Uninterruptibles.awaitUninterruptibly(releaseHandler);
                  });
              timeProvider.advanceTimeBySeconds(1000);
              return SafeFuture.failedFuture(new RuntimeException("Failed"));
            });
    try {
      final SafeFuture<UpdateResult> failed = publisher.onStorageUpdate(event);
      final SafeFuture<UpdateResult> next = publisher.onStorageUpdate(event);
      assertThat(reported).succeedsWithin(timeout).isInstanceOf(FatalServiceFailureException.class);
      assertThat(channels.stop()).succeedsWithin(timeout);
      assertThat(correctThreadContext).isCompletedWithValue(true);
      assertThatSafeFuture(failed).isCompletedExceptionallyWith(FatalServiceFailureException.class);
      assertThatSafeFuture(next).isCompletedExceptionallyWith(ShuttingDownException.class);
      verify(delegate).onStorageUpdate(event);
    } finally {
      releaseHandler.countDown();
      assertThat(channels.stop()).succeedsWithin(timeout);
    }
  }

  @Test
  void shouldGiveUpAtOnceOnAConfirmedInconsistency() {
    final StorageUpdate event = mock(StorageUpdate.class);
    final DatabaseInconsistencyException inconsistency =
        new DatabaseInconsistencyException("stored record is inconsistent");
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              // Each attempt takes a second, so that retrying would eventually time out
              timeProvider.advanceTimeBySeconds(1);
              return SafeFuture.failedFuture(inconsistency);
            });

    final SafeFuture<UpdateResult> result = retryingChannel.onStorageUpdate(event);

    assertThatSafeFuture(result).isCompletedExceptionallyWith(FatalServiceFailureException.class);
    verify(delegate, times(1)).onStorageUpdate(event);
    assertThat(pauses).hasValue(0);
    assertThat(fatalFailures)
        .singleElement()
        .satisfies(error -> assertThat(error).hasRootCause(inconsistency));

    // Terminal for the writer: later updates never reach storage
    assertThatSafeFuture(retryingChannel.onStorageUpdate(event))
        .isCompletedExceptionallyWith(ShuttingDownException.class);
    verify(delegate, times(1)).onStorageUpdate(event);
    assertThat(fatalFailures).hasSize(1);
  }

  @Test
  void shouldGiveUpAtOnceOnAConfirmedInconsistencyThrownDirectly() {
    final StorageUpdate event = mock(StorageUpdate.class);
    final DatabaseInconsistencyException inconsistency =
        new DatabaseInconsistencyException("stored record is inconsistent");
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              timeProvider.advanceTimeBySeconds(1);
              throw inconsistency;
            });

    final SafeFuture<UpdateResult> result = retryingChannel.onStorageUpdate(event);

    assertThatSafeFuture(result).isCompletedExceptionallyWith(FatalServiceFailureException.class);
    verify(delegate, times(1)).onStorageUpdate(event);
    assertThat(pauses).hasValue(0);
    assertThat(fatalFailures)
        .singleElement()
        .satisfies(error -> assertThat(error).hasCause(inconsistency));
  }

  @Test
  void onChainInitialized_shouldGiveUpAtOnceOnAConfirmedInconsistency() {
    final AnchorPoint anchor = mock(AnchorPoint.class);
    final DatabaseInconsistencyException inconsistency =
        new DatabaseInconsistencyException("stored record is inconsistent");
    doAnswer(
            invocation -> {
              timeProvider.advanceTimeBySeconds(1);
              throw inconsistency;
            })
        .when(delegate)
        .onChainInitialized(anchor);

    assertThatThrownBy(() -> retryingChannel.onChainInitialized(anchor))
        .isInstanceOf(FatalServiceFailureException.class)
        .hasCause(inconsistency);
    verify(delegate, times(1)).onChainInitialized(anchor);
    assertThat(pauses).hasValue(0);
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void shouldRetryAnUnrecoverableStorageErrorThatIsNotAConfirmedInconsistency() {
    final StorageUpdate event = mock(StorageUpdate.class);
    when(delegate.onStorageUpdate(event))
        .thenReturn(SafeFuture.failedFuture(DatabaseStorageException.unrecoverable("I/O error")))
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));

    final SafeFuture<UpdateResult> result = retryingChannel.onStorageUpdate(event);

    assertThat(result).isCompletedWithValue(UpdateResult.EMPTY);
    verify(delegate, times(2)).onStorageUpdate(event);
    assertThat(pauses).hasValue(1);
    assertThat(fatalFailures).isEmpty();
  }

  @Test
  void shouldNotProcessEventsAfterRetryTimesOut() {
    final StorageUpdate event = mock(StorageUpdate.class);
    when(delegate.onStorageUpdate(event))
        .thenAnswer(
            invocation -> {
              // Increase time so the retry times out.
              timeProvider.advanceTimeBySeconds(1000);
              return SafeFuture.failedFuture(new RuntimeException("Failed"));
            });

    assertThatSafeFuture(retryingChannel.onStorageUpdate(event))
        .isCompletedExceptionallyWith(FatalServiceFailureException.class);

    assertThatSafeFuture(
            retryingChannel.onFinalizedBlocks(
                Collections.emptyList(), Map.of(), Map.of(), Optional.empty()))
        .isCompletedExceptionallyWith(ShuttingDownException.class);
    verify(delegate, never()).onFinalizedBlocks(any(), any(), any(), any());
    assertThat(fatalFailures).hasSize(1);
  }
}
