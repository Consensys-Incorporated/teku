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

import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * The CL object telemetry loss the exporter's own counters can't see: observations given up before
 * any record was made, because their bounded tracking state was full or the process stopped, and
 * stage results whose receipt and attempt references were evicted. Cumulative for the process, by
 * the event affected and why.
 */
public class ClMeasurementMetrics {

  public static final ClMeasurementMetrics NOOP = new ClMeasurementMetrics(new NoOpMetricsSystem());

  private final LabelledMetric<Counter> losses;

  public ClMeasurementMetrics(final MetricsSystem metricsSystem) {
    losses =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.TELEMETRY_EVENTS,
            "observation_losses_total",
            "Telemetry observations lost before a record was made, or correlation detail lost, by"
                + " event and reason",
            "event",
            "reason");
    // Visible zeros, as the exporter-health contract requires
    losses.labels(ClMeasurement.OBJECT_RECEIVED, "dedup_eviction").inc(0);
    losses.labels(ClMeasurement.OBJECT_PROCESSED, "summary_eviction").inc(0);
    losses.labels(ClMeasurement.OBJECT_PUBLICATION, "summary_eviction").inc(0);
    losses.labels(ClMeasurement.OBJECT_STAGE, "correlation_eviction").inc(0);
  }

  void lost(final String event, final String reason) {
    losses.labels(event, reason).inc();
  }
}
