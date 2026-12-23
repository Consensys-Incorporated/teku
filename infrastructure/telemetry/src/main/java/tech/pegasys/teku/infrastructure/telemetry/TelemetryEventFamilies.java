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

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** The telemetry event families this build can emit, and the {@code --telemetry-events} parser. */
public final class TelemetryEventFamilies {

  /**
   * Every family registered in this build. A family is added here alongside the code that emits its
   * events; none are defined on this branch, so {@code --telemetry-events} accepts no value.
   */
  public static final List<TelemetryEventFamily> REGISTERED = List.of();

  private TelemetryEventFamilies() {}

  public static Optional<TelemetryEventFamily> find(final String selector) {
    return REGISTERED.stream().filter(family -> family.selector().equals(selector)).findFirst();
  }

  /**
   * Parses a {@code --telemetry-events} value against {@link #REGISTERED}.
   *
   * @throws IllegalArgumentException for an empty value or item, a wildcard or unknown selector
   */
  public static Set<TelemetryEventFamily> parse(final String value) {
    return parse(value, REGISTERED);
  }

  /**
   * Parses a comma-separated list of selectors: case-sensitive, no whitespace, no empty items and
   * no wildcards. Repeating a selector is idempotent.
   */
  static Set<TelemetryEventFamily> parse(
      final String value, final Collection<TelemetryEventFamily> registered) {
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException(
          "--telemetry-events requires a comma-separated list of event families");
    }
    final Set<TelemetryEventFamily> families = new LinkedHashSet<>();
    for (final String selector : value.split(",", -1)) {
      if (selector.isEmpty()) {
        throw new IllegalArgumentException(
            "--telemetry-events contains an empty event family: " + value);
      }
      if (selector.contains("*")) {
        throw new IllegalArgumentException(
            "--telemetry-events does not accept wildcards: " + selector);
      }
      families.add(
          registered.stream()
              .filter(family -> family.selector().equals(selector))
              .findFirst()
              .orElseThrow(
                  () ->
                      new IllegalArgumentException(
                          "Unknown telemetry event family '"
                              + selector
                              + "'. "
                              + describeRegistered(registered))));
    }
    return families;
  }

  private static String describeRegistered(final Collection<TelemetryEventFamily> registered) {
    if (registered.isEmpty()) {
      return "This build registers no telemetry event families.";
    }
    return "Registered families: "
        + registered.stream().map(TelemetryEventFamily::selector).collect(Collectors.joining(","));
  }
}
