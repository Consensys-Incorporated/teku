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

package tech.pegasys.teku.spec.util.pq;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSecretKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * The spec's test keys (helpers/keys.py of consensus-specs {@code pq-orbit}).
 *
 * <p>Validator {@code i} has the BLS test secret key {@code i + 1}, and signs with the XMSS key
 * whose seed is that secret key as 32 big-endian bytes. The spec's tests build each XMSS key over
 * the leaves {@code [2^15 - 2^9, 2^15 + 2^9)} only, which gives it its public key, and sign at leaf
 * {@code 2^15}. Builder {@code i} has the BLS test secret key {@code 2^15 + i + 1} and signs with
 * the XMSS key of validator {@code 512 + i}.
 */
public final class PqTestKeys {
  public static final UInt64 FIRST_LEAF = UInt64.valueOf((1L << 15) - (1L << 9));
  public static final UInt64 LAST_LEAF = UInt64.valueOf((1L << 15) + (1L << 9) - 1);
  public static final UInt64 SIGNING_LEAF = UInt64.valueOf(1L << 15);
  public static final int BUILDER_XMSS_KEY_OFFSET = 512;
  private static final long BUILDER_BLS_SECRET_KEY_OFFSET = 1L << 15;

  // Built once per key and never closed: test keys live as long as the JVM
  private static final Map<Integer, XmssSigningKey> SIGNING_KEYS = new ConcurrentHashMap<>();

  // A signature takes milliseconds, and chains sign the same attestations for many blocks
  private static final Map<SignatureKey, XmssSignature> SIGNATURES = new ConcurrentHashMap<>();

  private PqTestKeys() {}

  public static XmssPublicKey getPublicKey(final int validatorIndex) {
    return getSigningKey(validatorIndex).getPublicKey();
  }

  public static XmssPublicKey getBuilderPublicKey(final int builderIndex) {
    return getPublicKey(BUILDER_XMSS_KEY_OFFSET + builderIndex);
  }

  /**
   * The signature of validator {@code validatorIndex} over {@code message}, at leaf 2^15. Every
   * signature is at that leaf, as in the spec's tests: consensus never checks a leaf's reuse.
   */
  public static XmssSignature sign(final int validatorIndex, final Bytes message) {
    return SIGNATURES.computeIfAbsent(
        new SignatureKey(validatorIndex, message),
        key -> {
          final XmssSigningKey signingKey = getSigningKey(validatorIndex);
          synchronized (signingKey) {
            return signingKey.sign(SIGNING_LEAF, message);
          }
        });
  }

  public static XmssSignature signAsBuilder(final int builderIndex, final Bytes message) {
    return sign(BUILDER_XMSS_KEY_OFFSET + builderIndex, message);
  }

  /** The BLS test public key of validator {@code validatorIndex}, of secret key index + 1. */
  public static BLSPublicKey getBlsPublicKey(final int validatorIndex) {
    return blsPublicKey(validatorIndex + 1L);
  }

  /** The BLS test public key of builder {@code builderIndex}, of secret key 2^15 + index + 1. */
  public static BLSPublicKey getBuilderBlsPublicKey(final int builderIndex) {
    return blsPublicKey(BUILDER_BLS_SECRET_KEY_OFFSET + builderIndex + 1);
  }

  /**
   * A new signing key of validator {@code validatorIndex}, over the test keys' leaves: for code
   * that takes its own leaves. The caller closes it.
   */
  public static XmssSigningKey loadSigningKey(final int validatorIndex) {
    return Xmss.loadSigningKey(
        XmssSecretKey.fromBytes(secretKeyBytes(validatorIndex + 1L)), FIRST_LEAF, LAST_LEAF);
  }

  private static XmssSigningKey getSigningKey(final int validatorIndex) {
    return SIGNING_KEYS.computeIfAbsent(validatorIndex, PqTestKeys::loadSigningKey);
  }

  private static BLSPublicKey blsPublicKey(final long secretKey) {
    return BLSSecretKey.fromBytes(secretKeyBytes(secretKey)).toPublicKey();
  }

  private static Bytes32 secretKeyBytes(final long secretKey) {
    return Bytes32.leftPad(Bytes.ofUnsignedLong(secretKey));
  }

  private record SignatureKey(int validatorIndex, Bytes message) {}
}
