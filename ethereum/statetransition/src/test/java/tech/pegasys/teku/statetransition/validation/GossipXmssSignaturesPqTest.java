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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodySchemaPq;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.statetransition.execution.ProposerPreferencesManager;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.xmss.XmssSignature;

/** PQ's gossip topics check XMSS signatures with the signer's XMSS key (EIP-8530). */
class GossipXmssSignaturesPqTest {
  private static final int VALIDATOR_COUNT = 16;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final BeaconState state = PqTestGenesis.createGenesisState(spec, VALIDATOR_COUNT);
  private final SigningRootUtil signingRootUtil = new SigningRootUtil(spec);
  private final GossipValidationHelper gossipValidationHelper =
      new GossipValidationHelper(
          spec, mock(TimeProvider.class), mock(RecentChainData.class), new StubMetricsSystem());
  private final Bytes message =
      signingRootUtil.signingRootForSignBlock(
          dataStructureUtil.randomBeaconBlock(UInt64.ONE), state.getForkInfo());

  @Test
  void validatorSignaturesVerifyWithTheValidatorsXmssKey() {
    final XmssSignature signature = PqTestKeys.sign(3, message);

    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToValidatorIndex(
                message, UInt64.valueOf(3), signature, state))
        .isTrue();
    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToValidatorIndex(
                message, UInt64.valueOf(4), signature, state))
        .isFalse();
    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToValidatorIndex(
                message, UInt64.valueOf(VALIDATOR_COUNT), signature, state))
        .isFalse();
  }

  @Test
  void builderSignaturesVerifyWithTheBuildersXmssKey() {
    final XmssSignature signature = PqTestKeys.signAsBuilder(2, message);
    final int builderCount = BeaconStateGloas.required(state).getBuilders().size();

    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                message, UInt64.valueOf(2), signature, state))
        .isTrue();
    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                message, UInt64.valueOf(3), signature, state))
        .isFalse();
    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                message, UInt64.valueOf(builderCount), signature, state))
        .isFalse();
  }

  @Test
  void selfBuiltMessagesVerifyWithTheLatestProposersXmssKey() {
    final int proposer = state.getLatestBlockHeader().getProposerIndex().intValue();

    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                message, BUILDER_INDEX_SELF_BUILD, PqTestKeys.sign(proposer, message), state))
        .isTrue();
    assertThat(
            gossipValidationHelper.isXmssSignatureValidWithRespectToBuilderIndex(
                message, BUILDER_INDEX_SELF_BUILD, PqTestKeys.sign(proposer + 1, message), state))
        .isFalse();
  }

  @Test
  void onlyPqValidatorsHaveXmssKeys() {
    assertThat(gossipValidationHelper.getValidatorXmssPublicKey(state, UInt64.valueOf(5)))
        .contains(PqTestKeys.getPublicKey(5));
    assertThat(
            gossipValidationHelper.getValidatorXmssPublicKey(
                state, UInt64.valueOf(VALIDATOR_COUNT)))
        .isEmpty();
    final BeaconState gloasState =
        new DataStructureUtil(TestSpecFactory.createMinimalGloas()).randomBeaconState(4);
    assertThat(gossipValidationHelper.getValidatorXmssPublicKey(gloasState, UInt64.ZERO)).isEmpty();
  }

  @Test
  void blocksOverTheSignatureLimitsAreRefused() {
    // Minimal: MAX_ATTESTATION_SIGNATURES_PER_BLOCK 128
    assertThat(gossipValidationHelper.hasValidSignatureCounts(block(attestation(128)))).isTrue();
    assertThat(gossipValidationHelper.hasValidSignatureCounts(block(attestation(129)))).isFalse();
    assertThat(
            gossipValidationHelper.hasValidSignatureCounts(
                new DataStructureUtil(TestSpecFactory.createMinimalGloas())
                    .randomBeaconBlock(UInt64.ONE)))
        .isTrue();
  }

  @Test
  void blocksWithoutOneSignaturePerAttesterAreRefused() {
    assertThat(gossipValidationHelper.hasOneSignaturePerAttester(block(attestation(3)))).isTrue();
    assertThat(gossipValidationHelper.hasOneSignaturePerAttester(block(attestation(3, 2))))
        .isFalse();
    assertThat(gossipValidationHelper.hasOneSignaturePerAttester(block(attestation(3, 4))))
        .isFalse();
    assertThat(
            gossipValidationHelper.hasOneSignaturePerAttester(
                block(List.of(), List.of(attesterSlashing(2, 2)))))
        .isTrue();
    assertThat(
            gossipValidationHelper.hasOneSignaturePerAttester(
                block(List.of(), List.of(attesterSlashing(1, 2)))))
        .isFalse();
    assertThat(
            gossipValidationHelper.hasOneSignaturePerAttester(
                block(List.of(), List.of(attesterSlashing(2, 3)))))
        .isFalse();
    assertThat(
            gossipValidationHelper.hasOneSignaturePerAttester(
                new DataStructureUtil(TestSpecFactory.createMinimalGloas())
                    .randomBeaconBlock(UInt64.ONE)))
        .isTrue();
  }

  @Test
  void envelopesAreCheckedWithTheBuildersXmssKey() {
    final ExecutionPayloadGossipValidator validator =
        new ExecutionPayloadGossipValidator(
            spec, gossipValidationHelper, mock(BlockGossipValidator.class), new HashMap<>());
    final ExecutionPayloadEnvelope envelope =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                dataStructureUtil.randomExecutionPayload(UInt64.ONE),
                dataStructureUtil.randomExecutionRequests(UInt64.ONE),
                UInt64.valueOf(1),
                dataStructureUtil.randomBytes32(),
                dataStructureUtil.randomBytes32());
    final Bytes signingRoot =
        signingRootUtil.signingRootForSignExecutionPayloadEnvelope(envelope, state.getForkInfo());

    assertThat(
            validator.isSignatureValid(
                envelope(envelope, PqTestKeys.signAsBuilder(1, signingRoot)), state))
        .isTrue();
    assertThat(
            validator.isSignatureValid(
                envelope(envelope, PqTestKeys.signAsBuilder(2, signingRoot)), state))
        .isFalse();
  }

  @Test
  void bidsAreCheckedWithTheBuildersXmssKey() {
    final ExecutionPayloadBidValidator validator =
        new ExecutionPayloadBidValidator(
            spec, gossipValidationHelper, mock(ProposerPreferencesManager.class));
    final ExecutionPayloadBid bid =
        dataStructureUtil.randomExecutionPayloadBid(UInt64.ZERO, UInt64.valueOf(4));
    final Bytes signingRoot =
        signingRootUtil.signingRootForSignExecutionPayloadBid(bid, state.getForkInfo());

    assertThat(
            validator.validateSignature(bid(bid, PqTestKeys.signAsBuilder(4, signingRoot)), state))
        .isEqualTo(InternalValidationResult.ACCEPT);
    assertThat(
            validator
                .validateSignature(bid(bid, PqTestKeys.signAsBuilder(5, signingRoot)), state)
                .isReject())
        .isTrue();
  }

  @Test
  void proposerPreferencesAreCheckedWithTheProposersXmssKey() {
    final ProposerPreferencesGossipValidator validator =
        new ProposerPreferencesGossipValidator(
            spec, gossipValidationHelper, mock(RecentChainData.class));
    final ProposerPreferences preferences =
        schemaDefinitions
            .getProposerPreferencesSchema()
            .create(
                dataStructureUtil.randomBytes32(),
                UInt64.valueOf(9),
                UInt64.valueOf(6),
                dataStructureUtil.randomEth1Address(),
                UInt64.valueOf(30_000_000));
    final ForkInfo forkInfo =
        new ForkInfo(
            spec.fork(spec.computeEpochAtSlot(preferences.getProposalSlot())),
            state.getGenesisValidatorsRoot());
    final Bytes signingRoot =
        signingRootUtil.signingRootForSignProposerPreferences(preferences, forkInfo);

    assertThat(
            validator.isSignatureValid(
                preferences(preferences, PqTestKeys.sign(6, signingRoot)), state))
        .isTrue();
    assertThat(
            validator.isSignatureValid(
                preferences(preferences, PqTestKeys.sign(7, signingRoot)), state))
        .isFalse();
  }

  @Test
  void aParentPayloadExitsAPqBuilderNamedByItsXmssKey() {
    final Builder builder = BeaconStateGloas.required(state).getBuilders().get(3);
    final Builder otherBuilder = BeaconStateGloas.required(state).getBuilders().get(4);
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .builderExits(
                () ->
                    List.of(
                        schemaDefinitions
                            .getBuilderExitRequestSchema()
                            .create(
                                builder.getExecutionAddress(),
                                BLSPublicKey.fromBytesCompressed(
                                    Bytes48.wrap(
                                        Bytes.concatenate(
                                            XMSS_DEPOSIT_PREFIX,
                                            builder.getXmssPublicKey().toBytes()))))))
            .build();

    assertThat(ExecutionPayloadBidValidator.exitsBuilder(requests, builder)).isTrue();
    assertThat(ExecutionPayloadBidValidator.exitsBuilder(requests, otherBuilder)).isFalse();
  }

  private SignedExecutionPayloadEnvelope envelope(
      final ExecutionPayloadEnvelope envelope, final XmssSignature signature) {
    return schemaDefinitions.getSignedExecutionPayloadEnvelopeSchema().create(envelope, signature);
  }

  private SignedExecutionPayloadBid bid(
      final ExecutionPayloadBid bid, final XmssSignature signature) {
    return schemaDefinitions.getSignedExecutionPayloadBidSchema().create(bid, signature);
  }

  private SignedProposerPreferences preferences(
      final ProposerPreferences preferences, final XmssSignature signature) {
    return schemaDefinitions.getSignedProposerPreferencesSchema().create(preferences, signature);
  }

  private BeaconBlock block(final Attestation attestation) {
    return block(List.of(attestation), List.of());
  }

  private BeaconBlock block(
      final List<Attestation> attestations, final List<AttesterSlashing> attesterSlashings) {
    final BeaconBlockBodySchemaPq bodySchema =
        (BeaconBlockBodySchemaPq) schemaDefinitions.getBeaconBlockBodySchema();
    final BeaconBlockBodyPq body = mock(BeaconBlockBodyPq.class);
    when(body.toVersionPq()).thenReturn(Optional.of(body));
    when(body.getAttestations())
        .thenReturn(bodySchema.getAttestationsSchema().createFromElements(attestations));
    when(body.getAttesterSlashings())
        .thenReturn(bodySchema.getAttesterSlashingsSchema().createFromElements(attesterSlashings));
    final BeaconBlock block = mock(BeaconBlock.class);
    when(block.getSlot()).thenReturn(UInt64.ONE);
    when(block.getBody()).thenReturn(body);
    return block;
  }

  private Attestation attestation(final int signers) {
    return attestation(signers, signers);
  }

  private Attestation attestation(final int signers, final int signatures) {
    final AttestationPqSchema schema =
        (AttestationPqSchema) (AttestationSchema<?>) schemaDefinitions.getAttestationSchema();
    return schema.create(
        schema.getAggregationBitsSchema().ofBits(signers, IntStream.range(0, signers).toArray()),
        attestationData(),
        Collections.nCopies(signatures, XmssSignature.empty()),
        schema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
  }

  /** An attester slashing of two attesters, with the given signature counts. */
  private AttesterSlashing attesterSlashing(final int signatures1, final int signatures2) {
    return schemaDefinitions
        .getAttesterSlashingSchema()
        .create(indexedAttestation(signatures1), indexedAttestation(signatures2));
  }

  private IndexedAttestation indexedAttestation(final int signatures) {
    final IndexedAttestationSchema schema = schemaDefinitions.getIndexedAttestationSchema();
    return schema.create(
        schema.getAttestingIndicesSchema().of(UInt64.ZERO, UInt64.ONE),
        attestationData(),
        Collections.nCopies(signatures, XmssSignature.empty()));
  }

  private static AttestationData attestationData() {
    return new AttestationData(
        UInt64.ONE,
        UInt64.ZERO,
        Bytes32.ZERO,
        new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
        new Checkpoint(UInt64.ZERO, Bytes32.ZERO));
  }
}
