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
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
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

  @Test
  void excessBalanceIsQueuedUnderThePrefixedKeyWithAZeroSignature() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(40 * ETH));
    final BeaconStatePq updated =
        state.updatedPq(mutable -> mutators.queueExcessActiveBalance(mutable, 0));

    assertThat(updated.getBalances().getElement(0)).isEqualTo(UInt64.valueOf(32 * ETH));
    assertThat(updated.getPendingDeposits()).hasSize(1);
    final PendingDeposit deposit = updated.getPendingDeposits().get(0);
    assertThat(deposit.getPublicKeyBytes())
        .isEqualTo(Bytes.concatenate(Bytes.wrap(new byte[8]), key(0).toBytes()));
    assertThat(deposit.getSignatureBytes()).isEqualTo(Bytes.wrap(new byte[96]));
    assertThat(deposit.getAmount()).isEqualTo(UInt64.valueOf(8 * ETH));
    assertThat(deposit.getSlot()).isEqualTo(UInt64.ZERO);
    assertThat(deposit.getWithdrawalCredentials()).isEqualTo(credentials(0));
    // The queued deposit is for the same validator
    assertThat(MiscHelpersPq.computeDepositPubkey(deposit.getPublicKeyBytes())).isEqualTo(key(0));
  }

  @Test
  void noExcessQueuesNothing() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(32 * ETH));
    final BeaconStatePq updated =
        state.updatedPq(mutable -> mutators.queueExcessActiveBalance(mutable, 0));
    assertThat(updated.getPendingDeposits()).isEmpty();
    assertThat(updated.getBalances().getElement(0)).isEqualTo(UInt64.valueOf(32 * ETH));
  }

  // The spec's test_deposit_chooses_cap
  @Test
  void aNewValidatorIsCappedAtElectrasMaximum() {
    // Bytes 1 and 2 of the credentials no longer raise the cap
    final ValidatorPq capped =
        miscHelpers.getValidatorFromDeposit(
            key(0),
            VRF_ROOT,
            PredicatesPqTest.credentials((byte) 0x02, 4096),
            UInt64.valueOf(5000 * ETH));
    assertThat(capped.getEffectiveBalance()).isEqualTo(UInt64.valueOf(2048 * ETH));
    final ValidatorPq defaultCap =
        miscHelpers.getValidatorFromDeposit(
            key(0),
            VRF_ROOT,
            PredicatesPqTest.credentials((byte) 0x02, 0),
            UInt64.valueOf(5000 * ETH));
    assertThat(defaultCap.getEffectiveBalance()).isEqualTo(UInt64.valueOf(2048 * ETH));
    assertThat(defaultCap.getVrfRoot()).isEqualTo(VRF_ROOT);
    assertThat(defaultCap.getActivationEligibilityEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void addValidatorToRegistryExtendsEveryPerValidatorList() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(32 * ETH))
            .updatedPq(
                mutable ->
                    mutators.addValidatorToRegistry(
                        mutable, key(1), VRF_ROOT, credentials(1), UInt64.valueOf(33 * ETH)));

    assertThat(state.getValidators()).hasSize(2);
    final Validator added = state.getValidators().get(1);
    assertThat(added.getXmssPublicKey()).isEqualTo(key(1));
    assertThat(added.getVrfRoot()).isEqualTo(VRF_ROOT);
    // Compounding credentials: the whole 33 ETH counts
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
  void preregistrationsAreRemovedByKey() {
    final BeaconStatePq state =
        schema
            .createEmpty()
            .updatedPq(
                mutable -> {
                  mutable.getValidatorPreregistrations().append(validatorPreregistration(1));
                  mutable.getValidatorPreregistrations().append(validatorPreregistration(2));
                  mutable.getBuilderPreregistrations().append(builderPreregistration(3));
                });
    final BeaconStatePq updated =
        state.updatedPq(
            mutable -> {
              mutators.removeValidatorPreregistration(mutable, key(1));
              mutators.removeBuilderPreregistration(mutable, key(3));
              mutators.removeValidatorPreregistration(mutable, key(9));
            });
    assertThat(updated.getValidatorPreregistrations()).containsExactly(validatorPreregistration(2));
    assertThat(updated.getBuilderPreregistrations()).isEmpty();
    assertThat(accessors.getValidatorPreregistration(updated, key(2))).isPresent();
    assertThat(accessors.getValidatorPreregistration(updated, key(1))).isEmpty();
  }

  @Test
  void exitsLeavePreregistrationsAlone() {
    final BeaconStatePq state =
        stateWithValidator(UInt64.valueOf(32 * ETH), UInt64.valueOf(32 * ETH))
            .updatedPq(
                mutable ->
                    mutable.getValidatorPreregistrations().append(validatorPreregistration(0)));
    final BeaconStatePq exited =
        state.updatedPq(
            mutable ->
                mutators.initiateValidatorExit(
                    mutable, 0, mutators.createValidatorExitContextSupplier(mutable)));
    assertThat(exited.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(exited.getValidatorPreregistrations()).containsExactly(validatorPreregistration(0));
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
                          key(0),
                          VRF_ROOT,
                          credentials(0),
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

  private static ValidatorPreregistration validatorPreregistration(final int index) {
    return new ValidatorPreregistration(
        key(index), credentials(index), VRF_ROOT, UInt64.valueOf(9));
  }

  private static BuilderPreregistration builderPreregistration(final int index) {
    return new BuilderPreregistration(key(index), credentials(index), UInt64.valueOf(9));
  }

  private static Bytes32 credentials(final int index) {
    return PredicatesPqTest.credentials((byte) 0x02, index);
  }

  private static XmssPublicKey key(final int index) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40));
  }
}
