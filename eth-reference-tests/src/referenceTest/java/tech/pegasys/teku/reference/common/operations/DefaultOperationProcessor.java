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

package tech.pegasys.teku.reference.common.operations;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockSummary;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodySchema;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.capella.BeaconBlockBodySchemaCapella;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodySchemaGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadSummary;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionRequestsProcessor;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators.ValidatorExitContext;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.versions.bellatrix.block.OptimisticExecutionPayloadExecutor;
import tech.pegasys.teku.spec.logic.versions.pq.block.BlockProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.execution.ExecutionRequestsProcessorPq;

public class DefaultOperationProcessor implements OperationProcessor {

  // The vectors run the test fork's functions, whatever fork the schedule gives the state's slot:
  // a vector may schedule its fork after the state's epoch to test what came before the upgrade
  private final SpecVersion specVersion;
  private final BeaconBlockBodySchema<?> beaconBlockBodySchema;

  public DefaultOperationProcessor(final TestDefinition testDefinition) {
    final Spec spec = testDefinition.getSpec();
    this.specVersion = spec.forMilestone(testDefinition.getMilestone());
    this.beaconBlockBodySchema = specVersion.getSchemaDefinitions().getBeaconBlockBodySchema();
  }

  private BlockProcessor blockProcessor() {
    return specVersion.getBlockProcessor();
  }

  private ExecutionRequestsProcessor executionRequestsProcessor() {
    return specVersion.getExecutionRequestsProcessor().orElseThrow();
  }

  @Override
  public void processAttesterSlashing(
      final MutableBeaconState state, final AttesterSlashing attesterSlashings)
      throws BlockProcessingException {
    blockProcessor()
        .processAttesterSlashings(
            state, beaconBlockBodySchema.getAttesterSlashingsSchema().of(attesterSlashings));
  }

  @Override
  public void processProposerSlashing(
      final MutableBeaconState state, final ProposerSlashing proposerSlashing)
      throws BlockProcessingException {
    blockProcessor()
        .processProposerSlashings(
            state,
            beaconBlockBodySchema.getProposerSlashingsSchema().of(proposerSlashing),
            BLSSignatureVerifier.SIMPLE);
  }

  @Override
  public void processBlockHeader(
      final MutableBeaconState state, final BeaconBlockSummary blockHeader)
      throws BlockProcessingException {
    blockProcessor().processBlockHeader(state, blockHeader);
  }

  @Override
  public void processDeposit(final MutableBeaconState state, final Deposit deposit)
      throws BlockProcessingException {
    blockProcessor().processDeposits(state, beaconBlockBodySchema.getDepositsSchema().of(deposit));
  }

  @Override
  public void processVoluntaryExit(
      final MutableBeaconState state, final SignedVoluntaryExit voluntaryExit)
      throws BlockProcessingException {
    blockProcessor()
        .processVoluntaryExits(
            state,
            beaconBlockBodySchema.getVoluntaryExitsSchema().of(voluntaryExit),
            BLSSignatureVerifier.SIMPLE);
  }

  @Override
  public void processAttestation(final MutableBeaconState state, final Attestation attestation)
      throws BlockProcessingException {
    blockProcessor()
        .processAttestations(
            state,
            beaconBlockBodySchema.getAttestationsSchema().of(attestation),
            BLSSignatureVerifier.SIMPLE);
  }

  @Override
  public void processSyncCommittee(final MutableBeaconState state, final SyncAggregate aggregate)
      throws BlockProcessingException {
    blockProcessor().processSyncAggregate(state, aggregate, BLSSignatureVerifier.SIMPLE);
  }

  @Override
  public void processExecutionPayload(
      final MutableBeaconState state,
      final BeaconBlockBody beaconBlockBody,
      final Optional<? extends OptimisticExecutionPayloadExecutor> payloadExecutor)
      throws BlockProcessingException {
    blockProcessor().processExecutionPayload(state, beaconBlockBody, payloadExecutor);
  }

  @Override
  public void processBlsToExecutionChange(
      final MutableBeaconState state, final SignedBlsToExecutionChange blsToExecutionChange)
      throws BlockProcessingException {
    blockProcessor()
        .processBlsToExecutionChanges(
            state,
            BeaconBlockBodySchemaCapella.required(beaconBlockBodySchema)
                .getBlsToExecutionChangesSchema()
                .of(blsToExecutionChange));
  }

  @Override
  public void processWithdrawals(
      final MutableBeaconState state, final Optional<ExecutionPayloadSummary> payloadSummary)
      throws BlockProcessingException {
    blockProcessor().processWithdrawals(state, payloadSummary);
  }

  @Override
  public void processDepositRequest(
      final MutableBeaconState state, final List<DepositRequest> depositRequests) {
    executionRequestsProcessor().processDepositRequests(state, depositRequests);
  }

  @Override
  public void processWithdrawalRequest(
      final MutableBeaconState state, final List<WithdrawalRequest> withdrawalRequests) {
    final Supplier<ValidatorExitContext> validatorExitContextSupplier =
        specVersion.beaconStateMutators().createValidatorExitContextSupplier(state);
    executionRequestsProcessor()
        .processWithdrawalRequests(state, withdrawalRequests, validatorExitContextSupplier);
  }

  @Override
  public void processConsolidationRequests(
      final MutableBeaconState state, final List<ConsolidationRequest> consolidationRequests) {
    executionRequestsProcessor().processConsolidationRequests(state, consolidationRequests);
  }

  @Override
  public void processParentExecutionPayload(
      final MutableBeaconState state, final BeaconBlock beaconBlock)
      throws BlockProcessingException {
    final Supplier<ValidatorExitContext> validatorExitContextSupplier =
        specVersion.beaconStateMutators().createValidatorExitContextSupplier(state);
    blockProcessor()
        .processParentExecutionPayload(state, beaconBlock, validatorExitContextSupplier);
  }

  @Override
  public void processExecutionPayloadBid(
      final MutableBeaconState state, final SignedExecutionPayloadBid signedBid)
      throws BlockProcessingException {
    blockProcessor().processExecutionPayloadBid(state, signedBid);
  }

  @Override
  public void processRandao(final MutableBeaconState state, final BeaconBlockBody body)
      throws BlockProcessingException {
    if (!(blockProcessor() instanceof BlockProcessorPq blockProcessor)) {
      throw new UnsupportedOperationException("Only PQ's RANDAO is tested on its own");
    }
    blockProcessor.processRandao(state, body);
  }

  @Override
  public void processPayloadAttestation(
      final MutableBeaconState state, final PayloadAttestation payloadAttestation)
      throws BlockProcessingException {
    blockProcessor()
        .processPayloadAttestations(
            state,
            BeaconBlockBodySchemaGloas.required(beaconBlockBodySchema)
                .getPayloadAttestationsSchema()
                .of(payloadAttestation));
  }

  @Override
  public void processBuilderDepositRequest(
      final MutableBeaconState state, final List<BuilderDepositRequest> builderDepositRequests) {
    executionRequestsProcessor().processBuilderDepositRequests(state, builderDepositRequests);
  }

  @Override
  public void processBuilderExitRequest(
      final MutableBeaconState state, final List<BuilderExitRequest> builderExitRequests) {
    executionRequestsProcessor().processBuilderExitRequests(state, builderExitRequests);
  }

  @Override
  public void processValidatorPreregistrationRequest(
      final MutableBeaconState state, final List<ValidatorPreregistrationRequest> requests) {
    pqExecutionRequestsProcessor().processValidatorPreregistrationRequests(state, requests);
  }

  @Override
  public void processBuilderPreregistrationRequest(
      final MutableBeaconState state, final List<BuilderPreregistrationRequest> requests) {
    pqExecutionRequestsProcessor().processBuilderPreregistrationRequests(state, requests);
  }

  @Override
  public void processVoluntaryExitRequest(
      final MutableBeaconState state, final List<VoluntaryExitRequest> requests) {
    final Supplier<ValidatorExitContext> validatorExitContextSupplier =
        specVersion.beaconStateMutators().createValidatorExitContextSupplier(state);
    pqExecutionRequestsProcessor()
        .processVoluntaryExitRequests(state, requests, validatorExitContextSupplier);
  }

  private ExecutionRequestsProcessorPq pqExecutionRequestsProcessor() {
    if (!(executionRequestsProcessor() instanceof ExecutionRequestsProcessorPq processor)) {
      throw new UnsupportedOperationException(
          "Preregistration and voluntary exit requests are PQ's");
    }
    return processor;
  }

  @Override
  public void processValidatorPqRegistrationRequest(
      final MutableBeaconState state, final ValidatorPqRegistrationRequest request) {
    executionRequestsProcessor().processValidatorPqRegistrationRequests(state, List.of(request));
  }

  @Override
  public void processBuilderPqRegistrationRequest(
      final MutableBeaconState state, final BuilderPqRegistrationRequest request) {
    executionRequestsProcessor().processBuilderPqRegistrationRequests(state, List.of(request));
  }
}
