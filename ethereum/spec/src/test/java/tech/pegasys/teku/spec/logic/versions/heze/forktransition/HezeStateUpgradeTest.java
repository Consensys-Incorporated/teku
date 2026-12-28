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

package tech.pegasys.teku.spec.logic.versions.heze.forktransition;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;

import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.datastructures.interop.GenesisStateBuilder;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;
import tech.pegasys.teku.spec.logic.common.forktransition.StateUpgrade;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class HezeStateUpgradeTest {

  private static final UInt64 HEZE_FORK_EPOCH = UInt64.valueOf(2);

  private final Spec spec =
      TestSpecFactory.createMinimalWithCapellaDenebElectraFuluGloasAndHezeForkEpoch(
          ZERO, ZERO, ZERO, ZERO, ZERO, HEZE_FORK_EPOCH);
  private final SpecVersion hezeSpecVersion = spec.atEpoch(HEZE_FORK_EPOCH);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void shouldCopyLatestExecutionPayloadBid() {
    final BeaconStateGloas preState = createPreState(UInt64.valueOf(64), UInt64.valueOf(64));

    final BeaconStateGloas postState = getHezeStateUpgrade().upgrade(preState);

    assertThat(postState.getLatestExecutionPayloadBid())
        .isEqualTo(preState.getLatestExecutionPayloadBid());
    assertThat(BeaconStateHeze.required(postState).getValidatorPqRegistrations()).isEmpty();
    assertThat(BeaconStateHeze.required(postState).getBuilderPqRegistrations()).isEmpty();
  }

  /**
   * Networks that start at Fulu or later never set {@code deposit_requests_start_index}, so the
   * upgrade must not require the Eth1 deposit bridge to be finished (consensus-specs #5813).
   */
  @Test
  void shouldUpgradeWhenDepositRequestsStartIndexIsUnset() {
    final BeaconStateGloas preState =
        createPreState(UInt64.valueOf(10), SpecConfigHeze.UNSET_DEPOSIT_REQUESTS_START_INDEX);

    final BeaconStateGloas postState = getHezeStateUpgrade().upgrade(preState);

    assertThat(postState).isInstanceOf(BeaconStateHeze.class);
    assertThat(postState.getFork().getCurrentVersion())
        .isEqualTo(SpecConfigHeze.required(hezeSpecVersion.getConfig()).getHezeForkVersion());
  }

  @Test
  void shouldDropRemovedFieldsWithoutAccessingThemOnTheHezeState() {
    final BeaconStateGloas preState = createPreState(UInt64.valueOf(64), UInt64.valueOf(64));

    try (final LogCaptor logCaptor = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      final BeaconStateGloas postState = getHezeStateUpgrade().upgrade(preState);

      assertThat(postState).isInstanceOf(BeaconStateHeze.class);
      assertThat(postState.getSchema().getFieldIndex(BeaconStateFields.ETH1_DATA)).isEqualTo(-1);
      assertThat(postState.getValidators()).isEqualTo(preState.getValidators());
      assertThat(postState.getPendingDeposits()).isEqualTo(preState.getPendingDeposits());
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
  }

  @Test
  void shouldKeepProgressiveTotalBalancesAcrossTheFork() throws Exception {
    final BeaconState genesisState =
        new GenesisStateBuilder().spec(spec).addMockValidators(64).build();

    final BeaconState postState =
        spec.processSlots(genesisState, spec.computeStartSlotAtEpoch(HEZE_FORK_EPOCH));

    assertThat(postState).isInstanceOf(BeaconStateHeze.class);
    assertThat(
            BeaconStateCache.getTransitionCaches(postState)
                .getProgressiveTotalBalances()
                .getTotalBalances(hezeSpecVersion.getConfig()))
        .isPresent();
  }

  private BeaconStateGloas createPreState(
      final UInt64 eth1DepositIndex, final UInt64 depositRequestsStartIndex) {
    final UInt64 hezeForkSlot = spec.computeStartSlotAtEpoch(HEZE_FORK_EPOCH);
    return BeaconStateGloas.required(
        dataStructureUtil
            .stateBuilderGloas(64, 0, 0)
            .slot(hezeForkSlot)
            .eth1DepositIndex(eth1DepositIndex)
            .depositRequestsStartIndex(depositRequestsStartIndex)
            .build());
  }

  @SuppressWarnings("unchecked")
  private StateUpgrade<BeaconStateGloas> getHezeStateUpgrade() {
    return (StateUpgrade<BeaconStateGloas>) hezeSpecVersion.getStateUpgrade().orElseThrow();
  }
}
