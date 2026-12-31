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
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.tuweni.bytes.Bytes;

/**
 * The PQ seeds of a network's validators, derived from one BIP-39 mnemonic by ERC-8517: validator
 * {@code i} is account {@code i} of the validator role on the network's chain ID, as orb-devnet-0's
 * key tool (eth2-val-tools) and Prysm's validator client ({@code --pq-mnemonic-file}, {@code
 * --pq-accounts}) derive them. The mnemonic's BIP-39 seed is computed once.
 */
public final class Erc8517Mnemonic {

  private final Bytes seed;
  private final long chainId;

  private Erc8517Mnemonic(final Bytes seed, final long chainId) {
    checkArgument(
        Erc8517.isValidChainId(chainId),
        "ERC-8517 chain ID must be in [1, 2^31), but is %s",
        chainId);
    this.seed = seed;
    this.chainId = chainId;
  }

  /** The mnemonic {@code mnemonic}, with no passphrase, on the network with {@code chainId}. */
  public static Erc8517Mnemonic of(final String mnemonic, final long chainId) {
    return new Erc8517Mnemonic(Erc8517.mnemonicToSeed(mnemonic.strip(), ""), chainId);
  }

  /** The mnemonic held by {@code mnemonicFile}, with no passphrase. */
  public static Erc8517Mnemonic fromFile(final Path mnemonicFile, final long chainId) {
    try {
      return of(Files.readString(mnemonicFile, UTF_8), chainId);
    } catch (final IOException e) {
      throw new UncheckedIOException("Unable to read the PQ mnemonic file " + mnemonicFile, e);
    }
  }

  /**
   * The first seeds of validator {@code account}: account seed {@code m/5326/3600/<chain>/0/<i>/0}.
   */
  public PqValidatorSeeds validatorSeeds(final long account) {
    return Erc8517.validatorSeeds(
        Erc8517.deriveAccountSeed(
            seed, chainId, Erc8517.ROLE_VALIDATOR, account, Erc8517.INITIAL_GENERATION));
  }

  @Override
  public String toString() {
    return "Erc8517Mnemonic{redacted}";
  }
}
