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

package tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch;

import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.TotalBalances;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatuses;
import tech.pegasys.teku.spec.logic.versions.bellatrix.statetransition.epoch.RewardsAndPenaltiesCalculatorBellatrix;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;

/**
 * Izar's get_flag_index_deltas: participation is weighed against the stake of the previous epoch's
 * attesting set, and an unslashed orbit validator's flag rewards and penalties are multiplied by
 * {@code orbit_candidate_count} over the orbit size. Inactivity penalties are not scaled.
 */
public class RewardsAndPenaltiesCalculatorPq extends RewardsAndPenaltiesCalculatorBellatrix {
  private final UInt64 orbitCandidateCount;
  private final UInt64 orbitSize;

  public RewardsAndPenaltiesCalculatorPq(
      final SpecConfigPq specConfig,
      final BeaconStatePq state,
      final ValidatorStatuses validatorStatuses,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    super(specConfig, state, validatorStatuses, miscHelpers, beaconStateAccessors);
    final AttestingSet previousAttestingSet =
        beaconStateAccessors.getAttestingSet(state, beaconStateAccessors.getPreviousEpoch(state));
    this.orbitCandidateCount = previousAttestingSet.getOrbitCandidateCount();
    this.orbitSize = UInt64.valueOf(previousAttestingSet.getOrbit().size());
  }

  @Override
  protected UInt64 getFlagRewardsActiveBalance(final TotalBalances totalBalances) {
    return totalBalances.getPreviousEpochActiveValidators();
  }

  @Override
  protected UInt64 scaleFlagDelta(final ValidatorStatus validator, final UInt64 delta) {
    if (validator.isSlashed()
        || !ValidatorStatusPq.required(validator).getPlace().inPreviousOrbit()) {
      return delta;
    }
    return delta.times(orbitCandidateCount).dividedBy(orbitSize);
  }
}
