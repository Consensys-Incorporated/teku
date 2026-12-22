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

package tech.pegasys.teku.api.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.constants.EthConstants.ETH_TO_GWEI;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.api.migrated.IdealAttestationReward;
import tech.pegasys.teku.api.migrated.TotalAttestationReward;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.EpochProcessor;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.RewardAndPenalty.RewardComponent;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.RewardAndPenaltyDeltas;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.TotalBalances;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatusFactory;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatuses;
import tech.pegasys.teku.spec.logic.versions.altair.helpers.BeaconStateAccessorsAltair;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class EpochAttestationRewardsCalculatorTest {

  private final Spec spec = spy(TestSpecFactory.createMainnetCapella());
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SpecVersion specVersion = mock(SpecVersion.class);
  private final EpochProcessor epochProcessor = mock(EpochProcessor.class);
  private final BeaconStateAccessorsAltair beaconStateAccessorsAltair =
      mock(BeaconStateAccessorsAltair.class);
  private final SpecConfig specConfig = mock(SpecConfig.class);
  private final ValidatorStatusFactory validatorStatusFactory = mock(ValidatorStatusFactory.class);
  private final MiscHelpers miscHelpers = spec.getGenesisSpec().miscHelpers();
  private EpochAttestationRewardsCalculator calculator;

  @BeforeEach
  public void setUp() {
    when(specVersion.getEpochProcessor()).thenReturn(epochProcessor);
    when(specVersion.getValidatorStatusFactory()).thenReturn(validatorStatusFactory);
    when(specVersion.beaconStateAccessors()).thenReturn(beaconStateAccessorsAltair);
    when(specVersion.getConfig()).thenReturn(specConfig);
    when(specVersion.miscHelpers()).thenReturn(miscHelpers);
    when(specVersion.getMilestone()).thenReturn(SpecMilestone.CAPELLA);
  }

  /*
   In this test we are creating a scenario where only one active and eligible validator is attesting.
   In this hypothetical scenario, the maximum reward for 32 effective balance should be:
   - 40.6% of 32 for Timely Target = 12.992 ~ 13
   - 21.9% of 32 for Timely Source = 7.008 ~ 7
   - 21.9% of 32 for Timely Head = 7.008 ~ 7

   More details at https://eth2book.info/capella/part2/incentives/rewards/#rewards
  */
  @Test
  public void
      idealAttestationRewardsCalculationForMaximumEffectiveBalanceShouldMatchExpectedResult() {
    final IdealAttestationReward expectedMaximumReward =
        new IdealAttestationReward(ETH_TO_GWEI.times(UInt64.valueOf(32)));
    expectedMaximumReward.addTarget(13);
    expectedMaximumReward.addSource(7);
    expectedMaximumReward.addHead(7);

    when(beaconStateAccessorsAltair.getBaseRewardPerIncrement(any())).thenReturn(UInt64.ONE);
    when(specConfig.getEffectiveBalanceIncrement()).thenReturn(ETH_TO_GWEI);
    when(specConfig.getMaxEffectiveBalance()).thenReturn(ETH_TO_GWEI.times(32));

    final BeaconState beaconState = dataStructureUtil.randomBeaconState();
    final SszList<Validator> validators = beaconState.getValidators();
    final List<String> validatorPubKeys = List.of(validators.get(0).getPublicKey().toHexString());

    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);

    final TotalBalances totalBalances = mock(TotalBalances.class);
    when(totalBalances.getPreviousEpochHeadAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getPreviousEpochSourceAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getPreviousEpochTargetAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getCurrentEpochActiveValidators()).thenReturn(ETH_TO_GWEI);

    final ValidatorStatuses validatorStatuses =
        new ValidatorStatuses(List.of(validatorStatus), totalBalances);
    when(validatorStatusFactory.createValidatorStatuses(any())).thenReturn(validatorStatuses);

    calculator = new EpochAttestationRewardsCalculator(specVersion, beaconState, validatorPubKeys);

    assertThat(calculator.idealAttestationRewards().get(32)).isEqualTo(expectedMaximumReward);
  }

  /*
   get_base_reward divides the effective balance by EFFECTIVE_BALANCE_INCREMENT. With an increment
   of 2 ETH, 32 ETH is 16 increments, so with a base reward of 1 Gwei per increment and one fully
   participating increment the ideal rewards for 32 ETH are:
   - Timely Target: 16 * 26 / 64 = 6
   - Timely Source: 16 * 14 / 64 = 3
   - Timely Head: 16 * 14 / 64 = 3
  */
  @Test
  public void idealAttestationRewardsShouldUseEffectiveBalanceIncrement() {
    final UInt64 effectiveBalanceIncrement = ETH_TO_GWEI.times(2);
    when(beaconStateAccessorsAltair.getBaseRewardPerIncrement(any())).thenReturn(UInt64.ONE);
    when(specConfig.getEffectiveBalanceIncrement()).thenReturn(effectiveBalanceIncrement);
    when(specConfig.getMaxEffectiveBalance()).thenReturn(ETH_TO_GWEI.times(32));

    final IdealAttestationReward expectedReward = new IdealAttestationReward(ETH_TO_GWEI.times(32));
    expectedReward.addTarget(6);
    expectedReward.addSource(3);
    expectedReward.addHead(3);

    final BeaconState beaconState = dataStructureUtil.randomBeaconState();
    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);

    final TotalBalances totalBalances = mock(TotalBalances.class);
    when(totalBalances.getPreviousEpochHeadAttesters()).thenReturn(effectiveBalanceIncrement);
    when(totalBalances.getPreviousEpochSourceAttesters()).thenReturn(effectiveBalanceIncrement);
    when(totalBalances.getPreviousEpochTargetAttesters()).thenReturn(effectiveBalanceIncrement);
    when(totalBalances.getCurrentEpochActiveValidators()).thenReturn(effectiveBalanceIncrement);

    final ValidatorStatuses validatorStatuses =
        new ValidatorStatuses(List.of(validatorStatus), totalBalances);
    when(validatorStatusFactory.createValidatorStatuses(any())).thenReturn(validatorStatuses);

    final List<String> validatorPubKeys =
        List.of(beaconState.getValidators().get(0).getPublicKey().toHexString());

    calculator = new EpochAttestationRewardsCalculator(specVersion, beaconState, validatorPubKeys);

    assertThat(calculator.idealAttestationRewards().get(32)).isEqualTo(expectedReward);
  }

  /*
   From Electra the maximum effective balance is 2048 ETH. With one fully participating validator
   at that balance and a base reward of 1 Gwei per increment, the ideal rewards for 2048 ETH are:
   - Timely Target: 2048 * 26 / 64 = 832
   - Timely Source: 2048 * 14 / 64 = 448
   - Timely Head: 2048 * 14 / 64 = 448
  */
  @Test
  public void idealAttestationRewardsShouldCoverMaximumEffectiveBalanceElectra() {
    final SpecConfig specConfigElectra =
        TestSpecFactory.createMainnetElectra().getGenesisSpecConfig();
    when(specVersion.getConfig()).thenReturn(specConfigElectra);
    when(beaconStateAccessorsAltair.getBaseRewardPerIncrement(any())).thenReturn(UInt64.ONE);

    final UInt64 maxEffectiveBalance = ETH_TO_GWEI.times(2048);
    final IdealAttestationReward expectedMaximumReward =
        new IdealAttestationReward(maxEffectiveBalance);
    expectedMaximumReward.addTarget(832);
    expectedMaximumReward.addSource(448);
    expectedMaximumReward.addHead(448);

    final BeaconState beaconState = dataStructureUtil.randomBeaconState();
    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);

    final TotalBalances totalBalances = mock(TotalBalances.class);
    when(totalBalances.getPreviousEpochHeadAttesters()).thenReturn(maxEffectiveBalance);
    when(totalBalances.getPreviousEpochSourceAttesters()).thenReturn(maxEffectiveBalance);
    when(totalBalances.getPreviousEpochTargetAttesters()).thenReturn(maxEffectiveBalance);
    when(totalBalances.getCurrentEpochActiveValidators()).thenReturn(maxEffectiveBalance);

    final ValidatorStatuses validatorStatuses =
        new ValidatorStatuses(List.of(validatorStatus), totalBalances);
    when(validatorStatusFactory.createValidatorStatuses(any())).thenReturn(validatorStatuses);

    final List<String> validatorPubKeys =
        List.of(beaconState.getValidators().get(0).getPublicKey().toHexString());

    calculator = new EpochAttestationRewardsCalculator(specVersion, beaconState, validatorPubKeys);

    final List<IdealAttestationReward> idealAttestationRewards =
        calculator.idealAttestationRewards();
    assertThat(idealAttestationRewards).hasSize(2049);
    assertThat(idealAttestationRewards.get(2048)).isEqualTo(expectedMaximumReward);
  }

  @Test
  public void totalAttestationRewardShouldMapEpochProcessorResultCorrectly() {
    final BeaconState beaconState = dataStructureUtil.randomBeaconState();
    final SszList<Validator> validators = beaconState.getValidators();
    final List<String> validatorPubKeys =
        List.of(
            validators.get(0).getPublicKey().toHexString(),
            validators.get(1).getPublicKey().toHexString());

    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);
    final ValidatorStatuses validatorStatuses =
        new ValidatorStatuses(List.of(validatorStatus, validatorStatus), mock(TotalBalances.class));
    when(validatorStatusFactory.createValidatorStatuses(any())).thenReturn(validatorStatuses);

    final RewardAndPenaltyDeltas expectedTotalRewards =
        RewardAndPenaltyDeltas.detailed(validatorPubKeys.size());
    for (int i = 0; i < validatorPubKeys.size(); i++) {
      expectedTotalRewards.getDelta(i).reward(RewardComponent.HEAD, UInt64.ONE);
      expectedTotalRewards.getDelta(i).reward(RewardComponent.SOURCE, UInt64.ONE);
      expectedTotalRewards.getDelta(i).reward(RewardComponent.TARGET, UInt64.ONE);
    }

    when(epochProcessor.getRewardAndPenaltyDeltas(any(), any(), any()))
        .thenReturn(expectedTotalRewards);

    calculator = new EpochAttestationRewardsCalculator(specVersion, beaconState, validatorPubKeys);

    final List<TotalAttestationReward> totalAttestationRewards =
        calculator.totalAttestationRewards();
    assertThat(totalAttestationRewards).hasSize(validatorPubKeys.size());

    for (int i = 0; i < validatorPubKeys.size(); i++) {
      final TotalAttestationReward totalAttestationReward = totalAttestationRewards.get(i);
      assertThat(totalAttestationReward.getValidatorIndex()).isEqualTo(i);
      assertThat(totalAttestationReward.getHead()).isEqualTo(1);
      assertThat(totalAttestationReward.getSource()).isEqualTo(1);
      assertThat(totalAttestationReward.getTarget()).isEqualTo(1);
    }
  }

  @Test
  public void shouldHandleValidatorPublicKeysAndIndicesAsId() {
    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);
    final ValidatorStatuses validatorStatuses =
        new ValidatorStatuses(List.of(validatorStatus, validatorStatus), mock(TotalBalances.class));
    when(validatorStatusFactory.createValidatorStatuses(any())).thenReturn(validatorStatuses);

    final BeaconState beaconState = dataStructureUtil.randomBeaconState();
    final SszList<Validator> validators = beaconState.getValidators();
    final List<String> validatorIds = new ArrayList<>();
    // Validator 0 pubkey
    validatorIds.add(validators.get(0).getPublicKey().toHexString());
    // Validator 1 index
    validatorIds.add(String.valueOf(1));

    calculator = new EpochAttestationRewardsCalculator(specVersion, beaconState, validatorIds);

    final List<Integer> validatorIndices = calculator.getValidatorIndices();
    assertThat(validatorIndices).contains(0, 1);
  }

  /*
   PQ weighs the flags 15/26/15 and divides a flag reward by the previous epoch's attesting balance.
   With one fully participating increment in an attesting balance of 1 ETH, while the current active
   balance is 2 ETH, the ideal rewards for 32 ETH are:
   - Timely Target: 32 * 26 / 64 = 13
   - Timely Source: 32 * 15 / 64 = 7
   - Timely Head: 32 * 15 / 64 = 7
  */
  @Test
  public void idealAttestationRewardsShouldUsePqWeightsAndThePreviousAttestingBalance() {
    final Spec pqSpec = TestSpecFactory.createMainnetPq();
    when(specVersion.miscHelpers()).thenReturn(pqSpec.getGenesisSpec().miscHelpers());
    when(specVersion.getMilestone()).thenReturn(SpecMilestone.IZAR);
    when(beaconStateAccessorsAltair.getBaseRewardPerIncrement(any())).thenReturn(UInt64.ONE);
    when(specConfig.getEffectiveBalanceIncrement()).thenReturn(ETH_TO_GWEI);
    when(specConfig.getMaxEffectiveBalance()).thenReturn(ETH_TO_GWEI.times(32));

    final IdealAttestationReward expectedReward = new IdealAttestationReward(ETH_TO_GWEI.times(32));
    expectedReward.addTarget(13);
    expectedReward.addSource(7);
    expectedReward.addHead(7);

    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);
    final TotalBalances totalBalances = mock(TotalBalances.class);
    when(totalBalances.getPreviousEpochHeadAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getPreviousEpochSourceAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getPreviousEpochTargetAttesters()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getPreviousEpochActiveValidators()).thenReturn(ETH_TO_GWEI);
    when(totalBalances.getCurrentEpochActiveValidators()).thenReturn(ETH_TO_GWEI.times(2));
    when(validatorStatusFactory.createValidatorStatuses(any()))
        .thenReturn(new ValidatorStatuses(List.of(validatorStatus), totalBalances));

    calculator =
        new EpochAttestationRewardsCalculator(
            specVersion, new DataStructureUtil(pqSpec).randomBeaconState(), List.of("0"));

    assertThat(calculator.idealAttestationRewards().get(32)).isEqualTo(expectedReward);
  }

  @Test
  public void shouldTakeXmssKeysAsIdsOfPqValidators() {
    final ValidatorStatus validatorStatus = mock(ValidatorStatus.class);
    when(validatorStatus.isEligibleValidator()).thenReturn(true);
    when(validatorStatusFactory.createValidatorStatuses(any()))
        .thenReturn(
            new ValidatorStatuses(
                List.of(validatorStatus, validatorStatus), mock(TotalBalances.class)));
    final BeaconState pqState =
        new DataStructureUtil(TestSpecFactory.createMinimalPq()).randomBeaconState();

    calculator =
        new EpochAttestationRewardsCalculator(
            specVersion,
            pqState,
            List.of(pqState.getValidators().get(1).getXmssPublicKey().toBytes().toHexString()));

    assertThat(calculator.getValidatorIndices()).containsExactly(1);
  }
}
