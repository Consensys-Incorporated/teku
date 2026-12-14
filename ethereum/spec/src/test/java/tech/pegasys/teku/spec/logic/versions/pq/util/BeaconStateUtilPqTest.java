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

package tech.pegasys.teku.spec.logic.versions.pq.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetsSchema;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BeaconStateUtilPqTest {
  private static final UInt64 SLOT = UInt64.valueOf(19);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void forkChoiceWeighsOnlyTheUnslashedCore() {
    final BeaconState state = createState(spec, dataStructureUtil);

    final List<UInt64> balances =
        spec.getBeaconStateUtil(SLOT).getEffectiveActiveUnslashedBalances(state);

    assertThat(balances).hasSize(16);
    for (int index = 0; index < 16; index++) {
      final boolean voter = index < 8 && index != 3;
      assertThat(balances.get(index))
          .describedAs("validator %s", index)
          .isEqualTo(voter ? state.getValidators().get(index).getEffectiveBalance() : UInt64.ZERO);
    }
  }

  @Test
  void everyAttestationGoesToTheOneSubnet() {
    for (int slot = 0; slot < 16; slot++) {
      for (int committeesPerSlot = 1; committeesPerSlot <= 4; committeesPerSlot++) {
        for (int committeeIndex = 0; committeeIndex < committeesPerSlot; committeeIndex++) {
          assertThat(
                  spec.computeSubnetForCommittee(
                      UInt64.valueOf(slot),
                      UInt64.valueOf(committeeIndex),
                      UInt64.valueOf(committeesPerSlot)))
              .isZero();
        }
      }
    }
  }

  /**
   * 16 validators at slot 19 (epoch 2). The core of epoch 2 is validators 0 to 7, with 3 slashed;
   * its orbit is 8 to 11; 12 to 15 attest in neither.
   */
  static BeaconState createState(final Spec spec, final DataStructureUtil dataStructureUtil) {
    return dataStructureUtil
        .stateBuilderPq(16, 4, 4)
        .slot(SLOT)
        .build()
        .updated(
            mutable -> {
              final AttestingSetsSchema schema =
                  BeaconStateSchemaPq.required(mutable.getBeaconStateSchema())
                      .getAttestingSetsSchema();
              final UInt64 epoch = spec.computeEpochAtSlot(SLOT);
              MutableBeaconStatePq.required(mutable)
                  .getAttestingSets()
                  .set(
                      epoch.mod(schema.getLength()).intValue(),
                      schema
                          .getAttestingSetSchema()
                          .create(epoch, indices(0, 8), indices(8, 12), UInt64.valueOf(4)));
              mutable.getValidators().set(3, mutable.getValidators().get(3).withSlashed(true));
            });
  }

  private static List<UInt64> indices(final int from, final int to) {
    return IntStream.range(from, to).mapToObj(UInt64::valueOf).toList();
  }
}
