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

package tech.pegasys.teku.ethereum.executionlayer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.executionclient.schema.BlobsBundleV2;
import tech.pegasys.teku.ethereum.executionclient.schema.ExecutionPayloadV4;
import tech.pegasys.teku.ethereum.executionclient.schema.GetPayloadV7Response;
import tech.pegasys.teku.ethereum.executionclient.schema.OmissionClaimV1;
import tech.pegasys.teku.ethereum.executionclient.schema.PayloadStatusV2;
import tech.pegasys.teku.ethereum.executionclient.schema.Response;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadContext;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.execution.NewPayloadRequest;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaimSchema;
import tech.pegasys.teku.spec.executionlayer.ExecutionPayloadStatus;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class HezeExecutionClientHandlerTest extends ExecutionHandlerClientTest {

  @BeforeEach
  void setup() {
    spec = TestSpecFactory.createMinimalWithHezeForkEpoch(UInt64.ONE);
    dataStructureUtil = new DataStructureUtil(spec);
  }

  @Test
  void engineGetInclusionList_shouldCallGetInclusionListV1() {
    final ExecutionClientHandler handler = getHandler();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final List<Transaction> transactions =
        dataStructureUtil.randomInclusionList(2).getTransactions().asList();
    final List<String> responseData =
        transactions.stream().map(transaction -> transaction.getBytes().toHexString()).toList();
    when(executionEngineClient.getInclusionListV1(parentHash))
        .thenReturn(SafeFuture.completedFuture(Response.fromPayloadReceivedAsJson(responseData)));

    final SafeFuture<List<Transaction>> future = handler.engineGetInclusionList(parentHash, slot);

    verify(executionEngineClient).getInclusionListV1(parentHash);
    assertThat(future).isCompletedWithValue(transactions);
  }

  @Test
  void engineNewPayload_shouldPreserveNestedListsAndClaims() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final ExecutionPayload payload = dataStructureUtil.randomExecutionPayload(slot);
    final List<Transaction> transactions =
        dataStructureUtil.randomInclusionList(2).getTransactions().asList();
    final List<List<Transaction>> inclusionLists =
        List.of(List.of(), transactions, List.of(), transactions);
    final var claimsSchema =
        SchemaDefinitionsHeze.required(spec.atSlot(slot).getSchemaDefinitions())
            .getOmissionClaimsSchema();
    final Bytes32 transactionHash = dataStructureUtil.randomBytes32();
    final SszList<OmissionClaim> claims =
        claimsSchema.createFromElements(
            List.of(
                ((OmissionClaimSchema) claimsSchema.getElementSchema())
                    .create(transactionHash, UInt64.ONE)));
    final NewPayloadRequest request =
        new NewPayloadRequest(payload, List.of(), Bytes32.ZERO, List.of(), inclusionLists, claims);
    final ExecutionPayloadV4 payloadV4 = ExecutionPayloadV4.fromInternalExecutionPayload(payload);
    final List<List<Bytes>> transactionBytes =
        List.of(
            List.of(),
            transactions.stream().map(Transaction::getBytes).toList(),
            List.of(),
            transactions.stream().map(Transaction::getBytes).toList());
    final List<OmissionClaimV1> encodedClaims =
        List.of(new OmissionClaimV1(transactionHash, UInt64.ONE));
    when(executionEngineClient.newPayloadV6(
            payloadV4, List.of(), Bytes32.ZERO, List.of(), transactionBytes, encodedClaims))
        .thenReturn(
            SafeFuture.completedFuture(
                Response.fromPayloadReceivedAsJson(
                    new PayloadStatusV2(ExecutionPayloadStatus.VALID, null, null, false))));

    assertThat(getHandler().engineNewPayload(request, slot))
        .isCompletedWithValue(
            PayloadStatus.valid(Optional.empty(), Optional.empty(), Optional.of(false)));
    verify(executionEngineClient)
        .newPayloadV6(
            payloadV4, List.of(), Bytes32.ZERO, List.of(), transactionBytes, encodedClaims);
  }

  @Test
  void engineGetPayload_shouldRouteToV7AndPreserveClaims() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final ExecutionPayloadContext context = dataStructureUtil.randomPayloadExecutionContext(false);
    final Bytes32 transactionHash = dataStructureUtil.randomBytes32();
    final ExecutionPayload payload = dataStructureUtil.randomExecutionPayload(slot);
    when(executionEngineClient.getPayloadV7(context.getPayloadId()))
        .thenReturn(
            SafeFuture.completedFuture(
                Response.fromPayloadReceivedAsJson(
                    new GetPayloadV7Response(
                        ExecutionPayloadV4.fromInternalExecutionPayload(payload),
                        UInt256.ONE,
                        BlobsBundleV2.fromInternalBlobsBundle(
                            dataStructureUtil.randomBlobsBundle()),
                        false,
                        List.of(),
                        List.of(new OmissionClaimV1(transactionHash, UInt64.ONE))))));

    final SafeFuture<GetPayloadResponse> result = getHandler().engineGetPayload(context, slot);
    assertThat(result).isCompleted();
    assertThat(result.getImmediately().getExecutionPayload()).isEqualTo(payload);
    assertThat(
            result.getImmediately().getOmissionClaims().orElseThrow().get(0).getTransactionHash())
        .isEqualTo(transactionHash);
    verify(executionEngineClient).getPayloadV7(context.getPayloadId());
  }

  @Test
  void engineGetInclusionList_shouldFailForPreHezeSlotWithoutCallingExecutionClient() {
    final ExecutionClientHandler handler = getHandler();
    final UInt64 preHezeSlot = spec.computeStartSlotAtEpoch(UInt64.ONE).minus(1);

    final SafeFuture<List<Transaction>> future =
        handler.engineGetInclusionList(dataStructureUtil.randomBytes32(), preHezeSlot);

    assertThatSafeFuture(future).isCompletedExceptionallyWith(IllegalArgumentException.class);
    verifyNoInteractions(executionEngineClient);
  }
}
