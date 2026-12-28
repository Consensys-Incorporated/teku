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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.interop.GenesisStateBuilder;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BlockProcessorHezeTest {
  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void processAndValidateBlock_shouldNotReadRemovedDeposits() {
    final BeaconState state = dataStructureUtil.randomBeaconState();
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock();
    final BlockProcessor blockProcessor = spec.getGenesisSpec().getBlockProcessor();

    try (final LogCaptor logCaptor = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      // The random BLS to execution changes fail pre-processing validation, after the retry that
      // would apply the block's deposits
      assertThatThrownBy(
              () ->
                  blockProcessor.processAndValidateBlock(
                      block,
                      state,
                      IndexedAttestationCache.NOOP,
                      BLSSignatureVerifier.NOOP,
                      Optional.empty()))
          .isInstanceOf(StateTransitionException.class);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
  }

  @Test
  void applyParentExecutionPayload_shouldQueueDepositRequestOnFirstHezeSlot() throws Exception {
    final UInt64 hezeForkEpoch = UInt64.valueOf(2);
    final Spec transitionSpec =
        TestSpecFactory.createMinimalWithCapellaDenebElectraFuluGloasAndHezeForkEpoch(
            ZERO, ZERO, ZERO, ZERO, ZERO, hezeForkEpoch);
    final UInt64 hezeForkSlot = transitionSpec.computeStartSlotAtEpoch(hezeForkEpoch);
    final SpecVersion hezeSpecVersion = transitionSpec.atEpoch(hezeForkEpoch);
    final BeaconState genesisState =
        new GenesisStateBuilder().spec(transitionSpec).addMockValidators(64).build();
    final BeaconState hezeState = transitionSpec.processSlots(genesisState, hezeForkSlot);
    assertThat(hezeState).isInstanceOf(BeaconStateHeze.class);
    final MutableBeaconStateGloas state = BeaconStateGloas.required(hezeState).createWritableCopy();
    assertThat(state.getPendingDeposits()).isEmpty();

    final DepositRequest depositRequest =
        new DataStructureUtil(transitionSpec).randomDepositRequest();
    final ExecutionRequests requests =
        SchemaDefinitionsGloas.required(hezeSpecVersion.getSchemaDefinitions())
            .getExecutionRequestsSchema()
            .createBuilder()
            .deposits(List.of(depositRequest))
            .build();

    try (final LogCaptor logCaptor = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      ((BlockProcessorHeze) hezeSpecVersion.getBlockProcessor())
          .applyParentExecutionPayload(
              state,
              requests,
              hezeSpecVersion.beaconStateMutators().createValidatorExitContextSupplier(state));
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    assertThat(state.getPendingDeposits()).hasSize(1);
    final PendingDeposit pendingDeposit = state.getPendingDeposits().get(0);
    assertThat(pendingDeposit.getPublicKey()).isEqualTo(depositRequest.getPubkey());
    assertThat(pendingDeposit.getAmount()).isEqualTo(depositRequest.getAmount());
    assertThat(pendingDeposit.getSlot()).isEqualTo(hezeForkSlot);
  }
}
