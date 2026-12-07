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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Claims;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Operation;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Plan;
import tech.pegasys.teku.statetransition.pq.timing.PqTiming;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

class PqMeasurementTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long MILLI = 1_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  private static final UUID PROCESS_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
  private static final String TOPIC = "/eth2/12345678/beacon_aggregate_and_proof/ssz_snappy";
  private static final Bytes GOSSIP_ID =
      Bytes.fromHexString("0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
  private static final Map<String, Object> MESSAGE =
      Map.of(
          "topic", TOPIC, "transport", "gossipsub", "gossip_message_id", GOSSIP_ID.toHexString());
  // the contract's example bitlist: 10 bits, signers at positions 0, 3 and 9
  private static final PqMeasurement.Vote VOTE =
      new PqMeasurement.Vote(
          UInt64.valueOf(1000),
          Optional.of(UInt64.valueOf(3)),
          Bytes32.ZERO,
          3,
          10,
          Bytes.fromHexString("0x0906"));
  private static final PqMeasurement.Sizes SIZES =
      new PqMeasurement.Sizes(180_400, 180_500, 180_000);

  private final AtomicLong monoNanos = new AtomicLong(5 * SECOND);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final List<TelemetryEvent> records = new ArrayList<>();
  private boolean enabled = true;

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return enabled && family.equals("pq");
        }

        @Override
        public TimePoint now() {
          final long mono = monoNanos.get() - 5 * SECOND;
          return new TimePoint(PROCESS_ID.toString(), START_UNIX + mono, mono);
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
    start();
  }

  private void start() {
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.fromHexString("0x11" + "11".repeat(31)),
            UInt64.valueOf(1_799_988_000L),
            Duration.ofSeconds(12),
            "v26.11.0",
            Optional.empty(),
            Optional.of(8),
            Optional.empty()),
        events,
        new PqMeasurementMetrics(metricsSystem),
        monoNanos::get);
  }

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
    // The exporter drops a record whose event isn't registered in the family
    assertThat(eventNames()).isSubsetOf(TelemetryEventFamilies.PQ.eventNames());
  }

  @Test
  void isANoOpUntilStarted() {
    PqMeasurement.stop();
    records.clear();

    assertThat(PqMeasurement.isEnabled()).isFalse();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.decoded(new Object(), VOTE, SIZES);
    attempt.validated("accepted");
    attempt.refused();
    assertThat(attempt.isRecording()).isFalse();
    assertThat(PqMeasurement.operation(this::committeeWorkload).run(() -> Bytes.of(7)))
        .isEqualTo(Bytes.of(7));
    PqMeasurement.publication(TOPIC, GOSSIP_ID, VOTE, SIZES).returned(Optional.empty());
    assertThat(PqMeasurement.timeAggregateProofVerification(new Object(), () -> Boolean.TRUE))
        .isTrue();

    assertThat(records).isEmpty();
  }

  @Test
  void doesNotStartUnlessThePqFamilyIsSelected() {
    PqMeasurement.stop();
    records.clear();
    enabled = false;

    start();

    assertThat(PqMeasurement.isEnabled()).isFalse();
    assertThat(records).isEmpty();
  }

  @Test
  void publishesTheContextFirst() {
    final TelemetryEvent context = records.getFirst();
    assertThat(context.name()).isEqualTo("pq.context");
    assertThat(context.timestampUnixNanos()).isEqualTo(START_UNIX);
    assertThat(data(context))
        .containsEntry("network", "pq-devnet")
        .containsEntry("genesis_unix_ns", "1799988000000000000")
        .containsEntry("slot_ns", "12000000000")
        .containsEntry("effective_prover_threads", 8L)
        .containsEntry("unavailable", List.of("prover_revision", "proof_parameters"))
        .containsEntry("metrics_node_ref", "deployment mapping of this process's eth.node.id")
        .containsEntry("instrumentation_revision", "teku-pq-measurement-0.6-v26.11.0")
        .containsEntry("aggregate_transports", PqMeasurement.AGGREGATE_TRANSPORTS)
        .containsKey("hooks")
        .doesNotContainKeys("prover_revision", "gossip_id_algorithm");
    assertThat(PqMeasurement.HOOKS)
        .containsEntry("validation_batching", "individual")
        .containsKey("validation_batch")
        .doesNotContainKeys("receipt", "publish");
    assertThat(PqMeasurement.AGGREGATE_TRANSPORTS).containsOnlyKeys("gossipsub");
    assertThat((String) data(context).get("hardware_ref")).startsWith("unavailable: ");
  }

  @Test
  @SuppressWarnings("unchecked")
  void declaresTheGossipsubTransport() {
    final Map<String, Object> gossipsub =
        (Map<String, Object>) PqMeasurement.AGGREGATE_TRANSPORTS.get("gossipsub");
    assertThat(gossipsub)
        .containsOnlyKeys("identity_rule", "receipt", "incomplete_receive", "publish")
        .containsEntry("identity_rule", ClMeasurement.GOSSIP_ID_RULE);
    assertThat((Map<String, Object>) gossipsub.get("receipt"))
        .containsEntry("decompression", "before")
        .containsEntry("deduplication", "before");
    assertThat((Map<String, Object>) gossipsub.get("incomplete_receive"))
        .containsEntry("coverage", "not_applicable");
    assertThat((Map<String, Object>) gossipsub.get("publish"))
        .containsEntry("acceptance", "peer_queue")
        .containsKeys("code_location", "origin_dispatch");
  }

  @Test
  void recordsAnAcceptedAggregateOnceThePoolKeepsIt() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    advance(5);
    attempt.submitted();
    advance(15);
    attempt.dispatched();
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    advance(20);
    attempt.validated("accepted");
    assertThat(eventNames()).containsExactly("pq.context", "pq.aggregate_received");

    advance(5);
    PqMeasurement.aggregatePooled(decoded, true, 128);

    final Map<String, Object> received = data(records.get(1));
    assertThat(received.get("message")).isEqualTo(MESSAGE);
    assertThat(received.get("received")).isEqualTo(time(0));

    final TelemetryEvent processed = records.get(2);
    assertThat(processed.name()).isEqualTo("pq.aggregate_processed");
    assertThat(processed.errorType()).isEmpty();
    assertThat(processed.timestampUnixNanos()).isEqualTo(START_UNIX + 45 * MILLI);
    assertThat(data(processed))
        .containsEntry("attempt", received.get("attempt"))
        .containsEntry("receipt_attempt", received.get("attempt"))
        .containsEntry("submitted", time(5))
        .containsEntry("admission", ACCEPTED)
        .containsEntry("started", time(20))
        .containsEntry("finished", time(40))
        .containsEntry("usable", time(45))
        .containsEntry("outcome", "accepted")
        .containsEntry("decision_stage", "validation")
        .containsEntry("pool_outcome", "inserted")
        .containsEntry("reason", "none")
        .containsEntry("closed", closed(45, "resolved"))
        .containsEntry("metadata_status", "decoded")
        .doesNotContainKey("pool_reason");
    assertThat(data(processed).get("vote"))
        .isEqualTo(
            Map.of(
                "slot",
                1000L,
                "committee_index",
                3L,
                "attestation_data_root",
                Bytes32.ZERO.toHexString(),
                "signers",
                3L,
                "aggregation_bits",
                Map.of("bit_length", 10L, "ssz", "0x0906"),
                "committee",
                Map.of("missing", "not_checked")));
    assertThat(data(processed).get("sizes"))
        .isEqualTo(
            Map.of(
                "ssz_bytes",
                180_400L,
                "compressed_payload_bytes",
                180_500L,
                "proof_bytes",
                180_000L));
  }

  @Test
  void takesTheValidatorsDecisionThoughThePoolKeepsTheAggregateFirst() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    advance(10);
    PqMeasurement.aggregateValidated(decoded, InternalValidationResult.ACCEPT);
    advance(2);
    // the attestation manager pools it before the gossip handler sees the result
    PqMeasurement.aggregatePooled(decoded, true, 6);
    advance(1);
    attempt.validated("accepted");

    assertThat(eventNames())
        .containsExactly("pq.context", "pq.aggregate_received", "pq.aggregate_processed");
    assertThat(data(records.getLast()))
        .containsEntry("outcome", "accepted")
        .containsEntry("finished", time(10))
        .containsEntry("usable", time(12))
        .containsEntry("pool_outcome", "inserted");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void recordsTheCommitteeValidationRead() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    PqMeasurement.aggregateCommittee(decoded, 10);
    attempt.validated("rejected");

    assertThat(vote(records.getLast()).get("committee"))
        .isEqualTo(Map.of("members", 10L, "state_root", Map.of("missing", "not_exposed")));
  }

  @Test
  void recordsAMissingState() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    PqMeasurement.aggregateStateMissing(decoded);
    attempt.validated("ignored");

    assertThat(vote(records.getLast()).get("committee"))
        .isEqualTo(Map.of("missing", "missing_state"));
    assertThat(data(records.getLast())).containsEntry("reason", "other");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void marksAVoteWithoutASingleCommitteeAndAnOversizedBitlist() {
    final PqMeasurement.Vote vote =
        new PqMeasurement.Vote(UInt64.ONE, Optional.empty(), Bytes32.ZERO, 5, 3000, Bytes.EMPTY);

    assertThat(vote.toData(Map.of("missing", "not_checked")))
        .containsEntry("committee_index", Map.of("missing", "invalid_committee_bits"))
        .containsEntry(
            "aggregation_bits", Map.of("bit_length", 3000L, "missing", "limit_exceeded"));
  }

  @Test
  void recordsTheAggregateProofVerificationTime() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    assertThat(
            PqMeasurement.timeAggregateProofVerification(
                decoded, () -> advanceAndReturn(15, Bytes.EMPTY)))
        .isEqualTo(Bytes.EMPTY);
    attempt.validated("rejected");

    assertThat(data(records.getLast()))
        .containsEntry("proof_verify_ns", Long.toString(15 * MILLI))
        .containsEntry("proof_verify_scope", "caller");
  }

  @Test
  void countsEvictedSummaries() {
    assertThat(counter("summary_evictions_total", "pq.aggregate_processed")).isZero();
    for (int i = 0; i <= PqMeasurement.MAX_AWAITING_POOL; i++) {
      final PqMeasurement.AggregateAttempt attempt =
          PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
      attempt.decoded(new Object(), VOTE, SIZES);
    }

    // the oldest is given up on, and recorded as interrupted rather than lost
    assertThat(counter("summary_evictions_total", "pq.aggregate_processed")).isEqualTo(1);
    assertThat(data(records.getLast()))
        .containsEntry("usable", Map.of("missing", "not_exposed"))
        .containsEntry("outcome", "pending")
        .containsEntry("reason", "none")
        .containsEntry("pool_outcome", "unknown")
        .containsEntry("closed", closed(0, "interrupted"))
        .doesNotContainKey("decision_stage");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void recordsAnAggregateTheKeptOnesAlreadyInclude() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    attempt.validated("accepted");
    PqMeasurement.aggregatePooled(decoded, true, 0);

    assertThat(data(records.getLast()))
        .containsEntry("pool_outcome", "already_available")
        .containsEntry("usable", Map.of("missing", "not_applicable"));
  }

  @Test
  void recordsARejectedAggregateWithoutWaitingForThePool() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.decoded(decoded, VOTE, SIZES);
    PqMeasurement.aggregateValidationStarted(decoded);
    attempt.validated("rejected");
    // a later insertion of the same object isn't attributed to it
    PqMeasurement.aggregatePooled(decoded, true, 1);

    assertThat(eventNames())
        .containsExactly("pq.context", "pq.aggregate_received", "pq.aggregate_processed");
    assertThat(data(records.getLast()))
        .containsEntry("outcome", "rejected")
        .containsEntry("pool_outcome", "not_applicable")
        .containsEntry("usable", Map.of("missing", "not_reached"))
        .containsEntry("reason", "invalid")
        .containsEntry("decision_stage", "validation")
        .containsEntry("closed", closed(0, "resolved"));
    assertThat(records.getLast().errorType()).contains("invalid");
  }

  @Test
  void recordsAnAggregateTheCheapGatesStop() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.decoded(decoded, VOTE, SIZES);
    advance(1);
    // a duplicate is ignored before validation gets the state
    attempt.validated("ignored");

    assertThat(data(records.getLast()))
        .containsEntry("started", Map.of("missing", "not_reached"))
        .containsEntry("finished", time(1))
        .containsEntry("outcome", "ignored")
        .containsEntry("reason", "duplicate")
        .containsEntry("decision_stage", "precheck")
        .containsEntry("metadata_status", "decoded");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void recordsAnAggregateTheQueueRefuses() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    advance(1);
    attempt.submitted();
    advance(1);
    attempt.refused();

    assertThat(data(records.getLast()))
        .containsEntry("metadata_status", "not_decoded")
        .containsEntry("submitted", time(1))
        .containsEntry(
            "admission", Map.of("outcome", "rejected", "at", time(2), "reason", "queue_full"))
        .containsEntry("outcome", "not_reached")
        .containsEntry("reason", "none")
        .containsEntry("started", Map.of("missing", "not_reached"))
        .containsEntry("pool_outcome", "not_applicable")
        .containsEntry("closed", closed(2, "resolved"))
        .doesNotContainKeys("vote", "sizes", "decision_stage");
    assertThat(records.getLast().errorType()).contains("queue_full");
  }

  @Test
  void dropsAnAggregateRefusedOnceItsWorkerStarted() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.decoded(new Object(), VOTE, SIZES);
    attempt.refused();

    assertThat(data(records.getLast()))
        .containsEntry("admission", ACCEPTED)
        .containsEntry("outcome", "dropped")
        .containsEntry("reason", "queue_full")
        .containsEntry("decision_stage", "validation");
    assertThat(records.getLast().errorType()).contains("queue_full");
  }

  @Test
  void recordsAnAggregateTheGateStopsBeforeSubmission() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.endedEarly("precheck", "ignored", "early_gate");

    assertThat(data(records.getLast()))
        .containsEntry("metadata_status", "not_decoded")
        .containsEntry("submitted", Map.of("missing", "not_reached"))
        .containsEntry("admission", Map.of("outcome", "not_reached"))
        .containsEntry("outcome", "ignored")
        .containsEntry("decision_stage", "precheck")
        .containsEntry("reason", "early_gate");
    assertThat(records.getLast().errorType()).isEmpty();
  }

  @Test
  void recordsAValidationErrorOfAnUndecodedAggregate() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.failed();

    assertThat(data(records.getLast()))
        .containsEntry("metadata_status", "not_decoded")
        .containsEntry("outcome", "error")
        .containsEntry("finished", Map.of("missing", "not_reached"))
        .containsEntry("decision_stage", "decode");
    assertThat(records.getLast().errorType()).contains("other");
  }

  @Test
  void ignoresTheValidationOfAnAggregateNotReceived() {
    PqMeasurement.aggregateValidationStarted(new Object());

    assertThat(eventNames()).containsExactly("pq.context");
  }

  @Test
  void recordsAnAggregateThatCouldNotBeDecoded() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.submitted();
    attempt.dispatched();
    attempt.endedEarly("decode", "rejected", "decode_error");

    assertThat(data(records.getLast()))
        .containsEntry("started", Map.of("missing", "not_reached"))
        .containsEntry("finished", Map.of("missing", "not_reached"))
        .containsEntry("decision_stage", "decode")
        .containsEntry("reason", "decode_error")
        .containsEntry("admission", ACCEPTED)
        .containsEntry("metadata_status", "malformed")
        .doesNotContainKeys("vote", "sizes");
    assertThat(records.getLast().errorType()).contains("decode_error");
  }

  @Test
  void givesUpOnAnAcceptedAggregateThePoolNeverKeeps() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(new Object(), VOTE, SIZES);
    attempt.validated("deferred");
    monoNanos.addAndGet(PqMeasurement.POOL_WAIT_NANOS);

    // checked when the next aggregate arrives, before recording it
    PqMeasurement.aggregateReceived(TOPIC, Bytes.fromHexString("0xbb"));

    assertThat(eventNames())
        .containsExactly(
            "pq.context",
            "pq.aggregate_received",
            "pq.aggregate_processed",
            "pq.aggregate_received");
    // whether the pool kept it is unknown
    assertThat(data(records.get(2)))
        .containsEntry("outcome", "deferred")
        .containsEntry("pool_outcome", "unknown")
        .containsEntry("usable", Map.of("missing", "not_exposed"))
        .containsEntry("reason", "none")
        .containsEntry("closed", closed(PqMeasurement.POOL_WAIT_NANOS / MILLI, "expired"));
    assertThat(records.get(2).errorType()).isEmpty();
  }

  @Test
  void flushesAggregatesWaitingForThePoolOnStop() {
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(new Object(), VOTE, SIZES);
    attempt.validated("accepted");

    PqMeasurement.stop();

    assertThat(PqMeasurement.isEnabled()).isFalse();
    assertThat(data(records.getLast()))
        .containsEntry("outcome", "accepted")
        .containsEntry("pool_outcome", "unknown")
        .containsEntry("usable", Map.of("missing", "not_exposed"))
        .containsEntry("reason", "none")
        .containsEntry("closed", closed(0, "interrupted"));
  }

  @Test
  void recordsAPublication() {
    final PqMeasurement.Publication publication =
        PqMeasurement.publication(TOPIC, GOSSIP_ID, VOTE, SIZES);
    advance(1);
    publication.returned(Optional.empty());
    PqMeasurement.publication(TOPIC, GOSSIP_ID, VOTE, SIZES).returned(Optional.of("duplicate"));
    PqMeasurement.publication(TOPIC, GOSSIP_ID, VOTE, SIZES).returned(Optional.of("no_peers"));

    final Map<String, Object> accepted = data(records.get(1));
    assertThat(records.get(1).name()).isEqualTo("pq.aggregate_publication");
    assertThat(accepted)
        .containsEntry("message", MESSAGE)
        .containsEntry("invoked", time(0))
        // its payload's first send isn't watched for
        .containsEntry("origin_dispatch", Map.of("missing", "not_exposed"))
        .containsEntry("result", Map.of("outcome", "accepted", "stage", "network", "at", time(1)))
        .containsEntry("closed", closed(1, "resolved"))
        .containsEntry("duty", ref("aggregate-1000-3"))
        .containsEntry("duty_revision", 0L)
        .containsEntry("metadata_status", "decoded")
        .containsEntry("sizes", SIZES.toData());
    assertThat(vote(records.get(1)))
        .containsEntry("committee", Map.of("missing", "not_exposed"))
        .containsEntry("aggregation_bits", Map.of("bit_length", 10L, "ssz", "0x0906"));
    assertThat(records.get(1).errorType()).isEmpty();
    assertThat(data(records.get(2)))
        .containsEntry(
            "result",
            Map.of(
                "outcome",
                "duplicate_suppressed",
                "stage",
                "network",
                "at",
                time(1),
                "reason",
                "duplicate"));
    assertThat(records.get(2).errorType()).isEmpty();
    assertThat(data(records.get(2)))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
    assertThat(data(records.get(3)))
        .containsEntry(
            "result",
            Map.of("outcome", "failed", "stage", "network", "at", time(1), "reason", "no_peers"));
    assertThat(records.get(3).errorType()).contains("no_peers");
    assertThat(data(records.get(2)).get("publication")).isNotEqualTo(accepted.get("publication"));
  }

  @Test
  void recordsAPublicationsFirstSendToAPeer() {
    final Bytes payload = Bytes.fromHexString("0xaabbcc");
    final PqMeasurement.Publication publication = publishWithPayload(payload);
    assertThat(PqMeasurement.awaitsDispatch()).isTrue();
    assertThat(PqMeasurement.awaitsDispatch(TOPIC, payload.size())).isTrue();
    assertThat(PqMeasurement.awaitsDispatch(TOPIC, payload.size() + 1)).isFalse();
    assertThat(PqMeasurement.awaitsDispatch("/eth2/00000000/other/ssz_snappy", payload.size()))
        .isFalse();
    advance(1);
    // another topic's or another payload's send isn't this one's
    PqMeasurement.payloadSent("/eth2/00000000/other/ssz_snappy", payload);
    PqMeasurement.payloadSent(TOPIC, Bytes.fromHexString("0xaabbcd"));
    advance(1);
    PqMeasurement.payloadSent(TOPIC, Bytes.wrap(payload.toArray()));
    advance(1);
    // only the first send counts
    PqMeasurement.payloadSent(TOPIC, payload);
    advance(1);
    publication.returned(Optional.empty());

    assertThat(PqMeasurement.awaitsDispatch()).isFalse();
    assertThat(PqMeasurement.awaitsDispatch(TOPIC, payload.size())).isFalse();
    assertThat(data(records.getLast()))
        .containsEntry("message", MESSAGE)
        .containsEntry("invoked", time(0))
        .containsEntry("origin_dispatch", time(2))
        .containsEntry("result", Map.of("outcome", "accepted", "stage", "network", "at", time(4)))
        .containsEntry("closed", closed(4, "resolved"));
  }

  @Test
  void recordsAnAcceptedPublicationThatWasNeverSent() {
    // every selected peer sent IDONTWANT for it
    publishWithPayload(Bytes.of(1)).returned(Optional.empty());

    assertThat(PqMeasurement.awaitsDispatch()).isFalse();
    assertThat(data(records.getLast()))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
  }

  @Test
  void recordsNoDispatchForASuppressedPublication() {
    final Bytes payload = Bytes.of(1);
    final PqMeasurement.Publication publication = publishWithPayload(payload);
    PqMeasurement.payloadSent(TOPIC, payload);
    publication.returned(Optional.of("duplicate"));

    assertThat(data(records.getLast()))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
  }

  @Test
  void stopsWatchingForTheOldestPublicationsSends() {
    final PqMeasurement.Publication oldest = publishWithPayload(Bytes.of(0));
    for (int i = 1; i <= PqMeasurement.MAX_AWAITING_DISPATCH; i++) {
      publishWithPayload(Bytes.ofUnsignedInt(i));
    }
    PqMeasurement.payloadSent(TOPIC, Bytes.of(0));
    oldest.returned(Optional.empty());

    assertThat(data(records.getLast()))
        .containsEntry("origin_dispatch", Map.of("missing", "not_exposed"));
    assertThat(PqMeasurement.awaitsDispatch()).isTrue();
  }

  private PqMeasurement.Publication publishWithPayload(final Bytes payload) {
    return PqMeasurement.publication(
        TOPIC,
        GOSSIP_ID,
        VOTE,
        SIZES,
        PqMeasurement.handoff(),
        Optional.empty(),
        Optional.of(payload));
  }

  @Test
  void recordsAPublicationThatFailsToEncodeAsALocalFailure() {
    final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
    advance(2);
    PqMeasurement.encodeFailed(TOPIC, VOTE, handoff, Optional.empty());

    // The publish call was never made, so the duty isn't completed
    assertThat(eventNames()).containsExactly("pq.context", "pq.aggregate_publication");
    final Map<String, Object> data = data(records.get(1));
    assertThat(data)
        .containsEntry(
            "message", Map.of("topic", TOPIC, "transport", "gossipsub", "missing", "not_created"))
        .containsEntry("handoff", time(0))
        .containsEntry("invoked", Map.of("missing", "not_reached"))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"))
        .containsEntry(
            "result",
            Map.of("outcome", "failed", "stage", "local", "at", time(2), "reason", "encode_error"))
        .containsEntry("closed", closed(2, "resolved"))
        .doesNotContainKey("sizes");
    assertThat(records.get(1).errorType()).contains("encode_error");
  }

  @Test
  void recordsACommitteeProofForItsDuty() {
    final Operation operation = PqMeasurement.operation(this::committeeWorkload);
    advance(50);
    final Bytes proof = operation.run(() -> advanceAndReturn(500, Bytes.random(1000)));
    advance(50);
    operation.ready("committee", Optional.of(Claims.outputOnly(128)), false);

    assertThat(proof.size()).isEqualTo(1000);
    assertThat(eventNames())
        .containsExactly("pq.context", "pq.operation_admitted", "pq.operation_completed");
    final Map<String, Object> admitted = data(records.get(1));
    assertThat(admitted)
        .containsEntry("duty", ref("aggregate-1000-3"))
        .containsEntry("duty_revision", 0L)
        .containsEntry("queued", time(0));
    assertThat(admitted.get("workload"))
        .isEqualTo(
            Map.of(
                "kind", "committee",
                "vote_slot", 1000L,
                "committee_index", 3L,
                "committees_per_slot", 4L,
                "committee_members", 256L,
                "signatures", 128L,
                "purpose", "committee_duty"));
    final Map<String, Object> completed = data(records.get(2));
    assertThat(completed)
        .containsEntry("operation", admitted.get("operation"))
        .containsEntry("workload", admitted.get("workload"))
        .containsEntry("queued", time(0))
        .containsEntry("started", time(50))
        .containsEntry("backend_finished", time(550))
        .containsEntry("ready", time(600))
        .containsEntry("terminal", time(600))
        .containsEntry("timing_scope", "backend")
        .containsEntry("outcome", "success")
        .containsEntry("reason", "none")
        .containsEntry("output_proof_bytes", 1000L)
        .containsEntry("ready_kind", "committee")
        .containsEntry("claims", Map.of("output_unique", 128L))
        .doesNotContainKey("plan_ready");
  }

  @Test
  void recordsAFailedBackendCall() {
    final Operation operation = PqMeasurement.operation(this::committeeWorkload);

    assertThatThrownBy(
            () ->
                operation.run(
                    () -> {
                      throw new IllegalStateException("prover failed");
                    }))
        .hasMessage("prover failed");

    assertThat(data(records.getLast()))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "backend_error")
        .containsEntry("ready", Map.of("missing", "not_reached"))
        .doesNotContainKeys("output_proof_bytes", "ready_kind");
    assertThat(records.getLast().errorType()).contains("backend_error");
  }

  @Test
  void numbersTheCallsOfAPlanAndTheMergesOfAProposal() {
    final UInt64 proposalSlot = UInt64.valueOf(1002);
    final Plan first = PqMeasurement.plan(proposalSlot);
    final Operation committee =
        PqMeasurement.operation(
            () -> Workload.committee(UInt64.valueOf(1000), 1, 4, 256, 100, Optional.of(first)));
    committee.run(() -> Bytes.of(1));
    committee.ready("intermediate", Optional.empty(), false);
    final Operation merge =
        PqMeasurement.operation(
            () ->
                Workload.merge(
                    first,
                    List.of(UInt64.valueOf(1001), UInt64.valueOf(1000), UInt64.valueOf(1000)),
                    2,
                    2,
                    Optional.empty()));
    merge.run(() -> Bytes.of(2));
    merge.ready("proposal", Optional.of(new Claims(384, 320, 0, 320, 320)), true);

    final Plan second = PqMeasurement.plan(proposalSlot);
    PqMeasurement.operation(
        () -> Workload.merge(second, List.of(UInt64.valueOf(1001)), 2, 2, merge.id()));

    final Map<String, Object> committeeWorkload = workload(records.get(1));
    assertThat(committeeWorkload)
        .containsEntry("purpose", "proposal_preparation")
        .containsEntry("proposal_slot", 1002L)
        .containsEntry("plan_call_index", 1L);
    assertThat(data(records.get(1))).containsEntry("duty", ref("proposal-1002"));

    final Map<String, Object> mergeWorkload = workload(records.get(3));
    assertThat(mergeWorkload)
        .containsEntry("kind", "merge")
        .containsEntry("vote_slots", List.of(1000L, 1001L))
        .containsEntry("input_proofs", 2L)
        .containsEntry("input_messages", 2L)
        .containsEntry("raw_signatures", 0L)
        .containsEntry("attempt_index", 1L)
        .containsEntry("plan", committeeWorkload.get("plan"))
        .containsEntry("plan_call_index", 2L)
        .containsEntry("sequence", ref("proposal-sequence-1002"))
        .doesNotContainKey("baseline");
    assertThat(data(records.get(4)))
        .containsEntry("ready_kind", "proposal")
        .containsEntry("plan_ready", data(records.get(4)).get("ready"));

    final Map<String, Object> improvementWorkload = workload(records.get(5));
    assertThat(improvementWorkload)
        .containsEntry("attempt_index", 2L)
        .containsEntry("plan_call_index", 1L)
        .containsEntry("baseline", data(records.get(3)).get("operation"));
    assertThat(improvementWorkload.get("plan")).isNotEqualTo(mergeWorkload.get("plan"));
  }

  @Test
  void doesNotRecordAnExperimentsWork() {
    final Operation operation =
        PqTiming.inExperiment(
            Optional.of(
                new PqTiming.Experiment(UInt64.ONE, "committee", UInt64.ONE, UInt64.ONE, 0)),
            1,
            () -> PqMeasurement.operation(this::committeeWorkload));

    assertThat(operation.id()).isEmpty();
    assertThat(eventNames()).containsExactly("pq.context");
  }

  private long counter(final String name, final String event) {
    return metricsSystem.getLabelledCounterValue(TekuMetricCategory.TELEMETRY_EVENTS, name, event);
  }

  private Workload committeeWorkload() {
    return Workload.committee(UInt64.valueOf(1000), 3, 4, 256, 128, Optional.empty());
  }

  @Test
  @SuppressWarnings("unchecked")
  void shouldReferToTheOperationThatProvedAPublishedAggregateAndItsHandoff() {
    final PqMeasurement.Operation operation = PqMeasurement.operation(this::committeeWorkload);
    final Bytes proof = operation.run(() -> Bytes.fromHexString("0x0102030405"));
    PqMeasurement.aggregateProved(proof, operation);
    final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
    monoNanos.addAndGet(3 * MILLI);
    PqMeasurement.publication(
            TOPIC,
            GOSSIP_ID,
            VOTE,
            SIZES,
            handoff,
            Optional.of(Bytes.fromHexString("0x0102030405")))
        .returned(Optional.empty());

    final Map<String, Object> published = data(records.getLast());
    assertThat(records.getLast().name()).isEqualTo("pq.aggregate_publication");
    assertThat(published.get("operation")).isEqualTo(data(records.get(1)).get("operation"));
    final Map<?, ?> handoffPoint = (Map<String, Object>) published.get("handoff");
    final Map<?, ?> invoked = (Map<String, Object>) published.get("invoked");
    assertThat(Long.parseLong((String) invoked.get("mono_ns")))
        .isEqualTo(Long.parseLong((String) handoffPoint.get("mono_ns")) + 3 * MILLI);
  }

  @Test
  void shouldNotReferToAnOperationForAProofItDidNotMake() {
    PqMeasurement.publication(
            TOPIC, GOSSIP_ID, VOTE, SIZES, PqMeasurement.handoff(), Optional.of(Bytes.of(9)))
        .returned(Optional.empty());

    assertThat(data(records.getLast())).doesNotContainKey("operation").containsKey("handoff");
  }

  @Test
  @SuppressWarnings("unchecked")
  void shouldRecordTheBackendCallPoolsConcurrency() {
    final PqMeasurement.Operation first = PqMeasurement.operation(this::committeeWorkload);
    final PqMeasurement.Operation second = PqMeasurement.operation(this::committeeWorkload);
    first.run(
        () -> {
          // the second runs while the first does
          second.run(() -> Bytes.of(2));
          second.ready("committee", Optional.empty(), false);
          return Bytes.of(1);
        });
    first.ready("committee", Optional.empty(), false);

    final List<Map<String, Object>> admitted =
        records.stream()
            .filter(record -> record.name().equals("pq.operation_admitted"))
            .map(PqMeasurementTest::data)
            .toList();
    assertThat((Map<String, Object>) admitted.get(0).get("submission_concurrency"))
        .containsEntry("pool", "teku-pq-backend-calls")
        .containsEntry("active_jobs_excluding_self", 0L)
        .containsEntry("queued_jobs_excluding_self", 0L);
    assertThat((Map<String, Object>) admitted.get(1).get("submission_concurrency"))
        .containsEntry("active_jobs_excluding_self", 0L)
        .containsEntry("queued_jobs_excluding_self", 1L);
    final List<Map<String, Object>> completed =
        records.stream()
            .filter(record -> record.name().equals("pq.operation_completed"))
            .map(PqMeasurementTest::data)
            .toList();
    // the second completed first
    assertThat((Map<String, Object>) completed.get(0).get("concurrency"))
        .containsEntry("active_jobs_including_self", 2L)
        .containsEntry("queued_jobs_excluding_self", 0L);
    assertThat((Map<String, Object>) completed.get(1).get("concurrency"))
        .containsEntry("active_jobs_including_self", 1L)
        .containsEntry("queued_jobs_excluding_self", 1L);
    // admission's snapshot is repeated unchanged on completion
    assertThat(completed.get(1).get("submission_concurrency"))
        .isEqualTo(admitted.get(0).get("submission_concurrency"));

    // nothing is left queued or active
    PqMeasurement.operation(this::committeeWorkload);
    assertThat((Map<String, Object>) data(records.getLast()).get("submission_concurrency"))
        .containsEntry("active_jobs_excluding_self", 0L)
        .containsEntry("queued_jobs_excluding_self", 0L);
  }

  @Test
  @SuppressWarnings("unchecked")
  void shouldPublishProofParametersInTheContext() {
    PqMeasurement.stop();
    records.clear();
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(12),
            "v26.11.0",
            Optional.of("lean-pq protocol 1"),
            Optional.of(8),
            Optional.empty(),
            Map.of("backend", "leanvm-in-process", "lean_pq_protocol_version", 1)),
        events,
        new PqMeasurementMetrics(metricsSystem),
        monoNanos::get);

    final Map<String, Object> context = data(records.getFirst());
    assertThat((Map<String, Object>) context.get("proof_parameters"))
        .containsEntry("backend", "leanvm-in-process")
        .containsEntry("lean_pq_protocol_version", 1);
    assertThat((List<Object>) context.get("unavailable")).doesNotContain("proof_parameters");
  }

  @Test
  void shouldGiveAReceivedAggregatesMessageUntilItIsPooled() {
    final Object decoded = new Object();
    final PqMeasurement.AggregateAttempt attempt =
        PqMeasurement.aggregateReceived(TOPIC, GOSSIP_ID);
    attempt.decoded(decoded, VOTE, SIZES);
    attempt.validated("accepted");

    assertThat(PqMeasurement.receivedMessage(decoded)).contains(MESSAGE);
    // another object, such as a local aggregate, has none
    assertThat(PqMeasurement.receivedMessage(new Object())).isEmpty();

    PqMeasurement.aggregatePooled(decoded, true, 1);
    assertThat(PqMeasurement.receivedMessage(decoded)).isEmpty();
  }

  @Test
  @SuppressWarnings("unchecked")
  void declaresTheWaggleTransportAndItsPolicyWhenAggregatesTravelOverIt() {
    startWithWaggle();

    final Map<String, Object> context = data(records.getFirst());
    assertThat(context).containsEntry("hooks", PqMeasurement.WAGGLE_HOOKS);
    final Map<String, Object> transports =
        (Map<String, Object>) context.get("aggregate_transports");
    assertThat(transports).containsOnlyKeys("waggle");
    final Map<String, Object> waggle = (Map<String, Object>) transports.get("waggle");
    assertThat(waggle)
        .containsOnlyKeys(
            "identity_rule",
            "receipt",
            "incomplete_receive",
            "publish",
            "reconstruction",
            "piece_progress",
            "dissemination_policy")
        .containsEntry("identity_rule", "woof-aggregate-id-v1")
        .containsEntry(
            "dissemination_policy", Map.of("push_phase_ms", 250L, "request_delay_ms", 100L));
    assertThat((Map<String, Object>) waggle.get("incomplete_receive"))
        .containsEntry("coverage", "observed");
    assertThat((Map<String, Object>) waggle.get("publish"))
        .containsEntry("acceptance", "origin_admission");
    assertThat((Map<String, Object>) waggle.get("reconstruction"))
        .containsEntry("coverage", "observed")
        .containsKeys("code_location", "condition");
    assertThat((Map<String, Object>) waggle.get("piece_progress"))
        .containsEntry("coverage", "observed")
        .containsEntry("format", "woof_all_64_v1")
        .containsKeys("code_location", "sampling_policy");
  }

  @Test
  @SuppressWarnings("unchecked")
  void recordsAnAggregateReceivedOverWaggleWithItsTrackingAndChunkProgress() {
    final Object decoded = new Object();
    final PqMeasurement.WaggleTracking tracking = waggleTracking();
    advance(10);
    tracking.headerHeld();
    // The chunks that waited for the header check are kept with it
    tracking.pieceKept(5);
    tracking.pieceKept(0);
    for (int index = 1; index < 64; index++) {
      advance(1);
      // A chunk only counts the first time it is kept
      tracking.pieceKept(index);
    }
    assertThat(eventNames()).containsExactly("pq.context");

    advance(2);
    final PqMeasurement.AggregateAttempt attempt = tracking.received();
    attempt.unqueued();
    attempt.decoded(decoded, VOTE, PqMeasurement.Sizes.ofWaggle(180_000));
    PqMeasurement.aggregateValidationStarted(decoded);
    advance(20);
    attempt.validated("accepted");
    advance(5);
    PqMeasurement.aggregatePooled(decoded, true, 128);
    // Its tracker dropping it later says nothing more
    tracking.ended("expired", "timeout");

    assertThat(eventNames())
        .containsExactly("pq.context", "pq.aggregate_received", "pq.aggregate_processed");
    final TelemetryEvent received = records.get(1);
    assertThat(received.timestampUnixNanos()).isEqualTo(START_UNIX + 75 * MILLI);
    assertThat(data(received))
        .containsOnlyKeys(
            "message", "attempt", "received", "tracking", "reconstruction_ready", "waggle_progress")
        .containsEntry("message", WAGGLE_MESSAGE)
        .containsEntry("tracking", ref("trk-1"))
        .containsEntry("attempt", ref("rx-2"))
        .containsEntry("received", time(75))
        .containsEntry("reconstruction_ready", time(73));
    final Map<String, Object> progress =
        (Map<String, Object>) data(received).get("waggle_progress");
    assertThat(progress)
        .containsOnlyKeys("format", "header_ready", "first_valid_piece", "piece_offsets_us")
        .containsEntry("format", "woof_all_64_v1")
        .containsEntry("header_ready", time(10))
        .containsEntry("first_valid_piece", time(10));
    final List<Long> offsets = (List<Long>) progress.get("piece_offsets_us");
    assertThat(offsets).hasSize(64);
    assertThat(offsets.get(0)).isZero();
    assertThat(offsets.get(1)).isEqualTo(1_000L);
    // Not moved by the second time it was kept
    assertThat(offsets.get(5)).isZero();
    assertThat(offsets.get(63)).isEqualTo(63_000L);

    assertThat(data(records.get(2)))
        .containsEntry("message", WAGGLE_MESSAGE)
        .containsEntry("receipt_attempt", ref("rx-2"))
        .containsEntry("submitted", Map.of("missing", "not_applicable"))
        .containsEntry("admission", Map.of("outcome", "not_applicable"))
        .containsEntry("started", time(75))
        .containsEntry("finished", time(95))
        .containsEntry("usable", time(100))
        .containsEntry("outcome", "accepted")
        .containsEntry("pool_outcome", "inserted")
        .containsEntry(
            "sizes",
            Map.of(
                "ssz_bytes",
                Map.of("missing", "not_exposed"),
                "compressed_payload_bytes",
                Map.of("missing", "not_exposed"),
                "proof_bytes",
                180_000L));
  }

  @Test
  @SuppressWarnings("unchecked")
  void recordsAWaggleTrackerThatExpiresBeforeTheAggregateIsComplete() {
    final PqMeasurement.WaggleTracking tracking = waggleTracking();
    advance(10);
    tracking.headerHeld();
    advance(1);
    tracking.pieceKept(7);
    advance(4);
    tracking.pieceKept(3);
    advance(8_000);
    tracking.ended("expired", "timeout");
    // Only once
    tracking.ended("cancelled", "cancelled");
    assertThat(tracking.received().isRecording()).isFalse();

    assertThat(eventNames()).containsExactly("pq.context", "pq.aggregate_receive_incomplete");
    final TelemetryEvent incomplete = records.get(1);
    assertThat(incomplete.errorType()).contains("timeout");
    assertThat(incomplete.timestampUnixNanos()).isEqualTo(START_UNIX + 8_015 * MILLI);
    assertThat(data(incomplete))
        .containsOnlyKeys(
            "message",
            "tracking",
            "terminal",
            "outcome",
            "reason",
            "reconstruction_ready",
            "waggle_progress")
        .containsEntry("message", WAGGLE_MESSAGE)
        .containsEntry("tracking", ref("trk-1"))
        .containsEntry("terminal", time(8_015))
        .containsEntry("outcome", "expired")
        .containsEntry("reason", "timeout")
        .containsEntry("reconstruction_ready", Map.of("missing", "not_reached"));
    final Map<String, Object> progress =
        (Map<String, Object>) data(incomplete).get("waggle_progress");
    assertThat(progress)
        .containsEntry("header_ready", time(10))
        .containsEntry("first_valid_piece", time(11));
    final List<Long> offsets = (List<Long>) progress.get("piece_offsets_us");
    assertThat(offsets).hasSize(64);
    assertThat(offsets.get(7)).isZero();
    assertThat(offsets.get(3)).isEqualTo(4_000L);
    assertThat(offsets.stream().filter(offset -> offset == 4_294_967_295L)).hasSize(62);
  }

  @Test
  @SuppressWarnings("unchecked")
  void recordsAWaggleTrackerCancelledBeforeAnyHeaderOrChunk() {
    waggleTracking().ended("cancelled", "cancelled");

    final TelemetryEvent incomplete = records.get(1);
    // An ordinary cancellation is no failure
    assertThat(incomplete.errorType()).isEmpty();
    assertThat(data(incomplete))
        .containsEntry("outcome", "cancelled")
        .containsEntry("reason", "cancelled")
        .containsEntry("reconstruction_ready", Map.of("missing", "not_reached"));
    final Map<String, Object> progress =
        (Map<String, Object>) data(incomplete).get("waggle_progress");
    assertThat(progress)
        .containsEntry("header_ready", Map.of("missing", "not_reached"))
        .containsEntry("first_valid_piece", Map.of("missing", "not_reached"));
    assertThat((List<Long>) progress.get("piece_offsets_us"))
        .hasSize(64)
        .containsOnly(4_294_967_295L);
  }

  @Test
  void recordsAWagglePublicationTakenBeforeItsFirstFrameGoesToAPeer() {
    final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
    advance(1);
    final PqMeasurement.Publication publication = wagglePublication(handoff);
    advance(2);
    publication.admitted();
    advance(3);
    publication.dispatched();
    advance(4);
    // Only the first frame counts
    publication.dispatched();
    publication.returned(Optional.empty());

    final TelemetryEvent published = records.get(1);
    assertThat(published.name()).isEqualTo("pq.aggregate_publication");
    assertThat(published.errorType()).isEmpty();
    assertThat(published.timestampUnixNanos()).isEqualTo(START_UNIX + 10 * MILLI);
    assertThat(data(published))
        .containsEntry("message", WAGGLE_MESSAGE)
        .containsEntry("handoff", time(0))
        .containsEntry("invoked", time(1))
        .containsEntry("origin_dispatch", time(6))
        .containsEntry("result", Map.of("outcome", "accepted", "stage", "network", "at", time(3)))
        .containsEntry("closed", closed(10, "resolved"))
        .containsEntry(
            "sizes",
            Map.of(
                "ssz_bytes",
                Map.of("missing", "not_exposed"),
                "compressed_payload_bytes",
                Map.of("missing", "not_exposed"),
                "proof_bytes",
                5L));
  }

  @Test
  void recordsAWagglePublicationWithNoPeerToSendTo() {
    final PqMeasurement.Publication publication = wagglePublication(PqMeasurement.handoff());
    publication.admitted();
    publication.returned(Optional.empty());

    assertThat(data(records.get(1)))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"))
        .containsEntry("result", Map.of("outcome", "accepted", "stage", "network", "at", time(0)));
  }

  @Test
  void recordsAWagglePublicationTheTrackerDidNotTake() {
    final PqMeasurement.Publication publication = wagglePublication(PqMeasurement.handoff());
    advance(1);
    publication.returned(Optional.of("other"));

    final TelemetryEvent published = records.get(1);
    assertThat(published.errorType()).contains("other");
    assertThat(data(published))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"))
        .containsEntry(
            "result",
            Map.of("outcome", "failed", "stage", "network", "at", time(1), "reason", "other"));
  }

  @Test
  void recordsAWagglePublicationPastItsTrackingWindowAsSuppressed() {
    final PqMeasurement.Publication publication = wagglePublication(PqMeasurement.handoff());
    advance(1);
    publication.dispatched();
    publication.stale();

    final TelemetryEvent published = records.get(1);
    assertThat(published.errorType()).isEmpty();
    assertThat(data(published))
        .containsEntry("invoked", time(0))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"))
        .containsEntry(
            "result",
            Map.of("outcome", "suppressed", "stage", "network", "at", time(1), "reason", "stale"));
  }

  private static final Bytes32 HEADER_ROOT = Bytes32.fromHexString("0xab" + "ab".repeat(31));
  private static final Map<String, Object> WAGGLE_MESSAGE =
      Map.of(
          "topic",
          TOPIC,
          "transport",
          "waggle",
          "slot",
          1000L,
          "aggregator_index",
          42L,
          "woof_header_root",
          HEADER_ROOT.toHexString());

  private static PqMeasurement.WaggleTracking waggleTracking() {
    return PqMeasurement.waggleTracking(
        TOPIC, UInt64.valueOf(1000), UInt64.valueOf(42), HEADER_ROOT);
  }

  private static PqMeasurement.Publication wagglePublication(final PqMeasurement.Handoff handoff) {
    return PqMeasurement.wagglePublication(
        TOPIC, UInt64.valueOf(42), HEADER_ROOT, VOTE, Bytes.fromHexString("0x0102030405"), handoff);
  }

  private void startWithWaggle() {
    records.clear();
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.fromHexString("0x11" + "11".repeat(31)),
            UInt64.valueOf(1_799_988_000L),
            Duration.ofSeconds(12),
            "v26.11.0",
            Optional.empty(),
            Optional.of(8),
            Optional.empty(),
            Map.of(),
            Optional.of(new PqMeasurement.WagglePolicy(250, 100))),
        events,
        new PqMeasurementMetrics(metricsSystem),
        monoNanos::get);
  }

  private List<String> eventNames() {
    return records.stream().map(TelemetryEvent::name).toList();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> workload(final TelemetryEvent record) {
    return (Map<String, Object>) data(record).get("workload");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent record) {
    return (Map<String, Object>) record.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> vote(final TelemetryEvent record) {
    return (Map<String, Object>) data(record).get("vote");
  }

  private void advance(final long millis) {
    monoNanos.addAndGet(millis * MILLI);
  }

  private Bytes advanceAndReturn(final long millis, final Bytes result) {
    advance(millis);
    return result;
  }

  private static Map<String, Object> time(final long millisAfterStart) {
    final long nanos = millisAfterStart * MILLI;
    return Map.of(
        "process_id",
        PROCESS_ID.toString(),
        "unix_ns",
        Long.toString(START_UNIX + nanos),
        "mono_ns",
        Long.toString(nanos));
  }

  private static final Map<String, Object> ACCEPTED =
      Map.of("outcome", "accepted", "at", Map.of("missing", "not_exposed"));

  private static Map<String, Object> closed(final long millisAfterStart, final String cause) {
    return Map.of("at", time(millisAfterStart), "cause", cause);
  }

  private static Map<String, Object> ref(final String id) {
    return Map.of("process_id", PROCESS_ID.toString(), "id", id);
  }
}
