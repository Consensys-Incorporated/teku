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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hyperledger.besu.metrics.StandardMetricCategory.JVM;
import static org.hyperledger.besu.metrics.StandardMetricCategory.PROCESS;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.EVENTBUS;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.LIBP2P;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.LIBP2P_GOSSIP;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.NETWORK;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.hyperledger.besu.metrics.StandardMetricCategory;
import org.hyperledger.besu.plugin.services.metrics.MetricCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.config.TekuConfiguration;
import tech.pegasys.teku.infrastructure.metrics.MetricsConfig;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

public class MetricsOptionsTest extends AbstractBeaconNodeCommandTest {

  @Test
  public void shouldReadFromConfigurationFile() {
    final MetricsConfig config =
        getTekuConfigurationFromFile("metricsOptions_config.yaml").metricsConfig();

    assertThat(config.getMetricsInterface()).isEqualTo("127.100.0.1");
    assertThat(config.getMetricsPort()).isEqualTo(8888);
    assertThat(config.isMetricsEnabled()).isTrue();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(JVM, PROCESS));
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(TekuMetricCategory.class)
  public void metricsCategories_shouldAcceptValues(final MetricCategory category) {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments("--metrics-categories", category.toString());
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(category));
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(StandardMetricCategory.class)
  public void metricsCategories_shouldAcceptStandardMetricCategories(
      final MetricCategory category) {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments("--metrics-categories", category.toString());
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(category));
  }

  @Test
  public void metricsCategories_shouldAcceptMultipleValues() {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments(
            "--metrics-categories", "LIBP2P,NETWORK,EVENTBUS,PROCESS");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(LIBP2P, NETWORK, EVENTBUS, PROCESS));
  }

  @Test
  public void metricsCategories_shouldNotBeCaseSensitive() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments("--metrics-categories", "LibP2P,network,EventBUS,PROCESS")
            .metricsConfig();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(LIBP2P, NETWORK, EVENTBUS, PROCESS));
  }

  @Test
  public void metricsAdditionalCategories_shouldAddToDefaultCategories() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments("--Xmetrics-additional-categories", "LIBP2P_GOSSIP")
            .metricsConfig();
    assertThat(config.getMetricsCategories())
        .containsAll(MetricsConfig.DEFAULT_METRICS_CATEGORIES)
        .contains(LIBP2P_GOSSIP)
        .hasSize(MetricsConfig.DEFAULT_METRICS_CATEGORIES.size() + 1);
  }

  @Test
  public void metricsAdditionalCategories_shouldAddToExplicitCategories() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments(
                "--metrics-categories",
                "LIBP2P,PROCESS",
                "--Xmetrics-additional-categories",
                "libp2p_gossip")
            .metricsConfig();
    assertThat(config.getMetricsCategories()).isEqualTo(Set.of(LIBP2P, PROCESS, LIBP2P_GOSSIP));
  }

  @Test
  public void metricsEnabled_shouldNotRequireAValue() {
    TekuConfiguration tekuConfiguration = getTekuConfigurationFromArguments("--metrics-enabled");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.isMetricsEnabled()).isTrue();
  }

  @Test
  public void metricsHostAllowlist_shouldNotRequireAValue() {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments("--metrics-host-allowlist");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsHostAllowlist()).isEmpty();
  }

  @Test
  public void metricsHostAllowlist_shouldSupportAllowingMultipleHosts() {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments("--metrics-host-allowlist", "my.host,their.host");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsHostAllowlist()).containsOnly("my.host", "their.host");
  }

  @Test
  public void metricsHostAllowlist_shouldSupportAllowingAllHosts() {
    TekuConfiguration tekuConfiguration =
        getTekuConfigurationFromArguments("--metrics-host-allowlist", "*");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(config.getMetricsHostAllowlist()).containsOnly("*");
  }

  @Test
  public void metricsHostAllowlist_shouldDefaultToLocalhost() {
    assertThat(getTekuConfigurationFromArguments().metricsConfig().getMetricsHostAllowlist())
        .containsOnly("localhost", "127.0.0.1");
  }

  @Test
  public void telemetryEvents_shouldBeDisabledByDefault() {
    assertThat(getTekuConfigurationFromArguments().metricsConfig().getTelemetryEventFamilies())
        .isEmpty();
  }

  @Test
  public void telemetryEvents_shouldRejectFamiliesNotRegistered() {
    assertThat(beaconNodeCommand.parse(new String[] {"--telemetry-events", "el"})).isEqualTo(2);
    assertThat(getCommandLineOutput())
        .contains("Unknown telemetry event family 'el'")
        .contains("Registered families: cl,cl-ptc,cl-attestation,orbit");
  }

  @Test
  public void telemetryEvents_shouldAcceptOrbitWithTheClProfiles() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments("--telemetry-events", "cl,orbit,cl-attestation")
            .metricsConfig();
    assertThat(config.getTelemetryEventFamilies())
        .containsExactlyInAnyOrder("cl", "orbit", "cl-attestation");
  }

  @Test
  public void telemetryVoteProfiles_shouldSampleEverySlotByDefault() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments("--telemetry-events", "cl,cl-ptc,cl-attestation")
            .metricsConfig();
    assertThat(config.getTelemetryEventFamilies()).hasSize(3);
    assertThat(config.getTelemetryPtcSlots()).isEmpty();
    assertThat(config.getTelemetryAttestationSlots()).isEmpty();
  }

  @Test
  public void telemetryVoteProfiles_shouldAcceptIndependentSlotSamplings() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments(
                "--telemetry-events",
                "cl-ptc,cl-attestation",
                "--telemetry-ptc-slots=6,10,18,26",
                "--telemetry-attestation-slots=24,04,16,8")
            .metricsConfig();
    assertThat(config.getTelemetryPtcSlots()).contains(List.of(6, 10, 18, 26));
    assertThat(config.getTelemetryAttestationSlots()).contains(List.of(24, 4, 16, 8));
  }

  @Test
  public void telemetryVoteProfiles_shouldAcceptOneProfileAlone() {
    final MetricsConfig config =
        getTekuConfigurationFromArguments(
                "--telemetry-events", "cl-attestation", "--telemetry-attestation-slots=4")
            .metricsConfig();
    assertThat(config.getTelemetryEventFamilies()).hasSize(1);
    assertThat(config.getTelemetryAttestationSlots()).contains(List.of(4));
  }

  @Test
  public void telemetryVoteProfiles_shouldRejectSamplingWithoutItsProfile() {
    assertThat(
            beaconNodeCommand.parse(
                new String[] {
                  "--telemetry-events", "cl,cl-ptc", "--telemetry-attestation-slots=4"
                }))
        .isEqualTo(2);
    assertThat(getCommandLineOutput())
        .contains("--telemetry-attestation-slots")
        .contains("cl-attestation");
  }

  @Test
  public void telemetryVoteProfiles_shouldRejectSamplingWithoutTelemetryEvents() {
    assertThat(beaconNodeCommand.parse(new String[] {"--telemetry-ptc-slots=4"})).isEqualTo(2);
    assertThat(getCommandLineOutput()).contains("--telemetry-ptc-slots").contains("cl-ptc");
  }

  @ParameterizedTest(name = "slots \"{0}\"")
  @ValueSource(strings = {"", "4,", "4,4", "1,01", "64", "100", "+1", "-1", "1.5", "a"})
  public void telemetryVoteProfiles_shouldRejectMalformedSlots(final String slots) {
    assertThat(
            beaconNodeCommand.parse(
                new String[] {"--telemetry-events", "cl-ptc", "--telemetry-ptc-slots=" + slots}))
        .isEqualTo(2);
    assertThat(getCommandLineOutput()).contains("--telemetry-ptc-slots");
  }

  @Test
  public void telemetryVoteProfiles_shouldRejectRepeatedSamplingOption() {
    beaconNodeCommand.parse(
        new String[] {
          "--telemetry-events", "cl-ptc", "--telemetry-ptc-slots", "1", "--telemetry-ptc-slots", "2"
        });
    assertThat(getCommandLineOutput()).contains("--telemetry-ptc-slots").contains("only once");
  }

  @Test
  public void telemetryEvents_shouldRejectThePqFamily() {
    assertThat(beaconNodeCommand.parse(new String[] {"--telemetry-events", "pq,cl"})).isEqualTo(2);
    assertThat(getCommandLineOutput()).contains("Unknown telemetry event family 'pq'");
  }

  @Test
  public void telemetryEvents_shouldRejectEmptyValue() {
    assertThat(beaconNodeCommand.parse(new String[] {"--telemetry-events="})).isEqualTo(2);
    assertThat(getCommandLineOutput()).contains("--telemetry-events requires");
  }

  @Test
  public void telemetryHeartbeat_shouldBeDisabledByDefault() {
    assertThat(getTekuConfigurationFromArguments().metricsConfig().isTelemetryHeartbeatEnabled())
        .isFalse();
  }

  @Test
  public void telemetryHeartbeat_shouldBeEnabledByFlag() {
    assertThat(
            getTekuConfigurationFromArguments("--Xtelemetry-events-heartbeat-enabled")
                .metricsConfig()
                .isTelemetryHeartbeatEnabled())
        .isTrue();
  }

  @Test
  public void telemetry_shouldEnableItsHealthCountersWithExplicitCategories() {
    assertThat(
            getTekuConfigurationFromArguments(
                    "--metrics-categories",
                    "BEACON,PROCESS",
                    "--Xtelemetry-events-heartbeat-enabled")
                .metricsConfig()
                .getMetricsCategories())
        .containsExactlyInAnyOrder(
            TekuMetricCategory.BEACON,
            StandardMetricCategory.PROCESS,
            TekuMetricCategory.TELEMETRY_EVENTS);
  }

  @Test
  public void telemetryEvents_shouldRejectRepeatedOption() {
    beaconNodeCommand.parse(new String[] {"--telemetry-events", "a", "--telemetry-events", "a"});
    assertThat(getCommandLineOutput()).contains("--telemetry-events").contains("only once");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("provideArgumentsForShouldSetWarningThresholds")
  public void shouldSetWarningThresholds(
      final String option, final Function<MetricsConfig, Integer> configValueFunction) {
    final TekuConfiguration tekuConfiguration = getTekuConfigurationFromArguments(option, "100");
    final MetricsConfig config = tekuConfiguration.metricsConfig();
    assertThat(configValueFunction.apply(config)).isEqualTo(100);
  }

  private static Stream<Arguments> provideArgumentsForShouldSetWarningThresholds() {
    return Stream.of(
        Arguments.of(
            "--Xmetrics-block-production-timing-tracking-warning-local-threshold",
            (Function<MetricsConfig, Integer>)
                MetricsConfig::getBlockProductionPerformanceWarningLocalThreshold),
        Arguments.of(
            "--Xmetrics-block-production-timing-tracking-warning-builder-threshold",
            (Function<MetricsConfig, Integer>)
                MetricsConfig::getBlockProductionPerformanceWarningBuilderThreshold),
        Arguments.of(
            "--Xmetrics-block-publishing-timing-tracking-warning-local-threshold",
            (Function<MetricsConfig, Integer>)
                MetricsConfig::getBlockPublishingPerformanceWarningLocalThreshold),
        Arguments.of(
            "--Xmetrics-block-publishing-timing-tracking-warning-builder-threshold",
            (Function<MetricsConfig, Integer>)
                MetricsConfig::getBlockPublishingPerformanceWarningBuilderThreshold));
  }
}
