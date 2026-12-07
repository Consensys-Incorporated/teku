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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.storage.client.RecentChainData;

class PqMeasurementControllerTest {

  private final TelemetryEvents events = mock(TelemetryEvents.class);
  private final RecentChainData recentChainData = mock(RecentChainData.class);

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
  }

  @Test
  void isSelectedByThePqFamily() {
    when(events.isEnabled("pq")).thenReturn(true);
    assertThat(PqMeasurementController.isSelected(events)).isTrue();
    assertThat(PqMeasurementController.isSelected(TelemetryEvents.NOOP)).isFalse();
  }

  @Test
  void waitsForGenesis() {
    when(recentChainData.isPreGenesis()).thenReturn(true);

    controller(Map.of()).onSlot(UInt64.ONE);

    assertThat(PqMeasurement.isEnabled()).isFalse();
    verify(recentChainData).isPreGenesis();
    verifyNoMoreInteractions(events);
  }

  @Test
  void ignoresABlankHardwareReference() {
    // A blank reference is the same as none: the context then says the hardware is unknown
    controller(Map.of(PqMeasurementController.HARDWARE_REF_ENV, " ")).stop();
    assertThat(PqMeasurement.isEnabled()).isFalse();
  }

  private PqMeasurementController controller(final Map<String, String> environment) {
    return new PqMeasurementController(
        mock(Spec.class),
        recentChainData,
        events,
        "pq-devnet",
        "test",
        Optional.empty(),
        Optional.empty(),
        Map.of(),
        Optional.empty(),
        PqMeasurementMetrics.NOOP,
        environment::get);
  }
}
