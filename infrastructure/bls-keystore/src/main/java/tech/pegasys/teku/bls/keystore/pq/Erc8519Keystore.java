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
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.keystore.KeyStoreBytesModule;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.Kdf;
import tech.pegasys.teku.bls.keystore.model.KdfParam;
import tech.pegasys.teku.bls.keystore.pq.Erc8517.AccountPath;
import tech.pegasys.teku.infrastructure.crypto.Hash;

/**
 * An ERC-8519 keystore: the password-encrypted ERC-8517 account seed of a validator or builder,
 * next to the public values of the keys the seed gives ({@link Keys}). Version 5, scheme {@code
 * leanxmss}; EIP-2335's scrypt or PBKDF2 with its password normalization, deriving 64 bytes; {@code
 * aes-256-ctr} under their first half; and a SHA-256 checksum of their second half, the encrypted
 * seed and the {@link Keys}.
 *
 * <p>The checksum shows that whoever wrote the keystore knew its password, not that its keys are
 * those of its seed: the caller checks the keys it builds from the seed against {@link #getKeys()}.
 * It does not cover the path.
 */
public final class Erc8519Keystore {

  public static final int VERSION = 5;
  public static final String SCHEME = "leanxmss";

  /** The log lifetime of a full leanXMSS key or VRF tree. A smaller one is a pruned one. */
  public static final int FULL_LOG_LIFETIME = 32;

  private static final String CIPHER_FUNCTION = "aes-256-ctr";
  private static final String CHECKSUM_FUNCTION = "sha256";
  private static final int DECRYPTION_KEY_SIZE = 64;
  private static final int CIPHER_KEY_SIZE = 32;
  private static final int IV_SIZE = 16;
  // The leanXMSS public key and the VRF root are 40 bytes each
  private static final Pattern PUBLIC_VALUE = Pattern.compile("[0-9a-f]{80}");
  private static final ObjectMapper OBJECT_MAPPER =
      new ObjectMapper()
          .registerModule(new KeyStoreBytesModule())
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
          // A log lifetime of 31.9999999999999999 is not 32
          .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);

  private final Kdf kdf;
  private final Bytes checksum;
  private final Bytes iv;
  private final Bytes cipherMessage;
  private final Keys keys;
  private final String path;

  private Erc8519Keystore(
      final Kdf kdf,
      final Bytes checksum,
      final Bytes iv,
      final Bytes cipherMessage,
      final Keys keys,
      final String path) {
    this.kdf = kdf;
    this.checksum = checksum;
    this.iv = iv;
    this.cipherMessage = cipherMessage;
    this.keys = keys;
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

    check(root.path("path").isTextual(), "path is missing");
    return new Erc8519Keystore(
        kdf, checksum, iv, cipherMessage, parseKeys(root), root.path("path").asText());
  }

  private static Keys parseKeys(final JsonNode root) {
    final long chainId = integer(root, "chain_id");
    check(Erc8517.isValidChainId(chainId), "chain_id %s is not in [1, 2^31)", chainId);
    final long role = integer(root, "role");
    check(
        role == Erc8517.ROLE_VALIDATOR || role == Erc8517.ROLE_BUILDER,
        "unsupported role %s",
        role);
    final Bytes publicKey = publicValue(root, "pubkey");
    final int xmssLogLifetime = logLifetime(root, "xmss_log_lifetime");
    if (role == Erc8517.ROLE_BUILDER) {
      check(
          !root.has("vrf_root") && !root.has("vrf_log_lifetime"),
          "a builder has no vrf_root or vrf_log_lifetime");
      return new Keys(chainId, publicKey, xmssLogLifetime, Optional.empty());
    }
    return new Keys(
        chainId,
        publicKey,
        xmssLogLifetime,
        Optional.of(
            new VrfTree(publicValue(root, "vrf_root"), logLifetime(root, "vrf_log_lifetime"))));
  }

  /**
   * Writes an ERC-8519 keystore of {@code accountSeed}, with the ERC's field order.
   *
   * @param kdfParam scrypt or PBKDF2 parameters deriving 64 bytes
   * @param iv the 16-byte {@code aes-256-ctr} IV
   * @param keys the public values of the seed's keys, which the caller computes
   */
  public static String encrypt(
      final Bytes32 accountSeed,
      final String password,
      final KdfParam kdfParam,
      final Bytes iv,
      final Keys keys,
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
    final Bytes checksum = checksum(decryptionKey, iv, cipherMessage, keys);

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
    root.put("chain_id", keys.chainId());
    root.put("role", keys.role());
    putLogLifetime(root, "xmss_log_lifetime", keys.xmssLogLifetime());
    keys.vrfTree().ifPresent(tree -> putLogLifetime(root, "vrf_log_lifetime", tree.logLifetime()));
    root.put("pubkey", keys.publicKey().toUnprefixedHexString());
    keys.vrfTree().ifPresent(tree -> root.put("vrf_root", tree.root().toUnprefixedHexString()));
    root.put("path", path);
    root.put("uuid", uuid.toString());
    root.put("version", VERSION);
    try {
      return OBJECT_MAPPER.writeValueAsString(root);
    } catch (final JsonProcessingException e) {
      throw new IllegalStateException("Unable to write an ERC-8519 keystore", e);
    }
  }

  /**
   * The keys the keystore names. Its checksum covers them, so they are only proven once decrypted.
   */
  public Keys getKeys() {
    return keys;
  }

  /** The ERC-8517 path of the account seed, or empty if the keystore names none. */
  public String getPath() {
    return path;
  }

  /**
   * Decrypts the ERC-8517 account seed of a validator, once the keystore has passed the checks
   * ERC-8519 has before it: the password, the network, the role, and pruning.
   *
   * @param chainId the network's {@code DEPOSIT_CHAIN_ID}
   * @param prunedKeysAllowed whether the network may have keys over a part of their 2^32 leaves or
   *     slots, as only a development network does
   * @throws KeyStoreValidationException if one of them fails
   */
  public Bytes32 decryptValidatorAccountSeed(
      final String password, final long chainId, final boolean prunedKeysAllowed) {
    final Bytes decryptionKey = kdf.getParam().generateDecryptionKey(password);
    if (!MessageDigest.isEqual(
        checksum(decryptionKey, iv, cipherMessage, keys).toArrayUnsafe(),
        checksum.toArrayUnsafe())) {
      throw new KeyStoreValidationException(
          "The password of the ERC-8519 keystore is wrong, or the keystore was modified");
    }
    check(
        keys.chainId() == chainId,
        "its key is of the network with chain ID %s, not %s",
        keys.chainId(),
        chainId);
    check(keys.role() == Erc8517.ROLE_VALIDATOR, "its key is a builder's, not a validator's");
    if (!path.isEmpty()) {
      final Optional<AccountPath> accountPath = Erc8517.parseAccountPath(path);
      check(accountPath.isPresent(), "path %s is not an ERC-8517 account path", path);
      check(
          accountPath.get().chainId() == keys.chainId() && accountPath.get().role() == keys.role(),
          "path %s is not of chain_id %s and role %s",
          path,
          keys.chainId(),
          keys.role());
    }
    check(
        prunedKeysAllowed || !keys.isPruned(),
        "its keys are pruned, which only a development network allows");
    return Bytes32.wrap(aes256Ctr(Cipher.DECRYPT_MODE, decryptionKey, iv, cipherMessage));
  }

  /**
   * The validator's leanXMSS and VRF seeds, expanded from its account seed (ERC-8517).
   *
   * @see #decryptValidatorAccountSeed
   */
  public PqValidatorSeeds decryptValidatorSeeds(
      final String password, final long chainId, final boolean prunedKeysAllowed) {
    return Erc8517.validatorSeeds(
        decryptValidatorAccountSeed(password, chainId, prunedKeysAllowed));
  }

  private static Bytes checksum(
      final Bytes decryptionKey, final Bytes iv, final Bytes cipherMessage, final Keys keys) {
    return Hash.sha256(
        Bytes.concatenate(
            decryptionKey.slice(CIPHER_KEY_SIZE, DECRYPTION_KEY_SIZE - CIPHER_KEY_SIZE),
            iv,
            cipherMessage,
            keys.publicKey(),
            keys.vrfTree().map(VrfTree::root).orElse(Bytes.EMPTY),
            Bytes.ofUnsignedInt(keys.chainId()),
            Bytes.ofUnsignedInt(keys.role()),
            Bytes.ofUnsignedInt(keys.xmssLogLifetime()),
            keys.vrfTree()
                .map(tree -> Bytes.ofUnsignedInt(tree.logLifetime()))
                .orElse(Bytes.EMPTY)));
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

  private static void putLogLifetime(
      final ObjectNode root, final String field, final int logLifetime) {
    if (logLifetime != FULL_LOG_LIFETIME) {
      root.put(field, logLifetime);
    }
  }

  private static long integer(final JsonNode root, final String field) {
    final JsonNode value = root.path(field);
    check(value.isIntegralNumber() && value.canConvertToLong(), "%s is not an integer", field);
    return value.longValue();
  }

  /** The n of the leaves or slots 0 to 2^n - 1: any JSON number of that value, or 32 if absent. */
  private static int logLifetime(final JsonNode root, final String field) {
    final JsonNode value = root.get(field);
    if (value == null) {
      return FULL_LOG_LIFETIME;
    }
    try {
      final int logLifetime = value.isNumber() ? value.decimalValue().intValueExact() : -1;
      if (logLifetime >= 0 && logLifetime <= FULL_LOG_LIFETIME) {
        return logLifetime;
      }
    } catch (final ArithmeticException e) {
      // Not an integer
    }
    throw new KeyStoreValidationException(
        String.format(
            "Invalid ERC-8519 keystore: %s %s is not an integer from 0 to %s",
            field, value, FULL_LOG_LIFETIME));
  }

  private static Bytes publicValue(final JsonNode root, final String field) {
    final String value = root.path(field).asText("");
    check(
        PUBLIC_VALUE.matcher(value).matches(),
        "%s is not 40 bytes in lowercase hex without 0x",
        field);
    return Bytes.fromHexString(value);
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
    return "Erc8519Keystore{pubkey=" + keys.publicKey() + ", path=" + path + "}";
  }

  /**
   * What a keystore names of its seed's keys, all of it public.
   *
   * @param chainId the {@code DEPOSIT_CHAIN_ID} of the keys' network
   * @param publicKey the leanXMSS public key
   * @param xmssLogLifetime the n of the leaves 0 to 2^n - 1 the leanXMSS key is over
   * @param vrfTree a validator's VRF tree. A builder has none.
   */
  public record Keys(
      long chainId, Bytes publicKey, int xmssLogLifetime, Optional<VrfTree> vrfTree) {

    public int role() {
      return vrfTree.isPresent() ? Erc8517.ROLE_VALIDATOR : Erc8517.ROLE_BUILDER;
    }

    /** Whether the key or the tree is over a part of its 2^32 leaves or slots. */
    boolean isPruned() {
      return xmssLogLifetime != FULL_LOG_LIFETIME
          || vrfTree.filter(tree -> tree.logLifetime() != FULL_LOG_LIFETIME).isPresent();
    }
  }

  /**
   * @param root the validator's VRF root
   * @param logLifetime the n of the slots 0 to 2^n - 1 the tree is over
   */
  public record VrfTree(Bytes root, int logLifetime) {}
}
