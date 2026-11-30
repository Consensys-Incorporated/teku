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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.executionclient.ExecutionEngineClient;
import tech.pegasys.teku.ethereum.executionclient.schema.BlobsBundleV2;
import tech.pegasys.teku.ethereum.executionclient.schema.ExecutionPayloadV4;
import tech.pegasys.teku.ethereum.executionclient.schema.GetPayloadV7Response;
import tech.pegasys.teku.ethereum.executionclient.schema.OmissionClaimV1;
import tech.pegasys.teku.ethereum.executionclient.schema.Response;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.BlobsBundle;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadContext;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class EngineGetPayloadV7Test {
  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ExecutionEngineClient client = mock(ExecutionEngineClient.class);
  private final EngineGetPayloadV7 method = new EngineGetPayloadV7(client, spec);
  private final ExecutionPayloadContext context =
      dataStructureUtil.randomPayloadExecutionContext(false);
  private final UInt64 slot = UInt64.ONE;
  private final ExecutionPayload payload = dataStructureUtil.randomExecutionPayload(slot);
  private final BlobsBundle blobsBundle = dataStructureUtil.randomBlobsBundle();
  private final ExecutionRequests requests = dataStructureUtil.randomExecutionRequests(slot);

  @Test
  void shouldConvertPayloadAndClaimsFromTheSameResponse() {
    final Bytes32 transactionHash = dataStructureUtil.randomBytes32();
    final List<OmissionClaimV1> claims =
        List.of(
            new OmissionClaimV1(transactionHash, UInt64.ZERO),
            new OmissionClaimV1(dataStructureUtil.randomBytes32(), UInt64.MAX_VALUE));
    respondWith(claims);

    final SafeFuture<GetPayloadResponse> result = method.execute(params());
    assertThat(result).isCompleted();
    final GetPayloadResponse response = result.getImmediately();
    assertThat(response.getExecutionPayload()).isEqualTo(payload);
    assertThat(response.getExecutionRequests()).contains(requests);
    assertThat(response.getOmissionClaims())
        .hasValueSatisfying(
            internalClaims -> {
              assertThat(internalClaims).hasSize(2);
              assertThat(internalClaims.get(0).getTransactionHash()).isEqualTo(transactionHash);
              assertThat(internalClaims.get(0).getEvaluationIndex()).isEqualTo(UInt64.ZERO);
              assertThat(internalClaims.get(1).getEvaluationIndex()).isEqualTo(UInt64.MAX_VALUE);
            });
  }

  @Test
  void shouldPreservePresentEmptyClaims() {
    respondWith(List.of());

    final SafeFuture<GetPayloadResponse> result = method.execute(params());
    assertThat(result).isCompleted();
    assertThat(result.getImmediately().getOmissionClaims())
        .hasValueSatisfying(claims -> assertThat(claims).isEmpty());
  }

  @Test
  void shouldRejectClaimsAboveTheSszBound() {
    final int maxClaims =
        Math.toIntExact(
            SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
                .getOmissionClaimsSchema()
                .getMaxLength());
    respondWith(Collections.nCopies(maxClaims + 1, new OmissionClaimV1(Bytes32.ZERO, UInt64.ZERO)));

    assertThat(method.execute(params())).failsWithin(1, TimeUnit.SECONDS);
  }

  @Test
  void shouldAcceptClaimsAtTheSszBound() {
    final int maxClaims =
        Math.toIntExact(
            SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
                .getOmissionClaimsSchema()
                .getMaxLength());
    respondWith(Collections.nCopies(maxClaims, new OmissionClaimV1(Bytes32.ZERO, UInt64.ZERO)));

    final SafeFuture<GetPayloadResponse> result = method.execute(params());
    assertThat(result).isCompleted();
    assertThat(result.getImmediately().getOmissionClaims())
        .hasValueSatisfying(claims -> assertThat(claims).hasSize(maxClaims));
  }

  @Test
  void shouldRequireContextAndSlot() {
    assertThatThrownBy(() -> method.execute(new JsonRpcRequestParams.Builder().build()))
        .hasMessage("Missing required parameter at index 0");
    assertThatThrownBy(
            () -> method.execute(new JsonRpcRequestParams.Builder().add(context).build()))
        .hasMessage("Missing required parameter at index 1");
  }

  @Test
  void shouldPropagateRemoteFailure() {
    when(client.getPayloadV7(context.getPayloadId()))
        .thenReturn(SafeFuture.completedFuture(Response.fromErrorMessage("failed build")));

    assertThat(method.execute(params()))
        .failsWithin(1, TimeUnit.SECONDS)
        .withThrowableOfType(ExecutionException.class)
        .withMessageContaining("failed build");
  }

  private JsonRpcRequestParams params() {
    return new JsonRpcRequestParams.Builder().add(context).add(slot).build();
  }

  private void respondWith(final List<OmissionClaimV1> claims) {
    when(client.getPayloadV7(context.getPayloadId()))
        .thenReturn(
            SafeFuture.completedFuture(
                Response.fromPayloadReceivedAsJson(
                    new GetPayloadV7Response(
                        ExecutionPayloadV4.fromInternalExecutionPayload(payload),
                        UInt256.MAX_VALUE,
                        BlobsBundleV2.fromInternalBlobsBundle(blobsBundle),
                        true,
                        spec.getExecutionRequestsDataCodec(slot).encode(requests),
                        claims))));
  }
}
