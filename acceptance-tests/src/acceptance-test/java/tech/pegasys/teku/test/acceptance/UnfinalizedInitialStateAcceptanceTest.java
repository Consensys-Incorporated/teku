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

package tech.pegasys.teku.test.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.test.acceptance.dsl.AcceptanceTestBase;
import tech.pegasys.teku.test.acceptance.dsl.TekuBeaconNode;
import tech.pegasys.teku.test.acceptance.dsl.TekuNodeConfigBuilder;

public class UnfinalizedInitialStateAcceptanceTest extends AcceptanceTestBase {

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldSyncFromUnfinalizedInitialState(final SpecMilestone milestone) throws Exception {
    final TekuBeaconNode primaryNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone).withSubscribeAllCustodySubnetsEnabled().build());
    primaryNode.start();
    final UInt64 genesisTime = primaryNode.getGenesisTime();
    final Spec spec = primaryNode.getSpec();

    // the epoch 1 state is not finalized while epoch 2 is running
    final UInt64 initialStateSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 startSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(2));
    primaryNode.waitFor(
        () -> assertThat(primaryNode.getHeadBlock().getSlot()).isGreaterThanOrEqualTo(startSlot),
        3,
        TimeUnit.MINUTES);

    final TekuBeaconNode lateJoiningNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone)
                .withGenesisTime(genesisTime.intValue())
                .withPeers(primaryNode)
                .withInteropValidators(0, 0)
                .withInitialStateUrl(
                    primaryNode.getBeaconRestApiUrl()
                        + "/eth/v2/debug/beacon/states/"
                        + initialStateSlot)
                .withUnfinalizedInitialStateEnabled()
                .build());
    lateJoiningNode.start();

    lateJoiningNode.waitForLogMessageContaining("is too recent to be finalized");
    lateJoiningNode.waitUntilInSyncWith(primaryNode);

    // keeps following the chain once it finalizes past the initial state
    lateJoiningNode.waitFor(
        () ->
            assertThat(lateJoiningNode.getFinalizedBlock().getSlot())
                .isGreaterThan(initialStateSlot),
        5,
        TimeUnit.MINUTES);
    lateJoiningNode.waitUntilInSyncWith(primaryNode);
  }

  private TekuNodeConfigBuilder createConfigBuilder(final SpecMilestone milestone)
      throws Exception {
    final TekuNodeConfigBuilder configBuilder =
        TekuNodeConfigBuilder.createBeaconNode()
            .withNetwork("minimal")
            .withRealNetwork()
            .withAltairEpoch(UInt64.ZERO)
            .withBellatrixEpoch(UInt64.ZERO)
            .withCapellaEpoch(UInt64.ZERO)
            .withDenebEpoch(UInt64.ZERO)
            .withElectraEpoch(UInt64.ZERO)
            .withFuluEpoch(UInt64.ZERO)
            .withTerminalBlockHash(DEFAULT_EL_GENESIS_HASH, 0)
            .withStubExecutionEngine()
            .withValidatorProposerDefaultFeeRecipient("0xFE3B557E8Fb62b89F4916B721be55cEb828dBd73");
    if (milestone.isGreaterThanOrEqualTo(SpecMilestone.GLOAS)) {
      configBuilder.withGloasEpoch(UInt64.ZERO);
    }
    return configBuilder;
  }
}
