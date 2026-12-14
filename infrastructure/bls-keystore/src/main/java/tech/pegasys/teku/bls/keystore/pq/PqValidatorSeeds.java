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

import java.nio.charset.StandardCharsets;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.crypto.Hash;

/**
 * A validator's two secret seeds: the leanXMSS seed, which is its signing key, and the seed its VRF
 * tree is derived from.
 */
public record PqValidatorSeeds(Bytes32 xmssSeed, Bytes32 vrfSeed) {

  private static final Bytes XMSS_SEED_DOMAIN =
      Bytes.wrap("leanxmss-seed".getBytes(StandardCharsets.US_ASCII));
  private static final Bytes VRF_SEED_DOMAIN =
      Bytes.wrap("vrf-seed".getBytes(StandardCharsets.US_ASCII));

  /**
   * The seeds PQ devnets derive from a validator's BLS secret key {@code sk}, 32 bytes big-endian:
   * {@code sha256("leanxmss-seed" ‖ sk)} and {@code sha256("vrf-seed" ‖ sk)}, as the devnet genesis
   * tool (ethpandaops eth-beacon-genesis, pq branch), Prysm and Lighthouse do. A devnet convention,
   * not the spec's: the PQ keys are only as secret as the BLS key.
   */
  public static PqValidatorSeeds deriveFromBlsSecretKey(final Bytes32 blsSecretKey) {
    return new PqValidatorSeeds(
        Hash.sha256(XMSS_SEED_DOMAIN, blsSecretKey), Hash.sha256(VRF_SEED_DOMAIN, blsSecretKey));
  }

  @Override
  public String toString() {
    return "PqValidatorSeeds{redacted}";
  }
}
