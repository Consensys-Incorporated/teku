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

package tech.pegasys.teku.validator.client.loader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.keystore.pq.Erc8517Seed;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;

class PqKeyLoadingConfigTest {

  private static final String MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final long CHAIN_ID = 3151908;

  @TempDir Path tempDir;

  @Test
  void readMnemonicFile_ignoresTheTrailingNewline() throws IOException {
    final Path file = Files.writeString(tempDir.resolve("mnemonic.txt"), MNEMONIC + "\n");

    assertThat(PqKeyLoadingConfig.readMnemonicFile(file).validatorSecrets(CHAIN_ID, 0))
        .isEqualTo(Erc8517Seed.fromMnemonic(MNEMONIC).validatorSecrets(CHAIN_ID, 0));
  }

  @Test
  void readMnemonicFile_rejectsMissingFile() {
    final Path file = tempDir.resolve("missing.txt");

    assertThatThrownBy(() -> PqKeyLoadingConfig.readMnemonicFile(file))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(file.toString());
  }

  @Test
  void readMnemonicFile_rejectsFileWithNoWords() throws IOException {
    final Path file = Files.writeString(tempDir.resolve("mnemonic.txt"), " \n");

    assertThatThrownBy(() -> PqKeyLoadingConfig.readMnemonicFile(file))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(file.toString())
        .hasMessageContaining("no words");
  }
}
