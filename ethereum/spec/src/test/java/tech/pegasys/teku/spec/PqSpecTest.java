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

package tech.pegasys.teku.spec;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigAndParent;
import tech.pegasys.teku.spec.config.SpecConfigLoader;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.heze.statetransition.epoch.EpochProcessorHeze;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class PqSpecTest {

  @Test
  void aConfigWithOnlyThePqEpochStartsAtPq() {
    final SpecConfigAndParent<? extends SpecConfig> config =
        SpecConfigLoader.loadConfig("minimal", __ -> {}, Map.of("PQ_FORK_EPOCH", "0"));
    final Spec spec = SpecFactory.create(config);

    assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.PQ);
    assertThat(spec.getForkSchedule().getHighestSupportedMilestone()).isEqualTo(SpecMilestone.PQ);
    assertThat(spec.getForkSchedule().getFork(SpecMilestone.PQ).getEpoch()).isEqualTo(UInt64.ZERO);
    assertThat(spec.atEpoch(UInt64.valueOf(100)).getMilestone()).isEqualTo(SpecMilestone.PQ);
  }

  @Test
  void anUnscheduledPqIsNotInTheSpec() {
    final Spec spec =
        SpecFactory.create(TestSpecFactory.createMinimalHeze().getSpecConfigAndParent());

    assertThat(spec.getForkSchedule().getHighestSupportedMilestone()).isEqualTo(SpecMilestone.HEZE);
    assertThat(spec.forMilestone(SpecMilestone.PQ)).isNull();
  }

  @Test
  void testSpecsStartAtPq() {
    for (final Spec spec :
        new Spec[] {
          TestSpecFactory.createMinimalPq(),
          TestSpecFactory.createMainnetPq(),
          TestSpecFactory.createMinimal(SpecMilestone.PQ),
          TestSpecFactory.createMainnet(SpecMilestone.PQ),
          TestSpecFactory.create(SpecMilestone.PQ, Eth2Network.MINIMAL)
        }) {
      assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.PQ);
    }
  }

  @Test
  void pqBuildsOnHeze() {
    final SpecVersion pq = TestSpecFactory.createMinimalPq().getGenesisSpec();

    assertThat(pq.getSchemaDefinitions()).isInstanceOf(SchemaDefinitionsPq.class);
    assertThat(pq.getSchemaDefinitions().toVersionPq()).isPresent();
    assertThat(pq.getSchemaDefinitions().toVersionHeze()).isPresent();
    assertThat(SchemaDefinitionsPq.required(pq.getSchemaDefinitions())).isNotNull();
    // Heze's epoch processor has the EIP-8365 deposit rule
    assertThat(pq.getEpochProcessor()).isInstanceOf(EpochProcessorHeze.class);
  }

  @Test
  void upgradeFromHezeSetsThePqForkVersion() {
    final Spec spec = TestSpecFactory.createMinimalWithPqForkEpoch(UInt64.ONE);
    final SpecConfig config = spec.getGenesisSpecConfig();
    assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.HEZE);
    final UInt64 forkSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final BeaconState hezeState = new DataStructureUtil(spec).randomBeaconState(forkSlot);

    final BeaconState pqState =
        spec.forMilestone(SpecMilestone.PQ).getStateUpgrade().orElseThrow().upgrade(hezeState);

    assertThat(pqState.getFork())
        .isEqualTo(
            new Fork(
                hezeState.getFork().getCurrentVersion(), config.getPqForkVersion(), UInt64.ONE));
    assertThat(pqState.getValidators()).isEqualTo(hezeState.getValidators());
    assertThat(pqState.getSlot()).isEqualTo(forkSlot);
  }
}
