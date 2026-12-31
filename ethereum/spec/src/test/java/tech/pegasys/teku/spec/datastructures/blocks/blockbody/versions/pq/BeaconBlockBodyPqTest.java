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

package tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockSchema;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockSchema;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ExecutionRequestsSchemaHeze;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashingSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.IndexedAttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.xmss.XmssSignature;

class BeaconBlockBodyPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaRegistry registry =
      spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry();
  private final SignedExecutionPayloadBidSchema bidSchema =
      new SignedExecutionPayloadBidSchema(
          registry, "SignedExecutionPayloadBidPq", SszXmssSignatureSchema.INSTANCE);
  private final ExecutionRequestsSchemaHeze requestsSchema =
      new ExecutionRequestsSchemaHeze(registry, "ExecutionRequestsPq");
  private final BeaconBlockBodySchemaPq schema =
      new BeaconBlockBodySchemaPq(
          "BeaconBlockBodyPq",
          config,
          new AttestationPqSchema(registry, config),
          new AttesterSlashingSchema(
              "AttesterSlashingPq",
              new IndexedAttestationPqSchema("IndexedAttestationPq", registry, config)),
          bidSchema,
          requestsSchema,
          registry);

  private final List<Bytes> vrfProof =
      IntStream.range(0, 33).mapToObj(i -> Bytes.repeat((byte) i, 40)).toList();
  private final SignedExecutionPayloadBid bid =
      bidSchema.create(
          bidSchema.getMessageSchema().getDefault(),
          XmssSignature.fromBytes(Bytes.repeat((byte) 0x5a, PqConstants.XMSS_SIGNATURE_SIZE)));

  @Test
  void putsEveryFieldInItsSpecSlot() {
    final Map<String, Integer> slots =
        Map.of(
            "randao_reveal", 0,
            "graffiti", 2,
            "proposer_slashings", 3,
            "attester_slashings", 4,
            "attestations", 5,
            "signed_execution_payload_bid", 10,
            "parent_execution_requests", 12);

    assertThat(schema.getFieldNames())
        .containsExactly(
            "randao_reveal",
            "graffiti",
            "proposer_slashings",
            "attester_slashings",
            "attestations",
            "signed_execution_payload_bid",
            "parent_execution_requests");
    slots.forEach(
        (name, slot) ->
            assertThat(schema.getTreePosition(schema.getFieldIndex(name))).isEqualTo(slot));
    assertThat(schema.getActiveFields()).hasSize(13);
    assertThat(VrfProofSchema.INSTANCE.getLength()).isEqualTo(33);
    assertThat(VrfProofSchema.INSTANCE.getSszFixedPartSize()).isEqualTo(33 * 40);
  }

  @Test
  void holdsTheXmssSignedOperationsWithThePqLimits() {
    assertThat(schema.getAttestationsSchema().getMaxLength())
        .isEqualTo(config.getMaxAttestationsIzar());
    assertThat(schema.getAttesterSlashingsSchema().getMaxLength())
        .isEqualTo(config.getMaxAttesterSlashingsElectra());
    assertThat(schema.getProposerSlashingsSchema().getMaxLength())
        .isEqualTo(config.getMaxProposerSlashings());
    assertThat(schema.getSignedExecutionPayloadBidSchema().isXmssSigned()).isTrue();
  }

  @Test
  void buildsAndRoundTripsABody() {
    final BeaconBlockBodyPq body = buildBody();

    assertThat(body.getVrfRandaoReveal()).isEqualTo(vrfProof);
    assertThat(body.getGraffiti()).isEqualTo(Bytes32.repeat((byte) 0x01));
    assertThat(body.getSignedExecutionPayloadBid()).isEqualTo(bid);
    assertThat(body.getParentExecutionRequests()).isEqualTo(requestsSchema.getDefault());

    final BeaconBlockBody decoded = schema.sszDeserialize(body.sszSerialize());
    assertThat(decoded).isEqualTo(body);
    assertThat(decoded.hashTreeRoot()).isEqualTo(body.hashTreeRoot());
  }

  @Test
  void reportsNoneOfTheRemovedOperations() {
    final BeaconBlockBodyPq body = buildBody();

    assertThat(body.getVoluntaryExits()).isEmpty();
    assertThat(body.getBlsToExecutionChanges()).isEmpty();
    assertThat(body.getPayloadAttestations()).isEmpty();
    assertThat(body.getOptionalSyncAggregate()).isEmpty();
    assertThat(body.getOptionalBlsToExecutionChanges()).isEmpty();
    assertThat(body.getOptionalPayloadAttestations()).isEmpty();
    assertThat(body.getOptionalExecutionPayload()).isEmpty();
    assertThat(body.getOptionalSignedExecutionPayloadBid()).contains(bid);
    assertThat(body.getOptionalParentExecutionRequests()).contains(requestsSchema.getDefault());
    assertThat(body.getBlobKzgCommitments()).isEqualTo(bid.getMessage().getBlobKzgCommitments());

    assertThatThrownBy(body::getRandaoReveal).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(body::getRandaoRevealSsz).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(body::getEth1Data).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(body::getDeposits).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(body::getSyncAggregate).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(body::getExecutionPayload).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(schema::getDepositsSchema).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(schema::getSyncAggregateSchema)
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void isAGloasBody() {
    final BeaconBlockBodyPq body = buildBody();

    assertThat(body.toVersionPq()).contains(body);
    assertThat(body.toVersionGloas()).contains(body);
    assertThat(BeaconBlockBodyGloas.required(body).getSignedExecutionPayloadBid()).isEqualTo(bid);
    assertThat(BeaconBlockBodyPq.required(body)).isSameAs(body);
  }

  @Test
  void emptyBodyHasTheDefaultFields() {
    final BeaconBlockBodyPq empty = schema.createEmpty();

    assertThat(empty.getVrfRandaoReveal()).hasSize(33).allMatch(node -> node.isZero());
    assertThat(empty.getAttestations()).isEmpty();
    assertThat(empty.getSignedExecutionPayloadBid().getXmssSignature().toBytes().isZero()).isTrue();
    assertThat(schema.sszDeserialize(empty.sszSerialize())).isEqualTo(empty);
  }

  @Test
  void specBuildsPqBodiesWithThePqBuilder() {
    assertThat(
            spec.forMilestone(SpecMilestone.IZAR)
                .getSchemaDefinitions()
                .createBeaconBlockBodyBuilder())
        .isInstanceOf(BeaconBlockBodyBuilderPq.class);
  }

  @Test
  void builderRefusesTheRemovedFields() {
    final BeaconBlockBodyBuilderPq builder = new BeaconBlockBodyBuilderPq(schema);

    assertThat(builder.supportsSyncAggregate()).isFalse();
    assertThat(builder.supportsPayloadAttestations()).isFalse();
    assertThat(builder.supportsBlsToExecutionChanges()).isFalse();
    assertThat(builder.supportsSignedExecutionPayloadBid()).isTrue();
    assertThat(builder.supportsParentExecutionRequests()).isTrue();
    assertThatThrownBy(() -> builder.randaoReveal(BLSSignature.empty()))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> builder.deposits(null))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> builder.voluntaryExits(null))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> builder.eth1Data(null))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void signedBlockCarriesTheBodyAndAnXmssSignature() {
    final BeaconBlockSchema blockSchema = new BeaconBlockSchema(schema, "BeaconBlockPq");
    final SignedBeaconBlockSchema signedBlockSchema =
        new SignedBeaconBlockSchema(
            blockSchema,
            "SignedBeaconBlockPq",
            SszXmssSignatureSchema.INSTANCE,
            OptionalLong.empty());
    final BeaconBlock block =
        new BeaconBlock(
            blockSchema,
            UInt64.valueOf(3),
            UInt64.valueOf(1),
            Bytes32.repeat((byte) 0x02),
            Bytes32.repeat((byte) 0x03),
            buildBody());
    final XmssSignature signature =
        XmssSignature.fromBytes(Bytes.repeat((byte) 0x77, PqConstants.XMSS_SIGNATURE_SIZE));
    final SignedBeaconBlock signedBlock = signedBlockSchema.create(block, signature);

    final SignedBeaconBlock decoded = signedBlockSchema.sszDeserialize(signedBlock.sszSerialize());
    assertThat(decoded).isEqualTo(signedBlock);
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThat(BeaconBlockBodyPq.required(decoded.getMessage().getBody()).getVrfRandaoReveal())
        .isEqualTo(vrfProof);
  }

  private BeaconBlockBodyPq buildBody() {
    return new BeaconBlockBodyBuilderPq(schema)
        .vrfRandaoReveal(VrfProofSchema.INSTANCE.create(vrfProof))
        .graffiti(Bytes32.repeat((byte) 0x01))
        .proposerSlashings(schema.getProposerSlashingsSchema().of())
        .attesterSlashings(schema.getAttesterSlashingsSchema().of())
        .attestations(schema.getAttestationsSchema().of())
        .signedExecutionPayloadBid(bid)
        .parentExecutionRequests(requestsSchema.getDefault())
        .build();
  }
}
