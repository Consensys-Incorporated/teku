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

/**
 * Emits telemetry events of the families enabled by {@code --telemetry-events}.
 *
 * <p>Emitting never blocks: events are queued for export, and dropped and counted when the queue is
 * full. Producers should check {@link #isEnabled} before building an event's data.
 */
public interface TelemetryEvents extends AutoCloseable {

  TelemetryEvents NOOP =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return false;
        }

        @Override
        public TimePoint now() {
          return new TimePoint("", 0, 0);
        }

        @Override
        public void publishContext(final TelemetryEvent context) {}

        @Override
        public void emit(final TelemetryEvent event) {}

        @Override
        public void close() {}
      };

  /** Whether events of the family with this selector are exported. */
  boolean isEnabled(String family);

  /** The current time, as a timing point of this process. */
  TimePoint now();

  /**
   * Publishes the immutable context of the event's family. Events emitted afterwards reference it
   * by its context id. It is retained and announced again after an export failure, keeping its
   * original sequence number and payload, so that references to it stay resolvable.
   */
  void publishContext(TelemetryEvent context);

  /** Emits an event; dropped unless its family has published a context. */
  void emit(TelemetryEvent event);

  /** Exports what is queued, within a bounded time, and stops exporting. */
  @Override
  void close();
}
