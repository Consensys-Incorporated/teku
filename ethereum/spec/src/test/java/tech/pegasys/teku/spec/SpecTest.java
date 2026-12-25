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

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

class SpecTest {
  final Spec spec = TestSpecFactory.createMinimalAltair();
  final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StorageSystem storageSystem =
      InMemoryStorageSystemBuilder.buildDefault(StateStorageMode.PRUNE, spec);
  private final ChainBuilder chainBuilder = storageSystem.chainBuilder();

  @Test
  void shouldWindStateForwardIfOutsidePeriod() {
    chainBuilder.generateGenesis();
    chainBuilder.generateBlocksUpToSlot(8);
    final List<SignedBlockAndState> chain = chainBuilder.finalizeCurrentChain(Optional.empty());

    // the important thing here is that we get a response, we don't fail, even though slot 100 is
    // well beyond the finalized slot (in epoch 4)
    assertThat(
            spec.computeSubnetForAttestation(
                chain.getLast().getState(), dataStructureUtil.randomAttestation(100)))
        .isEqualTo(48);
  }

  @Test
  void shouldNotComputeFirstSlotWithDataColumnSidecarSupportWhenFuluIsUnsupported() {
    final Spec electraSpec = TestSpecFactory.createMinimalElectra();

    assertThat(electraSpec.computeFirstSlotWithDataColumnSidecarSupport()).isEmpty();
  }

  @Test
  void shouldComputeFirstSlotWithDataColumnSidecarSupportWhenFuluIsSupported() {
    final UInt64 fuluForkEpoch = UInt64.valueOf(12);
    final Spec fuluSpec = TestSpecFactory.createMinimalWithFuluForkEpoch(fuluForkEpoch);

    assertThat(fuluSpec.computeFirstSlotWithDataColumnSidecarSupport())
        .contains(fuluSpec.computeStartSlotAtEpoch(fuluForkEpoch));
  }

  @Test
  void isMilestoneActivationEpoch_shouldOnlyMatchTheForkEpoch() {
    final UInt64 gloasForkEpoch = UInt64.valueOf(3);
    final Spec gloasSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(gloasForkEpoch);

    assertThat(
            gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, gloasForkEpoch.decrement()))
        .isFalse();
    assertThat(gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, gloasForkEpoch)).isTrue();
    assertThat(
            gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, gloasForkEpoch.increment()))
        .isFalse();
    assertThat(gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, UInt64.ZERO)).isFalse();
  }

  @Test
  void isMilestoneActivationEpoch_shouldMatchGenesisWhenActiveFromGenesis() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();

    assertThat(gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, UInt64.ZERO)).isTrue();
    assertThat(gloasSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, UInt64.ONE)).isFalse();
  }

  @Test
  void isMilestoneActivationEpoch_shouldNeverMatchWhenMilestoneIsNotScheduled() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();

    assertThat(fuluSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, UInt64.ZERO)).isFalse();
    assertThat(fuluSpec.isMilestoneActivationEpoch(SpecMilestone.GLOAS, UInt64.valueOf(1000)))
        .isFalse();
  }

  @Test
  void areProposerPreferencesBroadcastAtEpoch_shouldExcludeTheIzarUpgradeEpoch() {
    final UInt64 izarForkEpoch = UInt64.valueOf(3);
    final Spec izarSpec = TestSpecFactory.createMinimalWithIzarForkEpoch(izarForkEpoch);

    assertThat(izarSpec.areProposerPreferencesBroadcastAtEpoch(izarForkEpoch.decrement())).isTrue();
    assertThat(izarSpec.areProposerPreferencesBroadcastAtEpoch(izarForkEpoch)).isFalse();
    assertThat(izarSpec.areProposerPreferencesBroadcastAtEpoch(izarForkEpoch.increment())).isTrue();
    // the upgrade epoch still requires builder preferences
    assertThat(izarSpec.areProposerAndBuilderPreferencesRequiredAtEpoch(izarForkEpoch)).isTrue();
  }

  @Test
  void areProposerPreferencesBroadcastAtEpoch_shouldIncludeGenesisWhenIzarIsActiveFromGenesis() {
    assertThat(
            TestSpecFactory.createMinimalPq().areProposerPreferencesBroadcastAtEpoch(UInt64.ZERO))
        .isTrue();
  }

  @Test
  void areProposerPreferencesBroadcastAtEpoch_shouldOnlyMatchFromGloas() {
    final UInt64 gloasForkEpoch = UInt64.valueOf(3);
    final Spec gloasSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(gloasForkEpoch);

    assertThat(gloasSpec.areProposerPreferencesBroadcastAtEpoch(gloasForkEpoch.decrement()))
        .isFalse();
    assertThat(gloasSpec.areProposerPreferencesBroadcastAtEpoch(gloasForkEpoch)).isTrue();
  }

  @Test
  void isTimeReached_shouldReturnFalseWhenTimeNotReached() {
    final UInt64 currentTimeMillis = UInt64.valueOf(1_000);

    assertThat(spec.isTimeReached(currentTimeMillis, currentTimeMillis.plus(1))).isFalse();
  }

  @Test
  void isTimeReached_shouldReturnTrueWhenTimeMatches() {
    final UInt64 currentTimeMillis = UInt64.valueOf(1_000);

    assertThat(spec.isTimeReached(currentTimeMillis, currentTimeMillis)).isTrue();
  }

  @Test
  void isBeforeTimeInSlot_shouldExcludeAllowedTimeInSlot() {
    final UInt64 genesisTimeMillis = UInt64.valueOf(1_000);
    final UInt64 slot = UInt64.valueOf(3);
    final UInt64 slotStartTimeMillis = spec.computeTimeMillisAtSlot(slot, genesisTimeMillis);
    final int timeInSlotMillisExclusive = 2_000;

    assertThat(
            spec.isBeforeTimeInSlot(
                slot,
                genesisTimeMillis,
                slotStartTimeMillis.plus(timeInSlotMillisExclusive).minus(1),
                timeInSlotMillisExclusive))
        .isTrue();
    assertThat(
            spec.isBeforeTimeInSlot(
                slot,
                genesisTimeMillis,
                slotStartTimeMillis.plus(timeInSlotMillisExclusive),
                timeInSlotMillisExclusive))
        .isFalse();
  }
}
