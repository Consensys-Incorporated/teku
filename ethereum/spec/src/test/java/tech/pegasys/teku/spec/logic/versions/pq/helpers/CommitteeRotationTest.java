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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** The X_COMMITTEE_COUNTS rotation of committee counts (consensus-specs #5879). */
class CommitteeRotationTest {

  // The minimal preset: 8 slots per epoch, target committee size 4, X_MAX_COMMITTEE_COUNT_PER_SLOT
  // 4
  private final Spec rotating = rotatingSpec(4, 2, 1);
  private final Spec staticSpec = TestSpecFactory.createMinimalPq();

  @ParameterizedTest(name = "epoch {0}")
  @CsvSource({"0, 4", "7, 4", "8, 2", "15, 2", "16, 1", "23, 1", "24, 4", "31, 4", "32, 2"})
  void eachCountHoldsForEightEpochsThenTheRotationWraps(final long epoch, final int count) {
    final BeaconState state = new DataStructureUtil(rotating).randomBeaconState(16);

    assertThat(rotating.getCommitteeCountPerSlot(state, UInt64.valueOf(epoch)))
        .isEqualTo(UInt64.valueOf(count));
    // Without a state too, as gossip scoring estimates message rates
    assertThat(rotating.getCommitteeCountPerSlot(16, UInt64.valueOf(epoch)))
        .isEqualTo(UInt64.valueOf(count));
  }

  @Test
  void withoutARotationTheStateFreeCountIsTheStaticRule() {
    // 128 validators fill 4 committees of 4 per slot, 64 fill only 2
    assertThat(staticSpec.getCommitteeCountPerSlot(128, UInt64.valueOf(9)))
        .isEqualTo(UInt64.valueOf(4));
    assertThat(staticSpec.getCommitteeCountPerSlot(64, UInt64.valueOf(9)))
        .isEqualTo(UInt64.valueOf(2));
  }

  @Test
  void theCountDoesNotDependOnTheActiveValidators() {
    // The rotation replaces the static rule, which would give 1 for 16 validators
    final DataStructureUtil data = new DataStructureUtil(rotating);
    final BeaconState state = data.randomBeaconStateWithActiveValidators(16, UInt64.ZERO);

    assertThat(rotating.getCommitteeCountPerSlot(state, UInt64.ZERO)).isEqualTo(UInt64.valueOf(4));
  }

  @Test
  void anEmptyRotationKeepsTheStaticRule() {
    final DataStructureUtil data = new DataStructureUtil(staticSpec);

    assertThat(
            staticSpec.getCommitteeCountPerSlot(
                data.randomBeaconStateWithActiveValidators(128, UInt64.ZERO), UInt64.ZERO))
        .isEqualTo(UInt64.valueOf(4));
    assertThat(
            staticSpec.getCommitteeCountPerSlot(
                data.randomBeaconStateWithActiveValidators(64, UInt64.ZERO), UInt64.ZERO))
        .isEqualTo(UInt64.valueOf(2));
  }

  @Test
  void committeesAcrossAStageBoundaryUseEachSlotsOwnEpoch() {
    // A state in epoch 8 queries the last slot of epoch 7 (4 committees) and epoch 8 (2)
    final int validatorCount = 256;
    final BeaconState state =
        new DataStructureUtil(rotating)
            .randomBeaconStateWithActiveValidators(validatorCount, UInt64.valueOf(64));

    final List<IntList> lastSlotOfEpoch7 = committees(state, UInt64.valueOf(63));
    final List<IntList> firstSlotOfEpoch8 = committees(state, UInt64.valueOf(64));

    assertThat(lastSlotOfEpoch7).hasSize(4).allSatisfy(c -> assertThat(c.size()).isEqualTo(8));
    assertThat(firstSlotOfEpoch8).hasSize(2).allSatisfy(c -> assertThat(c.size()).isEqualTo(16));
    // Each slot's committees still split that slot's share of the validators between them
    assertDisjointWithTotalSize(lastSlotOfEpoch7, validatorCount / 8);
    assertDisjointWithTotalSize(firstSlotOfEpoch8, validatorCount / 8);
  }

  @Test
  void eachValidatorHasOneDutyInAnEpochOfAnotherStage() {
    final int validatorCount = 256;
    final BeaconState state =
        new DataStructureUtil(rotating)
            .randomBeaconStateWithActiveValidators(validatorCount, UInt64.valueOf(64));

    final IntList all = new IntArrayList();
    for (int slot = 64; slot < 72; slot++) {
      committees(state, UInt64.valueOf(slot)).forEach(all::addAll);
    }

    final int[] sorted = all.toIntArray();
    Arrays.sort(sorted);
    assertThat(sorted).hasSize(validatorCount);
    for (int i = 0; i < validatorCount; i++) {
      assertThat(sorted[i]).isEqualTo(i);
    }
  }

  @Test
  void genesisAcceptsARotationThatFitsItsValidators() {
    // 128 validators allow 4 committees of 4 per slot, and fill a single committee per slot
    rotating.validateCommitteeRotationAtGenesis(genesis(rotating, 128));
  }

  @Test
  void genesisRejectsACountAboveWhatItsValidatorsAllow() {
    // 127 validators allow 127 / 8 / 4 = 3 committees per slot
    assertThatThrownBy(() -> rotating.validateCommitteeRotationAtGenesis(genesis(rotating, 127)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("entry 4 exceeds the 3 committees per slot");
  }

  @Test
  void genesisNeedsAValidatorForEveryCommittee() {
    // The static count of 1 allows a count of 1, but 4 validators can't fill 8 committees
    final Spec single = rotatingSpec(1);

    assertThatThrownBy(() -> single.validateCommitteeRotationAtGenesis(genesis(single, 4)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("needs at least 8 genesis validators");
  }

  @Test
  void genesisRejectsCommitteesAboveMaxValidatorsPerCommittee() {
    final Spec smallCommittees =
        spec(
            builder ->
                builder
                    .maxValidatorsPerCommittee(8)
                    .pqBuilder(pq -> pq.xCommitteeCounts(List.of(UInt64.ONE))));

    // 128 validators in one committee per slot are 16 per committee
    assertThatThrownBy(
            () -> smallCommittees.validateCommitteeRotationAtGenesis(genesis(smallCommittees, 128)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("MAX_VALIDATORS_PER_COMMITTEE (8)");
  }

  @Test
  void genesisChecksNothingWithoutARotation() {
    staticSpec.validateCommitteeRotationAtGenesis(genesis(staticSpec, 1));
  }

  private static BeaconState genesis(final Spec spec, final int validatorCount) {
    return new DataStructureUtil(spec)
        .randomBeaconStateWithActiveValidators(validatorCount, UInt64.ZERO);
  }

  /** The committees of {@code slot}, as many as the rotating spec's count for its epoch. */
  private List<IntList> committees(final BeaconState state, final UInt64 slot) {
    final int count =
        rotating.getCommitteeCountPerSlot(state, rotating.computeEpochAtSlot(slot)).intValue();
    return UInt64.range(UInt64.ZERO, UInt64.valueOf(count))
        .map(index -> rotating.getBeaconCommittee(state, slot, index))
        .toList();
  }

  private static Spec rotatingSpec(final int... counts) {
    return spec(
        builder ->
            builder.pqBuilder(
                pq ->
                    pq.xCommitteeCounts(Arrays.stream(counts).mapToObj(UInt64::valueOf).toList())));
  }

  private static Spec spec(final Consumer<SpecConfigBuilder> adapter) {
    return TestSpecFactory.createMinimalPq(adapter);
  }

  private static void assertDisjointWithTotalSize(
      final List<IntList> committees, final int expectedTotal) {
    final IntList all = new IntArrayList();
    committees.forEach(all::addAll);
    assertThat(all.size()).isEqualTo(expectedTotal);
    assertThat(all.intStream().distinct().count()).isEqualTo(expectedTotal);
  }
}
