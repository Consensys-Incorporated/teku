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

package tech.pegasys.teku.statetransition.lightclient;

import static tech.pegasys.teku.infrastructure.time.TimeUtilities.secondsToMillis;
import static tech.pegasys.teku.spec.config.SpecConfig.GENESIS_SLOT;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBytes32Vector;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.config.SpecConfigAltair;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientBootstrap;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientFinalityUpdate;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientOptimisticUpdate;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdate;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.SyncCommittee;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.altair.BeaconStateAltair;
import tech.pegasys.teku.spec.logic.common.util.LightClientUtil;
import tech.pegasys.teku.spec.logic.common.util.SyncCommitteeUtil;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.storage.api.ChainHeadChannel;
import tech.pegasys.teku.storage.api.FinalizedCheckpointChannel;
import tech.pegasys.teku.storage.api.ReorgContext;
import tech.pegasys.teku.storage.api.StoredLightClientUpdate;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;

public class LightClientServerService
    implements ReceivedBlockEventsChannel, FinalizedCheckpointChannel, ChainHeadChannel {

  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final LightClientUpdateStore lightClientStore;
  private final Function<Bytes32, SafeFuture<Optional<SignedBeaconBlock>>> retrieveBlockByRoot;
  private final Function<Bytes32, SafeFuture<Optional<BeaconState>>> retrieveStateByRoot;
  private final BiPredicate<UInt64, Bytes32> isCanonicalBlock;
  private final AsyncRunner asyncRunner;
  private final TimeProvider timeProvider;
  private final AtomicReference<Optional<PendingBootstrap>> pendingBootstrap =
      new AtomicReference<>(Optional.empty());

  private final AtomicReference<Optional<UInt64>> lastBlockImportBootstrapRetrySlot =
      new AtomicReference<>(Optional.empty());

  /**
   * Whether the last pending bootstrap block lookup failed. A persistent failure is logged at WARN
   * once and at DEBUG afterwards, until a lookup succeeds again.
   */
  private final AtomicBoolean pendingBootstrapLookupFailing = new AtomicBoolean(false);

  private final Map<UInt64, PendingUpdate> pendingUpdatesByPeriod = new ConcurrentHashMap<>();
  private final Map<Bytes32, BoundaryBootstrap> boundaryBootstraps = new ConcurrentHashMap<>();

  /** Period of the latest finalized checkpoint seen; nothing below it can be orphaned. */
  private volatile UInt64 finalizedPeriod = UInt64.ZERO;

  private volatile UInt64 finalizedSlot = UInt64.ZERO;

  public LightClientServerService(
      final Spec spec,
      final LightClientUpdateStore lightClientStore,
      final CombinedChainDataClient combinedChainDataClient,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider) {
    this(
        spec,
        lightClientStore,
        combinedChainDataClient::getBlockByBlockRoot,
        blockRoot -> retrieveBlockPostState(combinedChainDataClient, blockRoot),
        (slot, blockRoot) -> isCanonicalBlock(combinedChainDataClient, slot, blockRoot),
        asyncRunner,
        timeProvider);
  }

  private static SafeFuture<Optional<BeaconState>> retrieveBlockPostState(
      final CombinedChainDataClient combinedChainDataClient, final Bytes32 blockRoot) {
    return combinedChainDataClient
        .getStateByBlockRoot(blockRoot)
        .thenApply(
            maybeState ->
                maybeState.or(
                    () ->
                        Optional.ofNullable(combinedChainDataClient.getStore())
                            .flatMap(
                                store -> store.getLatestFinalized().getBlockPostState(blockRoot))));
  }

  private static boolean isCanonicalBlock(
      final CombinedChainDataClient combinedChainDataClient,
      final UInt64 slot,
      final Bytes32 blockRoot) {
    return combinedChainDataClient
        .getChainHead()
        .map(
            chainHead ->
                combinedChainDataClient
                    .getRecentChainData()
                    .getBlockRootInEffectBySlot(slot, chainHead.getRoot())
                    .map(blockRoot::equals)
                    .orElseGet(() -> combinedChainDataClient.isFinalized(slot)))
        .orElse(false);
  }

  public LightClientServerService(
      final Spec spec,
      final LightClientUpdateStore lightClientStore,
      final Function<Bytes32, SafeFuture<Optional<SignedBeaconBlock>>> retrieveBlockByRoot,
      final Function<Bytes32, SafeFuture<Optional<BeaconState>>> retrieveStateByRoot,
      final BiPredicate<UInt64, Bytes32> isCanonicalBlock,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider) {
    this.spec = spec;
    this.lightClientStore = lightClientStore;
    this.retrieveBlockByRoot = retrieveBlockByRoot;
    this.retrieveStateByRoot = retrieveStateByRoot;
    this.isCanonicalBlock = isCanonicalBlock;
    this.asyncRunner = asyncRunner;
    this.timeProvider = timeProvider;
  }

  @Override
  public void onBlockValidated(final SignedBeaconBlock block) {
    // This is a no-operation because we cannot generate any light client updates until the block is
    // imported
  }

  @Override
  public void onBlockImported(final SignedBeaconBlock block, final boolean isExecutionOptimistic) {
    final UInt64 slot = block.getSlot();

    if (!hasSyncCommittees(slot)) {
      return;
    }

    retryPendingBootstrapOncePerSlot();
    captureBoundaryBootstraps(block);

    final Optional<SyncAggregate> maybeSyncAggregate =
        block.getMessage().getBody().getOptionalSyncAggregate();

    if (maybeSyncAggregate.isEmpty()) {
      return;
    }

    if (maybeSyncAggregate.get().getSyncCommitteeBits().getBitCount()
        < SpecConfigAltair.required(spec.atSlot(slot).getConfig())
            .getMinSyncCommitteeParticipants()) {
      return;
    }

    if (!isCanonicalBlock.test(slot, block.getRoot())) {
      return;
    }

    retrieveStateByRoot
        .apply(block.getRoot())
        .thenCompose(
            maybePostState ->
                maybePostState
                    .map(postState -> createAndStoreUpdate(block, postState))
                    .orElseGet(() -> SafeFuture.completedFuture(Optional.empty())))
        .finish(
            error ->
                LOG.warn(
                    "Failed to create light client update for block {}", block.getRoot(), error));
  }

  @Override
  public void onNewFinalizedCheckpoint(
      final Checkpoint checkpoint, final boolean fromOptimisticBlock) {
    final UInt64 finalizedSlot = checkpoint.getEpochStartSlot(spec);
    final Optional<SyncCommitteeUtil> maybeSyncCommitteeUtil =
        spec.getSyncCommitteeUtil(finalizedSlot);
    if (maybeSyncCommitteeUtil.isEmpty()) {
      return;
    }

    final SyncCommitteeUtil syncCommitteeUtil = maybeSyncCommitteeUtil.get();
    this.finalizedPeriod = syncCommitteeUtil.computeSyncCommitteePeriod(checkpoint.getEpoch());
    this.finalizedSlot = finalizedSlot;

    final UInt64 oldestRetainedEpoch =
        checkpoint
            .getEpoch()
            .minusMinZero(spec.getNetworkingConfig().getMinEpochsForBlockRequests());
    final UInt64 oldestRetainedPeriod =
        syncCommitteeUtil.computeSyncCommitteePeriod(oldestRetainedEpoch);
    lightClientStore.pruneUpdatesBefore(oldestRetainedPeriod);
    pendingUpdatesByPeriod.keySet().removeIf(period -> period.isLessThan(oldestRetainedPeriod));

    pendingBootstrap.getAndSet(Optional.empty()).ifPresent(this::retryPendingBootstrap);
    final SafeFuture<Optional<BeaconState>> finalizedState =
        retrieveStateByRoot.apply(checkpoint.getRoot());
    storeBootstrap(checkpoint.getRoot(), finalizedState);
    storeFinalizedBoundaryBootstraps(finalizedSlot, finalizedState);
    pendingUpdatesByPeriod.forEach(this::retryPendingUpdate);
  }

  /**
   * Light client data needs sync committees, which forks before Altair, and PQ, don't have: their
   * blocks and checkpoints are ignored.
   */
  private boolean hasSyncCommittees(final UInt64 slot) {
    return spec.getSyncCommitteeUtil(slot).isPresent();
  }

  private void captureBoundaryBootstraps(final SignedBeaconBlock block) {
    final UInt64 epochStartSlot =
        spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(block.getSlot()));
    if (block.getSlot().equals(epochStartSlot)) {
      captureBoundaryBootstrap(epochStartSlot, block);
    }
    retrieveBlockByRoot
        .apply(block.getParentRoot())
        .thenAccept(
            maybeParent ->
                maybeParent.ifPresent(
                    parent -> {
                      final UInt64 nextEpochStartSlot =
                          spec.computeStartSlotAtEpoch(
                              spec.computeEpochAtSlot(parent.getSlot()).increment());
                      if (nextEpochStartSlot.isLessThan(block.getSlot())) {
                        captureBoundaryBootstrap(nextEpochStartSlot, parent);
                      }
                    }))
        .finish(
            error ->
                LOG.warn(
                    "Failed to capture light client bootstrap for parent of block {}",
                    block.getRoot(),
                    error));
  }

  private void captureBoundaryBootstrap(
      final UInt64 boundarySlot, final SignedBeaconBlock boundaryBlock) {
    if (boundarySlot.isLessThanOrEqualTo(finalizedSlot)) {
      return;
    }
    boundaryBootstraps.computeIfAbsent(
        boundaryBlock.getRoot(),
        blockRoot ->
            new BoundaryBootstrap(
                boundarySlot,
                blockRoot,
                retrieveStateByRoot
                    .apply(blockRoot)
                    .thenApply(
                        maybeState ->
                            createBootstrap(
                                boundaryBlock, maybeState.filter(this::isBlockPostState)))));
  }

  private void storeFinalizedBoundaryBootstraps(
      final UInt64 finalizedSlot, final SafeFuture<Optional<BeaconState>> finalizedStateFuture) {
    final List<BoundaryBootstrap> finalizedCandidates =
        boundaryBootstraps.values().stream()
            .filter(candidate -> candidate.slot().isLessThanOrEqualTo(finalizedSlot))
            .toList();
    boundaryBootstraps.values().removeAll(finalizedCandidates);
    finalizedStateFuture
        .thenAccept(
            maybeState ->
                maybeState.ifPresent(
                    state ->
                        finalizedCandidates.stream()
                            .filter(candidate -> isCanonicalBoundary(state, candidate))
                            .forEach(
                                candidate ->
                                    candidate
                                        .bootstrap()
                                        .finish(
                                            maybeBootstrap ->
                                                maybeBootstrap.ifPresent(
                                                    lightClientStore::addBootstrap),
                                            error ->
                                                LOG.warn(
                                                    "Failed to create light client bootstrap for block {}",
                                                    candidate.blockRoot(),
                                                    error)))))
        .finish(error -> LOG.warn("Failed to store finalized light client bootstraps", error));
  }

  private boolean isCanonicalBoundary(
      final BeaconState finalizedState, final BoundaryBootstrap candidate) {
    final UInt64 slot = candidate.slot();
    return slot.isLessThan(finalizedState.getSlot())
        && finalizedState
            .getSlot()
            .isLessThanOrEqualTo(
                slot.plus(spec.atSlot(slot).getConfig().getSlotsPerHistoricalRoot()))
        && spec.getBlockRootAtSlot(finalizedState, slot).equals(candidate.blockRoot());
  }

  private boolean isBlockPostState(final BeaconState state) {
    return state.getSlot().equals(state.getLatestBlockHeader().getSlot());
  }

  private Optional<LightClientBootstrap> createBootstrap(
      final SignedBeaconBlock block, final Optional<BeaconState> maybeState) {
    return maybeState.flatMap(
        state ->
            spec.getLightClientUtil(block.getSlot())
                .map(util -> util.createLightClientBootstrap(state, block)));
  }

  private void retryPendingBootstrapOncePerSlot() {
    final Optional<PendingBootstrap> maybePending = pendingBootstrap.get();
    if (maybePending.isEmpty()) {
      return;
    }
    final UInt64 currentSlot =
        spec.getCurrentSlotFromTimeMillis(
            timeProvider.getTimeInMillis(), maybePending.get().genesisTimeMillis());
    final Optional<UInt64> lastRetrySlot = lastBlockImportBootstrapRetrySlot.get();
    if (lastRetrySlot.isPresent() && currentSlot.isLessThanOrEqualTo(lastRetrySlot.get())) {
      return;
    }
    if (!lastBlockImportBootstrapRetrySlot.compareAndSet(lastRetrySlot, Optional.of(currentSlot))) {
      return;
    }
    pendingBootstrap.getAndSet(Optional.empty()).ifPresent(this::retryPendingBootstrap);
  }

  private void retryPendingBootstrap(final PendingBootstrap pending) {
    retrieveBlockByRoot
        .apply(pending.blockRoot())
        .thenPeek(__ -> pendingBootstrapLookupFailing.set(false))
        .exceptionally(
            error -> {
              logPendingBootstrapLookupFailure(pending.blockRoot(), error);
              return Optional.empty();
            })
        .thenAccept(
            maybeBlock -> {
              if (maybeBlock.isEmpty()) {
                pendingBootstrap.compareAndSet(Optional.empty(), Optional.of(pending));
                return;
              }
              final SignedBeaconBlock block = maybeBlock.get();
              lightClientStore.addBootstrap(
                  spec.getLightClientUtilRequired(block.getSlot())
                      .createLightClientBootstrap(
                          block,
                          pending.currentSyncCommittee(),
                          pending.currentSyncCommitteeBranch()));
            })
        .finish(
            error ->
                LOG.warn(
                    "Failed to retry light client bootstrap for block {}",
                    pending.blockRoot(),
                    error));
  }

  private void logPendingBootstrapLookupFailure(final Bytes32 blockRoot, final Throwable error) {
    if (pendingBootstrapLookupFailing.getAndSet(true)) {
      LOG.debug(
          "Failed to look up block {} for pending light client bootstrap again", blockRoot, error);
    } else {
      LOG.warn(
          "Failed to look up block {} for pending light client bootstrap. "
              + "Further consecutive failures will be logged at debug level",
          blockRoot,
          error);
    }
  }

  private void retryPendingUpdate(final UInt64 period, final PendingUpdate pending) {
    retrieveBlockByRoot
        .apply(pending.finalizedRoot())
        .thenAccept(
            maybeFinalizedBlock ->
                maybeFinalizedBlock.ifPresent(
                    finalizedBlock -> {
                      if (!pendingUpdatesByPeriod.remove(period, pending)) {
                        return;
                      }
                      lightClientStore.addUpdate(
                          spec.getLightClientUtilRequired(
                                  pending.update().getAttestedHeader().getBeacon().getSlot())
                              .withFinalizedHeader(
                                  pending.update(), pending.finalityBranch(), finalizedBlock),
                          pending.signatureBlockRoot(),
                          isCanonicalBlock);
                    }))
        .finish(
            error ->
                LOG.warn(
                    "Failed to retry light client update for block {}",
                    pending.signatureBlockRoot(),
                    error));
  }

  private void storeBootstrap(
      final Bytes32 blockRoot, final SafeFuture<Optional<BeaconState>> stateFuture) {
    retrieveBlockByRoot
        .apply(blockRoot)
        .thenCombine(
            stateFuture.thenApply(maybeState -> maybeState.filter(this::isBlockPostState)),
            (maybeBlock, maybeState) -> {
              if (maybeBlock.isEmpty()) {
                maybeState
                    .flatMap(BeaconState::toVersionAltair)
                    .ifPresent(
                        state ->
                            pendingBootstrap.set(
                                Optional.of(
                                    new PendingBootstrap(
                                        blockRoot,
                                        state.getCurrentSyncCommittee(),
                                        state.createCurrentSyncCommitteeProof(),
                                        secondsToMillis(state.getGenesisTime())))));
                return Optional.<LightClientBootstrap>empty();
              }
              return createBootstrap(maybeBlock.get(), maybeState);
            })
        .finish(
            maybeBootstrap -> maybeBootstrap.ifPresent(lightClientStore::addBootstrap),
            error ->
                LOG.warn("Failed to create light client bootstrap for block {}", blockRoot, error));
  }

  public void loadUpdates(final Collection<StoredLightClientUpdate> updates) {
    lightClientStore.loadUpdates(updates);
    lightClientStore.removeNonCanonicalUpdates(finalizedPeriod, isCanonicalBlock);
  }

  @Override
  public void chainHeadUpdated(
      final UInt64 slot,
      final Bytes32 stateRoot,
      final Bytes32 bestBlockRoot,
      final boolean epochTransition,
      final boolean executionOptimistic,
      final Bytes32 previousDutyDependentRoot,
      final Bytes32 currentDutyDependentRoot,
      final Optional<ForkChoicePayloadStatus> payloadStatus,
      final Optional<ReorgContext> optionalReorgContext) {

    // Light client updates are keyed by block: only block reorgs can orphan them
    if (optionalReorgContext.filter(ReorgContext::isBlockReorg).isEmpty()) {
      return;
    }

    lightClientStore.removeNonCanonicalUpdates(finalizedPeriod, isCanonicalBlock);
  }

  private SafeFuture<Optional<LightClientUpdate>> createAndStoreUpdate(
      final SignedBeaconBlock signatureBlock, final BeaconState signatureBlockPostState) {
    final Bytes32 parentRoot = signatureBlock.getParentRoot();

    final SafeFuture<Optional<SignedBeaconBlock>> attestedBlockFuture =
        retrieveBlockByRoot.apply(parentRoot);
    final SafeFuture<Optional<BeaconState>> attestedStateFuture =
        retrieveStateByRoot.apply(parentRoot);

    return attestedBlockFuture.thenComposeCombined(
        attestedStateFuture,
        (maybeAttestedBlock, maybeAttestedState) -> {
          if (maybeAttestedBlock.isEmpty() || maybeAttestedState.isEmpty()) {
            return SafeFuture.completedFuture(Optional.empty());
          }

          final SignedBeaconBlock attestedBlock = maybeAttestedBlock.get();
          final BeaconState attestedState = maybeAttestedState.get();

          final SafeFuture<Optional<SignedBeaconBlock>> finalizedBlockFuture =
              retrieveFinalizedBlock(attestedBlock, attestedState);

          return finalizedBlockFuture.thenApply(
              maybeFinalizedBlock -> {
                final Optional<LightClientUtil> maybeLightClientUtil =
                    spec.getLightClientUtil(attestedBlock.getSlot());
                if (maybeLightClientUtil.isEmpty()) {
                  return Optional.empty();
                }
                final LightClientUtil lightClientUtil = maybeLightClientUtil.get();

                final LightClientUpdate update =
                    lightClientUtil.createLightClientUpdate(
                        signatureBlockPostState,
                        signatureBlock,
                        attestedState,
                        attestedBlock,
                        maybeFinalizedBlock);

                lightClientStore.addUpdate(update, signatureBlock.getRoot(), isCanonicalBlock);
                if (maybeFinalizedBlock.isEmpty()
                    && !attestedState.getFinalizedCheckpoint().getRoot().isZero()) {
                  pendingUpdatesByPeriod.merge(
                      spec.getSyncCommitteeUtilRequired(attestedBlock.getSlot())
                          .computeSyncCommitteePeriod(
                              spec.computeEpochAtSlot(attestedBlock.getSlot())),
                      new PendingUpdate(
                          signatureBlock.getRoot(),
                          update,
                          BeaconStateAltair.required(attestedState).createFinalityBranchProof(),
                          attestedState.getFinalizedCheckpoint().getRoot()),
                      (existing, incoming) ->
                          incoming.participation() > existing.participation()
                              ? incoming
                              : existing);
                }

                final UInt64 genesisTimeMillis =
                    secondsToMillis(signatureBlockPostState.getGenesisTime());
                if (LightClientUpdateStore.isFinalityUpdate(update)) {
                  final LightClientFinalityUpdate finalityUpdate =
                      lightClientUtil.createLightClientFinalityUpdate(update);
                  if (lightClientStore.addFinalityUpdate(
                      finalityUpdate, signatureBlock.getRoot(), isCanonicalBlock)) {
                    schedulePublish(
                        finalityUpdate,
                        finalityUpdate.getSignatureSlot().get(),
                        genesisTimeMillis,
                        lightClientStore::publishFinalityUpdateIfLatest);
                  }
                }

                final LightClientOptimisticUpdate optimisticUpdate =
                    lightClientUtil.createLightClientOptimisticUpdate(update);
                if (lightClientStore.addOptimisticUpdate(
                    optimisticUpdate, signatureBlock.getRoot(), isCanonicalBlock)) {
                  schedulePublish(
                      optimisticUpdate,
                      optimisticUpdate.getSignatureSlot().get(),
                      genesisTimeMillis,
                      lightClientStore::publishOptimisticUpdateIfLatest);
                }

                return Optional.of(update);
              });
        });
  }

  private <T> void schedulePublish(
      final T update,
      final UInt64 signatureSlot,
      final UInt64 genesisTimeMillis,
      final Consumer<T> publishIfLatest) {
    final UInt64 slotStartMillis = spec.computeTimeMillisAtSlot(signatureSlot, genesisTimeMillis);
    final UInt64 currentTimeMillis = timeProvider.getTimeInMillis();

    if (currentTimeMillis.isGreaterThanOrEqualTo(
        slotStartMillis.plus(spec.getSlotDurationMillis(signatureSlot)))) {
      return;
    }

    final UInt64 publishTimeMillis =
        slotStartMillis.plus(spec.getSyncMessageDueMillis(signatureSlot));

    asyncRunner
        .runAfterDelay(
            () -> publishIfLatest.accept(update),
            Duration.ofMillis(publishTimeMillis.minusMinZero(currentTimeMillis).longValue()))
        .finishError(LOG);
  }

  private SafeFuture<Optional<SignedBeaconBlock>> retrieveFinalizedBlock(
      final SignedBeaconBlock attestedBlock, final BeaconState attestedState) {
    final Bytes32 finalizedRoot = attestedState.getFinalizedCheckpoint().getRoot();
    if (!finalizedRoot.isZero()) {
      return retrieveBlockByRoot.apply(finalizedRoot);
    }
    if (attestedBlock.getSlot().equals(GENESIS_SLOT)) {
      return SafeFuture.completedFuture(Optional.of(attestedBlock));
    }
    if (attestedState
        .getSlot()
        .isGreaterThan(
            spec.atSlot(attestedState.getSlot()).getConfig().getSlotsPerHistoricalRoot())) {
      return SafeFuture.completedFuture(Optional.empty());
    }
    return retrieveBlockByRoot.apply(spec.getBlockRootAtSlot(attestedState, GENESIS_SLOT));
  }

  private record BoundaryBootstrap(
      UInt64 slot, Bytes32 blockRoot, SafeFuture<Optional<LightClientBootstrap>> bootstrap) {}

  private record PendingBootstrap(
      Bytes32 blockRoot,
      SyncCommittee currentSyncCommittee,
      SszBytes32Vector currentSyncCommitteeBranch,
      UInt64 genesisTimeMillis) {}

  private record PendingUpdate(
      Bytes32 signatureBlockRoot,
      LightClientUpdate update,
      SszBytes32Vector finalityBranch,
      Bytes32 finalizedRoot) {

    int participation() {
      return update.getSyncAggregate().getSyncCommitteeBits().getBitCount();
    }
  }
}
