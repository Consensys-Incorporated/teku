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

package tech.pegasys.teku.spec.genesis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Known answers from create_genesis_state of consensus-specs v1.7.3 with its test XMSS keys ({@link
 * PqTestKeys}): minimal Izar, 64 validators of MIN_ACTIVATION_BALANCE and 8 builders.
 */
class GenesisStateBuilderPqTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final List<Integer> GENESIS_CORE =
      List.of(
          7, 12, 55, 56, 10, 50, 1, 40, 4, 11, 46, 15, 13, 23, 52, 39, 58, 5, 21, 16, 32, 30, 22,
          63, 34, 19, 28, 2, 44, 29, 3, 14, 60, 48, 24, 27, 53, 38, 26, 59, 42, 36, 25, 54, 49, 51,
          0, 37, 61, 9, 41, 43, 33, 35, 6, 57, 17, 8, 31, 20, 18, 62, 47, 45);
  private static BeaconStatePq genesis;

  @BeforeAll
  static void createGenesis() {
    genesis = BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, 64));
  }

  @Test
  void equalsTheSpecsTestGenesis() {
    assertThat(genesis.hashTreeRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x2ac1279561c663f07fc853c8638919902e637e11673d7558cc76008c0a18fe76"));
  }

  @Test
  void hasTheSpecsKeysAndAddresses() {
    assertThat(genesis.getGenesisValidatorsRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xc4245cc49aa6121f7131bbdc1623d24f85017ed506ceac65e8bfea224648daa1"));
    final ValidatorPq first = (ValidatorPq) genesis.getValidators().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0xa025ca32d70f9c2b88123139248bf8214b3b59b8142bf2a05dd1c3ed530ced00017404969bc43a96"));
    assertThat(first.getVrfRoot())
        .isEqualTo(
            Bytes.fromHexString(
                "0xfb907438becbba1d3e85940c8916641ed1ad8ffe46ff851330f512498601db0137e52961a14f5e7d"));
    assertThat(first.getExecutionAddress())
        .isEqualTo(Eth1Address.fromHexString("0xe6f33726afcf6da826d384247bb332920f457889"));
    assertThat(first.getMaxEffectiveBalance()).isEqualTo(UInt64.valueOf(32_000_000_000L));
    assertThat(((ValidatorPq) genesis.getValidators().get(63)).getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0xfa08431be2892e16c039cf9e6dc938deef39a1f66468297ebaf74921244231f754304e280efabc46"));
  }

  @Test
  void hasTheSpecsBuilders() {
    assertThat(genesis.getBuilders()).hasSize(8);
    final Builder first = genesis.getBuilders().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x0d871f8e2b6446b20512bced30da62285e0e9cb8fc88838c9da1f51380aa651550348afc61c34add"));
    assertThat(first.getExecutionAddress())
        .isEqualTo(Eth1Address.fromHexString("0xf3eb3ce92a74da7a0e7795a764d56c0bc3a65e9a"));
    assertThat(first.getBalance()).isEqualTo(UInt64.valueOf(2_000_000_000L));
  }

  @Test
  void startsFromAnEmptyGenesisBlockOnTheExecutionGenesis() {
    assertThat(genesis.getLatestBlockHash()).isEqualTo(PqTestGenesis.EXECUTION_BLOCK_HASH);
    assertThat(genesis.getLatestExecutionPayloadBid().getParentBlockHash())
        .isEqualTo(PqTestGenesis.EXECUTION_BLOCK_HASH);
    assertThat(genesis.getLatestExecutionPayloadBid().getBlockHash()).isEqualTo(Bytes32.ZERO);
    assertThat(genesis.getLatestBlockHeader().getBodyRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x4300be756c88a7506d939237ca264f685a8d50d406ffe17db3e18a4f0dcdd9c7"));
    assertThat(genesis.getRandaoMixes().getElement(0)).isEqualTo(PqTestGenesis.RANDAO_MIX);
  }

  @Test
  void putsEveryValidatorInTheCoreOfTheFirstTwoEpochsInRankOrder() {
    final int attestingSetEpochs = genesis.getAttestingSets().size();
    for (int epoch = 0; epoch < 2; epoch++) {
      final AttestingSet attestingSet = genesis.getAttestingSets().get(epoch % attestingSetEpochs);
      assertThat(attestingSet.getEpoch()).isEqualTo(UInt64.valueOf(epoch));
      assertThat(attestingSet.getCore().asListUnboxed())
          .containsExactlyElementsOf(GENESIS_CORE.stream().map(UInt64::valueOf).toList());
      assertThat(attestingSet.getOrbit()).isEmpty();
    }
    assertThat(genesis.getProposerLookahead().asListUnboxed())
        .containsExactlyElementsOf(
            List.of(51, 11, 37, 2, 12, 3, 48, 51, 27, 60, 42, 8, 32, 57, 28, 40).stream()
                .map(UInt64::valueOf)
                .toList());
  }

  @Test
  void leavesValidatorsBelowTheActivationBalanceOutOfTheCore() {
    final UInt64 minActivationBalance =
        SpecConfigPq.required(SPEC.getGenesisSpecConfig()).getMinActivationBalance();
    final List<UInt64> balances = new ArrayList<>(Collections.nCopies(64, minActivationBalance));
    balances.set(
        3, minActivationBalance.minus(SPEC.getGenesisSpecConfig().getEffectiveBalanceIncrement()));
    final BeaconStatePq state =
        BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, balances, 0));

    assertThat(state.getValidators().get(3).getActivationEpoch()).isNotEqualTo(UInt64.ZERO);
    assertThat(state.getAttestingSets().get(0).getCore().asListUnboxed())
        .doesNotContain(UInt64.valueOf(3))
        .hasSize(63);
  }

  @Test
  void signsWithTheGenesisKeys() {
    final Bytes message = Bytes.repeat((byte) 0x42, 40);
    assertThat(
            Xmss.verify(
                ((ValidatorPq) genesis.getValidators().get(1)).getXmssPublicKey(),
                message,
                PqTestKeys.sign(1, message)))
        .isTrue();
  }

  @Test
  void refusesASpecThatStartsBeforePq() {
    assertThatThrownBy(() -> new GenesisStateBuilderPq(TestSpecFactory.createMinimalGloas()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("PQ at genesis");
  }
}
