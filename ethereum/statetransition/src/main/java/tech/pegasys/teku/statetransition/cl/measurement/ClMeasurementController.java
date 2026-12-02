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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * Starts the CL object telemetry events once the chain's genesis is known, closes summaries open
 * too long each slot, and stops the events on shutdown.
 */
public class ClMeasurementController implements SlotEventsChannel {

  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final TelemetryEvents events;
  private final String version;
  private final ClMeasurementMetrics metrics;
  private boolean started;

  public ClMeasurementController(
      final Spec spec,
      final RecentChainData recentChainData,
      final TelemetryEvents events,
      final String version,
      final ClMeasurementMetrics metrics) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.events = events;
    this.version = version;
    this.metrics = metrics;
  }

  /** Whether {@code --telemetry-events} selects the CL object events. */
  public static boolean isSelected(final TelemetryEvents events) {
    return events.isEnabled(ClMeasurement.FAMILY);
  }

  @Override
  public synchronized void onSlot(final UInt64 slot) {
    if (started) {
      ClMeasurement.expire();
      return;
    }
    if (recentChainData.isPreGenesis() || recentChainData.getGenesisData().isEmpty()) {
      return;
    }
    started = true;
    try {
      ClMeasurement.start(
          new ClMeasurement.Context(
              recentChainData.getGenesisData().get().getGenesisValidatorsRoot(),
              recentChainData.getGenesisTime(),
              Duration.ofMillis(spec.atSlot(slot).getConfig().getSlotDurationMillis()),
              version),
          events,
          metrics);
    } catch (final RuntimeException e) {
      LOG.error("Could not start the CL object telemetry events", e);
    }
  }

  public synchronized void stop() {
    ClMeasurement.stop();
  }
}
