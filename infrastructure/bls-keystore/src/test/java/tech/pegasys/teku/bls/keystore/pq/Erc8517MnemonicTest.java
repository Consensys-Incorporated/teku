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
  // The default ethereum-package mnemonic and chain ID, with the pq-devnet-2 spec's check values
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
                    "0xb4d657dc50d99079133fae51fcc31fad26ec6b0c015fa5935996a3cebe3f92ce"),
                Bytes32.fromHexString(
                    "0x8f08bcd86f555c7254b14cb2f9b35afaea02a09eb79e7c60b59d11ec9f5ca9fa")));
    assertThat(mnemonic.validatorSeeds(1).xmssSeed())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xb6903608efa51df64db66792d6000d31fc2d5b95e1f7ed53a8dc203bc1838cb1"));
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
