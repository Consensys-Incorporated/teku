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

import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatus;

/**
 * A validator's status in PQ. "Active" keeps the meaning of {@code is_active_validator}, which
 * registry updates read; the attesting sets of the previous and current epochs give what the spec
 * calls active from PQ on: eligibility, participation and the totals.
 */
public class ValidatorStatusPq extends ValidatorStatus {

  /** Where a validator sits in the attesting sets of the previous and current epochs. */
  public record AttestingSetPlace(
      boolean inPreviousCore,
      boolean inPreviousOrbit,
      boolean inCurrentCore,
      boolean inCurrentOrbit) {

    public static final AttestingSetPlace OUTSIDE =
        new AttestingSetPlace(false, false, false, false);

    public boolean inPreviousAttestingSet() {
      return inPreviousCore || inPreviousOrbit;
    }

    public boolean inCurrentAttestingSet() {
      return inCurrentCore || inCurrentOrbit;
    }
  }

  private final AttestingSetPlace place;

  public ValidatorStatusPq(final ValidatorStatus status, final AttestingSetPlace place) {
    super(
        status.isSlashed(),
        status.isWithdrawableInCurrentEpoch(),
        status.getCurrentEpochEffectiveBalance(),
        status.getWithdrawableEpoch(),
        status.isActiveInCurrentEpoch(),
        status.isActiveInPreviousEpoch(),
        status.isActiveInNextEpoch());
    this.place = place;
  }

  public static ValidatorStatusPq required(final ValidatorStatus status) {
    if (status instanceof ValidatorStatusPq statusPq) {
      return statusPq;
    }
    throw new IllegalArgumentException(
        "Expected a PQ validator status but got " + status.getClass().getSimpleName());
  }

  /**
   * get_eligible_validator_indices: the previous attesting set and the slashed not withdrawable.
   */
  @Override
  public boolean isEligibleValidator() {
    return place.inPreviousAttestingSet() || (isSlashed() && !isWithdrawableInCurrentEpoch());
  }

  public AttestingSetPlace getPlace() {
    return place;
  }
}
