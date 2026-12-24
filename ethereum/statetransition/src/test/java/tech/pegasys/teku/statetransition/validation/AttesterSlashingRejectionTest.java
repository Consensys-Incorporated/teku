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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.statetransition.validation.AttesterSlashingRejection.DISABLED;
import static tech.pegasys.teku.statetransition.validation.AttesterSlashingRejection.ENABLED;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecFactory;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.util.BeaconBlockBodyLists;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class AttesterSlashingRejectionTest {
  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS", "HEZE"})
  void appliesFromConfiguredEpochOnlyWhenEnabled(final SpecMilestone milestone) {
    final Spec spec = specDisablingSlashingsFrom(milestone, UInt64.ONE);
    final UInt64 firstDisabledSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 lastEnabledSlot = firstDisabledSlot.decrement();

    assertThat(ENABLED.appliesAt(spec, lastEnabledSlot)).isFalse();
    assertThat(ENABLED.appliesAt(spec, firstDisabledSlot)).isTrue();
    assertThat(DISABLED.appliesAt(spec, firstDisabledSlot)).isFalse();

    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(spec, lastEnabledSlot, 1)))
        .isFalse();
    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(spec, firstDisabledSlot, 1)))
        .isTrue();
    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(spec, firstDisabledSlot, 0)))
        .isFalse();
    assertThat(DISABLED.rejectsBlock(spec, blockWithAttesterSlashings(spec, firstDisabledSlot, 1)))
        .isFalse();
  }

  @ParameterizedTest
  @EnumSource(SpecMilestone.class)
  void neverAppliesWhenEpochIsNotConfigured(final SpecMilestone milestone) {
    final Spec spec = TestSpecFactory.createMinimal(milestone);

    assertThat(ENABLED.appliesAt(spec, UInt64.ZERO)).isFalse();
    assertThat(ENABLED.appliesAt(spec, UInt64.valueOf(1_000_000))).isFalse();
  }

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS", "HEZE"},
      mode = Mode.EXCLUDE)
  void neverAppliesOutsideFuluToHeze(final SpecMilestone milestone) {
    // Izar enables attester slashings again
    final Spec spec =
        TestSpecFactory.create(
            milestone,
            Eth2Network.MINIMAL,
            __ -> {},
            Map.of("ATTESTER_SLASHINGS_DISABLED_EPOCH", "0"));

    assertThat(ENABLED.appliesAt(spec, UInt64.ZERO)).isFalse();
  }

  @Test
  void appliesFromMainnetEpochBeforeGloas() {
    final Spec spec = SpecFactory.create("mainnet");
    final UInt64 firstDisabledSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(501248));

    assertThat(ENABLED.appliesAt(spec, firstDisabledSlot.decrement())).isFalse();
    assertThat(ENABLED.appliesAt(spec, firstDisabledSlot)).isTrue();
    assertThat(spec.atSlot(firstDisabledSlot).getMilestone()).isEqualTo(SpecMilestone.FULU);
    // Still applies once Gloas is active
    assertThat(ENABLED.appliesAt(spec, spec.computeStartSlotAtEpoch(UInt64.valueOf(505600))))
        .isTrue();
  }

  private static Spec specDisablingSlashingsFrom(
      final SpecMilestone milestone, final UInt64 epoch) {
    return TestSpecFactory.createMinimalWithAttesterSlashingsDisabledEpoch(milestone, epoch);
  }

  private SignedBeaconBlock blockWithAttesterSlashings(
      final Spec spec, final UInt64 slot, final int count) {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final SszList<AttesterSlashing> slashings =
        BeaconBlockBodyLists.ofSpecAtSlot(spec, slot)
            .createAttesterSlashings(
                Stream.generate(() -> dataStructureUtil.randomAttesterSlashingAtSlot(slot))
                    .limit(count)
                    .toArray(AttesterSlashing[]::new));
    return dataStructureUtil.signedBlock(
        dataStructureUtil.randomBeaconBlock(
            slot,
            dataStructureUtil.randomBeaconBlockBody(
                slot, builder -> builder.attesterSlashings(slashings))));
  }
}
