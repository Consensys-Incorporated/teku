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

package tech.pegasys.teku.validator.coordinator.duties;

import static org.assertj.core.api.Assertions.assertThat;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuties;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuty;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetsSchema;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** PQ validator.md, validator assignments: only an epoch's attesting set attests in it. */
class AttesterDutiesGeneratorPqTest {

  private static final UInt64 SLOT = UInt64.valueOf(17);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final AttesterDutiesGenerator generator = new AttesterDutiesGenerator(spec);
  private final UInt64 epoch = spec.computeEpochAtSlot(SLOT);

  @Test
  void givesDutiesOnlyToTheAttestingSetOfEachEpoch() {
    // This epoch: core 0 to 7 and orbit 8 to 11. The next: core 4 to 15
    final BeaconState state =
        dataStructureUtil
            .stateBuilderPq(16, 4, 4)
            .slot(SLOT)
            .build()
            .updated(
                mutable -> {
                  final AttestingSetsSchema schema =
                      BeaconStateSchemaPq.required(mutable.getBeaconStateSchema())
                          .getAttestingSetsSchema();
                  final UInt64 nextEpoch = epoch.plus(1);
                  MutableBeaconStatePq.required(mutable)
                      .getAttestingSets()
                      .set(
                          epoch.mod(schema.getLength()).intValue(),
                          schema
                              .getAttestingSetSchema()
                              .create(epoch, indices(0, 8), indices(8, 12), UInt64.valueOf(4)));
                  MutableBeaconStatePq.required(mutable)
                      .getAttestingSets()
                      .set(
                          nextEpoch.mod(schema.getLength()).intValue(),
                          schema
                              .getAttestingSetSchema()
                              .create(nextEpoch, indices(4, 16), List.of(), UInt64.ZERO));
                });
    final IntList everyValidator = IntList.of(IntStream.range(0, 16).toArray());

    final AttesterDuties duties =
        generator.getAttesterDutiesFromIndicesAndState(state, epoch, everyValidator, false);
    assertThat(duties.getDuties())
        .extracting(AttesterDuty::getValidatorIndex)
        .containsExactlyInAnyOrder(IntStream.range(0, 12).boxed().toArray(Integer[]::new));
    assertDutiesMatchCommittees(state, duties);

    final AttesterDuties nextDuties =
        generator.getAttesterDutiesFromIndicesAndState(state, epoch.plus(1), everyValidator, false);
    assertThat(nextDuties.getDuties())
        .extracting(AttesterDuty::getValidatorIndex)
        .containsExactlyInAnyOrder(IntStream.range(4, 16).boxed().toArray(Integer[]::new));
    assertDutiesMatchCommittees(state, nextDuties);
  }

  private void assertDutiesMatchCommittees(final BeaconState state, final AttesterDuties duties) {
    assertThat(duties.getDuties())
        .allSatisfy(
            duty -> {
              // A PQ state holds no BLS keys
              assertThat(duty.getPublicKey())
                  .isEqualTo(
                      BLSPublicKey.fromBytesCompressed(
                          MiscHelpersPq.computeRequestPubkey(
                              state
                                  .getValidators()
                                  .get(duty.getValidatorIndex())
                                  .getXmssPublicKey())));
              final IntList committee =
                  spec.getBeaconCommittee(
                      state, duty.getSlot(), UInt64.valueOf(duty.getCommitteeIndex()));
              assertThat(duty.getCommitteeLength()).isEqualTo(committee.size());
              assertThat(committee.getInt(duty.getValidatorCommitteeIndex()))
                  .isEqualTo(duty.getValidatorIndex());
            });
  }

  private static List<UInt64> indices(final int from, final int to) {
    return IntStream.range(from, to).mapToObj(UInt64::valueOf).toList();
  }
}
