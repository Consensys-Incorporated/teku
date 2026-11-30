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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidHeze;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidSchemaHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BeaconStateHezeTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BeaconStateSchemaHeze schema =
      (BeaconStateSchemaHeze) spec.getGenesisSchemaDefinitions().getBeaconStateSchema();

  @Test
  void schema_shouldLeaveGapsForRemovedFields() {
    final boolean[] expectedActiveFields = new boolean[46];
    IntStream.range(0, 46).forEach(i -> expectedActiveFields[i] = true);
    expectedActiveFields[8] = false;
    expectedActiveFields[9] = false;
    expectedActiveFields[10] = false;
    expectedActiveFields[28] = false;

    assertThat(schema.getActiveFields()).isEqualTo(expectedActiveFields);
    assertThat(schema.getFieldIndex(BeaconStateFields.ETH1_DATA)).isEqualTo(-1);
    assertThat(schema.getFieldIndex(BeaconStateFields.ETH1_DATA_VOTES)).isEqualTo(-1);
    assertThat(schema.getFieldIndex(BeaconStateFields.ETH1_DEPOSIT_INDEX)).isEqualTo(-1);
    assertThat(schema.getFieldIndex(BeaconStateFields.DEPOSIT_REQUESTS_START_INDEX)).isEqualTo(-1);
    assertThat(schema.getTreePosition(schema.getFieldIndex(BeaconStateFields.VALIDATORS)))
        .isEqualTo(11);
    assertThat(
            schema.getTreePosition(
                schema.getFieldIndex(BeaconStateFields.DEPOSIT_BALANCE_TO_CONSUME)))
        .isEqualTo(29);
  }

  @Test
  void removedFieldGetters_shouldThrow() {
    final BeaconStateHeze state = (BeaconStateHeze) dataStructureUtil.randomBeaconState();
    for (final BeaconStateHeze stateHeze :
        new BeaconStateHeze[] {state, state.createWritableCopy()}) {
      assertThatThrownBy(stateHeze::getEth1Data)
          .isInstanceOf(UnsupportedOperationException.class)
          .hasMessage("eth1_data field was removed in Heze");
      assertThatThrownBy(stateHeze::getEth1DataVotes)
          .isInstanceOf(UnsupportedOperationException.class)
          .hasMessage("eth1_data_votes field was removed in Heze");
      assertThatThrownBy(stateHeze::getEth1DepositIndex)
          .isInstanceOf(UnsupportedOperationException.class)
          .hasMessage("eth1_deposit_index field was removed in Heze");
      assertThatThrownBy(stateHeze::getDepositRequestsStartIndex)
          .isInstanceOf(UnsupportedOperationException.class)
          .hasMessage("deposit_requests_start_index field was removed in Heze");
    }
  }

  @Test
  void removedFieldWrites_shouldThrow() {
    final BeaconState state = dataStructureUtil.randomBeaconState();
    final MutableBeaconStateHeze mutableState = (MutableBeaconStateHeze) state.createWritableCopy();
    final var votes =
        TestSpecFactory.createMinimalGloas()
            .getGenesisSchemaDefinitions()
            .getBeaconStateSchema()
            .getEth1DataVotesSchema()
            .getDefault();

    assertThatThrownBy(() -> mutableState.setEth1Data(dataStructureUtil.randomEth1Data()))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_data field was removed in Heze");
    assertThatThrownBy(() -> mutableState.setEth1DataVotes(votes))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_data_votes field was removed in Heze");
    assertThatThrownBy(() -> mutableState.setEth1DepositIndex(UInt64.valueOf(5)))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_deposit_index field was removed in Heze");
    assertThatThrownBy(() -> mutableState.setDepositRequestsStartIndex(UInt64.valueOf(5)))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("deposit_requests_start_index field was removed in Heze");
    assertThat(mutableState.hashTreeRoot()).isEqualTo(state.hashTreeRoot());
  }

  @Test
  void eth1DataVotesSchema_shouldThrow() {
    assertThatThrownBy(schema::getEth1DataVotesSchema)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessage("eth1_data_votes field was removed in Heze");
  }

  @Test
  void toString_shouldNotAccessRemovedFields() {
    final BeaconState state = dataStructureUtil.randomBeaconState();

    assertThat(state.toString())
        .doesNotContain("eth1_data", "eth1_deposit_index", "deposit_requests_start_index")
        .contains("validators");
    assertThat(state.createWritableCopy().toString()).doesNotContain("eth1_data");
  }

  @Test
  void copyCommonFields_shouldNotAccessRemovedFields() {
    final BeaconState state = dataStructureUtil.randomBeaconState();

    final BeaconState copiedState =
        state.updated(target -> BeaconStateFields.copyCommonFieldsFromSource(target, state));
    final BeaconState rematerializedState =
        state.updated(
            target ->
                BeaconStateFields.copyCommonFieldsFromSourceUsingTargetSchemas(target, state));

    assertThat(copiedState.hashTreeRoot()).isEqualTo(state.hashTreeRoot());
    assertThat(rematerializedState.hashTreeRoot()).isEqualTo(state.hashTreeRoot());
  }

  @Test
  void sszRoundTrip_shouldPreserveStateAndHezeBid() {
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
    final BeaconState state =
        dataStructureUtil.stateBuilderHeze(10, 10, 10).latestExecutionPayloadBid(bid).build();

    final BeaconStateGloas deserialized = schema.sszDeserialize(state.sszSerialize());

    assertThat(deserialized).isInstanceOf(BeaconStateHeze.class);
    assertThat(
            schema.getChildSchema(
                schema.getFieldIndex(BeaconStateFields.LATEST_EXECUTION_PAYLOAD_BID)))
        .isSameAs(
            SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
                .getExecutionPayloadBidSchema());
    assertThat(deserialized.getLatestExecutionPayloadBid())
        .isInstanceOf(ExecutionPayloadBidHeze.class);
    assertThat(deserialized.getLatestExecutionPayloadBid().getOptionalInclusionListBits())
        .contains(bid.getInclusionListBits());
    assertThat(deserialized.hashTreeRoot()).isEqualTo(state.hashTreeRoot());
  }
}
