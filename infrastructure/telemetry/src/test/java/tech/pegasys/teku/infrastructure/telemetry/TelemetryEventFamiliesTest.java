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
    assertThatThrownBy(() -> TelemetryEventFamilies.parse("pq", List.of()))
        .hasMessageContaining("registers no telemetry event families");
  }

  @Test
  void shouldRegisterTheClAndOrbitFamilies() {
    assertThat(TelemetryEventFamilies.parse("cl")).containsExactly(TelemetryEventFamilies.CL);
    assertThatThrownBy(() -> TelemetryEventFamilies.parse("pq"))
        .hasMessageContaining("Registered families: cl,cl-ptc,cl-attestation,orbit");
  }

  @Test
  void shouldRegisterOrbitAsItsOwnFamily() {
    assertThat(TelemetryEventFamilies.parse("cl,orbit,cl-attestation"))
        .containsExactly(
            TelemetryEventFamilies.CL,
            TelemetryEventFamilies.ORBIT,
            TelemetryEventFamilies.CL_ATTESTATION);
    assertThat(TelemetryEventFamilies.ORBIT.explicit()).isFalse();
    assertThat(TelemetryEventFamilies.ORBIT.attributePrefix()).isEqualTo("eth.orbit.");
    assertThat(TelemetryEventFamilies.ORBIT.contextEventName()).isEqualTo("eth.orbit.context");
    assertThat(TelemetryEventFamilies.ORBIT.eventNames())
        .containsExactlyInAnyOrder(
            "eth.orbit.context",
            "eth.orbit.duty_scheduled",
            "eth.orbit.duty_completed",
            "eth.orbit.proposal_attempt",
            "eth.orbit.block_verification");
  }

  @Test
  void shouldRegisterTheVoteProfilesAsExplicitClFamilies() {
    assertThat(TelemetryEventFamilies.parse("cl,cl-ptc,cl-attestation"))
        .containsExactly(
            TelemetryEventFamilies.CL,
            TelemetryEventFamilies.CL_PTC,
            TelemetryEventFamilies.CL_ATTESTATION);
    assertThat(TelemetryEventFamilies.CL.explicit()).isFalse();
    assertThat(TelemetryEventFamilies.CL_PTC.explicit()).isTrue();
    assertThat(TelemetryEventFamilies.CL_PTC.attributePrefix()).isEqualTo("eth.cl.");
    assertThat(TelemetryEventFamilies.CL_PTC.contextEventName()).isEqualTo("eth.cl.context");
    assertThat(TelemetryEventFamilies.CL_PTC.eventNames())
        .containsExactlyInAnyOrder(
            "eth.cl.context", "eth.cl.object_publication", "eth.cl.object_received");
    assertThat(TelemetryEventFamilies.CL_ATTESTATION.eventNames())
        .containsExactlyInAnyOrder(
            "eth.cl.context",
            "eth.cl.object_publication",
            "eth.cl.object_received",
            "eth.cl.attestation_subscription");
  }

  @Test
  void shouldParseSlotPositionsInTheOrderGiven() {
    assertThat(TelemetryEventFamilies.parseSlotPositions("--x", "24,04,16,8"))
        .containsExactly(24, 4, 16, 8);
    assertThat(TelemetryEventFamilies.parseSlotPositions("--x", "0")).containsExactly(0);
    assertThat(TelemetryEventFamilies.parseSlotPositions("--x", "000,63")).containsExactly(0, 63);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        ",",
        "0,",
        ",0",
        "0,,2",
        "0, 2",
        " 0",
        "0\n",
        "+1",
        "-1",
        "1.5",
        "1e0",
        "\uff10",
        "64",
        "100",
        "0064",
        "99999999999",
        "0,0",
        "1,01"
      })
  void shouldRejectInvalidSlotPositions(final String value) {
    assertThatThrownBy(() -> TelemetryEventFamilies.parseSlotPositions("--x", value))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("--x");
  }

  @Test
  void shouldRegisterTheClFamilyUnderItsOwnNamespace() {
    assertThat(TelemetryEventFamilies.parse("cl")).containsExactly(TelemetryEventFamilies.CL);
    assertThat(TelemetryEventFamilies.CL.selector()).isEqualTo("cl");
    assertThat(TelemetryEventFamilies.CL.attributePrefix()).isEqualTo("eth.cl.");
    assertThat(TelemetryEventFamilies.CL.contextEventName()).isEqualTo("eth.cl.context");
    assertThat(TelemetryEventFamilies.CL.eventNames()).hasSize(5);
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
