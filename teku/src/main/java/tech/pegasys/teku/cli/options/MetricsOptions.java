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

package tech.pegasys.teku.cli.options;

import com.google.common.base.Strings;
import com.google.common.collect.Sets;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.hyperledger.besu.plugin.services.metrics.MetricCategory;
import picocli.CommandLine.Help.Visibility;
import picocli.CommandLine.Option;
import tech.pegasys.teku.config.TekuConfiguration;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.metrics.MetricsConfig;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamily;

public class MetricsOptions {

  @Option(
      names = {"--metrics-enabled"},
      paramLabel = "<BOOLEAN>",
      showDefaultValue = Visibility.ALWAYS,
      description = "Enables metrics collection via Prometheus",
      fallbackValue = "true",
      arity = "0..1")
  private boolean metricsEnabled = false;

  @Option(
      names = {"--metrics-port"},
      paramLabel = "<INTEGER>",
      description = "Metrics port to expose metrics for Prometheus",
      arity = "1")
  private int metricsPort = MetricsConfig.DEFAULT_METRICS_PORT;

  @Option(
      names = {"--metrics-interface"},
      paramLabel = "<NETWORK>",
      description = "Metrics network interface to expose metrics for Prometheus",
      arity = "1")
  private String metricsInterface = MetricsConfig.DEFAULT_METRICS_INTERFACE;

  @Option(
      names = {"--metrics-categories"},
      paramLabel = "<METRICS_CATEGORY>",
      description = "Metric categories to enable",
      split = ",",
      arity = "0..*")
  private Set<MetricCategory> metricsCategories = MetricsConfig.DEFAULT_METRICS_CATEGORIES;

  @Option(
      names = {"--Xmetrics-additional-categories"},
      paramLabel = "<METRICS_CATEGORY>",
      description = "Metric categories to enable on top of those set by --metrics-categories",
      split = ",",
      arity = "0..*",
      hidden = true)
  private Set<MetricCategory> metricsAdditionalCategories = Set.of();

  @Option(
      names = {"--metrics-host-allowlist"},
      paramLabel = "<hostname>",
      description = "Comma-separated list of hostnames to allow, or * to allow any host",
      split = ",",
      arity = "0..*")
  private final List<String> metricsHostAllowlist = MetricsConfig.DEFAULT_METRICS_HOST_ALLOWLIST;

  @Option(
      names = {"--Xmetrics-idle-timeout"},
      paramLabel = "<INTEGER>",
      description = "Idle timeout for metrics connections in seconds",
      arity = "1",
      hidden = true)
  private int idleTimeoutSeconds = MetricsConfig.DEFAULT_IDLE_TIMEOUT_SECONDS;

  @Option(
      names = {"--metrics-publish-endpoint"},
      paramLabel = "<URL>",
      description = "Publish metrics for node monitoring to an external service",
      arity = "1")
  private String metricsEndpoint = null;

  @Option(
      names = {"--metrics-publish-interval"},
      paramLabel = "<INTEGER>",
      description =
          "Interval between metric publications to the external service (measured in seconds)",
      arity = "1")
  private int metricsPublicationInterval = MetricsConfig.DEFAULT_METRICS_PUBLICATION_INTERVAL;

  @Option(
      names = {"--metrics-block-timing-tracking-enabled"},
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description = "Whether block timing metrics are tracked and reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean blockPerformanceEnabled = MetricsConfig.DEFAULT_BLOCK_PERFORMANCE_ENABLED;

  @Option(
      names = {"--metrics-block-production-performance-tracking-enabled"},
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description = "Whether block production timing metrics are tracked and reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean blockProductionPerformanceEnabled =
      MetricsConfig.DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_ENABLED;

  @Option(
      names = {"--Xmetrics-tick-timing-tracking-enabled"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description = "Whether time tick timing metrics are tracked and reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean tickPerformanceEnabled = MetricsConfig.DEFAULT_TICK_PERFORMANCE_ENABLED;

  @Option(
      names = {"--Xmetrics-block-production-timing-tracking-enabled"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description =
          "Whether block production and publishing timing metrics are tracked and reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean blockProductionAndPublishingPerformanceEnabled =
      MetricsConfig.DEFAULT_BLOCK_PRODUCTION_AND_PUBLISHING_PERFORMANCE_ENABLED;

  @Option(
      names = {"--Xmetrics-block-production-timing-tracking-warning-local-threshold"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<INTEGER>",
      description =
          """
              The time (in ms) taken from the beginning of the slot at which block production using a local flow is to be considered 'slow'.
              If set to 100, block production taking at least 100ms into the slot would raise a warning.""",
      arity = "1")
  private int blockProductionPerformanceWarningLocalThreshold =
      MetricsConfig.DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_LOCAL_THRESHOLD;

  @Option(
      names = {"--Xmetrics-block-production-timing-tracking-warning-builder-threshold"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<INTEGER>",
      description =
          """
              The time (in ms) taken from the beginning of the slot at which block production using a builder flow is to be considered 'slow'.
              If set to 100, block production taking at least 100ms into the slot would raise a warning.""",
      arity = "1")
  private int blockProductionPerformanceWarningBuilderThreshold =
      MetricsConfig.DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_BUILDER_THRESHOLD;

  @Option(
      names = {"--Xmetrics-block-publishing-timing-tracking-warning-local-threshold"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<INTEGER>",
      description =
          """
              The time (in ms) taken from the beginning of the slot at which block publishing using a local flow is to be considered 'slow'.
              If set to 100, block publishing taking at least 100ms into the slot would raise a warning.""",
      arity = "1")
  private int blockPublishingPerformanceWarningLocalThreshold =
      MetricsConfig.DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_LOCAL_THRESHOLD;

  @Option(
      names = {"--Xmetrics-block-publishing-timing-tracking-warning-builder-threshold"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<INTEGER>",
      description =
          """
              The time (in ms) taken from the beginning of the slot at which block publishing using a builder flow is to be considered 'slow'.
              If set to 100, block publishing taking at least 100ms into the slot would raise a warning.""",
      arity = "1")
  private int blockPublishingPerformanceWarningBuilderThreshold =
      MetricsConfig.DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_BUILDER_THRESHOLD;

  @Option(
      names = {"--Xmetrics-blob-sidecars-storage-enabled"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description = "Whether blob sidecars storage metrics are reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean blobSidecarsStorageCountersEnabled =
      MetricsConfig.DEFAULT_BLOB_SIDECARS_STORAGE_COUNTERS_ENABLED;

  @Option(
      names = {"--Xmetrics-data-column-sidecars-storage-enabled"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description = "Whether data column sidecars storage metrics are reported",
      fallbackValue = "true",
      arity = "0..1")
  private boolean dataColumnSidecarsStorageCountersEnabled =
      MetricsConfig.DEFAULT_DATA_COLUMN_SIDECARS_STORAGE_COUNTERS_ENABLED;

  @Option(
      names = {"--telemetry-events"},
      paramLabel = "<FAMILIES>",
      description =
          "Comma-separated telemetry event families to export as OTLP log records"
              + " (eth.telemetry/0.6), configured by the standard OTEL_EXPORTER_OTLP_* and"
              + " OTEL_RESOURCE_ATTRIBUTES environment variables. Also enables the"
              + " TELEMETRY_EVENTS metrics category, whatever --metrics-categories says, for the"
              + " exporter's health counters",
      arity = "1")
  private String telemetryEvents = null;

  @Option(
      names = {"--telemetry-ptc-slots"},
      paramLabel = "<SLOTS>",
      description =
          "Comma-separated zero-based slot positions within an epoch whose PTC votes the cl-ptc"
              + " telemetry events measure, such as 6,10,18,26. Requires cl-ptc in"
              + " --telemetry-events. Every slot is measured when omitted",
      arity = "1")
  private String telemetryPtcSlots = null;

  @Option(
      names = {"--telemetry-attestation-slots"},
      paramLabel = "<SLOTS>",
      description =
          "Comma-separated zero-based slot positions within an epoch whose single attestations"
              + " the cl-attestation telemetry events measure, such as 4,8,16,24. Requires"
              + " cl-attestation in --telemetry-events. Every slot is measured when omitted",
      arity = "1")
  private String telemetryAttestationSlots = null;

  @Option(
      names = {"--Xtelemetry-events-heartbeat-enabled"},
      hidden = true,
      showDefaultValue = Visibility.ALWAYS,
      paramLabel = "<BOOLEAN>",
      description =
          "Export a development heartbeat telemetry event every 12 seconds, to check that"
              + " telemetry export works. Configured by the same OTEL_* environment variables as"
              + " --telemetry-events",
      fallbackValue = "true",
      arity = "0..1")
  private boolean telemetryHeartbeatEnabled = false;

  public void configure(final TekuConfiguration.Builder builder) {
    final Set<String> telemetryEventFamilies = parseTelemetryEvents();
    final Optional<List<Integer>> ptcSlots =
        parseSlotPositions(
            "--telemetry-ptc-slots",
            telemetryPtcSlots,
            TelemetryEventFamilies.CL_PTC,
            telemetryEventFamilies);
    final Optional<List<Integer>> attestationSlots =
        parseSlotPositions(
            "--telemetry-attestation-slots",
            telemetryAttestationSlots,
            TelemetryEventFamilies.CL_ATTESTATION,
            telemetryEventFamilies);
    builder.metrics(
        b ->
            b.metricsEnabled(metricsEnabled)
                .metricsPort(metricsPort)
                .metricsInterface(metricsInterface)
                .metricsCategories(Sets.union(metricsCategories, metricsAdditionalCategories))
                .metricsHostAllowlist(metricsHostAllowlist)
                .metricsPublishEndpoint(parseMetricsEndpointUrl())
                .metricsPublishInterval(metricsPublicationInterval)
                .idleTimeoutSeconds(idleTimeoutSeconds)
                .blockPerformanceEnabled(blockPerformanceEnabled)
                .blockProductionPerformanceEnabled(blockProductionPerformanceEnabled)
                .tickPerformanceEnabled(tickPerformanceEnabled)
                .blobSidecarsStorageCountersEnabled(blobSidecarsStorageCountersEnabled)
                .dataColumnSidecarsStorageCountersEnabled(dataColumnSidecarsStorageCountersEnabled)
                .blockProductionAndPublishingPerformanceEnabled(
                    blockProductionAndPublishingPerformanceEnabled)
                .blockProductionPerformanceWarningLocalThreshold(
                    blockProductionPerformanceWarningLocalThreshold)
                .blockProductionPerformanceWarningBuilderThreshold(
                    blockProductionPerformanceWarningBuilderThreshold)
                .blockPublishingPerformanceWarningLocalThreshold(
                    blockPublishingPerformanceWarningLocalThreshold)
                .blockPublishingPerformanceWarningBuilderThreshold(
                    blockPublishingPerformanceWarningBuilderThreshold)
                .telemetryEventFamilies(telemetryEventFamilies)
                .telemetryPtcSlots(ptcSlots)
                .telemetryAttestationSlots(attestationSlots)
                .telemetryHeartbeatEnabled(telemetryHeartbeatEnabled));
  }

  /** A vote slot list, which is only valid with its family selected. */
  private static Optional<List<Integer>> parseSlotPositions(
      final String option,
      final String value,
      final TelemetryEventFamily family,
      final Set<String> telemetryEventFamilies) {
    if (value == null) {
      return Optional.empty();
    }
    if (!telemetryEventFamilies.contains(family.selector())) {
      throw new InvalidConfigurationException(
          option + " requires " + family.selector() + " in --telemetry-events");
    }
    try {
      return Optional.of(TelemetryEventFamilies.parseSlotPositions(option, value));
    } catch (final IllegalArgumentException e) {
      throw new InvalidConfigurationException(e.getMessage());
    }
  }

  private Set<String> parseTelemetryEvents() {
    if (telemetryEvents == null) {
      return Set.of();
    }
    try {
      return TelemetryEventFamilies.parse(telemetryEvents).stream()
          .map(TelemetryEventFamily::selector)
          .collect(Collectors.toUnmodifiableSet());
    } catch (final IllegalArgumentException e) {
      throw new InvalidConfigurationException(e.getMessage());
    }
  }

  private URL parseMetricsEndpointUrl() {
    if (Strings.isNullOrEmpty(metricsEndpoint)) {
      return null;
    }
    try {
      return URI.create(metricsEndpoint).toURL();
    } catch (IllegalArgumentException | MalformedURLException e) {
      throw new InvalidConfigurationException(
          "Invalid configuration. Metrics Endpoint has invalid syntax", e);
    }
  }
}
