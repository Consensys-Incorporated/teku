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

package tech.pegasys.teku.validator.client;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.beacon.StateValidatorData;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;

/**
 * Looks validators up on the beacon node by the key the beacon state holds for them.
 *
 * <p>From PQ the state holds validators' XMSS keys rather than their BLS keys. A validator with an
 * XMSS signer is looked up by its XMSS key first, and only validators that lookup does not find are
 * looked up by BLS key, as before PQ. Results are keyed by BLS key, which identifies validators in
 * this validator client.
 *
 * <p>Beacon nodes may reject the kind of key their state does not hold: Lighthouse answers a BLS
 * key at PQ with a 400. So once the lookup by XMSS key has succeeded, a failed lookup by BLS key
 * for the rest is not an error, and if the lookup by XMSS key fails the lookup by BLS key decides
 * the result.
 */
public class ValidatorKeyLookup {
  private static final Logger LOG = LogManager.getLogger();

  private final ValidatorApiChannel validatorApiChannel;
  private final Function<BLSPublicKey, Optional<Validator>> validatorLookup;

  public ValidatorKeyLookup(
      final ValidatorApiChannel validatorApiChannel,
      final Function<BLSPublicKey, Optional<Validator>> validatorLookup) {
    this.validatorApiChannel = validatorApiChannel;
    this.validatorLookup = validatorLookup;
  }

  /** As {@link ValidatorApiChannel#getValidatorIndices}, finding PQ validators too. */
  public SafeFuture<Optional<Map<BLSPublicKey, Integer>>> getValidatorIndices(
      final Collection<BLSPublicKey> publicKeys) {
    return lookup(
        publicKeys,
        validatorApiChannel::getValidatorIndicesByXmssKey,
        validatorApiChannel::getValidatorIndices);
  }

  /** As {@link ValidatorApiChannel#getValidatorStatuses}, finding PQ validators too. */
  public SafeFuture<Optional<Map<BLSPublicKey, StateValidatorData>>> getValidatorStatuses(
      final Collection<BLSPublicKey> publicKeys) {
    return lookup(
        publicKeys,
        validatorApiChannel::getValidatorStatusesByXmssKey,
        validatorApiChannel::getValidatorStatuses);
  }

  private <T> SafeFuture<Optional<Map<BLSPublicKey, T>>> lookup(
      final Collection<BLSPublicKey> publicKeys,
      final Function<Collection<Bytes32>, SafeFuture<Optional<Map<Bytes32, T>>>> lookupByXmssKey,
      final Function<Collection<BLSPublicKey>, SafeFuture<Optional<Map<BLSPublicKey, T>>>>
          lookupByBlsKey) {
    final Map<Bytes32, BLSPublicKey> publicKeysByXmssKey = new HashMap<>();
    publicKeys.forEach(
        publicKey ->
            validatorLookup
                .apply(publicKey)
                .flatMap(Validator::getXmssSigner)
                .ifPresent(
                    signer -> publicKeysByXmssKey.put(signer.getPublicKey().toBytes(), publicKey)));
    if (publicKeysByXmssKey.isEmpty()) {
      return lookupByBlsKey.apply(publicKeys);
    }
    return attempt(lookupByXmssKey.apply(publicKeysByXmssKey.keySet()))
        .thenCompose(
            maybeFoundByXmssKey -> {
              final Map<BLSPublicKey, T> found = new HashMap<>();
              maybeFoundByXmssKey.ifPresent(
                  foundByXmssKey ->
                      foundByXmssKey.forEach(
                          (xmssKey, value) -> {
                            final BLSPublicKey publicKey = publicKeysByXmssKey.get(xmssKey);
                            if (publicKey != null) {
                              found.put(publicKey, value);
                            }
                          }));
              final Set<BLSPublicKey> remaining =
                  publicKeys.stream()
                      .filter(publicKey -> !found.containsKey(publicKey))
                      .collect(Collectors.toSet());
              if (remaining.isEmpty()) {
                return SafeFuture.completedFuture(Optional.of(found));
              }
              if (maybeFoundByXmssKey.isEmpty()) {
                return lookupByBlsKey.apply(remaining);
              }
              return attempt(lookupByBlsKey.apply(remaining))
                  .thenApply(
                      maybeFoundByBlsKey -> {
                        maybeFoundByBlsKey.ifPresent(found::putAll);
                        return Optional.of(found);
                      });
            });
  }

  private static <T> SafeFuture<Optional<T>> attempt(final SafeFuture<Optional<T>> request) {
    return request.exceptionally(
        error -> {
          LOG.debug("Validator lookup failed", error);
          return Optional.empty();
        });
  }
}
