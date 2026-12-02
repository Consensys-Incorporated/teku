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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

class PqTrafficTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long MILLI = 1_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  // the telemetry clock's monotonic time when measuring starts
  private static final long START_MONO = 7 * SECOND + 3 * MILLI;
  private static final UUID PROCESS_ID = UUID.fromString("55555555-5555-4555-8555-555555555555");
  private static final String TOPIC = "/eth2/12345678/beacon_aggregate_and_proof/ssz_snappy";
  private static final String OTHER_TOPIC = "/eth2/87654321/beacon_aggregate_and_proof/ssz_snappy";

  private final AtomicLong monoNanos = new AtomicLong(START_MONO);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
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
        public void publishContext(final TelemetryEvent context) {}

        @Override
        public void emit(final TelemetryEvent event) {
          records.add(event);
        }

        @Override
        public void close() {}
      };

  @BeforeEach
  void setUp() {
    PqTraffic.clearTopics();
  }

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
    PqTraffic.clearTopics();
  }

  private void start() {
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(12),
            "v26.12.0",
            Optional.empty(),
            Optional.empty(),
            Optional.empty()),
        events,
        new PqMeasurementMetrics(metricsSystem),
        monoNanos::get);
  }

  @Test
  void shouldCountCopiesIntoTheirBuckets() {
    PqTraffic.topicSubscribed(TOPIC);
    start();
    at(50 * MILLI);
    PqTraffic.received(TOPIC, 1000);
    PqTraffic.received(TOPIC, 1000);
    at(250 * MILLI);
    PqTraffic.sent(TOPIC, 900);
    at(999 * MILLI);
    PqTraffic.received(TOPIC, 5);
    // not an aggregate topic this node subscribed to
    PqTraffic.received("/eth2/12345678/beacon_block/ssz_snappy", 100_000);
    assertThat(records).isEmpty();

    // the window closes, and the copy is counted in the next one
    at(SECOND + 10 * MILLI);
    PqTraffic.sent(TOPIC, 7);

    assertThat(records).hasSize(1);
    final TelemetryEvent record = records.getFirst();
    assertThat(record.name()).isEqualTo("pq.aggregate_traffic");
    // the window close, labelled from the anchor
    assertThat(record.timestampUnixNanos()).isEqualTo(START_UNIX + START_MONO + SECOND);
    final Map<String, Object> data = data(record);
    assertThat(data)
        .containsEntry("topic", TOPIC)
        .containsEntry("bucket_ns", "100000000")
        .containsEntry(
            "window_start",
            Map.of(
                "process_id",
                PROCESS_ID.toString(),
                "unix_ns",
                Long.toString(START_UNIX + START_MONO),
                "mono_ns",
                Long.toString(START_MONO)));
    assertThat(map(data.get("rx_scope")))
        .containsEntry("copy_basis", "all_received_copies")
        .containsEntry("payload_encoding", "compressed");
    assertThat(map(data.get("tx_scope"))).containsEntry("copy_basis", "per_recipient");
    final List<Map<String, Object>> buckets = buckets(record);
    assertThat(buckets).hasSize(10);
    assertThat(buckets.get(0))
        .containsEntry("rx", counts(2000, 2))
        .containsEntry("tx", counts(0, 0));
    assertThat(buckets.get(2))
        .containsEntry("rx", counts(0, 0))
        .containsEntry("tx", counts(900, 1));
    assertThat(buckets.get(9)).containsEntry("rx", counts(5, 1));
    assertThat(buckets.get(5)).containsEntry("rx", counts(0, 0)).containsEntry("tx", counts(0, 0));

    at(2 * SECOND);
    PqTraffic.tick();
    assertThat(buckets(records.get(1)).getFirst()).containsEntry("tx", counts(7, 1));
  }

  @Test
  void shouldEmitIdleWindowsAndEachTopic() {
    PqTraffic.topicSubscribed(TOPIC);
    PqTraffic.topicSubscribed(OTHER_TOPIC);
    start();
    at(3 * SECOND + 500 * MILLI);
    PqTraffic.tick();

    assertThat(records).hasSize(6);
    assertThat(records)
        .extracting(record -> data(record).get("topic"))
        .containsExactly(TOPIC, OTHER_TOPIC, TOPIC, OTHER_TOPIC, TOPIC, OTHER_TOPIC);
    records.forEach(
        record ->
            assertThat(buckets(record))
                .allSatisfy(
                    bucket ->
                        assertThat(bucket)
                            .containsEntry("rx", counts(0, 0))
                            .containsEntry("tx", counts(0, 0))));
    assertThat(map(data(records.get(4)).get("window_start")).get("mono_ns"))
        .isEqualTo(Long.toString(START_MONO + 2 * SECOND));
  }

  @Test
  void shouldMarkBucketsBeforeATopicWasSubscribedNotObserved() {
    start();
    at(250 * MILLI);
    PqTraffic.topicSubscribed(TOPIC);
    at(300 * MILLI);
    PqTraffic.received(TOPIC, 10);
    at(SECOND);
    PqTraffic.tick();

    final List<Map<String, Object>> buckets = buckets(records.getFirst());
    assertThat(buckets.get(0)).containsEntry("rx", Map.of("missing", "not_observed"));
    // subscribed partway into bucket 2
    assertThat(buckets.get(2)).containsEntry("tx", Map.of("missing", "not_observed"));
    assertThat(buckets.get(3)).containsEntry("rx", counts(10, 1));

    // the next window is observed throughout
    at(2 * SECOND);
    PqTraffic.tick();
    assertThat(buckets(records.get(1)).getFirst()).containsEntry("rx", counts(0, 0));
  }

  @Test
  void shouldNotRecordWindowsClosedBeforeATopicWasSubscribed() {
    start();
    at(11 * SECOND + 900 * MILLI);
    PqTraffic.topicSubscribed(TOPIC);
    at(12 * SECOND);
    PqTraffic.tick();

    assertThat(records).hasSize(1);
    final List<Map<String, Object>> buckets = buckets(records.getFirst());
    assertThat(map(data(records.getFirst()).get("window_start")).get("mono_ns"))
        .isEqualTo(Long.toString(START_MONO + 11 * SECOND));
    assertThat(buckets.get(8)).containsEntry("rx", Map.of("missing", "not_observed"));
    assertThat(buckets.get(9)).containsEntry("rx", counts(0, 0));
  }

  @Test
  void shouldLeaveAnUnsubscribedTopicsUnfinishedWindowUnknown() {
    PqTraffic.topicSubscribed(TOPIC);
    start();
    at(1500 * MILLI);
    PqTraffic.received(TOPIC, 10);
    PqTraffic.topicUnsubscribed(TOPIC);
    PqTraffic.received(TOPIC, 10);
    at(5 * SECOND);
    PqTraffic.tick();

    // only the window closed before it left
    assertThat(records).hasSize(1);
  }

  @Test
  void shouldSkipIdleWindowsBeyondTheCatchUpBound() {
    PqTraffic.topicSubscribed(TOPIC);
    start();
    at(10 * MILLI);
    PqTraffic.received(TOPIC, 3);
    at((PqTraffic.MAX_CATCH_UP_WINDOWS + 11) * SECOND);
    PqTraffic.tick();

    // the window with the copy, then the latest idle windows
    assertThat(records).hasSize(1 + PqTraffic.MAX_CATCH_UP_WINDOWS);
    assertThat(buckets(records.getFirst()).getFirst()).containsEntry("rx", counts(3, 1));
    assertThat(map(data(records.getLast()).get("window_start")).get("mono_ns"))
        .isEqualTo(Long.toString(START_MONO + (PqTraffic.MAX_CATCH_UP_WINDOWS + 10) * SECOND));
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "summary_evictions_total",
                "pq.aggregate_traffic"))
        .isEqualTo(10);
  }

  @Test
  void shouldFlushClosedWindowsOnStopButNotTheUnfinishedOne() {
    PqTraffic.topicSubscribed(TOPIC);
    start();
    at(2 * SECOND + 400 * MILLI);
    PqMeasurement.stop();

    assertThat(records).hasSize(2);
  }

  @Test
  void shouldCountNothingWhileNotMeasuring() {
    PqTraffic.topicSubscribed(TOPIC);
    PqTraffic.received(TOPIC, 10);
    assertThat(PqTraffic.isMeasured(TOPIC)).isFalse();
    start();
    assertThat(PqTraffic.isMeasured(TOPIC)).isTrue();
    assertThat(PqTraffic.isMeasured(OTHER_TOPIC)).isFalse();
  }

  private void at(final long sinceStart) {
    monoNanos.set(START_MONO + sinceStart);
  }

  private static Map<String, Object> counts(final long bytes, final long copies) {
    return Map.of("payload_bytes", bytes, "message_copies", copies);
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> buckets(final TelemetryEvent event) {
    return (List<Map<String, Object>>) data(event).get("buckets");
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
