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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.KdfParam;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2Param;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2PseudoRandomFunction;
import tech.pegasys.teku.bls.keystore.model.SCryptParam;

/** The vectors of eth2-val-tools' {@code erc8519_test.go}, which Lodestar's loader also reads. */
class Erc8519KeystoreTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  // "testpassword🔑", which the ERC's "𝔱𝔢𝔰𝔱𝔭𝔞𝔰𝔰𝔴𝔬𝔯𝔡🔑" is after EIP-2335's
  // normalization
  private static final String PASSWORD = "testpassword\uD83D\uDD11";
  private static final String ERC_PASSWORD =
      "\uD835\uDD31\uD835\uDD22\uD835\uDD30\uD835\uDD31\uD835\uDD2D\uD835\uDD1E\uD835\uDD30\uD835\uDD30\uD835\uDD34\uD835\uDD2C\uD835\uDD2F\uD835\uDD21\uD83D\uDD11";
  private static final String SALT =
      "d4e56740f876aef8c010b86a40d5f56745a118d0906a34e69aec8c0db1cb8fa3";
  private static final String IV = "264daa3f303d7259501c93d997d84fe6";
  private static final Bytes32 ACCOUNT_SEED =
      Bytes32.fromHexString("78897286a417216b2c8fed7023496767bff03e25ce194c3c8123ab1a93feaed1");
  // The leanXMSS public key of ACCOUNT_SEED over the leaves 0:15
  private static final String PUBKEY =
      "a7bf79c61f70c4fa58f1ada34499a949a72a7b582800e8e0ff40c6fe75454b44d343a50f126e1d06";
  private static final String PATH = "m/5326/3600/1/0/0/0";

  private static final String SCRYPT_KDF =
      "{\"function\":\"scrypt\",\"params\":{\"dklen\":64,\"n\":262144,\"p\":1,\"r\":8,"
          + "\"salt\":\""
          + SALT
          + "\"},\"message\":\"\"}";
  private static final String PBKDF2_KDF =
      "{\"function\":\"pbkdf2\",\"params\":{\"c\":262144,\"dklen\":64,"
          + "\"prf\":\"hmac-sha256\",\"salt\":\""
          + SALT
          + "\"},\"message\":\"\"}";

  static Stream<Arguments> vectors() {
    return Stream.of(
        Arguments.of(
            "scrypt",
            new SCryptParam(64, 262144, 1, 8, Bytes.fromHexString(SALT)),
            SCRYPT_KDF,
            "8c5b9f4a-2f0e-4b6d-9a3c-1e7d5f2b8a60",
            "beacf7fc11c7cc9d51031d749e111ba5fcbd0d7afc7e4bac9d071b4deb3a1003",
            "418939abcc4966a0a8e8a9963704429ba647c66579fe594b08964fa5dbce5fb2"),
        Arguments.of(
            "pbkdf2",
            new Pbkdf2Param(
                64, 262144, Pbkdf2PseudoRandomFunction.HMAC_SHA256, Bytes.fromHexString(SALT)),
            PBKDF2_KDF,
            "3e1f7a92-6c4d-4b8e-b5a1-9d2c0f6e7b34",
            "a205b2c54f55e442302f1b9757abdb17e218c19ec0c507c15bcaea08022c0168",
            "8e4864769eed6c16d233a8f0a3ae8b273d0369f9acc79a562d171ab1b132e1b8"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("vectors")
  void shouldReadAndWriteTheToolsVectors(
      final String name,
      final KdfParam kdfParam,
      final String kdfJson,
      final String uuid,
      final String checksum,
      final String cipher)
      throws Exception {
    final String toolJson = toolKeystore(kdfJson, checksum, cipher, uuid);

    final Erc8519Keystore keystore = Erc8519Keystore.parse(toolJson);
    assertThat(Erc8519Keystore.isErc8519(toolJson)).isTrue();
    assertThat(keystore.getPublicKey()).isEqualTo(Bytes.fromHexString(PUBKEY));
    assertThat(keystore.getPath()).isEqualTo(PATH);
    assertThat(keystore.decryptAccountSeed(PASSWORD)).isEqualTo(ACCOUNT_SEED);

    final String written =
        Erc8519Keystore.encrypt(
            ACCOUNT_SEED,
            PASSWORD,
            kdfParam,
            Bytes.fromHexString(IV),
            Bytes.fromHexString(PUBKEY),
            PATH,
            UUID.fromString(uuid),
            "");
    assertThat(MAPPER.readTree(written)).isEqualTo(MAPPER.readTree(toolJson));
  }

  @Test
  void shouldNormalizeThePasswordAsEip2335Does() {
    final Erc8519Keystore keystore = fastKeystore(PASSWORD);

    assertThat(keystore.decryptAccountSeed(ERC_PASSWORD)).isEqualTo(ACCOUNT_SEED);
    // A password file's line ending is a control character, which the normalization drops
    assertThat(keystore.decryptAccountSeed(PASSWORD + "\n")).isEqualTo(ACCOUNT_SEED);
    assertThat(keystore.decryptAccountSeed(PASSWORD + "\r\n")).isEqualTo(ACCOUNT_SEED);
  }

  @Test
  void shouldRejectAWrongPassword() {
    final Erc8519Keystore keystore = fastKeystore(PASSWORD);

    assertThatThrownBy(() -> keystore.decryptAccountSeed("testpassword"))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage("Invalid ERC-8519 keystore password");
  }

  @Test
  void shouldExpandTheAccountSeedIntoTheValidatorSeeds() {
    final PqValidatorSeeds seeds = fastKeystore(PASSWORD).decryptValidatorSeeds(PASSWORD);

    // ERC-8517's leanXMSS seed of this account seed
    assertThat(seeds.xmssSeed())
        .isEqualTo(
            Bytes32.fromHexString(
                "aa81fb7ad2abaadad451a643181480e0c96b3edbfd71a09aea5fe5032072227e"));
    assertThat(seeds).isEqualTo(Erc8517.validatorSeeds(ACCOUNT_SEED));
  }

  @Test
  void shouldNotTakeOtherJsonForAnErc8519Keystore() {
    final ObjectNode eip2335 = fastKeystoreJson();
    eip2335.put("version", 4);
    eip2335.remove("scheme");

    assertThat(Erc8519Keystore.isErc8519(eip2335.toString())).isFalse();
    assertThat(Erc8519Keystore.isErc8519("[]")).isFalse();
    assertThat(Erc8519Keystore.isErc8519("not json")).isFalse();
  }

  static Stream<Arguments> invalidKeystores() {
    return Stream.<Arguments>of(
        invalid("version 4", json -> json.put("version", 4), "version 4 is not 5"),
        invalid(
            "other scheme", json -> json.put("scheme", "bls"), "scheme \"bls\" is not leanxmss"),
        invalid(
            "aes-128-ctr",
            json -> crypto(json, "cipher").put("function", "aes-128-ctr"),
            "cipher function \"aes-128-ctr\" is not aes-256-ctr"),
        invalid(
            "32-byte KDF",
            json -> ((ObjectNode) crypto(json, "kdf").get("params")).put("dklen", 32),
            "KDF dklen 32 is not 64"),
        invalid(
            "short IV",
            json -> ((ObjectNode) crypto(json, "cipher").get("params")).put("iv", "264daa3f"),
            "cipher iv is not 16 bytes"),
        invalid(
            "secret key in the cipher",
            json -> crypto(json, "cipher").put("message", "00".repeat(48)),
            "cipher message is not a 32-byte account seed"),
        invalid(
            "other checksum",
            json -> crypto(json, "checksum").put("function", "keccak256"),
            "checksum function \"keccak256\" is not sha256"),
        invalid(
            "prefixed pubkey",
            json -> json.put("pubkey", "0x" + PUBKEY),
            "pubkey is not lowercase hex without 0x"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidKeystores")
  void shouldRejectKeystoresItCannotDecrypt(
      final String name, final Consumer<ObjectNode> change, final String message) {
    final ObjectNode json = fastKeystoreJson();
    change.accept(json);

    assertThatThrownBy(() -> Erc8519Keystore.parse(json.toString()))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage("Invalid ERC-8519 keystore: " + message);
  }

  private static Arguments invalid(
      final String name, final Consumer<ObjectNode> change, final String message) {
    return Arguments.of(name, change, message);
  }

  private static ObjectNode crypto(final ObjectNode json, final String module) {
    return (ObjectNode) json.get("crypto").get(module);
  }

  private static String toolKeystore(
      final String kdfJson, final String checksum, final String cipher, final String uuid) {
    // eth2-val-tools' output, field for field
    return "{\"crypto\":{\"kdf\":"
        + kdfJson
        + ",\"checksum\":{\"function\":\"sha256\",\"params\":{},\"message\":\""
        + checksum
        + "\"},\"cipher\":{\"function\":\"aes-256-ctr\",\"params\":{\"iv\":\""
        + IV
        + "\"},\"message\":\""
        + cipher
        + "\"}},\"description\":\"\",\"scheme\":\"leanxmss\",\"pubkey\":\""
        + PUBKEY
        + "\",\"path\":\""
        + PATH
        + "\",\"uuid\":\""
        + uuid
        + "\",\"version\":5}";
  }

  private static Erc8519Keystore fastKeystore(final String password) {
    return Erc8519Keystore.parse(fastKeystoreJson(password).toString());
  }

  private static ObjectNode fastKeystoreJson() {
    return fastKeystoreJson(PASSWORD);
  }

  // A single PBKDF2 iteration, for tests that are not about the KDF
  private static ObjectNode fastKeystoreJson(final String password) {
    try {
      return (ObjectNode)
          MAPPER.readTree(
              Erc8519Keystore.encrypt(
                  ACCOUNT_SEED,
                  password,
                  new Pbkdf2Param(
                      64, 1, Pbkdf2PseudoRandomFunction.HMAC_SHA256, Bytes.fromHexString(SALT)),
                  Bytes.fromHexString(IV),
                  Bytes.fromHexString(PUBKEY),
                  PATH,
                  UUID.randomUUID(),
                  ""));
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
