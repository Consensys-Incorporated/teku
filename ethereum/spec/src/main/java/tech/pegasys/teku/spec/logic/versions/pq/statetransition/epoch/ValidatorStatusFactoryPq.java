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

import java.util.ArrayList;
import java.util.List;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.TotalBalances;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatuses;
import tech.pegasys.teku.spec.logic.common.util.AttestationUtil;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.versions.altair.statetransition.epoch.ValidatorStatusFactoryAltair;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.ValidatorStatusPq.AttestingSetPlace;

/**
 * PQ's validator statuses: each validator's place in the attesting sets of the previous and current
 * epochs, participation counted only inside them, and PQ's totals. The totals are always computed
 * from the statuses, since PQ keeps no progressive totals.
 */
public class ValidatorStatusFactoryPq extends ValidatorStatusFactoryAltair {
  private final SpecConfigPq specConfigPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;

  public ValidatorStatusFactoryPq(
      final SpecConfigPq specConfig,
      final BeaconStateUtil beaconStateUtil,
      final AttestationUtil attestationUtil,
      final PredicatesPq predicates,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    super(
        specConfig,
        beaconStateUtil,
        attestationUtil,
        predicates,
        miscHelpers,
        beaconStateAccessors);
    this.specConfigPq = specConfig;
    this.beaconStateAccessorsPq = beaconStateAccessors;
  }

  @Override
  public ValidatorStatuses createValidatorStatuses(final BeaconState state) {
    final SszList<Validator> validators = state.getValidators();
    final int validatorCount = validators.size();
    final UInt64 currentEpoch = beaconStateAccessors.getCurrentEpoch(state);
    final UInt64 previousEpoch = beaconStateAccessors.getPreviousEpoch(state);
    final AttestingSet previous = beaconStateAccessorsPq.getAttestingSet(state, previousEpoch);
    final AttestingSet current = beaconStateAccessorsPq.getAttestingSet(state, currentEpoch);
    final boolean[] previousCore = members(previous.getCore(), validatorCount);
    final boolean[] previousOrbit = members(previous.getOrbit(), validatorCount);
    final boolean[] currentCore = members(current.getCore(), validatorCount);
    final boolean[] currentOrbit = members(current.getOrbit(), validatorCount);

    final List<ValidatorStatus> statuses = new ArrayList<>(validatorCount);
    for (int index = 0; index < validatorCount; index++) {
      statuses.add(
          new ValidatorStatusPq(
              super.createValidatorStatus(validators.get(index), previousEpoch, currentEpoch),
              new AttestingSetPlace(
                  previousCore[index],
                  previousOrbit[index],
                  currentCore[index],
                  currentOrbit[index])));
    }
    processParticipation(statuses, state, previousEpoch, currentEpoch);
    return new ValidatorStatuses(statuses, createTotalBalances(statuses));
  }

  /** A validator created during epoch processing is in no attesting set. */
  @Override
  public ValidatorStatus createValidatorStatus(
      final Validator validator, final UInt64 previousEpoch, final UInt64 currentEpoch) {
    return new ValidatorStatusPq(
        super.createValidatorStatus(validator, previousEpoch, currentEpoch),
        AttestingSetPlace.OUTSIDE);
  }

  /** get_unslashed_participating_indices reads the attesting set of the epoch. */
  @Override
  protected boolean countsPreviousEpochParticipation(final ValidatorStatus status) {
    return ValidatorStatusPq.required(status).getPlace().inPreviousAttestingSet();
  }

  @Override
  protected boolean countsCurrentEpochParticipation(final ValidatorStatus status) {
    return ValidatorStatusPq.required(status).getPlace().inCurrentAttestingSet();
  }

  @Override
  protected TotalBalances createTotalBalances(final List<ValidatorStatus> statuses) {
    long currentEpochActive = 0;
    long previousEpochActive = 0;
    long currentEpochCore = 0;
    long currentEpochSource = 0;
    long currentEpochTarget = 0;
    long currentEpochHead = 0;
    long previousEpochSource = 0;
    long previousEpochTarget = 0;
    long previousEpochHead = 0;
    long previousEpochCoreTarget = 0;
    long currentEpochCoreTarget = 0;
    for (final ValidatorStatus status : statuses) {
      final AttestingSetPlace place = ValidatorStatusPq.required(status).getPlace();
      final long balance = status.getCurrentEpochEffectiveBalance().longValue();
      if (place.inCurrentAttestingSet()) {
        currentEpochActive = Math.addExact(currentEpochActive, balance);
      }
      if (place.inPreviousAttestingSet()) {
        previousEpochActive = Math.addExact(previousEpochActive, balance);
      }
      if (place.inCurrentCore()) {
        currentEpochCore = Math.addExact(currentEpochCore, balance);
      }
      if (status.isSlashed()) {
        continue;
      }
      if (status.isCurrentEpochSourceAttester()) {
        currentEpochSource = Math.addExact(currentEpochSource, balance);
      }
      if (status.isCurrentEpochTargetAttester()) {
        currentEpochTarget = Math.addExact(currentEpochTarget, balance);
        if (place.inCurrentCore()) {
          currentEpochCoreTarget = Math.addExact(currentEpochCoreTarget, balance);
        }
      }
      if (status.isCurrentEpochHeadAttester()) {
        currentEpochHead = Math.addExact(currentEpochHead, balance);
      }
      if (status.isPreviousEpochSourceAttester()) {
        previousEpochSource = Math.addExact(previousEpochSource, balance);
      }
      if (status.isPreviousEpochTargetAttester()) {
        previousEpochTarget = Math.addExact(previousEpochTarget, balance);
        if (place.inPreviousCore()) {
          previousEpochCoreTarget = Math.addExact(previousEpochCoreTarget, balance);
        }
      }
      if (status.isPreviousEpochHeadAttester()) {
        previousEpochHead = Math.addExact(previousEpochHead, balance);
      }
    }
    return new TotalBalancesPq(
        specConfigPq,
        UInt64.valueOf(currentEpochActive),
        UInt64.valueOf(previousEpochActive),
        UInt64.valueOf(currentEpochSource),
        UInt64.valueOf(currentEpochTarget),
        UInt64.valueOf(currentEpochHead),
        UInt64.valueOf(previousEpochSource),
        UInt64.valueOf(previousEpochTarget),
        UInt64.valueOf(previousEpochHead),
        UInt64.valueOf(currentEpochCore),
        UInt64.valueOf(previousEpochCoreTarget),
        UInt64.valueOf(currentEpochCoreTarget));
  }

  private static boolean[] members(final SszUInt64List indices, final int validatorCount) {
    final boolean[] members = new boolean[validatorCount];
    indices.streamUnboxed().forEach(index -> members[index.intValue()] = true);
    return members;
  }
}
