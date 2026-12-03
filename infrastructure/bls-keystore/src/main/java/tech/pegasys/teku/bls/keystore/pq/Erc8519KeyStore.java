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
import static com.google.common.base.Preconditions.checkNotNull;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.keystore.KeyStore;
import tech.pegasys.teku.bls.keystore.KeyStoreBytesModule;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.Cipher;
import tech.pegasys.teku.bls.keystore.model.CipherFunction;
import tech.pegasys.teku.bls.keystore.model.KdfParam;

/** Reads, writes, encrypts and decrypts ERC-8519 keystores ({@link Erc8519KeyStoreData}). */
public class Erc8519KeyStore {

  private static final ObjectMapper OBJECT_MAPPER =
      new ObjectMapper()
          .registerModule(new KeyStoreBytesModule())
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private Erc8519KeyStore() {}

  /**
   * Whether {@code json} is an ERC-8519 keystore rather than an EIP-2335 one: a JSON object whose
   * {@code version} is 5. Says nothing about whether it is a valid one.
   */
  public static boolean isErc8519KeyStore(final String json) {
    try {
      final JsonNode version = OBJECT_MAPPER.readTree(json).get("version");
      return version != null
          && version.isInt()
          && version.intValue() == Erc8519KeyStoreData.VERSION;
    } catch (final JsonProcessingException e) {
      return false;
    }
  }

  /** Whether the file at {@code file} is an ERC-8519 keystore, as {@link #isErc8519KeyStore}. */
  public static boolean isErc8519KeyStore(final Path file) {
    try {
      return isErc8519KeyStore(Files.readString(file, UTF_8));
    } catch (final IOException e) {
      return false;
    }
  }

  /**
   * Encrypts {@code accountSeed} with {@code password}. {@code pubkey} and {@code path} are stored
   * as given; they are not checked against the seed.
   */
  public static Erc8519KeyStoreData encrypt(
      final Bytes32 accountSeed,
      final Bytes32 pubkey,
      final String path,
      final String password,
      final KdfParam kdfParam,
      final Bytes iv) {
    checkNotNull(accountSeed, "Account seed cannot be null");
    checkNotNull(pubkey, "Public key cannot be null");
    checkNotNull(path, "Path cannot be null");
    checkArgument(
        kdfParam.getDkLen() == Erc8519KeyStoreData.DECRYPTION_KEY_SIZE,
        "ERC-8519 keystores need a %s-byte decryption key",
        Erc8519KeyStoreData.DECRYPTION_KEY_SIZE);
    final Erc8519KeyStoreData data =
        new Erc8519KeyStoreData(
            KeyStore.encryptSecret(
                accountSeed, password, kdfParam, new Cipher(CipherFunction.AES_256_CTR, iv)),
            pubkey,
            path);
    data.validate();
    return data;
  }

  /**
   * Decrypts the account seed. Throws {@link KeyStoreValidationException} if the password is wrong.
   */
  public static Bytes32 decrypt(final String password, final Erc8519KeyStoreData data) {
    checkNotNull(data, "ERC-8519 keystore cannot be null");
    final Bytes secret = KeyStore.decrypt(password, data.getCrypto());
    if (secret.size() != Erc8519KeyStoreData.ACCOUNT_SEED_SIZE) {
      throw new KeyStoreValidationException(
          String.format(
              "Expected a %s-byte account seed in the ERC-8519 keystore but got %s bytes",
              Erc8519KeyStoreData.ACCOUNT_SEED_SIZE, secret.size()));
    }
    return Bytes32.wrap(secret.toArray());
  }

  public static Erc8519KeyStoreData loadFromFile(final Path file)
      throws KeyStoreValidationException {
    checkNotNull(file, "ERC-8519 keystore path cannot be null");
    final String json;
    try {
      json = Files.readString(file, UTF_8);
    } catch (final NoSuchFileException e) {
      throw new KeyStoreValidationException("ERC-8519 keystore file not found: " + file, e);
    } catch (final IOException e) {
      throw new KeyStoreValidationException(
          "Unexpected IO error while reading ERC-8519 keystore " + file + ": " + e.getMessage(), e);
    }
    return loadFromString(json);
  }

  public static Erc8519KeyStoreData loadFromString(final String json)
      throws KeyStoreValidationException {
    final Erc8519KeyStoreData data;
    try {
      data = OBJECT_MAPPER.readValue(json, Erc8519KeyStoreData.class);
    } catch (final JsonProcessingException e) {
      if (e.getCause() instanceof KeyStoreValidationException keyStoreValidationException) {
        throw keyStoreValidationException;
      }
      throw new KeyStoreValidationException("Invalid ERC-8519 keystore: " + e.getMessage(), e);
    }
    data.validate();
    return data;
  }

  public static String toJson(final Erc8519KeyStoreData data) {
    try {
      return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data);
    } catch (final JsonProcessingException e) {
      throw new KeyStoreValidationException(
          "Error converting ERC-8519 keystore to JSON: " + e.getMessage(), e);
    }
  }
}
