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

package tech.pegasys.teku.spec.signatures.xmss;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;

/** No key has used a leaf before the first PQ slot, and fewer than one a slot after it. */
class XmssLeafLimitTest {
  private static final UInt64 GENESIS_TIME = UInt64.valueOf(1_000);
  private static final UInt64 LEAVES_IN_FIRST_SLOT = UInt64.valueOf(64 + 1);

  @Test
  void isZeroBeforeGenesisAndGrowsWithEachSlotAfterIt() {
    final Spec spec = TestSpecFactory.createMinimalPq();
    final UInt64 genesisMillis = GENESIS_TIME.times(1000);
    final long slotMillis = spec.getGenesisSpecConfig().getSlotDurationMillis();

    assertThat(mostLeavesUsedBy(spec, UInt64.ZERO)).isEqualTo(UInt64.ZERO);
    assertThat(mostLeavesUsedBy(spec, genesisMillis.minus(1))).isEqualTo(UInt64.ZERO);
    assertThat(mostLeavesUsedBy(spec, genesisMillis)).isEqualTo(LEAVES_IN_FIRST_SLOT);
    assertThat(mostLeavesUsedBy(spec, genesisMillis.plus(slotMillis - 1)))
        .isEqualTo(LEAVES_IN_FIRST_SLOT);
    assertThat(mostLeavesUsedBy(spec, genesisMillis.plus(slotMillis)))
        .isEqualTo(LEAVES_IN_FIRST_SLOT.plus(1));
    assertThat(mostLeavesUsedBy(spec, genesisMillis.plus(1000 * slotMillis)))
        .isEqualTo(LEAVES_IN_FIRST_SLOT.plus(1000));
  }

  @Test
  void isZeroUntilTheNetworkUpgradesToPq() {
    final UInt64 izarForkEpoch = UInt64.valueOf(5);
    final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(izarForkEpoch);
    final UInt64 izarMillis =
        spec.computeTimeAtSlot(spec.computeStartSlotAtEpoch(izarForkEpoch), GENESIS_TIME)
            .times(1000);

    assertThat(mostLeavesUsedBy(spec, GENESIS_TIME.times(1000))).isEqualTo(UInt64.ZERO);
    assertThat(mostLeavesUsedBy(spec, izarMillis.minus(1))).isEqualTo(UInt64.ZERO);
    assertThat(mostLeavesUsedBy(spec, izarMillis)).isEqualTo(LEAVES_IN_FIRST_SLOT);
  }

  @Test
  void coversAValidatorThatProposesAQuarterOfTheSlots() {
    final Spec spec = TestSpecFactory.createMinimalPq();
    final int slotsPerEpoch = spec.getGenesisSpecConfig().getSlotsPerEpoch();
    // A block, its envelope and its preferences for each slot, and two attestations for the epoch
    final int leavesPerEpoch = 3 * slotsPerEpoch / 4 + 2;
    final UInt64 epochs = UInt64.valueOf(1000);

    final UInt64 endOfLastEpoch =
        spec.computeTimeAtSlot(spec.computeStartSlotAtEpoch(epochs), GENESIS_TIME)
            .times(1000)
            .minus(1);

    assertThat(mostLeavesUsedBy(spec, endOfLastEpoch))
        .isGreaterThanOrEqualTo(epochs.times(leavesPerEpoch));
  }

  private static UInt64 mostLeavesUsedBy(final Spec spec, final UInt64 timeInMillis) {
    final XmssLeafLimit leafLimit =
        new XmssLeafLimit(
            spec,
            StubTimeProvider.withTimeInMillis(timeInMillis),
            () -> SafeFuture.completedFuture(GENESIS_TIME));
    return leafLimit.getMostLeavesUsedBy(leafLimit.getTimeInMillis(), GENESIS_TIME);
  }
}
