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
import static tech.pegasys.teku.spec.config.Constants.VALID_BLOCK_SET_SIZE;
import static tech.pegasys.teku.statetransition.validation.BlockGossipValidator.EquivocationCheckResult.BLOCK_ALREADY_SEEN_FOR_SLOT_PROPOSER;
import static tech.pegasys.teku.statetransition.validation.BlockGossipValidator.EquivocationCheckResult.EQUIVOCATING_BLOCK_FOR_SLOT_PROPOSER;
import static tech.pegasys.teku.statetransition.validation.BlockGossipValidator.EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ignore;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.reject;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.ValidationResultSubCode.IGNORE_ALREADY_SEEN;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED;

import java.util.Map;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLS;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedMap;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.statetransition.block.FutureBlockPool;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;

public class BlockGossipValidator {
  private static final Logger LOG = LogManager.getLogger();
  private final Spec spec;
  private final GossipValidationHelper gossipValidationHelper;
  private final ReceivedBlockEventsChannel receivedBlockEventsChannelPublisher;
  private final SigningRootUtil signingRootUtil;
  private final AttesterSlashingRejection attesterSlashingRejection;
  private final Map<SlotAndProposer, Bytes32> receivedValidBlockRoots =
      LimitedMap.createNonSynchronized(VALID_BLOCK_SET_SIZE);

  public BlockGossipValidator(
      final Spec spec,
      final GossipValidationHelper gossipValidationHelper,
      final ReceivedBlockEventsChannel receivedBlockEventsChannelPublisher,
      final AttesterSlashingRejection attesterSlashingRejection) {
    this.spec = spec;
    this.attesterSlashingRejection = attesterSlashingRejection;
    this.gossipValidationHelper = gossipValidationHelper;
    this.receivedBlockEventsChannelPublisher = receivedBlockEventsChannelPublisher;
    signingRootUtil = new SigningRootUtil(spec);
  }

  /**
   * Perform gossip validation on a block.
   *
   * @param block the block to validate
   * @param markAsReceived whether to mark the block as received if it is valid (required for the
   *     equivocation check)
   */
  public SafeFuture<InternalValidationResult> validate(
      final SignedBeaconBlock block, final boolean markAsReceived) {
    return internalValidate(block, markAsReceived)
        .thenPeek(
            result -> {
              if (result.isAccept()) {
                receivedBlockEventsChannelPublisher.onBlockValidated(block);
              }
            });
  }

  private SafeFuture<InternalValidationResult> internalValidate(
      final SignedBeaconBlock block, final boolean markAsReceived) {

    /*
     * [IGNORE] The block is from a slot greater than the latest finalized slot -- i.e. validate that
     * signed_beacon_block.message.slot > compute_start_slot_at_epoch(store.finalized_checkpoint.epoch)
     * (a client MAY choose to validate and store such blocks for additional purposes
     * -- e.g. slashing detection, archive nodes, etc.).
     */
    if (gossipValidationHelper.isSlotFinalized(block.getSlot())) {
      LOG.trace("BlockValidator: Block slot {} is finalized. Dropping.", block.getSlot());
      return completedFuture(InternalValidationResult.IGNORE);
    }

    /*
     * [IGNORE] The block is not from a future slot (with a MAXIMUM_GOSSIP_CLOCK_DISPARITY allowance)
     * Blocks too far in the future to be queued for later processing are ignored before the block
     * root is computed for the equivocation check, which can take a long time for a large block.
     */
    if (FutureBlockPool.isBeyondFutureSlotTolerance(
        block.getSlot(), gossipValidationHelper.getMaxCurrentSlot())) {
      LOG.trace(
          "BlockValidator: Block slot {} is too far in the future. Dropping.", block.getSlot());
      return completedFuture(InternalValidationResult.IGNORE);
    }

    // Intermediate equivocation check without marking the block as received to avoid rejecting
    // other blocks that could still come from gossip
    final InternalValidationResult intermediateValidationResult =
        equivocationCheckResultToInternalValidationResult(
            performBlockEquivocationCheck(false, block));

    if (!intermediateValidationResult.isAccept()) {
      return completedFuture(intermediateValidationResult);
    }

    /*
     * [REJECT] The block contains no attester slashing, from ATTESTER_SLASHINGS_DISABLED_EPOCH
     * until Izar (EIP-8560). Checked before the time and parent checks: such a block can never
     * become valid.
     */
    if (attesterSlashingRejection.rejectsBlock(spec, block)) {
      return completedFuture(reject(AttesterSlashingRejection.BLOCK_REJECTED));
    }

    /*
     * [IGNORE] The block is not from a future slot (with a MAXIMUM_GOSSIP_CLOCK_DISPARITY allowance)
     * -- i.e. validate that signed_beacon_block.message.slot <= current_slot
     * (a client MAY queue future blocks for processing at the appropriate slot).
     */
    if (gossipValidationHelper.isSlotFromFuture(block.getSlot())) {
      LOG.trace("BlockValidator: Block is from the future. Saving for future processing.");
      return checkSignatureBeforeSavingForFuture(block);
    }

    if (gossipValidationHelper.isBlockAvailable(block.getRoot())) {
      LOG.trace("Block is already imported.");
      return completedFuture(InternalValidationResult.IGNORE);
    }

    /*
     * [New in PQ] [REJECT] The block's signature counts are within the limits
     * -- i.e. has_valid_signature_counts(block.body). No SSZ type bounds them.
     */
    if (!gossipValidationHelper.hasValidSignatureCounts(block.getMessage())) {
      return completedFuture(reject("Block has too many signatures"));
    }

    /*
     * [New in Izar] [REJECT] Each attestation has one signature for each set aggregation bit, and
     * each indexed attestation of an attester slashing one for each attesting index
     */
    if (!gossipValidationHelper.hasOneSignaturePerAttester(block.getMessage())) {
      return completedFuture(reject("Block has the wrong number of attestation signatures"));
    }

    /*
     * [REJECT] The block's parent (defined by block.parent_root) passes validation.
     */

    /*
     * Saving for future instead of rejecting because the parent block root was not seen but that
     * doesn't mean it's invalid. If the parent block was invalid the current block would already have
     * been rejected in BlockManager#validateAndImportBlock
     */
    if (!gossipValidationHelper.isBlockAvailable(block.getParentRoot())) {
      LOG.trace("Block parent is not available. Saving for future processing.");
      return checkSignatureBeforeSavingForFuture(block);
    }

    /*
     * [REJECT] The current finalized_checkpoint is an ancestor of block
     * -- i.e. get_checkpoint_block(store, block.parent_root, store.finalized_checkpoint.epoch) == store.finalized_checkpoint.root
     */
    if (!gossipValidationHelper.currentFinalizedCheckpointIsAncestorOfBlock(
        block.getSlot(), block.getParentRoot())) {
      return completedFuture(reject("Block does not descend from finalized checkpoint"));
    }

    /*
     * [IGNORE] The block's parent (defined by block.parent_root) has been seen (via gossip or non-gossip sources)
     * (a client MAY queue blocks for processing once the parent block is retrieved).
     */
    final Optional<UInt64> maybeParentBlockSlot =
        gossipValidationHelper.getSlotForBlockRoot(block.getParentRoot());
    if (maybeParentBlockSlot.isEmpty()) {
      LOG.trace(
          "BlockValidator: Parent block does not exist. It will be saved for future processing");
      return checkSignatureBeforeSavingForFuture(block);
    }

    /*
     * [REJECT] The block is from a higher slot than its parent.
     */
    final UInt64 parentBlockSlot = maybeParentBlockSlot.get();
    if (parentBlockSlot.isGreaterThanOrEqualTo(block.getSlot())) {
      return completedFuture(reject("Parent block is after child block."));
    }

    /*
     * [REJECT] The length of KZG commitments is less than or equal to the limitation defined in Consensus Layer
     */
    final Optional<SszList<SszKZGCommitment>> blobKzgCommitments =
        block.getMessage().getBody().getOptionalBlobKzgCommitments();
    if (blobKzgCommitments.isPresent()) {
      final Integer maxBlobsPerBlock =
          spec.getMaxBlobsPerBlockAtSlot(block.getSlot()).orElseThrow();
      final int blobKzgCommitmentsCount = blobKzgCommitments.get().size();
      if (blobKzgCommitmentsCount > maxBlobsPerBlock) {
        LOG.trace(
            "BlockValidator: Block has {} kzg commitments, max allowed {}",
            blobKzgCommitmentsCount,
            maxBlobsPerBlock);
        return completedFuture(
            reject(
                "Block has %d kzg commitments, max allowed %d",
                blobKzgCommitmentsCount, maxBlobsPerBlock));
      }
    }
    return gossipValidationHelper
        .getParentStateInBlockEpoch(parentBlockSlot, block.getParentRoot(), block.getSlot())
        .thenApply(
            maybeParentState -> performStatefulValidation(block, maybeParentState, markAsReceived));
  }

  private InternalValidationResult performStatefulValidation(
      final SignedBeaconBlock block,
      final Optional<BeaconState> maybeParentState,
      final boolean markAsReceived) {

    if (maybeParentState.isEmpty()) {
      LOG.trace("Block was available but state wasn't. Must have been pruned by finalized.");
      return InternalValidationResult.IGNORE;
    }
    final BeaconState parentState = maybeParentState.get();
    /*
     * [REJECT] The block is proposed by the expected proposer_index for the block's slot in the context
     * of the current shuffling (defined by parent_root/slot).
     * If the proposer_index cannot immediately be verified against the expected shuffling,
     * the block MAY be queued for later processing while proposers for the block's branch are calculated
     * -- in such a case do not REJECT, instead IGNORE this message.
     */
    if (!gossipValidationHelper.isProposerTheExpectedProposer(
        block.getProposerIndex(), block.getSlot(), parentState)) {
      return reject("Block proposed by incorrect proposer (%s)", block.getProposerIndex());
    }

    final MiscHelpers miscHelpers = spec.atSlot(block.getSlot()).miscHelpers();
    final Optional<SignedExecutionPayloadBid> maybeSignedExecutionPayloadBid =
        block.getMessage().getBody().getOptionalSignedExecutionPayloadBid();
    if (miscHelpers.isMergeTransitionComplete(parentState)
        && maybeSignedExecutionPayloadBid.isEmpty()) {
      final Optional<ExecutionPayload> executionPayload =
          block.getMessage().getBody().getOptionalExecutionPayload();
      if (executionPayload.isEmpty()) {
        return reject("Missing execution payload");
      }
      /*
       * [REJECT] The block's execution payload timestamp is correct with respect to the slot
       * -- i.e. execution_payload.timestamp == compute_time_at_slot(state, block.slot)
       */
      if (executionPayload
              .get()
              .getTimestamp()
              .compareTo(spec.computeTimeAtSlot(parentState, block.getSlot()))
          != 0) {
        return reject("Execution Payload timestamp is not consistent with block slot time");
      }
    }

    /*
     * [REJECT] The proposer signature, signed_beacon_block.signature, is valid with respect to the proposer_index pubkey.
     * Checked before the execution payload bid's parent, which may save the block for future
     * processing, so that only correctly signed blocks are queued.
     */
    if (!blockSignatureIsValidWithRespectToProposerIndex(block, parentState)) {
      return reject("Block signature is invalid");
    }

    if (maybeSignedExecutionPayloadBid.isPresent()) {
      final ExecutionPayloadBid executionPayloadBid =
          maybeSignedExecutionPayloadBid.get().getMessage();
      /*
       * [REJECT] The bid's parent (defined by bid.parent_block_root) equals the block's parent (defined by block.parent_root)
       */
      if (!executionPayloadBid.getParentBlockRoot().equals(block.getParentRoot())) {
        return reject(
            "Execution payload bid has invalid parent block root %s, expecting %s",
            executionPayloadBid.getParentBlockRoot(), block.getParentRoot());
      }

      /*
       * [REJECT] The block's execution payload parent (defined by bid.parent_block_hash) passes
       * validation.
       * Gloas distinguishes EMPTY parents from FULL parents whose payload may arrive
       * later, so this may also SAVE_FOR_FUTURE while waiting for the parent execution payload.
       */
      final Optional<InternalValidationResult> maybeParentExecutionPayloadValidationResult =
          validateExecutionPayloadBidParent(
              block, BeaconStateGloas.required(parentState), executionPayloadBid);
      if (maybeParentExecutionPayloadValidationResult.isPresent()) {
        return maybeParentExecutionPayloadValidationResult.get();
      }
    }

    final EquivocationCheckResult secondEquivocationCheckResult =
        performBlockEquivocationCheck(markAsReceived, block);

    return equivocationCheckResultToInternalValidationResult(secondEquivocationCheckResult);
  }

  private InternalValidationResult equivocationCheckResultToInternalValidationResult(
      final EquivocationCheckResult equivocationCheckResult) {
    /*
     * [IGNORE] The block is the first block with valid signature received for the proposer for the slot, signed_beacon_block.message.slot
     */
    return switch (equivocationCheckResult) {
      case FIRST_BLOCK_FOR_SLOT_PROPOSER -> InternalValidationResult.ACCEPT;
      case EQUIVOCATING_BLOCK_FOR_SLOT_PROPOSER ->
          ignore(IGNORE_EQUIVOCATION_DETECTED, "Equivocating block detected. It will be dropped.");
      case BLOCK_ALREADY_SEEN_FOR_SLOT_PROPOSER ->
          ignore(
              IGNORE_ALREADY_SEEN,
              "Block is not the first with valid signature for its slot. It will be dropped.");
    };
  }

  /**
   * Validates the execution payload bid's parent (defined by {@code bid.parent_block_hash}) against
   * the parent's state and payload status.
   *
   * <p>[New in Gloas:EIP7732] If the parent block is full, the parent payload must be verified (MAY
   * be queued until the parent payload is verified, i.e. SAVE_FOR_FUTURE).
   *
   * <p>[New in Gloas:EIP7732] If the parent is not full, the bid must build on the parent's
   * execution head, i.e. {@code bid.parent_block_hash == parent_state.latest_block_hash}.
   */
  private Optional<InternalValidationResult> validateExecutionPayloadBidParent(
      final SignedBeaconBlock block,
      final BeaconStateGloas parentState,
      final ExecutionPayloadBid executionPayloadBid) {
    final MiscHelpersGloas miscHelpersGloas =
        MiscHelpersGloas.required(spec.atSlot(block.getSlot()).miscHelpers());

    if (miscHelpersGloas.isBidBuildingOnFullParent(parentState, executionPayloadBid)) {
      final boolean parentExecutionPayloadVerified =
          gossipValidationHelper.isBlockHashKnown(
              executionPayloadBid.getParentBlockHash(), block.getParentRoot());
      if (!parentExecutionPayloadVerified) {
        return Optional.of(InternalValidationResult.SAVE_FOR_FUTURE);
      }
      return Optional.empty();
    }

    if (!executionPayloadBid.getParentBlockHash().equals(parentState.getLatestBlockHash())) {
      return Optional.of(reject("Bid does not build on the parent's execution head"));
    }
    return Optional.empty();
  }

  EquivocationCheckResult performBlockEquivocationCheck(
      final boolean markAsReceived, final SignedBeaconBlock block) {
    // computed before taking the lock, so that blocks are hashed in parallel
    final Bytes32 blockRoot = block.getRoot();
    return performBlockEquivocationCheck(markAsReceived, new SlotAndProposer(block), blockRoot);
  }

  private synchronized EquivocationCheckResult performBlockEquivocationCheck(
      final boolean markAsReceived,
      final SlotAndProposer slotAndProposer,
      final Bytes32 blockRoot) {
    return Optional.ofNullable(receivedValidBlockRoots.get(slotAndProposer))
        .map(
            previouslySeenBlockRoot -> {
              if (previouslySeenBlockRoot.equals(blockRoot)) {
                return BLOCK_ALREADY_SEEN_FOR_SLOT_PROPOSER;
              }
              return EQUIVOCATING_BLOCK_FOR_SLOT_PROPOSER;
            })
        .orElseGet(
            () -> {
              if (markAsReceived) {
                receivedValidBlockRoots.put(slotAndProposer, blockRoot);
              }
              return FIRST_BLOCK_FOR_SLOT_PROPOSER;
            });
  }

  public enum EquivocationCheckResult {
    FIRST_BLOCK_FOR_SLOT_PROPOSER,
    BLOCK_ALREADY_SEEN_FOR_SLOT_PROPOSER,
    EQUIVOCATING_BLOCK_FOR_SLOT_PROPOSER
  }

  /**
   * Verifies the proposer signature of a block that is about to be saved for future processing
   * before being fully validated, because its slot is in the future or its parent is not yet known.
   * Without this check any peer could fill the future and pending block queues with blocks nobody
   * signed, at no cost to its peer score.
   */
  private SafeFuture<InternalValidationResult> checkSignatureBeforeSavingForFuture(
      final SignedBeaconBlock block) {
    return validateProposerSignature(block)
        .thenApply(result -> result.isAccept() ? InternalValidationResult.SAVE_FOR_FUTURE : result);
  }

  /**
   * Verifies the proposer signature of a block without its parent state, so it can be checked
   * before the block is processed.
   *
   * <p>The signing domain is taken from the fork schedule and the proposer's pubkey from the latest
   * finalized state, or from the head state for a validator that isn't finalized yet. Whether the
   * block was proposed by the expected proposer depends on its branch's shuffling and is checked,
   * along with the rest of the block, once it is processed.
   *
   * <p>Matching Prysm, an invalid signature is rejected, and a proposer index that the head state
   * doesn't have is ignored rather than rejected.
   */
  public SafeFuture<InternalValidationResult> validateProposerSignature(
      final SignedBeaconBlock block) {
    final Optional<ForkInfo> maybeForkInfo =
        gossipValidationHelper.getForkInfo(spec.computeEpochAtSlot(block.getSlot()));
    if (maybeForkInfo.isEmpty()) {
      return completedFuture(ignore("Fork info for slot %s is not known", block.getSlot()));
    }
    if (block.isXmssSigned()) {
      return validateXmssProposerSignature(block, maybeForkInfo.get());
    }
    final Optional<BLSPublicKey> maybeFinalizedProposerPublicKey =
        spec.getValidatorPubKey(
            gossipValidationHelper.getLatestFinalizedState(), block.getProposerIndex());
    if (maybeFinalizedProposerPublicKey.isPresent()) {
      return completedFuture(
          checkProposerSignature(
              block, maybeFinalizedProposerPublicKey.get(), maybeForkInfo.get()));
    }
    // the validator may have been added since the latest finalized state, so use the head state
    return gossipValidationHelper
        .getHeadState()
        .thenApply(
            maybeHeadState ->
                maybeHeadState
                    .flatMap(
                        headState -> spec.getValidatorPubKey(headState, block.getProposerIndex()))
                    .map(
                        proposerPublicKey ->
                            checkProposerSignature(block, proposerPublicKey, maybeForkInfo.get()))
                    .orElseGet(
                        () ->
                            ignore(
                                "Block proposer index %s is not a known validator",
                                block.getProposerIndex())));
  }

  /**
   * PQ: as the BLS check, with the proposer's XMSS key. The latest finalized state may predate the
   * PQ upgrade and have no XMSS keys, so the head state, processed through the upgrade if it
   * predates it, is the fallback.
   */
  private SafeFuture<InternalValidationResult> validateXmssProposerSignature(
      final SignedBeaconBlock block, final ForkInfo forkInfo) {
    final BeaconState finalizedState = gossipValidationHelper.getLatestFinalizedState();
    if (gossipValidationHelper
        .getValidatorXmssPublicKey(finalizedState, block.getProposerIndex())
        .isPresent()) {
      return completedFuture(checkXmssProposerSignature(block, finalizedState, forkInfo));
    }
    return gossipValidationHelper
        .getIzarHeadState()
        .thenApply(
            maybeHeadState ->
                maybeHeadState
                    .filter(
                        headState ->
                            gossipValidationHelper
                                .getValidatorXmssPublicKey(headState, block.getProposerIndex())
                                .isPresent())
                    .map(headState -> checkXmssProposerSignature(block, headState, forkInfo))
                    .orElseGet(
                        () ->
                            ignore(
                                "Block proposer index %s is not a known validator",
                                block.getProposerIndex())));
  }

  private InternalValidationResult checkXmssProposerSignature(
      final SignedBeaconBlock block, final BeaconState state, final ForkInfo forkInfo) {
    if (!isXmssBlockSignatureValid(block, state, forkInfo)) {
      return reject("Block signature is invalid");
    }
    return InternalValidationResult.ACCEPT;
  }

  private boolean isXmssBlockSignatureValid(
      final SignedBeaconBlock block, final BeaconState state, final ForkInfo forkInfo) {
    final Bytes signingRoot = signingRootUtil.signingRootForSignBlock(block.getMessage(), forkInfo);
    return gossipValidationHelper.isXmssSignatureValidWithRespectToValidatorIndex(
        signingRoot, block.getProposerIndex(), block.getXmssSignature(), state);
  }

  private InternalValidationResult checkProposerSignature(
      final SignedBeaconBlock block,
      final BLSPublicKey proposerPublicKey,
      final ForkInfo forkInfo) {
    final Bytes signingRoot = signingRootUtil.signingRootForSignBlock(block.getMessage(), forkInfo);
    if (!BLS.verify(proposerPublicKey, signingRoot, block.getSignature())) {
      return reject("Block signature is invalid");
    }
    return InternalValidationResult.ACCEPT;
  }

  private boolean blockSignatureIsValidWithRespectToProposerIndex(
      final SignedBeaconBlock block, final BeaconState postState) {
    if (block.isXmssSigned()) {
      return isXmssBlockSignatureValid(block, postState, postState.getForkInfo());
    }
    final Bytes signingRoot =
        signingRootUtil.signingRootForSignBlock(block.getMessage(), postState.getForkInfo());
    return gossipValidationHelper.isSignatureValidWithRespectToProposerIndex(
        signingRoot, block.getProposerIndex(), block.getSignature(), postState);
  }

  public synchronized boolean isBlockEquivocating(
      final UInt64 slot, final UInt64 proposerIndex, final Bytes32 blockRoot) {
    return Optional.ofNullable(
            receivedValidBlockRoots.get(new SlotAndProposer(slot, proposerIndex)))
        .map(seenBlockRoot -> !seenBlockRoot.equals(blockRoot))
        .orElse(false);
  }

  private record SlotAndProposer(UInt64 slot, UInt64 proposerIndex) {
    public SlotAndProposer(final SignedBeaconBlock block) {
      this(block.getSlot(), block.getMessage().getProposerIndex());
    }
  }
}
