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

package tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.heze;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.common.BlockBodyFields;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidHeze;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidSchemaHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BeaconBlockBodyHezeTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BeaconBlockBodySchemaHezeImpl schema =
      (BeaconBlockBodySchemaHezeImpl) spec.getGenesisSchemaDefinitions().getBeaconBlockBodySchema();

  @Test
  void schema_shouldLeaveGapsForRemovedFields() {
    final boolean[] expectedActiveFields = new boolean[13];
    IntStream.range(0, 13).forEach(i -> expectedActiveFields[i] = true);
    expectedActiveFields[1] = false;
    expectedActiveFields[6] = false;

    assertThat(schema.getActiveFields()).isEqualTo(expectedActiveFields);
    assertThat(schema.getFieldIndex(BlockBodyFields.ETH1_DATA)).isEqualTo(-1);
    assertThat(schema.getFieldIndex(BlockBodyFields.DEPOSITS)).isEqualTo(-1);
    assertThat(schema.getTreePosition(schema.getFieldIndex(BlockBodyFields.GRAFFITI))).isEqualTo(2);
    assertThat(schema.getTreePosition(schema.getFieldIndex(BlockBodyFields.VOLUNTARY_EXITS)))
        .isEqualTo(7);
  }

  @Test
  void builder_shouldNotSupportEth1DataAndDeposits() {
    assertThat(spec.getGenesisSchemaDefinitions().createBeaconBlockBodyBuilder())
        .isInstanceOf(BeaconBlockBodyBuilderHeze.class)
        .matches(builder -> !builder.supportsEth1DataAndDeposits());
  }

  @Test
  void builder_shouldNotRequireRemovedFields() {
    final BeaconBlockBody template = dataStructureUtil.randomBeaconBlockBody();

    final BeaconBlockBody body =
        safeJoin(
            schema.createBlockBody(
                builder -> {
                  builder
                      .randaoReveal(template.getRandaoReveal())
                      .graffiti(template.getGraffiti())
                      .proposerSlashings(template.getProposerSlashings())
                      .attesterSlashings(template.getAttesterSlashings())
                      .attestations(template.getAttestations())
                      .voluntaryExits(template.getVoluntaryExits())
                      .syncAggregate(template.getOptionalSyncAggregate().orElseThrow())
                      .blsToExecutionChanges(
                          template.getOptionalBlsToExecutionChanges().orElseThrow())
                      .signedExecutionPayloadBid(
                          template.getOptionalSignedExecutionPayloadBid().orElseThrow())
                      .payloadAttestations(template.getOptionalPayloadAttestations().orElseThrow())
                      .parentExecutionRequests(
                          template.getOptionalParentExecutionRequests().orElseThrow());
                  return SafeFuture.COMPLETE;
                }));

    assertThat(body.hashTreeRoot()).isEqualTo(template.hashTreeRoot());
  }

  @Test
  void randomFullBody_shouldNotRequireRemovedFields() {
    final BeaconBlockBody body = dataStructureUtil.randomFullBeaconBlockBody(UInt64.ZERO);

    assertThat(body).isInstanceOf(BeaconBlockBodyHezeImpl.class);
    assertThat(body.getSchema().getFieldIndex(BlockBodyFields.DEPOSITS)).isEqualTo(-1);
  }

  @Test
  void randomBlindedBody_shouldNotRequireRemovedFields() {
    final BeaconBlockBody body = dataStructureUtil.randomBlindedBeaconBlockBody(UInt64.ZERO);

    assertThat(body).isInstanceOf(BeaconBlockBodyHezeImpl.class);
    assertThat(body.getSchema().getFieldIndex(BlockBodyFields.DEPOSITS)).isEqualTo(-1);
  }

  @Test
  void removedFieldGetters_shouldThrow() {
    final BeaconBlockBody body = dataStructureUtil.randomBeaconBlockBody();

    assertThatThrownBy(body::getEth1Data)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_data field was removed in Heze");
    assertThatThrownBy(body::getDeposits)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("deposits field was removed in Heze");
  }

  @Test
  void depositsSchema_shouldThrow() {
    assertThatThrownBy(schema::getDepositsSchema)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("deposits field was removed in Heze");
  }

  @Test
  void builder_shouldRejectRemovedFields() {
    final var builder = spec.getGenesisSchemaDefinitions().createBeaconBlockBodyBuilder();
    final var deposits =
        TestSpecFactory.createMinimalGloas()
            .getGenesisSchemaDefinitions()
            .getDepositsSchema()
            .getDefault();

    assertThatThrownBy(() -> builder.eth1Data(dataStructureUtil.randomEth1Data()))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_data field was removed in Heze");
    assertThatThrownBy(() -> builder.deposits(deposits))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("deposits field was removed in Heze");
  }

  @Test
  void sszRoundTrip_shouldPreserveBodyAndHezeBid() {
    final ExecutionPayloadBidSchemaHeze bidSchema =
        SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
            .getExecutionPayloadBidSchema();
    final ExecutionPayloadBidHeze bid =
        bidSchema.create(
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomEth1Address(),
            dataStructureUtil.randomUInt64(),
            dataStructureUtil.randomBuilderIndex(),
            dataStructureUtil.randomSlot(),
            dataStructureUtil.randomUInt64(),
            dataStructureUtil.randomUInt64(),
            dataStructureUtil.randomBlobKzgCommitments(bidSchema.getBlobKzgCommitmentsSchema()),
            dataStructureUtil.randomBytes32(),
            bidSchema.getInclusionListBitsSchema().ofBits(0, 2));
    final BeaconBlockBody body =
        dataStructureUtil.randomBeaconBlockBody(
            builder ->
                builder.signedExecutionPayloadBid(
                    dataStructureUtil.randomSignedExecutionPayloadBid(bid)));

    final BeaconBlockBodyGloas deserialized = schema.sszDeserialize(body.sszSerialize());

    assertThat(deserialized).isInstanceOf(BeaconBlockBodyHezeImpl.class);
    assertThat(deserialized.getSignedExecutionPayloadBid().getMessage())
        .isInstanceOf(ExecutionPayloadBidHeze.class);
    assertThat(deserialized.getSignedExecutionPayloadBid().getMessage().getSchema())
        .isSameAs(
            SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
                .getExecutionPayloadBidSchema());
    assertThat(
            deserialized.getSignedExecutionPayloadBid().getMessage().getOptionalInclusionListBits())
        .contains(bid.getInclusionListBits());
    assertThat(deserialized.hashTreeRoot()).isEqualTo(body.hashTreeRoot());
  }
}
