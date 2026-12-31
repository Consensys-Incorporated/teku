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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

class BeaconStateMutatorsPqTest {
  private static final long ETH = 1_000_000_000L;
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x0A, 40);
  private static final Eth1Address ADDRESS =
      Eth1Address.fromHexString("0x2222222222222222222222222222222222222222");

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final PredicatesPq predicates = new PredicatesPq(config);
  private final MiscHelpersPq miscHelpers =
      new MiscHelpersPq(config, predicates, schemaDefinitions);
  private final BeaconStateAccessorsPq accessors =
      new BeaconStateAccessorsPq(config, schemaDefinitions, predicates, miscHelpers);
  private final BeaconStateMutatorsPq mutators =
      new BeaconStateMutatorsPq(config, miscHelpers, accessors, schemaDefinitions);
  private final BeaconStateSchemaPq schema =
      BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());

  // Izar has no switch to compounding, the one user of queue_excess_active_balance
  @Test
  void excessBalanceIsNeverQueued() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(40 * ETH));
    assertThatThrownBy(
            () -> state.updatedPq(mutable -> mutators.queueExcessActiveBalance(mutable, 0)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  // get_validator_from_deposit: the requested maximum caps the effective balance. It is rounded
  // down to an increment, and one out of range is MAX_EFFECTIVE_BALANCE_IZAR
  @Test
  void aNewValidatorTakesTheMaximumOfItsDeposit() {
    for (final long requestedGwei : List.of(4096 * ETH, 4096 * ETH + 1, 4097 * ETH - 1)) {
      final ValidatorPq requested =
          miscHelpers.getValidatorFromDeposit(deposit(0, requestedGwei, 5000 * ETH));
      assertThat(requested.getMaxEffectiveBalance()).isEqualTo(UInt64.valueOf(4096 * ETH));
      assertThat(requested.getEffectiveBalance()).isEqualTo(UInt64.valueOf(4096 * ETH));
      assertThat(requested.getXmssPublicKey()).isEqualTo(key(0));
      assertThat(requested.getVrfRoot()).isEqualTo(VRF_ROOT);
      assertThat(requested.getExecutionAddress()).isEqualTo(ADDRESS);
      assertThat(requested.getVersion()).isEqualTo(PQ_VALIDATOR_VERSION);
    }
    for (final long outOfRangeGwei : List.of(0L, 32 * ETH - 1, 8192 * ETH + 1)) {
      final ValidatorPq defaulted =
          miscHelpers.getValidatorFromDeposit(deposit(0, outOfRangeGwei, 5000 * ETH + 1));
      assertThat(defaulted.getMaxEffectiveBalance()).isEqualTo(config.getMaxEffectiveBalanceIzar());
      assertThat(defaulted.getEffectiveBalance()).isEqualTo(UInt64.valueOf(5000 * ETH));
      assertThat(defaulted.getActivationEligibilityEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    }
  }

  private static PendingValidatorDeposit deposit(
      final int keyIndex, final long maxEffectiveBalance, final long amount) {
    return new PendingValidatorDeposit(
        key(keyIndex),
        VRF_ROOT,
        ADDRESS,
        UInt64.valueOf(maxEffectiveBalance),
        UInt64.valueOf(amount),
        UInt64.ZERO);
  }

  @Test
  void addValidatorToRegistryExtendsEveryPerValidatorList() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(32 * ETH))
            .updatedPq(
                mutable -> mutators.addValidatorToRegistry(mutable, deposit(1, 0, 33 * ETH)));

    assertThat(state.getValidators()).hasSize(2);
    final Validator added = state.getValidators().get(1);
    assertThat(added.getXmssPublicKey()).isEqualTo(key(1));
    assertThat(added.getVrfRoot()).isEqualTo(VRF_ROOT);
    assertThat(added.getEffectiveBalance()).isEqualTo(UInt64.valueOf(33 * ETH));
    assertThat(state.getBalances().getElement(1)).isEqualTo(UInt64.valueOf(33 * ETH));
    assertThat(state.getPreviousEpochParticipation()).hasSize(2);
    assertThat(state.getCurrentEpochParticipation()).hasSize(2);
    assertThat(state.getInactivityScores()).hasSize(2);
    assertThat(accessors.getValidatorIndex(state, key(1))).contains(1);
  }

  @Test
  void addBuilderToRegistryAppendsOrReusesAnExitedIndex() {
    final BeaconStatePq withBuilder =
        schema
            .createEmpty()
            .updatedPq(
                mutable ->
                    mutators.addBuilderToRegistry(
                        mutable, key(5), 0, ADDRESS, UInt64.valueOf(10 * ETH), UInt64.valueOf(9)));
    final Builder builder = withBuilder.getBuilders().get(0);
    assertThat(builder).isInstanceOf(BuilderPq.class);
    assertThat(builder.getXmssPublicKey()).isEqualTo(key(5));
    assertThat(builder.getDepositEpoch()).isEqualTo(UInt64.ONE);
    assertThat(builder.getWithdrawableEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(accessors.getBuilderIndex(withBuilder, key(5))).contains(0);

    // A withdrawn builder's index is reused
    final BeaconStatePq reused =
        withBuilder.updatedPq(
            mutable -> {
              mutable
                  .getBuilders()
                  .set(
                      0,
                      builder
                          .copyWithNewBalance(UInt64.ZERO)
                          .copyWithNewWithdrawableEpoch(UInt64.ZERO));
              mutators.addBuilderToRegistry(
                  mutable, key(6), 0, ADDRESS, UInt64.valueOf(10 * ETH), UInt64.ZERO);
            });
    assertThat(reused.getBuilders()).hasSize(1);
    assertThat(accessors.getBuilderIndex(reused, key(6))).contains(0);
    assertThat(accessors.getBuilderIndex(reused, key(5))).isEmpty();
  }

  @Test
  void blsKeyedAdditionsAreRefused() {
    final BeaconStatePq state = schema.createEmpty();
    assertThatThrownBy(
            () ->
                state.updatedPq(
                    mutable ->
                        mutators.addValidatorToRegistry(
                            mutable, BLSPublicKey.empty(), Bytes32.ZERO, UInt64.ONE)))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                miscHelpers.getValidatorFromDeposit(BLSPublicKey.empty(), Bytes32.ZERO, UInt64.ONE))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private BeaconStatePq stateWithValidator(final UInt64 effectiveBalance, final UInt64 balance) {
    return schema
        .createEmpty()
        .updatedPq(
            mutable -> {
              mutable
                  .getValidators()
                  .append(
                      new ValidatorPq(
                          0,
                          key(0),
                          VRF_ROOT,
                          Eth1Address.ZERO,
                          UInt64.valueOf(32_000_000_000L),
                          effectiveBalance,
                          false,
                          UInt64.ZERO,
                          UInt64.ZERO,
                          FAR_FUTURE_EPOCH,
                          FAR_FUTURE_EPOCH));
              mutable.getBalances().appendElement(balance);
              mutable.getPreviousEpochParticipation().append(SszByte.ZERO);
              mutable.getCurrentEpochParticipation().append(SszByte.ZERO);
              mutable.getInactivityScores().append(SszUInt64.ZERO);
            });
  }

  private static XmssPublicKey key(final int index) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40));
  }
}
