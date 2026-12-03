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

package tech.pegasys.teku.networking.eth2.gossip.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig.DEFAULT_D;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;

public class ScoringConfigTest {

  private final Spec spec = TestSpecFactory.createMainnetPhase0();
  private final ScoringConfig scoringConfig = ScoringConfig.create(spec, DEFAULT_D);

  @Test
  public void maxPositiveScore() {
    assertThat(scoringConfig.getMaxPositiveScore()).isCloseTo(107.5, within(0.00005));
  }

  // The minimal preset: 8 slots of 6 seconds per epoch and, with 10,000 active validators, 4
  // committees of about 312 validators per slot unless X_COMMITTEE_COUNTS says otherwise
  private static final int ACTIVE_VALIDATORS = 10_000;

  @Test
  public void aggregatorsBeforePqAreChosenBySelectionProof() {
    final ScoringConfig minimal = ScoringConfig.create(TestSpecFactory.createMinimalPhase0(), 8);
    // 312 / (312 / TARGET_AGGREGATORS_PER_COMMITTEE) = 16 aggregators in each of 4 committees
    assertThat(minimal.getAggregatorsPerSlot(ACTIVE_VALIDATORS, UInt64.ZERO, UInt64.ZERO))
        .isEqualTo(64.0);
  }

  @Test
  public void pqAggregatorsAreTheAggregationCommittees() {
    final ScoringConfig pq = ScoringConfig.create(TestSpecFactory.createMinimalPq(), 8);
    // AGGREGATORS_PER_COMMITTEE in each of 4 committees
    assertThat(pq.getAggregatorsPerSlot(ACTIVE_VALIDATORS, UInt64.ZERO, UInt64.ZERO))
        .isEqualTo(16.0);
    // A committee smaller than AGGREGATORS_PER_COMMITTEE is all aggregators: 8 committees of 3
    assertThat(pq.getAggregatorsPerSlot(24, UInt64.ZERO, UInt64.ZERO)).isEqualTo(3.0);
  }

  @Test
  public void pqRotationTakesTheFewestCommitteesOfTheWindow() {
    // Epochs 0-7 have 4 committees per slot, epochs 8-15 have 1, and so on
    final ScoringConfig rotating = ScoringConfig.create(rotatingSpec(4, 1), 8);

    assertThat(rotating.getCommitteesPerSlot(ACTIVE_VALIDATORS, epoch(0), epoch(7))).isEqualTo(4);
    assertThat(rotating.getCommitteesPerSlot(ACTIVE_VALIDATORS, epoch(7), epoch(8))).isEqualTo(1);
    assertThat(rotating.getCommitteesPerSlot(ACTIVE_VALIDATORS, epoch(16), epoch(23))).isEqualTo(4);

    assertThat(rotating.getAggregatorsPerSlot(ACTIVE_VALIDATORS, epoch(0), epoch(7)))
        .isEqualTo(16.0);
    assertThat(rotating.getAggregatorsPerSlot(ACTIVE_VALIDATORS, epoch(6), epoch(8)))
        .isEqualTo(4.0);
    assertThat(rotating.getAggregatorsPerSlot(ACTIVE_VALIDATORS, epoch(8), epoch(15)))
        .isEqualTo(4.0);
  }

  @Test
  public void scoringWindowCoversTheDecayWindowAndTheNextUpdate() {
    final ScoringConfig minimal = ScoringConfig.create(TestSpecFactory.createMinimalPq(), 8);

    // Nothing before genesis
    assertThat(minimal.getScoringWindowStartEpoch(UInt64.valueOf(3), 16)).isEqualTo(epoch(0));
    assertThat(minimal.getScoringWindowStartEpoch(UInt64.valueOf(40), 16)).isEqualTo(epoch(3));
    // The next update is a minute, or 10 six-second slots, away
    assertThat(minimal.getScoringWindowEndEpoch(UInt64.valueOf(5))).isEqualTo(epoch(1));
    assertThat(minimal.getScoringWindowEndEpoch(UInt64.valueOf(6))).isEqualTo(epoch(2));
  }

  private static UInt64 epoch(final int epoch) {
    return UInt64.valueOf(epoch);
  }

  static Spec rotatingSpec(final int... counts) {
    return TestSpecFactory.createMinimalPq(
        builder ->
            builder.pqBuilder(
                pq ->
                    pq.xCommitteeCounts(Arrays.stream(counts).mapToObj(UInt64::valueOf).toList())));
  }
}
