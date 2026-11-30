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

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Preconditions;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderConfig;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidSchemaHeze;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.forkchoice.InclusionListStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.statetransition.OperationAddedSubscriber;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.util.ShufflingDependentRootUtil;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidGossipValidator;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ValidatorIsConnectedProvider;

public class DefaultExecutionPayloadBidManager
    implements ExecutionPayloadBidManager,
        SlotEventsChannel,
        ReceivedBlockEventsChannel,
        OperationAddedSubscriber<SignedProposerPreferences>,
        ReceivedExecutionPayloadEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  // Bids kept only for local block production bypass the gossip bid limit, so the signature checks
  // a builder can trigger for a slot and parent are bounded separately
  static final int MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT = 32;

  private final Spec spec;
  private final ExecutionPayloadBidGossipValidator executionPayloadBidGossipValidator;
  private final ExecutionPayloadBidValidator executionPayloadBidValidator;
  private final ValidatorIsConnectedProvider validatorIsConnectedProvider;
  private final ExecutionPayloadBidCircuitBreaker executionPayloadBidCircuitBreaker;
  private final ReceivedExecutionPayloadBidEventsChannel
      receivedExecutionPayloadBidEventsChannelPublisher;
  private final PendingPool<PendingExecutionPayloadBid> pendingExecutionPayloadBids;
  private final BuilderBidFetcher builderBidFetcher;
  private final ExecutionPayloadBidSelector bidSelector;
  private final InclusionListStore inclusionListStore;
  private final Supplier<Optional<ReadOnlyForkChoiceStrategy>> forkChoiceStrategySupplier;
  private final boolean considerP2PBidsDuringBlockProduction;
  private final TimeProvider timeProvider;

  private final Subscribers<OperationAddedSubscriber<SignedExecutionPayloadBid>> subscribers =
      Subscribers.create(true);

  // Keep the highest bid for each coverage pattern: newly received ILs can disqualify a revision.
  private final ConcurrentNavigableMap<UInt64, Map<BidCacheKey, SignedExecutionPayloadBid>>
      bidsBySlot = new ConcurrentSkipListMap<>();

  // Counts the bids which passed local-only validation, i.e. carried a valid builder signature,
  // together with the ones still being validated
  private final ConcurrentNavigableMap<UInt64, Map<BuilderAndParent, Integer>>
      localOnlyBidCountsBySlot = new ConcurrentSkipListMap<>();

  public DefaultExecutionPayloadBidManager(
      final Spec spec,
      final ExecutionPayloadBidGossipValidator executionPayloadBidGossipValidator,
      final ExecutionPayloadBidValidator executionPayloadBidValidator,
      final ValidatorIsConnectedProvider validatorIsConnectedProvider,
      final ExecutionPayloadBidCircuitBreaker executionPayloadBidCircuitBreaker,
      final ReceivedExecutionPayloadBidEventsChannel
          receivedExecutionPayloadBidEventsChannelPublisher,
      final PendingPool<PendingExecutionPayloadBid> pendingExecutionPayloadBids,
      final BuilderBidFetcher builderBidFetcher,
      final ExecutionPayloadBidSelector bidSelector,
      final InclusionListStore inclusionListStore,
      final Supplier<Optional<ReadOnlyForkChoiceStrategy>> forkChoiceStrategySupplier,
      final boolean considerP2PBidsDuringBlockProduction,
      final TimeProvider timeProvider) {
    this.spec = spec;
    this.executionPayloadBidGossipValidator = executionPayloadBidGossipValidator;
    this.executionPayloadBidValidator = executionPayloadBidValidator;
    this.validatorIsConnectedProvider = validatorIsConnectedProvider;
    this.executionPayloadBidCircuitBreaker = executionPayloadBidCircuitBreaker;
    this.receivedExecutionPayloadBidEventsChannelPublisher =
        receivedExecutionPayloadBidEventsChannelPublisher;
    this.pendingExecutionPayloadBids = pendingExecutionPayloadBids;
    this.builderBidFetcher = builderBidFetcher;
    this.bidSelector = bidSelector;
    this.inclusionListStore = inclusionListStore;
    this.forkChoiceStrategySupplier = forkChoiceStrategySupplier;
    this.considerP2PBidsDuringBlockProduction = considerP2PBidsDuringBlockProduction;
    this.timeProvider = timeProvider;
  }

  @Override
  public SafeFuture<InternalValidationResult> validateAndAddBid(
      final SignedExecutionPayloadBid signedBid,
      final RemoteBidOrigin remoteBidOrigin,
      final Optional<UInt64> arrivalTimestamp) {
    // A bid without an arrival timestamp is being submitted right now
    return validateAndAddBid(
        signedBid,
        remoteBidOrigin == RemoteBidOrigin.P2P,
        arrivalTimestamp.orElseGet(timeProvider::getTimeInMillis));
  }

  @Override
  public void subscribeOperationAdded(
      final OperationAddedSubscriber<SignedExecutionPayloadBid> subscriber) {
    subscribers.subscribe(subscriber);
  }

  private SafeFuture<InternalValidationResult> validateAndAddBid(
      final SignedExecutionPayloadBid signedBid,
      final boolean fromNetwork,
      final UInt64 receivedAtMillis) {
    return executionPayloadBidGossipValidator
        .validateForGossip(signedBid, receivedAtMillis)
        .thenCompose(
            result -> {
              final InternalValidationResult gossipResult = result.gossipValidationResult();
              if (gossipResult.isAccept()) {
                addBid(signedBid);
              }
              processValidationResult(signedBid, fromNetwork, receivedAtMillis, gossipResult);
              if (!result.requiresLocalValidation() || !considerP2PBidsDuringBlockProduction) {
                return SafeFuture.completedFuture(gossipResult);
              }
              // Gossip ignored the bid before checking everything, so a bid found to be invalid by
              // the local validation is rejected to make sure its sender is penalised
              return validateForLocalUse(signedBid, receivedAtMillis)
                  .thenApply(
                      localResult ->
                          localResult
                              .filter(InternalValidationResult::isReject)
                              .orElse(gossipResult));
            });
  }

  /**
   * @return the local validation result, or empty when the bid was not validated
   */
  private SafeFuture<Optional<InternalValidationResult>> validateForLocalUse(
      final SignedExecutionPayloadBid signedBid, final UInt64 receivedAtMillis) {
    final ExecutionPayloadBid bid = signedBid.getMessage();
    return SafeFuture.of(
            () -> {
              if (!isProposerConnected(bid)) {
                return SafeFuture.completedFuture(Optional.<InternalValidationResult>empty());
              }
              // The allowance is taken before validating, so bids arriving while earlier ones are
              // still being validated can't exceed the limit
              if (!tryReserveLocalOnlyBid(bid)) {
                LOG.debug(
                    "Bid for slot {} from builder {} not considered for local block production: local-only bid limit of {} reached",
                    bid.getSlot(),
                    bid.getBuilderIndex(),
                    MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT);
                return SafeFuture.completedFuture(Optional.<InternalValidationResult>empty());
              }
              return SafeFuture.of(
                      () -> executionPayloadBidValidator.validate(signedBid, receivedAtMillis))
                  .whenException(__ -> releaseLocalOnlyBid(bid))
                  .thenApply(
                      result -> {
                        if (!result.isAccept()) {
                          releaseLocalOnlyBid(bid);
                        }
                        if (result.isAccept()) {
                          if (executionPayloadBidGossipValidator.isHigherThanHighestBid(bid)) {
                            addBid(signedBid);
                          }
                        } else if (result.isSaveForFuture()) {
                          addPendingBid(signedBid, receivedAtMillis, true);
                        } else {
                          LOG.debug(
                              "Bid for slot {} from builder {} did not pass validation for local block production: {}",
                              bid.getSlot(),
                              bid.getBuilderIndex(),
                              result);
                        }
                        return Optional.of(result);
                      });
            })
        .exceptionally(
            error -> {
              LOG.warn(
                  "Unable to validate bid for local block production at slot {} from builder {}",
                  bid.getSlot(),
                  bid.getBuilderIndex(),
                  error);
              return Optional.empty();
            });
  }

  private boolean tryReserveLocalOnlyBid(final ExecutionPayloadBid bid) {
    final AtomicBoolean reserved = new AtomicBoolean(false);
    localOnlyBidCountsBySlot
        .computeIfAbsent(bid.getSlot(), __ -> new ConcurrentHashMap<>())
        .compute(
            builderAndParent(bid),
            (__, count) -> {
              final int current = count == null ? 0 : count;
              if (current >= MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT) {
                return count;
              }
              reserved.set(true);
              return current + 1;
            });
    return reserved.get();
  }

  private void releaseLocalOnlyBid(final ExecutionPayloadBid bid) {
    final Map<BuilderAndParent, Integer> counts = localOnlyBidCountsBySlot.get(bid.getSlot());
    if (counts != null) {
      counts.computeIfPresent(builderAndParent(bid), (__, count) -> count > 1 ? count - 1 : null);
    }
  }

  private static BuilderAndParent builderAndParent(final ExecutionPayloadBid bid) {
    return new BuilderAndParent(
        bid.getBuilderIndex(), bid.getParentBlockRoot(), bid.getParentBlockHash());
  }

  private boolean isProposerConnected(final ExecutionPayloadBid bid) {
    return executionPayloadBidValidator
        .getProposerPreferences(bid)
        .map(
            preferences ->
                validatorIsConnectedProvider.isValidatorConnected(
                    preferences.getValidatorIndex().intValue(), bid.getSlot()))
        .orElse(false);
  }

  private void processValidationResult(
      final SignedExecutionPayloadBid signedBid,
      final boolean fromNetwork,
      final UInt64 receivedAtMillis,
      final InternalValidationResult result) {
    switch (result.code()) {
      case ACCEPT -> {
        receivedExecutionPayloadBidEventsChannelPublisher.onExecutionPayloadBidValidated(signedBid);
        subscribers.forEach(
            subscriber -> subscriber.onOperationAdded(signedBid, result, fromNetwork));
      }
      case SAVE_FOR_FUTURE -> {
        addPendingBid(signedBid, receivedAtMillis, false);
      }
      case REJECT, IGNORE ->
          LOG.debug(
              "Bid for slot {} from builder {} did not pass gossip validation: {}",
              signedBid.getMessage().getSlot(),
              signedBid.getMessage().getBuilderIndex(),
              result);
    }
  }

  private void addPendingBid(
      final SignedExecutionPayloadBid signedBid,
      final UInt64 receivedAtMillis,
      final boolean localOnly) {
    final ExecutionPayloadBid bid = signedBid.getMessage();
    final Optional<Bytes32> dependentRoot =
        forkChoiceStrategySupplier
            .get()
            .flatMap(
                strategy ->
                    ShufflingDependentRootUtil.getShufflingDependentRoot(
                        spec, strategy, bid.getParentBlockRoot(), bid.getSlot()));
    pendingExecutionPayloadBids.add(
        new PendingExecutionPayloadBid(signedBid, dependentRoot, receivedAtMillis, localOnly));
  }

  private void addBid(final SignedExecutionPayloadBid signedBid) {
    // no caching is needed if p2p bids are not needed for block production
    if (!considerP2PBidsDuringBlockProduction) {
      return;
    }
    final ExecutionPayloadBid bid = signedBid.getMessage();
    bidsBySlot
        .computeIfAbsent(bid.getSlot(), __ -> new ConcurrentHashMap<>())
        .merge(
            new BidCacheKey(builderAndParent(bid), bid.getOptionalInclusionListBits()),
            signedBid,
            (existing, incoming) ->
                incoming.getMessage().getValue().isGreaterThan(existing.getMessage().getValue())
                    ? incoming
                    : existing);
  }

  private void retryPendingBids(final Collection<PendingExecutionPayloadBid> pendingBids) {
    // Gossip validation accepts several bids from a builder for the same slot and parent, up to its
    // bid limit, as long as each one beats the highest bid seen. Retry the highest value bids first
    // so lower bids are ignored where possible, instead of being forwarded and using up the limit.
    // Deferred gossip was ignored by gossipsub, so accepted retries must be explicitly published.
    // Local-only deferrals must not re-enter gossip validation, even after seen-state eviction.
    pendingBids.stream()
        .sorted(Comparator.comparing(DefaultExecutionPayloadBidManager::bidValue).reversed())
        .forEach(
            pendingBid -> {
              final SafeFuture<?> validation =
                  pendingBid.localOnly()
                      ? validateForLocalUse(pendingBid.signedBid(), pendingBid.receivedAtMillis())
                      : validateAndAddBid(
                          pendingBid.signedBid(), false, pendingBid.receivedAtMillis());
              validation.finishError(LOG);
            });
  }

  private static UInt64 bidValue(final PendingExecutionPayloadBid pendingBid) {
    return pendingBid.signedBid().getMessage().getValue();
  }

  @Override
  public void onSlot(final UInt64 slot) {
    // bids are valid for the current and next slot, so anything below the current slot is stale
    bidsBySlot.headMap(slot, false).clear();
    localOnlyBidCountsBySlot.headMap(slot, false).clear();
    pendingExecutionPayloadBids.onSlot(slot);
    // PendingPool prunes historical items only once per epoch, so remove stale bids before retrying
    pendingExecutionPayloadBids.removeItemsMatching(
        pendingBid -> pendingBid.signedBid().getMessage().getSlot().isLessThan(slot));
    retryPendingBids(pendingExecutionPayloadBids.removeItemsMatching(__ -> true));
  }

  @Override
  public void onOperationAdded(
      final SignedProposerPreferences proposerPreferences,
      final InternalValidationResult validationStatus,
      final boolean fromNetwork) {
    final UInt64 proposalSlot = proposerPreferences.getMessage().getProposalSlot();
    retryPendingBids(
        pendingExecutionPayloadBids.removeItemsMatching(
            pendingExecutionPayloadBid ->
                pendingExecutionPayloadBid.signedBid().getMessage().getSlot().equals(proposalSlot)
                    && pendingExecutionPayloadBid
                        .dependentRoot()
                        .map(proposerPreferences.getMessage().getDependentRoot()::equals)
                        .orElse(true)));
  }

  @Override
  public void onBlockValidated(final SignedBeaconBlock block) {}

  @Override
  public void onBlockImported(final SignedBeaconBlock block, final boolean executionOptimistic) {
    executionPayloadBidCircuitBreaker.observeImportedBlock(block);
    retryPendingBids(pendingExecutionPayloadBids.removeItemsDependingOn(block.getRoot()));
  }

  @Override
  public void onExecutionPayloadValidated(final SignedExecutionPayloadEnvelope executionPayload) {}

  @Override
  public void onExecutionPayloadAvailable(final SignedExecutionPayloadEnvelope executionPayload) {}

  @Override
  public void onExecutionPayloadImported(
      final SignedExecutionPayloadEnvelope executionPayload, final boolean executionOptimistic) {
    retryPendingBids(
        pendingExecutionPayloadBids.removeItemsDependingOn(executionPayload.getBeaconBlockRoot()));
  }

  @Override
  public SafeFuture<BidForBlock> getBidForBlock(
      final Bytes32 parentRoot,
      final Bytes32 parentBlockHash,
      final BeaconState state,
      final SafeFuture<GetPayloadResponse> getPayloadResponseFuture,
      final BuilderConfig builderConfig,
      final BlockProductionPerformance blockProductionPerformance) {
    final UInt64 slot = state.getSlot();
    final SafeFuture<List<RemoteBid>> remoteBidFuture;
    final boolean circuitBreakerEngaged =
        executionPayloadBidCircuitBreaker.isEngaged(parentRoot, state);
    if (circuitBreakerEngaged) {
      LOG.info("Builder circuit breaker engaged for block at slot {}; self-building", slot);
      remoteBidFuture = SafeFuture.completedFuture(List.of());
    } else {
      // Remote bids include the bids retrieved from configured builders plus any valid p2p bids
      // received by block proposal time
      remoteBidFuture =
          builderBidFetcher
              .getBuilderBids(
                  state,
                  slot,
                  builderConfig,
                  parentBlockHash,
                  parentRoot,
                  blockProductionPerformance)
              .exceptionally(
                  error -> {
                    LOG.warn(
                        "Remote bid is unavailable for block at slot {}. Will proceed with the local bid instead.",
                        slot,
                        error);
                    return List.of();
                  });
    }

    final SafeFuture<Optional<GetPayloadResponse>> localBidFuture =
        getPayloadResponseFuture
            .thenApply(
                getPayloadResponse -> {
                  final Bytes32 localParentBlockHash =
                      getPayloadResponse.getExecutionPayload().getParentHash();
                  Preconditions.checkState(
                      localParentBlockHash.equals(parentBlockHash),
                      "Local execution payload parent hash %s does not match selected production parent execution hash %s for block at slot %s",
                      localParentBlockHash,
                      parentBlockHash,
                      slot);
                  return getPayloadResponse;
                })
            .thenApply(Optional::of)
            .exceptionally(
                error -> {
                  LOG.warn(
                      "Local execution payload is unavailable for block at slot {}. Will attempt to select a remote bid instead.",
                      slot,
                      error);
                  return Optional.empty();
                });

    return localBidFuture.thenCombine(
        remoteBidFuture,
        (maybePayload, builderBids) -> {
          final Optional<InclusionListBitViews> inclusionListBitViews =
              getInclusionListBitViews(state, parentRoot);
          final Optional<SszBitvector> allInclusionListBits =
              inclusionListBitViews.map(InclusionListBitViews::all);
          final Optional<SszBitvector> timelyInclusionListBits =
              inclusionListBitViews.map(InclusionListBitViews::timely);
          Optional<LocalBid> maybeLocalBid = Optional.empty();
          try {
            maybeLocalBid =
                maybePayload.map(
                    payload ->
                        new LocalBid(
                            createLocalSelfBuiltSignedBid(
                                payload, slot, parentRoot, allInclusionListBits),
                            payload.getExecutionPayloadValue(),
                            payload.getShouldOverrideBuilder()));
          } catch (final Exception error) {
            LOG.warn(
                "Local bid creation failed for slot {}; will attempt a remote bid", slot, error);
          }
          Optional<RemoteBid> maybeRemoteBid = Optional.empty();
          if (!circuitBreakerEngaged) {
            try {
              final Set<RemoteBid> p2pBids =
                  considerP2PBidsDuringBlockProduction
                      ? getP2PBidsForSlot(slot).stream()
                          .filter(bid -> isInclusive(bid, timelyInclusionListBits))
                          .collect(Collectors.toUnmodifiableSet())
                      : Collections.emptySet();
              final List<RemoteBid> inclusiveBuilderBids =
                  builderBids.stream()
                      .filter(bid -> isInclusive(bid, timelyInclusionListBits))
                      .toList();
              maybeRemoteBid =
                  bidSelector.selectBestRemoteBid(
                      p2pBids,
                      inclusiveBuilderBids,
                      parentRoot,
                      parentBlockHash,
                      state,
                      builderConfig);
            } catch (final Exception error) {
              LOG.warn("Remote bid selection failed for slot {}; self-building", slot, error);
            }
          }
          return bidSelector.selectBestBidForBlock(
              maybeLocalBid, maybeRemoteBid, builderConfig, slot);
        });
  }

  private Optional<InclusionListBitViews> getInclusionListBitViews(
      final BeaconState state, final Bytes32 parentRoot) {
    return spec.atSlot(state.getSlot())
        .getInclusionListUtil()
        .map(
            util -> {
              final SlotAndBlockRoot inclusionListKey =
                  ShufflingDependentRootUtil.getInclusionListKey(
                      spec, forkChoiceStrategySupplier.get(), parentRoot, state, state.getSlot());
              final var inclusionListCommittee =
                  util.getInclusionListCommittee(state, inclusionListKey.getSlot());
              return new InclusionListBitViews(
                  inclusionListStore.getInclusionListBits(
                      inclusionListCommittee, inclusionListKey, false),
                  inclusionListStore.getInclusionListBits(
                      inclusionListCommittee, inclusionListKey, true));
            });
  }

  private boolean isInclusive(final RemoteBid bid, final Optional<SszBitvector> localBits) {
    return localBits
        .map(
            bits ->
                spec.atSlot(bid.bid().getMessage().getSlot())
                    .getInclusionListUtil()
                    .map(util -> util.isInclusionListBitsInclusive(bid.bid().getMessage(), bits))
                    .orElse(false))
        .orElse(true);
  }

  private record InclusionListBitViews(SszBitvector all, SszBitvector timely) {}

  /**
   * P2P bids are scored solely by `bid.value`, the on-chain collateral commitment.
   * `bid.execution_payment` is ignored for p2p bids because there is no per-request
   * `max_execution_payment` negotiation over gossip.
   */
  @VisibleForTesting
  Set<RemoteBid> getP2PBidsForSlot(final UInt64 slot) {
    return bidsBySlot.getOrDefault(slot, Collections.emptyMap()).values().stream()
        .map(p2pBid -> new RemoteBid(p2pBid, p2pBid.getMessage().getValue(), Optional.empty()))
        .collect(Collectors.toUnmodifiableSet());
  }

  private SignedExecutionPayloadBid createLocalSelfBuiltSignedBid(
      final GetPayloadResponse getPayloadResponse,
      final UInt64 slot,
      final Bytes32 parentRoot,
      final Optional<SszBitvector> inclusionListBits) {
    final SpecVersion specVersion = spec.atSlot(slot);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(specVersion.getSchemaDefinitions());
    final ExecutionPayload executionPayload = getPayloadResponse.getExecutionPayload();
    final SszList<SszKZGCommitment> blobKzgCommitments =
        schemaDefinitions
            .getBlobKzgCommitmentsSchema()
            .createFromBlobsBundle(getPayloadResponse.getBlobsBundle().orElseThrow());
    final Bytes32 executionRequestsRoot =
        getPayloadResponse.getExecutionRequests().orElseThrow().hashTreeRoot();

    final ExecutionPayloadBid bid =
        schemaDefinitions.getExecutionPayloadBidSchema()
                instanceof ExecutionPayloadBidSchemaHeze hezeSchema
            ? hezeSchema.createLocalSelfBuiltBid(
                parentRoot,
                slot,
                executionPayload,
                blobKzgCommitments,
                executionRequestsRoot,
                inclusionListBits.orElseThrow(),
                getPayloadResponse.getOmissionClaims().orElseThrow().hashTreeRoot())
            : schemaDefinitions
                .getExecutionPayloadBidSchema()
                .createLocalSelfBuiltBid(
                    parentRoot, slot, executionPayload, blobKzgCommitments, executionRequestsRoot);
    // Using G2_POINT_AT_INFINITY as signature for self-builds
    return schemaDefinitions
        .getSignedExecutionPayloadBidSchema()
        .create(bid, BLSSignature.infinity());
  }

  private record BuilderAndParent(
      UInt64 builderIndex, Bytes32 parentBlockRoot, Bytes32 parentBlockHash) {}

  private record BidCacheKey(
      BuilderAndParent builderAndParent, Optional<SszBitvector> inclusionListBits) {}
}
