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

package tech.pegasys.teku.statetransition.forkchoice;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.infrastructure.logging.P2PLogger.P2P_LOG;
import static tech.pegasys.teku.statetransition.forkchoice.StateRootCollector.addParentStateRoots;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Throwables;
import com.google.common.collect.Lists;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingRunnable;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.EventThread;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.exceptions.FatalServiceFailureException;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.cache.CapturingIndexedAttestationCache;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.StateAndBlockSummary;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.forkchoice.FastConfirmationStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.forkchoice.InvalidCheckpointException;
import tech.pegasys.teku.spec.datastructures.forkchoice.ProtoNodeData;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.SlotAndForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.VoteTracker;
import tech.pegasys.teku.spec.datastructures.forkchoice.VoteUpdater;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult.Status;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.executionlayer.ForkChoiceState;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionPayloadVerificationException;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionPayloadVerifier;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityChecker;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.DataAndValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult.FailureReason;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.common.util.ForkChoiceUtil;
import tech.pegasys.teku.spec.logic.versions.pq.block.AttestationSignaturePhase;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.statetransition.attestation.DeferredAttestations;
import tech.pegasys.teku.statetransition.attestation.VoteUpdates;
import tech.pegasys.teku.statetransition.block.BlockImportPerformance;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement;
import tech.pegasys.teku.statetransition.execution.ReceivedExecutionPayloadEventsChannel;
import tech.pegasys.teku.statetransition.forkchoice.fastconfirmation.FastConfirmationTracker;
import tech.pegasys.teku.statetransition.forkchoice.fastconfirmation.ForkChoiceFastConfirmation;
import tech.pegasys.teku.statetransition.payloadattestation.ValidatablePayloadAttestationMessage;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.util.ShufflingDependentRootUtil;
import tech.pegasys.teku.statetransition.validation.AttestationStateSelector;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.api.LateBlockReorgPreparationHandler;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.protoarray.DeferredVotes;
import tech.pegasys.teku.storage.protoarray.ForkChoiceStrategy;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

public class ForkChoice implements ForkChoiceUpdatedResultSubscriber {

  public static final int BLOCK_CREATION_TOLERANCE_MS = 500;

  /**
   * The most attestations applied in one fork choice task, so that a large batch doesn't hold the
   * fork choice thread for too long at a time.
   */
  public static final int MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK = 1_000;

  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final TimeProvider timeProvider;
  private final EventThread forkChoiceExecutor;
  private final ForkChoiceStateProvider forkChoiceStateProvider;
  private final RecentChainData recentChainData;
  private final ForkChoiceNotifier forkChoiceNotifier;
  private final MergeTransitionBlockValidator transitionBlockValidator;
  private final AttestationStateSelector attestationStateSelector;
  private final DeferredAttestations deferredAttestations = new DeferredAttestations();

  private final Subscribers<OptimisticHeadSubscriber> optimisticSyncSubscribers =
      Subscribers.create(true);
  private final TickProcessor tickProcessor;
  private final FastConfirmationTracker fastConfirmationTracker;
  private final ForkChoiceFastConfirmation forkChoiceFastConfirmation;
  private final boolean forkChoiceLateBlockReorgEnabled;
  private final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler;
  private Optional<Boolean> optimisticSyncing = Optional.empty();

  private final AtomicReference<UInt64> lastProcessHeadSlot = new AtomicReference<>();

  private final LabelledMetric<Counter> getProposerHeadSelectedCounter;

  private final DebugDataDumper debugDataDumper;
  private final AsyncBLSSignatureVerifier signatureVerifier;

  public ForkChoice(
      final Spec spec,
      final TimeProvider timeProvider,
      final EventThread forkChoiceExecutor,
      final RecentChainData recentChainData,
      final ForkChoiceNotifier forkChoiceNotifier,
      final ForkChoiceStateProvider forkChoiceStateProvider,
      final TickProcessor tickProcessor,
      final MergeTransitionBlockValidator transitionBlockValidator,
      final FastConfirmationTracker fastConfirmationTracker,
      final boolean forkChoiceLateBlockReorgEnabled,
      final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler,
      final DebugDataDumper debugDataDumper,
      final MetricsSystem metricsSystem,
      final AsyncBLSSignatureVerifier signatureVerifier) {
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.forkChoiceExecutor = forkChoiceExecutor;
    this.forkChoiceStateProvider = forkChoiceStateProvider;
    this.recentChainData = recentChainData;
    this.forkChoiceNotifier = forkChoiceNotifier;
    this.transitionBlockValidator = transitionBlockValidator;
    this.attestationStateSelector =
        new AttestationStateSelector(spec, recentChainData, metricsSystem);
    this.tickProcessor = tickProcessor;
    this.fastConfirmationTracker = fastConfirmationTracker;
    this.forkChoiceFastConfirmation = new ForkChoiceFastConfirmation(spec, fastConfirmationTracker);
    this.forkChoiceLateBlockReorgEnabled = forkChoiceLateBlockReorgEnabled;
    this.lateBlockReorgPreparationHandler = lateBlockReorgPreparationHandler;
    this.lastProcessHeadSlot.set(UInt64.ZERO);
    LOG.debug("fastConfirmationEnabled is set to {}", fastConfirmationTracker.isEnabled());
    LOG.debug("forkChoiceLateBlockReorgEnabled is set to {}", forkChoiceLateBlockReorgEnabled);
    this.debugDataDumper = debugDataDumper;
    this.signatureVerifier = signatureVerifier;
    getProposerHeadSelectedCounter =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.BEACON,
            "get_proposer_head_selection_total",
            "when late_block_reorg is enabled, counts based on the proposer parent being based on fork choice, head, or parent of head.",
            "selected_source");
    recentChainData.subscribeStoreInitialized(this::onStoreInitialized);
    forkChoiceNotifier.subscribeToForkChoiceUpdatedResult(this);
  }

  @VisibleForTesting
  public ForkChoice(
      final Spec spec,
      final TimeProvider timeProvider,
      final EventThread forkChoiceExecutor,
      final RecentChainData recentChainData,
      final ForkChoiceNotifier forkChoiceNotifier,
      final MergeTransitionBlockValidator transitionBlockValidator,
      final MetricsSystem metricsSystem) {
    this(
        spec,
        timeProvider,
        forkChoiceExecutor,
        recentChainData,
        forkChoiceNotifier,
        new ForkChoiceStateProvider(forkChoiceExecutor, recentChainData),
        new TickProcessor(spec, recentChainData),
        transitionBlockValidator,
        FastConfirmationTracker.NOOP,
        false,
        LateBlockReorgPreparationHandler.NOOP,
        DebugDataDumper.NOOP,
        metricsSystem,
        AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
  }

  @Override
  public void onForkChoiceUpdatedResult(
      final ForkChoiceUpdatedResultNotification forkChoiceUpdatedResultNotification) {
    forkChoiceUpdatedResultNotification
        .forkChoiceUpdatedResultFuture()
        .thenAccept(
            forkChoiceUpdatedResult -> {
              if (forkChoiceUpdatedResultNotification.isTerminalBlockCall()
                  && forkChoiceUpdatedResult.getPayloadStatus().hasInvalidStatus()) {
                LOG.error(
                    "Execution engine considers INVALID recently provided terminal block {}",
                    forkChoiceUpdatedResultNotification.forkChoiceState().headExecutionBlockHash());
                return;
              }
              onForkChoiceUpdatedPayloadResult(
                  forkChoiceUpdatedResultNotification.forkChoiceState(),
                  forkChoiceUpdatedResult.getPayloadStatus());
            })
        .finish(
            error -> {
              final String errorMessage = "Failed to update fork choice. ";
              if (ExceptionUtil.hasCause(error, ConnectException.class)) {
                LOG.error(errorMessage + error.getMessage());
              } else {
                LOG.error(errorMessage, error);
              }
            });
  }

  public SafeFuture<Optional<ChainHead>> processHead() {
    return processHead(Optional.empty(), ForkChoiceUpdatedMode.ALWAYS);
  }

  /** on_block */
  public SafeFuture<BlockImportResult> onBlock(
      final SignedBeaconBlock block,
      final Optional<BlockImportPerformance> blockImportPerformance,
      final BlockBroadcastValidator blockBroadcastValidator,
      final ExecutionLayerChannel executionLayer) {
    final ForkChoiceUtil forkChoiceUtil = spec.atSlot(block.getSlot()).getForkChoiceUtil();
    return forkChoiceUtil
        .retrievePreStateRequiredOnBlock(recentChainData.getStore(), block)
        .thenPeek(__ -> blockImportPerformance.ifPresent(BlockImportPerformance::preStateRetrieved))
        .thenCompose(
            blockSlotState ->
                onBlock(
                    block,
                    blockSlotState,
                    blockImportPerformance,
                    blockBroadcastValidator,
                    executionLayer,
                    forkChoiceUtil));
  }

  public SafeFuture<ExecutionPayloadImportResult> onExecutionPayloadEnvelope(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ExecutionLayerChannel executionLayer) {
    return onExecutionPayloadEnvelope(signedEnvelope, executionLayer, Optional.empty());
  }

  /** on_execution_payload_envelope */
  public SafeFuture<ExecutionPayloadImportResult> onExecutionPayloadEnvelope(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ExecutionLayerChannel executionLayer,
      final Optional<ReceivedExecutionPayloadEventsChannel>
          receivedExecutionPayloadEventsChannelPublisher) {
    final Bytes32 blockRoot = signedEnvelope.getBeaconBlockRoot();
    final Optional<AnchorPoint> stateOnlyAnchor =
        recentChainData
            .getLatestFinalized()
            .filter(anchor -> anchor.getRoot().equals(blockRoot))
            .filter(anchor -> anchor.getSignedBeaconBlock().isEmpty())
            .filter(anchor -> anchor.getState().toVersionGloas().isPresent());
    if (stateOnlyAnchor.isPresent()) {
      return verifyAndImportExecutionPayloadEnvelope(
          signedEnvelope,
          stateOnlyAnchor.get().getState(),
          stateOnlyAnchor,
          executionLayer,
          receivedExecutionPayloadEventsChannelPublisher);
    }
    return recentChainData
        .retrieveBlockAndState(blockRoot)
        .thenCompose(
            maybeBlockAndState ->
                maybeBlockAndState
                    .map(
                        blockAndState ->
                            verifyAndImportExecutionPayloadEnvelope(
                                signedEnvelope,
                                blockAndState.getState(),
                                Optional.empty(),
                                executionLayer,
                                receivedExecutionPayloadEventsChannelPublisher))
                    .orElseGet(
                        () ->
                            SafeFuture.completedFuture(
                                ExecutionPayloadImportResult.FAILED_UNKNOWN_BEACON_BLOCK_ROOT)));
  }

  public SafeFuture<AttestationProcessingResult> onAttestation(
      final ValidatableAttestation attestation) {
    return toProcessingResult(
        validateAttestation(attestation)
            .thenPeek(validated -> applyOnForkChoiceThread(List.of(validated), false)));
  }

  /**
   * Processes attestations as {@link #onAttestation(ValidatableAttestation)} does, but applies the
   * votes of up to {@link #MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK} attestations in a single fork
   * choice task and vote transaction, rather than submitting one task per attestation.
   *
   * <p>Use it when many attestations are released at once, such as those waiting in the pending
   * pool for a block or payload that has just been imported. Those attestations usually had their
   * signatures verified before they were deferred, so they validate immediately: one task each
   * would submit thousands of tasks to the fork choice thread within milliseconds and overflow its
   * queue, failing them along with anything else submitted meanwhile, such as block imports.
   *
   * <p>The votes of a task are applied once all of its attestations have been validated.
   *
   * @return a result for each attestation, in the same order as {@code attestations}
   */
  public List<SafeFuture<AttestationProcessingResult>> onAttestations(
      final List<ValidatableAttestation> attestations) {
    return Lists.partition(attestations, MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK).stream()
        .flatMap(
            batch -> {
              final List<SafeFuture<ValidatedAttestation>> validations =
                  batch.stream().map(this::validateAttestation).toList();
              // A failed validation only fails its own result, the others are still applied
              SafeFuture.allOf(validations.toArray(SafeFuture[]::new))
                  .always(
                      () ->
                          applyOnForkChoiceThread(
                              validations.stream()
                                  .filter(validation -> !validation.isCompletedExceptionally())
                                  .map(SafeFuture::getImmediately)
                                  .toList(),
                              true));
              return validations.stream().map(this::toProcessingResult);
            })
        .toList();
  }

  private SafeFuture<ValidatedAttestation> validateAttestation(
      final ValidatableAttestation attestation) {
    // Starting validation doesn't throw: any error only fails this attestation
    return SafeFuture.of(
            () -> attestationStateSelector.getStateForForkChoice(attestation.getData()))
        .thenCompose(
            maybeState ->
                spec.validateAttestationAsync(
                    recentChainData.getStore(), attestation, maybeState, signatureVerifier))
        .thenApply(
            validationResult -> {
              final boolean deferred =
                  validationResult.getStatus() == Status.DEFER_FORK_CHOICE_PROCESSING;
              if (!validationResult.isSuccessful() && !deferred) {
                return ValidatedAttestation.completed(attestation, validationResult);
              }
              if (deferred && !getFullPayloadVoteHint(attestation.getData())) {
                // No full payload target to check, so avoid the fork choice thread
                deferredAttestations.addAttestation(getIndexedAttestation(attestation), false);
                return ValidatedAttestation.completed(attestation, validationResult);
              }
              return ValidatedAttestation.toApplyOnForkChoiceThread(attestation, validationResult);
            });
  }

  private SafeFuture<AttestationProcessingResult> toProcessingResult(
      final SafeFuture<ValidatedAttestation> validation) {
    return validation
        .thenCompose(ValidatedAttestation::result)
        .exceptionallyCompose(
            error -> {
              final Throwable rootCause = Throwables.getRootCause(error);
              if (rootCause instanceof InvalidCheckpointException) {
                return SafeFuture.completedFuture(
                    AttestationProcessingResult.invalid(rootCause.getMessage()));
              }
              return SafeFuture.failedFuture(error);
            });
  }

  /**
   * Applies the validated attestations that still need the fork choice thread in a single task,
   * which completes their results. If the task fails, for example because the fork choice queue is
   * full, so do they.
   *
   * @param isBatch whether the attestations are a batch from {@link #onAttestations(List)}. A
   *     failed batch is logged once, so that dropping up to {@link
   *     #MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK} votes is visible without logging each of them.
   */
  private void applyOnForkChoiceThread(
      final List<ValidatedAttestation> validatedAttestations, final boolean isBatch) {
    final List<ValidatedAttestation> toApply =
        validatedAttestations.stream().filter(validated -> !validated.result().isDone()).toList();
    if (toApply.isEmpty()) {
      return;
    }
    onForkChoiceThread(() -> applyValidatedAttestations(toApply))
        .finish(
            error -> {
              if (isBatch) {
                LOG.debug(
                    "Failed to apply a batch of {} attestations to fork choice: {}",
                    toApply.size(),
                    error.getMessage());
              }
              toApply.forEach(validated -> validated.result().completeExceptionally(error));
            });
  }

  private void applyValidatedAttestations(final List<ValidatedAttestation> validatedAttestations) {
    final ForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();
    final List<ValidatedAttestation> awaitingCommit = new ArrayList<>();
    VoteUpdater transaction = null;
    for (final ValidatedAttestation validated : validatedAttestations) {
      // An error applying one attestation only fails that attestation. Votes it already added to
      // the transaction are committed with the others: they come from a valid attestation, so
      // counting only some of them is no worse than counting none.
      try {
        final AttestationProcessingResult validationResult = validated.validationResult();
        final IndexedAttestationLight indexedAttestation =
            getIndexedAttestation(validated.attestation());
        final boolean fullPayloadHint = getFullPayloadVoteHint(indexedAttestation.data());
        if (isFullPayloadVoteMissingTarget(
            forkChoiceStrategy, indexedAttestation.data().getBeaconBlockRoot(), fullPayloadHint)) {
          validated.result().complete(AttestationProcessingResult.UNKNOWN_EXECUTION_PAYLOAD);
        } else if (validationResult.isSuccessful()) {
          if (transaction == null) {
            transaction = recentChainData.startVoteUpdate();
          }
          forkChoiceStrategy.onAttestation(transaction, indexedAttestation);
          awaitingCommit.add(validated);
        } else {
          deferredAttestations.addAttestation(indexedAttestation, fullPayloadHint);
          validated.result().complete(validationResult);
        }
      } catch (final RuntimeException e) {
        validated.result().completeExceptionally(e);
      }
    }
    if (transaction != null) {
      transaction.commit();
    }
    // Votes only count once committed, so their results are reported after that. The other
    // results don't depend on the commit, so a failed commit only fails the votes.
    awaitingCommit.forEach(validated -> validated.result().complete(validated.validationResult()));
  }

  /**
   * An attestation validated for fork choice. Either {@link #result()} is already complete, or the
   * attestation still has to be applied on the fork choice thread, which then completes it.
   */
  private record ValidatedAttestation(
      ValidatableAttestation attestation,
      AttestationProcessingResult validationResult,
      SafeFuture<AttestationProcessingResult> result) {

    static ValidatedAttestation completed(
        final ValidatableAttestation attestation,
        final AttestationProcessingResult validationResult) {
      return new ValidatedAttestation(
          attestation, validationResult, SafeFuture.completedFuture(validationResult));
    }

    static ValidatedAttestation toApplyOnForkChoiceThread(
        final ValidatableAttestation attestation,
        final AttestationProcessingResult validationResult) {
      return new ValidatedAttestation(attestation, validationResult, new SafeFuture<>());
    }
  }

  public SafeFuture<List<ValidatableAttestation>> applyIndexedAttestations(
      final List<ValidatableAttestation> attestations) {
    return onForkChoiceThread(
        () -> {
          final VoteUpdater transaction = recentChainData.startVoteUpdate();
          final ForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();
          final List<ValidatableAttestation> attestationsWaitingForFullPayload = new ArrayList<>();
          attestations.forEach(
              attestation -> {
                final IndexedAttestationLight indexedAttestation =
                    getIndexedAttestation(attestation);
                if (!applyIndexedAttestation(forkChoiceStrategy, transaction, indexedAttestation)) {
                  attestationsWaitingForFullPayload.add(attestation);
                }
              });
          transaction.commit();
          return attestationsWaitingForFullPayload;
        });
  }

  public void onAttesterSlashing(
      final AttesterSlashing slashing,
      final InternalValidationResult validationStatus,
      final boolean fromNetwork) {
    if (!validationStatus.isAccept()) {
      return;
    }
    onForkChoiceThread(
            () -> {
              final VoteUpdater transaction = recentChainData.startVoteUpdate();
              storeEquivocatingIndices(slashing, transaction);
              transaction.commit();
            })
        .finishStackTrace();
  }

  public void onPayloadAttestationMessage(
      final ValidatablePayloadAttestationMessage validatableMessage,
      final InternalValidationResult result,
      final boolean fromNetwork) {
    if (!result.isAccept()) {
      return;
    }
    final IntSet ptcPositions =
        validatableMessage
            .getPayloadTimelinessCommitteePositions()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Payload Timeliness Committee positions must be calculated before recording a payload attestation vote"));
    recentChainData
        .getUpdatableForkChoiceStrategy()
        .ifPresent(
            strategy ->
                strategy.onPayloadTimelinessCommitteeVote(
                    validatableMessage.getData().getBeaconBlockRoot(),
                    ptcPositions,
                    validatableMessage.getData().isPayloadPresent(),
                    validatableMessage.getData().isBlobDataAvailable()));
  }

  public void subscribeToOptimisticHeadChangesAndUpdate(final OptimisticHeadSubscriber subscriber) {
    optimisticSyncSubscribers.subscribe(subscriber);
    getOptimisticSyncing().ifPresent(subscriber::onOptimisticHeadChanged);
  }

  public void onTick(
      final UInt64 currentTimeMillis, final Optional<TickProcessingPerformance> performanceRecord) {
    final UpdatableStore store = recentChainData.getStore();
    final UInt64 slotAtStartOfTick = spec.getCurrentSlot(store);
    tickProcessor.onTick(currentTimeMillis).join();
    performanceRecord.ifPresent(TickProcessingPerformance::tickProcessorComplete);
    final UInt64 currentSlot = spec.getCurrentSlot(store);
    if (currentSlot.isGreaterThan(slotAtStartOfTick)) {
      final SafeFuture<Void> deferredAttestationsFuture = applyDeferredAttestations(currentSlot);
      // The slot boundary expires the previous slot's proposer boost and makes the previous slot's
      // votes applicable, either of which can change the head, so recompute it now rather than
      // waiting for attestation due. When fast confirmation is enabled, the slot-start work runs
      // entirely off the fork-choice thread (on the fast confirmation runner) with no blocking
      // join; it never gates tick processing.
      if (fastConfirmationTracker.isEnabled()) {
        forkChoiceFastConfirmation.processForSlot(
            currentSlot,
            deferredAttestationsFuture,
            this::processHeadWithoutForkChoiceUpdate,
            this::notifyForkChoiceUpdatedForFastConfirmation);
      } else {
        // No node slot is passed so lastProcessHeadSlot is left alone and fork choice still runs
        // again at attestation due, picking up votes that arrive after the slot starts. The fcU is
        // only sent if the head changed: an fcU makes the notifier prepare payload attributes for
        // the next slot, which loads a state on the head before checking the proposer, and is
        // wasted work while the head is unchanged.
        deferredAttestationsFuture
            .thenCompose(__ -> processHead(Optional.empty(), ForkChoiceUpdatedMode.IF_HEAD_CHANGED))
            .finish(error -> LOG.error("Fork choice updating head at slot start failed", error));
      }
    }
    performanceRecord.ifPresent(TickProcessingPerformance::deferredAttestationsApplied);
  }

  private void onStoreInitialized() {
    fastConfirmationTracker.initialize(recentChainData.getStore());
    initializeProtoArrayForkChoice();
  }

  private void initializeProtoArrayForkChoice() {
    processHead().join();
  }

  SafeFuture<Optional<ChainHead>> processHead(final UInt64 nodeSlot) {
    return processHead(Optional.of(nodeSlot), ForkChoiceUpdatedMode.ALWAYS);
  }

  /**
   * Processes the slot head for fast confirmation without sending the fcU. The confirmed root feeds
   * {@code safe_block_hash}, so the fcU is sent afterwards (see {@link
   * ForkChoiceFastConfirmation}), once {@code on_fast_confirmation} has updated it — otherwise the
   * slot-start fcU would carry the previous slot's confirmed root.
   *
   * <p>No node slot is passed, so {@link #lastProcessHeadSlot} is left alone and fork choice still
   * runs again at attestation due, picking up votes and blocks that arrive after the slot starts.
   */
  SafeFuture<Optional<ChainHead>> processHeadWithoutForkChoiceUpdate() {
    return processHead(Optional.empty(), ForkChoiceUpdatedMode.NEVER);
  }

  private SafeFuture<Optional<ChainHead>> processHead(
      final Optional<UInt64> nodeSlot, final ForkChoiceUpdatedMode forkChoiceUpdatedMode) {
    final Checkpoint retrievedJustifiedCheckpoint =
        recentChainData.getStore().getJustifiedCheckpoint();
    return recentChainData
        .retrieveCheckpointState(
            spec.getCheckpointStateCheckpoint(
                retrievedJustifiedCheckpoint, spec.getCurrentEpoch(recentChainData.getStore())))
        .thenCompose(
            maybeJustifiedCheckpointState ->
                onForkChoiceThread(
                    () -> {
                      final Checkpoint finalizedCheckpoint =
                          recentChainData.getStore().getFinalizedCheckpoint();
                      final Checkpoint justifiedCheckpoint =
                          recentChainData.getStore().getJustifiedCheckpoint();
                      if (!justifiedCheckpoint.equals(retrievedJustifiedCheckpoint)) {
                        LOG.debug(
                            "Skipping head block update as justified checkpoint was updated while loading checkpoint state. Was {} ({}) but now {} ({})",
                            retrievedJustifiedCheckpoint::getEpoch,
                            retrievedJustifiedCheckpoint::getRoot,
                            justifiedCheckpoint::getEpoch,
                            justifiedCheckpoint::getRoot);
                        return recentChainData.getChainHead();
                      }
                      if (maybeJustifiedCheckpointState.isEmpty()) {
                        LOG.debug(
                            "Retrieved justified checkpoint state for {} was empty, cannot update head given current information.",
                            justifiedCheckpoint::getRoot);
                        return recentChainData.getChainHead();
                      }
                      // Read in the same fork-choice task as the update, so a concurrent block
                      // import cannot land between the two reads.
                      final Optional<ChainHead> previousHead = recentChainData.getChainHead();
                      final Optional<ChainHead> newHead =
                          updateHeadTransaction(
                              nodeSlot,
                              maybeJustifiedCheckpointState.orElseThrow(),
                              finalizedCheckpoint,
                              justifiedCheckpoint);
                      nodeSlot.ifPresent(lastProcessHeadSlot::set);

                      // Callers that pass NEVER send the fcU themselves: pre-proposal
                      // (prepareForBlockProduction) after the proposer-head override, and fast
                      // confirmation after on_fast_confirmation updates the confirmed root.
                      if (forkChoiceUpdatedMode.shouldSend(previousHead, newHead)) {
                        notifyForkChoiceUpdatedAndOptimisticSyncingChanged(
                            Optional.empty(), Optional.empty());
                      }
                      return newHead;
                    }));
  }

  private Optional<ChainHead> updateHeadTransaction(
      final Optional<UInt64> nodeSlot,
      final BeaconState justifiedState,
      final Checkpoint finalizedCheckpoint,
      final Checkpoint justifiedCheckpoint) {
    if (forkChoiceLateBlockReorgEnabled) {
      recentChainData.getStore().computeBalanceThresholds(justifiedState);
    }
    final VoteUpdater transaction = recentChainData.startVoteUpdate();
    final List<UInt64> justifiedEffectiveBalances =
        spec.getBeaconStateUtil(justifiedState.getSlot())
            .getEffectiveActiveUnslashedBalances(justifiedState);

    // If a runtime exception occurs while updating protoarray, we could skip the transaction
    // commit.
    // There is no clean way to solve it unless we move to a fully transactional protoarray update.
    // Currently, the assumption is that any exception thrown by design is happening before any
    // update to protoarray, so it is correct to skip the transaction commit.
    final SlotAndForkChoiceNode headNode =
        transaction.applyForkChoiceScoreChanges(
            recentChainData.getCurrentSlot().orElseThrow(),
            recentChainData.getCurrentEpoch().orElseThrow(),
            finalizedCheckpoint,
            justifiedCheckpoint,
            justifiedEffectiveBalances,
            recentChainData.getStore().getProposerBoostRoot(),
            spec.getProposerBoostAmount(justifiedState));

    try {
      recentChainData.updateHead(headNode.node(), nodeSlot.orElse(headNode.slot()));
    } finally {
      // here we just make sure to commit, because protoarray has been updated. We just had an
      // exception while updating recentChainData which will become consistent again on the next
      // successful updateHead call
      transaction.commit();
    }

    return recentChainData.getChainHead();
  }

  /**
   * Import a block to the store. The supplied blockSlotState must already have empty slots
   * processed to the same slot as the block.
   */
  private SafeFuture<BlockImportResult> onBlock(
      final SignedBeaconBlock block,
      final Optional<BeaconState> blockSlotState,
      final Optional<BlockImportPerformance> blockImportPerformance,
      final BlockBroadcastValidator blockBroadcastValidator,
      final ExecutionLayerChannel executionLayer,
      final ForkChoiceUtil forkChoiceUtil) {
    if (blockSlotState.isEmpty()) {
      return SafeFuture.completedFuture(BlockImportResult.FAILED_UNKNOWN_PARENT);
    }
    checkArgument(
        block.getSlot().equals(blockSlotState.get().getSlot()),
        "State must have processed slots up to the block slot. Block slot %s, state slot %s",
        block.getSlot(),
        blockSlotState.get().getSlot());

    final ForkChoicePayloadExecutor payloadExecutor =
        ForkChoicePayloadExecutor.create(spec, recentChainData, block, executionLayer);
    final OrbitMeasurement.Verification verification = OrbitMeasurement.verification(block);
    final BlockImportResult preconditionCheckResult =
        forkChoiceUtil.checkOnBlockConditions(
            block, blockSlotState.get(), recentChainData.getStore());
    if (!preconditionCheckResult.isSuccessful()) {
      verification.close();
      reportInvalidBlock(block, preconditionCheckResult);
      return SafeFuture.completedFuture(preconditionCheckResult);
    }

    final CapturingIndexedAttestationCache indexedAttestationCache =
        IndexedAttestationCache.capturing();

    final AvailabilityChecker<?> availabilityChecker =
        forkChoiceUtil.createAvailabilityCheckerOnBlock(block);

    if (spec.dataColumnSidecarsHaveSignedBlockHeader(block.getSlot())) {
      recentChainData.cacheBlockProposerSigningContext(block, blockSlotState.get());
    }
    availabilityChecker.initiateDataAvailabilityCheck();

    final AttestationSignaturePhase.Work<BeaconState, StateTransitionException> processBlock =
        () ->
            spec.getBlockProcessor(block.getSlot())
                .processAndValidateBlock(
                    block,
                    blockSlotState.get(),
                    indexedAttestationCache,
                    Optional.of(payloadExecutor));
    final BeaconState postState;
    try {
      postState =
          verification.isRecording()
              ? AttestationSignaturePhase.observe(verification, processBlock)
              : processBlock.run();
    } catch (final StateTransitionException e) {
      final BlockImportResult result = BlockImportResult.failedStateTransition(e);
      reportInvalidBlock(block, result);
      return SafeFuture.completedFuture(result);
    } finally {
      verification.close();
    }
    blockImportPerformance.ifPresent(BlockImportPerformance::postStateCreated);

    final SafeFuture<? extends DataAndValidationResult<?>> dataAndValidationResultSafeFuture =
        availabilityChecker
            .getAndLogAvailabilityCheckResult(LOG)
            .thenPeek(
                result -> {
                  blockImportPerformance.ifPresent(BlockImportPerformance::dataAvailabilityChecked);
                  // consensus validation is completed when DA check is completed
                  if (result.isSuccess()) {
                    blockBroadcastValidator.onConsensusValidationSucceeded();
                    // For Fulu, record timeliness at DA completion rather than block body arrival
                    if (forkChoiceUtil.isDataAvailabilityRequiredForTimeliness()) {
                      recentChainData.setBlockTimelinessAfterDataAvailability(
                          block, timeProvider.getTimeInMillis());
                    }
                  }
                });

    final SafeFuture<PayloadValidationResult> payloadValidationFuture =
        payloadExecutor
            .getExecutionResult()
            .thenPeek(
                __ ->
                    blockImportPerformance.ifPresent(
                        BlockImportPerformance::executionResultReceived));

    return blockBroadcastValidator
        .getResult()
        .thenCompose(
            broadcastValidationResult -> {
              if (broadcastValidationResult.isFailure()) {
                return SafeFuture.completedFuture(BlockImportResult.FAILED_BROADCAST_VALIDATION);
              }

              return payloadValidationFuture.thenCombineAsync(
                  dataAndValidationResultSafeFuture,
                  (payloadResult, dataAndValidationResult) ->
                      measureBlockImport(
                          block,
                          () ->
                              importBlockAndState(
                                  block,
                                  blockSlotState.get(),
                                  blockImportPerformance,
                                  forkChoiceUtil,
                                  indexedAttestationCache,
                                  postState,
                                  payloadResult,
                                  dataAndValidationResult)),
                  forkChoiceExecutor);
            });
  }

  private SafeFuture<ExecutionPayloadImportResult> verifyAndImportExecutionPayloadEnvelope(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final BeaconState state,
      final Optional<AnchorPoint> stateOnlyAnchor,
      final ExecutionLayerChannel executionLayer,
      final Optional<ReceivedExecutionPayloadEventsChannel>
          receivedExecutionPayloadEventsChannelPublisher) {
    final ForkChoiceUtil forkChoiceUtil = spec.atSlot(signedEnvelope.getSlot()).getForkChoiceUtil();

    final AvailabilityChecker<?> availabilityChecker =
        forkChoiceUtil.createAvailabilityCheckerOnExecutionPayloadEnvelope(state, signedEnvelope);
    final ForkChoicePayloadExecutorGloas payloadExecutor =
        ForkChoicePayloadExecutorGloas.create(signedEnvelope, executionLayer);

    // Verify the execution payload envelope. Use the spec-configured verifier (SIMPLE in
    // production) rather than hardcoding it, so reference tests with bls_setting: 2 can disable
    // signature verification the same way every other verification path does.
    final BLSSignatureVerifier envelopeSignatureVerifier =
        spec.atSlot(signedEnvelope.getSlot()).getConfig().getBLSSignatureVerifier();
    final ExecutionPayloadVerifier verifier =
        spec.getExecutionPayloadVerifier(signedEnvelope.getSlot());
    try {
      if (stateOnlyAnchor.isPresent()) {
        // The anchor state may be advanced past its block; verify at the block's slot.
        verifier.verifyCheckpointAnchorExecutionPayloadEnvelope(
            signedEnvelope,
            stateOnlyAnchor.get(),
            envelopeSignatureVerifier,
            Optional.of(payloadExecutor));
      } else {
        verifier.verifyExecutionPayloadEnvelope(
            signedEnvelope, state, envelopeSignatureVerifier, Optional.of(payloadExecutor));
      }
    } catch (final ExecutionPayloadVerificationException ex) {
      final ExecutionPayloadImportResult result =
          ExecutionPayloadImportResult.failedVerification(ex);
      reportInvalidExecutionPayload(signedEnvelope, result);
      return SafeFuture.completedFuture(result);
    }

    // Reject invalid envelopes before starting sampling. Verification starts the asynchronous EL
    // request without awaiting it, so DA sampling and EL validation still run concurrently.
    availabilityChecker.initiateDataAvailabilityCheck();
    final SafeFuture<? extends DataAndValidationResult<?>> dataAndValidationResultFuture =
        availabilityChecker
            .getAndLogAvailabilityCheckResult(LOG)
            .thenPeek(
                dataAndValidationResult -> {
                  measureDataAvailability(signedEnvelope, dataAndValidationResult);
                  if (dataAndValidationResult.isSuccess()) {
                    // notify the execution payload is available
                    receivedExecutionPayloadEventsChannelPublisher.ifPresent(
                        publisher -> publisher.onExecutionPayloadAvailable(signedEnvelope));
                  }
                })
            .whenException(
                error ->
                    ClMeasurement.envelopeDataAvailability(
                        signedEnvelope,
                        isCancellation(error) ? "cancelled" : "error",
                        isCancellation(error) ? "cancelled" : "other"));

    return payloadExecutor
        .getExecutionResult()
        .thenCombineAsync(
            dataAndValidationResultFuture,
            (payloadResult, dataAndValidationResult) ->
                measureEnvelopeImport(
                    signedEnvelope,
                    () ->
                        importExecutionPayload(
                            signedEnvelope,
                            forkChoiceUtil,
                            payloadResult,
                            dataAndValidationResult)),
            forkChoiceExecutor);
  }

  /**
   * Imports a block, recording a failed import for the CL object telemetry. A successful one is
   * recorded where its store transaction commits.
   */
  private static BlockImportResult measureBlockImport(
      final SignedBeaconBlock block, final Supplier<BlockImportResult> importer) {
    final BlockImportResult result;
    try {
      result = importer.get();
    } catch (final RuntimeException e) {
      ClMeasurement.blockImportFailed(block, "other");
      throw e;
    }
    if (!result.isSuccessful()) {
      ClMeasurement.blockImportFailed(
          block, ClMeasurement.importFailureReason(result.getFailureReason()));
    }
    return result;
  }

  /**
   * Imports an envelope, recording a failed import for the CL object telemetry. A successful one is
   * recorded where its store transaction commits.
   */
  private static ExecutionPayloadImportResult measureEnvelopeImport(
      final SignedExecutionPayloadEnvelope envelope,
      final Supplier<ExecutionPayloadImportResult> importer) {
    final ExecutionPayloadImportResult result;
    try {
      result = importer.get();
    } catch (final RuntimeException e) {
      ClMeasurement.envelopeImportFailed(envelope, "other");
      throw e;
    }
    if (!result.isSuccessful()) {
      ClMeasurement.envelopeImportFailed(
          envelope, ClMeasurement.importFailureReason(result.getFailureReason()));
    }
    return result;
  }

  /** Records the envelope's data availability decision for the CL object telemetry. */
  private static void measureDataAvailability(
      final SignedExecutionPayloadEnvelope envelope, final DataAndValidationResult<?> result) {
    if (result.isSuccess()) {
      ClMeasurement.envelopeDataAvailability(envelope, "success", "none");
    } else if (result.cause().map(ForkChoice::isCancellation).orElse(false)) {
      ClMeasurement.envelopeDataAvailability(envelope, "cancelled", "cancelled");
    } else if (result.validationResult() == AvailabilityValidationResult.NOT_AVAILABLE) {
      ClMeasurement.envelopeDataAvailability(envelope, "error", "timeout");
    } else if (result.validationResult() == AvailabilityValidationResult.INVALID) {
      ClMeasurement.envelopeDataAvailability(envelope, "error", "invalid_object");
    } else {
      ClMeasurement.envelopeDataAvailability(envelope, "error", "other");
    }
  }

  private static boolean isCancellation(final Throwable error) {
    return ExceptionUtil.hasCause(error, CancellationException.class);
  }

  private BlockImportResult importBlockAndState(
      final SignedBeaconBlock block,
      final BeaconState blockSlotState,
      final Optional<BlockImportPerformance> blockImportPerformance,
      final ForkChoiceUtil forkChoiceUtil,
      final CapturingIndexedAttestationCache indexedAttestationCache,
      final BeaconState postState,
      final PayloadValidationResult payloadValidationResult,
      final DataAndValidationResult<?> dataAndValidationResult) {
    blockImportPerformance.ifPresent(BlockImportPerformance::beginImporting);
    final PayloadStatus payloadResult = payloadValidationResult.getStatus();
    if (payloadResult.hasInvalidStatus()) {
      final BlockImportResult result =
          BlockImportResult.failedStateTransition(
              new IllegalStateException(
                  "Invalid ExecutionPayload: "
                      + payloadResult.getValidationError().orElse("No reason provided")));
      reportInvalidBlock(block, result);
      payloadValidationResult
          .getInvalidTransitionBlockRoot()
          .ifPresentOrElse(
              invalidTransitionBlockRoot ->
                  getForkChoiceStrategy()
                      .onExecutionPayloadResult(invalidTransitionBlockRoot, payloadResult, true),
              () ->
                  getForkChoiceStrategy()
                      .onExecutionPayloadResult(block.getParentRoot(), payloadResult, false));
      return result;
    }

    if (payloadResult.hasNotValidatedStatus()
        && !spec.atSlot(block.getSlot())
            .getForkChoiceUtil()
            .canOptimisticallyImport(recentChainData.getStore(), block)) {
      return BlockImportResult.FAILED_EXECUTION_PAYLOAD_EXECUTION_SYNCING;
    }

    if (payloadResult.hasFailedExecution()) {
      return BlockImportResult.failedExecutionPayloadExecution(
          payloadResult.getFailureCause().orElseThrow());
    }

    switch (dataAndValidationResult.validationResult()) {
      case NOT_AVAILABLE -> {
        return BlockImportResult.failedDataAvailabilityCheckNotAvailable(
            dataAndValidationResult.cause());
      }
      case INVALID -> {
        debugDataDumper.saveInvalidSidecars(dataAndValidationResult.data(), block);
        return BlockImportResult.failedDataAvailabilityCheckInvalid(
            dataAndValidationResult.cause());
      }
      default -> {}
    }

    final ForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();

    // Now that we're on the fork choice thread, make sure the block still descends from finalized
    // (which may have changed while we were processing the block, as may the validity of the parent
    // node it builds on)
    if (!forkChoiceUtil.blockDescendsFromLatestFinalizedBlock(
        block, blockSlotState, recentChainData.getStore(), forkChoiceStrategy)) {
      return BlockImportResult.FAILED_INVALID_ANCESTRY;
    }

    final StoreTransaction transaction = recentChainData.startStoreTransaction();
    addParentStateRoots(spec, blockSlotState, transaction);

    final Optional<List<BlobSidecar>> blobSidecars =
        extractBlobSidecarsFromValidationResults(dataAndValidationResult, block);
    final Optional<UInt64> earliestBlobSidecarsSlot =
        computeEarliestBlobSidecarsSlot(
            recentChainData.getStore(), dataAndValidationResult, block.getMessage());

    final Optional<ForkChoiceNode> preImportHead =
        recentChainData.getChainHead().map(ChainHead::getForkChoiceNode);

    forkChoiceUtil.applyBlockToStore(
        transaction,
        block,
        postState,
        payloadResult.hasNotValidatedStatus(),
        blobSidecars,
        earliestBlobSidecarsSlot);

    // Use live import time for deadlines without advancing the fork-choice store.
    final UInt64 importTimeMillis = timeProvider.getTimeInMillis();
    recentChainData.setBlockTimelinessAtImport(block, importTimeMillis);
    final boolean shouldUpdateProposerBoostRoot =
        preImportHead
            .filter(
                forkChoiceNode ->
                    shouldUpdateProposerBoostRoot(
                        block, forkChoiceNode, forkChoiceStrategy, transaction, importTimeMillis))
            .isPresent();
    if (shouldUpdateProposerBoostRoot) {
      transaction.setProposerBoostRoot(block.getRoot());
    }

    blockImportPerformance.ifPresent(BlockImportPerformance::transactionReady);
    // Note: not using thenRun here because we want to ensure each step is on the event thread
    transaction.commit().join();
    blockImportPerformance.ifPresent(BlockImportPerformance::transactionCommitted);
    ClMeasurement.blockImported(block);
    // Invalid payload statuses returned above, so the direct-invalid flag is irrelevant here.
    // Gloas skips this on_block notification entirely.
    if (forkChoiceUtil.shouldNotifyForkChoiceUpdatedOnBlock()) {
      forkChoiceStrategy.onExecutionPayloadResult(block.getRoot(), payloadResult, false);
    }

    final UInt64 currentEpoch = spec.computeEpochAtSlot(spec.getCurrentSlot(transaction));

    // We only need to apply attestations from the current or previous epoch. If the block is from
    // before that, none of the attestations will be applicable so just skip the whole step.
    if (spec.computeEpochAtSlot(block.getSlot())
        .isGreaterThanOrEqualTo(currentEpoch.minusMinZero(1))) {
      final VoteUpdater voteUpdater = recentChainData.startVoteUpdate();
      // We also need to handle recent AttesterSlashings to update equivocating validator indices
      // We don't need any epochs older than previous as it doesn't affect ForkChoice
      applyPayloadAttestationsFromBlock(block, postState);
      applyAttesterSlashingsFromBlock(block, voteUpdater);
      applyVotesFromBlock(forkChoiceStrategy, currentEpoch, indexedAttestationCache, voteUpdater);
      voteUpdater.commit();
    }

    final BlockImportResult result;
    if (payloadResult.hasValidStatus()) {
      result = BlockImportResult.successful(block);
    } else {
      result = BlockImportResult.optimisticallySuccessful(block);
    }
    updateForkChoiceForImportedBlock(
        block, shouldUpdateProposerBoostRoot, result, forkChoiceStrategy);
    if (forkChoiceUtil.shouldNotifyForkChoiceUpdatedOnBlock()) {
      notifyForkChoiceUpdatedAndOptimisticSyncingChanged(Optional.empty(), Optional.empty());
    }
    return result;
  }

  private ExecutionPayloadImportResult importExecutionPayload(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ForkChoiceUtil forkChoiceUtil,
      final PayloadStatus payloadStatus,
      final DataAndValidationResult<?> dataAndValidationResult) {
    if (payloadStatus.hasInvalidStatus()) {
      final ExecutionPayloadImportResult result =
          ExecutionPayloadImportResult.failedVerification(
              new IllegalStateException(
                  "Invalid ExecutionPayload: "
                      + payloadStatus.getValidationError().orElse("No reason provided")));
      reportInvalidExecutionPayload(signedEnvelope, result);
      // Use the block's own root, so the parent's payload is also invalidated when the latest
      // valid hash is from before it
      getForkChoiceStrategy()
          .onExecutionPayloadResult(signedEnvelope.getBeaconBlockRoot(), payloadStatus, false);
      return result;
    }

    if (payloadStatus.hasFailedExecution()) {
      return ExecutionPayloadImportResult.failedExecution(
          payloadStatus.getFailureCause().orElseThrow());
    }

    switch (dataAndValidationResult.validationResult()) {
      case NOT_AVAILABLE -> {
        return ExecutionPayloadImportResult.failedDataAvailabilityCheckNotAvailable(
            dataAndValidationResult.cause());
      }
      case INVALID -> {
        return ExecutionPayloadImportResult.failedDataAvailabilityCheckInvalid(
            dataAndValidationResult.cause());
      }
      default -> {}
    }

    final StoreTransaction transaction = recentChainData.startStoreTransaction();

    final ExecutionPayloadImportResult result;
    if (payloadStatus.hasValidStatus()) {
      result = ExecutionPayloadImportResult.successful(signedEnvelope);
    } else {
      result = ExecutionPayloadImportResult.optimisticallySuccessful(signedEnvelope);
    }

    forkChoiceUtil.applyExecutionPayloadToStore(
        transaction, signedEnvelope, result.isImportedOptimistically());

    // Note: not using thenRun here because we want to ensure each step is on the event thread
    transaction.commit().join();
    ClMeasurement.envelopeImported(signedEnvelope);

    final ForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();

    forkChoiceStrategy.onExecutionPayloadResult(
        signedEnvelope.getBeaconBlockRoot(), payloadStatus, false);

    updateForkChoiceForImportedExecutionPayload(forkChoiceStrategy);
    notifyForkChoiceUpdatedAndOptimisticSyncingChanged(Optional.empty(), Optional.empty());

    return result;
  }

  // from consensus-specs/fork-choice:
  private boolean shouldUpdateProposerBoostRoot(
      final SignedBeaconBlock block,
      final ForkChoiceNode preImportHead,
      final ForkChoiceStrategy forkChoiceStrategy,
      final StoreTransaction transaction,
      final UInt64 importTimeMillis) {
    // is_first_block
    if (transaction.getProposerBoostRoot().isPresent()) {
      return false;
    }
    // is_current_slot
    final UInt64 currentSlot = spec.getCurrentSlot(transaction);
    final UInt64 liveCurrentSlot =
        spec.getCurrentSlotFromTimeMillis(importTimeMillis, transaction.getGenesisTimeMillis());
    // The store may lead live time after an early production tick, but must not boost a block
    // whose slot live time has already passed, even if Fulu recorded timely DA earlier.
    if (!block.getSlot().equals(currentSlot) || liveCurrentSlot.isGreaterThan(block.getSlot())) {
      return false;
    }
    // is_timely
    if (recentChainData.isBlockLate(block.getRoot())) {
      return false;
    }

    final UInt64 currentEpoch = spec.computeEpochAtSlot(currentSlot);
    final Optional<Bytes32> maybeBlockDependentRoot =
        getShufflingDependentRoot(block, currentEpoch, forkChoiceStrategy);
    final Optional<Bytes32> maybeHeadDependentRoot =
        getShufflingDependentRoot(preImportHead, currentEpoch, forkChoiceStrategy);
    return maybeBlockDependentRoot.isPresent()
        && maybeBlockDependentRoot.equals(maybeHeadDependentRoot);
  }

  private Optional<Bytes32> getShufflingDependentRoot(
      final SignedBeaconBlock block,
      final UInt64 epoch,
      final ForkChoiceStrategy forkChoiceStrategy) {
    final Optional<UInt64> maybeDependentSlot = getShufflingDependentSlot(epoch);
    if (maybeDependentSlot.isEmpty()) {
      return Optional.of(Bytes32.ZERO);
    }
    final UInt64 dependentSlot = maybeDependentSlot.get();
    if (!block.getSlot().isGreaterThan(dependentSlot)) {
      return Optional.of(block.getRoot());
    }
    return forkChoiceStrategy.getAncestor(block.getParentRoot(), dependentSlot);
  }

  private Optional<Bytes32> getShufflingDependentRoot(
      final ForkChoiceNode node, final UInt64 epoch, final ForkChoiceStrategy forkChoiceStrategy) {
    final Optional<UInt64> maybeDependentSlot = getShufflingDependentSlot(epoch);
    if (maybeDependentSlot.isEmpty()) {
      return Optional.of(Bytes32.ZERO);
    }
    return forkChoiceStrategy
        .getAncestorNode(node, maybeDependentSlot.get())
        .map(ForkChoiceNode::blockRoot);
  }

  private Optional<UInt64> getShufflingDependentSlot(final UInt64 epoch) {
    return ShufflingDependentRootUtil.getShufflingDependentSlotForEpoch(spec, epoch);
  }

  private Optional<List<BlobSidecar>> extractBlobSidecarsFromValidationResults(
      final DataAndValidationResult<?> dataAndValidationResult, final SignedBeaconBlock block) {
    if (dataAndValidationResult.isNotRequired()) {
      // Outside availability window or pre-Deneb
      return Optional.empty();
    } else if (dataAndValidationResult.isValid()) {
      return dataAndValidationResult.getDataAsBlobSidecars();
    }
    throw new IllegalStateException(
        String.format(
            "Unexpected attempt to store invalid sidecars (%s) for block: %s",
            dataAndValidationResult.data().size(), block.toLogString()));
  }

  /**
   * In order to keep track of DataAvailability Window, we need to compute the earliest slot we can
   * consider data available for the given block. It needs to take in account possible empty slots
   * so the actual slot should be parent block slot + 1. Moreover, we need to manage the case in
   * which the calculated slot is before Deneb activation, so it should never be before the first
   * deneb slot.
   *
   * @param store requires for data availability window calculation
   * @param dataAndValidationResult If it's not required or invalid, we could skip calculation
   * @param block Beacon block
   * @return the slot we could mark as earliestBlobSidecarsSlot if any, otherwise Optional.empty()
   */
  private Optional<UInt64> computeEarliestBlobSidecarsSlot(
      final ReadOnlyStore store,
      final DataAndValidationResult<?> dataAndValidationResult,
      final BeaconBlock block) {
    if (!dataAndValidationResult.isValid()) {
      return Optional.empty();
    }
    final UInt64 earliestAffectedSlot =
        recentChainData
            .getSlotForBlockRoot(block.getParentRoot())
            .map(UInt64::increment)
            .orElse(block.getSlot());

    final Optional<UInt64> maybeEarliestAvailabilityWindowSlotBeforeBlock =
        spec.atSlot(block.getSlot())
            .getForkChoiceUtil()
            .getEarliestAvailabilityWindowSlotBeforeBlock(spec, store, block.getSlot());

    return maybeEarliestAvailabilityWindowSlotBeforeBlock.map(
        earliestAvailabilityWindowSlotBeforeBlock ->
            earliestAvailabilityWindowSlotBeforeBlock.max(earliestAffectedSlot));
  }

  private void onForkChoiceUpdatedPayloadResult(
      final ForkChoiceState forkChoiceState, final PayloadStatus payloadResult) {
    final ForkChoiceNode node = forkChoiceState.headBlock();
    final SafeFuture<PayloadValidationResult> transitionValidatedStatus;
    if (payloadResult.hasValidStatus()) {
      transitionValidatedStatus =
          transitionBlockValidator.verifyAncestorTransitionBlock(node.blockRoot());
    } else {
      transitionValidatedStatus =
          SafeFuture.completedFuture(new PayloadValidationResult(payloadResult));
    }
    transitionValidatedStatus.finishAsync(
        result -> {
          final PayloadStatus resultStatus = result.getStatus();
          final Optional<Bytes32> maybeInvalidTransitionBlockRoot =
              result.getInvalidTransitionBlockRoot();
          final Bytes32 invalidBlockRoot = maybeInvalidTransitionBlockRoot.orElse(node.blockRoot());

          if (resultStatus.hasValidStatus()) {
            // A valid forkchoiceUpdated response validates the exact node sent to the EL. In
            // Gloas, EMPTY and FULL nodes can share a block root, so keep node identity instead of
            // collapsing to block root.
            getForkChoiceStrategy()
                .onForkChoiceUpdatedResult(
                    new SlotAndForkChoiceNode(forkChoiceState.headBlockSlot(), node),
                    resultStatus,
                    false);
          } else {
            // invalidTransitionBlockRoot is only populated when merge-transition validation found a
            // specific Bellatrix transition block to invalidate. Otherwise the EL verdict applies
            // to the exact fork-choice node we sent in forkchoiceUpdated.
            maybeInvalidTransitionBlockRoot.ifPresentOrElse(
                invalidTransitionBlockRoot ->
                    getForkChoiceStrategy()
                        .onExecutionPayloadResult(invalidTransitionBlockRoot, resultStatus, true),
                () ->
                    getForkChoiceStrategy()
                        .onForkChoiceUpdatedResult(
                            new SlotAndForkChoiceNode(forkChoiceState.headBlockSlot(), node),
                            resultStatus,
                            true));
          }

          if (resultStatus.hasInvalidStatus()) {
            LOG.warn("Will run fork choice because head block {} was invalid", invalidBlockRoot);
            processHead().finish(error -> LOG.error("Fork choice updating head failed", error));
          }
        },
        error -> {
          // Pass FatalServiceFailureException up to the uncaught exception handler.
          // This will cause Teku to exit because the error is unrecoverable.
          // We specifically do this here because a FatalServiceFailureException will be thrown if
          // a justified or finalized block is found to be invalid.
          if (ExceptionUtil.hasCause(error, FatalServiceFailureException.class)) {
            Thread.currentThread()
                .getUncaughtExceptionHandler()
                .uncaughtException(Thread.currentThread(), error);
          } else {
            LOG.error("Failed to apply payload result for node {}", node, error);
          }
        },
        forkChoiceExecutor);
  }

  private void updateForkChoiceForImportedBlock(
      final SignedBeaconBlock block,
      final boolean shouldUpdateProposerBoostRoot,
      final BlockImportResult result,
      final ForkChoiceStrategy forkChoiceStrategy) {

    final ChainHead currentHead = recentChainData.getChainHead().orElseThrow();

    final SlotAndForkChoiceNode bestHeadBlock = findNewChainHead(forkChoiceStrategy);
    if (!currentHead.isSameHeadAs(bestHeadBlock)) {
      recentChainData.updateHead(bestHeadBlock.node(), bestHeadBlock.slot());
    }

    if (bestHeadBlock.node().blockRoot().equals(block.getRoot())) {
      result.markAsCanonical();
    }

    if (!result.isBlockOnCanonicalChain() && shouldUpdateProposerBoostRoot) {
      // This is likely a reorging block that requires a full processHead to update the head.
      // Running processHead here will ensure:
      //
      // - node producing a reorging block will attest and produce sync committee for the reorging
      // block
      // - node just importing (not producing it) a reorging block will produce sync committee for
      // the new head
      //
      // It wouldn't be enough to trigger processHead at attestationDue because it will only
      // cover attestation generation and not sync committee message, since it is generated
      // VC side and requires head event to be sent before attestationDue.
      processHead().finish(error -> LOG.error("Fork choice updating head failed", error));
    }
  }

  private void updateForkChoiceForImportedExecutionPayload(
      final ForkChoiceStrategy forkChoiceStrategy) {
    final ChainHead currentHead = recentChainData.getChainHead().orElseThrow();
    final SlotAndForkChoiceNode bestHeadBlock = findNewChainHead(forkChoiceStrategy);
    if (!currentHead.isSameHeadAs(bestHeadBlock)) {
      recentChainData.updateHead(bestHeadBlock.node(), bestHeadBlock.slot());
    }
  }

  private SlotAndForkChoiceNode findNewChainHead(final ForkChoiceStrategy forkChoiceStrategy) {
    // use fork choice to find the new chain head as if this block is on time the proposer weighting
    // may cause us to reorg.
    final Checkpoint justifiedCheckpoint = recentChainData.getJustifiedCheckpoint().orElseThrow();
    final Checkpoint finalizedCheckpoint = recentChainData.getFinalizedCheckpoint().orElseThrow();
    return forkChoiceStrategy.findHead(
        recentChainData.getCurrentEpoch().orElseThrow(), justifiedCheckpoint, finalizedCheckpoint);
  }

  private void reportInvalidBlock(final SignedBeaconBlock block, final BlockImportResult result) {
    if (result.getFailureReason() == FailureReason.BLOCK_IS_FROM_FUTURE
        || result.getFailureReason() == FailureReason.UNKNOWN_PARENT_EXECUTION_PAYLOAD) {
      return;
    }
    debugDataDumper.saveInvalidBlock(
        block, result.getFailureReason().name(), result.getFailureCause());
    P2P_LOG.onInvalidBlock(
        block.getSlot(),
        block.getRoot(),
        block.sszSerialize(),
        result.getFailureReason().name(),
        result.getFailureCause());
  }

  private void reportInvalidExecutionPayload(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ExecutionPayloadImportResult result) {
    debugDataDumper.saveInvalidExecutionPayload(
        signedEnvelope, result.getFailureReason().name(), result.getFailureCause());
    P2P_LOG.onInvalidExecutionPayload(
        signedEnvelope.getSlot(),
        signedEnvelope.getMessage().getBuilderIndex(),
        signedEnvelope.getBeaconBlockRoot(),
        signedEnvelope.sszSerialize(),
        result.getFailureReason().name(),
        result.getFailureCause());
  }

  /**
   * Sends the slot-start fcU on the fork-choice thread after {@code on_fast_confirmation} has run,
   * so {@code safe_block_hash} reflects this slot's confirmed root (see {@link
   * #processHeadWithoutForkChoiceUpdate}).
   */
  private SafeFuture<Void> notifyForkChoiceUpdatedForFastConfirmation() {
    return onForkChoiceThread(
        () ->
            notifyForkChoiceUpdatedAndOptimisticSyncingChanged(Optional.empty(), Optional.empty()));
  }

  private void notifyForkChoiceUpdatedAndOptimisticSyncingChanged(
      final Optional<UInt64> proposingSlot, final Optional<ChainHead> proposingOnHead) {
    checkState(
        proposingSlot.isPresent() == proposingOnHead.isPresent(),
        "proposing slot and proposingOnHead must be consistent");

    final ForkChoiceState forkChoiceState =
        forkChoiceStateProvider.getForkChoiceStateSync(proposingOnHead);

    forkChoiceNotifier.onForkChoiceUpdated(forkChoiceState, proposingSlot);
    getProposerHeadSelectedCounter.labels("fork_choice").inc();

    if (optimisticSyncing
        .map(oldValue -> !oldValue.equals(forkChoiceState.isHeadOptimistic()))
        .orElse(true)) {
      optimisticSyncing = Optional.of(forkChoiceState.isHeadOptimistic());
      optimisticSyncSubscribers.deliver(
          OptimisticHeadSubscriber::onOptimisticHeadChanged, forkChoiceState.isHeadOptimistic());
    }
  }

  private void applyVotesFromBlock(
      final ForkChoiceStrategy forkChoiceStrategy,
      final UInt64 currentEpoch,
      final CapturingIndexedAttestationCache indexedAttestationProvider,
      final VoteUpdater voteUpdater) {
    indexedAttestationProvider.getIndexedAttestations().stream()
        .filter(
            attestation -> validateBlockAttestation(forkChoiceStrategy, currentEpoch, attestation))
        .forEach(
            attestation -> applyIndexedAttestation(forkChoiceStrategy, voteUpdater, attestation));
  }

  private boolean validateBlockAttestation(
      final ForkChoiceStrategy forkChoiceStrategy,
      final UInt64 currentEpoch,
      final IndexedAttestationLight attestation) {
    return spec.atSlot(attestation.data().getSlot())
        .getForkChoiceUtil()
        .validateOnAttestation(forkChoiceStrategy, currentEpoch, attestation.data())
        .isSuccessful();
  }

  private SafeFuture<Void> applyDeferredAttestations(
      final Collection<DeferredVotes> deferredVoteUpdates) {
    return onForkChoiceThread(() -> applyDeferredAttestationsToForkChoice(deferredVoteUpdates));
  }

  private void applyAttesterSlashingsFromBlock(
      final SignedBeaconBlock signedBeaconBlock, final VoteUpdater voteUpdater) {
    signedBeaconBlock
        .getMessage()
        .getBody()
        .getAttesterSlashings()
        .forEach(attesterSlashing -> storeEquivocatingIndices(attesterSlashing, voteUpdater));
  }

  private void applyPayloadAttestationsFromBlock(
      final SignedBeaconBlock signedBeaconBlock, final BeaconState postState) {
    signedBeaconBlock
        .getMessage()
        .getBody()
        .getOptionalPayloadAttestations()
        .ifPresent(
            payloadAttestations ->
                payloadAttestations.forEach(
                    payloadAttestation ->
                        applyPayloadAttestationFromBlock(postState, payloadAttestation)));
  }

  private void applyPayloadAttestationFromBlock(
      final BeaconState postState, final PayloadAttestation payloadAttestation) {
    if (recentChainData
        .getSlotForBlockRoot(payloadAttestation.getData().getBeaconBlockRoot())
        .filter(payloadAttestation.getData().getSlot()::equals)
        .isEmpty()) {
      return;
    }
    getPayloadAttestationMessagesFromBlock(postState, payloadAttestation)
        .forEach(
            validatableMessage -> {
              validatableMessage.calculatePayloadTimelinessCommitteePositions(spec, postState);
              onPayloadAttestationMessage(
                  validatableMessage, InternalValidationResult.ACCEPT, false);
            });
  }

  @VisibleForTesting
  List<ValidatablePayloadAttestationMessage> getPayloadAttestationMessagesFromBlock(
      final BeaconState postState, final PayloadAttestation payloadAttestation) {
    final UInt64 slot = payloadAttestation.getData().getSlot();
    final IntList payloadTimelinessCommittee = spec.getPtc(postState, slot);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
    return payloadAttestation
        .getAggregationBits()
        .streamAllSetBits()
        .mapToObj(
            ptcPosition -> {
              final PayloadAttestationMessage message =
                  schemaDefinitions
                      .getPayloadAttestationMessageSchema()
                      .create(
                          UInt64.valueOf(payloadTimelinessCommittee.getInt(ptcPosition)),
                          payloadAttestation.getData(),
                          BLSSignature.empty());
              return ValidatablePayloadAttestationMessage.fromBlock(message);
            })
        .toList();
  }

  private void storeEquivocatingIndices(
      final AttesterSlashing attesterSlashing, final VoteUpdater transaction) {
    attesterSlashing
        .getIntersectingValidatorIndices()
        .forEach(
            validatorIndex -> {
              final VoteTracker voteTracker = transaction.getVote(validatorIndex);
              if (!voteTracker.isEquivocating()) {
                transaction.putVote(validatorIndex, voteTracker.createNextEquivocating());
              }
            });
  }

  public UInt64 getLastProcessHeadSlot() {
    return lastProcessHeadSlot.get();
  }

  @VisibleForTesting
  boolean isFastConfirmationEnabled() {
    return fastConfirmationTracker.isEnabled();
  }

  @VisibleForTesting
  Optional<FastConfirmationStore> getFastConfirmationStore() {
    return fastConfirmationTracker.getFastConfirmationStore();
  }

  SafeFuture<ChainHead> prepareForBlockProduction(
      final UInt64 slot, final BlockProductionPerformance blockProductionPerformance) {
    final UInt64 currentTime = timeProvider.getTimeInMillis();
    final UInt64 currentSlot =
        spec.getCurrentSlotFromTimeMillis(currentTime, recentChainData.getGenesisTimeMillis());
    if (slot.isLessThan(recentChainData.getCurrentSlot().orElseThrow())
        || slot.isLessThan(currentSlot)) {
      return SafeFuture.failedFuture(
          new IllegalArgumentException("Cannot prepare block production for past slot " + slot));
    }
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis());
    // We haven't yet transitioned into this slot but will do very soon, so make it happen now
    if (!currentTime
        .plus(BLOCK_CREATION_TOLERANCE_MS)
        .isGreaterThanOrEqualTo(slotStartTimeMillis)) {
      // Creating a block too far before the slot start, don't run fork choice at all.
      LOG.warn(
          "Block creation requested more than {}ms before the start of slot {}",
          BLOCK_CREATION_TOLERANCE_MS,
          slot);
      return SafeFuture.completedFuture(recentChainData.getChainHead().orElseThrow());
    }

    return SafeFuture.allOf(
            tickProcessor
                .onTick(slotStartTimeMillis)
                .thenPeek(__ -> blockProductionPerformance.prepareOnTick()),
            applyDeferredAttestations(slot)
                .thenPeek(__ -> blockProductionPerformance.prepareApplyDeferredAttestations()))
        // Block production sends its own fcU (after the proposer-head override), so suppress it
        // here; a chain head is required for block production.
        .thenCompose(__ -> processHead(Optional.of(slot), ForkChoiceUpdatedMode.NEVER))
        .thenApply(
            maybeHead ->
                maybeHead.orElseThrow(
                    () -> new IllegalStateException("Missing chain head for block production")))
        .thenPeek(canonicalHead -> updateFastConfirmationForProposalSlot(slot, canonicalHead))
        .thenCompose(
            canonicalHead ->
                applyProposerHeadOverrideAndNotify(canonicalHead, slot, blockProductionPerformance))
        .thenPeek(__ -> blockProductionPerformance.prepareProcessHead());
  }

  /**
   * Block production advances the store into the proposal slot itself (via {@code
   * tickProcessor.onTick} above), so {@link #onTick} sees no slot boundary and does not run the
   * fast confirmation update for that slot. Run it here so {@code on_fast_confirmation} and the
   * once-per-slot rotation are not skipped on proposal slots (which would leave {@code
   * FastConfirmationStore} stale for later slots).
   *
   * <p>Invoked on the fork-choice event thread — where {@link #onTick} also drives {@code onSlot} —
   * so the tracker's per-slot chain stays single-threaded, and fire-and-forget so it never gates
   * block production. Uses the pre-override canonical head ({@code get_head} at slot start). The
   * tracker dedups if {@code onTick} already ran this slot, and the proposer fcU below already
   * carries the confirmed root, so no extra fcU is sent here.
   */
  private void updateFastConfirmationForProposalSlot(
      final UInt64 slot, final ChainHead canonicalHead) {
    if (!fastConfirmationTracker.isEnabled() || !forkChoiceFastConfirmation.isRunning()) {
      return;
    }
    onForkChoiceThread(
            () ->
                fastConfirmationTracker
                    .onSlot(slot, canonicalHead.getRoot())
                    .finish(error -> logFastConfirmationProposalSlotFailure(slot, error)))
        .finish(error -> logFastConfirmationProposalSlotFailure(slot, error));
  }

  private void logFastConfirmationProposalSlotFailure(final UInt64 slot, final Throwable error) {
    if (forkChoiceFastConfirmation.isRunning()) {
      LOG.error("Fast confirmation update for proposal slot {} failed", slot, error);
    } else {
      LOG.debug(
          "Fast confirmation update for proposal slot {} abandoned during shutdown", slot, error);
    }
  }

  /**
   * The fast confirmation pipeline driven by {@link #onTick}. Its lifecycle is owned by the beacon
   * chain controller, which must stop it before stopping the fork-choice event thread.
   */
  public ForkChoiceFastConfirmation getFastConfirmationService() {
    return forkChoiceFastConfirmation;
  }

  /**
   * If late-block-reorg is enabled and {@code get_proposer_head} flips the proposer to the parent
   * of the canonical head, materialize a {@link ChainHead} for the parent (with the parent's
   * FULL/EMPTY payload variant) and trigger the late-block reorg preparation handler. The
   * proposer-head fcU notification fires from the same event-thread tick (notify requires the
   * fork-choice event thread). Returned future completes after the preparation handler completes,
   * mirroring the previous behavior of {@code CombinedChainDataClient.getStateForBlockProduction}
   * which awaited preparation before returning the state.
   */
  private SafeFuture<ChainHead> applyProposerHeadOverrideAndNotify(
      final ChainHead canonicalHead,
      final UInt64 slot,
      final BlockProductionPerformance performance) {
    return forkChoiceExecutor.executeFuture(
        () -> {
          final Optional<ChainHead> overriddenHead =
              resolveProposerHeadOverride(canonicalHead, slot);
          final ChainHead forkChoiceProposerHead = overriddenHead.orElse(canonicalHead);
          final SafeFuture<Void> preparation;
          if (overriddenHead.isPresent()) {
            // Run preparation in parallel; await it before returning so block-body construction
            // sees the updated operation pools.
            preparation =
                lateBlockReorgPreparationHandler
                    .onLateBlockReorgPreparation(
                        forkChoiceProposerHead.getSlot(), canonicalHead.getRoot())
                    .thenPeek(__ -> performance.lateBlockReorgPreparationCompleted());
          } else {
            preparation = SafeFuture.COMPLETE;
          }
          // Always notify, even when proposerHead is unchanged. The proposing slot turns this into
          // the block-production fcU that pins payload attributes and asks the EL to start
          // building.
          notifyForkChoiceUpdatedAndOptimisticSyncingChanged(
              Optional.of(slot), Optional.of(forkChoiceProposerHead));
          return preparation.thenApply(__ -> forkChoiceProposerHead);
        });
  }

  /**
   * Returns the proposer-head {@link ChainHead} when {@code get_proposer_head} flips the proposer
   * to the parent of the canonical head, or {@link Optional#empty()} when no override is needed.
   */
  private Optional<ChainHead> resolveProposerHeadOverride(
      final ChainHead canonicalHead, final UInt64 slot) {
    forkChoiceExecutor.checkOnEventThread();
    if (!forkChoiceLateBlockReorgEnabled) {
      return Optional.empty();
    }
    final Bytes32 canonicalRoot = canonicalHead.getRoot();
    final ForkChoiceNode proposerHead =
        recentChainData.getProposerHead(
            canonicalHead.getForkChoiceNode(), slot, timeProvider.getTimeInMillis());
    if (proposerHead.equals(canonicalHead.getForkChoiceNode())) {
      return Optional.empty();
    }

    LOG.debug(
        "prepareForBlockProduction overriding head {} with proposer head {} for slot {}",
        canonicalRoot,
        proposerHead,
        slot);

    final ForkChoiceStrategy strategy = getForkChoiceStrategy();
    final UpdatableStore store = recentChainData.getStore();
    final Optional<ProtoNodeData> parentBlockData = strategy.getNodeData(proposerHead);

    if (parentBlockData.isEmpty()) {
      LOG.warn(
          "Unable to resolve proposer head {} in fork choice; sticking with canonical head {}",
          proposerHead,
          canonicalRoot);
      return Optional.empty();
    }

    final SafeFuture<StateAndBlockSummary> parentStateAndBlock =
        store
            .retrieveStateAndBlockSummary(proposerHead.blockRoot())
            .thenApply(
                maybe ->
                    maybe.orElseThrow(
                        () ->
                            new IllegalStateException(
                                String.format(
                                    "Unable to load proposer head state for %s while preparing block production at slot %s",
                                    proposerHead, slot))));

    return Optional.of(ChainHead.create(parentBlockData.get(), parentStateAndBlock));
  }

  private SafeFuture<Void> applyDeferredAttestations(final UInt64 slot) {
    final Collection<DeferredVotes> deferredVoteUpdates = deferredAttestations.prune(slot);
    if (deferredVoteUpdates.isEmpty()) {
      return SafeFuture.COMPLETE;
    }
    return applyDeferredAttestations(deferredVoteUpdates);
  }

  private boolean applyIndexedAttestation(
      final ForkChoiceStrategy forkChoiceStrategy,
      final VoteUpdater voteUpdater,
      final IndexedAttestationLight attestation) {
    if (isFullPayloadVoteMissingTarget(
        forkChoiceStrategy,
        attestation.data().getBeaconBlockRoot(),
        getFullPayloadVoteHint(attestation.data()))) {
      return false;
    }
    forkChoiceStrategy.onAttestation(voteUpdater, attestation);
    return true;
  }

  private void applyDeferredAttestationsToForkChoice(
      final Collection<DeferredVotes> deferredVoteUpdates) {
    final VoteUpdater transaction = recentChainData.startVoteUpdate();
    final ForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();
    deferredVoteUpdates.forEach(
        update -> {
          final VoteUpdates votesReadyToApply = new VoteUpdates(update.getSlot());
          update.forEachDeferredVote(
              (blockRoot, validatorIndex, fullPayloadHint) -> {
                if (isFullPayloadVoteMissingTarget(
                    forkChoiceStrategy, blockRoot, fullPayloadHint)) {
                  return;
                }
                votesReadyToApply.addVote(blockRoot, validatorIndex, fullPayloadHint);
              });
          if (!votesReadyToApply.isEmpty()) {
            forkChoiceStrategy.applyDeferredAttestations(transaction, votesReadyToApply);
          }
        });
    transaction.commit();
  }

  private boolean isFullPayloadVoteMissingTarget(
      final ForkChoiceStrategy forkChoiceStrategy,
      final Bytes32 blockRoot,
      final boolean fullPayloadHint) {
    return fullPayloadHint
        && forkChoiceStrategy.contains(blockRoot)
        && forkChoiceStrategy
            .getBlockData(blockRoot, ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL)
            .isEmpty();
  }

  private boolean getFullPayloadVoteHint(final AttestationData attestationData) {
    return spec.atSlot(attestationData.getSlot())
        .getForkChoiceUtil()
        .getFullPayloadVoteHint(attestationData.getIndex());
  }

  private ForkChoiceStrategy getForkChoiceStrategy() {
    forkChoiceExecutor.checkOnEventThread();
    return recentChainData
        .getUpdatableForkChoiceStrategy()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Attempting to perform fork choice operations before store has been initialized"));
  }

  private IndexedAttestationLight getIndexedAttestation(final ValidatableAttestation attestation) {
    return attestation
        .getIndexedAttestation()
        .orElseThrow(
            () ->
                new UnsupportedOperationException(
                    "ValidatableAttestation does not have an IndexedAttestation."));
  }

  private SafeFuture<Void> onForkChoiceThread(final ExceptionThrowingRunnable task) {
    return onForkChoiceThread(
        () -> {
          task.run();
          return null;
        });
  }

  private <T> SafeFuture<T> onForkChoiceThread(final ExceptionThrowingSupplier<T> task) {
    return forkChoiceExecutor.execute(task);
  }

  private Optional<Boolean> getOptimisticSyncing() {
    return optimisticSyncing;
  }

  public interface OptimisticHeadSubscriber {
    void onOptimisticHeadChanged(boolean isHeadOptimistic);
  }

  /** Whether {@link #processHead} sends the fcU (and optimistic syncing change) itself. */
  private enum ForkChoiceUpdatedMode {
    ALWAYS,
    /**
     * Only when the chain head differs from the one before the update. Checkpoint-only changes are
     * left to the next fcU.
     */
    IF_HEAD_CHANGED,
    /** The caller sends the fcU itself. */
    NEVER;

    boolean shouldSend(final Optional<ChainHead> previousHead, final Optional<ChainHead> newHead) {
      return switch (this) {
        case ALWAYS -> true;
        case IF_HEAD_CHANGED -> !previousHead.equals(newHead);
        case NEVER -> false;
      };
    }
  }
}
