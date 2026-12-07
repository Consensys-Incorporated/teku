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

package tech.pegasys.teku.statetransition.pq.measurement;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * Starts the PQ measurement events once the chain's genesis is known, and stops them on shutdown.
 *
 * <p>The node is named by the {@code eth.node.id} resource attribute of the telemetry export. As in
 * Lighthouse, the {@code PQ_MEASUREMENT_HARDWARE_REF} environment variable names the deployment's
 * record of its hardware.
 */
public class PqMeasurementController implements SlotEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  static final String HARDWARE_REF_ENV = "PQ_MEASUREMENT_HARDWARE_REF";

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final TelemetryEvents events;
  private final String network;
  private final String version;
  private final Optional<String> proverRevision;
  private final Optional<Integer> proverThreads;
  private final Map<String, Object> proofParameters;
  private final Optional<PqMeasurement.WagglePolicy> waggle;
  private final Optional<String> hardwareRef;
  private final PqMeasurementMetrics metrics;
  private boolean started;

  public PqMeasurementController(
      final Spec spec,
      final RecentChainData recentChainData,
      final TelemetryEvents events,
      final String network,
      final String version,
      final Optional<String> proverRevision,
      final Optional<Integer> proverThreads,
      final Map<String, Object> proofParameters,
      final Optional<PqMeasurement.WagglePolicy> waggle,
      final MetricsSystem metricsSystem) {
    this(
        spec,
        recentChainData,
        events,
        network,
        version,
        proverRevision,
        proverThreads,
        proofParameters,
        waggle,
        new PqMeasurementMetrics(metricsSystem),
        System::getenv);
  }

  PqMeasurementController(
      final Spec spec,
      final RecentChainData recentChainData,
      final TelemetryEvents events,
      final String network,
      final String version,
      final Optional<String> proverRevision,
      final Optional<Integer> proverThreads,
      final Map<String, Object> proofParameters,
      final Optional<PqMeasurement.WagglePolicy> waggle,
      final PqMeasurementMetrics metrics,
      final Function<String, String> environment) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.events = events;
    this.network = network;
    this.version = version;
    this.proverRevision = proverRevision;
    this.proverThreads = proverThreads;
    this.proofParameters = proofParameters;
    this.waggle = waggle;
    this.hardwareRef =
        Optional.ofNullable(environment.apply(HARDWARE_REF_ENV))
            .map(String::trim)
            .filter(value -> !value.isEmpty());
    this.metrics = metrics;
  }

  /** Whether {@code --telemetry-events} selects the PQ measurement events. */
  public static boolean isSelected(final TelemetryEvents events) {
    return events.isEnabled(PqMeasurement.FAMILY);
  }

  /** Starts measuring on the first slot the chain's genesis is known. */
  @Override
  public synchronized void onSlot(final UInt64 slot) {
    if (started) {
      // aggregate traffic windows of idle seconds
      PqTraffic.tick();
      return;
    }
    if (recentChainData.isPreGenesis() || recentChainData.getGenesisData().isEmpty()) {
      return;
    }
    started = true;
    try {
      PqMeasurement.start(
          new PqMeasurement.Context(
              network,
              recentChainData.getGenesisData().get().getGenesisValidatorsRoot(),
              recentChainData.getGenesisTime(),
              Duration.ofMillis(
                  spec.forMilestone(SpecMilestone.PQ).getConfig().getSlotDurationMillis()),
              version,
              proverRevision,
              proverThreads,
              hardwareRef,
              proofParameters,
              waggle),
          events,
          metrics);
    } catch (final RuntimeException e) {
      LOG.error("Could not start the PQ measurement events", e);
    }
  }

  public synchronized void stop() {
    PqMeasurement.stop();
  }
}
