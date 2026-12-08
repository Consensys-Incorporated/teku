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

package tech.pegasys.teku.ethereum.executionclient.methods;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.ethereum.executionclient.ExecutionEngineClient;
import tech.pegasys.teku.ethereum.executionclient.schema.ExecutionPayloadV4;
import tech.pegasys.teku.ethereum.executionclient.schema.PayloadStatusV1;
import tech.pegasys.teku.ethereum.executionclient.schema.Response;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.executionlayer.ExecutionPayloadStatus;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.logic.versions.deneb.types.VersionedHash;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
class EngineNewPayloadV5Test {

  private DataStructureUtil dataStructureUtil;
  private final ExecutionEngineClient executionEngineClient = mock(ExecutionEngineClient.class);
  private EngineNewPayloadV5 jsonRpcMethod;

  @BeforeEach
  public void setUp(final SpecContext context) {
    dataStructureUtil = context.getDataStructureUtil();
    jsonRpcMethod = new EngineNewPayloadV5(executionEngineClient);
  }

  @TestTemplate
  public void shouldReturnExpectedNameAndVersion() {
    assertThat(jsonRpcMethod.getName()).isEqualTo("engine_newPayload");
    assertThat(jsonRpcMethod.getVersion()).isEqualTo(5);
    assertThat(jsonRpcMethod.getVersionedName()).isEqualTo("engine_newPayloadV5");
  }

  @TestTemplate
  public void executionPayloadParamIsRequired() {
    final JsonRpcRequestParams params = new JsonRpcRequestParams.Builder().build();

    assertThatThrownBy(() -> jsonRpcMethod.execute(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Missing required parameter at index 0");

    verifyNoInteractions(executionEngineClient);
  }

  @TestTemplate
  public void blobVersionedHashesParamIsRequired() {
    final JsonRpcRequestParams params =
        new JsonRpcRequestParams.Builder().add(dataStructureUtil.randomExecutionPayload()).build();

    assertThatThrownBy(() -> jsonRpcMethod.execute(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Missing required parameter at index 1");

    verifyNoInteractions(executionEngineClient);
  }

  @TestTemplate
  public void parentBeaconBlockRootParamIsRequired() {
    final JsonRpcRequestParams params =
        new JsonRpcRequestParams.Builder()
            .add(dataStructureUtil.randomExecutionPayload())
            .add(dataStructureUtil.randomVersionedHashes(3))
            .build();

    assertThatThrownBy(() -> jsonRpcMethod.execute(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Missing required parameter at index 2");

    verifyNoInteractions(executionEngineClient);
  }

  @TestTemplate
  public void executionRequestHashParamIsRequired() {
    final JsonRpcRequestParams params =
        new JsonRpcRequestParams.Builder()
            .add(dataStructureUtil.randomExecutionPayload())
            .add(dataStructureUtil.randomVersionedHashes(3))
            .add(dataStructureUtil.randomBytes32())
            .build();

    assertThatThrownBy(() -> jsonRpcMethod.execute(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Missing required parameter at index 3");

    verifyNoInteractions(executionEngineClient);
  }

  @TestTemplate
  public void shouldReturnFailedExecutionWhenEngineClientRequestFails() {
    final UInt64 slot = dataStructureUtil.randomSlot();
    final ExecutionPayload executionPayload = dataStructureUtil.randomExecutionPayload(slot);
    final List<VersionedHash> blobVersionedHashes = dataStructureUtil.randomVersionedHashes(3);
    final Bytes32 parentBeaconBlockRoot = dataStructureUtil.randomBytes32();
    final List<Bytes> executionRequests = dataStructureUtil.randomEncodedExecutionRequests();
    final String errorResponseFromClient = "error!";

    when(executionEngineClient.newPayloadV5(any(), any(), any(), any()))
        .thenReturn(dummyFailedResponse(errorResponseFromClient));

    final JsonRpcRequestParams params =
        new JsonRpcRequestParams.Builder()
            .add(executionPayload)
            .add(blobVersionedHashes)
            .add(parentBeaconBlockRoot)
            .add(executionRequests)
            .add(slot)
            .build();

    assertThat(jsonRpcMethod.execute(params))
        .succeedsWithin(1, TimeUnit.SECONDS)
        .matches(PayloadStatus::hasFailedExecution);
  }

  @TestTemplate
  public void shouldCallNewPayloadV5WithExecutionPayloadV4AndCorrectParameters() {
    final UInt64 slot = UInt64.ONE;
    final ExecutionPayload executionPayload = dataStructureUtil.randomExecutionPayload(slot);
    final List<VersionedHash> blobVersionedHashes = dataStructureUtil.randomVersionedHashes(4);
    final Bytes32 parentBeaconBlockRoot = dataStructureUtil.randomBytes32();
    final List<Bytes> executionRequests = dataStructureUtil.randomEncodedExecutionRequests();

    final ExecutionPayloadV4 executionPayloadV4 =
        ExecutionPayloadV4.fromInternalExecutionPayload(executionPayload);
    assertThat(executionPayloadV4).isExactlyInstanceOf(ExecutionPayloadV4.class);

    jsonRpcMethod = new EngineNewPayloadV5(executionEngineClient);

    when(executionEngineClient.newPayloadV5(
            eq(executionPayloadV4),
            eq(blobVersionedHashes),
            eq(parentBeaconBlockRoot),
            eq(executionRequests)))
        .thenReturn(dummySuccessfulResponse());

    final JsonRpcRequestParams params =
        new JsonRpcRequestParams.Builder()
            .add(executionPayload)
            .add(blobVersionedHashes)
            .add(parentBeaconBlockRoot)
            .add(executionRequests)
            .add(slot)
            .build();

    assertThat(jsonRpcMethod.execute(params)).isCompleted();

    verify(executionEngineClient)
        .newPayloadV5(
            eq(executionPayloadV4),
            eq(blobVersionedHashes),
            eq(parentBeaconBlockRoot),
            eq(executionRequests));
    verifyNoMoreInteractions(executionEngineClient);
  }

  private SafeFuture<Response<PayloadStatusV1>> dummySuccessfulResponse() {
    return SafeFuture.completedFuture(
        Response.fromPayloadReceivedAsJson(
            new PayloadStatusV1(
                ExecutionPayloadStatus.ACCEPTED, dataStructureUtil.randomBytes32(), null)));
  }

  private SafeFuture<Response<PayloadStatusV1>> dummyFailedResponse(final String errorMessage) {
    return SafeFuture.completedFuture(Response.fromErrorMessage(errorMessage));
  }
}
