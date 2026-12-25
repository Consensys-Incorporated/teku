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

package tech.pegasys.teku.validator.coordinator.duties;

import java.util.Optional;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;

/** The key a duty names for its validator. */
public final class DutyPublicKeys {

  private DutyPublicKeys() {}

  /**
   * The validator's BLS key or, for a validator of a PQ state, which holds no BLS keys, its XMSS
   * key in 48 bytes: {@code XMSS_DEPOSIT_PREFIX} and the key. Empty for an index outside the
   * registry.
   */
  public static Optional<BLSPublicKey> getDutyPublicKey(
      final Spec spec, final BeaconState state, final UInt64 validatorIndex) {
    if (state.toVersionPq().isPresent()) {
      if (validatorIndex.isGreaterThanOrEqualTo(state.getValidators().size())) {
        return Optional.empty();
      }
      return Optional.of(
          BLSPublicKey.fromBytesCompressed(
              MiscHelpersPq.computeRequestPubkey(
                  state.getValidators().get(validatorIndex.intValue()).getXmssPublicKey())));
    }
    return spec.getValidatorPubKey(state, validatorIndex);
  }
}
