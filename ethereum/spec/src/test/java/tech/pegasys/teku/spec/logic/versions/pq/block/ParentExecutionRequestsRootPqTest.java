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

package tech.pegasys.teku.spec.logic.versions.pq.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** The root that the bid of a full parent committed to its execution requests under. */
class ParentExecutionRequestsRootPqTest {
  private static final UInt64 LAST_HEZE_SLOT = UInt64.valueOf(7);
  private static final UInt64 FIRST_IZAR_SLOT = UInt64.valueOf(8);

  private final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BlockProcessorPq blockProcessor =
      (BlockProcessorPq) spec.forMilestone(SpecMilestone.IZAR).getBlockProcessor();

  @Test
  void aParentFromIzarCommitsToAllNineLists() throws Exception {
    final ExecutionRequests requests = dataStructureUtil.randomExecutionRequests(FIRST_IZAR_SLOT);

    assertThat(
            blockProcessor.computeParentExecutionRequestsRoot(
                stateWithBidAt(FIRST_IZAR_SLOT), requests))
        .isEqualTo(requests.hashTreeRoot());
  }

  @Test
  void aParentFromBeforeIzarCommitsToHezesLists() throws Exception {
    final ExecutionRequests hezeRequests =
        dataStructureUtil.randomExecutionRequests(LAST_HEZE_SLOT);
    final ExecutionRequests requests =
        spec.getParentExecutionRequestsForSlot(FIRST_IZAR_SLOT, hezeRequests);

    assertThat(
            blockProcessor.computeParentExecutionRequestsRoot(
                stateWithBidAt(LAST_HEZE_SLOT), requests))
        .isEqualTo(hezeRequests.hashTreeRoot());
  }

  @Test
  void aParentFromBeforeIzarHasNoRequestsOfTheNewDepositContract() {
    final ExecutionRequests requests = dataStructureUtil.randomExecutionRequests(FIRST_IZAR_SLOT);

    assertThatThrownBy(
            () ->
                blockProcessor.computeParentExecutionRequestsRoot(
                    stateWithBidAt(LAST_HEZE_SLOT), requests))
        .isInstanceOf(BlockProcessingException.class)
        .hasMessageContaining("before the Izar upgrade");
  }

  private BeaconStatePq stateWithBidAt(final UInt64 slot) {
    final ExecutionPayloadBid bid = mock(ExecutionPayloadBid.class);
    when(bid.getSlot()).thenReturn(slot);
    final BeaconStatePq state = mock(BeaconStatePq.class);
    when(state.getLatestExecutionPayloadBid()).thenReturn(bid);
    return state;
  }
}
