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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigAndParent;
import tech.pegasys.teku.spec.config.SpecConfigLoader;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.pq.block.BlockProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.execution.ExecutionRequestsProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.EpochProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class PqSpecTest {

  @Test
  void aConfigWithOnlyThePqEpochStartsAtPq() {
    final SpecConfigAndParent<? extends SpecConfig> config =
        SpecConfigLoader.loadConfig("minimal", __ -> {}, Map.of("IZAR_FORK_EPOCH", "0"));
    final Spec spec = SpecFactory.create(config);

    assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.IZAR);
    assertThat(spec.getForkSchedule().getHighestSupportedMilestone()).isEqualTo(SpecMilestone.IZAR);
    assertThat(spec.getForkSchedule().getFork(SpecMilestone.IZAR).getEpoch())
        .isEqualTo(UInt64.ZERO);
    assertThat(spec.atEpoch(UInt64.valueOf(100)).getMilestone()).isEqualTo(SpecMilestone.IZAR);
  }

  @Test
  void anUnscheduledPqIsNotInTheSpec() {
    final Spec spec =
        SpecFactory.create(TestSpecFactory.createMinimalHeze().getSpecConfigAndParent());

    assertThat(spec.getForkSchedule().getHighestSupportedMilestone()).isEqualTo(SpecMilestone.HEZE);
    assertThat(spec.forMilestone(SpecMilestone.IZAR)).isNull();
  }

  @Test
  void testSpecsStartAtPq() {
    for (final Spec spec :
        new Spec[] {
          TestSpecFactory.createMinimalPq(),
          TestSpecFactory.createMainnetPq(),
          TestSpecFactory.createMinimal(SpecMilestone.IZAR),
          TestSpecFactory.createMainnet(SpecMilestone.IZAR),
          TestSpecFactory.create(SpecMilestone.IZAR, Eth2Network.MINIMAL)
        }) {
      assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.IZAR);
    }
  }

  @Test
  void pqBuildsOnHezesSchemasWithItsOwnLogic() {
    final SpecVersion pq = TestSpecFactory.createMinimalPq().getGenesisSpec();

    assertThat(pq.getSchemaDefinitions()).isInstanceOf(SchemaDefinitionsPq.class);
    assertThat(pq.getSchemaDefinitions().toVersionPq()).isPresent();
    assertThat(pq.getSchemaDefinitions().toVersionHeze()).isPresent();
    assertThat(SchemaDefinitionsPq.required(pq.getSchemaDefinitions())).isNotNull();
    assertThat(pq.getEpochProcessor()).isInstanceOf(EpochProcessorPq.class);
    assertThat(pq.getBlockProcessor()).isInstanceOf(BlockProcessorPq.class);
    assertThat(pq.getExecutionRequestsProcessor())
        .containsInstanceOf(ExecutionRequestsProcessorPq.class);
    assertThat(pq.getAttestationUtil()).isInstanceOf(AttestationUtilPq.class);
  }

  @Test
  void pqStartsAtGenesisOnly() {
    final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
    assertThat(spec.getGenesisSpec().getMilestone()).isEqualTo(SpecMilestone.HEZE);
    final BeaconState hezeState =
        new DataStructureUtil(spec).randomBeaconState(spec.computeStartSlotAtEpoch(UInt64.ONE));

    assertThatThrownBy(
            () ->
                spec.forMilestone(SpecMilestone.IZAR)
                    .getStateUpgrade()
                    .orElseThrow()
                    .upgrade(hezeState))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("PQ starts at genesis only");
  }
}
