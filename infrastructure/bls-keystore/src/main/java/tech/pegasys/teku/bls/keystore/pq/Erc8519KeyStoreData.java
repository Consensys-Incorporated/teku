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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.base.MoreObjects;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.CipherFunction;
import tech.pegasys.teku.bls.keystore.model.Crypto;

/**
 * An ERC-8519 post-quantum validator or builder keystore: the 32-byte ERC-8517 account seed,
 * encrypted as in EIP-2335 but with AES-256-CTR and a 64-byte decryption key, next to the leanXMSS
 * public key generated from it.
 *
 * <pre>{@code
 * {
 *   "crypto": { <EIP-2335 crypto, aes-256-ctr, dklen 64; the secret is the account seed> },
 *   "description": "<optional>",
 *   "scheme": "leanxmss",
 *   "pubkey": "<32 bytes, hex>",
 *   "path": "m/5326/3600/<chain_id>/<role>/<account>, or empty if unknown",
 *   "uuid": "<UUID>",
 *   "version": 5
 * }
 * }</pre>
 *
 * Like {@code pubkey} in EIP-2335, the public fields are not authenticated: loaders must check
 * {@code pubkey} against the key generated from the decrypted seed.
 *
 * @see <a href="https://github.com/ethereum/ERCs/blob/master/ERCS/erc-8519.md">ERC-8519</a>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class Erc8519KeyStoreData {
  public static final int VERSION = 5;
  public static final String SCHEME_LEANXMSS = "leanxmss";
  public static final int ACCOUNT_SEED_SIZE = Bytes32.SIZE;
  public static final int DECRYPTION_KEY_SIZE = 64;

  private final Crypto crypto;
  private final String description;
  private final String scheme;
  // Bytes rather than Bytes32, whose deserializer left-pads short values, so validate() sees them
  private final Bytes pubkey;
  private final String path;
  private final UUID uuid;
  private final Integer version;

  @JsonCreator
  public Erc8519KeyStoreData(
      @JsonProperty(value = "crypto", required = true) final Crypto crypto,
      @JsonProperty(value = "description") final String description,
      @JsonProperty(value = "scheme", required = true) final String scheme,
      @JsonProperty(value = "pubkey", required = true) final Bytes pubkey,
      @JsonProperty(value = "path", required = true) final String path,
      @JsonProperty(value = "uuid", required = true) final UUID uuid,
      @JsonProperty(value = "version", required = true) final Integer version) {
    this.crypto = crypto;
    this.description = description;
    this.scheme = scheme;
    this.pubkey = pubkey;
    this.path = path;
    this.uuid = uuid;
    this.version = version;
  }

  public Erc8519KeyStoreData(final Crypto crypto, final Bytes32 pubkey, final String path) {
    this(crypto, null, SCHEME_LEANXMSS, pubkey, path, UUID.randomUUID(), VERSION);
  }

  @JsonProperty("crypto")
  public Crypto getCrypto() {
    return crypto;
  }

  @JsonProperty("description")
  public String getDescription() {
    return description;
  }

  @JsonProperty("scheme")
  public String getScheme() {
    return scheme;
  }

  /** The leanXMSS public key the keystore declares. */
  @JsonProperty("pubkey")
  public Bytes32 getPubkey() {
    return Bytes32.wrap(pubkey);
  }

  @JsonProperty("path")
  public String getPath() {
    return path;
  }

  /** The ERC-8517 account path, or empty if the path is empty or not an ERC-8517 path. */
  @JsonIgnore
  public Optional<Erc8517.AccountPath> getAccountPath() {
    return Erc8517.parseAccountPath(path);
  }

  @JsonProperty("uuid")
  public UUID getUuid() {
    return uuid;
  }

  @JsonProperty("version")
  public Integer getVersion() {
    return version;
  }

  public void validate() throws KeyStoreValidationException {
    if (!Objects.equals(version, VERSION)) {
      throw new KeyStoreValidationException(
          String.format("The ERC-8519 keystore version %s is not supported", version));
    }
    if (!SCHEME_LEANXMSS.equals(scheme)) {
      throw new KeyStoreValidationException(
          String.format("The ERC-8519 keystore scheme %s is not supported", scheme));
    }
    if (pubkey.size() != Bytes32.SIZE) {
      throw new KeyStoreValidationException(
          String.format("Expected %s bytes for pubkey but got %s", Bytes32.SIZE, pubkey.size()));
    }
    crypto.validate();
    if (crypto.getCipher().getCipherFunction() != CipherFunction.AES_256_CTR) {
      throw new KeyStoreValidationException(
          String.format(
              "The ERC-8519 keystore cipher must be %s but was %s",
              CipherFunction.AES_256_CTR.getJsonValue(),
              crypto.getCipher().getCipherFunction().getJsonValue()));
    }
    final Integer dkLen = crypto.getKdf().getParam().getDkLen();
    if (!Objects.equals(dkLen, DECRYPTION_KEY_SIZE)) {
      throw new KeyStoreValidationException(
          String.format(
              "The ERC-8519 keystore dklen must be %s but was %s", DECRYPTION_KEY_SIZE, dkLen));
    }
  }

  @Override
  public String toString() {
    return MoreObjects.toStringHelper(this)
        .add("scheme", scheme)
        .add("pubkey", pubkey)
        .add("path", path)
        .add("uuid", uuid)
        .add("version", version)
        .toString();
  }
}
