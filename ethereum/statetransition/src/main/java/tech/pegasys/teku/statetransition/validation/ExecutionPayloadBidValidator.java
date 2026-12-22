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
import static tech.pegasys.teku.spec.config.SpecConfigGloas.PAYLOAD_BUILDER_VERSION;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ignore;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.reject;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.saveForFuture;

import com.google.errorprone.annotations.FormatMethod;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionRequestsGloas;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.statetransition.execution.ProposerPreferencesManager;

/** Read-only bid validity checks shared by gossip and local block production. */
public class ExecutionPayloadBidValidator {
  private final Spec spec;
  private final GossipValidationHelper gossipValidationHelper;
  private final ProposerPreferencesManager proposerPreferencesManager;
  private final SigningRootUtil signingRootUtil;

  public ExecutionPayloadBidValidator(
      final Spec spec,
      final GossipValidationHelper gossipValidationHelper,
      final ProposerPreferencesManager proposerPreferencesManager) {
    this.spec = spec;
    this.gossipValidationHelper = gossipValidationHelper;
    this.proposerPreferencesManager = proposerPreferencesManager;
    signingRootUtil = new SigningRootUtil(spec);
  }

  public Optional<ProposerPreferences> getProposerPreferences(final ExecutionPayloadBid bid) {
    return gossipValidationHelper
        .getShufflingDependentRoot(bid.getParentBlockRoot(), bid.getSlot())
        .flatMap(
            dependentRoot ->
                proposerPreferencesManager.getProposerPreferences(bid.getSlot(), dependentRoot));
  }

  public SafeFuture<InternalValidationResult> validate(
      final SignedExecutionPayloadBid signedBid, final UInt64 receivedAtMillis) {
    final ExecutionPayloadBid bid = signedBid.getMessage();
    final InternalValidationResult fieldsResult = validateBidFields(bid, receivedAtMillis);
    if (!fieldsResult.isAccept()) {
      return completedFuture(fieldsResult);
    }
    final Optional<UInt64> parentSlot =
        gossipValidationHelper.getSlotForBlockRoot(bid.getParentBlockRoot());
    if (parentSlot.isEmpty()) {
      return completedFuture(unknownParent(bid));
    }
    final InternalValidationResult parentResult = validateParentSlot(bid, parentSlot.get());
    if (!parentResult.isAccept()) {
      return completedFuture(parentResult);
    }
    final Optional<ProposerPreferences> preferences = getProposerPreferences(bid);
    if (preferences.isEmpty()) {
      return completedFuture(missingPreferences(bid));
    }
    final InternalValidationResult feeRecipientResult =
        validateFeeRecipient(bid, preferences.get());
    if (!feeRecipientResult.isAccept()) {
      return completedFuture(feeRecipientResult);
    }
    final Optional<UInt64> parentGasLimit =
        gossipValidationHelper.getGasLimitForExecutionPayload(
            bid.getParentBlockRoot(), bid.getParentBlockHash());
    if (parentGasLimit.isEmpty()) {
      return completedFuture(unknownParentGasLimit(bid));
    }
    final InternalValidationResult gasLimitResult =
        validateGasLimit(bid, preferences.get(), parentGasLimit.get());
    if (!gasLimitResult.isAccept()) {
      return completedFuture(gasLimitResult);
    }
    final InternalValidationResult headResult = validateHead(bid);
    if (!headResult.isAccept()) {
      return completedFuture(headResult);
    }
    return gossipValidationHelper
        .getParentStateInBlockEpoch(parentSlot.get(), bid.getParentBlockRoot(), bid.getSlot())
        .thenApply(
            maybeState -> {
              if (maybeState.isEmpty()) {
                return unknownParentState(bid, parentSlot.get());
              }
              final BeaconState state = maybeState.get();
              final InternalValidationResult updatedHeadResult = validateHead(bid);
              if (!updatedHeadResult.isAccept()) {
                return updatedHeadResult;
              }
              final InternalValidationResult builderResult = validateBuilder(bid, state);
              if (!builderResult.isAccept()) {
                return builderResult;
              }
              final InternalValidationResult balanceResult = validateBuilderBalance(bid, state);
              if (!balanceResult.isAccept()) {
                return balanceResult;
              }
              final InternalValidationResult parentPayloadResult =
                  validateParentPayload(bid, state, parentSlot.get());
              if (!parentPayloadResult.isAccept()) {
                return parentPayloadResult;
              }
              return validateSignature(signedBid, state);
            });
  }

  InternalValidationResult validateBidFields(
      final ExecutionPayloadBid bid, final UInt64 receivedAtMillis) {
    if (!gossipValidationHelper.isSlotCurrentOrNext(bid.getSlot())) {
      return ignoreBid(bid, "must be for current or next slot but was for slot %s", bid.getSlot());
    }
    if (!gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(
        bid.getSlot(), receivedAtMillis)) {
      return ignoreBid(
          bid, "received before the payload attestation deadline of the previous slot");
    }
    if (!bid.getExecutionPayment().isZero()) {
      return rejectBid(bid, "execution payment should be 0 but was %s", bid.getExecutionPayment());
    }
    if (bid.getBlockHash().equals(bid.getParentBlockHash())) {
      return rejectBid(bid, "block hash and parent block hash are the same");
    }
    final Optional<Integer> maxBlobs = spec.getMaxBlobsPerBlockAtSlot(bid.getSlot());
    if (maxBlobs.isPresent() && bid.getBlobKzgCommitments().size() > maxBlobs.get()) {
      return rejectBid(
          bid,
          "has %s blob kzg commitments which exceeds the maximum of %s for the slot",
          bid.getBlobKzgCommitments().size(),
          maxBlobs.get());
    }
    return ACCEPT;
  }

  InternalValidationResult validateParentSlot(
      final ExecutionPayloadBid bid, final UInt64 parentSlot) {
    if (!bid.getSlot().isGreaterThan(parentSlot)) {
      return rejectBid(
          bid, "slot %s is not greater than parent block slot %s", bid.getSlot(), parentSlot);
    }
    if (!gossipValidationHelper.isWithinParentProposerLookahead(bid.getSlot(), parentSlot)) {
      return ignoreBid(bid, "bid's slot is past the parent's proposer lookahead");
    }
    return ACCEPT;
  }

  InternalValidationResult validateFeeRecipient(
      final ExecutionPayloadBid bid, final ProposerPreferences preferences) {
    if (!bid.getFeeRecipient().equals(preferences.getFeeRecipient())) {
      return ignoreBid(
          bid,
          "fee recipient %s does not match proposer preferences fee recipient %s",
          bid.getFeeRecipient(),
          preferences.getFeeRecipient());
    }
    return ACCEPT;
  }

  InternalValidationResult validateGasLimit(
      final ExecutionPayloadBid bid,
      final ProposerPreferences preferences,
      final UInt64 parentGasLimit) {
    if (!isGasLimitTargetCompatible(
        parentGasLimit, bid.getGasLimit(), preferences.getTargetGasLimit())) {
      return ignoreBid(
          bid,
          "gas limit %s is not compatible with parent gas limit %s and proposer preferences target gas limit %s",
          bid.getGasLimit(),
          parentGasLimit,
          preferences.getTargetGasLimit());
    }
    return ACCEPT;
  }

  InternalValidationResult validateHead(final ExecutionPayloadBid bid) {
    if (!gossipValidationHelper.isBidCompatibleWithHead(bid)) {
      return ignoreBid(
          bid,
          "is not compatible with the current head branch (parent block hash %s, parent block root %s)",
          bid.getParentBlockHash(),
          bid.getParentBlockRoot());
    }
    return ACCEPT;
  }

  InternalValidationResult validateBuilder(final ExecutionPayloadBid bid, final BeaconState state) {
    final Bytes32 expectedRandao =
        gossipValidationHelper.getRandaoMixForCurrentEpoch(state, bid.getSlot());
    if (!bid.getPrevRandao().equals(expectedRandao)) {
      return rejectBid(
          bid,
          "prev randao %s does not match expected RANDAO mix %s",
          bid.getPrevRandao(),
          expectedRandao);
    }
    final SszList<Builder> builders = BeaconStateGloas.required(state).getBuilders();
    if (bid.getBuilderIndex().isGreaterThanOrEqualTo(builders.size())) {
      return rejectBid(
          bid,
          "builder index %s is out of range for the %s builders in the state",
          bid.getBuilderIndex(),
          builders.size());
    }
    if (!gossipValidationHelper.isActiveBuilder(bid.getBuilderIndex(), state, bid.getSlot())) {
      return rejectBid(
          bid, "builder index %s is not valid, active, and non-slashed", bid.getBuilderIndex());
    }
    final int version = builders.get(bid.getBuilderIndex().intValue()).getVersion();
    if (version != PAYLOAD_BUILDER_VERSION) {
      return rejectBid(
          bid,
          "builder index %s has version %s but only payload builder version %s may bid",
          bid.getBuilderIndex(),
          version,
          PAYLOAD_BUILDER_VERSION);
    }
    return ACCEPT;
  }

  InternalValidationResult validateBuilderBalance(
      final ExecutionPayloadBid bid, final BeaconState state) {
    if (!gossipValidationHelper.builderHasEnoughBalanceForBid(
        bid.getValue(), bid.getBuilderIndex(), state, bid.getSlot())) {
      return ignoreBid(bid, "value exceeds the builder's excess balance");
    }
    return ACCEPT;
  }

  InternalValidationResult validateParentPayload(
      final ExecutionPayloadBid bid, final BeaconState state, final UInt64 parentSlot) {
    final BeaconStateGloas gloas = BeaconStateGloas.required(state);
    if (bid.getParentBlockHash().equals(gloas.getLatestExecutionPayloadBid().getBlockHash())
        && spec.isExecutionPayloadEnvelopeAvailableAtSlot(parentSlot)) {
      final Optional<SignedExecutionPayloadEnvelope> parentPayload =
          gossipValidationHelper.getRecentlyImportedExecutionPayload(bid.getParentBlockRoot());
      if (parentPayload.isEmpty()) {
        return saveBidForFuture(
            bid, "parent execution payload is unavailable. Saving for future processing");
      }
      final Builder builder = gloas.getBuilders().get(bid.getBuilderIndex().intValue());
      if (exitsBuilder(parentPayload.get().getMessage().getExecutionRequests(), builder)) {
        return ignoreBid(bid, "parent payload may exit builder %s", bid.getBuilderIndex());
      }
    }
    return ACCEPT;
  }

  /**
   * Whether the parent payload's execution requests carry an exit request for the builder. Block
   * processing applies them before the bid, so such a builder is no longer active when its bid is
   * processed. The exit is a no-op if the builder still has a pending balance to withdraw, which is
   * not checked here.
   */
  public static boolean exitsBuilder(
      final ExecutionRequests parentExecutionRequests, final Builder builder) {
    // PQ's requests add lists to Gloas's, so they are not ExecutionRequestsGloas
    final List<BuilderExitRequest> builderExits =
        parentExecutionRequests
            .toVersionPq()
            .map(ExecutionRequestsPq::getBuilderExits)
            .orElseGet(
                () -> ExecutionRequestsGloas.required(parentExecutionRequests).getBuilderExits());
    return builderExits.stream()
        .anyMatch(
            request ->
                isExitRequestForBuilder(request, builder)
                    && request
                        .getSourceAddress()
                        .getWrappedBytes()
                        .equals(builder.getExecutionAddress().getWrappedBytes()));
  }

  /** An Izar request names an Izar builder by {@code XMSS_DEPOSIT_PREFIX + builder.pubkey}. */
  private static boolean isExitRequestForBuilder(
      final BuilderExitRequest request, final Builder builder) {
    if (builder instanceof BuilderPq) {
      final Bytes48 pubkey = request.getPubkey().toBytesCompressed();
      return !PredicatesPq.isLegacyPubkey(pubkey)
          && MiscHelpersPq.computeRequestXmssPubkey(pubkey).equals(builder.getXmssPublicKey());
    }
    return request.getPubkey().equals(builder.getPublicKey());
  }

  InternalValidationResult validateSignature(
      final SignedExecutionPayloadBid signedBid, final BeaconState state) {
    final Bytes signingRoot =
        signingRootUtil.signingRootForSignExecutionPayloadBid(
            signedBid.getMessage(), state.getForkInfo());
    final boolean isSignatureValid =
        signedBid.isXmssSigned()
            // PQ: verify_execution_payload_bid_signature checks an XMSS signature
            ? gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                signingRoot,
                signedBid.getMessage().getBuilderIndex(),
                signedBid.getXmssSignature(),
                state)
            : gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
                signingRoot,
                signedBid.getMessage().getBuilderIndex(),
                signedBid.getSignature(),
                state);
    if (!isSignatureValid) {
      return rejectBid(signedBid.getMessage(), "invalid execution payload bid signature");
    }
    return ACCEPT;
  }

  static InternalValidationResult unknownParent(final ExecutionPayloadBid bid) {
    return saveBidForFuture(
        bid,
        "parent block with root %s is unknown; saving for future processing",
        bid.getParentBlockRoot());
  }

  static InternalValidationResult missingPreferences(final ExecutionPayloadBid bid) {
    return saveBidForFuture(bid, "no proposer preferences available; saving for future processing");
  }

  static InternalValidationResult unknownParentGasLimit(final ExecutionPayloadBid bid) {
    return saveBidForFuture(
        bid,
        "parent execution payload gas limit is unavailable for parent block hash %s; saving for future processing",
        bid.getParentBlockHash());
  }

  static InternalValidationResult unknownParentState(
      final ExecutionPayloadBid bid, final UInt64 parentSlot) {
    return saveBidForFuture(
        bid,
        "state for parent block root %s at slot %s is unavailable; saving for future processing",
        bid.getParentBlockRoot(),
        parentSlot);
  }

  @FormatMethod
  static InternalValidationResult ignoreBid(
      final ExecutionPayloadBid bid, final String template, final Object... args) {
    return ignore("%s", formatBidMessage(bid, template, args));
  }

  @FormatMethod
  private static InternalValidationResult rejectBid(
      final ExecutionPayloadBid bid, final String template, final Object... args) {
    return reject("%s", formatBidMessage(bid, template, args));
  }

  @FormatMethod
  static InternalValidationResult saveBidForFuture(
      final ExecutionPayloadBid bid, final String template, final Object... args) {
    return saveForFuture("%s", formatBidMessage(bid, template, args));
  }

  @FormatMethod
  private static String formatBidMessage(
      final ExecutionPayloadBid bid, final String template, final Object... args) {
    return String.format("%s: %s", formatBidContext(bid), String.format(template, args));
  }

  static String formatBidContext(final ExecutionPayloadBid bid) {
    return String.format(
        "Execution payload bid (builder index %s, slot %s, value %s ETH)",
        bid.getBuilderIndex(), bid.getSlot(), gweiToEth(bid.getValue()));
  }

  public static boolean isGasLimitTargetCompatible(
      final UInt64 parentGasLimit, final UInt64 gasLimit, final UInt64 targetGasLimit) {
    final UInt64 maxDifference = parentGasLimit.dividedBy(1024).max(UInt64.ONE).minus(UInt64.ONE);
    final UInt64 minimum = parentGasLimit.minus(maxDifference);
    final UInt64 maximum = parentGasLimit.plus(maxDifference);
    if (targetGasLimit.isGreaterThanOrEqualTo(minimum)
        && targetGasLimit.isLessThanOrEqualTo(maximum)) {
      return gasLimit.equals(targetGasLimit);
    }
    return gasLimit.equals(targetGasLimit.isGreaterThan(maximum) ? maximum : minimum);
  }
}
