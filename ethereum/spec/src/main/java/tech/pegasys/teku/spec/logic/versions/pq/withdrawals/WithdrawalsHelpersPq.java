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

package tech.pegasys.teku.spec.logic.versions.pq.withdrawals;

import static tech.pegasys.teku.spec.constants.PqConstants.BUILDER_INDEX_DEPOSIT_REFUND;

import java.util.List;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.capella.Withdrawal;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.withdrawals.WithdrawalsHelpersGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * Izar's withdrawals: the refunds of deposits to the contracts from before it (EIP-8394) wait in
 * the queue of the builder withdrawals, under a builder index that no builder has.
 */
public class WithdrawalsHelpersPq extends WithdrawalsHelpersGloas {

  private final BeaconStateAccessorsPq beaconStateAccessors;
  private final UInt64 depositRefundValidatorIndex;

  public WithdrawalsHelpersPq(
      final SchemaDefinitionsPq schemaDefinitions,
      final MiscHelpersPq miscHelpers,
      final SpecConfigPq specConfig,
      final PredicatesPq predicates,
      final BeaconStateMutatorsPq beaconStateMutators,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    super(schemaDefinitions, miscHelpers, specConfig, predicates, beaconStateMutators);
    this.beaconStateAccessors = beaconStateAccessors;
    this.depositRefundValidatorIndex =
        miscHelpers.convertBuilderIndexToValidatorIndex(BUILDER_INDEX_DEPOSIT_REFUND);
  }

  /** get_builder_withdrawals: half a payload, so that refunds leave room for other withdrawals. */
  @Override
  protected int getBuilderWithdrawalsLimit() {
    return specConfig.getMaxWithdrawalsPerPayload() / 2;
  }

  /**
   * get_builders_sweep_withdrawals: what is left after all of the builder's pending payments, which
   * may not all fit in this payload.
   */
  @Override
  protected UInt64 getBuilderSweepBalance(
      final BeaconStateGloas state, final UInt64 builderIndex, final List<Withdrawal> withdrawals) {
    final UInt64 balance = state.getBuilders().get(builderIndex.intValue()).getBalance();
    // Adding up the pending payments reads the whole queue, and most swept builders have no balance
    return balance.isZero()
        ? balance
        : balance.minusMinZero(
            beaconStateAccessors.getPendingBalanceToWithdrawForBuilder(state, builderIndex));
  }

  /** apply_withdrawals: a refund takes nothing from a balance. */
  @Override
  protected void applyWithdrawals(
      final MutableBeaconState state, final List<Withdrawal> withdrawals) {
    super.applyWithdrawals(
        state,
        withdrawals.stream()
            .filter(
                withdrawal -> !withdrawal.getValidatorIndex().equals(depositRefundValidatorIndex))
            .toList());
  }
}
