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

package tech.pegasys.teku.spec.logic.versions.electra.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.BeaconStateElectra;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionRequestsProcessor;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(
    milestone = {
      SpecMilestone.ELECTRA,
      SpecMilestone.FULU,
      SpecMilestone.GLOAS,
      SpecMilestone.HEZE
    })
class ConsolidationRequestProcessingTest {
  private Spec spec;
  private SchemaDefinitionsElectra schemaDefinitions;
  private ExecutionRequestsProcessor processor;
  private BeaconStateElectra state;
  private Bytes20 sourceAddress;

  @BeforeEach
  void setUp(final SpecContext specContext) {
    spec = specContext.getSpec();
    final DataStructureUtil dataStructureUtil = specContext.getDataStructureUtil();
    schemaDefinitions = SchemaDefinitionsElectra.required(spec.getGenesisSchemaDefinitions());
    processor = spec.getExecutionRequestsProcessor(UInt64.ZERO);
    sourceAddress = dataStructureUtil.randomBytes20();
    final UInt64 effectiveBalance =
        spec.getGenesisSpecConfig().toVersionElectra().orElseThrow().getMinActivationBalance();
    state =
        BeaconStateElectra.required(
            dataStructureUtil
                .stateBuilder(specContext.getSpecMilestone(), 256, 0)
                .slot(spec.computeStartSlotAtEpoch(UInt64.valueOf(1000)))
                .build()
                .updated(
                    s -> {
                      for (int i = 0; i < s.getValidators().size(); i++) {
                        s.getValidators()
                            .update(
                                i,
                                v ->
                                    v.withActivationEpoch(UInt64.ZERO)
                                        .withExitEpoch(FAR_FUTURE_EPOCH)
                                        .withEffectiveBalance(effectiveBalance));
                      }
                      s.getValidators().update(0, v -> v.withWithdrawalCredentials(credentials(2)));
                      s.getValidators().update(1, v -> v.withWithdrawalCredentials(credentials(2)));
                    }));
  }

  @TestTemplate
  void successfulConsolidationExitsOnlyTheSourceAndQueuesTheTransfer() {
    processConsolidation(0, 1);

    assertThat(state.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getValidators().get(0).getWithdrawableEpoch())
        .isEqualTo(
            state
                .getValidators()
                .get(0)
                .getExitEpoch()
                .plus(spec.getGenesisSpecConfig().getMinValidatorWithdrawabilityDelay()));
    assertThat(state.getValidators().get(1).getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getPendingConsolidations()).hasSize(1);
    assertThat(state.getPendingConsolidations().get(0).getSourceIndex()).isZero();
    assertThat(state.getPendingConsolidations().get(0).getTargetIndex()).isEqualTo(1);
  }

  @TestTemplate
  void credentialSwitchDoesNotInitiateAnExitOrQueueAConsolidation() {
    state =
        BeaconStateElectra.required(
            state.updated(
                s ->
                    s.getValidators().update(0, v -> v.withWithdrawalCredentials(credentials(1)))));

    processConsolidation(0, 0);

    assertThat(state.getValidators().get(0).getWithdrawalCredentials()).isEqualTo(credentials(2));
    assertThat(state.getValidators().get(0).getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getPendingConsolidations()).isEmpty();
  }

  private void processConsolidation(final int sourceIndex, final int targetIndex) {
    final ConsolidationRequest request =
        schemaDefinitions
            .getConsolidationRequestSchema()
            .create(
                sourceAddress,
                state.getValidators().get(sourceIndex).getPublicKey(),
                state.getValidators().get(targetIndex).getPublicKey());
    state =
        BeaconStateElectra.required(
            state.updated(s -> processor.processConsolidationRequests(s, List.of(request))));
  }

  private Bytes32 credentials(final int prefix) {
    return Bytes32.wrap(
        Bytes.concatenate(
            Bytes.of(prefix), Bytes.wrap(new byte[11]), sourceAddress.getWrappedBytes()));
  }
}
