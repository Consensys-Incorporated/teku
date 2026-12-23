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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.infrastructure.version.VersionProvider;

class TelemetryHeartbeatTest {

  private final TelemetryEvents events = mock(TelemetryEvents.class);
  private final TelemetryHeartbeat heartbeat = new TelemetryHeartbeat(events, "hoodi");

  @Test
  void shouldPublishContextThenNumberedHeartbeats() {
    final TimePoint first = new TimePoint("p", 1_000L, 10L);
    final TimePoint second = new TimePoint("p", 2_000L, 20L);
    when(events.isEnabled("teku_dev")).thenReturn(true);
    when(events.now()).thenReturn(first, first, second);

    heartbeat.start();
    heartbeat.beat();
    heartbeat.beat();

    final ArgumentCaptor<TelemetryEvent> context = ArgumentCaptor.forClass(TelemetryEvent.class);
    verify(events).publishContext(context.capture());
    assertThat(context.getValue().name()).isEqualTo("teku_dev.context");
    assertThat(context.getValue().timestampUnixNanos()).isEqualTo(1_000L);
    assertThat(context.getValue().data())
        .isEqualTo(
            Map.of("network", "hoodi", "client_version", VersionProvider.IMPLEMENTATION_VERSION));

    final ArgumentCaptor<TelemetryEvent> beats = ArgumentCaptor.forClass(TelemetryEvent.class);
    verify(events, times(2)).emit(beats.capture());
    final List<TelemetryEvent> emitted = beats.getAllValues();
    assertThat(emitted).extracting(TelemetryEvent::name).containsOnly("teku_dev.heartbeat");
    assertThat(emitted.get(0).data()).isEqualTo(Map.of("sequence", 1L, "at", first));
    assertThat(emitted.get(1).data()).isEqualTo(Map.of("sequence", 2L, "at", second));
    assertThat(emitted.get(1).timestampUnixNanos()).isEqualTo(2_000L);
  }

  @Test
  void shouldDoNothingWhenNotEnabled() {
    heartbeat.start();
    heartbeat.beat();

    verify(events, never()).publishContext(any());
    verify(events, never()).emit(any());
  }

  @Test
  void shouldNotBeARegisteredFamily() {
    assertThat(TelemetryEventFamilies.REGISTERED).doesNotContain(TelemetryHeartbeat.FAMILY);
  }
}
