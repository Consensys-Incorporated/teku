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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A captured timing point: UTC and monotonic nanoseconds, the latter from a fixed origin within the
 * emitting process. Monotonic subtraction is only meaningful between points of the same process.
 *
 * <p>As an event data value it is exported as {@code {process_id, unix_ns, mono_ns}}, with the
 * nanosecond values as decimal strings.
 */
public record TimePoint(String processId, long unixNanos, long monoNanos) {

  /** The point as a record's nested data: its process id and decimal nanoseconds. */
  public Map<String, Object> toData() {
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("process_id", processId);
    data.put("unix_ns", Long.toUnsignedString(unixNanos));
    data.put("mono_ns", Long.toUnsignedString(monoNanos));
    return data;
  }
}
