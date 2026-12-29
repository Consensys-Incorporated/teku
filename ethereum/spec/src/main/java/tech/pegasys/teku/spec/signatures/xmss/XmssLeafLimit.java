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

import static tech.pegasys.teku.infrastructure.time.TimeUtilities.secondsToMillis;

import java.util.function.Supplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;

/**
 * The most leaves an XMSS key may have used by a given time: {@code 64 + 1 * slot}, with slots
 * counted from the first PQ slot, and none before it.
 *
 * <p>A validator uses one or two leaves an epoch and three for each slot it proposes. So it reaches
 * the limit only if it proposes about a third of all slots, or in the first slots after it lost its
 * counter file.
 */
public class XmssLeafLimit {

  // For duties that come close together, and for what is signed again after a restart or a reorg
  static final int SPARE_LEAVES = 64;

  private final Spec spec;
  private final TimeProvider timeProvider;
  private final Supplier<SafeFuture<UInt64>> genesisTimeSupplier;

  /**
   * @param genesisTimeSupplier asked only once a key signs: while validators load, the beacon node
   *     may not be there to answer yet
   */
  public XmssLeafLimit(
      final Spec spec,
      final TimeProvider timeProvider,
      final Supplier<SafeFuture<UInt64>> genesisTimeSupplier) {
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.genesisTimeSupplier = genesisTimeSupplier;
  }

  UInt64 getTimeInMillis() {
    return timeProvider.getTimeInMillis();
  }

  SafeFuture<UInt64> getGenesisTime() {
    return genesisTimeSupplier.get();
  }

  UInt64 getMostLeavesUsedBy(final UInt64 timeInMillis, final UInt64 genesisTime) {
    final UInt64 genesisTimeInMillis = secondsToMillis(genesisTime);
    if (timeInMillis.isLessThan(genesisTimeInMillis)) {
      return UInt64.ZERO;
    }
    final UInt64 slot = spec.getCurrentSlotFromTimeMillis(timeInMillis, genesisTimeInMillis);
    final UInt64 firstPqSlot =
        spec.computeStartSlotAtEpoch(spec.getForkSchedule().getFork(SpecMilestone.IZAR).getEpoch());
    if (slot.isLessThan(firstPqSlot)) {
      return UInt64.ZERO;
    }
    // The current slot counts too
    final UInt64 pqSlots = slot.minus(firstPqSlot).plus(1);
    return pqSlots.plus(SPARE_LEAVES);
  }
}
