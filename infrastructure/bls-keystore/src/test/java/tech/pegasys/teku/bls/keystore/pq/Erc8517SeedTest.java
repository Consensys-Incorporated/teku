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

package tech.pegasys.teku.bls.keystore.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Erc8517SeedTest {

  // The default ethereum-package mnemonic, with check values from ERC-8517's reference code
  private static final String DEVNET_MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final long DEVNET_CHAIN_ID = 3151908;
  private static final PqValidatorSeeds DEVNET_ACCOUNT_1 =
      new PqValidatorSeeds(
          Bytes32.fromHexString(
              "0x709b985b39c3ea2633cb64b3705a85d6dfe67f056d3e46ba7860f52c421dfd9e"),
          Bytes32.fromHexString(
              "0x51ba069682a45b11a149e8dca3f084d373e12fdd517e06a845071fbf5570ded7"));

  @Test
  void validatorSeeds_matchTheReferenceCode() {
    assertThat(Erc8517Seed.fromMnemonic(DEVNET_MNEMONIC).validatorSeeds(DEVNET_CHAIN_ID, 1))
        .isEqualTo(DEVNET_ACCOUNT_1);
  }

  @Test
  void fromMnemonic_collapsesWhitespaceAroundAndBetweenWords() {
    final String untidy = "\n  " + DEVNET_MNEMONIC.replace(" ", " \t ") + "\r\n";

    assertThat(Erc8517Seed.fromMnemonic(untidy).validatorSeeds(DEVNET_CHAIN_ID, 1))
        .isEqualTo(DEVNET_ACCOUNT_1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "\n\t\n"})
  void fromMnemonic_rejectsMnemonicWithNoWords(final String mnemonic) {
    assertThatThrownBy(() -> Erc8517Seed.fromMnemonic(mnemonic))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no words");
  }

  @Test
  void fromSeed_derivesLikeTheMnemonicsSeed() {
    final Bytes seed = Erc8517.mnemonicToSeed(DEVNET_MNEMONIC, "");

    assertThat(Erc8517Seed.fromSeed(seed).validatorSeeds(DEVNET_CHAIN_ID, 1))
        .isEqualTo(DEVNET_ACCOUNT_1);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 15, 65})
  void fromSeed_rejectsSeedOfWrongSize(final int size) {
    assertThatThrownBy(() -> Erc8517Seed.fromSeed(Bytes.wrap(new byte[size])))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("16 to 64 bytes");
  }

  @Test
  void fromSeed_copiesTheSeed() {
    final byte[] bytes = new byte[32];
    final Erc8517Seed seed = Erc8517Seed.fromSeed(Bytes.wrap(bytes));
    final PqValidatorSeeds before = seed.validatorSeeds(DEVNET_CHAIN_ID, 0);

    bytes[0] = 1;

    assertThat(seed.validatorSeeds(DEVNET_CHAIN_ID, 0)).isEqualTo(before);
  }

  @Test
  void toString_doesNotRevealTheSeeds() {
    final Erc8517Seed seed = Erc8517Seed.fromMnemonic(DEVNET_MNEMONIC);
    assertThat(seed.toString()).isEqualTo("Erc8517Seed{redacted}");
    assertThat(seed.validatorSeeds(DEVNET_CHAIN_ID, 1).toString())
        .isEqualTo("PqValidatorSeeds{redacted}");
    assertThat(Erc8517.masterNode(Erc8517.mnemonicToSeed(DEVNET_MNEMONIC, "")).toString())
        .isEqualTo("Node{redacted}");
  }
}
