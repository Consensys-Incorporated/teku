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

import java.util.Optional;
import java.util.function.Function;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.WithdrawalPrefixes;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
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
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * PQ's process_epoch. It extends Gloas's rather than Teku's Heze, whose deposit rule PQ replaces.
 * The attesting sets drive justification, rewards and inactivity through {@link
 * ValidatorStatusFactoryPq}. Deposits name XMSS keys, or BLS keys whose validators exit at once. PQ
 * has no eth1 data votes and no sync committees.
 */
public class EpochProcessorPq extends EpochProcessorGloas {
  private final SpecConfigPq specConfigPq;
  private final MiscHelpersPq miscHelpersPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;
  private final BeaconStateMutatorsPq beaconStateMutatorsPq;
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

  /**
   * process_pending_deposits looks a deposit's validator up by compute_validator_deposit_pubkey.
   */
  @Override
  protected Optional<Integer> getPendingDepositValidatorIndex(
      final BeaconState state, final PendingDeposit deposit) {
    return beaconStateAccessorsPq.getValidatorIndex(
        state,
        MiscHelpersPq.computeValidatorDepositPubkey(
            deposit.getPublicKeyBytes(), deposit.getWithdrawalCredentials()));
  }

  /**
   * apply_pending_deposit: a deposit tops up the validator with its key, or adds a validator unless
   * its credentials are BLS. A new validator with a legacy key exits at once, without consuming
   * exit churn. The deposit's signature is not checked.
   */
  @Override
  public void applyPendingDeposits(final MutableBeaconState state, final PendingDeposit deposit) {
    final XmssPublicKey pubkey =
        MiscHelpersPq.computeValidatorDepositPubkey(
            deposit.getPublicKeyBytes(), deposit.getWithdrawalCredentials());
    final Optional<Integer> validatorIndex =
        beaconStateAccessorsPq.getValidatorIndex(state, pubkey);
    if (validatorIndex.isPresent()) {
      beaconStateMutators.increaseBalance(state, validatorIndex.get(), deposit.getAmount());
      return;
    }
    if (deposit.getWithdrawalCredentials().get(0) == WithdrawalPrefixes.BLS_WITHDRAWAL_BYTE) {
      return;
    }
    final int index = state.getValidators().size();
    beaconStateMutatorsPq.addValidatorToRegistry(
        state,
        pubkey,
        MiscHelpersPq.computeDepositVrfRoot(deposit),
        deposit.getWithdrawalCredentials(),
        deposit.getAmount());
    if (PredicatesPq.isLegacyPubkey(deposit.getPublicKeyBytes())) {
      final UInt64 epoch = beaconStateAccessors.getCurrentEpoch(state);
      state
          .getValidators()
          .update(
              index,
              validator ->
                  validator
                      .withExitEpoch(epoch)
                      .withWithdrawableEpoch(
                          epoch.plus(specConfigPq.getMinValidatorWithdrawabilityDelay())));
    }
  }

  /**
   * process_preregistration_expiry: drop the preregistrations that expired by the epoch of the
   * latest payload bid, whose execution requests the next block applies.
   */
  @Override
  public void processPreregistrationExpiry(final MutableBeaconState state) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    final UInt64 latestPayloadEpoch =
        miscHelpers.computeEpochAtSlot(statePq.getLatestExecutionPayloadBid().getSlot());
    final SszList<ValidatorPreregistration> validatorPreregistrations =
        statePq.getValidatorPreregistrations();
    statePq.setValidatorPreregistrations(
        validatorPreregistrations.stream()
            .filter(
                preregistration -> latestPayloadEpoch.isLessThan(preregistration.getExpiryEpoch()))
            .collect(validatorPreregistrations.getSchema().collector()));
    final SszList<BuilderPreregistration> builderPreregistrations =
        statePq.getBuilderPreregistrations();
    statePq.setBuilderPreregistrations(
        builderPreregistrations.stream()
            .filter(
                preregistration -> latestPayloadEpoch.isLessThan(preregistration.getExpiryEpoch()))
            .collect(builderPreregistrations.getSchema().collector()));
  }
}
