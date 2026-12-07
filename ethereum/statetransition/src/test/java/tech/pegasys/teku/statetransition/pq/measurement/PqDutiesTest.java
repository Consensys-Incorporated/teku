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

package tech.pegasys.teku.statetransition.pq.measurement;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

class PqDutiesTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long MILLI = 1_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  private static final UUID PROCESS_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
  private static final UInt64 SLOT = UInt64.valueOf(1000);
  private static final String TOPIC = "/eth2/12345678/beacon_aggregate_and_proof/ssz_snappy";

  private final AtomicLong monoNanos = new AtomicLong(SECOND);
  private final List<TelemetryEvent> records = new ArrayList<>();

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return family.equals("pq");
        }

        @Override
        public TimePoint now() {
          return new TimePoint(
              PROCESS_ID.toString(), START_UNIX + monoNanos.get(), monoNanos.get());
        }

        @Override
        public void publishContext(final TelemetryEvent context) {
          records.add(context);
        }

        @Override
        public void emit(final TelemetryEvent event) {
          records.add(event);
        }

        @Override
        public void close() {}
      };

  @BeforeEach
  void setUp() {
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.fromHexString("0x11" + "11".repeat(31)),
            UInt64.valueOf(1_799_988_000L),
            Duration.ofSeconds(12),
            "v26.12.0",
            Optional.empty(),
            Optional.of(8),
            Optional.empty()),
        events,
        new PqMeasurementMetrics(new StubMetricsSystem()),
        monoNanos::get);
    records.clear();
  }

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
  }

  @Test
  void shouldScheduleCommitteeDutyAtTheLowestLocalPositionOnSubscription() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 2), attesterDuty(9, 3, 1)));
    // nothing is known before the aggregator subscribes
    assertThat(records).isEmpty();

    PqDuties.aggregatorsSubscribed(
        List.of(
            new PqDuties.AggregatorSubscription(SLOT, 3, 7),
            new PqDuties.AggregatorSubscription(SLOT, 3, 9)));

    assertThat(records).extracting(TelemetryEvent::name).containsExactly("pq.duty_scheduled");
    final Map<String, Object> scheduled = data(records.getFirst());
    assertThat(scheduled)
        .containsEntry("duty", ref("aggregate-1000-3"))
        .containsEntry("revision", 0L)
        .containsEntry("kind", "committee")
        .containsEntry("slot", 1000L)
        .containsEntry("aggregator_position", 1L)
        .containsEntry("committee_index", 3L)
        .containsEntry("committee_members", 128L)
        .containsEntry("committees_per_slot", 16L)
        .containsEntry("collection_unix_ns", Long.toString(collection(1)))
        .containsEntry("scheduled_publish_unix_ns", Long.toString(broadcast(1)));
    assertThat(records.getFirst().timestampUnixNanos()).isEqualTo(START_UNIX + SECOND);
  }

  @Test
  void shouldNotScheduleADutyWhoseScheduleWasNotServed() {
    PqDuties.aggregatorsSubscribed(List.of(new PqDuties.AggregatorSubscription(SLOT, 3, 7)));

    assertThat(records).isEmpty();
  }

  @Test
  void shouldScheduleOnceAndSupersedeAChangedSchedule() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 2)));
    subscribe(7, 3);
    subscribe(7, 3);
    assertThat(records).hasSize(1);

    // a reorg moved the validator up the aggregation committee
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 0)));
    subscribe(7, 3);

    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("pq.duty_scheduled", "pq.duty_completed", "pq.duty_scheduled");
    assertThat(data(records.get(1)))
        .containsEntry("revision", 0L)
        .containsEntry("outcome", "superseded")
        .containsEntry("reason", "reorg")
        .containsEntry("collection_closed", Map.of("missing", "not_reached"));
    assertThat(records.get(1).errorType()).isEmpty();
    assertThat(data(records.get(2)))
        .containsEntry("revision", 1L)
        .containsEntry("aggregator_position", 0L);
  }

  @Test
  void shouldCompletePublishedCommitteeDuty() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 0)));
    subscribe(7, 3);
    monoNanos.addAndGet(4 * SECOND);
    PqDuties.committeeCollected(SLOT, 3, 90, 90);
    monoNanos.addAndGet(700 * MILLI);
    publish(3, Optional.empty());

    final TelemetryEvent completed = records.getLast();
    assertThat(completed.name()).isEqualTo("pq.duty_completed");
    final Map<String, Object> data = data(completed);
    assertThat(data)
        .containsEntry("duty", ref("aggregate-1000-3"))
        .containsEntry("outcome", "published")
        .containsEntry("reason", "none")
        .containsEntry("available_signers", 90L)
        .containsEntry("selected_signers", 90L);
    assertThat(map(data.get("collection_closed")).get("mono_ns"))
        .isEqualTo(Long.toString(5 * SECOND));
    assertThat(map(data.get("published_at")).get("mono_ns"))
        .isEqualTo(Long.toString(5 * SECOND + 700 * MILLI));
    assertThat(map(data.get("publication"))).containsKey("id");
    assertThat(completed.errorType()).isEmpty();

    // the publication refers to the duty's revision
    final Map<String, Object> published =
        data(
            records.stream()
                .filter(record -> record.name().equals("pq.aggregate_publication"))
                .findFirst()
                .orElseThrow());
    assertThat(published)
        .containsEntry("duty", ref("aggregate-1000-3"))
        .containsEntry("duty_revision", 0L)
        .containsEntry("publication", data.get("publication"));
  }

  @Test
  void shouldLeaveAPublicationAfterItsTargetToTheAnalysis() {
    PqDuties.attesterDutiesServed(
        List.of(
            new PqDuties.AttesterDuty(
                SLOT, 7, 3, 0, 128, 16, START_UNIX, START_UNIX + 2 * SECOND)));
    subscribe(7, 3);
    monoNanos.addAndGet(3 * SECOND);
    publish(3, Optional.empty());

    // two seconds after its nominal target: still published, and neither late nor abandoned
    assertThat(data(records.getLast()))
        .containsEntry("outcome", "published")
        .doesNotContainKey("late")
        .doesNotContainKey("deadline_unix_ns");
    assertThat(map(data(records.getLast()).get("published_at")).get("unix_ns"))
        .isEqualTo(Long.toString(START_UNIX + 4 * SECOND));
  }

  @Test
  void shouldCloseCommitteeDutyOnce() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 0)));
    subscribe(7, 3);
    PqDuties.committeeEnded(SLOT, 3, "suppressed", "already_covered");
    // the validator API then sees no aggregate, and its no_inputs doesn't replace the outcome
    PqDuties.committeeEnded(SLOT, 3, "no_inputs", "no_inputs");

    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("pq.duty_scheduled", "pq.duty_completed");
    assertThat(data(records.getLast()))
        .containsEntry("outcome", "suppressed")
        .containsEntry("reason", "already_covered")
        .doesNotContainKey("deadline_unix_ns");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void shouldRecordFailedAndSuppressedPublications() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 0), attesterDuty(8, 4, 0)));
    subscribe(7, 3);
    subscribe(8, 4);
    publish(3, Optional.of("duplicate"));
    publish(4, Optional.of("other"));

    final List<Map<String, Object>> completed =
        records.stream()
            .filter(record -> record.name().equals("pq.duty_completed"))
            .map(PqDutiesTest::data)
            .toList();
    assertThat(completed)
        .extracting(d -> d.get("outcome") + ":" + d.get("reason"))
        .containsExactly("suppressed:duplicate_suppressed", "failed:other");
    assertThat(
            records.stream()
                .filter(record -> record.name().equals("pq.duty_completed"))
                .map(record -> record.errorType().orElse("")))
        .containsExactly("", "other");
  }

  @Test
  void shouldRecordAStalePublicationAsSuppressed() {
    PqDuties.attesterDutiesServed(List.of(attesterDuty(7, 3, 0)));
    subscribe(7, 3);
    publication(3).stale();

    final List<TelemetryEvent> completed =
        records.stream().filter(record -> record.name().equals("pq.duty_completed")).toList();
    assertThat(completed).hasSize(1);
    assertThat(data(completed.getFirst()))
        .containsEntry("outcome", "suppressed")
        .containsEntry("reason", "other")
        .doesNotContainKey("published_at");
    assertThat(completed.getFirst().errorType()).isEmpty();
  }

  @Test
  void shouldTrackProposalDutyFromKnownToPublished() {
    final long proposalTime = START_UNIX + 12 * SECOND;
    PqDuties.proposalKnown(SLOT, proposalTime);
    // repeated slot checks don't schedule it again
    PqDuties.proposalKnown(SLOT, proposalTime);
    monoNanos.addAndGet(12 * SECOND);
    final TreeMap<UInt64, Long> claims = new TreeMap<>();
    claims.put(UInt64.valueOf(999), 300L);
    claims.put(UInt64.valueOf(998), 12L);
    PqDuties.proposalSelected(
        SLOT,
        Bytes32.fromHexString("0x22" + "22".repeat(31)),
        5,
        claims,
        List.of("op-7"),
        List.of(Map.of("topic", TOPIC, "transport", "gossipsub", "gossip_message_id", "0xbbbb")));
    monoNanos.addAndGet(400 * MILLI);
    final PqDuties.Publication publication = PqDuties.proposalPublication(SLOT);
    publication.invoked();
    monoNanos.addAndGet(5 * MILLI);
    publication.returned(Optional.empty());

    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("pq.duty_scheduled", "pq.duty_completed");
    assertThat(data(records.getFirst()))
        .containsEntry("duty", ref("proposal-1000"))
        .containsEntry("kind", "proposal")
        .containsEntry("scheduled_publish_unix_ns", Long.toString(proposalTime));
    final Map<String, Object> completed = data(records.getLast());
    assertThat(completed)
        .containsEntry("outcome", "published")
        .containsEntry("parent_root", "0x" + "22".repeat(32))
        .containsEntry("attestation_records", 5L)
        .containsEntry("selected_operations", List.of(ref("op-7")))
        .containsEntry(
            "reused_messages",
            List.of(
                Map.of("topic", TOPIC, "transport", "gossipsub", "gossip_message_id", "0xbbbb")))
        .containsEntry(
            "claims_by_slot",
            List.of(Map.of("slot", 998L, "claims", 12L), Map.of("slot", 999L, "claims", 300L)));
    assertThat(map(completed.get("selection_time")).get("mono_ns"))
        .isEqualTo(Long.toString(13 * SECOND));
    assertThat(map(completed.get("published_at")).get("mono_ns"))
        .isEqualTo(Long.toString(13 * SECOND + 400 * MILLI));
  }

  @Test
  void shouldNotRecordPublicationOfABlockWithoutAProposalDuty() {
    assertThat(PqDuties.proposalPublication(SLOT).isRecording()).isFalse();
  }

  @Test
  void shouldRecordFailedProposalPublication() {
    PqDuties.proposalKnown(SLOT, START_UNIX);
    final PqDuties.Publication publication = PqDuties.proposalPublication(SLOT);
    publication.invoked();
    publication.returned(Optional.of("no_peers"));

    final TelemetryEvent completed = records.getLast();
    assertThat(data(completed))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "other")
        .containsEntry("selection_time", Map.of("missing", "not_reached"))
        .containsEntry("selected_operations", List.of());
    assertThat(completed.errorType()).contains("other");
  }

  private void subscribe(final int validatorIndex, final int committeeIndex) {
    PqDuties.aggregatorsSubscribed(
        List.of(new PqDuties.AggregatorSubscription(SLOT, committeeIndex, validatorIndex)));
  }

  private void publish(final int committeeIndex, final Optional<String> failure) {
    publication(committeeIndex).returned(failure);
  }

  private PqMeasurement.Publication publication(final int committeeIndex) {
    final PqMeasurement.Vote vote =
        new PqMeasurement.Vote(
            SLOT,
            Optional.of(UInt64.valueOf(committeeIndex)),
            Bytes32.ZERO,
            3,
            10,
            Bytes.fromHexString("0x0906"));
    return PqMeasurement.publication(
        TOPIC,
        Bytes.fromHexString("0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
        vote,
        new PqMeasurement.Sizes(1, 1, 1));
  }

  private static PqDuties.AttesterDuty attesterDuty(
      final int validatorIndex, final int committeeIndex, final int position) {
    return new PqDuties.AttesterDuty(
        SLOT,
        validatorIndex,
        committeeIndex,
        position,
        128,
        16,
        collection(position),
        broadcast(position));
  }

  private static long collection(final int position) {
    return START_UNIX + 12 * SECOND + (4000 + 500L * position) * MILLI;
  }

  private static long broadcast(final int position) {
    return START_UNIX + 12 * SECOND + (6000 + 500L * position) * MILLI;
  }

  private static Map<String, Object> ref(final String id) {
    return Map.of("process_id", PROCESS_ID.toString(), "id", id);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent event) {
    return (Map<String, Object>) event.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(final Object value) {
    return (Map<String, Object>) value;
  }
}
