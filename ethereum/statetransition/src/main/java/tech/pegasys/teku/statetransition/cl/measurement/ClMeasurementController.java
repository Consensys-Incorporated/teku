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

package tech.pegasys.teku.statetransition.cl.measurement;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Sampling;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * Starts the CL object telemetry events, and the optional vote profiles, once the chain's genesis
 * is known, and the Orbit events at the first PQ slot; closes summaries open too long each slot,
 * and stops the events on shutdown.
 */
public class ClMeasurementController implements SlotEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final TelemetryEvents events;
  private final String version;
  private final ClMeasurementMetrics metrics;
  private boolean started;
  private ClMeasurement.Context context;

  /**
   * @param ptcSlots the slot positions whose PTC votes cl-ptc measures, or every slot
   * @param attestationSlots the slot positions whose single attestations cl-attestation measures,
   *     or every slot
   * @throws InvalidConfigurationException for a slot position outside the network's epoch
   */
  public ClMeasurementController(
      final Spec spec,
      final RecentChainData recentChainData,
      final TelemetryEvents events,
      final String version,
      final ClMeasurementMetrics metrics,
      final Optional<List<Integer>> ptcSlots,
      final Optional<List<Integer>> attestationSlots) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.events = events;
    this.version = version;
    this.metrics = metrics;
    final Map<VoteKind, Sampling> samplings = new EnumMap<>(VoteKind.class);
    addSampling(samplings, VoteKind.PAYLOAD_ATTESTATION, "--telemetry-ptc-slots", ptcSlots);
    addSampling(
        samplings, VoteKind.SINGLE_ATTESTATION, "--telemetry-attestation-slots", attestationSlots);
    ClVoteMeasurement.configure(samplings);
  }

  private void addSampling(
      final Map<VoteKind, Sampling> samplings,
      final VoteKind kind,
      final String option,
      final Optional<List<Integer>> positions) {
    if (!events.isEnabled(kind.family().selector())) {
      return;
    }
    final int slotsPerEpoch = spec.getGenesisSpecConfig().getSlotsPerEpoch();
    try {
      samplings.put(kind, Sampling.of(slotsPerEpoch, positions));
    } catch (final IllegalArgumentException e) {
      throw new InvalidConfigurationException(option + ": " + e.getMessage());
    }
  }

  /**
   * Whether {@code --telemetry-events} selects the CL object events or one of the vote profiles.
   */
  public static boolean isSelected(final TelemetryEvents events) {
    return events.isEnabled(ClMeasurement.FAMILY)
        || events.isEnabled(TelemetryEventFamilies.CL_PTC.selector())
        || events.isEnabled(TelemetryEventFamilies.CL_ATTESTATION.selector())
        || events.isEnabled(OrbitMeasurement.FAMILY);
  }

  @Override
  public synchronized void onSlot(final UInt64 slot) {
    if (started) {
      ClMeasurement.expire();
      ClVoteMeasurement.onSlot(slot);
      onOrbitSlot(slot);
      return;
    }
    if (recentChainData.isPreGenesis() || recentChainData.getGenesisData().isEmpty()) {
      return;
    }
    started = true;
    context =
        new ClMeasurement.Context(
            recentChainData.getGenesisData().get().getGenesisValidatorsRoot(),
            recentChainData.getGenesisTime(),
            Duration.ofMillis(spec.atSlot(slot).getConfig().getSlotDurationMillis()),
            version);
    try {
      ClMeasurement.start(context, events, metrics);
    } catch (final RuntimeException e) {
      LOG.error("Could not start the CL object telemetry events", e);
    }
    try {
      ClVoteMeasurement.start(context, events, metrics);
    } catch (final RuntimeException e) {
      LOG.error("Could not start the CL vote telemetry events", e);
    }
    onOrbitSlot(slot);
  }

  /**
   * Starts the Orbit events at the first PQ slot, when they are selected; then publishes a new
   * context when an epoch brings a new fork digest, and closes what is open too long.
   */
  private void onOrbitSlot(final UInt64 slot) {
    if (!events.isEnabled(OrbitMeasurement.FAMILY)) {
      return;
    }
    try {
      final Optional<OrbitMeasurement.Context> orbitContext = orbitContext(slot);
      if (orbitContext.isEmpty()) {
        return;
      }
      if (!OrbitMeasurement.isEnabled()) {
        OrbitMeasurement.start(orbitContext.get(), spec, events, metrics);
      } else if (spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(slot)).equals(slot)) {
        OrbitMeasurement.update(orbitContext.get());
      }
      OrbitMeasurement.onSlot(slot);
    } catch (final RuntimeException e) {
      LOG.error("Could not run the Orbit telemetry events", e);
    }
  }

  private Optional<OrbitMeasurement.Context> orbitContext(final UInt64 slot) {
    final Optional<SpecConfigPq> config = spec.atSlot(slot).getConfig().toVersionPq();
    if (config.isEmpty()) {
      return Optional.empty();
    }
    final Bytes4 forkDigest =
        spec.computeForkDigest(context.genesisValidatorsRoot(), spec.computeEpochAtSlot(slot));
    return Optional.of(
        new OrbitMeasurement.Context(
            context,
            forkDigest,
            new OrbitMeasurement.SignatureLimits(
                config.get().getMaxAttestationSignaturesPerBlock(),
                config.get().getMaxOrbitAttestationSignaturesPerBlock(),
                config.get().getMaxAttesterSlashingSignaturesPerBlock(),
                PqConstants.XMSS_SIGNATURE_SIZE)));
  }

  public synchronized void stop() {
    ClMeasurement.stop();
    ClVoteMeasurement.stop();
    OrbitMeasurement.stop();
  }
}
