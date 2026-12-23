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

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.common.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventMetrics.DropReason;

/**
 * Maps a telemetry event to its OTLP log attributes: the {@code eth.telemetry.*} envelope, each
 * data field as a {@code <family>.<key>} attribute (scalars as typed scalars, maps and lists as
 * nested AnyValues) and an optional {@code error.type}.
 *
 * <p>Records beyond the bounds below are rejected rather than truncated by the SDK.
 */
final class TelemetryRecordAttributes {

  static final String SCHEMA_VERSION = "eth.telemetry/0.4";
  static final String MODE = "production";

  // Bounds on a record, so none is truncated by the SDK: larger records are dropped and counted
  static final int MAX_DATA_FIELDS = 96;
  static final int MAX_DEPTH = 8;
  static final int MAX_VALUES = 4_096;
  static final int MAX_STRING_LENGTH = 8_192;
  private static final int MAX_ERROR_TYPE_LENGTH = 128;

  static final AttributeKey<String> SCHEMA_VERSION_KEY =
      AttributeKey.stringKey("eth.telemetry.schema_version");
  static final AttributeKey<String> CONTEXT_ID_KEY =
      AttributeKey.stringKey("eth.telemetry.context_id");
  static final AttributeKey<String> MODE_KEY = AttributeKey.stringKey("eth.telemetry.mode");
  static final AttributeKey<Long> EVENT_SEQ_KEY = AttributeKey.longKey("eth.telemetry.event_seq");
  static final AttributeKey<String> ERROR_TYPE_KEY = AttributeKey.stringKey("error.type");

  // The envelope's four attributes and error.type, besides the data fields
  static final int MAX_ATTRIBUTES = MAX_DATA_FIELDS + 5;

  private TelemetryRecordAttributes() {}

  /** The envelope and data attributes of a record. */
  static Attributes of(
      final TelemetryEventFamily family,
      final String contextId,
      final long seq,
      final TelemetryEvent event)
      throws InvalidRecordException {
    final Map<String, ?> data = event.data();
    if (data.size() > MAX_DATA_FIELDS) {
      throw new InvalidRecordException(DropReason.RECORD_TOO_LARGE, "too many data fields");
    }
    final AttributesBuilder builder =
        Attributes.builder()
            .put(SCHEMA_VERSION_KEY, SCHEMA_VERSION)
            .put(CONTEXT_ID_KEY, contextId)
            .put(MODE_KEY, MODE)
            .put(EVENT_SEQ_KEY, seq);
    final int[] budget = {MAX_VALUES};
    for (final Map.Entry<String, ?> entry : data.entrySet()) {
      final String key = checkKey(entry.getKey());
      final String attribute = family.attributePrefix() + key;
      switch (entry.getValue()) {
        case String string -> builder.put(attribute, checkString(string, budget));
        case Long number -> builder.put(attribute, count(number, budget));
        case Integer number -> builder.put(attribute, count((long) number, budget));
        case Boolean bool -> builder.put(attribute, count(bool, budget));
        case Double number -> builder.put(attribute, checkDouble(number, budget));
        case null -> throw new InvalidRecordException(DropReason.RECORD_INVALID, "null " + key);
        default ->
            builder.put(AttributeKey.valueKey(attribute), toValue(entry.getValue(), 1, budget));
      }
    }
    if (event.errorType().isPresent()) {
      final String errorType = event.errorType().get();
      if (errorType.isEmpty() || errorType.length() > MAX_ERROR_TYPE_LENGTH) {
        throw new InvalidRecordException(DropReason.RECORD_INVALID, "invalid error.type");
      }
      builder.put(ERROR_TYPE_KEY, errorType);
    }
    return builder.build();
  }

  /** Converts a data value to an OTLP AnyValue, keeping its nested structure. */
  static Value<?> toValue(final Object value, final int depth, final int[] budget)
      throws InvalidRecordException {
    if (depth > MAX_DEPTH) {
      throw new InvalidRecordException(DropReason.RECORD_TOO_LARGE, "too deeply nested");
    }
    return switch (value) {
      case String string -> Value.of(checkString(string, budget));
      case Long number -> Value.of(count(number, budget));
      case Integer number -> Value.of(count((long) number, budget));
      case Boolean bool -> Value.of(count(bool, budget));
      case Double number -> Value.of(checkDouble(number, budget));
      case TimePoint point -> toValue(point.toData(), depth, budget);
      case Map<?, ?> map -> {
        count(map, budget);
        final Map<String, Value<?>> values = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
          if (!(entry.getKey() instanceof String key)) {
            throw new InvalidRecordException(DropReason.RECORD_INVALID, "non-string map key");
          }
          values.put(checkKey(key), toValue(entry.getValue(), depth + 1, budget));
        }
        yield Value.of(values);
      }
      case List<?> list -> {
        count(list, budget);
        final List<Value<?>> values = new ArrayList<>(list.size());
        for (final Object entry : list) {
          values.add(toValue(entry, depth + 1, budget));
        }
        yield Value.of(values);
      }
      case null -> throw new InvalidRecordException(DropReason.RECORD_INVALID, "null value");
      default ->
          throw new InvalidRecordException(
              DropReason.RECORD_INVALID, "unsupported value " + value.getClass().getSimpleName());
    };
  }

  private static String checkKey(final Object key) throws InvalidRecordException {
    if (!(key instanceof String string) || string.isEmpty()) {
      throw new InvalidRecordException(DropReason.RECORD_INVALID, "empty or missing key");
    }
    return string;
  }

  private static String checkString(final String value, final int[] budget)
      throws InvalidRecordException {
    if (value.length() > MAX_STRING_LENGTH) {
      throw new InvalidRecordException(DropReason.RECORD_TOO_LARGE, "string too long");
    }
    return count(value, budget);
  }

  private static double checkDouble(final double value, final int[] budget)
      throws InvalidRecordException {
    if (!Double.isFinite(value)) {
      throw new InvalidRecordException(DropReason.RECORD_INVALID, "non-finite number");
    }
    return count(value, budget);
  }

  private static <T> T count(final T value, final int[] budget) throws InvalidRecordException {
    if (--budget[0] < 0) {
      throw new InvalidRecordException(DropReason.RECORD_TOO_LARGE, "too many values");
    }
    return value;
  }

  static final class InvalidRecordException extends Exception {
    private final DropReason reason;

    InvalidRecordException(final DropReason reason, final String message) {
      super(message, null, false, false);
      this.reason = reason;
    }

    DropReason reason() {
      return reason;
    }
  }
}
