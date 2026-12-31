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
import static tech.pegasys.teku.bls.keystore.pq.Erc8517.ROLE_BUILDER;
import static tech.pegasys.teku.bls.keystore.pq.Erc8517.ROLE_VALIDATOR;

import java.nio.charset.StandardCharsets;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.keystore.pq.Erc8517.AccountPath;

class Erc8517Test {

  private static final String ABANDON_MNEMONIC =
      "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon"
          + " about";
  private static final Bytes TREZOR_SEED = Erc8517.mnemonicToSeed(ABANDON_MNEMONIC, "TREZOR");

  // The default ethereum-package mnemonic, with check values from ERC-8517's reference code
  private static final String DEVNET_MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final long DEVNET_CHAIN_ID = 3151908;

  @Test
  void mnemonicToSeed_matchesBip39() {
    // ERC-8517 Test Case 0 (also BIP-39's own vector for this mnemonic and passphrase)
    assertThat(TREZOR_SEED)
        .isEqualTo(
            Bytes.fromHexString(
                "0xc55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1c92f2cf141630c7a3c4ab7c81b2f001698e7463b04"));
  }

  @Test
  void mnemonicToSeed_normalizesToNfkd() {
    // "é" composed (U+00E9) and decomposed (e + U+0301) give the same seed. The letter stands
    // alone: codespell flags the letters before an escape as a word.
    final String composed = "\u00e9";
    final String decomposed = "e\u0301";
    assertThat(composed).isNotEqualTo(decomposed);
    assertThat(Erc8517.mnemonicToSeed(composed, composed))
        .isEqualTo(Erc8517.mnemonicToSeed(decomposed, decomposed));
  }

  @Test
  void masterNode_matchesTestCases() {
    // ERC-8517 Test Case 0
    final Erc8517.Node master = Erc8517.masterNode(TREZOR_SEED);
    assertThat(master.key())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x677bd6e9a2326115c3ab6bba3b781135e055220703b4049b3a68f3b44e3bc6ce"));
    assertThat(master.chainCode())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x608452b43eb5cffb4c40cad053235bd7daae1dcab03c53ccdfea69a7e92982ce"));

    // ERC-8517 Test Case 4
    final Erc8517.Node master4 =
        Erc8517.masterNode(
            Bytes.fromHexString(
                "0x3141592653589793238462643383279502884197169399375105820974944592"));
    assertThat(master4.key())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x4c6871abf495324e1cc4cf7822d24dcfca7e268cd86fb81c79447a3bfe33d433"));
    assertThat(master4.chainCode())
        .isEqualTo(
            Bytes32.fromHexString(
                "0x3f1a9d39e9ecb890cc8f41786055e60eef457d02d00c3f330379057556eb5965"));
  }

  // ERC-8517 Test Cases 0, 1, 3 and 5, from the mnemonic with passphrase "TREZOR"
  @ParameterizedTest(name = "chain {0}, account {1}, generation {2}")
  @CsvSource({
    "1, 0, 0, 0xee1d40066f53bd0d20a88ab57c1280de92664310e9d761cbbdaeca74a4f423ee,"
        + " 0xba3b36677abd2e43ea745ce0e5edb213f30ed7d9e57d12af13108bfca66f4143,"
        + " 0xe1519a65ee50baa9d450c011348cc35676a172de941b5f38b627e104001ede12",
    "1, 1, 0, 0x608358cb660b25413ae950b20d1b48a247e48b4639cb367d9d7e0864949217ac,"
        + " 0xc8d90e161986b65ba4006bde8028cdb6d6e4a48fa7d5deaea918a41024d93da4,"
        + " 0x0456e2076e24bd7881540204d23594b8531e75fdbcd63e03013b56b90efc3149",
    "560048, 0, 0, 0x18a45e80de0890e3fd960d7c292d99d1f1e47c2f718ca3519a3882765a58374e,"
        + " 0x77b9c9d51131b2838a1925b1a96b13a8d4365ab2d7422d2ce09cad8b0164101a,"
        + " 0x895afc24e4eb57281c848149244f667446b10ad73f327e0eb5e60471563b4fed",
    "1, 0, 1, 0x43068227ffb4a0eccf2aa741137bcfce1def34d269be0061751daabdf7e4572e,"
        + " 0x8d256532b45f1ce581becdb15f4f91c2044bc79d2414d8a0326bdc337c4c51cc,"
        + " 0xb233521492f5a56d01591f0b6ed089747049dd5eee459c581a55858051ee273d"
  })
  void deriveSeeds_matchValidatorTestCases(
      final long chainId,
      final long account,
      final long generation,
      final String accountSeed,
      final String xmssSeed,
      final String vrfSeed) {
    final Bytes32 derived =
        Erc8517.deriveAccountSeed(TREZOR_SEED, chainId, ROLE_VALIDATOR, account, generation);
    assertThat(derived).isEqualTo(Bytes32.fromHexString(accountSeed));
    assertThat(Erc8517.deriveXmssSeed(derived)).isEqualTo(Bytes32.fromHexString(xmssSeed));
    assertThat(Erc8517.deriveVrfSeed(derived)).isEqualTo(Bytes32.fromHexString(vrfSeed));
  }

  @Test
  void deriveSeeds_matchBuilderTestCase() {
    // ERC-8517 Test Case 2: a builder has only a leanXMSS seed
    final Bytes32 accountSeed = Erc8517.deriveAccountSeed(TREZOR_SEED, 1, ROLE_BUILDER, 0, 0);
    assertThat(accountSeed)
        .isEqualTo(
            Bytes32.fromHexString(
                "0x470b58a1f4c83393bb23a1624580572e97498ee71db90638020242ba5e32dfb8"));
    assertThat(Erc8517.deriveXmssSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0x52789e0af71ff8a311bb238c676102c07041405c3459462593751183b1914791"));
  }

  @Test
  void deriveSeeds_matchLargestChainIdAccountAndGenerationTestCase() {
    // ERC-8517 Test Case 4: a raw 32-byte seed, chain ID, account and generation 2^31 - 1
    final Bytes seed =
        Bytes.fromHexString("0x3141592653589793238462643383279502884197169399375105820974944592");
    final Bytes32 accountSeed =
        Erc8517.deriveAccountSeed(seed, 2147483647L, ROLE_VALIDATOR, 2147483647L, 2147483647L);
    assertThat(accountSeed)
        .isEqualTo(
            Bytes32.fromHexString(
                "0xee80d82949019113c4bac1dc6179d02ab0dcf2c2a57cf22a7e34af531d97097e"));
    assertThat(Erc8517.deriveXmssSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0xa25e5720b4f13345f1dff03ef8ecb7498fe88160f0789260a253b24464345d24"));
    assertThat(Erc8517.deriveVrfSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0x835f93ded2fcbf3503f479e018dcaa9a0746e637696a2c2b9530131665701239"));
  }

  // Check values from ERC-8517's reference code: the default ethereum-package mnemonic, empty
  // passphrase, chain ID 3151908, validator role, generation 0
  @ParameterizedTest(name = "account {0}")
  @CsvSource({
    "0, 0x08ff642e4873042f298490810603a8818db998a1fd82c0a8caa0686251c638d5,"
        + " 0xf4bba5841818d70d819165f08be97dca2b8c04d0521ae32f99e2dae850fe395e,"
        + " 0x0e9cfb3775e75f766d2bd88b80e60547a18d20d7d242bb9056243d21936eec5c",
    "1, 0xb4bac393b3e092e32f58782aee23825531d5eb32c0772522c9831388845e966e,"
        + " 0x709b985b39c3ea2633cb64b3705a85d6dfe67f056d3e46ba7860f52c421dfd9e,"
        + " 0x51ba069682a45b11a149e8dca3f084d373e12fdd517e06a845071fbf5570ded7"
  })
  void deriveSeeds_matchTheReferenceCode(
      final long account, final String accountSeed, final String xmssSeed, final String vrfSeed) {
    final Bytes32 derived =
        Erc8517.deriveAccountSeed(
            Erc8517.mnemonicToSeed(DEVNET_MNEMONIC, ""),
            DEVNET_CHAIN_ID,
            ROLE_VALIDATOR,
            account,
            0);
    assertThat(derived).isEqualTo(Bytes32.fromHexString(accountSeed));
    final PqValidatorSeeds seeds = Erc8517.validatorSeeds(derived);
    assertThat(seeds.xmssSeed()).isEqualTo(Bytes32.fromHexString(xmssSeed));
    assertThat(seeds.vrfSeed()).isEqualTo(Bytes32.fromHexString(vrfSeed));
  }

  @Test
  void hkdfExpand_matchesRfc5869TestCase1() {
    // RFC 5869 A.1, the expand step from its PRK
    final Bytes prk =
        Bytes.fromHexString("0x077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5");
    final Bytes info = Bytes.fromHexString("0xf0f1f2f3f4f5f6f7f8f9");
    assertThat(Erc8517.hkdfExpand(prk, info, 42))
        .isEqualTo(
            Bytes.fromHexString(
                "0x3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"));
  }

  @ParameterizedTest(name = "{0} bytes")
  @ValueSource(ints = {0, 15, 65, 128})
  void masterNode_refusesSeedOutsideRange(final int size) {
    assertThatThrownBy(() -> Erc8517.masterNode(Bytes.wrap(new byte[size])))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("16 to 64 bytes");
  }

  @ParameterizedTest(name = "{0} bytes")
  @ValueSource(ints = {16, 64})
  void masterNode_acceptsSeedAtRangeBounds(final int size) {
    assertThat(Erc8517.masterNode(Bytes.wrap(new byte[size]))).isNotNull();
  }

  @ParameterizedTest(name = "chain ID {0}")
  @ValueSource(longs = {0, -1, 2147483648L, Long.MAX_VALUE})
  void deriveAccountSeed_refusesChainIdOutsideRange(final long chainId) {
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, chainId, ROLE_VALIDATOR, 0, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("chain ID");
  }

  @ParameterizedTest(name = "role {0}")
  @ValueSource(ints = {-1, 2, 3})
  void deriveAccountSeed_refusesUnsupportedRole(final int role) {
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, 1, role, 0, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("role");
  }

  @ParameterizedTest(name = "generation {0}")
  @ValueSource(longs = {-1, 2147483648L, Long.MAX_VALUE})
  void deriveAccountSeed_refusesGenerationOutsideRange(final long generation) {
    assertThatThrownBy(
            () -> Erc8517.deriveAccountSeed(TREZOR_SEED, 1, ROLE_VALIDATOR, 0, generation))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("child index");
  }

  @ParameterizedTest(name = "account {0}")
  @ValueSource(longs = {-1, 2147483648L, Long.MAX_VALUE})
  void deriveAccountSeed_refusesAccountOutsideRange(final long account) {
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, 1, ROLE_VALIDATOR, account, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("child index");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "m/12381/3600/0/0/0, 0",
    "m/12381/3600/42/0/0, 42",
    "' m/12381/3600/7/0/0 ', 7",
    "m/12381/3600/2147483647/0/0, 2147483647"
  })
  void accountOfSigningKeyPath_readsEip2334Index(final String path, final long account) {
    assertThat(Erc8517.accountOfSigningKeyPath(path)).contains(account);
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(
      strings = {
        "",
        "m/12381/3600/0/0",
        "m/12381/3600/0/0/1",
        "m/12381/3600/0/1/0",
        "m/12381/60/0/0/0",
        "m/12381/3600/2147483648/0/0",
        "m/12381/3600/99999999999/0/0",
        "m/12381/3600/-1/0/0",
        "m/12381/3600/x/0/0"
      })
  void accountOfSigningKeyPath_rejectsOtherPaths(final String path) {
    assertThat(Erc8517.accountOfSigningKeyPath(path)).isEmpty();
  }

  @Test
  void accountOfSigningKeyPath_rejectsNull() {
    assertThat(Erc8517.accountOfSigningKeyPath(null)).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "m/5326/3600/3151908/0/12345/0, 3151908, 0, 12345, 0",
    "m/5326/3600/1/1/7/2, 1, 1, 7, 2",
    "m/5326/3600/2147483647/0/2147483647/2147483647, 2147483647, 0, 2147483647, 2147483647"
  })
  void parseAccountPath_readsEveryPart(
      final String path,
      final long chainId,
      final long role,
      final long account,
      final long generation) {
    assertThat(Erc8517.parseAccountPath(path))
        .contains(new AccountPath(chainId, role, account, generation));
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(
      strings = {
        "",
        "m/5326/3600/3151908/0",
        // An account path of before the generation was added
        "m/5326/3600/3151908/0/0",
        "m/5326/3600/3151908/0/0/0/0",
        " m/5326/3600/3151908/0/0/0",
        "m/12381/3600/0/0/0",
        "m/5326/60/3151908/0/0/0",
        "m/5326/3600/3151908/0/2147483648/0",
        "m/5326/3600/3151908/0/0/2147483648",
        "m/5326/3600/2147483648/0/0/0",
        "m/5326/3600/3151908/0/99999999999/0",
        "m/5326/3600/3151908/0/-1/0",
        "m/5326/3600/3151908/0/x/0"
      })
  void parseAccountPath_rejectsOtherPaths(final String path) {
    assertThat(Erc8517.parseAccountPath(path)).isEmpty();
  }

  @Test
  void constantsMatchTheErc() {
    assertThat(new String(Erc8517.MASTER_KEY_DOMAIN.toArrayUnsafe(), StandardCharsets.US_ASCII))
        .isEqualTo("Ethereum PQ seed");
    assertThat(Erc8517.MASTER_KEY_DOMAIN.size()).isEqualTo(16);
    assertThat(Erc8517.XMSS_SEED_INFO.size()).isEqualTo(12);
    assertThat(Erc8517.VRF_SEED_INFO.size()).isEqualTo(7);
  }
}
