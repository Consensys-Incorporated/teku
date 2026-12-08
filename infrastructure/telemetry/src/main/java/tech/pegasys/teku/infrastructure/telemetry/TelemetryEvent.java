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

import static com.google.common.base.Preconditions.checkNotNull;

import java.util.Map;
import java.util.Optional;

/**
 * One telemetry event, before its envelope is added.
 *
 * <p>Each data entry becomes a {@code <family>.<key>} log attribute. Values may be strings,
 * integral numbers, booleans, doubles, {@link TimePoint}s, and maps (with string keys) and lists of
 * these, nested; nested structure is kept. Null values are invalid.
 *
 * @param name the registered event name, {@code <family>.<event>}
 * @param timestampUnixNanos the source event time, UTC nanoseconds since the Unix epoch
 * @param data the event's data fields
 * @param errorType the bounded {@code error.type} of a failure outcome, if any
 * @param family the selector of the family the event belongs to, when its name alone doesn't say:
 *     families such as {@code cl-ptc} share the {@code eth.cl} event names with {@code cl}, each
 *     with its own context
 */
public record TelemetryEvent(
    String name,
    long timestampUnixNanos,
    Map<String, ?> data,
    Optional<String> errorType,
    Optional<String> family) {

  public TelemetryEvent(
      final String name,
      final long timestampUnixNanos,
      final Map<String, ?> data,
      final Optional<String> errorType,
      final Optional<String> family) {
    this.name = checkNotNull(name);
    this.timestampUnixNanos = timestampUnixNanos;
    this.data = checkNotNull(data);
    this.errorType = checkNotNull(errorType);
    this.family = checkNotNull(family);
  }

  /** An event of the family its name's namespace names. */
  public TelemetryEvent(
      final String name,
      final long timestampUnixNanos,
      final Map<String, ?> data,
      final Optional<String> errorType) {
    this(name, timestampUnixNanos, data, errorType, Optional.empty());
  }

  public static TelemetryEvent of(
      final String name, final long timestampUnixNanos, final Map<String, ?> data) {
    return new TelemetryEvent(name, timestampUnixNanos, data, Optional.empty());
  }

  public static TelemetryEvent of(
      final String name, final TimePoint time, final Map<String, ?> data) {
    return of(name, time.unixNanos(), data);
  }

  public TelemetryEvent withErrorType(final String errorType) {
    return new TelemetryEvent(name, timestampUnixNanos, data, Optional.of(errorType), family);
  }

  /** This event, as one of the family with this selector. */
  public TelemetryEvent inFamily(final String selector) {
    return new TelemetryEvent(name, timestampUnixNanos, data, errorType, Optional.of(selector));
  }
}
