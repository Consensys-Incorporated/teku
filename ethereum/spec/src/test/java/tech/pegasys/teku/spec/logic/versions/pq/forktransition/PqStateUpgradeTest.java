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
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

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
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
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
  void pendingDepositsNameTheXmssKeyOfTheirValidator() {
    final Bytes48 newLegacyKey =
        new MockStartValidatorKeyPairFactory()
            .generateKeyPairs(VALIDATOR_COUNT, VALIDATOR_COUNT + 1)
            .getFirst()
            .getPublicKey()
            .toBytesCompressed();
    final Bytes48 xmssKey =
        Bytes48.wrap(Bytes.concatenate(XMSS_DEPOSIT_PREFIX, xmssPubkey(15).toBytes()));
    final BeaconStatePq post =
        upgrade(
            state -> {
              for (int index = 0; index < VALIDATOR_COUNT; index++) {
                register(state, index, index, 0, UInt64.ZERO);
              }
              state
                  .getPendingDeposits()
                  .appendAll(
                      List.of(
                          pendingDeposit(KEYS.get(2).getPublicKey().toBytesCompressed()),
                          pendingDeposit(newLegacyKey),
                          pendingDeposit(xmssKey)));
            });

    assertThat(post.getPendingDeposits().stream().map(PendingDeposit::getPublicKeyBytes))
        .containsExactly(
            Bytes48.wrap(Bytes.concatenate(XMSS_DEPOSIT_PREFIX, xmssPubkey(2).toBytes())),
            newLegacyKey);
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

  private PendingDeposit pendingDeposit(final Bytes48 pubkey) {
    return hezeSchemas
        .getPendingDepositSchema()
        .create(
            new SszPublicKey(pubkey),
            SszBytes32.of(compoundingCredentials(0)),
            SszUInt64.of(ETH),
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
