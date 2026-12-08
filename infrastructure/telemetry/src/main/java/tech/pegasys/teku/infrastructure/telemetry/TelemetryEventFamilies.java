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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** The telemetry event families this build can emit, and the {@code --telemetry-events} parser. */
public final class TelemetryEventFamilies {

  /**
   * The PQ measurement events of eth.telemetry/0.6 (github.com/ethDreamer/pq-measurement-spec):
   * aggregate dissemination and validation, committee proving, proof merging and duties.
   */
  public static final TelemetryEventFamily PQ =
      new TelemetryEventFamily(
          "pq",
          "pq.context",
          Set.of(
              "pq.context",
              "pq.aggregate_received",
              "pq.aggregate_processed",
              "pq.aggregate_publication",
              "pq.aggregate_traffic",
              "pq.validation_batch",
              "pq.operation_admitted",
              "pq.operation_completed",
              "pq.duty_scheduled",
              "pq.duty_completed"));

  /**
   * The consensus-object timing events of eth.telemetry/0.6 (registry 0.16.0, spec/cl.md and
   * spec/cl-stages.md of github.com/ethDreamer/pq-measurement-spec): publication, gossip receipt,
   * processing, and import, data availability and execution results of signed beacon blocks and
   * execution payload envelopes.
   */
  public static final TelemetryEventFamily CL =
      new TelemetryEventFamily(
          "cl",
          "eth.cl",
          "eth.cl.context",
          Set.of(
              "eth.cl.context",
              "eth.cl.object_publication",
              "eth.cl.object_received",
              "eth.cl.object_processed",
              "eth.cl.object_stage"));

  /**
   * The optional PTC vote timing profile of registry 0.16.0 (spec/cl-ptc.md): publication and
   * gossip receipt of individual payload attestation messages, under a context of their own.
   */
  public static final TelemetryEventFamily CL_PTC =
      new TelemetryEventFamily(
          "cl-ptc",
          "eth.cl",
          "eth.cl.context",
          Set.of("eth.cl.context", "eth.cl.object_publication", "eth.cl.object_received"),
          true);

  /**
   * The optional individual attestation timing profile of registry 0.16.0 (spec/cl-attestation.md):
   * publication and gossip receipt of single attestations, and the history of the attestation
   * subnets this node is subscribed to, under a context of their own.
   */
  public static final TelemetryEventFamily CL_ATTESTATION =
      new TelemetryEventFamily(
          "cl-attestation",
          "eth.cl",
          "eth.cl.context",
          Set.of(
              "eth.cl.context",
              "eth.cl.object_publication",
              "eth.cl.object_received",
              "eth.cl.attestation_subscription"),
          true);

  /**
   * Every family registered in this build. A family is added here alongside the code that emits its
   * events.
   */
  public static final List<TelemetryEventFamily> REGISTERED =
      List.of(PQ, CL, CL_PTC, CL_ATTESTATION);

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

  /** The longest epoch, in slots, whose positions a vote slot list can name. */
  public static final int MAX_SLOTS_PER_EPOCH = 64;

  /**
   * Parses the value of a vote slot list option, such as {@code --telemetry-ptc-slots=6,10,18,26}:
   * comma-separated zero-based slot positions within an epoch, in ASCII decimal digits with no
   * signs or whitespace. Leading zeros are allowed. Returns the positions in the order given.
   *
   * @throws IllegalArgumentException for an empty value or item, anything but digits, a repeated
   *     position, or one no epoch of {@link #MAX_SLOTS_PER_EPOCH} slots has
   */
  public static List<Integer> parseSlotPositions(final String option, final String value) {
    if (value == null || value.isEmpty()) {
      throw new IllegalArgumentException(option + " requires a comma-separated list of slots");
    }
    final List<Integer> positions = new ArrayList<>();
    for (final String item : value.split(",", -1)) {
      if (item.isEmpty()) {
        throw new IllegalArgumentException(option + " contains an empty slot: " + value);
      }
      for (int i = 0; i < item.length(); i++) {
        final char c = item.charAt(i);
        if (c < '0' || c > '9') {
          throw new IllegalArgumentException(
              option + " slot positions are decimal digits only: " + item);
        }
      }
      final String digits = item.replaceFirst("^0+(?=.)", "");
      final int position = digits.length() > 2 ? MAX_SLOTS_PER_EPOCH : Integer.parseInt(digits);
      if (position >= MAX_SLOTS_PER_EPOCH) {
        throw new IllegalArgumentException(
            option + " slot position " + item + " is beyond any epoch");
      }
      if (positions.contains(position)) {
        throw new IllegalArgumentException(option + " repeats slot position " + position);
      }
      positions.add(position);
    }
    return positions;
  }

  private static String describeRegistered(final Collection<TelemetryEventFamily> registered) {
    if (registered.isEmpty()) {
      return "This build registers no telemetry event families.";
    }
    return "Registered families: "
        + registered.stream().map(TelemetryEventFamily::selector).collect(Collectors.joining(","));
  }
}
