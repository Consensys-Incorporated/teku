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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedMap;
import tech.pegasys.teku.infrastructure.collections.LimitedSet;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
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
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadGossipValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;

public class DefaultExecutionPayloadManager
    implements ExecutionPayloadManager, ReceivedBlockEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  // A payload is kept pending while its beacon block is still missing. Payloads from before the
  // finalized slot are never queued, so the cache only needs to span the non-finalized window.
  // Under healthy finality that window is ~2 epochs (2 * SLOTS_PER_EPOCH = 64 slots on mainnet)
  private static final int PENDING_EXECUTION_PAYLOADS_CACHE_SIZE = 64;

  // gossip results held for envelopes kept until their block is imported, a few slots' worth of
  // envelopes with competing candidates
  static final int MAX_HELD_GOSSIP_VALIDATIONS = 16;

  private final Set<Bytes32> executionPayloadsSeenBeforePayloadDue =
      LimitedSet.createSynchronizedNatural(VALID_EXECUTION_PAYLOAD_SET_SIZE);

  // number of in-flight imports per block root, so RPC fetches are not queued for a payload
  // that is already being imported
  private final Map<Bytes32, Integer> executionPayloadImportsInProgress = new ConcurrentHashMap<>();

  // pending pool
  private final Map<BlockRootAndBuilderIndex, PendingExecutionPayload> pendingExecutionPayloads =
      LimitedMap.createSynchronizedNatural(PENDING_EXECUTION_PAYLOADS_CACHE_SIZE);

  private final AtomicInteger heldGossipValidations = new AtomicInteger();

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
  private final Set<Bytes32> blockRootsWithInvalidExecutionPayload;
  private final Function<SignedExecutionPayloadEnvelope, SafeFuture<Void>>
      executionPayloadPublisher;

  public DefaultExecutionPayloadManager(
      final Spec spec,
      final TimeProvider timeProvider,
      final AsyncRunner asyncRunner,
      final ExecutionPayloadGossipValidator executionPayloadGossipValidator,
      final ForkChoice forkChoice,
      final ExecutionLayerChannel executionLayer,
      final ReceivedExecutionPayloadEventsChannel receivedExecutionPayloadEventsChannelPublisher,
      final RecentChainData recentChainData,
      final Set<Bytes32> blockRootsWithInvalidExecutionPayload,
      final Function<SignedExecutionPayloadEnvelope, SafeFuture<Void>> executionPayloadPublisher) {
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.asyncRunner = asyncRunner;
    this.executionPayloadGossipValidator = executionPayloadGossipValidator;
    this.forkChoice = forkChoice;
    this.executionLayer = executionLayer;
    this.receivedExecutionPayloadEventsChannelPublisher =
        receivedExecutionPayloadEventsChannelPublisher;
    this.recentChainData = recentChainData;
    this.blockRootsWithInvalidExecutionPayload = blockRootsWithInvalidExecutionPayload;
    this.executionPayloadPublisher = executionPayloadPublisher;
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

  @Override
  public SafeFuture<InternalValidationResult> validateAndImportExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final Optional<UInt64> maybeArrivalTimestamp,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final UInt64 arrivalTimestamp = maybeArrivalTimestamp.orElseGet(timeProvider::getTimeInMillis);
    return executionPayloadGossipValidator
        .validate(signedExecutionPayload, broadcastValidationLevel)
        .thenCompose(
            result -> {
              switch (result.code()) {
                case ACCEPT ->
                    importValidatedExecutionPayload(signedExecutionPayload, arrivalTimestamp);
                case SAVE_FOR_FUTURE -> {
                  final PendingExecutionPayload pendingExecutionPayload =
                      new PendingExecutionPayload(
                          signedExecutionPayload,
                          arrivalTimestamp,
                          true,
                          holdGossipValidation(signedExecutionPayload.getSlot()));
                  saveForFuture(pendingExecutionPayload, broadcastValidationLevel);
                  return pendingExecutionPayload
                      .gossipValidationResult()
                      .orElseGet(() -> SafeFuture.completedFuture(result));
                }
                case IGNORE, REJECT -> {}
              }
              return SafeFuture.completedFuture(result);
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
            result -> {
              switch (result.code()) {
                case ACCEPT -> {
                  receivedExecutionPayloadEventsChannelPublisher.onExecutionPayloadValidated(
                      signedExecutionPayload);
                  recordIfExecutionPayloadIsSeenBeforeDeadline(
                      signedExecutionPayload, arrivalTimestamp);
                  return new ValidateAndImportResult(
                      result,
                      Optional.of(
                          importExecutionPayload(
                              signedExecutionPayload, payloadCommitmentVerified)));
                }
                case SAVE_FOR_FUTURE ->
                    saveForFuture(
                        new PendingExecutionPayload(
                            signedExecutionPayload, arrivalTimestamp, false, Optional.empty()),
                        broadcastValidationLevel);
                case IGNORE, REJECT -> {}
              }
              return new ValidateAndImportResult(result, Optional.empty());
            });
  }

  /**
   * Keeps an envelope whose block is not known yet, to validate it again once the block is
   * imported. An envelope kept again after that keeps the gossip result held for it.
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
    addPendingExecutionPayload(pendingExecutionPayload)
        .ifPresent(PendingExecutionPayload::releaseGossipValidation);
  }

  /**
   * Validates again an envelope kept until its block was known, and imports it once accepted. The
   * result goes to gossip for an envelope received over gossip, as gossip refuses to publish an
   * envelope it has seen but forwards one whose held result is accepted. An envelope submitted
   * through the API is published once accepted.
   */
  private void validateAgain(
      final PendingExecutionPayload pendingExecutionPayload,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        pendingExecutionPayload.executionPayload();
    executionPayloadGossipValidator
        .validate(signedExecutionPayload, broadcastValidationLevel)
        .thenCompose(
            result -> {
              switch (result.code()) {
                case ACCEPT ->
                    importValidatedExecutionPayload(
                        signedExecutionPayload, pendingExecutionPayload.arrivalTimestamp());
                case SAVE_FOR_FUTURE -> {
                  saveForFuture(pendingExecutionPayload, broadcastValidationLevel);
                  return SafeFuture.COMPLETE;
                }
                case IGNORE, REJECT -> {}
              }
              if (pendingExecutionPayload.receivedOverGossip()) {
                pendingExecutionPayload.completeGossipValidation(result);
                return SafeFuture.COMPLETE;
              }
              return publishPayload(result, signedExecutionPayload);
            })
        // gossip can ignore it now rather than once the hold expires
        .whenException(__ -> pendingExecutionPayload.releaseGossipValidation())
        .finishError(LOG);
  }

  /**
   * Gossip neither forwards nor can publish again an envelope it was told to ignore: it was seen
   * when received, so publishing it once accepted is refused as a duplicate. An envelope received
   * before its block, which is common as it follows the block closely, would then reach only the
   * peers its sender sent it to. So the gossip result of an envelope kept pending is held until its
   * block is imported and it is validated again, and gossip forwards it if it is accepted then.
   * Nothing more of an envelope can be checked while its block is unknown, so the result is held
   * for at most a slot and for a limited number of envelopes, past which it is ignored as before.
   */
  private Optional<SafeFuture<InternalValidationResult>> holdGossipValidation(final UInt64 slot) {
    if (heldGossipValidations.incrementAndGet() > MAX_HELD_GOSSIP_VALIDATIONS) {
      heldGossipValidations.decrementAndGet();
      return Optional.empty();
    }
    final SafeFuture<InternalValidationResult> gossipValidationResult = new SafeFuture<>();
    gossipValidationResult.always(heldGossipValidations::decrementAndGet);
    asyncRunner
        .getDelayedFuture(Duration.ofMillis(spec.getSlotDurationMillis(slot)))
        .always(() -> gossipValidationResult.complete(InternalValidationResult.SAVE_FOR_FUTURE));
    return Optional.of(gossipValidationResult);
  }

  /**
   * Keeps the latest candidate received before payload due, or the first one if none was, and
   * returns the candidate this displaced, if any.
   */
  private Optional<PendingExecutionPayload> addPendingExecutionPayload(
      final PendingExecutionPayload candidate) {
    final AtomicReference<PendingExecutionPayload> displaced = new AtomicReference<>();
    pendingExecutionPayloads.compute(
        candidate.executionPayload().getBlockRootAndBuilderIndex(),
        (key, existing) -> {
          if (existing == null) {
            return candidate;
          }
          if (isBeforePayloadDue(candidate.executionPayload(), candidate.arrivalTimestamp())) {
            displaced.set(existing);
            return candidate;
          }
          displaced.set(candidate);
          return existing;
        });
    return Optional.ofNullable(displaced.get());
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
    // Process pending execution payload
    block
        .getMessage()
        .getBody()
        .toVersionGloas()
        .map(BeaconBlockBodyGloas::getSignedExecutionPayloadBid)
        .map(
            bid ->
                new BlockRootAndBuilderIndex(block.getRoot(), bid.getMessage().getBuilderIndex()))
        .map(pendingExecutionPayloads::remove)
        .ifPresent(
            pendingExecutionPayload -> validateAgain(pendingExecutionPayload, Optional.empty()));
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

  // publish payload in cases where initial validation wasn't accepted
  private SafeFuture<Void> publishPayload(
      final InternalValidationResult result,
      final SignedExecutionPayloadEnvelope executionPayload) {
    if (result.isAccept()) {
      ClMeasurement.republishing(executionPayload);
      return executionPayloadPublisher.apply(executionPayload);
    }
    return SafeFuture.COMPLETE;
  }

  /**
   * An envelope kept until its block is imported, with the gossip result held for it if it was
   * received over gossip and its result could be held.
   */
  public record PendingExecutionPayload(
      SignedExecutionPayloadEnvelope executionPayload,
      UInt64 arrivalTimestamp,
      boolean receivedOverGossip,
      Optional<SafeFuture<InternalValidationResult>> gossipValidationResult) {

    /** Gives gossip the result of validating the envelope again, if it is still waiting for one. */
    void completeGossipValidation(final InternalValidationResult result) {
      gossipValidationResult.ifPresent(heldResult -> heldResult.complete(result));
    }

    /** Lets gossip ignore the envelope, as it is no longer kept. */
    void releaseGossipValidation() {
      completeGossipValidation(InternalValidationResult.SAVE_FOR_FUTURE);
    }
  }
}
