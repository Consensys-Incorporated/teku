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
 * Known answers from create_genesis_state of consensus-specs {@code pq-orbit} 9954c20c, its test
 * XMSS keys generated with leanVM 0.25: minimal Izar, 64 validators of MIN_ACTIVATION_BALANCE and 8
 * builders. That commit's PQ is a feature fork after Izar, so its genesis fork is (Izar, PQ); the
 * root here is the spec's with Teku's (Heze, Izar).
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
                "0xa2dcd94631f31987ce247e9ec6eb6f01835bf8f4a03d1e43e54122fd81464ec6"));
  }

  @Test
  void hasTheSpecsKeysAndAddresses() {
    assertThat(genesis.getGenesisValidatorsRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x81d38bd8f828ce84805551116a358d6c563ffaf962a04056aca079fc11802054"));
    final ValidatorPq first = (ValidatorPq) genesis.getValidators().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x2911692487572306935c0b40dfd959bfe2fa906c097c0cc96c9fe9d510b3dd47689da578d281341a"));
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
                "0xc6da0d886771642c9d33671ce9d2715819ca8437e60a5ba8820128f013ec83df5d205046356a1ba6"));
  }

  @Test
  void hasTheSpecsBuilders() {
    assertThat(genesis.getBuilders()).hasSize(8);
    final Builder first = genesis.getBuilders().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x3a490535ace3913a7331b160e53f83750bb7f8dc4259ea210bfe4221e44b9fb2d6c464d1466115e9"));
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
                "0x0c5962aa4a19ee4387f289d1c8f733ac5bdf7265a0e726b793d4be136f70519a"));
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
