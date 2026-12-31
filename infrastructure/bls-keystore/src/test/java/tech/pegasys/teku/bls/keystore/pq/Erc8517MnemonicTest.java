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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Erc8517MnemonicTest {
  // The default ethereum-package mnemonic and chain ID, with check values from ERC-8517's
  // reference code
  private static final String DEVNET_MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final long DEVNET_CHAIN_ID = 3151908;

  @Test
  void derivesEachAccountsSeeds() {
    final Erc8517Mnemonic mnemonic = Erc8517Mnemonic.of(DEVNET_MNEMONIC, DEVNET_CHAIN_ID);

    assertThat(mnemonic.validatorSeeds(0))
        .isEqualTo(
            new PqValidatorSeeds(
                Bytes32.fromHexString(
                    "0xf4bba5841818d70d819165f08be97dca2b8c04d0521ae32f99e2dae850fe395e"),
                Bytes32.fromHexString(
                    "0x0e9cfb3775e75f766d2bd88b80e60547a18d20d7d242bb9056243d21936eec5c")));
    assertThat(mnemonic.validatorSeeds(1).xmssSeed())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x709b985b39c3ea2633cb64b3705a85d6dfe67f056d3e46ba7860f52c421dfd9e"));
  }

  @Test
  void readsTheMnemonicFromAFileIgnoringSurroundingWhitespace(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("mnemonic.txt");
    Files.writeString(file, "  " + DEVNET_MNEMONIC + "\n", UTF_8);

    assertThat(Erc8517Mnemonic.fromFile(file, DEVNET_CHAIN_ID).validatorSeeds(1))
        .isEqualTo(Erc8517Mnemonic.of(DEVNET_MNEMONIC, DEVNET_CHAIN_ID).validatorSeeds(1));
  }

  @Test
  void refusesAChainIdOutsideTheErcsRange() {
    assertThatThrownBy(() -> Erc8517Mnemonic.of(DEVNET_MNEMONIC, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("chain ID");
  }
}
