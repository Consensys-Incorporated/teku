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

import static com.google.common.base.Preconditions.checkArgument;

import java.util.Arrays;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;

/** The root seed of an ERC-8517 tree, from which every validator's seeds derive. */
public final class Erc8517Seed {

  private final Bytes seed;

  private Erc8517Seed(final Bytes seed) {
    checkArgument(
        seed.size() >= Erc8517.MIN_SEED_SIZE && seed.size() <= Erc8517.MAX_SEED_SIZE,
        "ERC-8517 seed must be %s to %s bytes, but is %s",
        Erc8517.MIN_SEED_SIZE,
        Erc8517.MAX_SEED_SIZE,
        seed.size());
    // Bytes.copy() can share the backing array of wrapped bytes, toArray() never does
    this.seed = Bytes.wrap(seed.toArray());
  }

  public static Erc8517Seed fromSeed(final Bytes seed) {
    return new Erc8517Seed(seed);
  }

  /**
   * The BIP-39 seed of {@code mnemonic} with an empty passphrase. Runs of whitespace between words,
   * and around them, count as a single space, so a mnemonic read from a file with a trailing
   * newline gives the same seed.
   *
   * @throws IllegalArgumentException if the mnemonic has no words
   */
  public static Erc8517Seed fromMnemonic(final String mnemonic) {
    final String words =
        Arrays.stream(mnemonic.trim().split("\\s+"))
            .filter(word -> !word.isEmpty())
            .collect(Collectors.joining(" "));
    checkArgument(!words.isEmpty(), "The mnemonic has no words");
    return new Erc8517Seed(Erc8517.mnemonicToSeed(words, ""));
  }

  /**
   * The first seeds of the validator at {@code account} on the network with {@code chainId}: the
   * seeds expanded from its account seed at {@code m/5326/3600/<chainId>/0/<account>/0}.
   */
  public PqValidatorSeeds validatorSeeds(final long chainId, final long account) {
    final Bytes32 accountSeed =
        Erc8517.deriveAccountSeed(
            seed, chainId, Erc8517.ROLE_VALIDATOR, account, Erc8517.INITIAL_GENERATION);
    return Erc8517.validatorSeeds(accountSeed);
  }

  @Override
  public String toString() {
    return "Erc8517Seed{redacted}";
  }
}
