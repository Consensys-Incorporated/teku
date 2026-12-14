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
import java.util.stream.LongStream;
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
 * Known answers from create_genesis_state of consensus-specs {@code pq-orbit} 60cdd0746: minimal
 * PQ, 64 validators of MIN_ACTIVATION_BALANCE and 8 builders.
 */
class GenesisStateBuilderPqTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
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
                "0xf15882db9ca2d1a132d9d3bf79ce7ac2a5f1dd5f9a12951183061810da4d3d05"));
  }

  @Test
  void hasTheSpecsKeysAndCredentials() {
    assertThat(genesis.getGenesisValidatorsRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xb25678f4ae14176703d741f256bed6de9da849fc7cd7b0c8a0bc20002916c972"));
    final ValidatorPq first = (ValidatorPq) genesis.getValidators().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x7f8abc18ba616720b335e230cdc0f6c5610c5a4e7035c8023432693c29383b153524f149"));
    assertThat(first.getVrfRoot())
        .isEqualTo(
            Bytes.fromHexString(
                "0x778a157ca5c534f1efd5d0d0b2fe532df67e2f4de3adc7492ae7bce89b3cf3db35c7fb11"));
    assertThat(first.getWithdrawalCredentials())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x00bba1b6980555a68535b416e6f33726afcf6da826d384247bb332920f457889"));
    assertThat(((ValidatorPq) genesis.getValidators().get(63)).getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x4e69dde9a5d4f61e5021cbae881c55d44d8564f49d3b2d2e85e5d13433a145a666d878a3"));
  }

  @Test
  void hasTheSpecsBuilders() {
    assertThat(genesis.getBuilders()).hasSize(8);
    final Builder first = genesis.getBuilders().get(0);
    assertThat(first.getXmssPublicKey())
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x37cb035a70599121e3541eb54983ac6c80850e633ba3a2cb2415c9be1017d269ca099de1"));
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
                "0xe6c8f79d4745904ca82fdfcd77a339c1ff96bf78579832a9d7309247ec9bf5ee"));
    assertThat(genesis.getRandaoMixes().getElement(0)).isEqualTo(PqTestGenesis.RANDAO_MIX);
  }

  @Test
  void putsEveryValidatorInTheCoreOfTheFirstTwoEpochs() {
    final int attestingSetEpochs = genesis.getAttestingSets().size();
    for (int epoch = 0; epoch < 2; epoch++) {
      final AttestingSet attestingSet = genesis.getAttestingSets().get(epoch % attestingSetEpochs);
      assertThat(attestingSet.getEpoch()).isEqualTo(UInt64.valueOf(epoch));
      assertThat(attestingSet.getCore().asListUnboxed())
          .containsExactlyElementsOf(LongStream.range(0, 64).mapToObj(UInt64::valueOf).toList());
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
    final Bytes message = Bytes.repeat((byte) 0x42, 36);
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
