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

import java.util.Arrays;
import java.util.List;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;

public class BeaconStateUtilPq extends BeaconStateUtil {

  private final BeaconStateAccessorsPq beaconStateAccessors;

  public BeaconStateUtilPq(
      final SpecConfig specConfig,
      final Predicates predicates,
      final MiscHelpers miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    super(specConfig, predicates, miscHelpers, beaconStateAccessors);
    this.beaconStateAccessors = beaconStateAccessors;
  }

  /**
   * The balances fork choice weighs latest messages with (get_attestation_score): the effective
   * balance of each unslashed validator in the core of the state's current epoch, and zero for the
   * orbit and every other validator.
   */
  @Override
  public List<UInt64> getEffectiveActiveUnslashedBalances(final BeaconState state) {
    return BeaconStateCache.getTransitionCaches(state)
        .getEffectiveBalances()
        .get(
            beaconStateAccessors.getCurrentEpoch(state),
            __ -> {
              final SszList<Validator> validators = state.getValidators();
              final UInt64[] balances = new UInt64[validators.size()];
              Arrays.fill(balances, UInt64.ZERO);
              for (final int index : beaconStateAccessors.getForkChoiceIndices(state)) {
                final Validator validator = validators.get(index);
                if (!validator.isSlashed()) {
                  balances[index] = validator.getEffectiveBalance();
                }
              }
              return List.of(balances);
            });
  }
}
