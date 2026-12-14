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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.VoteTracker;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.util.ForkChoiceUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ForkChoiceUtilPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BeaconState state = BeaconStateUtilPqTest.createState(spec, dataStructureUtil);
  private final ForkChoiceUtil forkChoiceUtil = spec.atSlot(state.getSlot()).getForkChoiceUtil();

  @Test
  void usesThePqForkChoice() {
    assertThat(forkChoiceUtil).isInstanceOf(ForkChoiceUtilPq.class);
  }

  /**
   * is_head_weak adds the weight of the head slot's equivocating attesters, of the core only. Every
   * validator equivocates here, at a slot whose committees hold core and orbit members.
   */
  @Test
  void headWeaknessCountsOnlyTheCoresEquivocations() {
    final UInt64 headSlot = findSlotWithCoreAndOrbitAttesters();
    final UInt64 coreWeight = coreBalance(committeeMembers(headSlot));
    final Bytes32 headRoot = dataStructureUtil.randomBytes32();
    final ReadOnlyStore store = mock(ReadOnlyStore.class);
    final ReadOnlyForkChoiceStrategy strategy = mock(ReadOnlyForkChoiceStrategy.class);
    when(store.getForkChoiceStrategy()).thenReturn(strategy);
    when(store.getJustifiedStateIfAvailable()).thenReturn(Optional.of(state));
    when(store.getBlockStateIfAvailable(headRoot)).thenReturn(Optional.of(state));
    when(store.getProposerBoostRoot()).thenReturn(Optional.empty());
    when(store.getVote(any())).thenReturn(VoteTracker.DEFAULT.createNextEquivocating());
    when(strategy.getBlockData(headRoot, ForkChoicePayloadStatus.PAYLOAD_STATUS_PENDING))
        .thenReturn(Optional.empty());
    when(strategy.blockSlot(headRoot)).thenReturn(Optional.of(headSlot));

    assertThat(coreWeight).isGreaterThan(UInt64.ZERO);
    assertThat(forkChoiceUtil.isHeadWeak(store, headRoot, coreWeight)).isFalse();
    assertThat(forkChoiceUtil.isHeadWeak(store, headRoot, coreWeight.plus(1))).isTrue();
  }

  private UInt64 findSlotWithCoreAndOrbitAttesters() {
    final UInt64 epochStart =
        spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(state.getSlot()));
    for (int offset = 0; offset < spec.getSlotsPerEpoch(state.getSlot()); offset++) {
      final UInt64 slot = epochStart.plus(offset);
      final IntList members = committeeMembers(slot);
      if (members.intStream().anyMatch(index -> index < 8)
          && members.intStream().anyMatch(index -> index >= 8)) {
        return slot;
      }
    }
    throw new IllegalStateException("No slot has core and orbit attesters");
  }

  private IntList committeeMembers(final UInt64 slot) {
    final IntList members = new IntArrayList();
    final UInt64 committees = spec.getCommitteeCountPerSlot(state, spec.computeEpochAtSlot(slot));
    for (UInt64 index = UInt64.ZERO; index.isLessThan(committees); index = index.increment()) {
      members.addAll(spec.getBeaconCommittee(state, slot, index));
    }
    return members;
  }

  /** The core members' balance, slashed ones included, as is_head_weak counts it. */
  private UInt64 coreBalance(final IntList members) {
    UInt64 sum = UInt64.ZERO;
    for (final int index : members) {
      if (index < 8) {
        sum = sum.plus(state.getValidators().get(index).getEffectiveBalance());
      }
    }
    return sum;
  }
}
