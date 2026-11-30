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

package tech.pegasys.teku.statetransition.validation;

import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;
import static tech.pegasys.teku.infrastructure.logging.Converter.gweiToEth;
import static tech.pegasys.teku.spec.config.Constants.HIGHEST_BID_SET_SIZE;
import static tech.pegasys.teku.spec.config.Constants.MAX_SLOTS_TO_TRACK_BUILDERS_BIDS;
import static tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidValidator.formatBidContext;
import static tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidValidator.ignoreBid;
import static tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidValidator.saveBidForFuture;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedMap;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.forkchoice.InclusionListStore;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.statetransition.execution.ProposerPreferencesManager;

public class ExecutionPayloadBidGossipValidator {
  private static final Logger LOG = LogManager.getLogger();

  private final GossipValidationHelper gossipValidationHelper;
  private final ProposerPreferencesManager proposerPreferencesManager;
  private final ExecutionPayloadBidValidator bidValidator;
  private final int minBidIncrementPercentage;
  private final Map<UInt64, Map<BuilderAndParent, UInt64>> executionPayloadBidCounts =
      LimitedMap.createSynchronizedLRU(MAX_SLOTS_TO_TRACK_BUILDERS_BIDS);
  private final Map<BidParent, UInt64> highestBids =
      LimitedMap.createSynchronizedLRU(HIGHEST_BID_SET_SIZE);

  private final InclusionListStore inclusionListStore;

  public ExecutionPayloadBidGossipValidator(
      final GossipValidationHelper gossipValidationHelper,
      final ProposerPreferencesManager proposerPreferencesManager,
      final ExecutionPayloadBidValidator bidValidator,
      final int minBidIncrementPercentage,
      final InclusionListStore inclusionListStore) {
    this.gossipValidationHelper = gossipValidationHelper;
    this.proposerPreferencesManager = proposerPreferencesManager;
    this.bidValidator = bidValidator;
    this.minBidIncrementPercentage = minBidIncrementPercentage;
    this.inclusionListStore = inclusionListStore;
  }

  /**
   * @param receivedAtMillis the time the bid was received. It decides whether the bid was received
   *     too early, so a bid is not judged by the time validation happens to run.
   */
  public SafeFuture<InternalValidationResult> validate(
      final SignedExecutionPayloadBid signedBid, final UInt64 receivedAtMillis) {
    return validateForGossip(signedBid, receivedAtMillis)
        .thenApply(ValidationResult::gossipValidationResult);
  }

  public SafeFuture<ValidationResult> validateForGossip(
      final SignedExecutionPayloadBid signedBid, final UInt64 receivedAtMillis) {
    final ExecutionPayloadBid bid = signedBid.getMessage();
    final BidParent bidParent =
        new BidParent(bid.getSlot(), bid.getParentBlockHash(), bid.getParentBlockRoot());

    // [IGNORE] This is the highest value bid seen for the slot and parent.
    final UInt64 existingBidValue = highestBids.get(bidParent);
    if (existingBidValue != null && bid.getValue().isLessThanOrEqualTo(existingBidValue)) {
      return completedFuture(notHigherBid(bid, existingBidValue));
    }

    final InternalValidationResult fieldsResult =
        bidValidator.validateBidFields(bid, receivedAtMillis);
    if (!fieldsResult.isAccept()) {
      return completedFuture(result(bid, fieldsResult));
    }

    // [IGNORE] The parent block root is known (may be queued until imported).
    final Optional<UInt64> maybeParentSlot =
        gossipValidationHelper.getSlotForBlockRoot(bid.getParentBlockRoot());
    if (maybeParentSlot.isEmpty()) {
      return completedFuture(result(bid, ExecutionPayloadBidValidator.unknownParent(bid)));
    }
    final UInt64 parentSlot = maybeParentSlot.get();
    final InternalValidationResult parentResult = bidValidator.validateParentSlot(bid, parentSlot);
    if (!parentResult.isAccept()) {
      return completedFuture(result(bid, parentResult));
    }

    // [IGNORE] Matching proposer preferences have been seen.
    final Optional<Bytes32> dependentRoot =
        gossipValidationHelper.getShufflingDependentRoot(bid.getParentBlockRoot(), bid.getSlot());
    if (dependentRoot.isEmpty()) {
      return completedFuture(
          result(
              bid,
              saveBidForFuture(
                  bid, "shuffling dependent root is unavailable; saving for future processing")));
    }
    final Optional<ProposerPreferences> preferences =
        proposerPreferencesManager.getProposerPreferences(bid.getSlot(), dependentRoot.get());
    if (preferences.isEmpty()) {
      return completedFuture(result(bid, ExecutionPayloadBidValidator.missingPreferences(bid)));
    }

    // Gossip requires the configured minimum increment, not just a higher value.
    if (existingBidValue != null
        && bid.getValue().isLessThan(calculateMinimumRequiredBid(existingBidValue))) {
      return completedFuture(belowMinimumIncrement(bid, existingBidValue));
    }

    final InternalValidationResult feeRecipientResult =
        bidValidator.validateFeeRecipient(bid, preferences.get());
    if (!feeRecipientResult.isAccept()) {
      return completedFuture(result(bid, feeRecipientResult));
    }
    final Optional<UInt64> parentGasLimit =
        gossipValidationHelper.getGasLimitForExecutionPayload(
            bid.getParentBlockRoot(), bid.getParentBlockHash());
    if (parentGasLimit.isEmpty()) {
      return completedFuture(result(bid, ExecutionPayloadBidValidator.unknownParentGasLimit(bid)));
    }
    final InternalValidationResult gasLimitResult =
        bidValidator.validateGasLimit(bid, preferences.get(), parentGasLimit.get());
    if (!gasLimitResult.isAccept()) {
      return completedFuture(result(bid, gasLimitResult));
    }
    final InternalValidationResult headResult = bidValidator.validateHead(bid);
    if (!headResult.isAccept()) {
      return completedFuture(result(bid, headResult));
    }

    return gossipValidationHelper
        .getParentStateInBlockEpoch(parentSlot, bid.getParentBlockRoot(), bid.getSlot())
        .thenApply(
            maybeState -> {
              if (maybeState.isEmpty()) {
                return result(
                    bid, ExecutionPayloadBidValidator.unknownParentState(bid, parentSlot));
              }
              final BeaconState state = maybeState.get();

              // The head may have changed while retrieving the state.
              final InternalValidationResult updatedHeadResult = bidValidator.validateHead(bid);
              if (!updatedHeadResult.isAccept()) {
                return result(bid, updatedHeadResult);
              }
              final InternalValidationResult builderResult =
                  bidValidator.validateBuilder(bid, state);
              if (!builderResult.isAccept()) {
                return result(bid, builderResult);
              }

              // [IGNORE] The builder has not reached its bid limit for this slot and parent.
              final BuilderAndParent builderAndParent =
                  new BuilderAndParent(
                      bid.getBuilderIndex(), bid.getParentBlockHash(), bid.getParentBlockRoot());
              final UInt64 bidLimit =
                  gossipValidationHelper.getBuilderBidLimit(
                      bid.getBuilderIndex(), state, bid.getSlot());
              if (getBidCount(bid.getSlot(), builderAndParent).isGreaterThanOrEqualTo(bidLimit)) {
                return bidLimitReached(bid, bidLimit);
              }

              final InternalValidationResult balanceResult =
                  bidValidator.validateBuilderBalance(bid, state);
              if (!balanceResult.isAccept()) {
                return result(bid, balanceResult);
              }
              final InternalValidationResult parentPayloadResult =
                  bidValidator.validateParentPayload(bid, state, parentSlot);
              if (!parentPayloadResult.isAccept()) {
                return result(bid, parentPayloadResult);
              }
              final InternalValidationResult inclusionListResult =
                  bidValidator.validateInclusionListBits(bid, state, inclusionListStore);
              if (!inclusionListResult.isAccept()) {
                return result(bid, inclusionListResult);
              }
              final InternalValidationResult signatureResult =
                  bidValidator.validateSignature(signedBid, state);
              if (!signatureResult.isAccept()) {
                return result(bid, signatureResult);
              }

              final AtomicReference<ValidationResult> ignored = new AtomicReference<>();
              highestBids.compute(
                  bidParent,
                  (key, existingValue) -> {
                    // Limit checks and seen-state updates are atomic for this slot and parent.
                    if (existingValue != null
                        && bid.getValue().isLessThanOrEqualTo(existingValue)) {
                      ignored.set(notHigherBid(bid, existingValue));
                      return existingValue;
                    }
                    if (getBidCount(bid.getSlot(), builderAndParent)
                        .isGreaterThanOrEqualTo(bidLimit)) {
                      ignored.set(bidLimitReached(bid, bidLimit));
                      return existingValue;
                    }
                    if (existingValue != null
                        && bid.getValue().isLessThan(calculateMinimumRequiredBid(existingValue))) {
                      ignored.set(belowMinimumIncrement(bid, existingValue));
                      return existingValue;
                    }
                    executionPayloadBidCounts
                        .computeIfAbsent(bid.getSlot(), __ -> new ConcurrentHashMap<>())
                        .merge(builderAndParent, UInt64.ONE, UInt64::plus);
                    return bid.getValue();
                  });
              return Optional.ofNullable(ignored.get()).orElseGet(() -> result(bid, ACCEPT));
            });
  }

  public boolean isHigherThanHighestBid(final ExecutionPayloadBid bid) {
    final UInt64 highest =
        highestBids.get(
            new BidParent(bid.getSlot(), bid.getParentBlockHash(), bid.getParentBlockRoot()));
    return highest == null || bid.getValue().isGreaterThan(highest);
  }

  private UInt64 getBidCount(final UInt64 slot, final BuilderAndParent builderAndParent) {
    return executionPayloadBidCounts
        .getOrDefault(slot, Map.of())
        .getOrDefault(builderAndParent, UInt64.ZERO);
  }

  private ValidationResult notHigherBid(final ExecutionPayloadBid bid, final UInt64 highest) {
    return result(
        bid,
        ignoreBid(bid, "value is not higher than current highest of %s ETH", gweiToEth(highest)));
  }

  private ValidationResult belowMinimumIncrement(
      final ExecutionPayloadBid bid, final UInt64 highest) {
    return result(
        bid,
        ignoreBid(
            bid,
            "does not meet minimum increment threshold (%s%%); current highest is %s ETH and minimum required is %s ETH",
            minBidIncrementPercentage,
            gweiToEth(highest),
            gweiToEth(calculateMinimumRequiredBid(highest))),
        true);
  }

  private ValidationResult bidLimitReached(final ExecutionPayloadBid bid, final UInt64 bidLimit) {
    return result(
        bid,
        ignoreBid(
            bid,
            "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
            bidLimit,
            bid.getSlot(),
            bid.getParentBlockHash(),
            bid.getParentBlockRoot()),
        true);
  }

  private ValidationResult result(
      final ExecutionPayloadBid bid, final InternalValidationResult gossipResult) {
    return result(bid, gossipResult, false);
  }

  private ValidationResult result(
      final ExecutionPayloadBid bid,
      final InternalValidationResult gossipResult,
      final boolean requiresLocalValidation) {
    if (gossipResult.isAccept()) {
      LOG.trace(
          "ExecutionPayloadBid Gossip Validation Result: ACCEPT, context: {}",
          formatBidContext(bid));
    } else {
      LOG.trace(
          "ExecutionPayloadBid Gossip Validation Result: {}, reason: {}",
          gossipResult.code(),
          gossipResult.getDescription().orElse(""));
    }
    return new ValidationResult(gossipResult, requiresLocalValidation);
  }

  private UInt64 calculateMinimumRequiredBid(final UInt64 currentHighestBid) {
    final UInt64 increment = currentHighestBid.times(minBidIncrementPercentage).dividedBy(100);
    return currentHighestBid.plus(increment.max(UInt64.ONE));
  }

  public static boolean isGasLimitTargetCompatible(
      final UInt64 parentGasLimit, final UInt64 gasLimit, final UInt64 targetGasLimit) {
    return ExecutionPayloadBidValidator.isGasLimitTargetCompatible(
        parentGasLimit, gasLimit, targetGasLimit);
  }

  /** Only quota/increment ignores may proceed to a separate local validation. */
  public record ValidationResult(
      InternalValidationResult gossipValidationResult, boolean requiresLocalValidation) {}

  record BuilderAndParent(UInt64 builderIndex, Bytes32 parentBlockHash, Bytes32 parentBlockRoot) {}

  record BidParent(UInt64 slot, Bytes32 parentBlockHash, Bytes32 parentBlockRoot) {}
}
