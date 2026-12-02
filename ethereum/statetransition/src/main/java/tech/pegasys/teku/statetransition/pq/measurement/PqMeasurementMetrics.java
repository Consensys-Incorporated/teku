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

import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * The PQ measurement loss the telemetry exporter's own counters can't see: observations given up on
 * when their bounded summary state was full, before any record was made. Cumulative for the
 * process, by the event that was not recorded.
 */
public class PqMeasurementMetrics {

  public static final PqMeasurementMetrics NOOP = new PqMeasurementMetrics(new NoOpMetricsSystem());

  private final LabelledMetric<Counter> summaryEvictions;

  public PqMeasurementMetrics(final MetricsSystem metricsSystem) {
    summaryEvictions =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.TELEMETRY_EVENTS,
            "summary_evictions_total",
            "Telemetry event summary state entries evicted while full, by event",
            "event");
    // Visible zeros, as the exporter-health contract requires
    summaryEvictions.labels(PqMeasurement.AGGREGATE_PROCESSED).inc(0);
  }

  void summaryEvicted(final String event) {
    summaryEvictions.labels(event).inc();
  }
}
