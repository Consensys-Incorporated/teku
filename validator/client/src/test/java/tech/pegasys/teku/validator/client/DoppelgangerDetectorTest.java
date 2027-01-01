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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.logging.StatusLogger.STATUS_LOG;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.api.migrated.ValidatorLivenessAtEpoch;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.Cancellable;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.genesis.GenesisData;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.beaconnode.GenesisDataProvider;
import tech.pegasys.teku.validator.client.doppelganger.DoppelgangerDetector;
import tech.pegasys.teku.validator.client.doppelganger.DoppelgangerDetector.DetectionResult;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.validator.client.slashingriskactions.SlashingRiskAction;

class DoppelgangerDetectorTest {
  private static final Duration POLL_DELAY = Duration.ofSeconds(2);
  private static final UInt64 TWO = UInt64.valueOf(2);
  private static final GenesisData GENESIS_DATA = new GenesisData(UInt64.ZERO, Bytes32.ZERO);

  private final Spec spec = TestSpecFactory.createDefault();
  private final DataStructureUtil data = new DataStructureUtil(spec);
  private final StubTimeProvider time = StubTimeProvider.withTimeInSeconds(10);
  private final StubAsyncRunner runner = new StubAsyncRunner(time);
  private final Duration epochDuration =
      Duration.ofMillis(
          (long) spec.getGenesisSpecConfig().getSlotDurationMillis()
              * spec.getGenesisSpecConfig().getSlotsPerEpoch());
  private final ValidatorApiChannel api = mock(ValidatorApiChannel.class);
  private final GenesisDataProvider genesis = mock(GenesisDataProvider.class);
  private final OwnedValidators owned = new OwnedValidators();
  private final SlashingRiskAction shutdown = mock(SlashingRiskAction.class);
  private final Runnable refreshDuties = mock(Runnable.class);
  private final Map<BLSPublicKey, Integer> indices = new HashMap<>();
  private final Set<UInt64> active = new HashSet<>();
  private final Set<UInt64> omitLiveness = new HashSet<>();
  private final Validator first = newValidator();
  private final Validator second = newValidator();
  private final DoppelgangerDetector detector =
      new DoppelgangerDetector(runner, api, spec, time, genesis, POLL_DELAY, 2);
  private final LogCaptor log =
      LogCaptor.forLoggerName(STATUS_LOG.getLogger().getName(), Level.INFO);

  @BeforeEach
  void setUp() {
    when(genesis.getGenesisData()).thenReturn(SafeFuture.completedFuture(GENESIS_DATA));
    when(api.getValidatorIndices(any()))
        .thenAnswer(
            call -> {
              final Set<BLSPublicKey> keys = call.getArgument(0);
              return SafeFuture.completedFuture(
                  Optional.of(
                      indices.entrySet().stream()
                          .filter(entry -> keys.contains(entry.getKey()))
                          .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue))));
            });
    when(api.getValidatorsLiveness(any(), any()))
        .thenAnswer(
            call -> {
              final List<UInt64> requested = call.getArgument(0);
              return SafeFuture.completedFuture(
                  Optional.of(
                      requested.stream()
                          .filter(index -> !omitLiveness.contains(index))
                          .map(index -> new ValidatorLivenessAtEpoch(index, active.contains(index)))
                          .toList()));
            });
  }

  @AfterEach
  void tearDown() {
    log.close();
  }

  @Test
  void shouldClearIndexedKeysIndependentlyAndPickUpAnIndexFoundLater() {
    owned.addValidator(first);
    owned.addValidator(second);
    indices.put(first.getPublicKey(), 1);
    final OwnedValidators dutyKeys = owned.filteredView(detector::isCleared);
    watch();

    advance(POLL_DELAY);
    assertThat(dutyKeys.getValidators()).isEmpty();
    assertThat(detector.getPendingValidatorCount(owned)).isEqualTo(2);
    log.assertWarnLog(
        "Doppelganger detection: No loaded validators are cleared to start performing duties."
            + " Still waiting for clearance: 2.");
    log.assertInfoLog(
        "Doppelganger detection: Waiting for the beacon node to report validator indices."
            + " Affected keys (1):");
    advance(epochDuration);
    assertThat(dutyKeys.getValidators()).isEmpty();
    advance(epochDuration);
    assertThat(dutyKeys.getValidators()).containsExactly(first);
    verify(refreshDuties).run();

    indices.put(second.getPublicKey(), 2);
    advance(POLL_DELAY);
    assertThat(dutyKeys.getValidators()).containsExactly(first);
    log.assertInfoLog(
        "Doppelganger detection: Cleared to start performing duties: 1."
            + " Still waiting for clearance: 1.");
    verify(api).getValidatorIndices(Set.of(second.getPublicKey()));
    advance(epochDuration);
    assertThat(dutyKeys.getValidators()).containsExactly(first);
    advance(epochDuration);
    assertThat(dutyKeys.getValidators()).containsExactlyInAnyOrder(first, second);
    assertThat(detector.getPendingValidatorCount(owned)).isZero();
    verify(refreshDuties, times(2)).run();
    log.assertInfoLog("Doppelganger detection: Validators cleared to start performing duties: 1.");
  }

  @Test
  void shouldNotRequestLivenessForKeysWithoutAnIndexOrRepeatUnchangedStatusLogs() {
    owned.addValidator(first);
    final Cancellable watch = watch();
    advance(POLL_DELAY);
    advance(epochDuration);
    advance(epochDuration);
    assertThat(log.getWarnLogs()).hasSize(1);
    assertThat(detector.isCleared(first)).isFalse();
    verifyNoInteractions(api);

    watch.cancel();
    indices.put(first.getPublicKey(), 1);
    advance(epochDuration);
    verifyNoInteractions(api);
  }

  @Test
  void shouldResetOnlyTheKeyMissingLivenessAndRequireItsOwnWindow() {
    loadBoth();
    omitLiveness.add(TWO);
    watch();
    advance(POLL_DELAY);
    advance(epochDuration);
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isTrue();
    assertThat(detector.isCleared(second)).isFalse();

    omitLiveness.clear();
    advance(POLL_DELAY);
    advance(epochDuration);
    assertThat(detector.isCleared(second)).isFalse();
    advance(epochDuration);
    assertThat(detector.isCleared(second)).isTrue();
    verifyNoInteractions(shutdown);
  }

  @Test
  void shouldStartAFreshWindowAfterAnIndexChanges() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    watch();
    advance(POLL_DELAY);
    advance(epochDuration);
    indices.put(first.getPublicKey(), 2);
    advance(epochDuration);
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isFalse();
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isTrue();
  }

  @Test
  void shouldNotCountSkippedEpochsAsObservations() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    watch();
    advance(POLL_DELAY);
    advance(epochDuration.multipliedBy(4));
    assertThat(detector.isCleared(first)).isFalse();
    advance(epochDuration);
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isTrue();
  }

  @Test
  void shouldContinueWatchingAcrossAnOutageWithoutAdmittingTheKey() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    watch();
    advance(POLL_DELAY);
    omitLiveness.add(UInt64.ONE);
    advance(epochDuration);
    advance(epochDuration.multipliedBy(10));
    assertThat(detector.isCleared(first)).isFalse();
    log.assertWarnLog(
        "Doppelganger detection: Beacon node data is unavailable for loaded validators."
            + " Keys still being checked cannot perform duties.");
    assertThat(log.getWarnLogs()).hasSize(2);

    omitLiveness.clear();
    advance(POLL_DELAY);
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isFalse();
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isTrue();
    log.assertInfoLog("Doppelganger detection: Beacon node data is available again");
  }

  @Test
  void shouldUseShutdownActionForRecentActivityOnAConfiguredKey() {
    loadBoth();
    active.add(TWO);
    omitLiveness.add(UInt64.ONE);
    watch();
    advance(POLL_DELAY);

    verify(shutdown).perform(List.of(second.getPublicKey()));
    assertThat(detector.isCleared(second)).isFalse();
    assertThat(detector.getPendingValidatorCount(owned)).isEqualTo(1);
    advance(epochDuration);
    verify(shutdown).perform(List.of(second.getPublicKey()));
  }

  @Test
  void shouldDetectPreviousEpochActivityEvenIfCurrentEpochLivenessIsUnavailable() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    time.advanceTimeBy(epochDuration);
    when(api.getValidatorsLiveness(List.of(UInt64.ONE), UInt64.ONE))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(api.getValidatorsLiveness(List.of(UInt64.ONE), UInt64.ZERO))
        .thenReturn(
            SafeFuture.completedFuture(
                Optional.of(List.of(new ValidatorLivenessAtEpoch(UInt64.ONE, true)))));
    watch();

    advance(POLL_DELAY);

    verify(shutdown).perform(List.of(first.getPublicKey()));
    assertThat(detector.isCleared(first)).isFalse();
  }

  @Test
  void shouldUseAlertForAPendingImportAndNotStopOtherValidators() {
    final SlashingRiskAction alert = mock(SlashingRiskAction.class);
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    indices.put(second.getPublicKey(), 2);
    watch();
    detector.addImportedValidator(
        second.getPublicKey(),
        alert,
        false,
        () -> {
          owned.addValidator(second);
          advance(POLL_DELAY);
          verify(api, never())
              .getValidatorIndices(Set.of(first.getPublicKey(), second.getPublicKey()));
          return Optional.of(second);
        });
    active.add(TWO);

    advance(POLL_DELAY);
    verify(alert).perform(List.of(second.getPublicKey()));
    verifyNoInteractions(shutdown);
    advance(epochDuration);
    advance(epochDuration);
    assertThat(detector.isCleared(first)).isTrue();
    assertThat(detector.isCleared(second)).isFalse();
  }

  @Test
  void shouldAlertForImportedDuplicatesBeforeShuttingDownForConfiguredDuplicates() {
    final SlashingRiskAction importAlert = mock(SlashingRiskAction.class);
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    indices.put(second.getPublicKey(), 2);
    // With unordered HashMap dispatch, the shutdown action's bucket would be visited first.
    detector.addImportedValidator(
        second.getPublicKey(),
        new ActionWithFixedHashCode(importAlert, 1),
        false,
        () -> {
          owned.addValidator(second);
          return Optional.of(second);
        });
    active.addAll(Set.of(UInt64.ONE, TWO));
    detector.watchLoadedValidators(
        owned, indices::containsKey, new ActionWithFixedHashCode(shutdown, 0), refreshDuties);

    advance(POLL_DELAY);

    final InOrder actions = inOrder(importAlert, shutdown);
    actions.verify(importAlert).perform(List.of(second.getPublicKey()));
    actions.verify(shutdown).perform(List.of(first.getPublicKey()));
    assertThat(detector.getPendingValidatorCount(owned)).isZero();
    assertThat(detector.isCleared(first)).isFalse();
    assertThat(detector.isCleared(second)).isFalse();
  }

  @Test
  void shouldNotApplyAnInFlightResultToAReplacementRegistration() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    final SafeFuture<Optional<List<ValidatorLivenessAtEpoch>>> response = new SafeFuture<>();
    when(api.getValidatorsLiveness(List.of(UInt64.ONE), UInt64.ZERO)).thenReturn(response);
    watch();
    advance(POLL_DELAY);
    owned.removeValidator(first.getPublicKey());
    final Validator replacement =
        new Validator(first.getPublicKey(), mock(Signer.class), Optional::empty);
    owned.addValidator(replacement);
    response.complete(Optional.of(List.of(new ValidatorLivenessAtEpoch(UInt64.ONE, true))));

    verifyNoInteractions(shutdown);
    assertThat(detector.isCleared(replacement)).isFalse();
    assertThat(detector.getPendingValidatorCount(owned)).isEqualTo(1);
  }

  @Test
  void shouldIgnoreAnInFlightResultAfterTheWatcherIsCancelled() {
    owned.addValidator(first);
    indices.put(first.getPublicKey(), 1);
    final SafeFuture<Optional<List<ValidatorLivenessAtEpoch>>> response = new SafeFuture<>();
    when(api.getValidatorsLiveness(List.of(UInt64.ONE), UInt64.ZERO)).thenReturn(response);
    final Cancellable watcher = watch();
    advance(POLL_DELAY);

    watcher.cancel();
    response.complete(Optional.of(List.of(new ValidatorLivenessAtEpoch(UInt64.ONE, true))));

    verifyNoInteractions(shutdown, refreshDuties);
    assertThat(detector.isCleared(first)).isFalse();
  }

  @Test
  void shouldKeepImportOutOfRegistryUntilTheCheckCanReturnAnOutcome() {
    indices.put(first.getPublicKey(), 1);
    final SafeFuture<DetectionResult> result =
        detector.checkKeyManagerImport(Set.of(first.getPublicKey(), second.getPublicKey()));
    advance(POLL_DELAY);
    advance(epochDuration);
    assertThat(result).isNotDone();
    advance(epochDuration);
    assertThat(result)
        .isCompletedWithValue(new DetectionResult(Set.of(first.getPublicKey()), Set.of()));
    log.assertWarnLog(
        "Doppelganger detection: These imported keys cannot perform duties yet."
            + " Checks will continue in the background");
    assertThat(owned.getValidators()).isEmpty();
  }

  @Test
  void shouldReturnDetectedImportsWithoutWaitingWhenAllHaveRecentActivity() {
    indices.put(first.getPublicKey(), 1);
    active.add(UInt64.ONE);
    final SafeFuture<DetectionResult> result =
        detector.checkKeyManagerImport(Set.of(first.getPublicKey()));
    advance(POLL_DELAY);
    assertThat(result)
        .isCompletedWithValue(new DetectionResult(Set.of(), Set.of(first.getPublicKey())));
  }

  @Test
  void shouldNotReleaseAnImportDuringAProlongedBeaconNodeOutage() {
    indices.put(first.getPublicKey(), 1);
    final SafeFuture<GenesisData> pendingGenesis = new SafeFuture<>();
    when(genesis.getGenesisData()).thenReturn(pendingGenesis);
    final SafeFuture<DetectionResult> result =
        detector.checkKeyManagerImport(Set.of(first.getPublicKey()));
    advance(POLL_DELAY);
    advance(POLL_DELAY);
    advance(epochDuration.multipliedBy(10));
    assertThat(result).isNotDone();
    assertThat(pendingGenesis).isNotDone();
    assertThat(pendingGenesis.getNumberOfDependents()).isZero();
    verifyNoInteractions(api);
    log.assertWarnLog("Waiting for beacon node genesis data");

    pendingGenesis.complete(GENESIS_DATA);
    advance(POLL_DELAY);
    advance(epochDuration);
    assertThat(result).isNotDone();
    advance(epochDuration);
    assertThat(result)
        .isCompletedWithValue(new DetectionResult(Set.of(first.getPublicKey()), Set.of()));
  }

  private void loadBoth() {
    owned.addValidator(first);
    owned.addValidator(second);
    indices.put(first.getPublicKey(), 1);
    indices.put(second.getPublicKey(), 2);
  }

  private Cancellable watch() {
    return detector.watchLoadedValidators(owned, indices::containsKey, shutdown, refreshDuties);
  }

  private Validator newValidator() {
    return new Validator(data.randomPublicKey(), mock(Signer.class), Optional::empty);
  }

  private void advance(final Duration elapsed) {
    time.advanceTimeBy(elapsed);
    runner.executeDueActionsRepeatedly();
  }

  private record ActionWithFixedHashCode(SlashingRiskAction action, int fixedHashCode)
      implements SlashingRiskAction {
    @Override
    public int hashCode() {
      return fixedHashCode;
    }

    @Override
    public void perform(final List<BLSPublicKey> publicKeys) {
      action.perform(publicKeys);
    }
  }
}
