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

package tech.pegasys.teku.beacon.sync.forward.multipeer.batches;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas.isParentBlockFull;

import com.google.common.base.MoreObjects;
import com.google.common.base.Throwables;
import com.google.common.collect.Sets;
import com.google.common.collect.Sets.SetView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.beacon.sync.forward.multipeer.chains.TargetChain;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.EventThread;
import tech.pegasys.teku.infrastructure.logging.LogFormatter;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.SyncSource;
import tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods.BlocksByRangeResponseInvalidResponseException;
import tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods.ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException;
import tech.pegasys.teku.networking.eth2.rpc.core.RpcException.MalformedDataException;
import tech.pegasys.teku.networking.p2p.peer.PeerDisconnectedException;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.MinimalBeaconBlockSummary;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.deneb.BeaconBlockBodyDeneb;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.statetransition.blobs.BlobSidecarManager;

public class SyncSourceBatch implements Batch {

  private static final Logger LOG = LogManager.getLogger();

  private final EventThread eventThread;
  private final Spec spec;
  private final BlobSidecarManager blobSidecarManager;
  private final SyncSourceSelector syncSourceProvider;
  private final ConflictResolutionStrategy conflictResolutionStrategy;
  private final TargetChain targetChain;
  private final UInt64 firstSlot;
  private final UInt64 count;

  private Optional<SyncSource> currentSyncSource = Optional.empty();
  private boolean complete = false;
  private boolean contested = false;
  private boolean firstBlockConfirmed = false;
  private boolean lastBlockConfirmed = false;
  private boolean awaitingBlocks = false;
  private int exonerationCount = 0;

  private final List<SignedBeaconBlock> blocks = new ArrayList<>();
  private final Map<Bytes32, List<BlobSidecar>> blobSidecarsByBlockRoot = new HashMap<>();
  private final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot =
      new HashMap<>();
  // Boundary envelopes the next batch did not build on, kept until the batch is reset in case the
  // next batch is re-downloaded with a first block that does build on them
  private final Map<Bytes32, SignedExecutionPayloadEnvelope> droppedExecutionPayloadsByBlockRoot =
      new HashMap<>();

  SyncSourceBatch(
      final EventThread eventThread,
      final Spec spec,
      final BlobSidecarManager blobSidecarManager,
      final SyncSourceSelector syncSourceProvider,
      final ConflictResolutionStrategy conflictResolutionStrategy,
      final TargetChain targetChain,
      final UInt64 firstSlot,
      final UInt64 count) {
    checkArgument(
        count.isGreaterThanOrEqualTo(UInt64.ONE), "Must include at least one slot in a batch");
    this.eventThread = eventThread;
    this.spec = spec;
    this.blobSidecarManager = blobSidecarManager;
    this.syncSourceProvider = syncSourceProvider;
    this.conflictResolutionStrategy = conflictResolutionStrategy;
    this.targetChain = targetChain;
    this.firstSlot = firstSlot;
    this.count = count;
  }

  @Override
  public UInt64 getFirstSlot() {
    return firstSlot;
  }

  @Override
  public UInt64 getLastSlot() {
    return firstSlot.plus(count).minus(1);
  }

  @Override
  public UInt64 getCount() {
    return count;
  }

  @Override
  public Optional<SignedBeaconBlock> getFirstBlock() {
    return blocks.isEmpty() ? Optional.empty() : Optional.of(blocks.getFirst());
  }

  @Override
  public Optional<SignedBeaconBlock> getLastBlock() {
    return blocks.isEmpty() ? Optional.empty() : Optional.of(blocks.getLast());
  }

  @Override
  public List<SignedBeaconBlock> getBlocks() {
    return blocks;
  }

  @Override
  public Map<Bytes32, List<BlobSidecar>> getBlobSidecarsByBlockRoot() {
    return blobSidecarsByBlockRoot;
  }

  @Override
  public Map<Bytes32, SignedExecutionPayloadEnvelope> getExecutionPayloadsByBlockRoot() {
    return executionPayloadsByBlockRoot;
  }

  @Override
  public Optional<SyncSource> getSource() {
    return currentSyncSource;
  }

  @Override
  public void markComplete() {
    complete = true;
  }

  @Override
  public boolean isComplete() {
    return complete;
  }

  @Override
  public boolean isConfirmed() {
    return firstBlockConfirmed && lastBlockConfirmed;
  }

  @Override
  public boolean isFirstBlockConfirmed() {
    return firstBlockConfirmed;
  }

  @Override
  public boolean isContested() {
    return contested;
  }

  @Override
  public boolean isEmpty() {
    return blocks.isEmpty();
  }

  @Override
  public boolean isAwaitingBlocks() {
    return awaitingBlocks;
  }

  @Override
  public void markFirstBlockConfirmed() {
    final boolean wasConfirmed = isConfirmed();
    firstBlockConfirmed = true;
    checkIfNewlyConfirmed(wasConfirmed);
  }

  @Override
  public void markLastBlockConfirmed() {
    final boolean wasConfirmed = isConfirmed();
    lastBlockConfirmed = true;
    exonerationCount = 0;
    checkIfNewlyConfirmed(wasConfirmed);
  }

  private void checkIfNewlyConfirmed(final boolean wasConfirmed) {
    if (!wasConfirmed && isConfirmed()) {
      currentSyncSource.ifPresent(
          source -> conflictResolutionStrategy.reportConfirmedBatch(this, source));
    }
  }

  @Override
  public void markAsContested() {
    contested = true;
    currentSyncSource.ifPresentOrElse(
        source -> conflictResolutionStrategy.verifyBatch(this, source), this::reset);
  }

  @Override
  public void markExonerated() {
    exonerationCount++;
  }

  @Override
  public int getExonerationCount() {
    return exonerationCount;
  }

  @Override
  public void markAsInvalid() {
    if (!contested) {
      currentSyncSource.ifPresent(
          source -> conflictResolutionStrategy.reportInvalidBatch(this, source));
    }
    currentSyncSource = Optional.empty();
    reset();
  }

  @Override
  public void discardWithoutPenalty() {
    currentSyncSource = Optional.empty();
    reset();
  }

  public void markAsInconsistent() {
    currentSyncSource.ifPresent(
        source -> conflictResolutionStrategy.reportInconsistentBatch(this, source));
  }

  @Override
  public void requestMoreBlocks(final Runnable callback) {
    checkState(
        !isComplete() || isContested(), "Attempting to request more blocks from a complete batch");
    final UInt64 startSlot =
        getLastBlock().map(SignedBeaconBlock::getSlot).map(UInt64::increment).orElse(firstSlot);
    final UInt64 remainingSlots = count.minus(startSlot.minus(firstSlot));
    final UInt64 endSlot = startSlot.plus(remainingSlots).minus(UInt64.ONE);

    checkState(
        remainingSlots.isGreaterThan(UInt64.ZERO),
        "Attempting to request more blocks when block for last slot already present.");
    if (currentSyncSource.isEmpty()) {
      currentSyncSource = syncSourceProvider.selectSource();
      if (currentSyncSource.isEmpty()) {
        eventThread.executeLater(callback);
        return;
      }
    }
    awaitingBlocks = true;
    final SyncSource syncSource = currentSyncSource.orElseThrow();

    final Optional<BlobSidecarRequestHandler> maybeBlobSidecarRequestHandler;
    final SafeFuture<Void> blobSidecarsRequest;

    if (blobSidecarManager.isAvailabilityRequiredAtSlot(endSlot)
        || blobSidecarManager.isAvailabilityRequiredAtSlot(startSlot)) {
      LOG.debug(
          "Requesting blob sidecars for {} slots starting at {} from peer {}",
          remainingSlots,
          startSlot,
          syncSource);
      final BlobSidecarRequestHandler blobSidecarRequestHandler = new BlobSidecarRequestHandler();
      maybeBlobSidecarRequestHandler = Optional.of(blobSidecarRequestHandler);
      blobSidecarsRequest =
          syncSource.requestBlobSidecarsByRange(
              startSlot, remainingSlots, blobSidecarRequestHandler);
    } else {
      maybeBlobSidecarRequestHandler = Optional.empty();
      blobSidecarsRequest = SafeFuture.COMPLETE;
    }

    final Optional<ExecutionPayloadRequestHandler> maybeExecutionPayloadRequestHandler;
    final SafeFuture<Void> executionPayloadsRequest;

    if (spec.atSlot(endSlot).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.GLOAS)) {
      LOG.debug(
          "Requesting execution payload envelopes for {} slots starting at {} from peer {}",
          remainingSlots,
          startSlot,
          syncSource);
      final ExecutionPayloadRequestHandler executionPayloadRequestHandler =
          new ExecutionPayloadRequestHandler();
      maybeExecutionPayloadRequestHandler = Optional.of(executionPayloadRequestHandler);
      executionPayloadsRequest =
          syncSource.requestExecutionPayloadEnvelopesByRange(
              startSlot, remainingSlots, executionPayloadRequestHandler);

    } else {
      maybeExecutionPayloadRequestHandler = Optional.empty();
      executionPayloadsRequest = SafeFuture.COMPLETE;
    }

    LOG.debug(
        "Requesting blocks for {} slots starting at {} from peer {}",
        remainingSlots,
        startSlot,
        syncSource);

    final BlockRequestHandler blockRequestHandler = new BlockRequestHandler();
    final SafeFuture<Void> blocksRequest =
        syncSource.requestBlocksByRange(startSlot, remainingSlots, blockRequestHandler);

    SafeFuture.allOfFailFast(blocksRequest, blobSidecarsRequest, executionPayloadsRequest)
        .thenRunAsync(
            () ->
                onRequestComplete(
                    blockRequestHandler,
                    maybeBlobSidecarRequestHandler,
                    maybeExecutionPayloadRequestHandler),
            eventThread)
        .handleAsync(
            (__, error) -> {
              if (error != null) {
                handleRequestErrors(error);
              }
              // Ensure there is time for other events to be processed before the callback completes
              // Allows external events like peers disconnecting to be processed before retrying
              eventThread.executeLater(callback);
              return null;
            },
            eventThread)
        .finishStackTrace();
  }

  private void handleRequestErrors(final Throwable error) {
    eventThread.checkOnEventThread();
    awaitingBlocks = false;
    final Throwable rootCause = Throwables.getRootCause(error);
    if (rootCause instanceof PeerDisconnectedException) {
      LOG.debug(
          "Failed to retrieve blocks from {} to {}, because peer disconnected",
          getFirstSlot(),
          getLastSlot(),
          error);
      markAsInvalid();
    } else if (rootCause instanceof BlocksByRangeResponseInvalidResponseException) {
      LOG.debug("Inconsistent blocks returned from blocks by range request", error);
      markAsInvalid();
    } else if (rootCause
        instanceof ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException) {
      LOG.debug(
          "Invalid execution payload envelopes returned from execution payload envelopes by range request",
          error);
      markAsInvalid();
    } else if (rootCause instanceof MalformedDataException malformed
        && malformed.shouldApplyPenalization()) {
      LOG.debug("Malformed response received while requesting batch data", error);
      markAsInvalid();
    } else {
      LOG.debug("Error while requesting blocks", error);
      currentSyncSource = Optional.empty();
      reset();
    }
  }

  private void reset() {
    complete = false;
    contested = false;
    firstBlockConfirmed = false;
    lastBlockConfirmed = false;
    exonerationCount = 0;
    blocks.clear();
    blobSidecarsByBlockRoot.clear();
    executionPayloadsByBlockRoot.clear();
    droppedExecutionPayloadsByBlockRoot.clear();
  }

  private void onRequestComplete(
      final BlockRequestHandler blockRequestHandler,
      final Optional<BlobSidecarRequestHandler> maybeBlobSidecarRequestHandler,
      final Optional<ExecutionPayloadRequestHandler> maybeExecutionPayloadRequestHandler) {
    eventThread.checkOnEventThread();

    final Optional<SignedBeaconBlock> lastBlock =
        blocks.isEmpty() ? Optional.empty() : Optional.ofNullable(blocks.getLast());
    final List<SignedBeaconBlock> newBlocks = blockRequestHandler.complete();

    awaitingBlocks = false;

    if (currentSyncSource.isEmpty()) {
      // The batch was reset while this request was in progress. The response only covers what was
      // missing at the time, so ignore it and let the whole range be requested again.
      return;
    }

    if (!validateNewBlocks(newBlocks, lastBlock)) {
      markAsInvalid();
      return;
    }
    blocks.addAll(newBlocks);

    if (maybeBlobSidecarRequestHandler.isPresent()) {
      final Map<Bytes32, List<BlobSidecar>> newBlobSidecarsByBlockRoot =
          maybeBlobSidecarRequestHandler.get().complete();
      if (!validateNewBlobSidecars(newBlocks, newBlobSidecarsByBlockRoot)) {
        markAsInvalid();
        return;
      }
      blobSidecarsByBlockRoot.putAll(newBlobSidecarsByBlockRoot);
    }

    if (maybeExecutionPayloadRequestHandler.isPresent()) {
      final Map<Bytes32, SignedExecutionPayloadEnvelope> newExecutionPayloadsByBlockRoot =
          maybeExecutionPayloadRequestHandler.get().complete();
      if (!validateAndPruneNewExecutionPayloads(
          newBlocks, newExecutionPayloadsByBlockRoot, lastBlock)) {
        markAsInvalid();
        return;
      }
      executionPayloadsByBlockRoot.putAll(newExecutionPayloadsByBlockRoot);
    }

    if (newBlocks.isEmpty() || newBlocks.getLast().getSlot().equals(getLastSlot())) {
      complete = true;
    }
  }

  @Override
  public TargetChain getTargetChain() {
    return targetChain;
  }

  @Override
  public String toString() {
    return MoreObjects.toStringHelper(this)
        .add("firstSlot", firstSlot)
        .add("lastSlot", getLastSlot())
        .add("count", count)
        .add("complete", complete)
        .add(
            "requiredParent",
            getFirstBlock()
                .map(block -> LogFormatter.formatHashRoot(block.getParentRoot()))
                .orElse("<unknown>"))
        .add("firstBlock", getFirstBlock().map(this::formatBlockAndParent).orElse("<none>"))
        .add(
            "lastBlock",
            getLastBlock().map(MinimalBeaconBlockSummary::toLogString).orElse("<none>"))
        .toString();
  }

  private boolean validateNewBlocks(
      final List<SignedBeaconBlock> newBlocks, final Optional<SignedBeaconBlock> lastBlock) {
    if (lastBlock.isEmpty() || newBlocks.isEmpty()) {
      return true;
    }
    final SignedBeaconBlock firstNewBlock = newBlocks.getFirst();
    if (!firstNewBlock.getParentRoot().equals(lastBlock.get().getRoot())) {
      LOG.debug(
          "Marking batch invalid because new blocks do not form a chain with previous blocks");
      return false;
    }
    return true;
  }

  private boolean validateNewBlobSidecars(
      final List<SignedBeaconBlock> newBlocks,
      final Map<Bytes32, List<BlobSidecar>> newBlobSidecarsByBlockRoot) {
    final Set<Bytes32> blockRootsWithKzgCommitments = new HashSet<>(newBlocks.size());
    for (final SignedBeaconBlock block : newBlocks) {
      if (blobSidecarManager.isAvailabilityRequiredAtSlot(block.getSlot())) {
        final Bytes32 blockRoot = block.getRoot();
        final List<BlobSidecar> blobSidecars =
            newBlobSidecarsByBlockRoot.getOrDefault(blockRoot, List.of());
        final int numberOfKzgCommitments =
            block
                .getMessage()
                .getBody()
                .toVersionDeneb()
                .map(BeaconBlockBodyDeneb::getBlobKzgCommitments)
                .map(SszList::size)
                .orElse(0);
        if (numberOfKzgCommitments > 0) {
          blockRootsWithKzgCommitments.add(blockRoot);
        }
        if (blobSidecars.size() != numberOfKzgCommitments) {
          LOG.debug(
              "Marking batch invalid because {} blob sidecars were received, but the number of KZG commitments in a block ({}) were {}",
              blobSidecars.size(),
              blockRoot,
              numberOfKzgCommitments);
          return false;
        }
        final UInt64 blockSlot = block.getSlot();
        for (final BlobSidecar blobSidecar : blobSidecars) {
          if (!blobSidecar.getSlot().equals(blockSlot)) {
            LOG.debug(
                "Marking batch invalid because blob sidecar for root {} was received with slot {} which is different than the block slot {}",
                blockRoot,
                blobSidecar.getSlot(),
                blockSlot);
            return false;
          }
        }
      }
    }

    final SetView<Bytes32> unexpectedBlobSidecarsBlockRoots =
        Sets.difference(newBlobSidecarsByBlockRoot.keySet(), blockRootsWithKzgCommitments);
    if (!unexpectedBlobSidecarsBlockRoots.isEmpty()) {
      LOG.debug(
          "Marking batch inconsistent because unexpected blob sidecars with roots {} were received",
          unexpectedBlobSidecarsBlockRoots);
      markAsInconsistent();
      // clearing the unexpected blob sidecars from the batch
      unexpectedBlobSidecarsBlockRoots.immutableCopy().forEach(newBlobSidecarsByBlockRoot::remove);
    }

    return true;
  }

  /**
   * Checks the execution payload of each block against the block that follows it. When the next
   * block built on the payload, the envelope must be present or the batch is invalid. Otherwise the
   * envelope, if any, is dropped: such a payload is not part of the chain, importing it would only
   * add fork choice nodes the chain does not build on, and it must not be served to other peers.
   * Peers are expected not to send them, but older peers may still do so, so they are dropped
   * rather than invalidating the batch. The last block of the batch is resolved by {@link
   * #dropExecutionPayload(Bytes32)} and {@link #restoreExecutionPayload(Bytes32)} once the first
   * block of the next batch is known. Envelopes for roots that are not among the new blocks are
   * dropped as well, see {@link #pruneUnexpectedExecutionPayloads(List, Map)}. An envelope whose
   * slot differs from its block's makes the batch invalid, as for blob sidecars.
   */
  private boolean validateAndPruneNewExecutionPayloads(
      final List<SignedBeaconBlock> newBlocks,
      final Map<Bytes32, SignedExecutionPayloadEnvelope> newExecutionPayloadsByBlockRoot,
      final Optional<SignedBeaconBlock> lastBlock) {
    if (!executionPayloadSlotsMatchBlocks(newBlocks, newExecutionPayloadsByBlockRoot)) {
      return false;
    }
    for (int i = 0; i < newBlocks.size(); i++) {
      final SignedBeaconBlock newBlock = newBlocks.get(i);
      if (i == 0
          && lastBlock.isPresent()
          && !validateAndPruneExecutionPayload(
              executionPayloadsByBlockRoot, lastBlock.get(), newBlock)) {
        return false;
      }
      if (i != newBlocks.size() - 1
          && !validateAndPruneExecutionPayload(
              newExecutionPayloadsByBlockRoot, newBlock, newBlocks.get(i + 1))) {
        return false;
      }
    }
    pruneUnexpectedExecutionPayloads(newBlocks, newExecutionPayloadsByBlockRoot);
    return true;
  }

  private boolean executionPayloadSlotsMatchBlocks(
      final List<SignedBeaconBlock> newBlocks,
      final Map<Bytes32, SignedExecutionPayloadEnvelope> newExecutionPayloadsByBlockRoot) {
    for (final SignedBeaconBlock newBlock : newBlocks) {
      final SignedExecutionPayloadEnvelope executionPayload =
          newExecutionPayloadsByBlockRoot.get(newBlock.getRoot());
      if (executionPayload != null && !executionPayload.getSlot().equals(newBlock.getSlot())) {
        LOG.debug(
            "Marking batch invalid because execution payload envelope for root {} was received with slot {} which is different than the block slot {}",
            newBlock.getRoot(),
            executionPayload.getSlot(),
            newBlock.getSlot());
        return false;
      }
    }
    return true;
  }

  /**
   * Drops envelopes whose beacon block root is not one of the blocks returned by the same request,
   * so the batch never holds more envelopes than blocks, however many requests it takes to fill it.
   * They would never be imported, as import looks envelopes up by block root.
   *
   * <p>Unexpected envelopes mark the batch inconsistent rather than invalid, as for unexpected blob
   * sidecars, since an honest peer's head can change between serving the blocks and the envelopes.
   * Envelopes after the last block returned are dropped without penalty as long as there are no
   * more of them than blocks returned: the peer may have cut the blocks response short, or imported
   * a new block in between, and the follow-up request fetches them again with their blocks. The cap
   * keeps what a peer can make the batch download and discard in proportion to the blocks it gets.
   * When no block is returned at all there is no cap: the batch is then complete and makes no
   * follow-up request, so a single response's envelopes are all a peer can make it discard.
   */
  private void pruneUnexpectedExecutionPayloads(
      final List<SignedBeaconBlock> newBlocks,
      final Map<Bytes32, SignedExecutionPayloadEnvelope> newExecutionPayloadsByBlockRoot) {
    final Set<Bytes32> newBlockRoots = new HashSet<>(newBlocks.size());
    newBlocks.forEach(block -> newBlockRoots.add(block.getRoot()));
    final List<SignedExecutionPayloadEnvelope> unexpectedExecutionPayloads =
        newExecutionPayloadsByBlockRoot.values().stream()
            .filter(
                executionPayload -> !newBlockRoots.contains(executionPayload.getBeaconBlockRoot()))
            .toList();
    if (unexpectedExecutionPayloads.isEmpty()) {
      return;
    }
    final Optional<UInt64> maybeLastNewBlockSlot =
        newBlocks.isEmpty() ? Optional.empty() : Optional.of(newBlocks.getLast().getSlot());
    final long unexpectedAfterLastNewBlock =
        unexpectedExecutionPayloads.stream()
            .filter(
                executionPayload ->
                    maybeLastNewBlockSlot
                        .map(executionPayload.getSlot()::isGreaterThan)
                        .orElse(true))
            .count();
    final List<SlotAndBlockRoot> unexpectedSlotsAndBlockRoots =
        unexpectedExecutionPayloads.stream()
            .map(SignedExecutionPayloadEnvelope::getSlotAndBlockRoot)
            .toList();
    if (unexpectedAfterLastNewBlock < unexpectedExecutionPayloads.size()
        || (!newBlocks.isEmpty() && unexpectedAfterLastNewBlock > newBlocks.size())) {
      LOG.debug(
          "Marking batch inconsistent because unexpected execution payload envelopes {} were received with {} blocks",
          unexpectedSlotsAndBlockRoots,
          newBlocks.size());
      markAsInconsistent();
    } else {
      LOG.debug(
          "Dropping execution payload envelopes {} received for slots after the last block returned",
          unexpectedSlotsAndBlockRoots);
    }
    unexpectedExecutionPayloads.forEach(
        executionPayload ->
            newExecutionPayloadsByBlockRoot.remove(executionPayload.getBeaconBlockRoot()));
  }

  private boolean validateAndPruneExecutionPayload(
      final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot,
      final SignedBeaconBlock block,
      final SignedBeaconBlock nextBlock) {
    if (isParentBlockFull(block, nextBlock)) {
      if (!executionPayloadsByBlockRoot.containsKey(block.getRoot())) {
        logBatchInvalidBecauseOfExecutionPayloadMissing(block);
        return false;
      }
      return true;
    }
    dropExecutionPayload(executionPayloadsByBlockRoot, block.getRoot());
    return true;
  }

  @Override
  public void dropExecutionPayload(final Bytes32 blockRoot) {
    eventThread.checkOnEventThread();
    // Kept aside rather than discarded: the next batch may be re-downloaded on another fork whose
    // first block does build on this payload
    dropExecutionPayload(executionPayloadsByBlockRoot, blockRoot)
        .ifPresent(dropped -> droppedExecutionPayloadsByBlockRoot.put(blockRoot, dropped));
  }

  @Override
  public boolean restoreExecutionPayload(final Bytes32 blockRoot) {
    eventThread.checkOnEventThread();
    if (executionPayloadsByBlockRoot.containsKey(blockRoot)) {
      return true;
    }
    final SignedExecutionPayloadEnvelope dropped =
        droppedExecutionPayloadsByBlockRoot.remove(blockRoot);
    if (dropped == null) {
      return false;
    }
    LOG.debug(
        "Restoring execution payload envelope for slot {} and root {} because the next block builds on it",
        dropped.getSlot(),
        blockRoot);
    executionPayloadsByBlockRoot.put(blockRoot, dropped);
    return true;
  }

  private Optional<SignedExecutionPayloadEnvelope> dropExecutionPayload(
      final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot,
      final Bytes32 blockRoot) {
    final SignedExecutionPayloadEnvelope dropped = executionPayloadsByBlockRoot.remove(blockRoot);
    if (dropped != null) {
      LOG.debug(
          "Dropping execution payload envelope for slot {} and root {} because the next block did not build on it",
          dropped.getSlot(),
          blockRoot);
    }
    return Optional.ofNullable(dropped);
  }

  private void logBatchInvalidBecauseOfExecutionPayloadMissing(final SignedBeaconBlock block) {
    LOG.debug(
        "Marking batch invalid because block is full for slot {} and root {} but the execution payload envelope was missing",
        block.getSlot(),
        block.getRoot());
  }

  private String formatBlockAndParent(final SignedBeaconBlock block1) {
    return block1.toLogString()
        + " (parent: "
        + LogFormatter.formatHashRoot(block1.getParentRoot())
        + ")";
  }

  private static class BlockRequestHandler implements RpcResponseListener<SignedBeaconBlock> {
    private final List<SignedBeaconBlock> blocks = new ArrayList<>();

    @Override
    public SafeFuture<?> onResponse(final SignedBeaconBlock block) {
      blocks.add(block);
      return SafeFuture.COMPLETE;
    }

    public List<SignedBeaconBlock> complete() {
      return blocks;
    }
  }

  private static class BlobSidecarRequestHandler implements RpcResponseListener<BlobSidecar> {
    private final Map<Bytes32, List<BlobSidecar>> blobSidecarsByBlockRoot = new HashMap<>();

    @Override
    public SafeFuture<?> onResponse(final BlobSidecar blobSidecar) {
      final List<BlobSidecar> blobSidecars =
          blobSidecarsByBlockRoot.computeIfAbsent(
              blobSidecar.getBlockRoot(), __ -> new ArrayList<>());
      blobSidecars.add(blobSidecar);
      return SafeFuture.COMPLETE;
    }

    public Map<Bytes32, List<BlobSidecar>> complete() {
      return blobSidecarsByBlockRoot;
    }
  }

  private static class ExecutionPayloadRequestHandler
      implements RpcResponseListener<SignedExecutionPayloadEnvelope> {
    private final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot =
        new HashMap<>();

    @Override
    public SafeFuture<?> onResponse(final SignedExecutionPayloadEnvelope executionPayload) {
      executionPayloadsByBlockRoot.put(executionPayload.getBeaconBlockRoot(), executionPayload);
      return SafeFuture.COMPLETE;
    }

    public Map<Bytes32, SignedExecutionPayloadEnvelope> complete() {
      return executionPayloadsByBlockRoot;
    }
  }
}
