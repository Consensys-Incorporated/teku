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

import static java.util.stream.Collectors.joining;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntCollection;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.api.ValidatorTimingChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.xmss.XmssPublicKey;

public class ValidatorIndexProvider {

  private static final Logger LOG = LogManager.getLogger();
  public static final Duration RETRY_DELAY = Duration.ofSeconds(5);
  private final OwnedValidators ownedValidators;
  private final ValidatorApiChannel validatorApiChannel;
  private final AsyncRunner asyncRunner;
  private final ValidatorTimingChannel validatorTimingChannel;
  private final Map<BLSPublicKey, Integer> validatorIndicesByPublicKey = new ConcurrentHashMap<>();
  private volatile Map<BLSPublicKey, Integer> xmssValidatorIndicesByPublicKey = Map.of();

  private final AtomicBoolean requestInProgress = new AtomicBoolean(false);
  private final AtomicBoolean lookupRequested = new AtomicBoolean(false);
  // Empty until a lookup has succeeded
  private volatile Set<BLSPublicKey> lastLookedUpPublicKeys = Set.of();
  private final SafeFuture<Void> firstSuccessfulRequest = new SafeFuture<>();

  public ValidatorIndexProvider(
      final OwnedValidators ownedValidators,
      final ValidatorApiChannel validatorApiChannel,
      final AsyncRunner asyncRunner,
      final ValidatorTimingChannel validatorTimingChannel) {
    this.ownedValidators = ownedValidators;
    this.validatorApiChannel = validatorApiChannel;
    this.asyncRunner = asyncRunner;
    this.validatorTimingChannel = validatorTimingChannel;
  }

  /**
   * Looks up the indices of all owned validators, including the known ones, so an index the beacon
   * node got wrong is corrected by a later lookup, and the duties loaded with it are reloaded. They
   * are also reloaded when validators added since the last lookup are found, as they were loaded
   * without them.
   *
   * <p>If a lookup is in progress, there is another after it, provided validators were added since
   * it started.
   */
  public void lookupValidators() {
    if (ownedValidators.hasNoValidators()) {
      return;
    }

    lookupRequested.set(true);
    if (!requestInProgress.compareAndSet(false, true)) {
      return;
    }
    // Reset before reading the keys, so a request from here on isn't lost: either its validators
    // are among the keys, or there is another lookup after this one
    lookupRequested.set(false);
    final Set<BLSPublicKey> publicKeys = Set.copyOf(ownedValidators.getPublicKeys());
    LOG.trace("Looking up {} validators", publicKeys.size());
    validatorApiChannel
        .getValidatorIndices(publicKeys)
        .thenCompose(
            maybeKnownValidators ->
                maybeKnownValidators
                    .map(
                        knownValidators ->
                            addPqValidators(knownValidators)
                                .thenAccept(
                                    allKnownValidators -> {
                                      updateValidatorIndices(allKnownValidators, publicKeys);
                                      firstSuccessfulRequest.complete(null);
                                    }))
                    .orElseGet(
                        () ->
                            SafeFuture.failedFuture(
                                new NodeDataUnavailableException(
                                    "Beacon node returned no validator index data"))))
        .orTimeout(30, TimeUnit.SECONDS)
        .whenComplete((result, error) -> requestInProgress.set(false))
        .finish(
            () -> {
              if (lookupRequested.get()
                  && !publicKeys.containsAll(ownedValidators.getPublicKeys())) {
                lookupValidators();
              }
            },
            error -> {
              LOG.warn("Failed to load validator indices. Retrying.", error);
              asyncRunner.runAfterDelay(this::lookupValidators, RETRY_DELAY).finishError(LOG);
            });
  }

  /**
   * A PQ registry holds validators' XMSS keys rather than their BLS keys, so validators are also
   * looked up by their XMSS keys; before Izar, the beacon node finds those registered for it. The
   * indices of validators the BLS lookup did not find are kept by BLS key, which identifies
   * validators in this client.
   */
  private SafeFuture<Map<BLSPublicKey, Integer>> addPqValidators(
      final Map<BLSPublicKey, Integer> knownValidators) {
    final Map<XmssPublicKey, BLSPublicKey> publicKeysByXmssKey = new HashMap<>();
    ownedValidators
        .getValidators()
        .forEach(
            validator ->
                validator
                    .getPqKeys()
                    .ifPresent(
                        pqKeys ->
                            publicKeysByXmssKey.put(
                                pqKeys.xmssSigner().getPublicKey(), validator.getPublicKey())));
    if (publicKeysByXmssKey.isEmpty()) {
      return SafeFuture.completedFuture(knownValidators);
    }
    return validatorApiChannel
        .getValidatorIndicesByXmssKey(publicKeysByXmssKey.keySet())
        .thenApply(
            maybePqValidators -> {
              final Map<BLSPublicKey, Integer> allKnownValidators = new HashMap<>(knownValidators);
              final Map<BLSPublicKey, Integer> xmssIndices = new HashMap<>();
              maybePqValidators.ifPresent(
                  pqValidators ->
                      pqValidators.forEach(
                          (xmssKey, index) -> {
                            final BLSPublicKey publicKey = publicKeysByXmssKey.get(xmssKey);
                            xmssIndices.put(publicKey, index);
                            allKnownValidators.putIfAbsent(publicKey, index);
                          }));
              xmssValidatorIndicesByPublicKey = xmssIndices;
              return allKnownValidators;
            });
  }

  private void updateValidatorIndices(
      final Map<BLSPublicKey, Integer> knownValidators,
      final Set<BLSPublicKey> lookedUpPublicKeys) {
    final Map<BLSPublicKey, Integer> newIndices = new HashMap<>();
    final AtomicBoolean correctedIndex = new AtomicBoolean(false);
    knownValidators.forEach(
        (publicKey, index) -> {
          final Integer previousIndex = validatorIndicesByPublicKey.put(publicKey, index);
          if (previousIndex == null) {
            newIndices.put(publicKey, index);
          } else if (!previousIndex.equals(index)) {
            correctedIndex.set(true);
            LOG.warn(
                "Validator {} had a wrong cached index {}, updated it to {} as returned by the beacon node",
                publicKey,
                previousIndex,
                index);
          }
        });
    final Set<BLSPublicKey> previouslyLookedUp = lastLookedUpPublicKeys;
    lastLookedUpPublicKeys = lookedUpPublicKeys;
    final boolean foundAddedValidators =
        !previouslyLookedUp.isEmpty() && !previouslyLookedUp.containsAll(newIndices.keySet());
    if (correctedIndex.get() || foundAddedValidators) {
      // The duties already loaded were requested with the wrong index, or without the validators
      // added since, so reload them all
      validatorTimingChannel.onValidatorsAdded();
    }
    if (!newIndices.isEmpty()) {
      LOG.debug(
          "Discovered new indices for validators: {}",
          () ->
              newIndices.entrySet().stream()
                  .map(entry -> entry.getKey().toString() + "=" + entry.getValue())
                  .collect(joining(", ")));
    }
  }

  public Optional<BLSPublicKey> getPublicKey(final Integer index) {
    return validatorIndicesByPublicKey.entrySet().stream()
        .filter(entry -> entry.getValue().equals(index))
        .findFirst()
        .map(Map.Entry::getKey);
  }

  /**
   * The validator whose XMSS key the beacon node has at {@code index}. Another owned validator may
   * hold the index by its BLS key before Izar.
   */
  public Optional<BLSPublicKey> getXmssValidatorPublicKey(final Integer index) {
    return xmssValidatorIndicesByPublicKey.entrySet().stream()
        .filter(entry -> entry.getValue().equals(index))
        .findFirst()
        .map(Map.Entry::getKey);
  }

  public boolean containsPublicKey(final BLSPublicKey publicKey) {
    return validatorIndicesByPublicKey.containsKey(publicKey);
  }

  public SafeFuture<IntCollection> getValidatorIndices() {
    // Wait for at least one successful load of validator indices before attempting to read
    return firstSuccessfulRequest.thenApply(
        __ ->
            IntArrayList.toList(
                ownedValidators.getValidators().stream()
                    .map(Validator::getPublicKey)
                    .filter(validatorIndicesByPublicKey::containsKey)
                    .mapToInt(validatorIndicesByPublicKey::get)
                    // A BLS key and an XMSS key may name the same validator
                    .distinct()));
  }

  public SafeFuture<Map<BLSPublicKey, Integer>> getValidatorIndicesByPublicKey() {
    // Wait for at least one successful load of validator indices before attempting to read
    return firstSuccessfulRequest.thenApply(
        __ ->
            ownedValidators.getValidators().stream()
                .map(Validator::getPublicKey)
                .filter(validatorIndicesByPublicKey::containsKey)
                .collect(Collectors.toMap(Function.identity(), validatorIndicesByPublicKey::get)));
  }
}
