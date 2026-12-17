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

class Erc8517Test {

  private static final String ABANDON_MNEMONIC =
      "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon"
          + " about";
  private static final Bytes TREZOR_SEED = Erc8517.mnemonicToSeed(ABANDON_MNEMONIC, "TREZOR");

  // The default ethereum-package mnemonic, which the pq-devnet-2 spec's check values use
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

  // ERC-8517 Test Cases 0, 1 and 3, from the mnemonic with passphrase "TREZOR"
  @ParameterizedTest(name = "chain {0}, role {1}, account {2}")
  @CsvSource({
    "1, 0, 0, 0x78897286a417216b2c8fed7023496767bff03e25ce194c3c8123ab1a93feaed1,"
        + " 0xaa81fb7ad2abaadad451a643181480e0c96b3edbfd71a09aea5fe5032072227e,"
        + " 0xe5048c4e07939596458c5b78ce63143c8ba44d228254ab5d8e8325349d740b42",
    "1, 0, 1, 0x6f2f82f43e691d722ec3b2c3c6acd4e27e171089c32147e5b9287d18be9c34c1,"
        + " 0x635f163bd9e56ed4bfd6728a222848d9b165dc239f14addaa92f0831549555bb,"
        + " 0x8d3511f06d95a8e1a6ec04693bb5ad23c6315981472872529f70ef95795f528b",
    "560048, 0, 0, 0x0c605f1757ec93579bd21b36fc405485831805b12c83f7192a6d8e2e2288f029,"
        + " 0x0e3230b57757ab5f11b934431ddf1e487ef36d66bbd334b00aec0e70f95345ea,"
        + " 0x170aed89e7a5927d5d51f4879f26c35f20fc09fdc4d921bae4e9decd336b8e53"
  })
  void deriveSeeds_matchValidatorTestCases(
      final long chainId,
      final int role,
      final long account,
      final String accountSeed,
      final String xmssSeed,
      final String vrfSeed) {
    final Bytes32 derived = Erc8517.deriveAccountSeed(TREZOR_SEED, chainId, role, account);
    assertThat(derived).isEqualTo(Bytes32.fromHexString(accountSeed));
    assertThat(Erc8517.deriveXmssSeed(derived)).isEqualTo(Bytes32.fromHexString(xmssSeed));
    assertThat(Erc8517.deriveVrfSeed(derived)).isEqualTo(Bytes32.fromHexString(vrfSeed));
  }

  @Test
  void deriveSeeds_matchBuilderTestCase() {
    // ERC-8517 Test Case 2: a builder has only a leanXMSS seed
    final Bytes32 accountSeed = Erc8517.deriveAccountSeed(TREZOR_SEED, 1, ROLE_BUILDER, 0);
    assertThat(accountSeed)
        .isEqualTo(
            Bytes32.fromHexString(
                "0xc7e588290de2bacb01c12a2fdab2e5cb7d92d3eaa0ca7dd4964cc5dadc0004c6"));
    assertThat(Erc8517.deriveXmssSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0x00d635c0a0c0ff0790158dde24c629ccfdf0e91ee5d3d871fc902a470b68c203"));
  }

  @Test
  void deriveSeeds_matchLargestChainIdAndAccountTestCase() {
    // ERC-8517 Test Case 4: a raw 32-byte seed, chain ID and account 2^31 - 1
    final Bytes seed =
        Bytes.fromHexString("0x3141592653589793238462643383279502884197169399375105820974944592");
    final Bytes32 accountSeed =
        Erc8517.deriveAccountSeed(seed, 2147483647L, ROLE_VALIDATOR, 2147483647L);
    assertThat(accountSeed)
        .isEqualTo(
            Bytes32.fromHexString(
                "0x467efb6bfc0ee03abf8895395464b3b44600de04dd19d1454ca105ddccc3d0c6"));
    assertThat(Erc8517.deriveXmssSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0x3379ba16de185155bdb07f291453a6bd7892c2ec2bd18ee4133d849a38b29ca6"));
    assertThat(Erc8517.deriveVrfSeed(accountSeed))
        .isEqualTo(
            Bytes32.fromHexString(
                "0x44c79c2244df1d8e6b4b30393e223681ed1e6f60c8d74640a63dcd7841b49ca6"));
  }

  // The check values of the pq-devnet-2 spec: the default ethereum-package mnemonic, empty
  // passphrase, chain ID 3151908, validator role
  @ParameterizedTest(name = "account {0}")
  @CsvSource({
    "0, 0x55fbb215782cdb01ef92bcbdea7b437a5515b505513175c63c89155c75204f8e,"
        + " 0xb4d657dc50d99079133fae51fcc31fad26ec6b0c015fa5935996a3cebe3f92ce,"
        + " 0x8f08bcd86f555c7254b14cb2f9b35afaea02a09eb79e7c60b59d11ec9f5ca9fa",
    "1, 0xfd3783c0cad0af04cbca453c255fae510bb581569e125798d321be01fb45de13,"
        + " 0xb6903608efa51df64db66792d6000d31fc2d5b95e1f7ed53a8dc203bc1838cb1,"
        + " 0x7982f43ebd688c15a05996ac701abbf8968821a2753ec5d66f30b68971d2292d"
  })
  void deriveSeeds_matchPqDevnet2CheckValues(
      final long account, final String accountSeed, final String xmssSeed, final String vrfSeed) {
    final Bytes32 derived =
        Erc8517.deriveAccountSeed(
            Erc8517.mnemonicToSeed(DEVNET_MNEMONIC, ""), DEVNET_CHAIN_ID, ROLE_VALIDATOR, account);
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
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, chainId, ROLE_VALIDATOR, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("chain ID");
  }

  @ParameterizedTest(name = "role {0}")
  @ValueSource(ints = {-1, 2, 3})
  void deriveAccountSeed_refusesUnsupportedRole(final int role) {
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, 1, role, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("role");
  }

  @ParameterizedTest(name = "account {0}")
  @ValueSource(longs = {-1, 2147483648L, Long.MAX_VALUE})
  void deriveAccountSeed_refusesAccountOutsideRange(final long account) {
    assertThatThrownBy(() -> Erc8517.deriveAccountSeed(TREZOR_SEED, 1, ROLE_VALIDATOR, account))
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
    "m/5326/3600/3151908/0/0, 0",
    "m/5326/3600/3151908/0/12345, 12345",
    "' m/5326/3600/1/0/7 ', 7",
    "m/5326/3600/2147483647/0/2147483647, 2147483647"
  })
  void validatorAccountOfPath_readsAccount(final String path, final long account) {
    assertThat(Erc8517.validatorAccountOfPath(path)).contains(account);
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(
      strings = {
        "",
        "m/5326/3600/3151908/0",
        "m/5326/3600/3151908/1/0",
        "m/5326/3600/3151908/0/0/0",
        "m/12381/3600/0/0/0",
        "m/5326/60/3151908/0/0",
        "m/5326/3600/3151908/0/2147483648",
        "m/5326/3600/2147483648/0/0",
        "m/5326/3600/3151908/0/99999999999",
        "m/5326/3600/3151908/0/-1",
        "m/5326/3600/3151908/0/x"
      })
  void validatorAccountOfPath_rejectsOtherPaths(final String path) {
    assertThat(Erc8517.validatorAccountOfPath(path)).isEmpty();
  }

  @Test
  void validatorAccountOfPath_rejectsNull() {
    assertThat(Erc8517.validatorAccountOfPath(null)).isEmpty();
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
