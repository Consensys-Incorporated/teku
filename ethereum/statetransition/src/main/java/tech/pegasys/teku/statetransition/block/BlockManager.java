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

package tech.pegasys.teku.statetransition.block;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.impl.BlsException;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.logging.EventLogger;
import tech.pegasys.teku.infrastructure.ssz.InvalidValueSchemaException;
import tech.pegasys.teku.infrastructure.ssz.sos.SszDeserializeException;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.service.serviceutils.Service;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadSummary;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult.FailureReason;
import tech.pegasys.teku.statetransition.blobs.BlockEventsListener;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadEventsListener;
import tech.pegasys.teku.statetransition.execution.ReceivedExecutionPayloadEventsChannel;
import tech.pegasys.teku.statetransition.util.PendingBlockPool;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.BlockValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;

public class BlockManager extends Service
    implements SlotEventsChannel,
        BlockImportChannel,
        ReceivedBlockEventsChannel,
        ReceivedExecutionPayloadEventsChannel {
  private static final Logger LOG = LogManager.getLogger();

  /**
   * An internal error is, by default, not a proof that a block is invalid: it is most likely caused
   * by a local failure (resource exhaustion, a transient infrastructure issue or a bug). Marking
   * the block as invalid in those cases makes us reject the canonical chain, along with all its
   * descendants, until the entry is evicted from the invalid blocks cache.
   *
   * <p>So only errors which can exclusively be attributed to the content of the block itself are
   * considered as a proof of invalidity.
   */
  private static final List<Class<? extends Throwable>> INVALID_BLOCK_INTERNAL_ERRORS =
      List.of(
          // the state transition rejected the block
          StateTransitionException.class,
          BlockProcessingException.class,
          // the block contains malformed SSZ data or makes the post state violate its schema
          SszDeserializeException.class,
          InvalidValueSchemaException.class,
          // the block contains a malformed BLS public key or signature
          BlsException.class,
          // a value in the block caused an overflow or underflow while processing it
          ArithmeticException.class);

  private final RecentChainData recentChainData;
  private final BlockImporter blockImporter;
  private final BlockEventsListener blockEventsListener;
  private final Supplier<ExecutionPayloadEventsListener> executionPayloadEventsListenerSupplier;
  private final PendingBlockPool pendingBlockPool;
  private final BlockValidator blockValidator;
  private final TimeProvider timeProvider;
  private final EventLogger eventLogger;

  private final FutureBlockTracker futureBlockTracker;
  // in the invalidBlockRoots map we are going to store blocks whose import result is invalid
  // and will not require any further retry. Descendants of these blocks will be considered invalid
  // as well.
  private final Map<Bytes32, BlockImportResult> invalidBlockRoots;
  private final Subscribers<FailedPayloadExecutionSubscriber> failedPayloadExecutionSubscribers =
      Subscribers.create(true);
  private final Subscribers<PreImportBlockListener> preImportBlockSubscribers =
      Subscribers.create(true);
  private final Subscribers<RequiredParentExecutionPayloadSubscriber>
      requiredParentExecutionPayloadSubscribers = Subscribers.create(true);

  private final Optional<BlockImportMetrics> blockImportMetrics;

  public BlockManager(
      final RecentChainData recentChainData,
      final BlockImporter blockImporter,
      final BlockEventsListener blockEventsListener,
      final Supplier<ExecutionPayloadEventsListener> executionPayloadEventsListenerSupplier,
      final PendingBlockPool pendingBlockPool,
      final FutureBlockPool futureBlocks,
      final Map<Bytes32, BlockImportResult> invalidBlockRoots,
      final BlockValidator blockValidator,
      final TimeProvider timeProvider,
      final EventLogger eventLogger,
      final Optional<BlockImportMetrics> blockImportMetrics) {
    this.recentChainData = recentChainData;
    this.blockImporter = blockImporter;
    this.blockEventsListener = blockEventsListener;
    this.executionPayloadEventsListenerSupplier = executionPayloadEventsListenerSupplier;
    this.pendingBlockPool = pendingBlockPool;
    this.futureBlockTracker = new FutureBlockTracker(futureBlocks);
    this.invalidBlockRoots = invalidBlockRoots;
    this.blockValidator = blockValidator;
    this.timeProvider = timeProvider;
    this.eventLogger = eventLogger;
    this.blockImportMetrics = blockImportMetrics;
  }

  @Override
  public SafeFuture<?> doStart() {
    return SafeFuture.COMPLETE;
  }

  @Override
  protected SafeFuture<?> doStop() {
    return SafeFuture.COMPLETE;
  }

  @Override
  public SafeFuture<BlockImportAndBroadcastValidationResults> importBlock(
      final SignedBeaconBlock block,
      final BroadcastValidationLevel broadcastValidationLevel,
      final Optional<RemoteOrigin> origin) {
    LOG.trace("Preparing to import block: {}", block::toLogString);

    final BlockBroadcastValidator blockBroadcastValidator =
        blockValidator.initiateBroadcastValidation(block, broadcastValidationLevel);

    final SafeFuture<BlockImportResult> importResult =
        doImportBlock(block, Optional.empty(), blockBroadcastValidator, origin, false, false);

    // we want to intercept any early import exceptions happening before the consensus validation is
    // completed
    blockBroadcastValidator.attachToBlockImport(importResult);

    return SafeFuture.completedFuture(
        new BlockImportAndBroadcastValidationResults(
            importResult, blockBroadcastValidator.getResult()));
  }

  /**
   * Validates and imports a block received from gossip. Its root has not been computed yet, which
   * takes a long time for a block with many small transactions, so the checks that ignore a block
   * without its root run before anything else.
   */
  public SafeFuture<InternalValidationResult> validateAndImportBlock(
      final SignedBeaconBlock block, final Optional<UInt64> arrivalTimestamp) {
    return validateGossipBeforeComputingBlockRoot(block)
        .thenCompose(
            maybeIgnoreResult ->
                maybeIgnoreResult
                    .map(SafeFuture::completedFuture)
                    .orElseGet(() -> validateGossipAndImportBlock(block, arrivalTimestamp)));
  }

  private SafeFuture<Optional<InternalValidationResult>> validateGossipBeforeComputingBlockRoot(
      final SignedBeaconBlock block) {
    if (invalidBlockRoots.containsKey(block.getParentRoot())) {
      // rejected as the descendant of an invalid block, whatever else is wrong with it
      return SafeFuture.completedFuture(Optional.empty());
    }
    return blockValidator.validateGossipBeforeComputingBlockRoot(block);
  }

  private SafeFuture<InternalValidationResult> validateGossipAndImportBlock(
      final SignedBeaconBlock block, final Optional<UInt64> arrivalTimestamp) {

    final Optional<BlockImportPerformance> blockImportPerformance;

    if (blockImportMetrics.isPresent()) {
      final BlockImportPerformance performance =
          new BlockImportPerformance(timeProvider, blockImportMetrics.get());
      performance.arrival(recentChainData, block.getSlot(), arrivalTimestamp);
      performance.gossipValidation();
      blockImportPerformance = Optional.of(performance);
    } else {
      blockImportPerformance = Optional.empty();
    }

    /*
     * [REJECT] The block's parent (defined by block.parent_root) passes validation.
     */
    return propagateInvalidity(block, false)
        .thenCompose(
            maybeInvalidBlockResult -> {
              if (maybeInvalidBlockResult.isPresent()) {
                return SafeFuture.completedFuture(
                    InternalValidationResult.reject(
                        "Block (or its parent) previously marked as invalid"));
              }
              return validateGossipAndImportBlockNotKnownAsInvalid(block, blockImportPerformance);
            });
  }

  @SuppressWarnings("FutureReturnValueIgnored")
  private SafeFuture<InternalValidationResult> validateGossipAndImportBlockNotKnownAsInvalid(
      final SignedBeaconBlock block,
      final Optional<BlockImportPerformance> blockImportPerformance) {
    final SafeFuture<InternalValidationResult> validationResult =
        blockValidator.validateGossip(block);
    validationResult.thenAccept(
        result -> {
          switch (result.code()) {
            case ACCEPT ->
                doImportBlock(
                        block,
                        blockImportPerformance,
                        BlockBroadcastValidator.NOOP,
                        Optional.of(RemoteOrigin.GOSSIP),
                        result.isSaveForFuture(),
                        true)
                    .finish(err -> LOG.error("Failed to process received block.", err));
            case SAVE_FOR_FUTURE ->
                doImportBlock(
                        block,
                        blockImportPerformance,
                        BlockBroadcastValidator.NOOP,
                        Optional.of(RemoteOrigin.GOSSIP),
                        result.isSaveForFuture(),
                        false)
                    .finish(err -> LOG.error("Failed to process received block.", err));

            // block failed gossip validation, let's drop it from the pool, so it won't be served
            // via RPC anymore. This should not be done on ignore result (i.e. duplicate blocks
            // could cause an unwanted drop), nor when only the signature is invalid: the block
            // root doesn't commit to the signature, so a badly signed copy of a valid block would
            // drop what is tracked for the valid block
            case REJECT -> {
              if (!result.isRejectInvalidSignature()) {
                blockEventsListener.removeAllForBlock(block.getSlotAndBlockRoot());
              }
            }
            case IGNORE -> {}
          }
        });
    return validationResult;
  }

  @Override
  public void onSlot(final UInt64 slot) {
    futureBlockTracker.prune(slot).forEach(this::processFutureBlock);
  }

  public void subscribeFailedPayloadExecution(final FailedPayloadExecutionSubscriber subscriber) {
    failedPayloadExecutionSubscribers.subscribe(subscriber);
  }

  public void subscribePreImportBlocks(final PreImportBlockListener subscriber) {
    preImportBlockSubscribers.subscribe(subscriber);
  }

  public void subscribeRequiredParentExecutionPayload(
      final RequiredParentExecutionPayloadSubscriber subscriber) {
    requiredParentExecutionPayloadSubscribers.subscribe(subscriber);
  }

  @Override
  public void onBlockValidated(final SignedBeaconBlock block) {
    // No-op
  }

  @Override
  public void onBlockImported(final SignedBeaconBlock block, final boolean executionOptimistic) {
    blockEventsListener.onBlockImported(block);
    pendingBlockPool.remove(block);
    // Check if any pending blocks can now be imported
    final List<SignedBeaconBlock> children =
        pendingBlockPool.removeBlocksWaitingForParent(block.getRoot());
    children.forEach((b) -> importBlockIgnoringResult(b, false));
  }

  @Override
  public void onExecutionPayloadValidated(final SignedExecutionPayloadEnvelope executionPayload) {
    // No-op until the payload has been imported into fork choice.
  }

  @Override
  public void onExecutionPayloadAvailable(final SignedExecutionPayloadEnvelope executionPayload) {
    // No-op until the payload has been imported into fork choice.
  }

  @Override
  public void onExecutionPayloadImported(
      final SignedExecutionPayloadEnvelope executionPayload, final boolean executionOptimistic) {
    executionPayloadEventsListenerSupplier
        .get()
        .onExecutionPayloadImported(executionPayload.getSlotAndBlockRoot());
    final ParentExecutionPayloadDependency parentExecutionPayloadDependency =
        new ParentExecutionPayloadDependency(
            executionPayload.getBeaconBlockRoot(),
            executionPayload.getMessage().getPayload().getBlockHash());
    final List<SignedBeaconBlock> blocksToRetry =
        removeBlocksPendingParentExecutionPayload(parentExecutionPayloadDependency);
    if (!blocksToRetry.isEmpty()) {
      LOG.debug(
          "Retrying {} blocks waiting for parent execution payload {} for parent block {}",
          blocksToRetry::size,
          parentExecutionPayloadDependency::parentExecutionBlockHash,
          parentExecutionPayloadDependency::parentBeaconBlockRoot);
    }
    blocksToRetry.forEach((b) -> importBlockIgnoringResult(b, false));
  }

  private void importBlockIgnoringResult(
      final SignedBeaconBlock block, final boolean isBlockProposerAndSignatureVerified) {
    // we don't care about origin here because flow calls this function for retries only
    doImportBlock(
            block,
            Optional.empty(),
            BlockBroadcastValidator.NOOP,
            Optional.empty(),
            false,
            isBlockProposerAndSignatureVerified)
        .finishStackTrace();
  }

  private void processFutureBlock(final QueuedFutureBlock futureBlock) {
    // Future-block retries need to handle the exact sequence below.
    //
    // 1. Gossip validation may accept a near-future block because of clock tolerance.
    // 2. Import can still return BLOCK_IS_FROM_FUTURE, so we queue it for later.
    // 3. When the slot arrives, retry gossip may return IGNORE_ALREADY_SEEN.
    // 4. In that case, retry the import without gossip validation so the block is not lost.
    // 5. Retry gossip may also return IGNORE_EQUIVOCATION_DETECTED.
    // 6. In that case, drop the block listeners and stop.
    if (futureBlock.needsGossipValidation()) {
      // the block's root is already computed, and the retry needs to know whether an ignored block
      // is the one already seen or an equivocation, which the checks without the root don't tell
      validateGossipAndImportBlock(futureBlock.block(), Optional.empty())
          .thenAccept(
              result -> {
                if (result.isIgnoreAlreadySeen()) {
                  importBlockIgnoringResult(futureBlock.block(), false);
                } else if (result.isIgnoreEquivocationDetected()) {
                  blockEventsListener.removeAllForBlock(futureBlock.block().getSlotAndBlockRoot());
                }
              })
          .finishError(LOG);
    } else {
      importBlockIgnoringResult(futureBlock.block(), false);
    }
  }

  private SafeFuture<BlockImportResult> doImportBlock(
      final SignedBeaconBlock block,
      final Optional<BlockImportPerformance> blockImportPerformance,
      final BlockBroadcastValidator blockBroadcastValidator,
      final Optional<RemoteOrigin> origin,
      final boolean needsGossipValidationOnRetry,
      final boolean isBlockProposerAndSignatureVerified) {
    return propagateInvalidity(block, isBlockProposerAndSignatureVerified)
        .thenCompose(
            maybeInvalidBlockResult ->
                maybeInvalidBlockResult
                    .map(SafeFuture::completedFuture)
                    .or(() -> handleKnownBlock(block))
                    .orElseGet(
                        () ->
                            validateProposerSignature(block, isBlockProposerAndSignatureVerified)
                                .thenCompose(
                                    signatureValidationResult -> {
                                      if (!signatureValidationResult.isAccept()) {
                                        return SafeFuture.completedFuture(
                                            dropBlockWithInvalidProposerSignature(
                                                block, signatureValidationResult));
                                      }
                                      return handleBlockImport(
                                          block,
                                          blockImportPerformance,
                                          blockBroadcastValidator,
                                          origin,
                                          needsGossipValidationOnRetry,
                                          isBlockProposerAndSignatureVerified);
                                    })
                                .thenPeek(
                                    result ->
                                        lateBlockImportCheck(
                                            blockImportPerformance, block, result))));
  }

  /**
   * Blocks that didn't pass gossip validation, such as blocks fetched over RPC, published through
   * the API or retried from a pool, get their proposer signature checked before anything else sees
   * them. The block root doesn't commit to the proposer signature, so a badly signed copy must not
   * reach the block event listeners or the state transition, where a failure would mark the root,
   * and with it every copy of the block, as invalid.
   */
  private SafeFuture<InternalValidationResult> validateProposerSignature(
      final SignedBeaconBlock block, final boolean isBlockProposerAndSignatureVerified) {
    if (isBlockProposerAndSignatureVerified) {
      return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
    }
    return blockValidator.validateProposerSignature(block);
  }

  /**
   * If the signature is invalid or cannot be verified from local state, drop this delivery without
   * marking the block root invalid. It can't be verified only if we don't know the proposer, which
   * for a valid block means our head is over 4 epochs behind and range sync imports it instead.
   */
  private BlockImportResult dropBlockWithInvalidProposerSignature(
      final SignedBeaconBlock block, final InternalValidationResult signatureValidationResult) {
    final String failureReason =
        signatureValidationResult.getDescription().orElse("Block signature is invalid");
    LOG.debug("Unable to import block {}: {}", block.toLogString(), failureReason);
    return BlockImportResult.failedStateTransition(new StateTransitionException(failureReason));
  }

  /**
   * Returns the failure of a block that is marked as invalid or that descends from one, or empty
   * for any other block.
   *
   * <p>A descendant of an invalid block is invalid whoever signed it, but it is only marked as
   * invalid itself once its proposer signature is verified. {@link #invalidBlockRoots} is bounded,
   * and otherwise anyone could fill it with made-up descendants until the blocks that were found
   * invalid are evicted from it. A validator still can, with descendants it signs: whether it is
   * the expected proposer can't be checked, because an invalid block has no state to check it with.
   */
  private SafeFuture<Optional<BlockImportResult>> propagateInvalidity(
      final SignedBeaconBlock block, final boolean isBlockProposerAndSignatureVerified) {
    final BlockImportResult invalidBlockResult = invalidBlockRoots.get(block.getRoot());
    if (invalidBlockResult != null) {
      dropInvalidBlock(block, invalidBlockResult);
      return SafeFuture.completedFuture(Optional.of(invalidBlockResult));
    }
    if (!invalidBlockRoots.containsKey(block.getParentRoot())) {
      return SafeFuture.completedFuture(Optional.empty());
    }
    return validateProposerSignature(block, isBlockProposerAndSignatureVerified)
        .thenApply(
            signatureValidationResult -> {
              if (signatureValidationResult.isAccept()) {
                dropInvalidBlock(block, BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
              }
              return Optional.of(BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
            });
  }

  private Optional<SafeFuture<BlockImportResult>> handleKnownBlock(final SignedBeaconBlock block) {
    if (pendingBlockPool.contains(block) || futureBlockTracker.contains(block)) {
      // Pending and future blocks can't have been executed yet so must be marked optimistic
      return Optional.of(SafeFuture.completedFuture(BlockImportResult.knownBlock(block, true)));
    }
    return recentChainData
        .isBlockOptimistic(block.getRoot())
        .map(
            isOptimistic ->
                SafeFuture.completedFuture(BlockImportResult.knownBlock(block, isOptimistic)));
  }

  private SafeFuture<BlockImportResult> handleBlockImport(
      final SignedBeaconBlock block,
      final Optional<BlockImportPerformance> blockImportPerformance,
      final BlockBroadcastValidator blockBroadcastValidator,
      final Optional<RemoteOrigin> origin,
      final boolean needsGossipValidationOnRetry,
      final boolean isBlockProposerAndSignatureVerified) {
    if (recentChainData
        .getCurrentSlot()
        .map(slot -> FutureBlockPool.isBeyondFutureSlotTolerance(block.getSlot(), slot))
        .orElse(false)) {
      return SafeFuture.completedFuture(BlockImportResult.FAILED_BLOCK_IS_FROM_FUTURE);
    }

    blockEventsListener.onNewBlock(block, origin);
    preImportBlockSubscribers.deliver(
        l -> l.onNewBlock(block, origin, isBlockProposerAndSignatureVerified));

    return blockImporter
        .importBlock(block, blockImportPerformance, blockBroadcastValidator)
        .thenPeek(
            result -> {
              if (result.isSuccessful()) {
                LOG.trace("Imported block: {}", block);
              } else {
                switch (result.getFailureReason()) {
                  case UNKNOWN_PARENT -> {
                    // Add to the pending pool so it is triggered once the parent is imported
                    pendingBlockPool.addForMissingParent(block);
                    // Check if the parent was imported while we were trying to import
                    // this block and if so, remove from the pendingPool again
                    // and process now We must add the block
                    // to the pending pool before this check happens to avoid race
                    // conditions between performing the check and the parent importing.
                    if (recentChainData.containsBlock(block.getParentRoot())) {
                      pendingBlockPool.remove(block);
                      importBlockIgnoringResult(block, false);
                    }
                  }
                  case UNKNOWN_PARENT_EXECUTION_PAYLOAD -> {
                    addBlockPendingParentExecutionPayload(block);
                  }
                  case BLOCK_IS_FROM_FUTURE ->
                      futureBlockTracker.add(block, needsGossipValidationOnRetry);
                  case FAILED_EXECUTION_PAYLOAD_EXECUTION_SYNCING -> {
                    LOG.warn(
                        "Unable to import block {} with execution payload {}: Execution Client is still syncing",
                        block.toLogString(),
                        getExecutionPayloadInfoForLog(block));
                    failedPayloadExecutionSubscribers.deliver(
                        FailedPayloadExecutionSubscriber::onPayloadExecutionFailed, block);
                  }
                  case FAILED_EXECUTION_PAYLOAD_EXECUTION -> {
                    LOG.error(
                        "Unable to import block: Execution Client returned an error: {}",
                        result.getFailureCause().map(Throwable::getMessage).orElse(""));
                    failedPayloadExecutionSubscribers.deliver(
                        FailedPayloadExecutionSubscriber::onPayloadExecutionFailed, block);
                  }
                  case FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE -> {
                    logFailedBlockImport(block, result.getFailureReason());
                    blockEventsListener.enableBlockImportOnCompletion(block);
                  }
                  case FAILED_DATA_AVAILABILITY_CHECK_INVALID -> {
                    // Block's commitments and known blobSidecars are not matching.
                    // To be able to recover from this situation we remove all blobSidecars from the
                    // pool and discard.
                    // If next block builds on top of this one, we will re-download all blobSidecars
                    // and block again via RPC by root.
                    logFailedBlockImport(block, result.getFailureReason());
                    blockEventsListener.removeAllForBlock(block.getSlotAndBlockRoot());
                  }
                  case FAILED_BROADCAST_VALIDATION ->
                      LOG.warn(
                          "Unable to import block {} due to failed broadcast validation",
                          block.toLogString());

                  // let's avoid default: so we don't forget to explicitly handle new cases
                  case DOES_NOT_DESCEND_FROM_LATEST_FINALIZED,
                      FAILED_STATE_TRANSITION,
                      FAILED_WEAK_SUBJECTIVITY_CHECKS,
                      DESCENDANT_OF_INVALID_BLOCK -> {
                    logFailedBlockImport(block, result.getFailureReason());
                    dropInvalidBlock(block, result);
                  }
                  case BUILDER_WITHHOLD -> {
                    // normal flow, nothing to do
                  }
                  case INTERNAL_ERROR -> {
                    logFailedBlockImport(block, result.getFailureReason());
                    if (result
                        .getFailureCause()
                        .map(BlockManager::internalErrorToBeConsiderAsInvalidBlock)
                        .orElse(false)) {
                      dropInvalidBlock(block, result);
                    }
                  }
                }
              }
            });
  }

  private void addBlockPendingParentExecutionPayload(final SignedBeaconBlock block) {
    final ParentExecutionPayloadDependency parentExecutionPayloadDependency =
        getRequiredParentExecutionPayloadDependency(block);
    final boolean added =
        pendingBlockPool.addForMissingParentExecutionPayload(
            block, parentExecutionPayloadDependency);
    if (!pendingBlockPool.contains(block)) {
      return;
    }

    if (added) {
      LOG.debug(
          "Save block {} until parent execution payload {} for parent block {} is imported",
          block::toLogString,
          parentExecutionPayloadDependency::parentExecutionBlockHash,
          parentExecutionPayloadDependency::parentBeaconBlockRoot);
    }

    if (isParentExecutionPayloadAvailable(parentExecutionPayloadDependency)) {
      pendingBlockPool.remove(block).ifPresent((b) -> importBlockIgnoringResult(b, false));
    } else if (added) {
      requiredParentExecutionPayloadSubscribers.deliver(
          RequiredParentExecutionPayloadSubscriber::onRequiredParentExecutionPayload,
          parentExecutionPayloadDependency);
    }
  }

  private ParentExecutionPayloadDependency getRequiredParentExecutionPayloadDependency(
      final SignedBeaconBlock block) {
    final ExecutionPayloadBid bid =
        block
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .orElseThrow()
            .getMessage();
    return new ParentExecutionPayloadDependency(block.getParentRoot(), bid.getParentBlockHash());
  }

  private boolean isParentExecutionPayloadAvailable(
      final ParentExecutionPayloadDependency dependency) {
    return recentChainData
        .getExecutionBlockHashForBlockRoot(dependency.parentBeaconBlockRoot())
        .filter(dependency.parentExecutionBlockHash()::equals)
        .isPresent();
  }

  private List<SignedBeaconBlock> removeBlocksPendingParentExecutionPayload(
      final ParentExecutionPayloadDependency dependency) {
    return pendingBlockPool.removeBlocksWaitingForParentExecutionPayload(dependency);
  }

  private List<SignedBeaconBlock> removeBlocksPendingParentExecutionPayloadDependingOnParentBlock(
      final Bytes32 parentRoot) {
    return pendingBlockPool.removeBlocksWaitingForParentExecutionPayload(parentRoot);
  }

  private static boolean internalErrorToBeConsiderAsInvalidBlock(final Throwable internalError) {
    // hasCause also checks the exception itself
    return INVALID_BLOCK_INTERNAL_ERRORS.stream()
        .anyMatch(errorType -> ExceptionUtil.hasCause(internalError, errorType));
  }

  private void logFailedBlockImport(
      final SignedBeaconBlock block, final FailureReason failureReason) {
    LOG.trace("Unable to import block for reason {}: {}", failureReason, block);
  }

  private String getExecutionPayloadInfoForLog(final SignedBeaconBlock block) {
    return block
        .getMessage()
        .getBody()
        .getOptionalExecutionPayloadSummary()
        .map(ExecutionPayloadSummary::toLogString)
        .orElse("<none>");
  }

  private void dropInvalidBlock(
      final SignedBeaconBlock block, final BlockImportResult blockImportResult) {
    markInvalidBlock(block, blockImportResult);
    dropDescendantsOfInvalidBlock(block.getRoot());
  }

  private void dropDescendantsOfInvalidBlock(final Bytes32 invalidBlockRoot) {
    final List<SignedBeaconBlock> descendants = new ArrayList<>();
    descendants.addAll(pendingBlockPool.removeBlocksWaitingForParent(invalidBlockRoot));
    descendants.addAll(
        removeBlocksPendingParentExecutionPayloadDependingOnParentBlock(invalidBlockRoot));

    descendants.forEach(
        blockToDrop -> {
          markInvalidBlock(blockToDrop, BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
          dropDescendantsOfInvalidBlock(blockToDrop.getRoot());
        });
  }

  private void markInvalidBlock(
      final SignedBeaconBlock block, final BlockImportResult blockImportResult) {
    invalidBlockRoots.put(block.getMessage().hashTreeRoot(), blockImportResult);
    pendingBlockPool.remove(block);
    blockEventsListener.removeAllForBlock(block.getSlotAndBlockRoot());
  }

  private void lateBlockImportCheck(
      final Optional<BlockImportPerformance> maybeBlockImportPerformance,
      final SignedBeaconBlock block,
      final BlockImportResult blockImportResult) {
    maybeBlockImportPerformance.ifPresent(
        blockImportPerformance ->
            blockImportPerformance.processingComplete(eventLogger, block, blockImportResult));
  }

  public interface FailedPayloadExecutionSubscriber {
    void onPayloadExecutionFailed(SignedBeaconBlock block);
  }

  public interface PreImportBlockListener {
    void onNewBlock(
        SignedBeaconBlock block,
        Optional<RemoteOrigin> remoteOrigin,
        boolean isBlockProposerAndSignatureVerified);
  }

  public interface RequiredParentExecutionPayloadSubscriber {
    void onRequiredParentExecutionPayload(ParentExecutionPayloadDependency dependency);
  }

  private static final class FutureBlockTracker {
    private final FutureBlockPool futureBlocks;
    // keyed by slot so that roots of blocks evicted from FutureBlockPool are still pruned
    private final NavigableMap<UInt64, Set<Bytes32>> gossipRetryRootsBySlot = new TreeMap<>();

    private FutureBlockTracker(final FutureBlockPool futureBlocks) {
      this.futureBlocks = futureBlocks;
    }

    synchronized void add(
        final SignedBeaconBlock block, final boolean needsGossipValidationOnRetry) {
      // FutureBlockPool drops blocks that are beyond the future-slot tolerance or its capacity, so
      // only
      // remember the retry mode when the block actually made it into the queue.
      if (futureBlocks.add(block) && needsGossipValidationOnRetry) {
        gossipRetryRootsBySlot
            .computeIfAbsent(block.getSlot(), __ -> new HashSet<>())
            .add(block.getRoot());
      }
    }

    synchronized List<QueuedFutureBlock> prune(final UInt64 slot) {
      futureBlocks.onSlot(slot);
      final Set<Bytes32> gossipRetryRoots = new HashSet<>();
      final Map<UInt64, Set<Bytes32>> prunedRetryRoots = gossipRetryRootsBySlot.headMap(slot, true);
      prunedRetryRoots.values().forEach(gossipRetryRoots::addAll);
      prunedRetryRoots.clear();
      return futureBlocks.prune(slot).stream()
          .map(block -> new QueuedFutureBlock(block, gossipRetryRoots.contains(block.getRoot())))
          .toList();
    }

    synchronized boolean contains(final SignedBeaconBlock block) {
      return futureBlocks.contains(block);
    }
  }

  private record QueuedFutureBlock(SignedBeaconBlock block, boolean needsGossipValidation) {}
}
