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

import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.bls.keystore.KeyStoreLoader;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.KdfParam;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2Param;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2PseudoRandomFunction;
import tech.pegasys.teku.bls.keystore.model.SCryptParam;

class Erc8519KeyStoreTest {

  // ERC-8519 test cases (ethereum/ERCs c3874cb5): the account seed of ERC-8517 test case 0
  private static final String PASSWORD = "𝔱𝔢𝔰𝔱𝔭𝔞𝔰𝔰𝔴𝔬𝔯𝔡🔑";
  private static final Bytes32 ACCOUNT_SEED =
      Bytes32.fromHexString("0x78897286a417216b2c8fed7023496767bff03e25ce194c3c8123ab1a93feaed1");
  private static final Bytes32 XMSS_SEED =
      Bytes32.fromHexString("0xaa81fb7ad2abaadad451a643181480e0c96b3edbfd71a09aea5fe5032072227e");
  private static final Bytes32 PUBKEY =
      Bytes32.fromHexString("0x9023e9124c4c6a0af5f47af8c4d042dcb93c2341654d727c3d8ec48199d05b04");
  private static final Bytes SALT =
      Bytes.fromHexString("0xd4e56740f876aef8c010b86a40d5f56745a118d0906a34e69aec8c0db1cb8fa3");
  private static final Bytes IV = Bytes.fromHexString("0x264daa3f303d7259501c93d997d84fe6");

  static final String SCRYPT_VECTOR =
      """
      {
          "crypto": {
              "kdf": {
                  "function": "scrypt",
                  "params": {
                      "dklen": 64,
                      "n": 262144,
                      "p": 1,
                      "r": 8,
                      "salt": "d4e56740f876aef8c010b86a40d5f56745a118d0906a34e69aec8c0db1cb8fa3"
                  },
                  "message": ""
              },
              "checksum": {
                  "function": "sha256",
                  "params": {},
                  "message": "beacf7fc11c7cc9d51031d749e111ba5fcbd0d7afc7e4bac9d071b4deb3a1003"
              },
              "cipher": {
                  "function": "aes-256-ctr",
                  "params": {
                      "iv": "264daa3f303d7259501c93d997d84fe6"
                  },
                  "message": "418939abcc4966a0a8e8a9963704429ba647c66579fe594b08964fa5dbce5fb2"
              }
          },
          "description": "This is a test keystore that uses scrypt to secure the secret.",
          "scheme": "leanxmss",
          "pubkey": "9023e9124c4c6a0af5f47af8c4d042dcb93c2341654d727c3d8ec48199d05b04",
          "path": "m/5326/3600/1/0/0",
          "uuid": "8c5b9f4a-2f0e-4b6d-9a3c-1e7d5f2b8a60",
          "version": 5
      }
      """;

  static final String PBKDF2_VECTOR =
      """
      {
          "crypto": {
              "kdf": {
                  "function": "pbkdf2",
                  "params": {
                      "dklen": 64,
                      "c": 262144,
                      "prf": "hmac-sha256",
                      "salt": "d4e56740f876aef8c010b86a40d5f56745a118d0906a34e69aec8c0db1cb8fa3"
                  },
                  "message": ""
              },
              "checksum": {
                  "function": "sha256",
                  "params": {},
                  "message": "a205b2c54f55e442302f1b9757abdb17e218c19ec0c507c15bcaea08022c0168"
              },
              "cipher": {
                  "function": "aes-256-ctr",
                  "params": {
                      "iv": "264daa3f303d7259501c93d997d84fe6"
                  },
                  "message": "8e4864769eed6c16d233a8f0a3ae8b273d0369f9acc79a562d171ab1b132e1b8"
              }
          },
          "description": "This is a test keystore that uses PBKDF2 to secure the secret.",
          "scheme": "leanxmss",
          "pubkey": "9023e9124c4c6a0af5f47af8c4d042dcb93c2341654d727c3d8ec48199d05b04",
          "path": "m/5326/3600/1/0/0",
          "uuid": "3e1f7a92-6c4d-4b8e-b5a1-9d2c0f6e7b34",
          "version": 5
      }
      """;

  static Stream<String> testVectors() {
    return Stream.of(SCRYPT_VECTOR, PBKDF2_VECTOR);
  }

  @ParameterizedTest
  @MethodSource("testVectors")
  void decrypt_matchesTestVectors(final String json) {
    final Erc8519KeyStoreData data = Erc8519KeyStore.loadFromString(json);

    assertThat(data.getPubkey()).isEqualTo(PUBKEY);
    assertThat(data.getAccountPath()).contains(new Erc8517.AccountPath(1, 0, 0));
    final Bytes32 accountSeed = Erc8519KeyStore.decrypt(PASSWORD, data);
    assertThat(accountSeed).isEqualTo(ACCOUNT_SEED);
    assertThat(Erc8517.deriveXmssSeed(accountSeed)).isEqualTo(XMSS_SEED);
  }

  @Test
  void encrypt_reproducesScryptTestVector() {
    assertReproduces(new SCryptParam(64, 262_144, 1, 8, SALT), SCRYPT_VECTOR);
  }

  @Test
  void encrypt_reproducesPbkdf2TestVector() {
    assertReproduces(
        new Pbkdf2Param(64, 262_144, Pbkdf2PseudoRandomFunction.HMAC_SHA256, SALT), PBKDF2_VECTOR);
  }

  private void assertReproduces(final KdfParam kdfParam, final String vector) {
    final Erc8519KeyStoreData expected = Erc8519KeyStore.loadFromString(vector);
    final Erc8519KeyStoreData encrypted =
        Erc8519KeyStore.encrypt(ACCOUNT_SEED, PUBKEY, "m/5326/3600/1/0/0", PASSWORD, kdfParam, IV);

    assertThat(encrypted.getCrypto().getCipher().getMessage())
        .isEqualTo(expected.getCrypto().getCipher().getMessage());
    assertThat(encrypted.getCrypto().getChecksum().getMessage())
        .isEqualTo(expected.getCrypto().getChecksum().getMessage());
    // And it survives a round trip through JSON
    final Erc8519KeyStoreData reloaded =
        Erc8519KeyStore.loadFromString(Erc8519KeyStore.toJson(encrypted));
    assertThat(Erc8519KeyStore.decrypt(PASSWORD, reloaded)).isEqualTo(ACCOUNT_SEED);
    assertThat(reloaded.getPubkey()).isEqualTo(PUBKEY);
    assertThat(reloaded.getVersion()).isEqualTo(5);
    assertThat(reloaded.getScheme()).isEqualTo("leanxmss");
  }

  @Test
  void decrypt_refusesWrongPassword() {
    final Erc8519KeyStoreData data = Erc8519KeyStore.loadFromString(PBKDF2_VECTOR);

    assertThatThrownBy(() -> Erc8519KeyStore.decrypt("wrong", data))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("checksum");
  }

  @Test
  void isErc8519KeyStore_tellsVersionsApart() {
    assertThat(Erc8519KeyStore.isErc8519KeyStore(SCRYPT_VECTOR)).isTrue();
    assertThat(
            Erc8519KeyStore.isErc8519KeyStore(
                SCRYPT_VECTOR.replace("\"version\": 5", "\"version\": 4")))
        .isFalse();
    assertThat(Erc8519KeyStore.isErc8519KeyStore("not json")).isFalse();
    assertThat(Erc8519KeyStore.isErc8519KeyStore("[5]")).isFalse();
  }

  @Test
  void load_refusesUnknownScheme() {
    assertThatThrownBy(
            () ->
                Erc8519KeyStore.loadFromString(
                    PBKDF2_VECTOR.replace("\"leanxmss\"", "\"leanxmss-v2\"")))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("scheme");
  }

  @Test
  void load_refusesAes128() {
    assertThatThrownBy(
            () ->
                Erc8519KeyStore.loadFromString(PBKDF2_VECTOR.replace("aes-256-ctr", "aes-128-ctr")))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("cipher");
  }

  @Test
  void load_refusesShortDecryptionKey() {
    assertThatThrownBy(
            () ->
                Erc8519KeyStore.loadFromString(
                    PBKDF2_VECTOR.replace("\"dklen\": 64", "\"dklen\": 32")))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("dklen");
  }

  @Test
  void load_refusesShortPubkey() {
    assertThatThrownBy(
            () ->
                Erc8519KeyStore.loadFromString(
                    PBKDF2_VECTOR.replace(
                        "\"pubkey\": \"9023e9124c4c6a0af5f47af8c4d042dcb93c2341654d727c3d8ec48199d05b04\"",
                        "\"pubkey\": \"9023e9124c4c6a0af5f47af8c4d042dc\"")))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("pubkey");
  }

  @Test
  void load_acceptsEmptyPath() {
    final Erc8519KeyStoreData data =
        Erc8519KeyStore.loadFromString(
            PBKDF2_VECTOR.replace("\"path\": \"m/5326/3600/1/0/0\"", "\"path\": \"\""));

    assertThat(data.getPath()).isEmpty();
    assertThat(data.getAccountPath()).isEmpty();
  }

  @Test
  void eip2335Loader_refusesErc8519KeyStore() {
    assertThatThrownBy(() -> KeyStoreLoader.loadFromString(PBKDF2_VECTOR))
        .isInstanceOf(KeyStoreValidationException.class);
  }

  @Test
  void eip2335Loader_refusesAes256() {
    // A version 4 keystore with ERC-8519's cipher is not an EIP-2335 keystore
    final String json =
        PBKDF2_VECTOR
            .replace("\"version\": 5", "\"version\": 4")
            .replace("\"scheme\": \"leanxmss\",", "")
            .replace(
                "\"pubkey\": \"9023e9124c4c6a0af5f47af8c4d042dcb93c2341654d727c3d8ec48199d05b04\"",
                "\"pubkey\": \"" + "11".repeat(48) + "\"");
    assertThatThrownBy(() -> KeyStoreLoader.loadFromString(json))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessageContaining("aes-256-ctr");
  }
}
