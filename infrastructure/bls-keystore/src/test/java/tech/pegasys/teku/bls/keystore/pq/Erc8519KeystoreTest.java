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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import com.google.common.io.Resources;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.KdfParam;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2Param;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2PseudoRandomFunction;
import tech.pegasys.teku.bls.keystore.model.SCryptParam;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore.Keys;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore.VrfTree;

/** ERC-8519's test cases. The keystores in {@code erc8519/} are the ERC's own, as it has them. */
class Erc8519KeystoreTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final long MAINNET = 1;
  private static final long DEVNET = 12345;

  // The ERC's "𝔱𝔢𝔰𝔱𝔭𝔞𝔰𝔰𝔴𝔬𝔯𝔡🔑", and what it is after EIP-2335's normalization
  private static final String ERC_PASSWORD =
      "\uD835\uDD31\uD835\uDD22\uD835\uDD30\uD835\uDD31\uD835\uDD2D\uD835\uDD1E\uD835\uDD30\uD835\uDD30\uD835\uDD34\uD835\uDD2C\uD835\uDD2F\uD835\uDD21\uD83D\uDD11";
  private static final String PASSWORD = "testpassword\uD83D\uDD11";

  private static final String SCRYPT_VALIDATOR = "scrypt-validator.json";
  private static final String PBKDF2_VALIDATOR = "pbkdf2-validator.json";
  private static final String PBKDF2_BUILDER = "pbkdf2-builder.json";

  private static final Bytes32 VALIDATOR_ACCOUNT_SEED =
      Bytes32.fromHexString("0xee1d40066f53bd0d20a88ab57c1280de92664310e9d761cbbdaeca74a4f423ee");
  private static final Bytes32 BUILDER_ACCOUNT_SEED =
      Bytes32.fromHexString("0x470b58a1f4c83393bb23a1624580572e97498ee71db90638020242ba5e32dfb8");
  private static final Keys VALIDATOR_KEYS =
      new Keys(
          MAINNET,
          Bytes.fromHexString(
              "0xa0269a5e0a6e89aa7d01e5b71fa2d2b1796734a007d57ef201f937965ddd48441e9ab761923d6b4f"),
          32,
          Optional.of(
              new VrfTree(
                  Bytes.fromHexString(
                      "0x52ab4f181f3a989d155dbe786814ad2be2f74e5321ce908cc2ab1c5df996f3f2dc01c333f8dffd3f"),
                  32)));
  private static final Keys BUILDER_KEYS =
      new Keys(
          MAINNET,
          Bytes.fromHexString(
              "0xab64f6242ab6f940b5aef800a76804a47858437b985486d0f4e0a1d95a0e2042faa5c5693cd3702c"),
          32,
          Optional.empty());

  static Stream<Arguments> ercKeystores() {
    return Stream.of(
        Arguments.of(
            SCRYPT_VALIDATOR,
            VALIDATOR_ACCOUNT_SEED,
            VALIDATOR_KEYS,
            new SCryptParam(
                64,
                262144,
                1,
                8,
                Bytes.fromHexString(
                    "0xcf891b609508bcbb105fd9147f881d9c9e195e1bbd5817b7185be614015de811")),
            "m/5326/3600/1/0/0/0"),
        Arguments.of(
            PBKDF2_VALIDATOR,
            VALIDATOR_ACCOUNT_SEED,
            VALIDATOR_KEYS,
            pbkdf2(262144, "0x794c69e6325692f74cfa6c9c5ec9c9675e5d6027a02acf6152fffc5924cec4eb"),
            "m/5326/3600/1/0/0/0"),
        Arguments.of(
            PBKDF2_BUILDER,
            BUILDER_ACCOUNT_SEED,
            BUILDER_KEYS,
            pbkdf2(262144, "0xe1c1abd3a7d8834ed4cbc2a3fc06c25c069b436d8ec3245ced8ebba9c2ba7288"),
            "m/5326/3600/1/1/0/0"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("ercKeystores")
  void readsAndWritesTheErcsKeystores(
      final String file,
      final Bytes32 accountSeed,
      final Keys keys,
      final KdfParam kdfParam,
      final String path)
      throws Exception {
    final ObjectNode json = ercKeystore(file);

    final Erc8519Keystore keystore = Erc8519Keystore.parse(json.toString());

    assertThat(Erc8519Keystore.isErc8519(json.toString())).isTrue();
    assertThat(keystore.getKeys()).isEqualTo(keys);
    assertThat(keystore.getPath()).isEqualTo(path);
    final String written =
        Erc8519Keystore.encrypt(
            accountSeed,
            ERC_PASSWORD,
            kdfParam,
            Bytes.fromHexString(json.at("/crypto/cipher/params/iv").asText()),
            keys,
            path,
            UUID.fromString(json.get("uuid").asText()),
            json.get("description").asText());
    assertThat(MAPPER.readTree(written)).isEqualTo(json);
  }

  @ParameterizedTest
  @ValueSource(strings = {SCRYPT_VALIDATOR, PBKDF2_VALIDATOR})
  void decryptsTheErcsValidators(final String file) {
    final PqValidatorSeeds seeds =
        Erc8519Keystore.parse(ercKeystore(file).toString())
            .decryptValidatorSeeds(ERC_PASSWORD, MAINNET, false);

    assertThat(seeds.xmssSeed())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xba3b36677abd2e43ea745ce0e5edb213f30ed7d9e57d12af13108bfca66f4143"));
    assertThat(seeds.vrfSeed())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xe1519a65ee50baa9d450c011348cc35676a172de941b5f38b627e104001ede12"));
    assertThat(seeds).isEqualTo(Erc8517.validatorSeeds(VALIDATOR_ACCOUNT_SEED));
  }

  @Test
  void refusesABuildersKeystoreForAValidator() {
    assertRefuses(
        ercKeystore(PBKDF2_BUILDER), MAINNET, "its key is a builder's, not a validator's");
  }

  @Test
  void refusesAKeystoreOfAnotherNetwork() {
    assertRefuses(validator(), DEVNET, "its key is of the network with chain ID 1, not " + DEVNET);
  }

  @Test
  void normalizesThePasswordAsEip2335Does() {
    final Erc8519Keystore keystore = Erc8519Keystore.parse(validator().toString());

    for (final String password : new String[] {ERC_PASSWORD, PASSWORD, PASSWORD + "\r\n"}) {
      // A password file's line ending is a control character, which the normalization drops
      assertThat(keystore.decryptValidatorAccountSeed(password, MAINNET, false))
          .isEqualTo(VALIDATOR_ACCOUNT_SEED);
    }
  }

  @Test
  void refusesAWrongPassword() {
    assertThatThrownBy(
            () ->
                Erc8519Keystore.parse(validator().toString())
                    .decryptValidatorAccountSeed("testpassword", MAINNET, false))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage(MODIFIED);
  }

  /** Each of the ERC's changes to its keystores that leaves the checksum right. */
  static Stream<Arguments> changesTheChecksumAllows() {
    return Stream.of(
        change("no path", json -> json.put("path", "")),
        change("lifetimes of 32", json -> bothLifetimes(json, "32")),
        change("lifetimes of 32.0", json -> bothLifetimes(json, "32.0")),
        change("lifetimes of 3.2e1", json -> bothLifetimes(json, "3.2e1")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("changesTheChecksumAllows")
  void decryptsAKeystoreOfTheSameMeaning(final String name, final Consumer<ObjectNode> change) {
    final ObjectNode json = validator();
    change.accept(json);

    final Erc8519Keystore keystore = Erc8519Keystore.parse(json.toString());

    assertThat(keystore.getKeys()).isEqualTo(VALIDATOR_KEYS);
    assertThat(keystore.decryptValidatorAccountSeed(PASSWORD, MAINNET, false))
        .isEqualTo(VALIDATOR_ACCOUNT_SEED);
  }

  /** Each of the ERC's changes to its keystores that the checksum must catch. */
  static Stream<Arguments> changesTheChecksumCatches() {
    return Stream.of(
        change("iv", json -> params(json, "cipher").put("iv", "9e52c11a7896584fcb7adced787c1b06")),
        change(
            "vrf_root",
            json -> json.put("vrf_root", "53" + json.get("vrf_root").asText().substring(2))),
        change(
            "pubkey", json -> json.put("pubkey", "a1" + json.get("pubkey").asText().substring(2))),
        change("chain_id", json -> json.put("path", "").put("chain_id", 2)),
        change("role", json -> json.put("path", "").put("role", 1).remove("vrf_root")),
        change("xmss_log_lifetime", json -> json.put("xmss_log_lifetime", 16)),
        change("vrf_log_lifetime", json -> json.put("vrf_log_lifetime", 16)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("changesTheChecksumCatches")
  void refusesAModifiedKeystore(final String name, final Consumer<ObjectNode> change) {
    final ObjectNode json = validator();
    change.accept(json);
    final Erc8519Keystore keystore = Erc8519Keystore.parse(json.toString());

    assertThatThrownBy(
            () ->
                keystore.decryptValidatorAccountSeed(PASSWORD, keystore.getKeys().chainId(), true))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage(MODIFIED);
  }

  /** Each of the ERC's paths that the checksum doesn't cover but that contradict the keystore. */
  static Stream<Arguments> wrongPaths() {
    final String conflict = " is not of chain_id 1 and role 0";
    return Stream.of(
        Arguments.of("m/5326/3600/1/0/0", " is not an ERC-8517 account path"),
        Arguments.of("m/12381/3600/0/0/0", " is not an ERC-8517 account path"),
        Arguments.of("m/5326/3600/2/0/0/0", conflict),
        Arguments.of("m/5326/3600/1/1/0/0", conflict));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("wrongPaths")
  void refusesAPathThatConflictsWithTheKeystore(final String path, final String reason) {
    assertRefuses(validator().put("path", path), MAINNET, "path " + path + reason);
  }

  static Stream<Arguments> prunedKeystores() {
    return Stream.of(
        Arguments.of(
            "both trees",
            prunedValidator(),
            2,
            new VrfTree(
                Bytes.fromHexString(
                    "0x365fafdde7525be731d78ac0bfdafb8cb593515d31a6052319eda46c5613efdb41fd9cb5c8cf4654"),
                3),
            Bytes32.repeat((byte) 0x11)),
        Arguments.of(
            "the VRF tree only",
            ercKeystoreWithoutPath(
                "b861fe008358583660b41aea10c51285759e6b6149ff4a5a7cb7be8f8f61ab1e",
                json ->
                    json.put("vrf_log_lifetime", 0)
                        .put(
                            "vrf_root",
                            "382188edb4f959de81718ddfd64528126d5283799071f4ea6ed4f7bab0c5593969cc997906c03978")),
            32,
            new VrfTree(
                Bytes.fromHexString(
                    "0x382188edb4f959de81718ddfd64528126d5283799071f4ea6ed4f7bab0c5593969cc997906c03978"),
                0),
            VALIDATOR_ACCOUNT_SEED));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("prunedKeystores")
  void decryptsThePrunedKeysOfADevelopmentNetworkOnly(
      final String name,
      final ObjectNode json,
      final int xmssLogLifetime,
      final VrfTree vrfTree,
      final Bytes32 accountSeed) {
    final Erc8519Keystore keystore = Erc8519Keystore.parse(json.toString());

    assertThat(keystore.getKeys().xmssLogLifetime()).isEqualTo(xmssLogLifetime);
    assertThat(keystore.getKeys().vrfTree()).contains(vrfTree);
    assertThat(keystore.decryptValidatorAccountSeed(PASSWORD, DEVNET, true)).isEqualTo(accountSeed);
    assertRefuses(json, DEVNET, "its keys are pruned, which only a development network allows");
  }

  @Test
  void writesThePrunedKeysOfTheErc() throws Exception {
    final ObjectNode json = prunedValidator();
    final Keys keys = Erc8519Keystore.parse(json.toString()).getKeys();

    final String written =
        Erc8519Keystore.encrypt(
            Bytes32.repeat((byte) 0x11),
            PASSWORD,
            pbkdf2(262144, "0x" + "12".repeat(32)),
            Bytes.repeat((byte) 0x13, 16),
            keys,
            "",
            UUID.fromString(json.get("uuid").asText()),
            json.get("description").asText());

    assertThat(MAPPER.readTree(written)).isEqualTo(MAPPER.readTree(json.toString()));
  }

  @Test
  void readsThePrunedBuilderOfTheErc() {
    final ObjectNode json = ercKeystore(PBKDF2_BUILDER);
    json.put("chain_id", DEVNET).put("path", "").put("xmss_log_lifetime", 0);
    json.put(
        "pubkey",
        "d96d94d22b79eb7a912ac4a314495a0e1e27800e7d421b3b5c20c4cff0c6dbcdac4ecc0907c54180");
    params(json, "kdf").put("salt", "23".repeat(32));
    params(json, "cipher").put("iv", "24".repeat(16));
    crypto(json, "cipher")
        .put("message", "72010aeaf8bdf023d464fb08fe87db25225381b7ac198ce564b00f21bb3375dd");
    crypto(json, "checksum")
        .put("message", "61e58cf2fa46719562c9c353a4ce280d6ef065231f5683a29050d31bea1a7012");

    // Refused for its role, so its checksum is right
    assertRefuses(json, DEVNET, "its key is a builder's, not a validator's");
  }

  @Test
  void doesNotTakeOtherJsonForAnErc8519Keystore() {
    final ObjectNode eip2335 = validator();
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
            "32-byte KDF", json -> params(json, "kdf").put("dklen", 32), "KDF dklen 32 is not 64"),
        invalid(
            "short IV",
            json -> params(json, "cipher").put("iv", "264daa3f"),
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
            json -> json.put("pubkey", "0x" + json.get("pubkey").asText()),
            "pubkey is not 40 bytes in lowercase hex without 0x"),
        invalid(
            "validator without vrf_root",
            json -> json.remove("vrf_root"),
            "vrf_root is not 40 bytes in lowercase hex without 0x"),
        invalid(
            "builder with vrf_root",
            json -> json.put("role", 1),
            "a builder has no vrf_root or vrf_log_lifetime"),
        invalid(
            "builder with vrf_log_lifetime",
            json -> json.put("role", 1).put("vrf_log_lifetime", 32).remove("vrf_root"),
            "a builder has no vrf_root or vrf_log_lifetime"),
        invalid("no path", json -> json.remove("path"), "path is missing"),
        invalid("no chain_id", json -> json.remove("chain_id"), "chain_id is not an integer"),
        invalid("chain_id 0", json -> json.put("chain_id", 0), "chain_id 0 is not in [1, 2^31)"),
        invalid(
            "chain_id 2^31",
            json -> json.put("chain_id", 1L << 31),
            "chain_id 2147483648 is not in [1, 2^31)"),
        invalid("role 2", json -> json.put("role", 2), "unsupported role 2"),
        invalid("role true", json -> json.put("role", true), "role is not an integer"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidKeystores")
  void refusesKeystoresItCannotDecrypt(
      final String name, final Consumer<ObjectNode> change, final String message) {
    final ObjectNode json = validator();
    change.accept(json);

    assertThatThrownBy(() -> Erc8519Keystore.parse(json.toString()))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage("Invalid ERC-8519 keystore: " + message);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"31.9999999999999999", "true", "\"32\"", "-1", "33", "1e999999999", "null", "0.5"})
  void refusesALogLifetimeThatIsNotAnIntegerFrom0To32(final String value) {
    for (final String field : new String[] {"xmss_log_lifetime", "vrf_log_lifetime"}) {
      final ObjectNode json = validator();
      putRaw(json, field, value);

      assertThatThrownBy(() -> Erc8519Keystore.parse(json.toString()))
          .isInstanceOf(KeyStoreValidationException.class)
          .hasMessageContaining(field)
          .hasMessageContaining("is not an integer from 0 to 32");
    }
  }

  private static final String MODIFIED =
      "The password of the ERC-8519 keystore is wrong, or the keystore was modified";

  private static void assertRefuses(
      final ObjectNode json, final long chainId, final String reason) {
    final Erc8519Keystore keystore = Erc8519Keystore.parse(json.toString());
    assertThatThrownBy(() -> keystore.decryptValidatorAccountSeed(PASSWORD, chainId, false))
        .isInstanceOf(KeyStoreValidationException.class)
        .hasMessage("Invalid ERC-8519 keystore: " + reason);
  }

  private static ObjectNode validator() {
    return ercKeystore(PBKDF2_VALIDATOR);
  }

  // The ERC's pruned validator, over the leaves 0 to 3 and the slots 0 to 7
  private static ObjectNode prunedValidator() {
    return ercKeystoreWithoutPath(
        "68769b65992a311387fa0bc46feba4349910523be351662223691c6e280974b1",
        json -> {
          json.put("xmss_log_lifetime", 2).put("vrf_log_lifetime", 3);
          json.put(
              "pubkey",
              "e286c0b665d14c236e86e5bb44eecb2d059c40fb31264802dba2ecbe51cb73385e36bc95a8d91b54");
          json.put(
              "vrf_root",
              "365fafdde7525be731d78ac0bfdafb8cb593515d31a6052319eda46c5613efdb41fd9cb5c8cf4654");
          params(json, "kdf").put("salt", "12".repeat(32));
          params(json, "cipher").put("iv", "13".repeat(16));
          crypto(json, "cipher")
              .put("message", "07bd9f1d5e28ee0b3bc1ec6865b5ef2e6320361067cfdeab6e332c20cdf03ff2");
        });
  }

  private static ObjectNode ercKeystoreWithoutPath(
      final String checksum, final Consumer<ObjectNode> change) {
    final ObjectNode json = validator();
    json.put("chain_id", DEVNET).put("path", "");
    change.accept(json);
    crypto(json, "checksum").put("message", checksum);
    return json;
  }

  // As the keystore would write it, which a parsed number wouldn't keep
  private static void putRaw(final ObjectNode json, final String field, final String value) {
    json.putRawValue(field, new RawValue(value));
  }

  private static void bothLifetimes(final ObjectNode json, final String value) {
    putRaw(json, "xmss_log_lifetime", value);
    putRaw(json, "vrf_log_lifetime", value);
  }

  private static Arguments change(final String name, final Consumer<ObjectNode> change) {
    return Arguments.of(name, change);
  }

  private static Arguments invalid(
      final String name, final Consumer<ObjectNode> change, final String message) {
    return Arguments.of(name, change, message);
  }

  private static ObjectNode crypto(final ObjectNode json, final String module) {
    return (ObjectNode) json.get("crypto").get(module);
  }

  private static ObjectNode params(final ObjectNode json, final String module) {
    return (ObjectNode) crypto(json, module).get("params");
  }

  private static Pbkdf2Param pbkdf2(final int iterations, final String salt) {
    return new Pbkdf2Param(
        64, iterations, Pbkdf2PseudoRandomFunction.HMAC_SHA256, Bytes.fromHexString(salt));
  }

  private static ObjectNode ercKeystore(final String file) {
    try {
      return (ObjectNode)
          MAPPER.readTree(
              Resources.toString(
                  Resources.getResource(Erc8519KeystoreTest.class, "erc8519/" + file), UTF_8));
    } catch (final IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
