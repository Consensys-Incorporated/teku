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

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.RewardAndPenaltyDeltas;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.RewardsAndPenaltiesCalculator;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.TotalBalances;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatuses;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.common.util.ValidatorsUtil;
import tech.pegasys.teku.spec.logic.versions.gloas.statetransition.epoch.EpochProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * PQ's process_epoch. It extends Gloas's rather than Teku's Heze, whose deposit rule PQ replaces.
 * The attesting sets drive justification, rewards and inactivity through {@link
 * ValidatorStatusFactoryPq}. The deposits are the ones of the EIP-8394 contract. PQ has no eth1
 * data votes and no sync committees.
 */
public class EpochProcessorPq extends EpochProcessorGloas {
  private final SpecConfigPq specConfigPq;
  private final MiscHelpersPq miscHelpersPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;
  private final BeaconStateMutatorsPq beaconStateMutatorsPq;
  private final SchemaDefinitionsPq schemaDefinitionsPq;
  private final AttestingSets attestingSets;

  public EpochProcessorPq(
      final SpecConfigPq specConfig,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final BeaconStateMutatorsPq beaconStateMutators,
      final ValidatorsUtil validatorsUtil,
      final BeaconStateUtil beaconStateUtil,
      final ValidatorStatusFactoryPq validatorStatusFactory,
      final SchemaDefinitionsPq schemaDefinitions,
      final TimeProvider timeProvider) {
    super(
        specConfig,
        miscHelpers,
        beaconStateAccessors,
        beaconStateMutators,
        validatorsUtil,
        beaconStateUtil,
        validatorStatusFactory,
        schemaDefinitions,
        timeProvider);
    this.specConfigPq = specConfig;
    this.miscHelpersPq = miscHelpers;
    this.beaconStateAccessorsPq = beaconStateAccessors;
    this.beaconStateMutatorsPq = beaconStateMutators;
    this.schemaDefinitionsPq = schemaDefinitions;
    this.attestingSets =
        new AttestingSets(specConfig, miscHelpers, beaconStateAccessors, schemaDefinitions);
  }

  @Override
  public RewardAndPenaltyDeltas getRewardAndPenaltyDeltas(
      final BeaconState state, final ValidatorStatuses validatorStatuses) {
    return createRewardsAndPenaltiesCalculator(state, validatorStatuses).getDeltas();
  }

  @Override
  public RewardAndPenaltyDeltas getRewardAndPenaltyDeltas(
      final BeaconState state,
      final ValidatorStatuses validatorStatuses,
      final Function<RewardsAndPenaltiesCalculator, RewardAndPenaltyDeltas> calculatorFunction) {
    return calculatorFunction.apply(createRewardsAndPenaltiesCalculator(state, validatorStatuses));
  }

  private RewardsAndPenaltiesCalculatorPq createRewardsAndPenaltiesCalculator(
      final BeaconState state, final ValidatorStatuses validatorStatuses) {
    return new RewardsAndPenaltiesCalculatorPq(
        specConfigPq,
        BeaconStatePq.required(state),
        validatorStatuses,
        miscHelpersPq,
        beaconStateAccessorsPq);
  }

  /**
   * Teku's progressive totals count every active validator, not the attesting sets, so PQ keeps
   * none and computes its totals from the statuses.
   */
  @Override
  public void initProgressiveTotalBalancesIfRequired(
      final BeaconState state, final TotalBalances totalBalances) {}

  /** PQ's state has no eth1 data votes. */
  @Override
  public void processEth1DataReset(final MutableBeaconState state) {}

  /** PQ has no sync committees. */
  @Override
  public void processSyncCommitteeUpdates(final MutableBeaconState state) {}

  @Override
  public void processAttestingSetUpdate(final MutableBeaconState state) {
    attestingSets.processAttestingSetUpdate(MutableBeaconStatePq.required(state));
  }

  /** process_pending_deposits, whose queue has the deposits of the EIP-8394 contract */
  @Override
  public void processPendingDeposits(final MutableBeaconState state) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    final UInt64 nextEpoch = beaconStateAccessors.getCurrentEpoch(state).plus(UInt64.ONE);
    final UInt64 availableForProcessing =
        statePq.getDepositBalanceToConsume().plus(getPendingDepositsChurnLimit(statePq));
    final UInt64 finalizedSlot =
        miscHelpers.computeStartSlotAtEpoch(state.getFinalizedCheckpoint().getEpoch());
    final List<PendingValidatorDeposit> deposits = statePq.getPendingValidatorDeposits().asList();
    final List<PendingValidatorDeposit> depositsToPostpone = new ArrayList<>();
    UInt64 processedAmount = UInt64.ZERO;
    int processedCount = 0;
    boolean isChurnLimitReached = false;

    for (final PendingValidatorDeposit deposit : deposits) {
      if (deposit.getSlot().isGreaterThan(finalizedSlot)
          || processedCount >= specConfigPq.getMaxPendingDepositsPerEpochIzar()) {
        break;
      }
      final Optional<Validator> maybeValidator =
          beaconStateAccessorsPq
              .getValidatorIndex(state, deposit.getPubkey())
              .map(index -> state.getValidators().get(index));
      if (maybeValidator
          .filter(validator -> validator.getWithdrawableEpoch().isLessThan(nextEpoch))
          .isPresent()) {
        // The balance never becomes active, so it does not consume churn
        applyPendingValidatorDeposit(state, deposit);
      } else if (maybeValidator
          .filter(validator -> validator.getExitEpoch().isLessThan(FAR_FUTURE_EPOCH))
          .isPresent()) {
        // The validator is exiting: wait until it is withdrawable
        depositsToPostpone.add(deposit);
      } else {
        isChurnLimitReached =
            processedAmount.plus(deposit.getAmount()).isGreaterThan(availableForProcessing);
        if (isChurnLimitReached) {
          break;
        }
        processedAmount = processedAmount.plus(deposit.getAmount());
        applyPendingValidatorDeposit(state, deposit);
      }
      processedCount++;
    }

    if (processedCount > 0) {
      final List<PendingValidatorDeposit> remainingDeposits =
          new ArrayList<>(deposits.subList(processedCount, deposits.size()));
      remainingDeposits.addAll(depositsToPostpone);
      statePq.setPendingValidatorDeposits(
          schemaDefinitionsPq
              .getBeaconStateSchemaPq()
              .getPendingValidatorDepositsSchema()
              .createFromElements(remainingDeposits));
    }
    // Churn accumulates only if its limit has been hit
    statePq.setDepositBalanceToConsume(
        isChurnLimitReached ? availableForProcessing.minus(processedAmount) : UInt64.ZERO);
  }

  /** PQ's state has no deposits of the contracts from before it. */
  @Override
  public void applyPendingDeposits(final MutableBeaconState state, final PendingDeposit deposit) {
    throw new UnsupportedOperationException(
        "PQ has no pending deposits with withdrawal credentials");
  }

  /** apply_pending_deposit: top up the validator with the deposit's key, or create it. */
  private void applyPendingValidatorDeposit(
      final MutableBeaconState state, final PendingValidatorDeposit deposit) {
    beaconStateAccessorsPq
        .getValidatorIndex(state, deposit.getPubkey())
        .ifPresentOrElse(
            index -> beaconStateMutators.increaseBalance(state, index, deposit.getAmount()),
            () -> beaconStateMutatorsPq.addValidatorToRegistry(state, deposit));
  }
}
