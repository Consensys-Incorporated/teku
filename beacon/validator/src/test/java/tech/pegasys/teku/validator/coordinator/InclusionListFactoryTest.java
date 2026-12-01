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

package tech.pegasys.teku.validator.coordinator;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.InclusionList;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.validator.api.NodeSyncingException;

class InclusionListFactoryTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ExecutionLayerChannel executionLayerChannel = mock(ExecutionLayerChannel.class);
  private final CombinedChainDataClient combinedChainDataClient =
      mock(CombinedChainDataClient.class);

  private final InclusionListFactory inclusionListFactory =
      new InclusionListFactory(executionLayerChannel, combinedChainDataClient, spec);

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void createInclusionListShouldUseExecutionHashAndStateFromTheSelectedHead(
      final boolean fullHead) {
    final UInt64 slot = UInt64.valueOf(12);
    final UInt64 validatorIndex = UInt64.valueOf(3);
    final Bytes32 bidHash = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final Bytes32 headHash = fullHead ? bidHash : parentHash;
    final ExecutionPayloadBid latestExecutionPayloadBid =
        dataStructureUtil.randomExecutionPayloadBid(slot, UInt64.ONE, bidHash, parentHash);
    final BeaconState state =
        dataStructureUtil
            .stateBuilderHeze(64, 16, 4)
            .slot(slot)
            .latestExecutionPayloadBid(latestExecutionPayloadBid)
            .build();
    final List<Transaction> transactions =
        dataStructureUtil.randomInclusionList(2).getTransactions().asList();

    final ChainHead head = mock(ChainHead.class);
    when(combinedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(state)));
    when(combinedChainDataClient.getChainHead()).thenReturn(Optional.of(head));
    when(head.getState()).thenReturn(SafeFuture.completedFuture(state));
    when(head.getExecutionBlockHash()).thenReturn(headHash);
    when(executionLayerChannel.engineGetInclusionList(headHash, slot))
        .thenReturn(SafeFuture.completedFuture(transactions));
    if (!fullHead) {
      when(executionLayerChannel.engineGetInclusionList(bidHash, slot))
          .thenReturn(
              SafeFuture.failedFuture(new IllegalArgumentException("Unknown parent block")));
    }

    final InclusionList expectedInclusionList =
        spec.atSlot(slot)
            .getSchemaDefinitions()
            .toVersionHeze()
            .orElseThrow()
            .getInclusionListSchema()
            .create(slot, validatorIndex, spec.getPreviousDutyDependentRoot(state), transactions);
    assertThatSafeFuture(inclusionListFactory.createInclusionList(slot, validatorIndex))
        .isCompletedWithValue(Optional.of(expectedInclusionList));

    verify(executionLayerChannel).engineGetInclusionList(headHash, slot);
  }

  @Test
  void getInclusionListShouldUseExecutionHashFromTheSelectedHead() {
    final UInt64 slot = UInt64.valueOf(12);
    final ChainHead head = mock(ChainHead.class);
    final Bytes32 headHash = dataStructureUtil.randomBytes32();
    final List<Transaction> transactions =
        dataStructureUtil.randomInclusionList(2).getTransactions().asList();
    when(combinedChainDataClient.getChainHead()).thenReturn(Optional.of(head));
    when(head.getExecutionBlockHash()).thenReturn(headHash);
    when(executionLayerChannel.engineGetInclusionList(headHash, slot))
        .thenReturn(SafeFuture.completedFuture(transactions));

    assertThatSafeFuture(inclusionListFactory.getInclusionList(slot))
        .isCompletedWithValue(Optional.of(transactions));
  }

  @Test
  void shouldNotRequestInclusionListsForAnOptimisticHead() {
    final UInt64 slot = UInt64.valueOf(12);
    final ChainHead head = mock(ChainHead.class);
    when(combinedChainDataClient.getChainHead()).thenReturn(Optional.of(head));
    when(head.isOptimistic()).thenReturn(true);

    assertThatSafeFuture(inclusionListFactory.createInclusionList(slot, UInt64.ZERO))
        .isCompletedExceptionallyWith(NodeSyncingException.class);
    assertThatSafeFuture(inclusionListFactory.getInclusionList(slot))
        .isCompletedExceptionallyWith(NodeSyncingException.class);

    verifyNoInteractions(executionLayerChannel);
  }

  @Test
  void createInclusionListShouldRejectPreHezeSlot() {
    final Spec transitionSpec = TestSpecFactory.createMinimalWithHezeForkEpoch(UInt64.ONE);
    final InclusionListFactory factory =
        new InclusionListFactory(executionLayerChannel, combinedChainDataClient, transitionSpec);
    final UInt64 preHezeSlot = transitionSpec.computeStartSlotAtEpoch(UInt64.ONE).minus(1);

    assertThatSafeFuture(factory.createInclusionList(preHezeSlot, UInt64.ZERO))
        .isCompletedExceptionallyWith(IllegalArgumentException.class);

    verifyNoInteractions(combinedChainDataClient, executionLayerChannel);
  }

  @Test
  void getInclusionListShouldRejectPreHezeSlot() {
    final Spec transitionSpec = TestSpecFactory.createMinimalWithHezeForkEpoch(UInt64.ONE);
    final InclusionListFactory factory =
        new InclusionListFactory(executionLayerChannel, combinedChainDataClient, transitionSpec);
    final UInt64 preHezeSlot = transitionSpec.computeStartSlotAtEpoch(UInt64.ONE).minus(1);

    assertThatSafeFuture(factory.getInclusionList(preHezeSlot))
        .isCompletedExceptionallyWith(IllegalArgumentException.class);

    verifyNoInteractions(combinedChainDataClient, executionLayerChannel);
  }
}
