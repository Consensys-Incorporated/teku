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

package tech.pegasys.teku.statetransition.execution;

import static tech.pegasys.teku.spec.config.Constants.VALID_EXECUTION_PAYLOAD_SET_SIZE;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedSet;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.BlockRootAndBuilderIndex;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadGossipValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;

public class DefaultExecutionPayloadManager
    implements ExecutionPayloadManager, ReceivedBlockEventsChannel, SlotEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  private final Set<Bytes32> executionPayloadsSeenBeforePayloadDue =
      LimitedSet.createSynchronizedNatural(VALID_EXECUTION_PAYLOAD_SET_SIZE);

  // number of in-flight imports per block root, so RPC fetches are not queued for a payload
  // that is already being imported
  private final Map<Bytes32, Integer> executionPayloadImportsInProgress = new ConcurrentHashMap<>();

  private final Subscribers<FailedPayloadExecutionSubscriber> failedPayloadExecutionSubscribers =
      Subscribers.create(true);

  private final Subscribers<FailedPayloadImportSubscriber> failedPayloadImportSubscribers =
      Subscribers.create(true);

  private final Spec spec;
  private final TimeProvider timeProvider;
  private final AsyncRunner asyncRunner;
  private final ExecutionPayloadGossipValidator executionPayloadGossipValidator;
  private final ForkChoice forkChoice;
  private final ExecutionLayerChannel executionLayer;
  private final ReceivedExecutionPayloadEventsChannel
      receivedExecutionPayloadEventsChannelPublisher;
  private final RecentChainData recentChainData;
  // envelopes received over gossip whose block isn't imported yet, kept while it can still arrive
  private final PendingPool<PendingExecutionPayload> pendingExecutionPayloads;
  private final Set<Bytes32> blockRootsWithInvalidExecutionPayload;

  private volatile UInt64 currentSlot = UInt64.ZERO;

  public DefaultExecutionPayloadManager(
      final Spec spec,
      final TimeProvider timeProvider,
      final AsyncRunner asyncRunner,
      final ExecutionPayloadGossipValidator executionPayloadGossipValidator,
      final ForkChoice forkChoice,
      final ExecutionLayerChannel executionLayer,
      final ReceivedExecutionPayloadEventsChannel receivedExecutionPayloadEventsChannelPublisher,
      final RecentChainData recentChainData,
      final PendingPool<PendingExecutionPayload> pendingExecutionPayloads,
      final Set<Bytes32> blockRootsWithInvalidExecutionPayload) {
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.asyncRunner = asyncRunner;
    this.executionPayloadGossipValidator = executionPayloadGossipValidator;
    this.forkChoice = forkChoice;
    this.executionLayer = executionLayer;
    this.receivedExecutionPayloadEventsChannelPublisher =
        receivedExecutionPayloadEventsChannelPublisher;
    this.recentChainData = recentChainData;
    this.pendingExecutionPayloads = pendingExecutionPayloads;
    this.blockRootsWithInvalidExecutionPayload = blockRootsWithInvalidExecutionPayload;
    // gossip ignores an envelope the pool evicts, as it is no longer kept
    pendingExecutionPayloads.subscribeItemEvicted(PendingExecutionPayload::releaseGossipValidation);
  }

  @Override
  public boolean isExecutionPayloadImportedOrImporting(final Bytes32 beaconBlockRoot) {
    // a FULL fork choice node is the authoritative signal that the payload has been imported
    return executionPayloadImportsInProgress.containsKey(beaconBlockRoot)
        || recentChainData
            .getForkChoiceStrategy()
            .map(strategy -> strategy.contains(ForkChoiceNode.createFull(beaconBlockRoot)))
            .orElse(false);
  }

  @Override
  public boolean isExecutionPayloadSeenBeforeDeadline(final Bytes32 beaconBlockRoot) {
    return executionPayloadsSeenBeforePayloadDue.contains(beaconBlockRoot);
  }

  @Override
  public SafeFuture<InternalValidationResult> validateAndImportExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload) {
    return validateAndImportExecutionPayload(
        signedExecutionPayload, Optional.empty(), Optional.empty());
  }

  /**
   * {@inheritDoc}
   *
   * <p>An envelope deferred ({@code SAVE_FOR_FUTURE}) because its block is not known yet doesn't
   * get that result straight away: it is kept, and a new future is returned, which waits for the
   * block. It completes with the result of validating the envelope again once the block is
   * imported, so gossip forwards the envelope if it is accepted then. It completes with {@code
   * SAVE_FOR_FUTURE}, which gossip ignores, as soon as the envelope is no longer kept (not kept at
   * all, replaced by a better candidate, or evicted from the pool), and at the latest at the end of
   * the slot after the envelope's own. The envelope can stay kept longer, to be imported if its
   * block arrives late, but gossip doesn't forward it then. See {@code addPendingExecutionPayload}.
   */
  @Override
  public SafeFuture<InternalValidationResult> validateAndImportExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final Optional<UInt64> maybeArrivalTimestamp,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final UInt64 arrivalTimestamp = maybeArrivalTimestamp.orElseGet(timeProvider::getTimeInMillis);
    return executionPayloadGossipValidator
        .validate(signedExecutionPayload, broadcastValidationLevel)
        .thenCompose(
            result ->
                switch (result.code()) {
                  case ACCEPT -> {
                    importValidatedExecutionPayload(signedExecutionPayload, arrivalTimestamp);
                    yield SafeFuture.completedFuture(result);
                  }
                  case SAVE_FOR_FUTURE -> {
                    // a new future, waiting for the block
                    final PendingExecutionPayload pendingExecutionPayload =
                        new PendingExecutionPayload(signedExecutionPayload, arrivalTimestamp);
                    saveForFuture(pendingExecutionPayload, broadcastValidationLevel);
                    yield pendingExecutionPayload.gossipValidationResult();
                  }
                  case IGNORE, REJECT -> SafeFuture.completedFuture(result);
                });
  }

  private void importValidatedExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload, final UInt64 arrivalTimestamp) {
    receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadValidated(
        signedExecutionPayload);
    recordIfExecutionPayloadIsSeenBeforeDeadline(signedExecutionPayload, arrivalTimestamp);
    importExecutionPayload(signedExecutionPayload, true).finishError(LOG);
  }

  @Override
  public SafeFuture<ValidateAndImportResult> validateAndImportExecutionPayloadForBroadcast(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final UInt64 arrivalTimestamp = timeProvider.getTimeInMillis();
    // NOT_REQUIRED skips validation, so the envelope is not proven to be the committed payload
    final boolean payloadCommitmentVerified = !skipsValidation(broadcastValidationLevel);
    return executionPayloadGossipValidator
        .validate(signedExecutionPayload, broadcastValidationLevel)
        .thenApply(
            result ->
                switch (result.code()) {
                  case ACCEPT -> {
                    receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadValidated(
                        signedExecutionPayload);
                    recordIfExecutionPayloadIsSeenBeforeDeadline(
                        signedExecutionPayload, arrivalTimestamp);
                    yield new ValidateAndImportResult(
                        result,
                        Optional.of(
                            importExecutionPayload(
                                signedExecutionPayload, payloadCommitmentVerified)));
                  }
                  // an envelope whose block is not known yet isn't kept: the caller doesn't
                  // publish the data column sidecars of an envelope which isn't accepted, and
                  // without them the payload can't be made available once the block is imported
                  case SAVE_FOR_FUTURE, IGNORE, REJECT ->
                      new ValidateAndImportResult(result, Optional.empty());
                });
  }

  /**
   * Keeps an envelope received over gossip whose block is not known yet, to validate it again once
   * the block is imported.
   */
  private void saveForFuture(
      final PendingExecutionPayload pendingExecutionPayload,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    if (recentChainData.containsBlock(
        pendingExecutionPayload.executionPayload().getBeaconBlockRoot())) {
      // handles edge case where block was imported while validating the payload
      asyncRunner
          .runAfterDelay(
              () -> validateAgain(pendingExecutionPayload, broadcastValidationLevel),
              Duration.ofMillis(100))
          .finishError(LOG);
      return;
    }
    // since no slashing is implemented in order to prevent DoS, we keep one pending
    // payload: the latest candidate received before payload due, or the first candidate
    // if none arrived before payload due.
    // Known edge: the content hash is only checked once the block is known, so a forged
    // envelope that arrives first and is followed by the correct one after payload due stays
    // pending. It is ignored when the block arrives and the correct envelope is recovered
    // through the by-root fetch, one slot later.
    addPendingExecutionPayload(pendingExecutionPayload);
    // the block may have been imported since it was checked for, before there was anything for
    // onBlockImported to take
    final Bytes32 blockRoot = pendingExecutionPayload.executionPayload().getBeaconBlockRoot();
    if (recentChainData.containsBlock(blockRoot)) {
      validatePendingExecutionPayloadsAgain(blockRoot);
    }
  }

  /**
   * Validates again an envelope kept until its block was known, imports it once accepted, and gives
   * gossip the result, so gossip forwards the envelope if it is accepted.
   */
  private void validateAgain(
      final PendingExecutionPayload pendingExecutionPayload,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        pendingExecutionPayload.executionPayload();
    executionPayloadGossipValidator
        .validate(signedExecutionPayload, broadcastValidationLevel)
        .thenAccept(
            result -> {
              // the block is imported by now, so this result is final: an envelope deferred again
              // has nothing left to wait for and is ignored rather than kept
              if (result.isAccept()) {
                importValidatedExecutionPayload(
                    signedExecutionPayload, pendingExecutionPayload.arrivalTimestamp());
              }
              pendingExecutionPayload.completeGossipValidation(result);
            })
        // gossip can ignore it, as it is no longer kept
        .whenException(__ -> pendingExecutionPayload.releaseGossipValidation())
        .finishError(LOG);
  }

  /**
   * Keeps the latest candidate received before payload due, or the first one if none was. A
   * candidate which isn't kept, or is no longer kept, has its gossip result released, as has one
   * from before the previous slot.
   *
   * <p>Gossip neither forwards nor can publish again an envelope it was told to ignore: it was seen
   * when received, so publishing it once accepted is refused as a duplicate. An envelope received
   * before its block, which is common as it follows the block closely, would then reach only the
   * peers its sender sent it to. So the gossip result of an envelope is held while it is kept, and
   * gossip forwards it if it is accepted once its block is imported. It is held through the slot
   * after the envelope's own at most, and the pool keeps a limited number of envelopes, which
   * bounds the results held. The envelope itself can stay kept longer, so it is still imported if
   * its block arrives late.
   */
  private synchronized void addPendingExecutionPayload(final PendingExecutionPayload candidate) {
    final SignedExecutionPayloadEnvelope executionPayload = candidate.executionPayload();
    final Bytes32 executionPayloadRoot = executionPayload.hashTreeRoot();
    final Optional<PendingExecutionPayload> existing =
        findPendingExecutionPayload(executionPayload.getBlockRootAndBuilderIndex());
    if (existing.isPresent()
        && (existing.get().executionPayload().hashTreeRoot().equals(executionPayloadRoot)
            || !isBeforePayloadDue(executionPayload, candidate.arrivalTimestamp()))) {
      candidate.releaseGossipValidation();
      return;
    }
    pendingExecutionPayloads.add(candidate);
    // the pool ignores an envelope from a slot it doesn't keep
    if (!pendingExecutionPayloads.contains(executionPayloadRoot)) {
      candidate.releaseGossipValidation();
      return;
    }
    existing.ifPresent(
        displaced -> {
          pendingExecutionPayloads.remove(displaced);
          displaced.releaseGossipValidation();
        });
    if (isPastGossipHold(candidate, currentSlot)) {
      candidate.releaseGossipValidation();
    }
  }

  /**
   * Takes the envelopes kept for a block out of the pool. Holds the lock {@code
   * addPendingExecutionPayload} holds, so an envelope can't be taken while it is being kept or
   * replaced: a replaced envelope released there isn't validated again here, and one kept just
   * after its block was imported is taken by the check {@code saveForFuture} makes once it is kept.
   */
  private synchronized List<PendingExecutionPayload> takePendingExecutionPayloads(
      final Bytes32 blockRoot) {
    return pendingExecutionPayloads.removeItemsDependingOn(blockRoot);
  }

  private void validatePendingExecutionPayloadsAgain(final Bytes32 blockRoot) {
    // an envelope for another builder than the block's bid is rejected once validated again
    takePendingExecutionPayloads(blockRoot)
        .forEach(
            pendingExecutionPayload -> validateAgain(pendingExecutionPayload, Optional.empty()));
  }

  private static boolean isPastGossipHold(
      final PendingExecutionPayload pendingExecutionPayload, final UInt64 slot) {
    return pendingExecutionPayload.executionPayload().getSlot().isLessThan(slot.minusMinZero(1));
  }

  private Optional<PendingExecutionPayload> findPendingExecutionPayload(
      final BlockRootAndBuilderIndex blockRootAndBuilderIndex) {
    return pendingExecutionPayloads
        .getItemsDependingOn(blockRootAndBuilderIndex.blockRoot(), false)
        .stream()
        .filter(
            pending ->
                pending
                    .executionPayload()
                    .getBlockRootAndBuilderIndex()
                    .equals(blockRootAndBuilderIndex))
        .findFirst();
  }

  @Override
  public SafeFuture<ExecutionPayloadImportResult> importExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final boolean payloadCommitmentVerified) {
    // taken before anything else: verification and the data availability check which follow can
    // take long enough to put an on time payload past its deadline
    final UInt64 arrivalTimestamp = timeProvider.getTimeInMillis();
    final Bytes32 beaconBlockRoot = signedExecutionPayload.getBeaconBlockRoot();
    executionPayloadImportsInProgress.merge(beaconBlockRoot, 1, Integer::sum);
    return asyncRunner
        .runAsync(
            () ->
                forkChoice.onExecutionPayloadEnvelope(
                    signedExecutionPayload,
                    executionLayer,
                    Optional.of(recordingSeenBeforeDeadline(arrivalTimestamp))))
        .thenPeek(
            result -> {
              if (result.isSuccessful()) {
                LOG.debug(
                    "Successfully imported execution payload {}",
                    signedExecutionPayload::toLogString);
                receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadImported(
                    signedExecutionPayload, result.isImportedOptimistically());
                blockRootsWithInvalidExecutionPayload.remove(beaconBlockRoot);
                return;
              }
              switch (result.getFailureReason()) {
                case FAILED_EXECUTION -> {
                  LOG.error(
                      "Unable to import execution payload {}. Execution Client returned an error: {}",
                      signedExecutionPayload::toLogString,
                      () -> result.getFailureCause().map(Throwable::getMessage).orElse(""));
                  failedPayloadExecutionSubscribers.deliver(
                      FailedPayloadExecutionSubscriber::onPayloadExecutionFailed,
                      signedExecutionPayload);
                }
                case FAILED_VERIFICATION, FAILED_DATA_AVAILABILITY_CHECK_INVALID -> {
                  if (payloadCommitmentVerified) {
                    blockRootsWithInvalidExecutionPayload.add(beaconBlockRoot);
                  }
                  logFailedExecutionPayloadImport(signedExecutionPayload, result);
                }
                case INTERNAL_ERROR,
                    UNKNOWN_BEACON_BLOCK_ROOT,
                    FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE ->
                    logFailedExecutionPayloadImport(signedExecutionPayload, result);
              }
            })
        .exceptionally(
            ex -> {
              final String internalErrorMessage =
                  String.format(
                      "Internal error while importing execution payload: %s. Execution payload content: %s",
                      signedExecutionPayload.toLogString(),
                      signedExecutionPayload.sszSerialize().toHexString());
              LOG.error(internalErrorMessage, ex);
              return ExecutionPayloadImportResult.internalError(ex);
            })
        .alwaysRun(
            () ->
                executionPayloadImportsInProgress.computeIfPresent(
                    beaconBlockRoot, (root, count) -> count == 1 ? null : count - 1))
        .thenPeek(
            result -> {
              // a fetch skipped while this import was in flight has to be requested again
              if (!result.isSuccessful()
                  && !executionPayloadImportsInProgress.containsKey(beaconBlockRoot)) {
                failedPayloadImportSubscribers.deliver(
                    FailedPayloadImportSubscriber::onPayloadImportFailed, beaconBlockRoot);
              }
            });
  }

  private static boolean skipsValidation(
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    return broadcastValidationLevel.isPresent()
        && broadcastValidationLevel.get() == BroadcastValidationLevel.NOT_REQUIRED;
  }

  private void logFailedExecutionPayloadImport(
      final SignedExecutionPayloadEnvelope executionPayload,
      final ExecutionPayloadImportResult importResult) {
    LOG.debug(
        "Unable to import execution payload for reason {}: {}",
        importResult::toLogString,
        executionPayload::toLogString);
  }

  @Override
  public SafeFuture<ExecutionRequests> getParentExecutionRequestsForBlock(
      final UInt64 slot, final Bytes32 parentRoot, final ForkChoicePayloadStatus payloadStatus) {
    if (!payloadStatus.equals(ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL)) {
      return SafeFuture.completedFuture(
          SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions())
              .getExecutionRequestsSchema()
              .getDefault());
    }
    // to avoid querying the EL when unblinding in some cases, we directly query for the blinded
    // execution payload which includes going over the in-memory payloads as well
    return recentChainData
        .retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot)
        .thenApply(
            executionPayload ->
                executionPayload
                    .map(SignedBlindedExecutionPayloadEnvelope::getExecutionRequests)
                    .orElseThrow(
                        () ->
                            new IllegalStateException(
                                String.format(
                                    "Execution Requests for parent root %s are not available during block production for slot %s",
                                    parentRoot, slot))));
  }

  @Override
  public void subscribeFailedPayloadExecution(final FailedPayloadExecutionSubscriber subscriber) {
    failedPayloadExecutionSubscribers.subscribe(subscriber);
  }

  @Override
  public void subscribeFailedPayloadImport(final FailedPayloadImportSubscriber subscriber) {
    failedPayloadImportSubscribers.subscribe(subscriber);
  }

  @Override
  public void onBlockValidated(final SignedBeaconBlock block) {}

  @Override
  public void onBlockImported(final SignedBeaconBlock block, final boolean executionOptimistic) {
    validatePendingExecutionPayloadsAgain(block.getRoot());
  }

  @Override
  public void onSlot(final UInt64 slot) {
    currentSlot = slot;
    pendingExecutionPayloads.onSlot(slot);
    // gossip doesn't wait for the result of an envelope past the slot after its own, while the
    // envelope stays kept in case its block arrives later
    pendingExecutionPayloads
        .getItemsMatching(pending -> isPastGossipHold(pending, slot))
        .forEach(PendingExecutionPayload::releaseGossipValidation);
  }

  private void recordIfExecutionPayloadIsSeenBeforeDeadline(
      final SignedExecutionPayloadEnvelope signedExecutionPayload, final UInt64 arrivalTimestamp) {
    if (isBeforePayloadDue(signedExecutionPayload, arrivalTimestamp)) {
      executionPayloadsSeenBeforePayloadDue.add(signedExecutionPayload.getBeaconBlockRoot());
    }
  }

  private boolean isBeforePayloadDue(
      final SignedExecutionPayloadEnvelope signedExecutionPayload, final UInt64 arrivalTimestamp) {
    final UInt64 slot = signedExecutionPayload.getSlot();
    // the slot comes from an envelope which may not have been verified yet, and a slot from before
    // Gloas has no payload deadline to be before
    return spec.getPayloadDueMillis(slot)
        .map(
            payloadDueMillis ->
                spec.isBeforeTimeInSlot(
                    slot,
                    recentChainData.getGenesisTimeMillis(),
                    arrivalTimestamp,
                    payloadDueMillis))
        .orElse(false);
  }

  /**
   * Reports the payload as seen, at the time it arrived, as soon as fork choice reports it
   * available, which it only does once it has verified the envelope and its data are available. A
   * payload which arrived over gossip was already recorded with its arrival time, this covers the
   * ones which did not, for example a payload fetched by root.
   */
  private ReceivedExecutionPayloadEventsChannel recordingSeenBeforeDeadline(
      final UInt64 arrivalTimestamp) {
    return new ReceivedExecutionPayloadEventsChannel() {
      @Override
      public void onExecutionPayloadValidated(
          final SignedExecutionPayloadEnvelope executionPayload) {
        receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadValidated(
            executionPayload);
      }

      @Override
      public void onExecutionPayloadAvailable(
          final SignedExecutionPayloadEnvelope executionPayload) {
        recordIfExecutionPayloadIsSeenBeforeDeadline(executionPayload, arrivalTimestamp);
        receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadAvailable(
            executionPayload);
      }

      @Override
      public void onExecutionPayloadImported(
          final SignedExecutionPayloadEnvelope executionPayload,
          final boolean executionOptimistic) {
        receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadImported(
            executionPayload, executionOptimistic);
      }
    };
  }
}
