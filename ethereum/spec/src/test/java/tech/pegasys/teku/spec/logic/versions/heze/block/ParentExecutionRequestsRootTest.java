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

package tech.pegasys.teku.spec.logic.versions.heze.block;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ParentExecutionRequestsRootTest {
  private final Spec spec =
      TestSpecFactory.createMinimalWithCapellaDenebElectraFuluGloasAndHezeForkEpoch(
          UInt64.ZERO, UInt64.ZERO, UInt64.ZERO, UInt64.ZERO, UInt64.ZERO, UInt64.valueOf(2));
  private final UInt64 forkSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(2));
  private final DataStructureUtil data = new DataStructureUtil(spec);
  private final SchemaDefinitionsHeze schemas =
      SchemaDefinitionsHeze.required(spec.atSlot(forkSlot).getSchemaDefinitions());
  private final ExecutionRequests gloasRequests =
      new DataStructureUtil(TestSpecFactory.createMinimalGloas())
          .randomExecutionRequests(UInt64.ZERO);
  private final ExecutionRequests requests =
      schemas
          .getExecutionRequestsSchema()
          .createBuilder()
          .deposits(gloasRequests.getDeposits())
          .withdrawals(gloasRequests.getWithdrawals())
          .consolidations(gloasRequests.getConsolidations())
          .builderDeposits(gloasRequests::getBuilderDeposits)
          .builderExits(gloasRequests::getBuilderExits)
          .build();
  private final Bytes32 gloasRoot = gloasRequests.hashTreeRoot();
  private final BlockProcessorHeze processor =
      spy((BlockProcessorHeze) spec.atSlot(forkSlot).getBlockProcessor());

  @Test
  void preForkBidUsesGloasRootEvenWhenHeaderIsAfterFork() {
    assertThatCode(() -> validate(forkSlot.minus(1), forkSlot.plus(8), gloasRoot))
        .doesNotThrowAnyException();
  }

  @Test
  void preForkBidRejectsHezeRoot() {
    assertThatThrownBy(() -> validate(forkSlot.minus(1), forkSlot, requests.hashTreeRoot()))
        .isInstanceOf(BlockProcessingException.class);
  }

  @Test
  void atForkBidUsesHezeRootEvenWhenHeaderIsBeforeFork() {
    assertThatCode(() -> validate(forkSlot, forkSlot.minus(1), requests.hashTreeRoot()))
        .doesNotThrowAnyException();
  }

  @Test
  void postForkBidRejectsGloasRoot() {
    assertThatThrownBy(() -> validate(forkSlot.plus(1), forkSlot.plus(1), gloasRoot))
        .isInstanceOf(BlockProcessingException.class);
  }

  @ParameterizedTest(name = "validatorRegistrations={0}")
  @ValueSource(booleans = {true, false})
  void preForkBidRejectsNonemptyPqRequestsEvenWithMatchingGloasRoot(
      final boolean validatorRegistrations) {
    final ExecutionRequests random = data.randomExecutionRequests(forkSlot);
    final ExecutionRequests pqRequests =
        schemas
            .getExecutionRequestsSchema()
            .createBuilder()
            .deposits(gloasRequests.getDeposits())
            .withdrawals(gloasRequests.getWithdrawals())
            .consolidations(gloasRequests.getConsolidations())
            .builderDeposits(gloasRequests::getBuilderDeposits)
            .builderExits(gloasRequests::getBuilderExits)
            .validatorPqRegistrations(
                () -> validatorRegistrations ? random.getValidatorPqRegistrations() : List.of())
            .builderPqRegistrations(
                () -> validatorRegistrations ? List.of() : random.getBuilderPqRegistrations())
            .build();
    assertThatThrownBy(() -> validate(forkSlot.minus(1), forkSlot, gloasRoot, pqRequests))
        .isInstanceOf(BlockProcessingException.class)
        .hasMessage("Pre-Heze parent cannot contain PQ registrations");
  }

  private void validate(final UInt64 bidSlot, final UInt64 headerSlot, final Bytes32 root)
      throws BlockProcessingException {
    validate(bidSlot, headerSlot, root, requests);
  }

  private void validate(
      final UInt64 bidSlot,
      final UInt64 headerSlot,
      final Bytes32 root,
      final ExecutionRequests parentRequests)
      throws BlockProcessingException {
    final MutableBeaconStateHeze state =
        BeaconStateHeze.required(schemas.getBeaconStateSchema().createEmpty()).createWritableCopy();
    state.setSlot(forkSlot.plus(16));
    final Bytes32 blockHash = data.randomBytes32();
    state.setLatestExecutionPayloadBid(
        data.randomExecutionPayloadBid(bidSlot, UInt64.ZERO, blockHash, root));
    state.setLatestBlockHeader(
        new BeaconBlockHeader(headerSlot, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, Bytes32.ZERO));
    final BeaconBlock block = mock(BeaconBlock.class);
    final BeaconBlockBodyGloas body = mock(BeaconBlockBodyGloas.class);
    final SignedExecutionPayloadBid signedBid = mock(SignedExecutionPayloadBid.class);
    final ExecutionPayloadBid bid = mock(ExecutionPayloadBid.class);
    when(block.getBody()).thenReturn(body);
    when(body.toVersionGloas()).thenReturn(Optional.of(body));
    when(body.getParentExecutionRequests()).thenReturn(parentRequests);
    when(body.getSignedExecutionPayloadBid()).thenReturn(signedBid);
    when(signedBid.getMessage()).thenReturn(bid);
    when(bid.getParentBlockHash()).thenReturn(blockHash);
    doNothing().when(processor).applyParentExecutionPayload(any(), any(), any());
    processor.processParentExecutionPayload(state, block, () -> null);
  }
}
