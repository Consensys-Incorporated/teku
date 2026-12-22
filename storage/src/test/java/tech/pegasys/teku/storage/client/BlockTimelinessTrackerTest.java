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

package tech.pegasys.teku.storage.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.logic.common.util.ForkChoiceUtil.BlockTimeliness;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BlockTimelinessTrackerTest {
  private final Spec spec = TestSpecFactory.createDefault();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final int millisPerSlot = spec.getGenesisSpecConfig().getSlotDurationMillis();
  private final UInt64 slot = UInt64.ONE;

  private SignedBlockAndState signedBlockAndState;
  private UInt64 genesisTimeMillis;
  private BlockTimelinessTracker tracker;

  @BeforeEach
  void setup() {
    signedBlockAndState = dataStructureUtil.randomSignedBlockAndState(slot);
    genesisTimeMillis = signedBlockAndState.getState().getGenesisTime().times(1000);
    tracker = new BlockTimelinessTracker(spec, () -> genesisTimeMillis, new HashMap<>());
  }

  @Test
  void shouldReportTimelinessIfSet() {
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 500));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .isPresent()
        .hasValueSatisfying(timeliness -> assertThat(timeliness.isTimelyAttestation()).isTrue());
    assertThat(tracker.isBlockLate(signedBlockAndState.getRoot())).isFalse();
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 1, 0})
  void shouldTreatEarlyObservationAsSlotStart(final int millisBeforeSlot) {
    tracker.setBlockTimelinessAtImport(
        signedBlockAndState.getBlock(), computeTime(slot, 0).minus(millisBeforeSlot));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .contains(new BlockTimeliness(true, false));
    assertThat(tracker.isBlockLate(signedBlockAndState.getRoot())).isFalse();
  }

  @Test
  void shouldKeepEarlyObservationWhenImportedAgainAfterDeadline() {
    final int deadline = spec.atSlot(slot).getForkChoiceUtil().getAttestationDueMillis();
    tracker.setBlockTimelinessAtImport(
        signedBlockAndState.getBlock(), computeTime(slot, 0).minus(1));
    tracker.setBlockTimelinessAtImport(
        signedBlockAndState.getBlock(), computeTime(slot, deadline + 1));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .contains(new BlockTimeliness(true, false));
  }

  @Test
  void shouldUseBlockForkWhenObservedBeforeGloasFork() {
    final Spec forkSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(UInt64.ONE);
    final UInt64 forkSlot = forkSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final SignedBlockAndState block =
        new DataStructureUtil(forkSpec).randomSignedBlockAndState(forkSlot);
    final UInt64 genesisMillis = block.getState().getGenesisTime().times(1000);
    final BlockTimelinessTracker forkTracker =
        new BlockTimelinessTracker(forkSpec, () -> genesisMillis, new HashMap<>());
    final UInt64 earlyTime = forkSpec.computeTimeMillisAtSlot(forkSlot, genesisMillis).minus(1);

    forkTracker.setBlockTimelinessAtImport(block.getBlock(), earlyTime);

    assertThat(forkTracker.getBlockTimeliness(block.getRoot()))
        .contains(new BlockTimeliness(true, true));
  }

  @Test
  void shouldKeepFirstTimelyObservation() {
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 500));
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 3000));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .isPresent()
        .hasValueSatisfying(timeliness -> assertThat(timeliness.isTimelyAttestation()).isTrue());
  }

  @Test
  void shouldKeepFirstLateObservation() {
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 2100));
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 500));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .isPresent()
        .hasValueSatisfying(timeliness -> assertThat(timeliness.isTimelyAttestation()).isFalse());
  }

  @Test
  void shouldReportLateBlock() {
    tracker.setBlockTimelinessAtImport(signedBlockAndState.getBlock(), computeTime(slot, 2100));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .isPresent()
        .hasValueSatisfying(timeliness -> assertThat(timeliness.isTimelyAttestation()).isFalse());
    assertThat(tracker.isBlockLate(signedBlockAndState.getRoot())).isTrue();
  }

  @Test
  void shouldReportLateBlockAtTimelinessLimit() {
    final int timelinessLimit = spec.atSlot(slot).getForkChoiceUtil().getAttestationDueMillis();

    tracker.setBlockTimelinessAtImport(
        signedBlockAndState.getBlock(), computeTime(slot, timelinessLimit));

    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot()))
        .isPresent()
        .hasValueSatisfying(timeliness -> assertThat(timeliness.isTimelyAttestation()).isFalse());
    assertThat(tracker.isBlockLate(signedBlockAndState.getRoot())).isTrue();
  }

  @Test
  void shouldReturnEmptyForUnknownBlock() {
    assertThat(tracker.getBlockTimeliness(signedBlockAndState.getRoot())).isEmpty();
    assertThat(tracker.isBlockLate(signedBlockAndState.getRoot())).isFalse();
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(value = SpecMilestone.class, mode = EnumSource.Mode.EXCLUDE, names = "IZAR")
  void shouldSkipImportTimelinessOnlyForFulu(final SpecMilestone milestone) {
    final Spec testSpec = TestSpecFactory.createMinimal(milestone);
    final DataStructureUtil util = new DataStructureUtil(testSpec);
    final SignedBlockAndState block = util.randomSignedBlockAndState(slot);
    final UInt64 milestoneGenesisMillis = block.getState().getGenesisTime().times(1000);
    final BlockTimelinessTracker testTracker =
        new BlockTimelinessTracker(testSpec, () -> milestoneGenesisMillis, new HashMap<>());

    testTracker.setBlockTimelinessAtImport(
        block.getBlock(), computeTime(milestoneGenesisMillis, testSpec, slot, 100));

    if (milestone == SpecMilestone.FULU) {
      assertThat(testTracker.getBlockTimeliness(block.getRoot())).isEmpty();
    } else {
      assertThat(testTracker.getBlockTimeliness(block.getRoot())).isPresent();
    }
  }

  @Test
  void fuluShouldRecordTimelinessAfterDataAvailabilityWhenTimely() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil fuluUtil = new DataStructureUtil(fuluSpec);
    final SignedBlockAndState fuluBlock = fuluUtil.randomSignedBlockAndState(slot);
    final UInt64 fuluGenesisMillis = fuluBlock.getState().getGenesisTime().times(1000);
    final BlockTimelinessTracker fuluTracker =
        new BlockTimelinessTracker(fuluSpec, () -> fuluGenesisMillis, new HashMap<>());

    fuluTracker.setBlockTimelinessAfterDataAvailability(
        fuluBlock.getBlock(), computeTime(fuluGenesisMillis, fuluSpec, slot, 100));

    assertThat(fuluTracker.getBlockTimeliness(fuluBlock.getRoot()))
        .isPresent()
        .hasValueSatisfying(t -> assertThat(t.isTimelyAttestation()).isTrue());
    assertThat(fuluTracker.isBlockLate(fuluBlock.getRoot())).isFalse();
  }

  @Test
  void fuluShouldRecordLateTimelinessAfterDataAvailabilityWhenLate() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil fuluUtil = new DataStructureUtil(fuluSpec);
    final SignedBlockAndState fuluBlock = fuluUtil.randomSignedBlockAndState(slot);
    final UInt64 fuluGenesisMillis = fuluBlock.getState().getGenesisTime().times(1000);
    final BlockTimelinessTracker fuluTracker =
        new BlockTimelinessTracker(fuluSpec, () -> fuluGenesisMillis, new HashMap<>());

    final int attestationDueMillis =
        fuluSpec.atSlot(slot).getForkChoiceUtil().getAttestationDueMillis();
    fuluTracker.setBlockTimelinessAfterDataAvailability(
        fuluBlock.getBlock(), computeTime(fuluGenesisMillis, fuluSpec, slot, attestationDueMillis));

    assertThat(fuluTracker.getBlockTimeliness(fuluBlock.getRoot()))
        .isPresent()
        .hasValueSatisfying(t -> assertThat(t.isTimelyAttestation()).isFalse());
    assertThat(fuluTracker.isBlockLate(fuluBlock.getRoot())).isTrue();
  }

  private UInt64 computeTime(final UInt64 slot, final long timeIntoSlot) {
    return genesisTimeMillis.plus(slot.times(millisPerSlot)).plus(timeIntoSlot);
  }

  private UInt64 computeTime(
      final UInt64 genesisMillis,
      final Spec targetSpec,
      final UInt64 targetSlot,
      final long timeIntoSlot) {
    return genesisMillis
        .plus(targetSlot.times(targetSpec.getGenesisSpecConfig().getSlotDurationMillis()))
        .plus(timeIntoSlot);
  }
}
