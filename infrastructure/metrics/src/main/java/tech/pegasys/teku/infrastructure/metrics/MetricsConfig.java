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

package tech.pegasys.teku.infrastructure.metrics;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Sets;
import java.net.URL;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hyperledger.besu.metrics.StandardMetricCategory;
import org.hyperledger.besu.plugin.services.metrics.MetricCategory;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.PortAvailability;

public class MetricsConfig {

  public static final ImmutableSet<MetricCategory> DEFAULT_METRICS_CATEGORIES =
      ImmutableSet.<MetricCategory>builder()
          .addAll(EnumSet.allOf(StandardMetricCategory.class))
          .addAll(TekuMetricCategory.defaultCategories())
          .build();
  public static final int DEFAULT_METRICS_PORT = 8008;
  public static final String DEFAULT_METRICS_INTERFACE = "127.0.0.1";
  public static final List<String> DEFAULT_METRICS_HOST_ALLOWLIST =
      Arrays.asList("127.0.0.1", "localhost");
  public static final int DEFAULT_IDLE_TIMEOUT_SECONDS = 60;
  public static final int DEFAULT_METRICS_PUBLICATION_INTERVAL = 60;
  public static final boolean DEFAULT_BLOCK_PERFORMANCE_ENABLED = true;
  public static final boolean DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_ENABLED = false;
  public static final boolean DEFAULT_TICK_PERFORMANCE_ENABLED = false;

  public static final boolean DEFAULT_BLOCK_PRODUCTION_AND_PUBLISHING_PERFORMANCE_ENABLED = true;
  public static final int DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_LOCAL_THRESHOLD = 600;
  public static final int DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_BUILDER_THRESHOLD = 1000;
  public static final int DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_LOCAL_THRESHOLD = 750;
  public static final int DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_BUILDER_THRESHOLD = 1500;

  public static final boolean DEFAULT_BLOB_SIDECARS_STORAGE_COUNTERS_ENABLED = false;
  public static final boolean DEFAULT_DATA_COLUMN_SIDECARS_STORAGE_COUNTERS_ENABLED = false;

  private final boolean metricsEnabled;
  private final int metricsPort;
  private final String metricsInterface;
  private final Set<MetricCategory> metricsCategories;
  private final List<String> metricsHostAllowlist;
  private final Optional<URL> metricsEndpoint;
  private final int publicationInterval;
  private final int idleTimeoutSeconds;
  private final boolean blockPerformanceEnabled;
  private final boolean blockProductionPerformanceEnabled;
  private final boolean tickPerformanceEnabled;
  private final boolean blobSidecarsStorageCountersEnabled;
  private final boolean dataColumnSidecarsStorageCountersEnabled;
  private final boolean blockProductionAndPublishingPerformanceEnabled;
  private final int blockProductionPerformanceWarningLocalThreshold;
  private final int blockProductionPerformanceWarningBuilderThreshold;
  private final int blockPublishingPerformanceWarningLocalThreshold;
  private final int blockPublishingPerformanceWarningBuilderThreshold;
  private final Set<String> telemetryEventFamilies;
  private final boolean telemetryHeartbeatEnabled;
  private final Optional<List<Integer>> telemetryPtcSlots;
  private final Optional<List<Integer>> telemetryAttestationSlots;

  private MetricsConfig(
      final boolean metricsEnabled,
      final int metricsPort,
      final String metricsInterface,
      final Set<MetricCategory> metricsCategories,
      final List<String> metricsHostAllowlist,
      final URL metricsEndpoint,
      final int publicationInterval,
      final int idleTimeoutSeconds,
      final boolean blockPerformanceEnabled,
      final boolean blockProductionPerformanceEnabled,
      final boolean tickPerformanceEnabled,
      final boolean blobSidecarsStorageCountersEnabled,
      final boolean dataColumnSidecarsStorageCountersEnabled,
      final boolean blockProductionAndPublishingPerformanceEnabled,
      final int blockProductionPerformanceWarningLocalThreshold,
      final int blockProductionPerformanceWarningBuilderThreshold,
      final int blockPublishingPerformanceWarningLocalThreshold,
      final int blockPublishingPerformanceWarningBuilderThreshold,
      final Set<String> telemetryEventFamilies,
      final boolean telemetryHeartbeatEnabled,
      final Optional<List<Integer>> telemetryPtcSlots,
      final Optional<List<Integer>> telemetryAttestationSlots) {
    this.metricsEnabled = metricsEnabled;
    this.metricsPort = metricsPort;
    this.metricsInterface = metricsInterface;
    this.metricsCategories = metricsCategories;
    this.metricsHostAllowlist = metricsHostAllowlist;
    this.metricsEndpoint = Optional.ofNullable(metricsEndpoint);
    this.publicationInterval = publicationInterval;
    this.idleTimeoutSeconds = idleTimeoutSeconds;
    this.blockPerformanceEnabled = blockPerformanceEnabled;
    this.blockProductionPerformanceEnabled = blockProductionPerformanceEnabled;
    this.tickPerformanceEnabled = tickPerformanceEnabled;
    this.blobSidecarsStorageCountersEnabled = blobSidecarsStorageCountersEnabled;
    this.dataColumnSidecarsStorageCountersEnabled = dataColumnSidecarsStorageCountersEnabled;
    this.blockProductionAndPublishingPerformanceEnabled =
        blockProductionAndPublishingPerformanceEnabled;
    this.blockProductionPerformanceWarningLocalThreshold =
        blockProductionPerformanceWarningLocalThreshold;
    this.blockProductionPerformanceWarningBuilderThreshold =
        blockProductionPerformanceWarningBuilderThreshold;
    this.blockPublishingPerformanceWarningLocalThreshold =
        blockPublishingPerformanceWarningLocalThreshold;
    this.blockPublishingPerformanceWarningBuilderThreshold =
        blockPublishingPerformanceWarningBuilderThreshold;
    this.telemetryEventFamilies = telemetryEventFamilies;
    this.telemetryHeartbeatEnabled = telemetryHeartbeatEnabled;
    this.telemetryPtcSlots = telemetryPtcSlots;
    this.telemetryAttestationSlots = telemetryAttestationSlots;
  }

  public static MetricsConfigBuilder builder() {
    return new MetricsConfigBuilder();
  }

  public boolean isMetricsEnabled() {
    return metricsEnabled;
  }

  public int getMetricsPort() {
    return metricsPort;
  }

  public String getMetricsInterface() {
    return metricsInterface;
  }

  public Set<MetricCategory> getMetricsCategories() {
    return metricsCategories;
  }

  public List<String> getMetricsHostAllowlist() {
    return metricsHostAllowlist;
  }

  public Optional<URL> getMetricsEndpoint() {
    return metricsEndpoint;
  }

  public int getPublicationInterval() {
    return publicationInterval;
  }

  public int getIdleTimeoutSeconds() {
    return idleTimeoutSeconds;
  }

  public boolean isBlockPerformanceEnabled() {
    return blockPerformanceEnabled;
  }

  public boolean isBlockProductionPerformanceEnabled() {
    return blockProductionPerformanceEnabled;
  }

  public boolean isBlockProductionAndPublishingPerformanceEnabled() {
    return blockProductionAndPublishingPerformanceEnabled;
  }

  public int getBlockProductionPerformanceWarningLocalThreshold() {
    return blockProductionPerformanceWarningLocalThreshold;
  }

  public int getBlockProductionPerformanceWarningBuilderThreshold() {
    return blockProductionPerformanceWarningBuilderThreshold;
  }

  public int getBlockPublishingPerformanceWarningLocalThreshold() {
    return blockPublishingPerformanceWarningLocalThreshold;
  }

  public int getBlockPublishingPerformanceWarningBuilderThreshold() {
    return blockPublishingPerformanceWarningBuilderThreshold;
  }

  public boolean isTickPerformanceEnabled() {
    return tickPerformanceEnabled;
  }

  public boolean isBlobSidecarsStorageCountersEnabled() {
    return blobSidecarsStorageCountersEnabled;
  }

  public boolean isDataColumnSidecarsStorageCountersEnabled() {
    return dataColumnSidecarsStorageCountersEnabled;
  }

  /** The selectors of the telemetry event families to export, empty when disabled. */
  public Set<String> getTelemetryEventFamilies() {
    return telemetryEventFamilies;
  }

  /** Whether the development heartbeat is exported, to check telemetry export works. */
  public boolean isTelemetryHeartbeatEnabled() {
    return telemetryHeartbeatEnabled;
  }

  /**
   * The slot positions within an epoch whose PTC votes the cl-ptc events measure, in the order
   * given; empty to measure every slot.
   */
  public Optional<List<Integer>> getTelemetryPtcSlots() {
    return telemetryPtcSlots;
  }

  /**
   * The slot positions within an epoch whose single attestations the cl-attestation events measure,
   * in the order given; empty to measure every slot.
   */
  public Optional<List<Integer>> getTelemetryAttestationSlots() {
    return telemetryAttestationSlots;
  }

  public static final class MetricsConfigBuilder {

    private boolean metricsEnabled = false;
    private int metricsPort = DEFAULT_METRICS_PORT;
    private String metricsInterface = DEFAULT_METRICS_INTERFACE;
    private Set<MetricCategory> metricsCategories = DEFAULT_METRICS_CATEGORIES;
    private List<String> metricsHostAllowlist = DEFAULT_METRICS_HOST_ALLOWLIST;
    private URL metricsPublishEndpoint = null;
    private int metricsPublishInterval = DEFAULT_METRICS_PUBLICATION_INTERVAL;
    private int idleTimeoutSeconds = DEFAULT_IDLE_TIMEOUT_SECONDS;
    private boolean blockPerformanceEnabled = DEFAULT_BLOCK_PERFORMANCE_ENABLED;
    private boolean blockProductionPerformanceEnabled =
        DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_ENABLED;
    private boolean blockProductionAndPublishingPerformanceEnabled =
        DEFAULT_BLOCK_PRODUCTION_AND_PUBLISHING_PERFORMANCE_ENABLED;
    private int blockProductionPerformanceWarningLocalThreshold =
        DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_LOCAL_THRESHOLD;
    private int blockProductionPerformanceWarningBuilderThreshold =
        DEFAULT_BLOCK_PRODUCTION_PERFORMANCE_WARNING_BUILDER_THRESHOLD;
    private int blockPublishingPerformanceWarningLocalThreshold =
        DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_LOCAL_THRESHOLD;
    private int blockPublishingPerformanceWarningBuilderThreshold =
        DEFAULT_BLOCK_PUBLISHING_PERFORMANCE_WARNING_BUILDER_THRESHOLD;
    private boolean tickPerformanceEnabled = DEFAULT_TICK_PERFORMANCE_ENABLED;
    private boolean blobSidecarsStorageCountersEnabled =
        DEFAULT_BLOB_SIDECARS_STORAGE_COUNTERS_ENABLED;
    private boolean dataColumnSidecarsStorageCountersEnabled =
        DEFAULT_DATA_COLUMN_SIDECARS_STORAGE_COUNTERS_ENABLED;
    private Set<String> telemetryEventFamilies = Set.of();
    private boolean telemetryHeartbeatEnabled = false;
    private Optional<List<Integer>> telemetryPtcSlots = Optional.empty();
    private Optional<List<Integer>> telemetryAttestationSlots = Optional.empty();

    private MetricsConfigBuilder() {}

    public MetricsConfigBuilder metricsEnabled(final boolean metricsEnabled) {
      this.metricsEnabled = metricsEnabled;
      return this;
    }

    public MetricsConfigBuilder metricsPort(final int metricsPort) {
      if (!PortAvailability.isPortValid(metricsPort)) {
        throw new InvalidConfigurationException(
            String.format("Invalid metricsPort: %d", metricsPort));
      }
      this.metricsPort = metricsPort;
      return this;
    }

    public MetricsConfigBuilder metricsInterface(final String metricsInterface) {
      this.metricsInterface = metricsInterface;
      return this;
    }

    public MetricsConfigBuilder metricsCategories(final Set<MetricCategory> metricsCategories) {
      this.metricsCategories = metricsCategories;
      return this;
    }

    public MetricsConfigBuilder metricsHostAllowlist(final List<String> metricsHostAllowlist) {
      this.metricsHostAllowlist = metricsHostAllowlist;
      return this;
    }

    public MetricsConfigBuilder metricsPublishEndpoint(final URL metricsPublishEndpoint) {
      this.metricsPublishEndpoint = metricsPublishEndpoint;
      return this;
    }

    public MetricsConfigBuilder metricsPublishInterval(final int metricsPublishInterval) {
      if (metricsPublishInterval < 0) {
        throw new InvalidConfigurationException(
            String.format("Invalid metricsPublishInterval: %d", metricsPublishInterval));
      }
      this.metricsPublishInterval = metricsPublishInterval;
      return this;
    }

    public MetricsConfigBuilder idleTimeoutSeconds(final int idleTimeoutSeconds) {
      if (idleTimeoutSeconds < 0) {
        throw new InvalidConfigurationException(
            String.format("Invalid idleTimeoutSeconds: %d", idleTimeoutSeconds));
      }
      this.idleTimeoutSeconds = idleTimeoutSeconds;
      return this;
    }

    public MetricsConfigBuilder blockPerformanceEnabled(final boolean blockPerformanceEnabled) {
      this.blockPerformanceEnabled = blockPerformanceEnabled;
      return this;
    }

    public MetricsConfigBuilder blockProductionPerformanceEnabled(
        final boolean blockProductionPerformanceEnabled) {
      this.blockProductionPerformanceEnabled = blockProductionPerformanceEnabled;
      return this;
    }

    public MetricsConfigBuilder blockProductionAndPublishingPerformanceEnabled(
        final boolean blockProductionAndPublishingPerformanceEnabled) {
      this.blockProductionAndPublishingPerformanceEnabled =
          blockProductionAndPublishingPerformanceEnabled;
      return this;
    }

    public MetricsConfigBuilder blockProductionPerformanceWarningLocalThreshold(
        final int blockProductionPerformanceWarningLocalThreshold) {
      this.blockProductionPerformanceWarningLocalThreshold =
          blockProductionPerformanceWarningLocalThreshold;
      return this;
    }

    public MetricsConfigBuilder blockProductionPerformanceWarningBuilderThreshold(
        final int blockProductionPerformanceWarningBuilderThreshold) {
      this.blockProductionPerformanceWarningBuilderThreshold =
          blockProductionPerformanceWarningBuilderThreshold;
      return this;
    }

    public MetricsConfigBuilder blockPublishingPerformanceWarningLocalThreshold(
        final int blockPublishingPerformanceWarningLocalThreshold) {
      this.blockPublishingPerformanceWarningLocalThreshold =
          blockPublishingPerformanceWarningLocalThreshold;
      return this;
    }

    public MetricsConfigBuilder blockPublishingPerformanceWarningBuilderThreshold(
        final int blockPublishingPerformanceWarningBuilderThreshold) {
      this.blockPublishingPerformanceWarningBuilderThreshold =
          blockPublishingPerformanceWarningBuilderThreshold;
      return this;
    }

    public MetricsConfigBuilder tickPerformanceEnabled(final boolean tickPerformanceEnabled) {
      this.tickPerformanceEnabled = tickPerformanceEnabled;
      return this;
    }

    public MetricsConfigBuilder blobSidecarsStorageCountersEnabled(
        final boolean blobSidecarsStorageCountersEnabled) {
      this.blobSidecarsStorageCountersEnabled = blobSidecarsStorageCountersEnabled;
      return this;
    }

    public MetricsConfigBuilder dataColumnSidecarsStorageCountersEnabled(
        final boolean dataColumnSidecarsStorageCountersEnabled) {
      this.dataColumnSidecarsStorageCountersEnabled = dataColumnSidecarsStorageCountersEnabled;
      return this;
    }

    public MetricsConfigBuilder telemetryEventFamilies(final Set<String> telemetryEventFamilies) {
      this.telemetryEventFamilies = Set.copyOf(telemetryEventFamilies);
      return this;
    }

    public MetricsConfigBuilder telemetryPtcSlots(final Optional<List<Integer>> telemetryPtcSlots) {
      this.telemetryPtcSlots = telemetryPtcSlots.map(List::copyOf);
      return this;
    }

    public MetricsConfigBuilder telemetryAttestationSlots(
        final Optional<List<Integer>> telemetryAttestationSlots) {
      this.telemetryAttestationSlots = telemetryAttestationSlots.map(List::copyOf);
      return this;
    }

    public MetricsConfigBuilder telemetryHeartbeatEnabled(final boolean telemetryHeartbeatEnabled) {
      this.telemetryHeartbeatEnabled = telemetryHeartbeatEnabled;
      return this;
    }

    /**
     * Builds the configuration. Exporting telemetry events always enables their exporter-health
     * counters ({@link TekuMetricCategory#TELEMETRY_EVENTS}), whatever categories are chosen, since
     * the telemetry contract requires every emitting process to expose them.
     */
    public MetricsConfig build() {
      final boolean telemetryEnabled =
          !telemetryEventFamilies.isEmpty() || telemetryHeartbeatEnabled;
      return new MetricsConfig(
          metricsEnabled,
          metricsPort,
          metricsInterface,
          telemetryEnabled
              ? Sets.union(metricsCategories, Set.of(TekuMetricCategory.TELEMETRY_EVENTS))
                  .immutableCopy()
              : metricsCategories,
          metricsHostAllowlist,
          metricsPublishEndpoint,
          metricsPublishInterval,
          idleTimeoutSeconds,
          blockPerformanceEnabled,
          blockProductionPerformanceEnabled,
          tickPerformanceEnabled,
          blobSidecarsStorageCountersEnabled,
          dataColumnSidecarsStorageCountersEnabled,
          blockProductionAndPublishingPerformanceEnabled,
          blockProductionPerformanceWarningLocalThreshold,
          blockProductionPerformanceWarningBuilderThreshold,
          blockPublishingPerformanceWarningLocalThreshold,
          blockPublishingPerformanceWarningBuilderThreshold,
          telemetryEventFamilies,
          telemetryHeartbeatEnabled,
          telemetryPtcSlots,
          telemetryAttestationSlots);
    }
  }
}
