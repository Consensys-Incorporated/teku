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

package tech.pegasys.teku.spec.executionlayer;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.time.SystemTimeProvider.SYSTEM_TIME_PROVIDER;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes8;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadBlockHashCalculator;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadBody;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadBody.EncodedWithdrawal;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadContext;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.execution.NewPayloadRequest;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.capella.Withdrawal;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionPayloadGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ExecutionLayerChannelStubTest {

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ExecutionLayerChannelStub executionLayer =
      new ExecutionLayerChannelStub(spec, SYSTEM_TIME_PROVIDER, List.of("blobs=0"), false);

  @Test
  void engineGetPayload_shouldReturnGloasPayloadWithBlockHashComputedFromEnvelopeContent() {
    final UInt64 slot = UInt64.ONE;
    final ForkChoiceState forkChoiceState = dataStructureUtil.randomForkChoiceState(false);
    final PayloadBuildingAttributes payloadBuildingAttributes =
        dataStructureUtil.randomPayloadBuildingAttributes(false);
    final Bytes8 payloadId =
        safeJoin(
                executionLayer.engineForkChoiceUpdated(
                    forkChoiceState, Optional.of(payloadBuildingAttributes)))
            .getPayloadId()
            .orElseThrow();
    final BeaconState state = dataStructureUtil.randomBeaconState(slot);

    final GetPayloadResponse getPayloadResponse =
        safeJoin(
            executionLayer.engineGetPayload(
                new ExecutionPayloadContext(payloadId, forkChoiceState, payloadBuildingAttributes),
                state));

    // the envelope a proposer builds from this response
    final ExecutionPayloadEnvelope envelope =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions())
            .getExecutionPayloadEnvelopeSchema()
            .create(
                getPayloadResponse.getExecutionPayload(),
                getPayloadResponse.getExecutionRequests().orElseThrow(),
                dataStructureUtil.randomBuilderIndex(),
                dataStructureUtil.randomBytes32(),
                payloadBuildingAttributes.parentBeaconBlock().blockRoot());
    assertThat(
            ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
                envelope, spec.getExecutionRequestsDataCodec(slot)))
        .isEqualTo(getPayloadResponse.getExecutionPayload().getBlockHash());
  }

  @Test
  void engineGetPayloadBodiesByHash_shouldReturnTheBodiesOfPayloadsPassedToNewPayload() {
    final ExecutionPayloadGloas payload =
        ExecutionPayloadGloas.required(dataStructureUtil.randomExecutionPayload());
    final Bytes32 unknownHash = dataStructureUtil.randomBytes32();
    safeJoin(executionLayer.engineNewPayload(new NewPayloadRequest(payload), UInt64.ONE));

    final List<ExecutionPayloadBody> bodies =
        safeJoin(
            executionLayer.engineGetPayloadBodiesByHash(
                List.of(payload.getBlockHash(), unknownHash)));

    // One entry per hash, null for a payload the stub has not seen, as an execution client answers
    assertThat(bodies).hasSize(2);
    assertThat(bodies.get(1)).isNull();
    final ExecutionPayloadBody body = bodies.get(0);
    assertThat(body.transactions())
        .isEqualTo(payload.getTransactions().stream().map(Transaction::getBytes).toList());
    assertThat(body.withdrawals())
        .extracting(EncodedWithdrawal::index)
        .isEqualTo(payload.getWithdrawals().stream().map(Withdrawal::getIndex).toList());
    assertThat(body.blockAccessList()).isEqualTo(payload.getBlockAccessList().getBytes());
  }
}
