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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.genesis.GenesisData;
import tech.pegasys.teku.storage.client.RecentChainData;

class ClMeasurementControllerTest {

  // the minimal preset's epochs have 8 slots
  private final Spec spec = TestSpecFactory.createMinimalGloas();

  @AfterEach
  void tearDown() {
    ClVoteMeasurement.configure(Map.of());
  }

  @Test
  void shouldBeSelectedByAnyClFamily() {
    assertThat(ClMeasurementController.isSelected(events("cl"))).isTrue();
    assertThat(ClMeasurementController.isSelected(events("cl-ptc"))).isTrue();
    assertThat(ClMeasurementController.isSelected(events("cl-attestation"))).isTrue();
    assertThat(ClMeasurementController.isSelected(events("orbit"))).isTrue();
    assertThat(ClMeasurementController.isSelected(events("pq"))).isFalse();
  }

  @Test
  void shouldStartOrbitAtTheFirstPqSlotAndKeepItsContext() {
    final Spec pqAtEpochOne = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
    final RecentChainData recentChainData = mock(RecentChainData.class);
    when(recentChainData.getGenesisData())
        .thenReturn(Optional.of(new GenesisData(UInt64.ZERO, Bytes32.ZERO)));
    when(recentChainData.getGenesisTime()).thenReturn(UInt64.ZERO);
    final List<TelemetryEvent> contexts = new ArrayList<>();
    final ClMeasurementController controller =
        new ClMeasurementController(
            pqAtEpochOne,
            recentChainData,
            recordingContexts(contexts, "orbit"),
            "v26.12.0",
            new ClMeasurementMetrics(new StubMetricsSystem()),
            Optional.empty(),
            Optional.empty());
    try {
      controller.onSlot(UInt64.valueOf(7));
      assertThat(OrbitMeasurement.isEnabled()).isFalse();
      assertThat(contexts).isEmpty();

      controller.onSlot(UInt64.valueOf(8));
      controller.onSlot(UInt64.valueOf(16));

      assertThat(OrbitMeasurement.isEnabled()).isTrue();
      assertThat(contexts).hasSize(1);
      @SuppressWarnings("unchecked")
      final Map<String, Object> data = (Map<String, Object>) contexts.getFirst().data();
      assertThat(data)
          .containsEntry(
              "fork_digest",
              pqAtEpochOne.computeForkDigest(Bytes32.ZERO, UInt64.ONE).toHexString());
    } finally {
      controller.stop();
    }
    assertThat(OrbitMeasurement.isEnabled()).isFalse();
  }

  private static TelemetryEvents recordingContexts(
      final List<TelemetryEvent> contexts, final String family) {
    return new TelemetryEvents() {
      @Override
      public boolean isEnabled(final String selector) {
        return selector.equals(family);
      }

      @Override
      public TimePoint now() {
        return new TimePoint("22222222-2222-4222-8222-222222222222", 1L, 1L);
      }

      @Override
      public void publishContext(final TelemetryEvent context) {
        contexts.add(context);
      }

      @Override
      public void emit(final TelemetryEvent event) {}

      @Override
      public void close() {}
    };
  }

  @Test
  void shouldRejectSlotPositionsBeyondTheNetworksEpoch() {
    assertThatThrownBy(
            () -> controller(events("cl-attestation"), Optional.empty(), Optional.of(List.of(8))))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageStartingWith("--telemetry-attestation-slots: ")
        .hasMessageContaining("8 slots");
    assertThatThrownBy(
            () -> controller(events("cl-ptc"), Optional.of(List.of(0, 31)), Optional.empty()))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageStartingWith("--telemetry-ptc-slots: ");
  }

  @Test
  void shouldTrackDutiesOnlyOfEnabledProfiles() {
    controller(events("cl-ptc"), Optional.of(List.of(7)), Optional.empty());

    assertThat(ClVoteMeasurement.isTrackingDuties(ClVoteMeasurement.VoteKind.PAYLOAD_ATTESTATION))
        .isTrue();
    assertThat(ClVoteMeasurement.isTrackingDuties(ClVoteMeasurement.VoteKind.SINGLE_ATTESTATION))
        .isFalse();
  }

  private ClMeasurementController controller(
      final TelemetryEvents events,
      final Optional<List<Integer>> ptcSlots,
      final Optional<List<Integer>> attestationSlots) {
    return new ClMeasurementController(
        spec,
        mock(RecentChainData.class),
        events,
        "v26.12.0",
        new ClMeasurementMetrics(new StubMetricsSystem()),
        ptcSlots,
        attestationSlots);
  }

  private static TelemetryEvents events(final String... families) {
    final Set<String> enabled = Set.of(families);
    return new TelemetryEvents() {
      @Override
      public boolean isEnabled(final String family) {
        return enabled.contains(family);
      }

      @Override
      public TimePoint now() {
        return new TimePoint("22222222-2222-4222-8222-222222222222", 1L, 1L);
      }

      @Override
      public void publishContext(final TelemetryEvent context) {}

      @Override
      public void emit(final TelemetryEvent event) {}

      @Override
      public void close() {}
    };
  }
}
