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

package tech.pegasys.teku.spec.logic.versions.pq.forktransition;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.BLS_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.BUILDER_INDEX_DEPOSIT_REFUND;
import static tech.pegasys.teku.spec.constants.PqConstants.COMPOUNDING_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.ETH1_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.WithdrawalPrefixes;
import tech.pegasys.teku.spec.datastructures.interop.GenesisStateBuilder;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingConsolidation;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingPartialWithdrawal;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingWithdrawal;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.xmss.XmssPublicKey;

class PqStateUpgradeTest {

  private static final int VALIDATOR_COUNT = 16;
  private static final UInt64 ETH = UInt64.valueOf(1_000_000_000L);
  private static final List<BLSKeyPair> KEYS =
      new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT);

  // Heze starts after a Gloas genesis
  private static final UInt64 IZAR_EPOCH = UInt64.valueOf(2);

  private final Spec spec =
      TestSpecFactory.create(
          SpecMilestone.IZAR,
          Eth2Network.MINIMAL,
          builder -> builder.hezeForkEpoch(UInt64.ONE).izarForkEpoch(IZAR_EPOCH));
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsHeze hezeSchemas =
      SchemaDefinitionsHeze.required(spec.forMilestone(SpecMilestone.HEZE).getSchemaDefinitions());

  @Test
  void registeredValidatorsTakeTheirKeysAndOthersExit() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 0; index < VALIDATOR_COUNT - 2; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              // Written after the finalized slot
              register(state, VALIDATOR_COUNT - 2, VALIDATOR_COUNT - 2, 0, UInt64.ONE);
            });

    final Validator registered = post.getValidators().get(0);
    assertThat(registered.getXmssPublicKey()).isEqualTo(xmssPubkey(0));
    assertThat(registered.getVrfRoot()).isEqualTo(pqData(0).slice(40));
    assertThat(registered.getExecutionAddress()).isEqualTo(executionAddress(0));
    assertThat(registered.getMaxEffectiveBalance())
        .isEqualTo(config.getMaxEffectiveBalanceElectra());
    assertThat(registered.getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);

    for (final int index : List.of(VALIDATOR_COUNT - 2, VALIDATOR_COUNT - 1)) {
      final Validator unregistered = post.getValidators().get(index);
      assertThat(unregistered.getXmssPublicKey())
          .isEqualTo(
              MiscHelpersPq.computeLegacyXmssPubkey(
                  KEYS.get(index).getPublicKey().toBytesCompressed()));
      assertThat(unregistered.getExitEpoch()).isEqualTo(IZAR_EPOCH);
      assertThat(unregistered.getWithdrawableEpoch())
          .isEqualTo(IZAR_EPOCH.plus(config.getUnregisteredValidatorWithdrawabilityDelay()));
    }

    assertThat(post.getFork().getPreviousVersion()).isEqualTo(config.getHezeForkVersion());
    assertThat(post.getFork().getCurrentVersion()).isEqualTo(config.getIzarForkVersion());
    assertThat(post.getFork().getEpoch()).isEqualTo(IZAR_EPOCH);
    assertThat(spec.getActiveValidatorIndices(post, IZAR_EPOCH).toIntArray())
        .contains(0)
        .doesNotContain(VALIDATOR_COUNT - 2, VALIDATOR_COUNT - 1);
  }

  @Test
  void validatorsWithoutARegistrationKeepTheVersionOfTheirCredentials() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 0; index < VALIDATOR_COUNT; index++) {
                // The first four register no key, and the next four have the same credentials
                if (index >= 4) {
                  register(state, index, index, 0, UInt64.ZERO);
                }
                if (index < 8) {
                  final Bytes32 credentials =
                      Bytes32.wrap(
                          Bytes.concatenate(
                              Bytes.of(index % 4), compoundingCredentials(index).slice(1)));
                  state
                      .getValidators()
                      .update(index, validator -> validator.withWithdrawalCredentials(credentials));
                }
              }
            });

    // The prefix 0x03 is unknown, not that of a PQ validator
    assertThat(post.getValidators().stream().map(PqStateUpgradeTest::version).limit(8))
        .containsExactly(
            BLS_VALIDATOR_VERSION,
            ETH1_VALIDATOR_VERSION,
            COMPOUNDING_VALIDATOR_VERSION,
            BLS_VALIDATOR_VERSION,
            PQ_VALIDATOR_VERSION,
            PQ_VALIDATOR_VERSION,
            PQ_VALIDATOR_VERSION,
            PQ_VALIDATOR_VERSION);
  }

  @Test
  void consolidationFillsTheTargetUpToItsSweepThreshold() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              register(state, 0, 0, 48, UInt64.ZERO);
              // A consolidation names no key
              state
                  .getValidatorPqRegistrations()
                  .append(
                      hezeSchemas
                          .getValidatorPqRegistrationSchema()
                          .create(
                              UInt64.ONE, Bytes.wrap(new byte[80]), UInt64.ZERO, 0, UInt64.ZERO));
              for (int index = 2; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
            });

    assertThat(post.getBalances().getElement(0)).isEqualTo(ETH.times(48));
    assertThat(post.getValidators().get(0).getEffectiveBalance()).isEqualTo(ETH.times(48));
    assertThat(post.getValidators().get(0).getMaxEffectiveBalance()).isEqualTo(ETH.times(48));
    // 32 ETH less the 16 ETH that fit below the target's threshold
    assertThat(post.getBalances().getElement(1)).isEqualTo(ETH.times(16));
    assertThat(post.getValidators().get(1).getEffectiveBalance()).isEqualTo(ETH.times(16));
    assertThat(post.getValidators().get(1).getExitEpoch()).isEqualTo(IZAR_EPOCH);
  }

  @Test
  void pendingDepositsAreRefundedAfterThePendingBuilderWithdrawals() {
    final BuilderPendingWithdrawal builderWithdrawal =
        hezeSchemas
            .getBuilderPendingWithdrawalSchema()
            .create(executionAddress(9), ETH.times(5), UInt64.ZERO);
    final Bytes48 newKey =
        new MockStartValidatorKeyPairFactory()
            .generateKeyPairs(VALIDATOR_COUNT, VALIDATOR_COUNT + 1)
            .getFirst()
            .getPublicKey()
            .toBytesCompressed();
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 0; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              // Validator 3 has BLS credentials, and so no execution address
              state.getValidators().update(3, v -> v.withWithdrawalCredentials(Bytes32.ZERO));
              state.setDepositBalanceToConsume(ETH);
              state.getBuilderPendingWithdrawals().append(builderWithdrawal);
              state
                  .getPendingDeposits()
                  .appendAll(
                      List.of(
                          // A top-up goes to the validator's address, not the deposit's
                          pendingDeposit(pubkey(2), compoundingCredentials(7), ETH.times(1)),
                          // unless the validator has none
                          pendingDeposit(pubkey(3), compoundingCredentials(7), ETH.times(2)),
                          pendingDeposit(newKey, compoundingCredentials(8), ETH.times(3)),
                          // No address at all: not refunded
                          pendingDeposit(newKey, Bytes32.ZERO, ETH.times(4))));
            });

    assertThat(post.getBuilderPendingWithdrawals())
        .containsExactly(
            builderWithdrawal,
            refund(executionAddress(2), ETH.times(1)),
            refund(executionAddress(7), ETH.times(2)),
            refund(executionAddress(8), ETH.times(3)));
    assertThat(post.getPendingValidatorDeposits()).isEmpty();
    assertThat(post.getDepositBalanceToConsume()).isEqualTo(UInt64.ZERO);
  }

  @Test
  void pendingConsolidationsComeFirstAndNoneSurvives() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              register(state, 0, 0, 40, UInt64.ZERO);
              // Registrations of 1 for 0 and of 2 for 3, an unregistered target
              register(state, 1, 0, 0, UInt64.ZERO);
              register(state, 2, 3, 0, UInt64.ZERO);
              for (int index = 4; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              state
                  .getPendingConsolidations()
                  .appendAll(List.of(pendingConsolidation(4, 0), pendingConsolidation(5, 6)));
            });

    // 4's pending consolidation fills the 8 ETH below 0's threshold before 1's registration
    assertThat(post.getBalances().getElement(0)).isEqualTo(ETH.times(40));
    assertThat(post.getBalances().getElement(4)).isEqualTo(ETH.times(24));
    assertThat(post.getBalances().getElement(1)).isEqualTo(ETH.times(32));
    // 6 has the maximum threshold, so all of 5's balance fits
    assertThat(post.getBalances().getElement(5)).isEqualTo(UInt64.ZERO);
    assertThat(post.getBalances().getElement(6)).isEqualTo(ETH.times(64));
    // A legacy target takes nothing
    assertThat(post.getBalances().getElement(2)).isEqualTo(ETH.times(32));
    assertThat(post.getPendingConsolidations()).isEmpty();
    // A consolidation raises no threshold
    assertThat(post.getValidators().get(0).getMaxEffectiveBalance()).isEqualTo(ETH.times(40));
  }

  @Test
  void consolidationLeavesPendingWithdrawalsWithTheSource() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              register(state, 0, 0, 64, UInt64.ZERO);
              register(state, 1, 0, 0, UInt64.ZERO);
              for (int index = 2; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              state.getPendingPartialWithdrawals().append(pendingPartialWithdrawal(1, 5));
            });

    assertThat(post.getBalances().getElement(0)).isEqualTo(ETH.times(59));
    assertThat(post.getBalances().getElement(1)).isEqualTo(ETH.times(5));
    // 1 is legacy, so its pending withdrawal goes
    assertThat(post.getPendingPartialWithdrawals()).isEmpty();
  }

  @Test
  void registrationOfAnExitingSourceOrForAnExitingTargetIsNoConsolidation() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              register(state, 0, 0, 64, UInt64.ZERO);
              register(state, 1, 0, 0, UInt64.ZERO);
              register(state, 2, 2, 64, UInt64.ZERO);
              register(state, 3, 2, 0, UInt64.ZERO);
              for (int index = 4; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              exit(state, 1, UInt64.valueOf(10));
              exit(state, 2, UInt64.valueOf(10));
            });

    assertThat(post.getBalances().getElement(0)).isEqualTo(ETH.times(32));
    assertThat(post.getBalances().getElement(1)).isEqualTo(ETH.times(32));
    assertThat(post.getBalances().getElement(2)).isEqualTo(ETH.times(32));
    assertThat(post.getBalances().getElement(3)).isEqualTo(ETH.times(32));
    // 2 keeps its registration while exiting
    assertThat(post.getValidators().get(2).getXmssPublicKey()).isEqualTo(xmssPubkey(2));
    assertThat(post.getValidators().get(2).getExitEpoch()).isEqualTo(UInt64.valueOf(10));
  }

  @Test
  void legacyExitsComeForwardAndKeepALaterWithdrawableEpoch() {
    final UInt64 delayedWithdrawableEpoch =
        IZAR_EPOCH.plus(config.getUnregisteredValidatorWithdrawabilityDelay());
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 5; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              exit(state, 0, UInt64.valueOf(10));
              exit(state, 1, IZAR_EPOCH);
              exit(state, 4, UInt64.ZERO);
              state
                  .getValidators()
                  .update(4, validator -> validator.withWithdrawableEpoch(UInt64.ONE));
              state
                  .getValidators()
                  .update(
                      1,
                      validator ->
                          validator.withWithdrawableEpoch(delayedWithdrawableEpoch.plus(5)));
              state.getValidators().update(2, validator -> validator.withSlashed(true));
            });

    assertThat(post.getValidators().get(0).getExitEpoch()).isEqualTo(IZAR_EPOCH);
    assertThat(post.getValidators().get(0).getWithdrawableEpoch())
        .isEqualTo(delayedWithdrawableEpoch);
    assertThat(post.getValidators().get(1).getExitEpoch()).isEqualTo(IZAR_EPOCH);
    assertThat(post.getValidators().get(1).getWithdrawableEpoch())
        .isEqualTo(delayedWithdrawableEpoch.plus(5));
    assertThat(post.getValidators().get(2).getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(post.getValidators().get(3).getExitEpoch()).isEqualTo(IZAR_EPOCH);
    assertThat(post.getValidators().get(3).getWithdrawableEpoch())
        .isEqualTo(delayedWithdrawableEpoch);
    // Already withdrawable
    assertThat(post.getValidators().get(4).getExitEpoch()).isEqualTo(UInt64.ZERO);
    assertThat(post.getValidators().get(4).getWithdrawableEpoch()).isEqualTo(UInt64.ONE);
  }

  @Test
  void onlyBuildersNotExitingKeepTheirRegistration() {
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 0; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              for (int index = 0; index < 3; index++) {
                state
                    .getBuilders()
                    .append(
                        new BuilderGloas(
                            KEYS.get(index).getPublicKey(),
                            0,
                            executionAddress(index),
                            ETH,
                            UInt64.ZERO,
                            index == 1 ? UInt64.valueOf(10) : FAR_FUTURE_EPOCH));
                // Written after the finalized slot, which builder registrations ignore
                state
                    .getBuilderPqRegistrations()
                    .append(
                        hezeSchemas
                            .getBuilderPqRegistrationSchema()
                            .create(
                                KEYS.get(index).getPublicKey(),
                                pqData(index).slice(0, 40),
                                UInt64.ONE));
              }
            });

    assertThat(post.getBuilders().get(0).getXmssPublicKey()).isEqualTo(xmssPubkey(0));
    assertThat(post.getBuilders().get(0).getWithdrawableEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(post.getBuilders().get(1).getXmssPublicKey())
        .isEqualTo(
            MiscHelpersPq.computeLegacyXmssPubkey(KEYS.get(1).getPublicKey().toBytesCompressed()));
    assertThat(post.getBuilders().get(1).getWithdrawableEpoch()).isEqualTo(IZAR_EPOCH);
  }

  private BeaconStatePq upgrade(final Consumer<MutableBeaconStateHeze> preUpgrade) {
    final GenesisStateBuilder genesis = new GenesisStateBuilder().spec(spec).signDeposits(true);
    for (int index = 0; index < VALIDATOR_COUNT; index++) {
      genesis.addValidator(KEYS.get(index), compoundingCredentials(index));
    }
    final BeaconState heze =
        upgrade(SpecMilestone.HEZE, genesis.build(), spec.computeStartSlotAtEpoch(UInt64.ONE));
    final BeaconState pre =
        heze.updated(state -> preUpgrade.accept(MutableBeaconStateHeze.required(state)));
    return BeaconStatePq.required(
        upgrade(SpecMilestone.IZAR, pre, spec.computeStartSlotAtEpoch(IZAR_EPOCH)));
  }

  private BeaconState upgrade(
      final SpecMilestone milestone, final BeaconState state, final UInt64 slot) {
    return spec.forMilestone(milestone)
        .getStateUpgrade()
        .orElseThrow()
        .upgrade(state.updated(mutable -> mutable.setSlot(slot)));
  }

  private void register(
      final MutableBeaconStateHeze state,
      final int index,
      final int target,
      final int sweepThreshold,
      final UInt64 slot) {
    state
        .getValidatorPqRegistrations()
        .append(
            hezeSchemas
                .getValidatorPqRegistrationSchema()
                .create(
                    UInt64.valueOf(index),
                    pqData(index),
                    UInt64.valueOf(target),
                    sweepThreshold,
                    slot));
  }

  private void exit(final MutableBeaconStateHeze state, final int index, final UInt64 exitEpoch) {
    state
        .getValidators()
        .update(
            index,
            validator ->
                validator
                    .withExitEpoch(exitEpoch)
                    .withWithdrawableEpoch(
                        exitEpoch.plus(config.getMinValidatorWithdrawabilityDelay())));
  }

  private PendingConsolidation pendingConsolidation(final int source, final int target) {
    return hezeSchemas
        .getPendingConsolidationSchema()
        .create(SszUInt64.of(UInt64.valueOf(source)), SszUInt64.of(UInt64.valueOf(target)));
  }

  private PendingPartialWithdrawal pendingPartialWithdrawal(final int index, final int eth) {
    return hezeSchemas
        .getPendingPartialWithdrawalSchema()
        .create(
            SszUInt64.of(UInt64.valueOf(index)),
            SszUInt64.of(ETH.times(eth)),
            SszUInt64.of(UInt64.valueOf(100)));
  }

  private BuilderPendingWithdrawal refund(final Eth1Address address, final UInt64 amount) {
    return hezeSchemas
        .getBuilderPendingWithdrawalSchema()
        .create(address, amount, BUILDER_INDEX_DEPOSIT_REFUND);
  }

  private static int version(final Validator validator) {
    return ((ValidatorPq) validator).getVersion();
  }

  private static Bytes48 pubkey(final int index) {
    return KEYS.get(index).getPublicKey().toBytesCompressed();
  }

  private PendingDeposit pendingDeposit(
      final Bytes48 pubkey, final Bytes32 withdrawalCredentials, final UInt64 amount) {
    return hezeSchemas
        .getPendingDepositSchema()
        .create(
            new SszPublicKey(pubkey),
            SszBytes32.of(withdrawalCredentials),
            SszUInt64.of(amount),
            new SszSignature(BLSSignature.empty()),
            SszUInt64.of(UInt64.ZERO));
  }

  private static Bytes pqData(final int index) {
    final byte[] bytes = new byte[80];
    Arrays.fill(bytes, (byte) (index + 1));
    return Bytes.wrap(bytes);
  }

  private static XmssPublicKey xmssPubkey(final int index) {
    return XmssPublicKey.fromBytes(pqData(index).slice(0, 40));
  }

  private static Eth1Address executionAddress(final int index) {
    return Eth1Address.fromBytes(Bytes.concatenate(Bytes.wrap(new byte[19]), Bytes.of(index + 1)));
  }

  private static Bytes32 compoundingCredentials(final int index) {
    return Bytes32.wrap(
        Bytes.concatenate(
            WithdrawalPrefixes.COMPOUNDING_WITHDRAWAL_PREFIX,
            Bytes.wrap(new byte[11]),
            executionAddress(index).getWrappedBytes()));
  }
}
