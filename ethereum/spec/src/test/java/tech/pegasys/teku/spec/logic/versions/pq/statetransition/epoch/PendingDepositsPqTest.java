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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.ZERO_VRF_ROOT;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** Izar's deposit queue, which has the deposits of the EIP-8394 deposit contract. */
class PendingDepositsPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final UInt64 AMOUNT = UInt64.valueOf(1_000_000_000L);
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static BeaconStatePq genesis;

  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(SPEC);
  private final EpochProcessorPq epochProcessor =
      (EpochProcessorPq) SPEC.forMilestone(SpecMilestone.IZAR).getEpochProcessor();

  @BeforeAll
  static void createGenesis() {
    genesis = BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, VALIDATOR_COUNT));
  }

  @Test
  void aDepositCreatesAValidatorWithItsOwnKeysAddressAndMaximum() {
    final PendingValidatorDeposit deposit =
        new PendingValidatorDeposit(
            dataStructureUtil.randomXmssPublicKey(),
            dataStructureUtil.randomVrfRoot(),
            dataStructureUtil.randomEth1Address(),
            UInt64.valueOf(64_000_000_000L),
            AMOUNT,
            UInt64.ZERO);

    final BeaconStatePq post = process(List.of(deposit));

    final ValidatorPq validator = createdValidator(post);
    assertThat(validator.getXmssPublicKey()).isEqualTo(deposit.getPubkey());
    assertThat(validator.getVrfRoot()).isEqualTo(deposit.getVrfRoot());
    assertThat(validator.getExecutionAddress()).isEqualTo(deposit.getExecutionAddress());
    assertThat(validator.getMaxEffectiveBalance()).isEqualTo(deposit.getMaxEffectiveBalance());
    assertThat(validator.getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(post.getBalances().getElement(VALIDATOR_COUNT)).isEqualTo(AMOUNT);
    assertThat(post.getPendingValidatorDeposits()).isEmpty();
  }

  @Test
  void aDepositForAKnownKeyOnlyTopsUp() {
    final PendingValidatorDeposit deposit = depositFor(genesisKey(3));

    final BeaconStatePq post = process(List.of(deposit));

    assertThat(post.getValidators()).isEqualTo(genesis.getValidators());
    assertThat(post.getBalances().getElement(3))
        .isEqualTo(genesis.getBalances().getElement(3).plus(AMOUNT));
    assertThat(post.getPendingValidatorDeposits()).isEmpty();
  }

  @Test
  void aDepositForAnExitingValidatorGoesToTheEndOfItsQueue() {
    final PendingValidatorDeposit forExiting = depositFor(genesisKey(3));
    final PendingValidatorDeposit notFinalized =
        new PendingValidatorDeposit(
            dataStructureUtil.randomXmssPublicKey(),
            dataStructureUtil.randomVrfRoot(),
            dataStructureUtil.randomEth1Address(),
            AMOUNT,
            AMOUNT,
            UInt64.ONE);

    final BeaconStatePq post =
        process(
            withExitingValidator(3, UInt64.valueOf(5), UInt64.valueOf(261)),
            List.of(forExiting, depositFor(genesisKey(4)), notFinalized));

    assertThat(post.getBalances().getElement(3)).isEqualTo(genesis.getBalances().getElement(3));
    assertThat(post.getBalances().getElement(4))
        .isEqualTo(genesis.getBalances().getElement(4).plus(AMOUNT));
    assertThat(post.getPendingValidatorDeposits()).containsExactly(notFinalized, forExiting);
  }

  @Test
  void depositsAboveTheChurnLimitWaitAndTheRestOfItCarriesOver() {
    final UInt64 churnLimit = activationChurnLimit();
    final PendingValidatorDeposit first = depositFor(genesisKey(3));
    final PendingValidatorDeposit tooLarge = depositFor(genesisKey(4), churnLimit);

    final BeaconStatePq post = process(List.of(first, tooLarge));

    assertThat(post.getBalances().getElement(3))
        .isEqualTo(genesis.getBalances().getElement(3).plus(AMOUNT));
    assertThat(post.getPendingValidatorDeposits()).containsExactly(tooLarge);
    assertThat(post.getDepositBalanceToConsume()).isEqualTo(churnLimit.minus(AMOUNT));
  }

  @Test
  void anEpochAppliesAtMost128Deposits() {
    final List<PendingValidatorDeposit> deposits =
        Collections.nCopies(129, depositFor(genesisKey(3)));
    // The churn limit would let all of them in
    assertThat(activationChurnLimit()).isGreaterThan(AMOUNT.times(129));

    final BeaconStatePq post = process(deposits);

    assertThat(post.getBalances().getElement(3))
        .isEqualTo(genesis.getBalances().getElement(3).plus(AMOUNT.times(128)));
    assertThat(post.getPendingValidatorDeposits()).hasSize(1);
    assertThat(post.getDepositBalanceToConsume()).isEqualTo(UInt64.ZERO);
  }

  @Test
  void aDepositForAWithdrawnValidatorTopsItUpWithoutChurn() {
    final PendingValidatorDeposit deposit =
        depositFor(genesisKey(3), activationChurnLimit().plus(1));

    final BeaconStatePq post =
        process(withExitingValidator(3, UInt64.ZERO, UInt64.ZERO), List.of(deposit));

    assertThat(post.getBalances().getElement(3))
        .isEqualTo(genesis.getBalances().getElement(3).plus(deposit.getAmount()));
    assertThat(post.getPendingValidatorDeposits()).isEmpty();
  }

  @Test
  void thereAreNoDepositsOfTheOldContractsToApply() {
    assertThatThrownBy(
            () ->
                genesis.updated(
                    state ->
                        epochProcessor.applyPendingDeposits(
                            state, dataStructureUtil.randomPendingDeposit())))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private BeaconStatePq process(final List<PendingValidatorDeposit> deposits) {
    return process(genesis, deposits);
  }

  private BeaconStatePq process(
      final BeaconStatePq state, final List<PendingValidatorDeposit> deposits) {
    return state.updatedPq(
        mutable -> {
          mutable.getPendingValidatorDeposits().appendAll(deposits);
          epochProcessor.processPendingDeposits(mutable);
        });
  }

  private static UInt64 activationChurnLimit() {
    return BeaconStateAccessorsPq.required(
            SPEC.forMilestone(SpecMilestone.IZAR).beaconStateAccessors())
        .getActivationChurnLimit(genesis);
  }

  private static ValidatorPq createdValidator(final BeaconStatePq state) {
    assertThat(state.getValidators()).hasSize(VALIDATOR_COUNT + 1);
    return (ValidatorPq) state.getValidators().get(VALIDATOR_COUNT);
  }

  private static BeaconStatePq withExitingValidator(
      final int index, final UInt64 exitEpoch, final UInt64 withdrawableEpoch) {
    return genesis.updatedPq(
        mutable ->
            mutable
                .getValidators()
                .update(
                    index,
                    validator ->
                        validator
                            .withExitEpoch(exitEpoch)
                            .withWithdrawableEpoch(withdrawableEpoch)));
  }

  private static XmssPublicKey genesisKey(final int index) {
    return genesis.getValidators().get(index).getXmssPublicKey();
  }

  private static PendingValidatorDeposit depositFor(final XmssPublicKey key) {
    return depositFor(key, AMOUNT);
  }

  private static PendingValidatorDeposit depositFor(final XmssPublicKey key, final UInt64 amount) {
    return new PendingValidatorDeposit(
        key, ZERO_VRF_ROOT, Eth1Address.ZERO, UInt64.ZERO, amount, UInt64.ZERO);
  }
}
