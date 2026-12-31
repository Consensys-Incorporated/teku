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
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.text.Normalizer;
import java.text.Normalizer.Form;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.bouncycastle.crypto.Digest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.params.KeyParameter;

/**
 * Post-quantum validator seed derivation, ERC-8517 (draft): the leanXMSS seed and VRF seed of a
 * validator or builder, derived from a BIP-39 mnemonic, the network's chain ID, the role, the
 * account index and the generation. An account's first keys are generation 0, and each key rotation
 * takes the next one.
 *
 * <p>The account seed is the key of the node at {@code
 * m/5326/3600/<chain_id>/<role>/<account>/<generation>} of a tree built by hardened-only
 * HMAC-SHA512 derivation (SLIP-0010's, with its own master domain). The two seeds are expanded from
 * it with HKDF-Expand over SHA-256. Values outside the ranges the ERC allows are refused, never
 * reduced into range.
 */
public final class Erc8517 {

  static final Bytes MASTER_KEY_DOMAIN = Bytes.wrap("Ethereum PQ seed".getBytes(US_ASCII));
  static final int PQ_PURPOSE = 5326;
  static final int COIN_TYPE = 3600;
  static final long HARDENED_OFFSET = 1L << 31;
  public static final int ROLE_VALIDATOR = 0;
  public static final int ROLE_BUILDER = 1;
  public static final long INITIAL_GENERATION = 0;
  static final Bytes XMSS_SEED_INFO = Bytes.wrap("leanXMSS key".getBytes(US_ASCII));
  static final Bytes VRF_SEED_INFO = Bytes.wrap("VRF key".getBytes(US_ASCII));

  static final int MIN_SEED_SIZE = 16;
  static final int MAX_SEED_SIZE = 64;
  private static final int BIP39_ITERATIONS = 2048;
  private static final int BIP39_SEED_SIZE = 64;

  // An EIP-2334 validator signing key path, m/12381/3600/<i>/0/0
  private static final Pattern EIP2334_SIGNING_KEY_PATH =
      Pattern.compile("m/12381/3600/(\\d+)/0/0");

  // m/5326/3600/<chain_id>/<role>/<account>/<generation>
  private static final Pattern ACCOUNT_PATH =
      Pattern.compile("m/" + PQ_PURPOSE + "/" + COIN_TYPE + "/(\\d+)/(\\d+)/(\\d+)/(\\d+)");

  private Erc8517() {}

  /**
   * The BIP-39 seed of {@code mnemonic} and {@code passphrase}: PBKDF2 with HMAC-SHA512 and 2048
   * iterations, over the NFKD-normalized UTF-8 mnemonic, salted with {@code "mnemonic"} and the
   * NFKD-normalized passphrase. The mnemonic's words and checksum are not checked.
   */
  public static Bytes mnemonicToSeed(final String mnemonic, final String passphrase) {
    final byte[] password = Normalizer.normalize(mnemonic, Form.NFKD).getBytes(UTF_8);
    final byte[] salt = ("mnemonic" + Normalizer.normalize(passphrase, Form.NFKD)).getBytes(UTF_8);
    final PKCS5S2ParametersGenerator generator = new PKCS5S2ParametersGenerator(new SHA512Digest());
    generator.init(password, salt, BIP39_ITERATIONS);
    return Bytes.wrap(
        ((KeyParameter) generator.generateDerivedParameters(BIP39_SEED_SIZE * 8)).getKey());
  }

  /** The master node of {@code seed}, which must be 16 to 64 bytes. */
  static Node masterNode(final Bytes seed) {
    checkArgument(
        seed.size() >= MIN_SEED_SIZE && seed.size() <= MAX_SEED_SIZE,
        "ERC-8517 seed must be %s to %s bytes, but is %s",
        MIN_SEED_SIZE,
        MAX_SEED_SIZE,
        seed.size());
    return Node.of(hmacSha512(MASTER_KEY_DOMAIN, seed));
  }

  /** The hardened child of {@code node} at {@code index}, which must be in [0, 2^31). */
  static Node childNode(final Node node, final long index) {
    checkArgument(
        index >= 0 && index < HARDENED_OFFSET,
        "ERC-8517 child index must be in [0, 2^31), but is %s",
        index);
    final Bytes data =
        Bytes.concatenate(Bytes.of(0), node.key(), Bytes.ofUnsignedInt(index + HARDENED_OFFSET));
    return Node.of(hmacSha512(node.chainCode(), data));
  }

  /**
   * The account seed at {@code m/5326/3600/<chainId>/<role>/<account>/<generation>} of {@code
   * seed}.
   *
   * @throws IllegalArgumentException if the seed is not 16 to 64 bytes, {@code chainId} is not in
   *     [1, 2^31), {@code role} is not a validator or builder, or {@code account} or {@code
   *     generation} is not in [0, 2^31)
   */
  public static Bytes32 deriveAccountSeed(
      final Bytes seed,
      final long chainId,
      final int role,
      final long account,
      final long generation) {
    checkArgument(
        isValidChainId(chainId), "ERC-8517 chain ID must be in [1, 2^31), but is %s", chainId);
    checkArgument(
        role == ROLE_VALIDATOR || role == ROLE_BUILDER, "Unsupported ERC-8517 role %s", role);
    Node node = masterNode(seed);
    for (final long index :
        new long[] {PQ_PURPOSE, COIN_TYPE, chainId, role, account, generation}) {
      node = childNode(node, index);
    }
    return node.key();
  }

  /**
   * Whether ERC-8517 can derive keys for the network with {@code chainId}: it must be in [1, 2^31).
   */
  public static boolean isValidChainId(final long chainId) {
    return chainId >= 1 && chainId < HARDENED_OFFSET;
  }

  /** The leanXMSS seed of an account seed: HKDF-Expand(account_seed, "leanXMSS key", 32). */
  public static Bytes32 deriveXmssSeed(final Bytes32 accountSeed) {
    return Bytes32.wrap(hkdfExpand(accountSeed, XMSS_SEED_INFO, Bytes32.SIZE));
  }

  /** The VRF seed of an account seed: HKDF-Expand(account_seed, "VRF key", 32). */
  public static Bytes32 deriveVrfSeed(final Bytes32 accountSeed) {
    return Bytes32.wrap(hkdfExpand(accountSeed, VRF_SEED_INFO, Bytes32.SIZE));
  }

  /** A validator's seeds: the leanXMSS and VRF seeds of its account seed. */
  public static PqValidatorSeeds validatorSeeds(final Bytes32 accountSeed) {
    return new PqValidatorSeeds(deriveXmssSeed(accountSeed), deriveVrfSeed(accountSeed));
  }

  /**
   * The account index {@code i} of an EIP-2334 validator signing key path {@code
   * m/12381/3600/<i>/0/0}, which ERC-8517 uses as the validator's account. Empty for any other
   * path, or an index outside [0, 2^31).
   */
  public static Optional<Long> accountOfSigningKeyPath(final String path) {
    if (path == null) {
      return Optional.empty();
    }
    final Matcher matcher = EIP2334_SIGNING_KEY_PATH.matcher(path.trim());
    if (!matcher.matches() || matcher.group(1).length() > 10) {
      return Optional.empty();
    }
    final long account = Long.parseLong(matcher.group(1));
    return account < HARDENED_OFFSET ? Optional.of(account) : Optional.empty();
  }

  /**
   * The parts of an ERC-8517 account path {@code
   * m/5326/3600/<chain_id>/<role>/<account>/<generation>}, as an ERC-8519 keystore names it. Empty
   * for any other path, such as one without a generation, or a part outside [0, 2^31).
   */
  public static Optional<AccountPath> parseAccountPath(final String path) {
    final Matcher matcher = ACCOUNT_PATH.matcher(path);
    if (!matcher.matches()) {
      return Optional.empty();
    }
    final long[] parts = new long[matcher.groupCount()];
    for (int i = 0; i < parts.length; i++) {
      final String part = matcher.group(i + 1);
      if (part.length() > 10 || Long.parseLong(part) >= HARDENED_OFFSET) {
        return Optional.empty();
      }
      parts[i] = Long.parseLong(part);
    }
    return Optional.of(new AccountPath(parts[0], parts[1], parts[2], parts[3]));
  }

  /** An account path: which keys of a mnemonic an account seed gives. */
  public record AccountPath(long chainId, long role, long account, long generation) {}

  /** HKDF-Expand (RFC 5869) with SHA-256. */
  static Bytes hkdfExpand(final Bytes prk, final Bytes info, final int length) {
    final HMac hmac = hmac(new SHA256Digest(), prk);
    final byte[] output = new byte[length];
    byte[] block = new byte[0];
    int written = 0;
    for (int counter = 1; written < length; counter++) {
      hmac.update(block, 0, block.length);
      hmac.update(info.toArrayUnsafe(), 0, info.size());
      hmac.update((byte) counter);
      block = new byte[hmac.getMacSize()];
      hmac.doFinal(block, 0);
      final int count = Math.min(block.length, length - written);
      System.arraycopy(block, 0, output, written, count);
      written += count;
    }
    return Bytes.wrap(output);
  }

  private static Bytes hmacSha512(final Bytes key, final Bytes data) {
    final HMac hmac = hmac(new SHA512Digest(), key);
    hmac.update(data.toArrayUnsafe(), 0, data.size());
    final byte[] result = new byte[hmac.getMacSize()];
    hmac.doFinal(result, 0);
    return Bytes.wrap(result);
  }

  private static HMac hmac(final Digest digest, final Bytes key) {
    final HMac hmac = new HMac(digest);
    hmac.init(new KeyParameter(key.toArrayUnsafe()));
    return hmac;
  }

  /** A node of the tree: its key and chain code, each 32 bytes. */
  record Node(Bytes32 key, Bytes32 chainCode) {
    static Node of(final Bytes hmacOutput) {
      return new Node(
          Bytes32.wrap(hmacOutput.slice(0, Bytes32.SIZE)),
          Bytes32.wrap(hmacOutput.slice(Bytes32.SIZE, Bytes32.SIZE)));
    }

    @Override
    public String toString() {
      return "Node{redacted}";
    }
  }
}
