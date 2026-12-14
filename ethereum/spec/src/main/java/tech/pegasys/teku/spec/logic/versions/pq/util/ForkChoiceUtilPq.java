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

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.function.IntPredicate;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.gloas.block.BlockProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateMutatorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.statetransition.epoch.EpochProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.util.ForkChoiceUtilGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.withdrawals.WithdrawalsHelpersGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;

/**
 * PQ's fork choice: only the core's votes count. The weights come from {@link BeaconStateUtilPq}'s
 * balances and the thresholds from {@link BeaconStateAccessorsPq#calculateCommitteeFraction}; the
 * equivocations that keep a head from being weak count only for the core too.
 */
public class ForkChoiceUtilPq extends ForkChoiceUtilGloas {

  private final BeaconStateAccessorsPq beaconStateAccessorsPq;

  public ForkChoiceUtilPq(
      final SpecConfigPq specConfig,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final BeaconStateMutatorsGloas beaconStateMutators,
      final EpochProcessorGloas epochProcessor,
      final AttestationUtilPq attestationUtil,
      final MiscHelpersPq miscHelpers,
      final WithdrawalsHelpersGloas withdrawalsHelpers,
      final BlockProcessorGloas blockProcessor) {
    super(
        specConfig,
        beaconStateAccessors,
        beaconStateMutators,
        epochProcessor,
        attestationUtil,
        miscHelpers,
        withdrawalsHelpers,
        blockProcessor);
    this.beaconStateAccessorsPq = beaconStateAccessors;
  }

  /** get_fork_choice_indices of the justified state, as is_head_weak reads it. */
  @Override
  protected IntPredicate getForkChoiceVoters(final BeaconState justifiedState) {
    final IntSet voters =
        new IntOpenHashSet(beaconStateAccessorsPq.getForkChoiceIndices(justifiedState));
    return voters::contains;
  }
}
