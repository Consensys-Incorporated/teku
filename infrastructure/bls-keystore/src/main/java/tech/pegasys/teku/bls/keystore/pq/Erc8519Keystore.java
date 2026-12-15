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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.errorprone.annotations.FormatMethod;
import com.google.errorprone.annotations.FormatString;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.keystore.KeyStoreBytesModule;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.Kdf;
import tech.pegasys.teku.bls.keystore.model.KdfParam;
import tech.pegasys.teku.infrastructure.crypto.Hash;

/**
 * An ERC-8519 keystore: the password-encrypted ERC-8517 account seed of a leanXMSS key, next to
 * that key's public key and derivation path. Read as eth2-val-tools {@code pq-keys} writes it and
 * Lodestar reads it (ERC-8519 at c3874cb5): version 5, scheme {@code leanxmss}; EIP-2335's scrypt
 * or PBKDF2 with its password normalization, deriving 64 bytes; {@code aes-256-ctr} under their
 * first half; and {@code sha256(second half ‖ cipher message)} as the password checksum.
 *
 * <p>The public key is not covered by the checksum, and the keystore does not say over which leaves
 * its key is built, so the caller checks the key it builds from the seed against {@link
 * #getPublicKey()}.
 */
public final class Erc8519Keystore {

  public static final int VERSION = 5;
  public static final String SCHEME = "leanxmss";

  private static final String CIPHER_FUNCTION = "aes-256-ctr";
  private static final String CHECKSUM_FUNCTION = "sha256";
  private static final int DECRYPTION_KEY_SIZE = 64;
  private static final int CIPHER_KEY_SIZE = 32;
  private static final int IV_SIZE = 16;
  private static final ObjectMapper OBJECT_MAPPER =
      new ObjectMapper()
          .registerModule(new KeyStoreBytesModule())
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private final Kdf kdf;
  private final Bytes checksum;
  private final Bytes iv;
  private final Bytes cipherMessage;
  private final Bytes publicKey;
  private final String path;

  private Erc8519Keystore(
      final Kdf kdf,
      final Bytes checksum,
      final Bytes iv,
      final Bytes cipherMessage,
      final Bytes publicKey,
      final String path) {
    this.kdf = kdf;
    this.checksum = checksum;
    this.iv = iv;
    this.cipherMessage = cipherMessage;
    this.publicKey = publicKey;
    this.path = path;
  }

  /**
   * Whether {@code json} is an ERC-8519 keystore rather than an EIP-2335 one: its version is 5 and
   * its scheme {@code leanxmss}. False for anything that is not a JSON object.
   */
  public static boolean isErc8519(final String json) {
    try {
      final JsonNode root = OBJECT_MAPPER.readTree(json);
      return root != null
          && root.path("version").asInt(-1) == VERSION
          && SCHEME.equals(root.path("scheme").asText(null));
    } catch (final JsonProcessingException e) {
      return false;
    }
  }

  /**
   * Reads an ERC-8519 keystore.
   *
   * @throws KeyStoreValidationException if it is not one this class can decrypt
   */
  public static Erc8519Keystore parse(final String json) {
    final JsonNode root;
    try {
      root = OBJECT_MAPPER.readTree(json);
    } catch (final JsonProcessingException e) {
      throw new KeyStoreValidationException("Invalid ERC-8519 keystore: " + e.getMessage(), e);
    }
    check(root != null && root.isObject(), "the keystore is not a JSON object");
    check(
        root.path("version").asInt(-1) == VERSION,
        "version %s is not %s",
        root.path("version"),
        VERSION);
    check(
        SCHEME.equals(root.path("scheme").asText(null)),
        "scheme %s is not %s",
        root.path("scheme"),
        SCHEME);
    final JsonNode crypto = root.path("crypto");

    final Kdf kdf;
    try {
      kdf = OBJECT_MAPPER.treeToValue(crypto.path("kdf"), Kdf.class);
    } catch (final JsonProcessingException | IllegalArgumentException e) {
      throw new KeyStoreValidationException("Invalid ERC-8519 keystore KDF: " + e.getMessage(), e);
    }
    check(kdf != null, "the keystore has no KDF");
    kdf.getParam().validate();
    check(
        kdf.getParam().getDkLen() == DECRYPTION_KEY_SIZE,
        "KDF dklen %s is not %s",
        kdf.getParam().getDkLen(),
        DECRYPTION_KEY_SIZE);

    final JsonNode checksumNode = crypto.path("checksum");
    check(
        CHECKSUM_FUNCTION.equals(checksumNode.path("function").asText(null)),
        "checksum function %s is not %s",
        checksumNode.path("function"),
        CHECKSUM_FUNCTION);
    final Bytes checksum = hex(checksumNode.path("message"), "checksum message");
    check(checksum.size() == Bytes32.SIZE, "checksum message is not 32 bytes");

    final JsonNode cipherNode = crypto.path("cipher");
    check(
        CIPHER_FUNCTION.equals(cipherNode.path("function").asText(null)),
        "cipher function %s is not %s",
        cipherNode.path("function"),
        CIPHER_FUNCTION);
    final Bytes iv = hex(cipherNode.path("params").path("iv"), "cipher iv");
    check(iv.size() == IV_SIZE, "cipher iv is not %s bytes", IV_SIZE);
    final Bytes cipherMessage = hex(cipherNode.path("message"), "cipher message");
    check(cipherMessage.size() == Bytes32.SIZE, "cipher message is not a 32-byte account seed");

    final String pubkey = root.path("pubkey").asText("");
    check(
        pubkey.matches("[0-9a-f]+") && pubkey.length() % 2 == 0,
        "pubkey is not lowercase hex without 0x");
    return new Erc8519Keystore(
        kdf,
        checksum,
        iv,
        cipherMessage,
        Bytes.fromHexString(pubkey),
        root.path("path").asText(""));
  }

  /**
   * Writes an ERC-8519 keystore of {@code accountSeed}, with eth2-val-tools' field order.
   *
   * @param kdfParam scrypt or PBKDF2 parameters deriving 64 bytes
   * @param iv the 16-byte {@code aes-256-ctr} IV
   * @param publicKey the leanXMSS public key of the seed, which the caller computes
   */
  public static String encrypt(
      final Bytes32 accountSeed,
      final String password,
      final KdfParam kdfParam,
      final Bytes iv,
      final Bytes publicKey,
      final String path,
      final UUID uuid,
      final String description) {
    kdfParam.validate();
    check(
        kdfParam.getDkLen() == DECRYPTION_KEY_SIZE,
        "KDF dklen %s is not %s",
        kdfParam.getDkLen(),
        DECRYPTION_KEY_SIZE);
    check(iv.size() == IV_SIZE, "cipher iv is not %s bytes", IV_SIZE);
    final Bytes decryptionKey = kdfParam.generateDecryptionKey(password);
    final Bytes cipherMessage = aes256Ctr(Cipher.ENCRYPT_MODE, decryptionKey, iv, accountSeed);
    final Bytes checksum = checksum(decryptionKey, cipherMessage);

    final ObjectNode root = OBJECT_MAPPER.createObjectNode();
    final ObjectNode crypto = root.putObject("crypto");
    crypto.set("kdf", OBJECT_MAPPER.valueToTree(new Kdf(kdfParam)));
    final ObjectNode checksumNode = crypto.putObject("checksum");
    checksumNode.put("function", CHECKSUM_FUNCTION);
    checksumNode.putObject("params");
    checksumNode.put("message", checksum.toUnprefixedHexString());
    final ObjectNode cipherNode = crypto.putObject("cipher");
    cipherNode.put("function", CIPHER_FUNCTION);
    cipherNode.putObject("params").put("iv", iv.toUnprefixedHexString());
    cipherNode.put("message", cipherMessage.toUnprefixedHexString());
    root.put("description", description);
    root.put("scheme", SCHEME);
    root.put("pubkey", publicKey.toUnprefixedHexString());
    root.put("path", path);
    root.put("uuid", uuid.toString());
    root.put("version", VERSION);
    try {
      return OBJECT_MAPPER.writeValueAsString(root);
    } catch (final JsonProcessingException e) {
      throw new IllegalStateException("Unable to write an ERC-8519 keystore", e);
    }
  }

  /** The leanXMSS public key the keystore names, which its checksum does not cover. */
  public Bytes getPublicKey() {
    return publicKey;
  }

  /** The ERC-8517 path of the account seed, or empty if the keystore names none. */
  public String getPath() {
    return path;
  }

  /**
   * Decrypts the ERC-8517 account seed.
   *
   * @throws KeyStoreValidationException if {@code password} does not match the checksum
   */
  public Bytes32 decryptAccountSeed(final String password) {
    final Bytes decryptionKey = kdf.getParam().generateDecryptionKey(password);
    if (!MessageDigest.isEqual(
        checksum(decryptionKey, cipherMessage).toArrayUnsafe(), checksum.toArrayUnsafe())) {
      throw new KeyStoreValidationException("Invalid ERC-8519 keystore password");
    }
    return Bytes32.wrap(aes256Ctr(Cipher.DECRYPT_MODE, decryptionKey, iv, cipherMessage));
  }

  /** The validator's leanXMSS and VRF seeds, expanded from its account seed (ERC-8517). */
  public PqValidatorSeeds decryptValidatorSeeds(final String password) {
    return Erc8517.validatorSeeds(decryptAccountSeed(password));
  }

  private static Bytes checksum(final Bytes decryptionKey, final Bytes cipherMessage) {
    return Hash.sha256(
        Bytes.concatenate(
            decryptionKey.slice(CIPHER_KEY_SIZE, DECRYPTION_KEY_SIZE - CIPHER_KEY_SIZE),
            cipherMessage));
  }

  private static Bytes aes256Ctr(
      final int mode, final Bytes decryptionKey, final Bytes iv, final Bytes input) {
    try {
      final Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
      cipher.init(
          mode,
          new SecretKeySpec(decryptionKey.slice(0, CIPHER_KEY_SIZE).toArrayUnsafe(), "AES"),
          new IvParameterSpec(iv.toArrayUnsafe()));
      return Bytes.wrap(cipher.doFinal(input.toArrayUnsafe()));
    } catch (final GeneralSecurityException e) {
      throw new KeyStoreValidationException("Unable to run aes-256-ctr", e);
    }
  }

  private static Bytes hex(final JsonNode node, final String name) {
    check(node.isTextual(), "%s is missing", name);
    try {
      return Bytes.fromHexString(node.asText());
    } catch (final IllegalArgumentException e) {
      throw new KeyStoreValidationException(
          "Invalid ERC-8519 keystore: " + name + " is not hex", e);
    }
  }

  @FormatMethod
  private static void check(
      final boolean condition, @FormatString final String message, final Object... args) {
    if (!condition) {
      throw new KeyStoreValidationException(
          "Invalid ERC-8519 keystore: " + String.format(message, args));
    }
  }

  @Override
  public String toString() {
    return "Erc8519Keystore{pubkey=" + publicKey + ", path=" + path + "}";
  }
}
