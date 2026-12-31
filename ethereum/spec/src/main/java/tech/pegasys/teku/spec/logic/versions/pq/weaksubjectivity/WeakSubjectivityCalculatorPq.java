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

package tech.pegasys.teku.spec.logic.versions.pq.weaksubjectivity;

import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.BeaconStateElectra;
import tech.pegasys.teku.spec.logic.versions.gloas.weaksubjectivity.WeakSubjectivityCalculatorGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;

/**
 * compute_weak_subjectivity_period of PQ (weak-subjectivity.md of consensus-specs {@code
 * pq-orbit}): the total is the stake of the core, whose votes justify, and the churn limits are
 * shares of it. Core entry churn joins Gloas's churn terms at weight 1/3, as it already counts a
 * displaced validator's balance twice.
 */
public class WeakSubjectivityCalculatorPq extends WeakSubjectivityCalculatorGloas {

  private final BeaconStateAccessorsPq beaconStateAccessorsPq;

  public WeakSubjectivityCalculatorPq(
      final SpecConfigPq specConfig,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final MiscHelpersPq miscHelpers) {
    super(specConfig, beaconStateAccessors, miscHelpers);
    this.beaconStateAccessorsPq = beaconStateAccessors;
  }

  @Override
  public UInt64 computeWeakSubjectivityPeriod(final BeaconState state) {
    final BeaconStateElectra stateElectra = BeaconStateElectra.required(state);
    final UInt64 delta =
        beaconStateAccessorsPq
            .getExitChurnLimit(stateElectra)
            .times(2)
            .dividedBy(3)
            .plus(beaconStateAccessorsPq.getActivationChurnLimit(stateElectra).dividedBy(3))
            .plus(beaconStateAccessorsPq.getConsolidationChurnLimit(stateElectra))
            .plus(beaconStateAccessorsPq.getCoreEntryChurnLimit(state).dividedBy(3));
    return computeWeakSubjectivityPeriodFromTotalActiveBalance(
        beaconStateAccessorsPq.getTotalCoreBalance(state), delta);
  }
}
