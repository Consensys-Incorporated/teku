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

package tech.pegasys.teku.spec.logic.versions.pq.block;

import static com.google.common.base.Preconditions.checkArgument;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators.ValidatorExitContext;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationValidator;
import tech.pegasys.teku.spec.logic.common.statetransition.blockvalidator.BlockValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.common.util.ValidatorsUtil;
import tech.pegasys.teku.spec.logic.versions.bellatrix.block.OptimisticExecutionPayloadExecutor;
import tech.pegasys.teku.spec.logic.versions.gloas.block.BlockProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.withdrawals.WithdrawalsHelpersGloas;
import tech.pegasys.teku.spec.logic.versions.pq.execution.ExecutionRequestsProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.operations.OperationSignatureVerifierPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.XmssVerifiers;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * PQ's block processing (EIP-8530, EIP-8531). The block, its proposer slashings, its attestations
 * and the bid are signed with leanXMSS; the RANDAO reveal is a VRF proof, checked while the block
 * is processed; a block carries no sync aggregate, exits, BLS changes or payload attestations, and
 * no more signatures than {@code has_valid_signature_counts} allows.
 *
 * <p>As in earlier forks, the block, attestation and proposer slashing signatures are checked after
 * processing in {@link #verifyBlockSignatures}, which a no-op BLS verifier skips.
 */
public class BlockProcessorPq extends BlockProcessorGloas {

  private final SpecConfigPq specConfigPq;
  private final PredicatesPq predicatesPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;
  private final ExecutionRequestsProcessorPq executionRequestsProcessorPq;

  public BlockProcessorPq(
      final SpecConfigPq specConfig,
      final PredicatesPq predicates,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final BeaconStateMutatorsPq beaconStateMutators,
      final OperationSignatureVerifierPq operationSignatureVerifier,
      final BeaconStateUtil beaconStateUtil,
      final AttestationUtilPq attestationUtil,
      final ValidatorsUtil validatorsUtil,
      final OperationValidator operationValidator,
      final SchemaDefinitionsPq schemaDefinitions,
      final WithdrawalsHelpersGloas withdrawalsHelpers,
      final ExecutionRequestsDataCodec executionRequestsDataCodec,
      final ExecutionRequestsProcessorPq executionRequestsProcessor) {
    super(
        specConfig,
        predicates,
        miscHelpers,
        // PQ has no sync committee, and processSyncAggregate refuses
        null,
        beaconStateAccessors,
        beaconStateMutators,
        operationSignatureVerifier,
        beaconStateUtil,
        attestationUtil,
        validatorsUtil,
        operationValidator,
        schemaDefinitions,
        withdrawalsHelpers,
        executionRequestsDataCodec,
        executionRequestsProcessor);
    this.specConfigPq = specConfig;
    this.predicatesPq = predicates;
    this.beaconStateAccessorsPq = beaconStateAccessors;
    this.executionRequestsProcessorPq = executionRequestsProcessor;
  }

  // process_parent_execution_payload: the bid of a FULL parent from before the upgrade commits to
  // Heze's ExecutionRequests, which have no preregistrations, voluntary exits or sweep thresholds
  @Override
  protected void verifyParentExecutionRequestsCommitment(
      final MutableBeaconStateGloas state, final ExecutionRequests requests)
      throws BlockProcessingException {
    final ExecutionRequestsPq requestsPq = ExecutionRequestsPq.required(requests);
    final ExecutionPayloadBid parentBid = state.getLatestExecutionPayloadBid();
    final Bytes32 requestsRoot;
    if (miscHelpers
        .computeEpochAtSlot(parentBid.getSlot())
        .isLessThan(specConfigPq.getIzarForkEpoch())) {
      if (!requestsPq.getValidatorPreregistrations().isEmpty()
          || !requestsPq.getBuilderPreregistrations().isEmpty()
          || !requestsPq.getVoluntaryExits().isEmpty()
          || !requestsPq.getSweepThresholds().isEmpty()) {
        throw new BlockProcessingException(
            "The payload of a parent from before the Izar upgrade has no preregistration, voluntary exit or sweep threshold requests");
      }
      requestsRoot = requestsPq.getSchema().computePreForkRoot(requestsPq);
    } else {
      requestsRoot = requestsPq.hashTreeRoot();
    }
    if (!requestsRoot.equals(parentBid.getExecutionRequestsRoot())) {
      throw new BlockProcessingException(
          "The execution requests root in the latest committed bid does not match the parent execution requests in the block");
    }
  }

  // apply_parent_execution_payload: PQ registrations are no longer processed, and preregistrations,
  // voluntary exits and sweep thresholds are
  @Override
  protected void processParentExecutionRequests(
      final MutableBeaconStateGloas state,
      final ExecutionRequests requests,
      final Supplier<ValidatorExitContext> validatorExitContextSupplier) {
    final ExecutionRequestsPq requestsPq = ExecutionRequestsPq.required(requests);
    executionRequestsProcessorPq.processDepositRequests(state, requestsPq.getDeposits());
    executionRequestsProcessorPq.processWithdrawalRequests(
        state, requestsPq.getWithdrawals(), validatorExitContextSupplier);
    executionRequestsProcessorPq.processConsolidationRequests(
        state, requestsPq.getConsolidations());
    executionRequestsProcessorPq.processBuilderDepositRequests(
        state, requestsPq.getBuilderDeposits());
    executionRequestsProcessorPq.processBuilderExitRequests(state, requestsPq.getBuilderExits());
    executionRequestsProcessorPq.processValidatorPreregistrationRequests(
        state, requestsPq.getValidatorPreregistrations());
    executionRequestsProcessorPq.processBuilderPreregistrationRequests(
        state, requestsPq.getBuilderPreregistrations());
    executionRequestsProcessorPq.processVoluntaryExitRequests(
        state, requestsPq.getVoluntaryExits(), validatorExitContextSupplier);
    executionRequestsProcessorPq.processSetSweepThresholdRequests(
        state, requestsPq.getSweepThresholds());
  }

  // process_block
  @Override
  public void processBlock(
      final MutableBeaconState state,
      final BeaconBlock block,
      final IndexedAttestationCache indexedAttestationCache,
      final BLSSignatureVerifier signatureVerifier,
      final Optional<? extends OptimisticExecutionPayloadExecutor> payloadExecutor)
      throws BlockProcessingException {
    final Supplier<ValidatorExitContext> validatorExitContextSupplier =
        getValidatorExitContextSupplier(state);
    final UInt64 parentSlot = state.getLatestBlockHeader().getSlot();

    processParentExecutionPayload(state, block, validatorExitContextSupplier);
    processBlockHeader(state, block);
    // process_withdrawals, process_execution_payload_bid
    executionProcessing(state, block, payloadExecutor);
    processRandaoNoValidation(state, block.getBody());
    processOperationsNoValidation(
        state, block.getBody(), indexedAttestationCache, validatorExitContextSupplier, parentSlot);
  }

  // process_randao: the VRF proof is checked here, as the spec does, not with the signatures
  @Override
  protected void processRandaoNoValidation(
      final MutableBeaconState state, final BeaconBlockBody body) throws BlockProcessingException {
    safelyProcess(
        () -> {
          final List<Bytes> proof = BeaconBlockBodyPq.required(body).getVrfRandaoReveal();
          checkArgument(
              predicatesPq.isValidVrfProof(
                  state,
                  beaconStateAccessors.getBeaconProposerIndex(state),
                  state.getSlot(),
                  proof),
              "process_randao: the RANDAO reveal is not the proposer's VRF proof for the slot");
          final UInt64 epoch = beaconStateAccessors.getCurrentEpoch(state);
          final Bytes32 mix =
              Hash.sha256(
                  Bytes.concatenate(
                      beaconStateAccessors.getRandaoMix(state, epoch),
                      proof.getFirst(),
                      Domain.RANDAO.getWrappedBytes()));
          state
              .getRandaoMixes()
              .setElement(epoch.mod(specConfig.getEpochsPerHistoricalVector()).intValue(), mix);
        });
  }

  /** process_randao on its own, as the reference tests run it. */
  public void processRandao(final MutableBeaconState state, final BeaconBlockBody body)
      throws BlockProcessingException {
    processRandaoNoValidation(state, body);
  }

  // process_operations
  @Override
  protected void processOperationsNoValidation(
      final MutableBeaconState state,
      final BeaconBlockBody body,
      final IndexedAttestationCache indexedAttestationCache,
      final Supplier<ValidatorExitContext> validatorExitContextSupplier,
      final UInt64 parentSlot)
      throws BlockProcessingException {
    safelyProcess(
        () -> {
          checkArgument(
              beaconStateAccessorsPq.hasValidSignatureCounts(BeaconBlockBodyPq.required(body)),
              "process_operations: the block carries too many attestation signatures");
          processProposerSlashingsNoValidation(
              state, body.getProposerSlashings(), validatorExitContextSupplier);
          processAttesterSlashings(
              state, body.getAttesterSlashings(), validatorExitContextSupplier);
          processAttestationsNoVerification(
              state, body.getAttestations(), indexedAttestationCache, parentSlot);
          checkArgument(
              getOrbitAttestationSignatureCount(state, BeaconBlockBodyPq.required(body))
                  <= specConfigPq.getMaxOrbitAttestationSignaturesPerBlock(),
              "process_operations: the block carries too many orbit attestation signatures");
        });
  }

  /**
   * get_orbit_attestation_signature_count: the signatures of orbit validators that the attestations
   * of {@code body} carry, each counted against the orbit of its attestation's target epoch.
   */
  public long getOrbitAttestationSignatureCount(
      final BeaconState state, final BeaconBlockBodyPq body) {
    long count = 0;
    for (final Attestation attestation : body.getAttestations()) {
      final IntSet orbit =
          beaconStateAccessorsPq.getOrbitIndices(
              state, attestation.getData().getTarget().getEpoch());
      count +=
          attestationUtil.getAttestingIndices(state, attestation).stream()
              .filter(index -> orbit.contains(index.intValue()))
              .count();
    }
    return count;
  }

  // The proposer's reward counts get_attester_base_reward
  @Override
  protected UInt64 getProposerRewardBaseReward(
      final BeaconState state, final int index, final UInt64 targetEpoch) {
    return beaconStateAccessorsPq.getAttesterBaseReward(state, index, targetEpoch);
  }

  // process_execution_payload_bid: a self-build carries the empty XMSS signature
  @Override
  protected boolean isEmptySelfBuildBidSignature(final SignedExecutionPayloadBid signedBid) {
    return signedBid.getXmssSignature().isEmpty();
  }

  @Override
  public void processSyncAggregate(
      final MutableBeaconState state,
      final SyncAggregate aggregate,
      final BLSSignatureVerifier signatureVerifier)
      throws BlockProcessingException {
    throw new BlockProcessingException("A PQ block has no sync aggregate");
  }

  // Capella's check of BLS changes against pending deposits: PQ has neither
  @Override
  protected BlockValidationResult validateBlockPreProcessing(
      final BeaconState preState,
      final SignedBeaconBlock block,
      final BLSSignatureVerifier signatureVerifier) {
    return BlockValidationResult.SUCCESSFUL;
  }

  @Override
  protected BlockValidationResult verifyBlockSignatures(
      final BeaconState preState,
      final SignedBeaconBlock block,
      final IndexedAttestationCache indexedAttestationCache,
      final BLSSignatureVerifier signatureVerifier) {
    final BeaconBlockBody body = block.getMessage().getBody();
    return BlockValidationResult.allOf(
        () ->
            verifyBlockSignature(
                preState, block, XmssVerifiers.forBlsVerifier(specConfigPq, signatureVerifier)),
        () ->
            verifyAttestationSignatures(
                preState, body.getAttestations(), signatureVerifier, indexedAttestationCache),
        () -> verifyProposerSlashings(preState, body.getProposerSlashings(), signatureVerifier));
  }

  /**
   * As every fork checks them, unless an {@link AttestationSignaturePhase} observer is installed on
   * this thread: then the observer is told when the phase starts, as each signature position's
   * verification begins and how the phase ends.
   */
  @Override
  protected BlockValidationResult verifyAttestationSignatures(
      final BeaconState state,
      final SszList<Attestation> attestations,
      final BLSSignatureVerifier signatureVerifier,
      final IndexedAttestationProvider indexedAttestationProvider) {
    final Optional<AttestationSignaturePhase.Observer> observer =
        AttestationSignaturePhase.current();
    if (observer.isEmpty()) {
      return super.verifyAttestationSignatures(
          state, attestations, signatureVerifier, indexedAttestationProvider);
    }
    return verifyObservedAttestationSignatures(
        state,
        attestations,
        XmssVerifiers.forBlsVerifier(specConfigPq, signatureVerifier),
        indexedAttestationProvider,
        observer.get());
  }

  private BlockValidationResult verifyObservedAttestationSignatures(
      final BeaconState state,
      final SszList<Attestation> attestations,
      final XmssSignatureVerifier xmssVerifier,
      final IndexedAttestationProvider indexedAttestationProvider,
      final AttestationSignaturePhase.Observer observer) {
    final AttestationUtilPq attestationUtilPq = AttestationUtilPq.required(attestationUtil);
    final XmssSignatureVerifier observedVerifier =
        (publicKey, message, signature) -> {
          observer.verificationStarted();
          return xmssVerifier.verify(publicKey, message, signature);
        };
    observer.phaseStarted();
    try {
      long inputSignatures = 0;
      for (final Attestation attestation : attestations) {
        final IndexedAttestationLight indexedAttestation =
            indexedAttestationProvider.getIndexedAttestation(attestation);
        inputSignatures += indexedAttestation.xmssSignatures().size();
        // BlockProcessorAltair's own AttestationProcessingResult hides the util's type name
        final Optional<String> invalidReason =
            Optional.of(
                    attestationUtilPq.isValidIndexedAttestation(
                        state.getFork(), state, indexedAttestation, observedVerifier))
                .filter(result -> !result.isSuccessful())
                .map(result -> String.valueOf(result.getInvalidReason()));
        if (invalidReason.isPresent()) {
          observer.phaseFinished(false, OptionalLong.empty());
          return BlockValidationResult.failed("Invalid attestation: " + invalidReason.get());
        }
      }
      observer.phaseFinished(true, OptionalLong.of(inputSignatures));
      return BlockValidationResult.SUCCESSFUL;
    } catch (final RuntimeException e) {
      observer.phaseFailed(e);
      throw e;
    }
  }

  // verify_block_signature
  private BlockValidationResult verifyBlockSignature(
      final BeaconState state,
      final SignedBeaconBlock block,
      final XmssSignatureVerifier xmssVerifier) {
    final int proposerIndex = beaconStateAccessors.getBeaconProposerIndex(state, block.getSlot());
    final Bytes signingRoot =
        miscHelpers.computeSigningRoot(
            block.getMessage(),
            beaconStateAccessors.getDomain(
                state.getForkInfo(),
                Domain.BEACON_PROPOSER,
                beaconStateAccessors.getCurrentEpoch(state)));
    if (!xmssVerifier.verify(
        state.getValidators().get(proposerIndex).getXmssPublicKey(),
        signingRoot,
        block.getXmssSignature())) {
      return BlockValidationResult.failed("Invalid block signature: " + block);
    }
    return BlockValidationResult.SUCCESSFUL;
  }
}
