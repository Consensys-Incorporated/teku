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

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import tech.pegasys.teku.infrastructure.version.VersionProvider;

/**
 * A development aid that shows telemetry export working end to end: a {@code teku_dev.context}
 * record at startup, then a {@code teku_dev.heartbeat} every {@link #INTERVAL}. It reads no chain
 * data, so it behaves the same in a beacon node and a validator client.
 *
 * <p>{@code teku_dev} is not an {@code eth.telemetry} registered family, so it is enabled by the
 * hidden {@code --Xtelemetry-events-heartbeat-enabled} option rather than {@code
 * --telemetry-events}.
 */
public class TelemetryHeartbeat {

  public static final Duration INTERVAL = Duration.ofSeconds(12);
  static final String CONTEXT_EVENT = "teku_dev.context";
  static final String HEARTBEAT_EVENT = "teku_dev.heartbeat";
  public static final TelemetryEventFamily FAMILY =
      new TelemetryEventFamily("teku_dev", CONTEXT_EVENT, Set.of(CONTEXT_EVENT, HEARTBEAT_EVENT));

  private final TelemetryEvents events;
  private final String network;
  private final AtomicLong sequence = new AtomicLong();

  public TelemetryHeartbeat(final TelemetryEvents events, final String network) {
    this.events = events;
    this.network = network;
  }

  /** Publishes the context; heartbeats follow from {@link #beat()}. */
  public void start() {
    if (!events.isEnabled(FAMILY.selector())) {
      return;
    }
    final Map<String, Object> context = new LinkedHashMap<>();
    context.put("network", network);
    context.put("client_version", VersionProvider.IMPLEMENTATION_VERSION);
    events.publishContext(TelemetryEvent.of(CONTEXT_EVENT, events.now(), context));
  }

  /** Emits the next heartbeat, numbered from 1. */
  public void beat() {
    if (!events.isEnabled(FAMILY.selector())) {
      return;
    }
    final TimePoint at = events.now();
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("sequence", sequence.incrementAndGet());
    data.put("at", at);
    events.emit(TelemetryEvent.of(HEARTBEAT_EVENT, at, data));
  }
}
