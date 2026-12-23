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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TelemetryEventFamiliesTest {

  private static final TelemetryEventFamily PQ =
      new TelemetryEventFamily("pq", "pq.context", Set.of("pq.context", "pq.aggregate_received"));
  private static final TelemetryEventFamily OTHER =
      new TelemetryEventFamily("other", "other.context", Set.of("other.context"));
  private static final List<TelemetryEventFamily> REGISTERED = List.of(PQ, OTHER);

  @Test
  void shouldParseRegisteredSelectors() {
    assertThat(TelemetryEventFamilies.parse("pq", REGISTERED)).containsExactly(PQ);
    assertThat(TelemetryEventFamilies.parse("pq,pq", REGISTERED)).containsExactly(PQ);
    assertThat(TelemetryEventFamilies.parse("other,pq", REGISTERED)).containsExactly(OTHER, PQ);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "pq,",
        ",pq",
        "pq,,pq",
        "PQ",
        " pq",
        "pq ",
        "pq, other",
        "*",
        "pq.*",
        "pq*",
        "eth.cl",
        "pq,eth.cl",
        "pq.aggregate_received"
      })
  void shouldRejectInvalidSelectors(final String value) {
    assertThatThrownBy(() -> TelemetryEventFamilies.parse(value, REGISTERED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldRejectMissingValue() {
    assertThatThrownBy(() -> TelemetryEventFamilies.parse(null, REGISTERED))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldRejectEveryFamilyWhenNoneAreRegistered() {
    assertThat(TelemetryEventFamilies.REGISTERED).isEmpty();
    assertThatThrownBy(() -> TelemetryEventFamilies.parse("pq"))
        .hasMessageContaining("registers no telemetry event families");
  }

  @Test
  void shouldValidateFamilyDefinition() {
    assertThatThrownBy(() -> new TelemetryEventFamily("PQ", "PQ.context", Set.of("PQ.context")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new TelemetryEventFamily("pq", "pq.context", Set.of("pq.other")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new TelemetryEventFamily("pq", "pq.context", Set.of("pq.context", "eth.x")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new TelemetryEventFamily("pq", "pq.context", Set.of("pq.context", "pq.")))
        .isInstanceOf(IllegalArgumentException.class);
    // events must be in the family's namespace, which must be dot-separated names
    assertThatThrownBy(
            () -> new TelemetryEventFamily("cl", "eth.cl", "cl.context", Set.of("cl.context")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new TelemetryEventFamily("cl", "eth..cl", "eth..cl.a", Set.of("eth..cl.a")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldNameEventsAndAttributesByTheFamilysNamespace() {
    final TelemetryEventFamily namespaced =
        new TelemetryEventFamily(
            "cl", "eth.cl", "eth.cl.context", Set.of("eth.cl.context", "eth.cl.object_stage"));
    assertThat(namespaced.selector()).isEqualTo("cl");
    assertThat(namespaced.attributePrefix()).isEqualTo("eth.cl.");
    // by default the namespace is the selector
    assertThat(new TelemetryEventFamily("pq", "pq.context", Set.of("pq.context")).namespace())
        .isEqualTo("pq");
  }
}
