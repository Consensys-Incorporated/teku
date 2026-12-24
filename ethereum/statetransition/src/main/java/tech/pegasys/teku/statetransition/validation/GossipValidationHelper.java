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

import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;
import static tech.pegasys.teku.spec.constants.EthConstants.ETH_TO_GWEI;

import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.bls.BLS;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.forkchoice.ProtoNodeData;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyStore;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateAccessors;
import tech.pegasys.teku.spec.logic.common.util.AttestationUtil;
import tech.pegasys.teku.spec.logic.common.util.AttestationValidationResult;
import tech.pegasys.teku.spec.logic.common.util.DataColumnSidecarUtil;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.statetransition.util.ShufflingDependentRootUtil;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

public class GossipValidationHelper {

  private final Spec spec;
  private final TimeProvider timeProvider;
  private final RecentChainData recentChainData;
  private final int maxOffsetTimeInMillis;
  private final AttestationStateSelector attestationStateSelector;

  public GossipValidationHelper(
      final Spec spec,
      final TimeProvider timeProvider,
      final RecentChainData recentChainData,
      final MetricsSystem metricsSystem) {
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.recentChainData = recentChainData;
    this.maxOffsetTimeInMillis = spec.getNetworkingConfig().getMaximumGossipClockDisparity();
    this.attestationStateSelector =
        new AttestationStateSelector(spec, recentChainData, metricsSystem);
  }

  public boolean isSlotFinalized(final UInt64 slot) {
    final UInt64 finalizedSlot =
        recentChainData.getStore().getFinalizedCheckpoint().getEpochStartSlot(spec);
    return slot.isLessThanOrEqualTo(finalizedSlot);
  }

  public boolean isBeforeFinalizedSlot(final UInt64 slot) {
    final UInt64 finalizedSlot =
        recentChainData.getStore().getFinalizedCheckpoint().getEpochStartSlot(spec);
    return slot.isLessThan(finalizedSlot);
  }

  public boolean isSlotFromFuture(final UInt64 slot) {
    return slot.isGreaterThan(getMaxCurrentSlot());
  }

  /** Returns the current slot with a MAXIMUM_GOSSIP_CLOCK_DISPARITY allowance. */
  public UInt64 getMaxCurrentSlot() {
    final UInt64 maxTime = getCurrentTimeMillis().plus(maxOffsetTimeInMillis);
    return spec.getCurrentSlotFromTimeMillis(maxTime, recentChainData.getGenesisTimeMillis());
  }

  /**
   * Returns true when the proposer for {@code proposalSlot} is known, which happens once the
   * lookahead epoch has started.
   */
  public boolean isWithinProposerLookahead(final UInt64 proposalSlot) {
    final int minSeedLookahead = spec.atSlot(proposalSlot).getConfig().getMinSeedLookahead();
    final UInt64 lookaheadEpoch =
        spec.computeEpochAtSlot(proposalSlot).minusMinZero(minSeedLookahead);
    final UInt64 lookaheadEpochStartSlot = spec.computeStartSlotAtEpoch(lookaheadEpoch);
    return !isSlotFromFuture(lookaheadEpochStartSlot);
  }

  /** Returns true when the proposal slot is within the parent block's proposer lookahead. */
  public boolean isWithinParentProposerLookahead(
      final UInt64 proposalSlot, final UInt64 parentBlockSlot) {
    final UInt64 proposalEpoch = spec.computeEpochAtSlot(proposalSlot);
    final UInt64 parentEpoch = spec.computeEpochAtSlot(parentBlockSlot);
    final int minSeedLookahead = spec.getSpecConfig(proposalEpoch).getMinSeedLookahead();
    return proposalEpoch.isLessThanOrEqualTo(parentEpoch.plus(minSeedLookahead));
  }

  public boolean isEpochFromFuture(final UInt64 epoch) {
    return epoch.isGreaterThan(spec.computeEpochAtSlot(getMaxCurrentSlot()));
  }

  public boolean hasSlotStarted(final UInt64 slot) {
    // Also prevents overflow when converting an extreme future slot to milliseconds.
    if (isSlotFromFuture(slot)) {
      return false;
    }

    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis());
    return getCurrentTimeMillis().isGreaterThan(slotStartTimeMillis.plus(maxOffsetTimeInMillis));
  }

  public boolean isSlotCurrent(final UInt64 slot) {
    // Also prevents overflow when converting an extreme future slot to milliseconds.
    if (isSlotFromFuture(slot)) {
      return false;
    }

    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis());
    final UInt64 slotEndTimeMillis = slotStartTimeMillis.plus(spec.getSlotDurationMillis(slot));
    final UInt64 currentTimeMillis = getCurrentTimeMillis();

    return currentTimeMillis.isGreaterThanOrEqualTo(
            slotStartTimeMillis.minusMinZero(maxOffsetTimeInMillis))
        && currentTimeMillis.isLessThanOrEqualTo(slotEndTimeMillis.plus(maxOffsetTimeInMillis));
  }

  public boolean isSignatureValidWithRespectToBuilderIndex(
      final Bytes signingRoot,
      final UInt64 builderIndex,
      final BLSSignature signature,
      final BeaconState state) {
    if (builderIndex.equals(BUILDER_INDEX_SELF_BUILD)) {
      return isSignatureValidWithRespectToProposerIndex(
          signingRoot, state.getLatestBlockHeader().getProposerIndex(), signature, state);
    }
    return spec.getBuilderPubKey(state, builderIndex)
        .map(publicKey -> BLS.verify(publicKey, signingRoot, signature))
        .orElse(false);
  }

  /**
   * PQ's xmss_verify with the XMSS key of the validator at {@code validatorIndex} in {@code state}.
   * False for an index out of range or a validator without an XMSS key.
   */
  public boolean isXmssSignatureValidWithRespectToValidatorIndex(
      final Bytes signingRoot,
      final UInt64 validatorIndex,
      final XmssSignature signature,
      final BeaconState state) {
    return getValidatorXmssPublicKey(state, validatorIndex)
        .map(publicKey -> verifyXmss(publicKey, signingRoot, signature, state))
        .orElse(false);
  }

  /**
   * As {@link #isXmssSignatureValidWithRespectToValidatorIndex}, for a builder. A self-built
   * message is signed by the proposer of the state's latest block header.
   */
  public boolean isXmssSignatureValidWithRespectToBuilderIndex(
      final Bytes signingRoot,
      final UInt64 builderIndex,
      final XmssSignature signature,
      final BeaconState state) {
    if (builderIndex.equals(BUILDER_INDEX_SELF_BUILD)) {
      return isXmssSignatureValidWithRespectToValidatorIndex(
          signingRoot, state.getLatestBlockHeader().getProposerIndex(), signature, state);
    }
    return state
        .toVersionGloas()
        .filter(stateGloas -> builderIndex.isLessThan(stateGloas.getBuilders().size()))
        .map(stateGloas -> stateGloas.getBuilders().get(builderIndex.intValue()))
        .filter(BuilderPq.class::isInstance)
        .map(builder -> verifyXmss(builder.getXmssPublicKey(), signingRoot, signature, state))
        .orElse(false);
  }

  /** The XMSS key of the validator at {@code validatorIndex}, if {@code state} has one. */
  public Optional<XmssPublicKey> getValidatorXmssPublicKey(
      final BeaconState state, final UInt64 validatorIndex) {
    if (validatorIndex.isGreaterThanOrEqualTo(state.getValidators().size())) {
      return Optional.empty();
    }
    final Validator validator = state.getValidators().get(validatorIndex.intValue());
    return validator instanceof ValidatorPq
        ? Optional.of(validator.getXmssPublicKey())
        : Optional.empty();
  }

  /**
   * has_valid_signature_counts: whether a PQ block carries no more signatures than block processing
   * accepts. Blocks before PQ have no such limit.
   */
  public boolean hasValidSignatureCounts(final BeaconBlock block) {
    return block
        .getBody()
        .toVersionPq()
        .map(
            body ->
                BeaconStateAccessorsPq.required(spec.atSlot(block.getSlot()).beaconStateAccessors())
                    .hasValidSignatureCounts(body))
        .orElse(true);
  }

  /**
   * Izar's beacon_block topic: whether each attestation has one signature for each set aggregation
   * bit, and each indexed attestation of an attester slashing one for each attesting index.
   * has_valid_signature_counts counts attesters, not signatures. Blocks before Izar pass.
   */
  public boolean hasOneSignaturePerAttester(final BeaconBlock block) {
    final Optional<BeaconBlockBodyPq> maybeBody = block.getBody().toVersionPq();
    if (maybeBody.isEmpty()) {
      return true;
    }
    final BeaconBlockBodyPq body = maybeBody.get();
    for (final Attestation attestation : body.getAttestations()) {
      if (attestation.getXmssSignatureCount() != attestation.getAggregationBits().getBitCount()) {
        return false;
      }
    }
    for (final AttesterSlashing attesterSlashing : body.getAttesterSlashings()) {
      if (!hasOneSignaturePerIndex(attesterSlashing.getAttestation1())
          || !hasOneSignaturePerIndex(attesterSlashing.getAttestation2())) {
        return false;
      }
    }
    return true;
  }

  private static boolean hasOneSignaturePerIndex(final IndexedAttestation indexedAttestation) {
    return indexedAttestation.getXmssSignatureCount()
        == indexedAttestation.getAttestingIndices().size();
  }

  private boolean verifyXmss(
      final XmssPublicKey publicKey,
      final Bytes signingRoot,
      final XmssSignature signature,
      final BeaconState state) {
    return spec.atSlot(state.getSlot())
        .getConfig()
        .getXmssSignatureVerifier()
        .verify(publicKey, signingRoot, signature);
  }

  public boolean isSignatureValidWithRespectToProposerIndex(
      final Bytes signingRoot,
      final UInt64 proposerIndex,
      final BLSSignature signature,
      final BeaconState state) {
    return spec.getValidatorPubKey(state, proposerIndex)
        .map(publicKey -> BLS.verify(publicKey, signingRoot, signature))
        .orElse(false);
  }

  public boolean isSignatureValidWithRespectToProposerIndex(
      final DataColumnSidecarUtil.SignatureVerificationData signatureVerificationData) {
    return isSignatureValidWithRespectToProposerIndex(
        signatureVerificationData.signingRoot(),
        signatureVerificationData.proposerIndex(),
        signatureVerificationData.signature(),
        signatureVerificationData.state());
  }

  /**
   * Retrieve the state for the parent block, applying the epoch transition if required to be able
   * to calculate the expected proposer for block.
   */
  public SafeFuture<Optional<BeaconState>> getParentStateInBlockEpoch(
      final UInt64 parentBlockSlot, final Bytes32 parentBlockRoot, final UInt64 slot) {
    final UInt64 firstSlotInBlockEpoch =
        spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(slot));
    return parentBlockSlot.isLessThan(firstSlotInBlockEpoch)
        ? recentChainData.retrieveBlockState(
            new SlotAndBlockRoot(firstSlotInBlockEpoch, parentBlockRoot))
        : recentChainData.retrieveBlockState(parentBlockRoot);
  }

  public SafeFuture<Optional<BeaconState>> getParentStateInBlockEpoch(
      final DataColumnSidecarUtil.StateRetrievalData stateRetrievalData) {
    return getParentStateInBlockEpoch(
        stateRetrievalData.parentBlockSlot(),
        stateRetrievalData.parentBlockRoot(),
        stateRetrievalData.slot());
  }

  /**
   * Retrieve the post state of the block, without advancing it to any later slot. Callers that have
   * already established that the state they need is at the block's own slot should use this rather
   * than looking the state up by slot and block root: the slot based lookup goes through the
   * checkpoint state task queue, which would only skip the slot processing after having taken that
   * queue's lock, searched the cache for an earlier state to rebase on and scheduled a task.
   */
  public SafeFuture<Optional<BeaconState>> getStateAtBlockRoot(final Bytes32 blockRoot) {
    return recentChainData.retrieveBlockState(blockRoot);
  }

  public boolean currentFinalizedCheckpointIsAncestorOfBlock(
      final UInt64 blockSlot, final Bytes32 blockParentRoot) {
    return spec.blockDescendsFromLatestFinalizedBlock(
        blockSlot,
        blockParentRoot,
        recentChainData.getStore(),
        recentChainData.getForkChoiceStrategy().orElseThrow());
  }

  @SuppressWarnings("unused")
  public boolean currentFinalizedCheckpointIsAncestorOfAttestationBlock(final Bytes32 blockRoot) {
    // All nodes in the proto-array descend from the finalized block, so no production validation
    // is needed for this rule. The reference-test executor overrides this method to model
    // generated tests with fake finalized checkpoint roots that cannot be represented in Store.
    return true;
  }

  public boolean isProposerTheExpectedProposer(
      final UInt64 proposerIndex, final UInt64 slot, final BeaconState postState) {
    final int expectedProposerIndex = spec.getBeaconProposerIndex(postState, slot);
    return expectedProposerIndex == proposerIndex.longValue();
  }

  public boolean isProposerTheExpectedProposer(
      final DataColumnSidecarUtil.ProposerValidationData proposerValidationData) {
    return isProposerTheExpectedProposer(
        proposerValidationData.proposerIndex(),
        proposerValidationData.slot(),
        proposerValidationData.postState());
  }

  public Optional<UInt64> getSlotForBlockRoot(final Bytes32 blockRoot) {
    return recentChainData.getSlotForBlockRoot(blockRoot);
  }

  public InternalValidationResult validatePayloadStatus(
      final AttestationUtil attestationUtil,
      final AttestationData attestationData,
      final Set<Bytes32> blockRootsWithInvalidExecutionPayload) {
    final AttestationValidationResult payloadStatusValidationResult =
        attestationUtil.validatePayloadStatus(
            attestationData, getSlotForBlockRoot(attestationData.getBeaconBlockRoot()));
    // [REJECT] attestation.data.index == 0 if block.slot == attestation.data.slot.
    if (!payloadStatusValidationResult.isValid()) {
      return reject(payloadStatusValidationResult.getReason().orElse("Invalid payload status"));
    }

    final Bytes32 blockRoot = attestationData.getBeaconBlockRoot();
    if (spec.atSlot(attestationData.getSlot())
        .getForkChoiceUtil()
        .getFullPayloadVoteHint(attestationData.getIndex())) {
      // [REJECT] If attestation.data.index == 1 (payload present for a past block), the execution
      // payload for block passes validation.
      if (blockRootsWithInvalidExecutionPayload.contains(blockRoot)) {
        return InternalValidationResult.reject(
            "Execution payload for full payload attestation is invalid");
      }
      // [IGNORE] When attestation.data.index == 1 (payload present for a past block), the execution
      // payload for block has been seen.
      if (getRecentlyImportedExecutionPayload(blockRoot).isEmpty()) {
        return InternalValidationResult.SAVE_FOR_FUTURE;
      }
      // [IGNORE] The attested execution payload is optimistic.
      if (isExecutionPayloadOptimistic(blockRoot)) {
        return InternalValidationResult.SAVE_FOR_FUTURE;
      }
    }

    return InternalValidationResult.ACCEPT;
  }

  private boolean isExecutionPayloadOptimistic(final Bytes32 blockRoot) {
    return recentChainData
        .getForkChoiceStrategy()
        .flatMap(
            forkChoiceStrategy ->
                forkChoiceStrategy.getBlockData(
                    blockRoot, ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .map(ProtoNodeData::isOptimistic)
        .orElse(true);
  }

  public boolean isBlockAvailable(final Bytes32 blockRoot) {
    return recentChainData.containsBlock(blockRoot);
  }

  public BeaconState getLatestFinalizedState() {
    return recentChainData.getStore().getLatestFinalized().getState();
  }

  public SafeFuture<Optional<BeaconState>> getHeadState() {
    return recentChainData
        .getBestState()
        .map(headState -> headState.thenApply(Optional::of))
        .orElseGet(() -> SafeFuture.completedFuture(Optional.empty()));
  }

  /**
   * get_head_state (Izar p2p-interface.md): while the head is from before the upgrade, its state
   * holds BLS keys, so Izar messages are validated against it processed through upgrade_to_izar.
   */
  public SafeFuture<Optional<BeaconState>> getIzarHeadState() {
    final Optional<ChainHead> maybeChainHead = recentChainData.getChainHead();
    if (maybeChainHead.isEmpty()) {
      return SafeFuture.completedFuture(Optional.empty());
    }
    final ChainHead chainHead = maybeChainHead.get();
    return chainHead
        .getState()
        .thenCompose(
            headState -> {
              if (headState.toVersionPq().isPresent()) {
                return SafeFuture.completedFuture(Optional.of(headState));
              }
              final UInt64 izarForkEpoch =
                  spec.getForkSchedule().getFork(SpecMilestone.IZAR).getEpoch();
              return recentChainData.retrieveCheckpointState(
                  new Checkpoint(izarForkEpoch, chainHead.getRoot()));
            });
  }

  /** Returns the fork info for an epoch from the fork schedule, independent of any state. */
  public Optional<ForkInfo> getForkInfo(final UInt64 epoch) {
    return recentChainData.getForkInfo(epoch);
  }

  int getMaxOffsetTimeInMillis() {
    return maxOffsetTimeInMillis;
  }

  public SafeFuture<Optional<BeaconState>> getStateForAttestationValidation(
      final AttestationData attestationData) {
    return attestationStateSelector.getStateToValidate(attestationData);
  }

  /**
   * Returns the checkpoint state only if it's already available, never regenerating it, so that a
   * checkpoint chosen by a gossip sender can't make us do expensive state work. The canonical
   * checkpoint states are normally cached, as the epoch transition of the head is precomputed.
   */
  public Optional<BeaconState> getCheckpointStateIfAvailable(final Checkpoint checkpoint) {
    final ReadOnlyStore store = recentChainData.getStore();
    return store
        .getCheckpointStateIfAvailable(checkpoint)
        // The state of a block from the start of the epoch is also the checkpoint state
        .or(
            () ->
                store
                    .getBlockStateIfAvailable(checkpoint.getRoot())
                    .filter(state -> state.getSlot().equals(checkpoint.getEpochStartSlot(spec))));
  }

  public UInt64 getGenesisTime() {
    return recentChainData.getGenesisTime();
  }

  public UInt64 getCurrentTimeMillis() {
    return timeProvider.getTimeInMillis();
  }

  public ReadOnlyForkChoiceStrategy getForkChoiceStrategy() {
    return recentChainData.getForkChoiceStrategy().orElseThrow();
  }

  public SafeFuture<Optional<BeaconBlock>> retrieveBlockByRoot(final Bytes32 root) {
    return recentChainData.retrieveBlockByRoot(root);
  }

  public boolean isActiveBuilder(
      final UInt64 builderIndex, final BeaconState state, final UInt64 slot) {
    return PredicatesGloas.required(spec.atSlot(slot).predicates())
        .isActiveBuilder(state, builderIndex);
  }

  /**
   * Returns the RANDAO mix of the given state at the state's current epoch -- i.e.
   * get_randao_mix(state, get_current_epoch(state)).
   */
  public Bytes32 getRandaoMixForCurrentEpoch(final BeaconState state, final UInt64 slot) {
    final BeaconStateAccessors beaconStateAccessors = spec.atSlot(slot).beaconStateAccessors();
    return beaconStateAccessors.getRandaoMix(state, beaconStateAccessors.getCurrentEpoch(state));
  }

  /**
   * Returns true when {@code slot} is the current or the next slot, allowing for
   * MAXIMUM_GOSSIP_CLOCK_DISPARITY -- i.e. spec {@code is_current_or_next_slot}, which is defined
   * as {@code is_current_slot(slot) or is_current_slot(slot - 1)}.
   */
  public boolean isSlotCurrentOrNext(final UInt64 slot) {
    return isSlotCurrent(slot) || (!slot.isZero() && isSlotCurrent(slot.decrement()));
  }

  /**
   * Returns true when a message received at {@code receivedAtMillis} was received no earlier than
   * the payload attestation deadline of the slot before {@code slot}. Until then it is not decided
   * whether the proposer of {@code slot} builds on the previous slot's payload. A slot before Gloas
   * has no such deadline, so it is never reached.
   *
   * <p>No clock disparity allowance applies, so this takes the time of receipt rather than reading
   * the store time, which only advances on ticks and would make a message received right at the
   * deadline look early.
   */
  public boolean isPreviousSlotPayloadAttestationDeadlineReached(
      final UInt64 slot, final UInt64 receivedAtMillis) {
    return spec.getPayloadAttestationDueMillis(slot)
        .map(
            payloadAttestationDueMillis ->
                !spec.isBeforeTimeInSlot(
                    slot.minusMinZero(ONE),
                    recentChainData.getGenesisTimeMillis(),
                    receivedAtMillis,
                    payloadAttestationDueMillis))
        .orElse(false);
  }

  /**
   * Returns true when the block with the given {@code root} is a possible dependent block for the
   * epoch starting at {@code epochStartSlot} -- i.e. spec {@code is_valid_dependent_root}. That
   * holds when, on some branch, the block is or could become the latest block prior to the start of
   * the epoch.
   */
  public boolean isPossibleDependentRoot(final Bytes32 root, final UInt64 epochStartSlot) {
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy = getForkChoiceStrategy();
    final UInt64 lastSlotBeforeEpoch = epochStartSlot.minusMinZero(ONE);
    // The root already is the latest block before the epoch on any branch where it has a child at
    // or after epochStartSlot. Rather than scanning every block in the store for such a child, walk
    // back from each chain head to the last slot before the epoch: that ancestor is the root
    // exactly when the root's next block on that branch sits at or after epochStartSlot. Heads
    // equal to the root are skipped, as reaching the root without traversing a child proves
    // nothing.
    final boolean hasChildAtOrAfterEpochStart =
        forkChoiceStrategy.getChainHeads(true).stream()
            .map(ProtoNodeData::getRoot)
            .filter(headRoot -> !headRoot.equals(root))
            .anyMatch(
                headRoot ->
                    forkChoiceStrategy
                        .getAncestor(headRoot, lastSlotBeforeEpoch)
                        .filter(root::equals)
                        .isPresent());
    if (hasChildAtOrAfterEpochStart) {
      return true;
    }
    // Otherwise the root could still become the latest block before the epoch if it is the head,
    // because the next block to extend it would be at or after epochStartSlot.
    return recentChainData.getBestBlockRoot().filter(root::equals).isPresent();
  }

  public Optional<Bytes32> getShufflingDependentRoot(
      final Bytes32 blockRoot, final UInt64 proposalSlot) {
    final Optional<ReadOnlyForkChoiceStrategy> maybeForkChoiceStrategy =
        recentChainData.getForkChoiceStrategy();
    if (maybeForkChoiceStrategy.isEmpty()) {
      return Optional.empty();
    }
    return ShufflingDependentRootUtil.getShufflingDependentRoot(
        spec, maybeForkChoiceStrategy.get(), blockRoot, proposalSlot);
  }

  public boolean builderHasEnoughBalanceForBid(
      final UInt64 bidValue,
      final UInt64 builderIndex,
      final BeaconState state,
      final UInt64 slot) {
    return BeaconStateAccessorsGloas.required(spec.atSlot(slot).beaconStateAccessors())
        .canBuilderCoverBid(state, builderIndex, bidValue);
  }

  /**
   * Spec {@code get_builder_bid_limit}: the number of bids the builder may submit for each slot and
   * parent, i.e. one bid per ETH of builder balance, excluding the balance owed in pending
   * withdrawals.
   */
  public UInt64 getBuilderBidLimit(
      final UInt64 builderIndex, final BeaconState state, final UInt64 slot) {
    final UInt64 balance =
        BeaconStateGloas.required(state).getBuilders().get(builderIndex.intValue()).getBalance();
    final UInt64 pendingWithdrawalsAmount =
        BeaconStateAccessorsGloas.required(spec.atSlot(slot).beaconStateAccessors())
            .getPendingBalanceToWithdrawForBuilder(state, builderIndex);
    return balance.minusMinZero(pendingWithdrawalsAmount).dividedBy(ETH_TO_GWEI);
  }

  public boolean isBlockHashKnown(final Bytes32 blockHash, final Bytes32 blockRoot) {
    final Optional<Bytes32> maybeBlockHash =
        recentChainData.getExecutionBlockHashForBlockRoot(blockRoot);
    return maybeBlockHash.isPresent() && blockHash.equals(maybeBlockHash.get());
  }

  public Bytes32 computeExecutionPayloadBlockHash(final ExecutionPayloadEnvelope envelope) {
    return spec.computeExecutionPayloadBlockHash(envelope);
  }

  public Optional<SignedExecutionPayloadEnvelope> getRecentlyImportedExecutionPayload(
      final Bytes32 blockRoot) {
    return recentChainData.getStore().getExecutionPayloadIfAvailable(blockRoot);
  }

  public Optional<UInt64> getGasLimitForExecutionPayload(
      final Bytes32 blockRoot, final Bytes32 blockHash) {
    return recentChainData.getExecutionGasLimitForBlockRootAndHash(blockRoot, blockHash);
  }

  /**
   * Returns the highest gas limit the EIP-1559 transition rule allows for the execution payload of
   * {@code block}, given the gas limit of the parent payload, i.e. the payload of the closest full
   * ancestor. If that payload is unknown, the bid's gas limit is the bound.
   *
   * <p>Instead of walking the ancestors as the spec does, this relies on fork choice: the nodes of
   * a block that builds on its parent's EMPTY variant inherit the execution block hash and gas
   * limit of the parent's own execution parent, so the parent's node carrying the bid's parent
   * block hash already holds the gas limit of the closest full ancestor's payload.
   */
  public UInt64 getMaxPayloadGasLimit(final BeaconBlock block, final ExecutionPayloadBid bid) {
    return recentChainData
        .getExecutionGasLimitForBlockRootAndHash(block.getParentRoot(), bid.getParentBlockHash())
        .map(
            parentGasLimit -> parentGasLimit.plus(parentGasLimit.dividedBy(1024).minusMinZero(ONE)))
        .orElse(bid.getGasLimit());
  }

  public boolean isBidCompatibleWithHead(final ExecutionPayloadBid bid) {
    final Optional<ChainHead> maybeHead = recentChainData.getChainHead();
    if (maybeHead.isEmpty()) {
      return false;
    }

    final ChainHead head = maybeHead.get();
    final ReadOnlyStore store = recentChainData.getStore();
    final Optional<SignedBeaconBlock> maybeHeadBlock = store.getBlockIfAvailable(head.getRoot());
    if (maybeHeadBlock.isEmpty()) {
      return false;
    }
    final Optional<ExecutionPayloadBid> maybeHeadBid =
        maybeHeadBlock
            .get()
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .map(SignedExecutionPayloadBid::getMessage);
    if (maybeHeadBid.isEmpty()) {
      // A pre-Gloas head has no bid, so the first Gloas bid builds on its execution payload
      return bid.getParentBlockRoot().equals(head.getRoot())
          && bid.getParentBlockHash().equals(head.getExecutionBlockHash());
    }

    final ExecutionPayloadBid headBid = maybeHeadBid.get();
    final boolean buildsOnParentBlock = bid.getParentBlockRoot().equals(head.getParentRoot());
    final boolean buildsOnParentPayload =
        bid.getParentBlockHash().equals(headBid.getParentBlockHash());
    if (buildsOnParentBlock && buildsOnParentPayload) {
      // A proposer only builds on the head's parent to re-org the head
      final boolean bidSlotOk = head.getSlot().increment().equals(bid.getSlot());
      // TODO: https://github.com/Consensys-Incorporated/teku/issues/10608
      // also accept the bid when the head's proposer equivocated (is_proposer_equivocation), once
      // fork choice can answer that without scanning all of its blocks
      return bidSlotOk && recentChainData.isBlockLate(head.getRoot());
    }
    if (!bid.getParentBlockRoot().equals(head.getRoot())) {
      return false;
    }

    final boolean buildsOnHeadPayload = bid.getParentBlockHash().equals(headBid.getBlockHash());
    if (getForkChoiceStrategy().shouldBuildOnFull(store, bid.getSlot(), head.getForkChoiceNode())) {
      return buildsOnHeadPayload;
    }
    return buildsOnParentPayload;
  }

  private static InternalValidationResult reject(final String reason) {
    return InternalValidationResult.create(ValidationResultCode.REJECT, reason);
  }
}
