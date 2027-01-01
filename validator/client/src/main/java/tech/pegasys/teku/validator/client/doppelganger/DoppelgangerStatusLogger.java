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

import static tech.pegasys.teku.infrastructure.logging.StatusLogger.STATUS_LOG;

import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

public final class DoppelgangerStatusLogger {
  private static final Logger LOG = STATUS_LOG.getLogger();
  private static final String PREFIX = "Doppelganger detection: ";
  private static final int KEY_LIMIT = 10;
  public static final DoppelgangerStatusLogger DOPPELGANGER_LOG = new DoppelgangerStatusLogger();

  private DoppelgangerStatusLogger() {}

  CheckStatusReporter watch() {
    return new CheckStatusReporter("loaded validators");
  }

  CheckStatusReporter importCheck() {
    return new CheckStatusReporter("Key Manager import checks");
  }

  void importStarted(final Set<BLSPublicKey> keys) {
    LOG.info(PREFIX + "Starting Key Manager import checks. Keys to check: {}.", keys.size());
  }

  void importFinished(
      final Set<BLSPublicKey> cleared,
      final Set<BLSPublicKey> pending,
      final Set<BLSPublicKey> detected) {
    LOG.info(
        PREFIX
            + "Initial Key Manager import check finished. Cleared to start performing duties: {}."
            + " Still waiting for clearance: {}. Recent validator activity detected: {}.",
        cleared.size(),
        pending.size(),
        detected.size());
    if (!pending.isEmpty()) {
      LOG.warn(
          PREFIX
              + "These imported keys cannot perform duties yet. Checks will continue in the background: {}",
          formatKeys(pending));
    }
  }

  public void importedDuplicates(final Collection<BLSPublicKey> keys) {
    LOG.error(
        PREFIX
            + "Detected recent validator activity for Key Manager keys: {}."
            + " These keys will not perform duties. This alert does not trigger a shutdown.",
        formatKeys(keys));
  }

  public void configuredDuplicates(final Collection<BLSPublicKey> keys) {
    LOG.fatal(
        PREFIX
            + "Detected recent validator activity for configured keys: {}."
            + " Shutting down Teku to prevent duplicate signing.",
        formatKeys(keys));
  }

  void cleared(final Set<BLSPublicKey> keys) {
    LOG.info(
        PREFIX + "Validators cleared to start performing duties: {}. Keys: {}.",
        keys.size(),
        formatKeys(keys));
  }

  void polling(final UInt64 epoch, final int count) {
    LOG.debug(
        PREFIX + "Checking validator activity in epoch {}. Indices to check: {}.", epoch, count);
  }

  void pollFailed(final Throwable error) {
    LOG.error(PREFIX + "Unexpected error while checking validators.", error);
  }

  private static String formatKeys(final Collection<BLSPublicKey> keys) {
    final String abbreviated =
        keys.stream()
            .map(BLSPublicKey::toAbbreviatedString)
            .sorted()
            .limit(KEY_LIMIT)
            .collect(Collectors.joining(", "));
    return keys.size() > KEY_LIMIT
        ? abbreviated + " (+" + (keys.size() - KEY_LIMIT) + " more)"
        : abbreviated;
  }

  private record PendingSummary(long cleared, int pending, int waitingForIndex) {}

  static class CheckStatusReporter {
    private final String subject;
    private PendingSummary previousStatus;
    private boolean unavailable;

    CheckStatusReporter(final String subject) {
      this.subject = subject;
    }

    void reportPendingValidators(
        final long clearedValidatorCount,
        final Set<BLSPublicKey> pendingValidatorKeys,
        final Set<BLSPublicKey> pendingKeysWithKnownIndices) {
      final PendingSummary summary =
          new PendingSummary(
              clearedValidatorCount,
              pendingValidatorKeys.size(),
              pendingValidatorKeys.size() - pendingKeysWithKnownIndices.size());
      if (summary.equals(previousStatus)) {
        return;
      }
      previousStatus = summary;
      if (pendingValidatorKeys.isEmpty()) {
        return;
      }
      if (clearedValidatorCount == 0) {
        LOG.warn(
            PREFIX
                + "No loaded validators are cleared to start performing duties."
                + " Still waiting for clearance: {}.",
            pendingValidatorKeys.size());
      } else {
        LOG.info(
            PREFIX + "Cleared to start performing duties: {}. Still waiting for clearance: {}.",
            clearedValidatorCount,
            pendingValidatorKeys.size());
      }
      if (summary.waitingForIndex() > 0) {
        final Set<BLSPublicKey> waiting = new HashSet<>(pendingValidatorKeys);
        waiting.removeAll(pendingKeysWithKnownIndices);
        LOG.info(
            PREFIX
                + "Waiting for the beacon node to report validator indices. Affected keys ({}): {}",
            waiting.size(),
            formatKeys(waiting));
      }
    }

    void reportBeaconNodeDataAvailability(final Optional<String> reason) {
      if (reason.isPresent() && !unavailable) {
        LOG.warn(
            PREFIX
                + "Beacon node data is unavailable for {}. Keys still being checked cannot perform duties. Reason: {}",
            subject,
            reason.orElseThrow());
      } else if (reason.isEmpty() && unavailable) {
        LOG.info(PREFIX + "Beacon node data is available again for {}.", subject);
      }
      unavailable = reason.isPresent();
    }
  }
}
