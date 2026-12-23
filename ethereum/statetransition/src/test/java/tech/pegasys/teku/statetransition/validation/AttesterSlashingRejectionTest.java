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

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.util.BeaconBlockBodyLists;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class AttesterSlashingRejectionTest {
  private final Spec spec = TestSpecFactory.createMinimalWithGloasForkEpoch(UInt64.ONE);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final UInt64 firstGloasSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
  private final UInt64 lastFuluSlot = firstGloasSlot.decrement();

  @ParameterizedTest
  @EnumSource(SpecMilestone.class)
  void appliesToGloasAndHezeOnlyWhenEnabled(final SpecMilestone milestone) {
    // Attester slashings are expected to return at Izar
    final boolean expected = milestone == SpecMilestone.GLOAS || milestone == SpecMilestone.HEZE;
    assertThat(ENABLED.appliesTo(milestone)).isEqualTo(expected);
    assertThat(DISABLED.appliesTo(milestone)).isFalse();
  }

  @Test
  void rejectsBlockWithAttesterSlashingFromFirstGloasSlot() {
    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(lastFuluSlot, 1))).isFalse();
    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(firstGloasSlot, 1))).isTrue();
  }

  @Test
  void acceptsGloasBlockWithoutAttesterSlashings() {
    assertThat(ENABLED.rejectsBlock(spec, blockWithAttesterSlashings(firstGloasSlot, 0))).isFalse();
  }

  @Test
  void acceptsGloasBlockWithAttesterSlashingWhenDisabled() {
    assertThat(DISABLED.rejectsBlock(spec, blockWithAttesterSlashings(firstGloasSlot, 1)))
        .isFalse();
  }

  private SignedBeaconBlock blockWithAttesterSlashings(final UInt64 slot, final int count) {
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
