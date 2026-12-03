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

package tech.pegasys.teku.infrastructure.telemetry;

import java.util.Collection;
import java.util.Locale;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * The exporter-health counters of the {@code eth.telemetry/0.5} contract, cumulative for the
 * process: logical records generated and terminally dropped, by event (and drop reason), and failed
 * export calls. Every series is created at zero when export starts.
 *
 * <p>A failed export call is one {@code LogRecordExporter.export} call of the SDK exporter that
 * failed or returned an invalid acknowledgement; retries inside the SDK sender are not visible.
 */
class TelemetryEventMetrics {

  /** The event label of records whose event is not registered, or not attributable. */
  static final String UNKNOWN_EVENT = "unknown";

  enum DropReason {
    QUEUE_FULL,
    RECORD_INVALID,
    RECORD_TOO_LARGE,
    EXPORT_REJECTED,
    EXPORT_FAILED,
    SHUTDOWN,
    OTHER;

    final String label = name().toLowerCase(Locale.ROOT);
  }

  private final LabelledMetric<Counter> generated;
  private final LabelledMetric<Counter> dropped;
  private final Counter exportErrors;

  TelemetryEventMetrics(final MetricsSystem metricsSystem, final Collection<String> eventNames) {
    generated =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.TELEMETRY_EVENTS,
            "generated_total",
            "Telemetry event records generated for export, by event",
            "event");
    dropped =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.TELEMETRY_EVENTS,
            "dropped_total",
            "Telemetry event records terminally dropped without delivery, by event and reason",
            "event",
            "reason");
    exportErrors =
        metricsSystem.createCounter(
            TekuMetricCategory.TELEMETRY_EVENTS,
            "export_errors_total",
            "Telemetry event export calls that failed or returned an invalid acknowledgement");
    for (final String event : eventNames) {
      initialise(event);
    }
    initialise(UNKNOWN_EVENT);
  }

  private void initialise(final String event) {
    generated.labels(event).inc(0);
    for (final DropReason reason : DropReason.values()) {
      dropped.labels(event, reason.label).inc(0);
    }
  }

  void generated(final String event) {
    generated.labels(event).inc();
  }

  void dropped(final String event, final DropReason reason, final long count) {
    dropped.labels(event, reason.label).inc(count);
  }

  void exportFailed() {
    exportErrors.inc();
  }
}
