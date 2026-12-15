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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.keystore.pq.Erc8517Mnemonic;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.validator.api.InteropConfig;
import tech.pegasys.teku.validator.client.loader.ValidatorSource.ValidatorProvider;

class MockStartValidatorSourceTest {

  // the default ethereum-package mnemonic
  private static final String MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final int START_INDEX = 3;
  private static final int COUNT = 2;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final List<BLSKeyPair> keyPairs =
      new MockStartValidatorKeyPairFactory().generateKeyPairs(START_INDEX, START_INDEX + COUNT);

  @Test
  void derivesPqSeedsFromEachInteropBlsKeyByDefault() {
    final List<? extends ValidatorProvider> providers =
        source(interopConfig().build()).getAvailableValidators();

    assertThat(providers).hasSize(COUNT);
    for (int position = 0; position < COUNT; position++) {
      final ValidatorProvider provider = providers.get(position);
      assertThat(provider.getPublicKey()).isEqualTo(keyPairs.get(position).getPublicKey());
      assertThat(provider.getPqSeeds())
          .contains(
              PqValidatorSeeds.deriveFromBlsSecretKey(
                  keyPairs.get(position).getSecretKey().toBytes()));
    }
  }

  @Test
  void takesPqSeedsFromTheMnemonicAccountOfEachValidatorIndex(@TempDir final Path tempDir)
      throws IOException {
    final Path mnemonicFile = tempDir.resolve("mnemonic.txt");
    Files.writeString(mnemonicFile, MNEMONIC + "\n", UTF_8);
    final Erc8517Mnemonic mnemonic =
        Erc8517Mnemonic.of(MNEMONIC, spec.getGenesisSpecConfig().getDepositChainId());

    final List<? extends ValidatorProvider> providers =
        source(interopConfig().interopPqMnemonicFile(mnemonicFile).build())
            .getAvailableValidators();

    assertThat(providers).hasSize(COUNT);
    for (int position = 0; position < COUNT; position++) {
      final ValidatorProvider provider = providers.get(position);
      // the BLS key stays the interop key, which names the validator's slashing protection
      assertThat(provider.getPublicKey()).isEqualTo(keyPairs.get(position).getPublicKey());
      assertThat(provider.getPqSeeds()).contains(mnemonic.validatorSeeds(START_INDEX + position));
    }
  }

  private InteropConfig.InteropConfigBuilder interopConfig() {
    return InteropConfig.builder()
        .specProvider(spec)
        .interopEnabled(true)
        .interopOwnedValidatorStartIndex(START_INDEX)
        .interopOwnedValidatorCount(COUNT);
  }

  private MockStartValidatorSource source(final InteropConfig interopConfig) {
    return new MockStartValidatorSource.Builder(spec, interopConfig, new StubAsyncRunner()).build();
  }
}
