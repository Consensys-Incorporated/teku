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

import com.google.common.annotations.VisibleForTesting;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.pow.api.DepositTreeSnapshot;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.exceptions.FatalServiceFailureException;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.UpdateResult;
import tech.pegasys.teku.storage.api.WeakSubjectivityUpdate;

/**
 * When async storage updates are used, the in-memory Store will be updated immediately without
 * waiting for the database write to complete. If the database write fails for some reason, we can't
 * just skip that update or the in-memory and disk stores will be out of sync.
 *
 * <p>So we keep retrying the update until it succeeds. During this time a queue of other events may
 * build up behind the failing event. That queue has a limited length until it starts blocking the
 * caller threads again, which ultimately will bring the whole node to a stop. That happens to be
 * essentially the same result we'd get if the update failed with synchronous storage - the node
 * couldn't make any progress.
 *
 * <p>The only way to get the in-memory and on-disk stores back in sync if the update never
 * succeeds, would be to restart the node at which point it will revert back to the on-disk version
 * and start again from there. If a retry fails for long enough, we give up and crash to trigger
 * this revert.
 *
 * <p>A {@link DatabaseInconsistencyException} is not retried: the update is given up at once. A
 * {@link ShuttingDownException} is propagated without retry or fatal notification only after the
 * storage service has begun stopping.
 *
 * <p>Callers of the methods that return a future usually do not wait for it, so giving up is
 * reported to the fatal failure handler here rather than left to the caller. By default that is the
 * uncaught exception handler of the thread delivering the update, which on a running node is Teku's
 * fatal handler. It is called from a separate thread: the handler exits the node and does not
 * return until the shutdown hooks have run, and they wait for the delivering thread to stop. {@link
 * #onChainInitialized(AnchorPoint)} instead throws, and the event channel passes the exception to
 * its exception handler.
 */
public class RetryingStorageUpdateChannel implements StorageUpdateChannel {

  private static final Logger LOG = LogManager.getLogger();
  static final Duration MAX_RETRY_TIME = Duration.ofMinutes(1);
  public static final int RETRY_DELAY_MS = 500;

  private final StorageUpdateChannel delegate;
  private final TimeProvider timeProvider;
  private final BooleanSupplier storageServiceRunning;
  private final Runnable pauseBeforeRetry;
  private final Consumer<Throwable> fatalFailureHandler;
  private final AtomicBoolean aborting = new AtomicBoolean(false);

  public RetryingStorageUpdateChannel(
      final StorageUpdateChannel delegate,
      final TimeProvider timeProvider,
      final BooleanSupplier storageServiceRunning) {
    this(
        delegate,
        timeProvider,
        storageServiceRunning,
        RetryingStorageUpdateChannel::pauseALittle,
        RetryingStorageUpdateChannel::reportToUncaughtExceptionHandler);
  }

  @VisibleForTesting
  RetryingStorageUpdateChannel(
      final StorageUpdateChannel delegate,
      final TimeProvider timeProvider,
      final BooleanSupplier storageServiceRunning,
      final Runnable pauseBeforeRetry,
      final Consumer<Throwable> fatalFailureHandler) {
    this.delegate = delegate;
    this.timeProvider = timeProvider;
    this.storageServiceRunning = storageServiceRunning;
    this.pauseBeforeRetry = pauseBeforeRetry;
    this.fatalFailureHandler = fatalFailureHandler;
  }

  @Override
  public SafeFuture<UpdateResult> onStorageUpdate(final StorageUpdate event) {
    return retryReportingFatalFailure(() -> delegate.onStorageUpdate(event));
  }

  @Override
  public SafeFuture<Void> onFinalizedBlocks(
      final Collection<SignedBeaconBlock> finalizedBlocks,
      final Map<SlotAndBlockRoot, List<BlobSidecar>> blobSidecarsBySlot,
      final Map<Bytes32, SignedBlindedExecutionPayloadEnvelope> blindedExecutionPayloads,
      final Optional<UInt64> maybeEarliestBlobSidecarSlot) {
    return retryReportingFatalFailure(
        () ->
            delegate.onFinalizedBlocks(
                finalizedBlocks,
                blobSidecarsBySlot,
                blindedExecutionPayloads,
                maybeEarliestBlobSidecarSlot));
  }

  @Override
  public SafeFuture<Void> onReconstructedFinalizedState(
      final BeaconState finalizedState, final Bytes32 blockRoot) {
    return retryReportingFatalFailure(
        () -> delegate.onReconstructedFinalizedState(finalizedState, blockRoot));
  }

  @Override
  public SafeFuture<Void> onWeakSubjectivityUpdate(
      final WeakSubjectivityUpdate weakSubjectivityUpdate) {
    return retryReportingFatalFailure(
        () -> delegate.onWeakSubjectivityUpdate(weakSubjectivityUpdate));
  }

  @Override
  public SafeFuture<Void> onFinalizedDepositSnapshot(
      final DepositTreeSnapshot depositTreeSnapshot) {
    return retryReportingFatalFailure(
        () -> delegate.onFinalizedDepositSnapshot(depositTreeSnapshot));
  }

  @Override
  public void onChainInitialized(final AnchorPoint initialAnchor) {
    // A fatal failure is thrown from here: the event channel hands it to its exception handler.
    this.retry(
            () -> {
              delegate.onChainInitialized(initialAnchor);
              return SafeFuture.COMPLETE;
            })
        .finishStackTrace();
  }

  /**
   * Retries like {@link #retry(Supplier)} but reports a fatal failure to the fatal failure handler
   * and returns it as a failed future, instead of relying on the caller to deal with it.
   */
  private <O> SafeFuture<O> retryReportingFatalFailure(final Supplier<SafeFuture<O>> method) {
    try {
      return retry(method);
    } catch (final FatalServiceFailureException e) {
      fatalFailureHandler.accept(e);
      return SafeFuture.failedFuture(e);
    }
  }

  private <O> SafeFuture<O> retry(final Supplier<SafeFuture<O>> method) {
    final UInt64 startTime = timeProvider.getTimeInMillis();
    while (!aborting.get()) {
      try {
        final SafeFuture<O> result = method.get();
        result.join();
        return result;
      } catch (final Throwable t) {
        if (ExceptionUtil.hasCause(t, DatabaseInconsistencyException.class)) {
          // The stored data is inconsistent: retrying cannot succeed and could add to the damage.
          throw abort(t);
        }
        // LevelDB also throws ShuttingDownException for a closed transaction on a running service.
        if (!storageServiceRunning.getAsBoolean()) {
          final Optional<ShuttingDownException> shutdown =
              ExceptionUtil.getCause(t, ShuttingDownException.class);
          if (shutdown.isPresent()) {
            aborting.set(true);
            return SafeFuture.failedFuture(shutdown.get());
          }
        }
        final UInt64 failureTime = timeProvider.getTimeInMillis();
        if (failureTime.minusMinZero(startTime).isGreaterThan(MAX_RETRY_TIME.toMillis())) {
          throw abort(t);
        }
        LOG.error("Storage update failed, retrying.", t);
        // Avoid being in a tight loop where we're going to spam logs with errors.
        pauseBeforeRetry.run();
      }
    }
    return SafeFuture.failedFuture(new ShuttingDownException());
  }

  private FatalServiceFailureException abort(final Throwable cause) {
    // Don't try to process any further events as they may corrupt the database
    // or may delay shutdown while they retry until they time out. Set before the failure is
    // propagated, so that no queued update can reach the database while it is being reported.
    aborting.set(true);
    return new FatalServiceFailureException(RetryingStorageUpdateChannel.class, cause);
  }

  private static void pauseALittle() {
    try {
      Thread.sleep(RETRY_DELAY_MS);
    } catch (final InterruptedException e) {
      LOG.trace("Interrupted while delaying between storage update retries", e);
    }
  }

  private static void reportToUncaughtExceptionHandler(final Throwable error) {
    final Thread reader = Thread.currentThread();
    final Thread.UncaughtExceptionHandler handler = reader.getUncaughtExceptionHandler();
    // System.exit waits for shutdown hooks, including the one that stops this event reader.
    Thread.ofPlatform()
        .name("storage-fatal-notification")
        .daemon(false)
        .start(() -> handler.uncaughtException(reader, error));
  }
}
