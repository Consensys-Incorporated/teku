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

package tech.pegasys.teku.validator.client.doppelganger;

import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.validator.client.doppelganger.DoppelgangerStatusLogger.DOPPELGANGER_LOG;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import tech.pegasys.teku.api.migrated.ValidatorLivenessAtEpoch;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.Cancellable;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.genesis.GenesisData;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.beaconnode.GenesisDataProvider;
import tech.pegasys.teku.validator.client.NodeDataUnavailableException;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.validator.client.slashingriskactions.SlashingRiskAction;

public class DoppelgangerDetector {

  private final AsyncRunner asyncRunner;
  private final ValidatorApiChannel validatorApiChannel;
  private final Spec spec;
  private final TimeProvider timeProvider;
  private final GenesisDataProvider genesisDataProvider;
  private final Duration pollDelay;
  private final int observationWindowEpochs;
  private final Map<Validator, ValidatorCheck> validatorChecks = new ConcurrentHashMap<>();
  private final Set<BLSPublicKey> importsBeingRegistered = ConcurrentHashMap.newKeySet();

  private enum CheckStatus {
    PENDING,
    CLEARED,
    DETECTED
  }

  private record ValidatorCheck(CheckStatus status, Optional<SlashingRiskAction> importAction) {
    ValidatorCheck withStatus(final CheckStatus status) {
      return new ValidatorCheck(status, importAction);
    }
  }

  private record InactivityObservation(
      UInt64 validatorIndex, UInt64 firstObservedEpoch, UInt64 lastObservedEpoch) {
    boolean canContinueAt(final UInt64 validatorIndex, final UInt64 epoch) {
      return this.validatorIndex.equals(validatorIndex)
          && epoch.isGreaterThanOrEqualTo(lastObservedEpoch)
          && epoch.minus(lastObservedEpoch).isLessThanOrEqualTo(UInt64.ONE);
    }
  }

  private record EpochLiveness(
      Set<UInt64> reportedIndices, Set<UInt64> liveIndices, Optional<String> unavailableReason) {}

  private record LivenessPollResult(
      UInt64 currentEpoch,
      Map<BLSPublicKey, UInt64> inactiveIndicesByKey,
      Set<BLSPublicKey> recentlyActiveKeys,
      Optional<String> unavailableReason) {
    static LivenessPollResult unavailable(final String reason) {
      return new LivenessPollResult(UInt64.ZERO, Map.of(), Set.of(), Optional.of(reason));
    }
  }

  private static final ValidatorCheck UNCHECKED =
      new ValidatorCheck(CheckStatus.PENDING, Optional.empty());

  public DoppelgangerDetector(
      final AsyncRunner asyncRunner,
      final ValidatorApiChannel validatorApiChannel,
      final Spec spec,
      final TimeProvider timeProvider,
      final GenesisDataProvider genesisDataProvider,
      final Duration pollDelay,
      final int observationWindowEpochs) {
    this.asyncRunner = asyncRunner;
    this.validatorApiChannel = validatorApiChannel;
    this.spec = spec;
    this.timeProvider = timeProvider;
    this.genesisDataProvider = genesisDataProvider;
    this.pollDelay = pollDelay;
    this.observationWindowEpochs = observationWindowEpochs;
  }

  public record DetectionResult(Set<BLSPublicKey> clearedKeys, Set<BLSPublicKey> detectedKeys) {
    public DetectionResult(
        final Set<BLSPublicKey> clearedKeys, final Set<BLSPublicKey> detectedKeys) {
      this.clearedKeys = Set.copyOf(clearedKeys);
      this.detectedKeys = Set.copyOf(detectedKeys);
    }
  }

  public boolean isCleared(final Validator validator) {
    return getValidatorCheck(validator).status() == CheckStatus.CLEARED;
  }

  public int getPendingValidatorCount(final OwnedValidators validators) {
    return Math.toIntExact(
        validators.getValidators().stream().filter(this::isPendingDetection).count());
  }

  public void addImportedValidator(
      final BLSPublicKey publicKey,
      final SlashingRiskAction importAction,
      final boolean clearedForDuties,
      final Supplier<Optional<Validator>> addValidator) {
    checkState(importsBeingRegistered.add(publicKey), "Validator import already being registered");
    try {
      addValidator
          .get()
          .ifPresent(
              validator ->
                  validatorChecks.put(
                      validator,
                      new ValidatorCheck(
                          clearedForDuties ? CheckStatus.CLEARED : CheckStatus.PENDING,
                          Optional.of(importAction))));
    } finally {
      importsBeingRegistered.remove(publicKey);
    }
  }

  /**
   * Starts background checks for validators loaded at startup and for Keymanager imports added
   * without clearance.
   */
  public Cancellable watchLoadedValidators(
      final OwnedValidators validators,
      final Predicate<BLSPublicKey> hasKnownIndex,
      final SlashingRiskAction defaultDuplicateAction,
      final Runnable onValidatorsCleared) {
    return new DoppelgangerDetectionTask(
        validators, hasKnownIndex, defaultDuplicateAction, onValidatorsCleared);
  }

  private class DoppelgangerDetectionTask implements Cancellable {
    private final OwnedValidators validators;
    private final Predicate<BLSPublicKey> hasKnownIndex;
    private final SlashingRiskAction defaultSlashingRiskAction;
    private final Runnable onValidatorsCleared;
    private final Map<Validator, InactivityObservation> inactivityObservations = new HashMap<>();
    private final DoppelgangerStatusLogger.CheckStatusReporter statusLog = DOPPELGANGER_LOG.watch();
    private final Cancellable pendingValidatorCheckTask;

    DoppelgangerDetectionTask(
        final OwnedValidators validators,
        final Predicate<BLSPublicKey> hasKnownIndex,
        final SlashingRiskAction defaultSlashingRiskAction,
        final Runnable onValidatorsCleared) {
      this.validators = validators;
      this.hasKnownIndex = hasKnownIndex;
      this.defaultSlashingRiskAction = defaultSlashingRiskAction;
      this.onValidatorsCleared = onValidatorsCleared;
      this.pendingValidatorCheckTask =
          asyncRunner.runWithFixedDelay(
              this::checkPendingValidators, pollDelay, pollDelay, DOPPELGANGER_LOG::pollFailed);
    }

    @Override
    public void cancel() {
      pendingValidatorCheckTask.cancel();
    }

    @Override
    public boolean isCancelled() {
      return pendingValidatorCheckTask.isCancelled();
    }

    private SafeFuture<Void> checkPendingValidators() {
      validatorChecks.keySet().removeIf(validator -> !isCurrentRegistration(validators, validator));
      final Map<BLSPublicKey, Validator> pendingValidatorsByKey = new HashMap<>();
      final Set<BLSPublicKey> keysWithKnownIndices = new HashSet<>();
      int clearedValidatorCount = 0;
      for (final Validator validator : validators.getValidators()) {
        final BLSPublicKey publicKey = validator.getPublicKey();
        final boolean registrationInProgress = importsBeingRegistered.contains(publicKey);
        final CheckStatus status = getValidatorCheck(validator).status();
        if (status == CheckStatus.CLEARED) {
          clearedValidatorCount++;
        } else if (!registrationInProgress && status == CheckStatus.PENDING) {
          pendingValidatorsByKey.put(publicKey, validator);
          if (hasKnownIndex.test(publicKey)) {
            keysWithKnownIndices.add(publicKey);
          }
        }
      }
      inactivityObservations
          .keySet()
          .removeIf(
              validator ->
                  !keysWithKnownIndices.contains(validator.getPublicKey())
                      || !validator.equals(pendingValidatorsByKey.get(validator.getPublicKey())));
      statusLog.reportPendingValidators(
          clearedValidatorCount, pendingValidatorsByKey.keySet(), keysWithKnownIndices);
      return keysWithKnownIndices.isEmpty()
          ? SafeFuture.COMPLETE
          : pollValidatorLiveness(keysWithKnownIndices)
              .thenAccept(
                  pollResult ->
                      applyLivenessResult(
                          pendingValidatorsByKey, keysWithKnownIndices, pollResult));
    }

    private void applyLivenessResult(
        final Map<BLSPublicKey, Validator> pendingValidatorsByKey,
        final Set<BLSPublicKey> polledKeys,
        final LivenessPollResult pollResult) {
      if (isCancelled()) {
        return;
      }
      statusLog.reportBeaconNodeDataAvailability(pollResult.unavailableReason());
      final Map<SlashingRiskAction, List<BLSPublicKey>> duplicateKeysByAction = new HashMap<>();
      for (final BLSPublicKey publicKey : pollResult.recentlyActiveKeys()) {
        final Validator validator = pendingValidatorsByKey.get(publicKey);
        if (isCurrentRegistration(validators, validator) && isPendingDetection(validator)) {
          final ValidatorCheck check = getValidatorCheck(validator);
          validatorChecks.put(validator, check.withStatus(CheckStatus.DETECTED));
          inactivityObservations.remove(validator);
          duplicateKeysByAction
              .computeIfAbsent(
                  check.importAction().orElse(defaultSlashingRiskAction), __ -> new ArrayList<>())
              .add(publicKey);
        }
      }
      final List<BLSPublicKey> defaultDuplicateKeys =
          duplicateKeysByAction.remove(defaultSlashingRiskAction);
      try {
        duplicateKeysByAction.forEach(SlashingRiskAction::perform);
      } finally {
        if (defaultDuplicateKeys != null) {
          defaultSlashingRiskAction.perform(defaultDuplicateKeys);
        }
      }

      final Set<BLSPublicKey> clearedKeys = new HashSet<>();
      for (final BLSPublicKey publicKey : polledKeys) {
        final Validator validator = pendingValidatorsByKey.get(publicKey);
        if (isCurrentRegistration(validators, validator)
            && isPendingDetection(validator)
            && recordInactivityAndCheckWindow(
                inactivityObservations,
                validator,
                pollResult.inactiveIndicesByKey().get(publicKey),
                pollResult.currentEpoch())) {
          validatorChecks.put(
              validator, getValidatorCheck(validator).withStatus(CheckStatus.CLEARED));
          inactivityObservations.remove(validator);
          clearedKeys.add(publicKey);
        }
      }
      if (!clearedKeys.isEmpty()) {
        DOPPELGANGER_LOG.cleared(clearedKeys);
        onValidatorsCleared.run();
      }
    }
  }

  /** Checks one batch of Key Manager keys before they are added to the loaded validator set. */
  public SafeFuture<DetectionResult> checkKeyManagerImport(final Set<BLSPublicKey> importedKeys) {
    if (importedKeys.isEmpty()) {
      return SafeFuture.completedFuture(new DetectionResult(Set.of(), Set.of()));
    }
    return new KeyManagerImportDetectionTask(importedKeys).start();
  }

  private class KeyManagerImportDetectionTask {
    private final Set<BLSPublicKey> importedKeys;
    private final SafeFuture<DetectionResult> result = new SafeFuture<>();
    private final Map<BLSPublicKey, InactivityObservation> inactivityObservations = new HashMap<>();
    private final Set<BLSPublicKey> detectedKeys = new HashSet<>();
    private final DoppelgangerStatusLogger.CheckStatusReporter statusLog =
        DOPPELGANGER_LOG.importCheck();
    private Optional<UInt64> importWindowStartEpoch = Optional.empty();
    private Cancellable importedKeyCheckTask;

    KeyManagerImportDetectionTask(final Set<BLSPublicKey> importedKeys) {
      this.importedKeys = Set.copyOf(importedKeys);
    }

    SafeFuture<DetectionResult> start() {
      DOPPELGANGER_LOG.importStarted(importedKeys);
      importedKeyCheckTask =
          asyncRunner.runWithFixedDelay(
              this::checkImportedKeys, pollDelay, pollDelay, this::failImportCheck);
      return result;
    }

    private void failImportCheck(final Throwable error) {
      importedKeyCheckTask.cancel();
      result.completeExceptionally(error);
    }

    private SafeFuture<Void> checkImportedKeys() {
      final Set<BLSPublicKey> remainingKeys = new HashSet<>(importedKeys);
      remainingKeys.removeAll(detectedKeys);
      return pollValidatorLiveness(remainingKeys)
          .thenAccept(
              pollResult -> {
                statusLog.reportBeaconNodeDataAvailability(pollResult.unavailableReason());
                detectedKeys.addAll(pollResult.recentlyActiveKeys());
                remainingKeys.removeAll(detectedKeys);
                if (pollResult.unavailableReason().isPresent()) {
                  importWindowStartEpoch = Optional.empty();
                } else if (importWindowStartEpoch.isEmpty()
                    || pollResult.currentEpoch().isLessThan(importWindowStartEpoch.orElseThrow())) {
                  importWindowStartEpoch = Optional.of(pollResult.currentEpoch());
                }
                final Set<BLSPublicKey> clearedKeys =
                    remainingKeys.stream()
                        .filter(
                            publicKey ->
                                recordInactivityAndCheckWindow(
                                    inactivityObservations,
                                    publicKey,
                                    pollResult.inactiveIndicesByKey().get(publicKey),
                                    pollResult.currentEpoch()))
                        .collect(Collectors.toSet());
                if (remainingKeys.isEmpty()
                    || importWindowStartEpoch
                        .filter(
                            startEpoch ->
                                pollResult
                                    .currentEpoch()
                                    .minus(startEpoch)
                                    .isGreaterThanOrEqualTo(observationWindowEpochs))
                        .isPresent()) {
                  final Set<BLSPublicKey> pendingKeys = new HashSet<>(remainingKeys);
                  pendingKeys.removeAll(clearedKeys);
                  DOPPELGANGER_LOG.importFinished(clearedKeys, pendingKeys, detectedKeys);
                  importedKeyCheckTask.cancel();
                  result.complete(new DetectionResult(clearedKeys, detectedKeys));
                }
              });
    }
  }

  private <K> boolean recordInactivityAndCheckWindow(
      final Map<K, InactivityObservation> inactivityObservations,
      final K observationKey,
      final UInt64 inactiveValidatorIndex,
      final UInt64 currentEpoch) {
    if (inactiveValidatorIndex == null) {
      inactivityObservations.remove(observationKey);
      return false;
    }
    final InactivityObservation previousObservation = inactivityObservations.get(observationKey);
    final UInt64 firstObservedEpoch =
        previousObservation != null
                && previousObservation.canContinueAt(inactiveValidatorIndex, currentEpoch)
            ? previousObservation.firstObservedEpoch()
            : currentEpoch;
    inactivityObservations.put(
        observationKey,
        new InactivityObservation(inactiveValidatorIndex, firstObservedEpoch, currentEpoch));
    return currentEpoch.minus(firstObservedEpoch).isGreaterThanOrEqualTo(observationWindowEpochs);
  }

  private SafeFuture<LivenessPollResult> pollValidatorLiveness(final Set<BLSPublicKey> publicKeys) {
    return SafeFuture.of(() -> genesisDataProvider.getGenesisData().getNow(null))
        .thenCompose(
            (final GenesisData genesis) -> {
              if (genesis == null) {
                return SafeFuture.completedFuture(
                    LivenessPollResult.unavailable("Waiting for beacon node genesis data"));
              }
              final UInt64 currentEpoch =
                  spec.computeEpochAtSlot(
                      spec.getCurrentSlot(
                          timeProvider.getTimeInSeconds(), genesis.getGenesisTime()));
              return SafeFuture.of(() -> validatorApiChannel.getValidatorIndices(publicKeys))
                  .orTimeout(asyncRunner, pollDelay)
                  .thenCompose(
                      maybeIndicesByKey ->
                          checkCurrentAndPreviousEpochLiveness(
                              currentEpoch,
                              maybeIndicesByKey
                                  .orElseThrow(
                                      () ->
                                          new NodeDataUnavailableException(
                                              "Beacon node returned no validator index data"))
                                  .entrySet()
                                  .stream()
                                  .filter(entry -> publicKeys.contains(entry.getKey()))
                                  .collect(
                                      Collectors.toMap(
                                          Map.Entry::getKey,
                                          entry -> UInt64.valueOf(entry.getValue())))));
            })
        .exceptionally(error -> LivenessPollResult.unavailable(errorMessage(error)));
  }

  private SafeFuture<LivenessPollResult> checkCurrentAndPreviousEpochLiveness(
      final UInt64 currentEpoch, final Map<BLSPublicKey, UInt64> validatorIndicesByKey) {
    DOPPELGANGER_LOG.polling(currentEpoch, validatorIndicesByKey.size());
    if (validatorIndicesByKey.isEmpty()) {
      return SafeFuture.completedFuture(
          new LivenessPollResult(currentEpoch, Map.of(), Set.of(), Optional.empty()));
    }
    final Set<UInt64> requestedValidatorIndices = Set.copyOf(validatorIndicesByKey.values());
    final SafeFuture<EpochLiveness> currentEpochRequest =
        fetchEpochLiveness(currentEpoch, requestedValidatorIndices);
    final SafeFuture<EpochLiveness> previousEpochRequest =
        currentEpoch.isZero()
            ? currentEpochRequest
            : fetchEpochLiveness(currentEpoch.minus(UInt64.ONE), requestedValidatorIndices);
    return currentEpochRequest.thenCombine(
        previousEpochRequest,
        (currentLiveness, previousLiveness) -> {
          final Map<BLSPublicKey, UInt64> inactiveIndicesByKey = new HashMap<>();
          final Set<BLSPublicKey> recentlyActiveKeys = new HashSet<>();
          validatorIndicesByKey.forEach(
              (publicKey, validatorIndex) -> {
                if (currentLiveness.liveIndices().contains(validatorIndex)
                    || previousLiveness.liveIndices().contains(validatorIndex)) {
                  recentlyActiveKeys.add(publicKey);
                } else if (currentLiveness.reportedIndices().contains(validatorIndex)
                    && previousLiveness.reportedIndices().contains(validatorIndex)) {
                  inactiveIndicesByKey.put(publicKey, validatorIndex);
                }
              });
          return new LivenessPollResult(
              currentEpoch,
              inactiveIndicesByKey,
              recentlyActiveKeys,
              currentLiveness.unavailableReason().or(previousLiveness::unavailableReason));
        });
  }

  private SafeFuture<EpochLiveness> fetchEpochLiveness(
      final UInt64 epoch, final Set<UInt64> requestedValidatorIndices) {
    return validatorApiChannel
        .getValidatorsLiveness(List.copyOf(requestedValidatorIndices), epoch)
        .orTimeout(asyncRunner, pollDelay)
        .thenApply(
            livenessResponse -> {
              final Set<UInt64> reportedIndices = new HashSet<>();
              final Set<UInt64> liveIndices = new HashSet<>();
              for (final ValidatorLivenessAtEpoch entry : livenessResponse.orElseGet(List::of)) {
                if (requestedValidatorIndices.contains(entry.index())) {
                  reportedIndices.add(entry.index());
                  if (entry.isLive()) {
                    liveIndices.add(entry.index());
                  }
                }
              }
              return new EpochLiveness(
                  reportedIndices,
                  liveIndices,
                  reportedIndices.isEmpty()
                      ? Optional.of(
                          "Beacon node returned no liveness for the requested validators at epoch "
                              + epoch)
                      : Optional.empty());
            })
        .exceptionally(
            error ->
                new EpochLiveness(
                    Set.of(),
                    Set.of(),
                    Optional.of(
                        "Unable to get validator liveness at epoch "
                            + epoch
                            + ": "
                            + errorMessage(error))));
  }

  private String errorMessage(final Throwable error) {
    return ExceptionUtil.hasCause(error, TimeoutException.class)
        ? "Request timed out"
        : ExceptionUtil.getRootCauseMessage(error);
  }

  private boolean isPendingDetection(final Validator validator) {
    return getValidatorCheck(validator).status() == CheckStatus.PENDING;
  }

  private ValidatorCheck getValidatorCheck(final Validator validator) {
    return validatorChecks.getOrDefault(validator, UNCHECKED);
  }

  private boolean isCurrentRegistration(
      final OwnedValidators validators, final Validator validator) {
    return validators.getValidator(validator.getPublicKey()).filter(validator::equals).isPresent();
  }
}
