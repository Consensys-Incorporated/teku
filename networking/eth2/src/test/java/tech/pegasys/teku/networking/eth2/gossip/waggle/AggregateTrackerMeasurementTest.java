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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.bits;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT_MILLIS;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Node;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurementMetrics;

/** What an {@link AggregateTracker} reports to the PQ measurement export, and when. */
class AggregateTrackerMeasurementTest {
  private static final int PROOF_SIZE = 6_400;
  private static final long NEVER_KEPT = 4_294_967_295L;

  private final AtomicLong monoNanos = new AtomicLong(1_000_000_000L);
  private final List<TelemetryEvent> records = new ArrayList<>();
  private final TrackerTestNetwork network = new TrackerTestNetwork();
  private Node node;
  private NodeId us;
  private TestAggregate aggregate;
  private NodeId peer1;
  private NodeId peer2;

  @BeforeEach
  void setUp() {
    node = network.addNode(0, 1);
    us = node.id;
    aggregate = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
    peer1 = addPeer(1);
    peer2 = addPeer(2);
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(12),
            "test",
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Optional.of(AggregateTracker.MEASURED_POLICY)),
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return family.equals("pq");
          }

          @Override
          public TimePoint now() {
            // Every reading is later than the one before, to tell the order of the hooks
            final long now = monoNanos.addAndGet(1_000);
            return new TimePoint("66666666-6666-4666-8666-666666666666", now, now);
          }

          @Override
          public void publishContext(final TelemetryEvent context) {}

          @Override
          public void emit(final TelemetryEvent event) {
            records.add(event);
          }

          @Override
          public void close() {}
        },
        new PqMeasurementMetrics(new StubMetricsSystem()));
  }

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
  }

  private NodeId addPeer(final int id) {
    final NodeId peer = network.addPuppet(id);
    network.connect(us, peer);
    return peer;
  }

  @Test
  void theContextSaysHowAggregatesAreDisseminated() {
    assertThat(AggregateTracker.MEASURED_POLICY)
        .isEqualTo(
            new PqMeasurement.WagglePolicy(
                AggregateTracker.PUSH_PHASE_MILLIS, AggregateTracker.REQUEST_DELAY_MILLIS));
  }

  @Test
  void anAggregateReceivedInFullIsReportedWithItsTrackingAndTheTimeOfEachChunk() {
    // Tracking starts when a peer first names the aggregate, before any of it is here
    announce(peer1, bits(0));
    assertThat(records).isEmpty();

    sendAllPieces(peer1, aggregate);

    assertThat(names()).containsExactly("pq.aggregate_received");
    final Map<String, Object> received = data(records.getFirst());
    assertThat(received.get("message")).isEqualTo(message(aggregate));
    assertThat(id(received.get("tracking"))).startsWith("trk-");
    assertThat(id(received.get("attempt"))).startsWith("rx-");

    final Map<String, Object> progress = map(received.get("waggle_progress"));
    final List<Long> offsets = offsets(progress);
    assertThat(offsets).hasSize(TOTAL_PROOF_CHUNKS).doesNotContain(NEVER_KEPT);
    assertThat(offsets.getFirst()).isZero();
    // The header is held before its first chunk is kept, and the last chunk makes it ready
    final long headerReady = mono(progress.get("header_ready"));
    final long firstPiece = mono(progress.get("first_valid_piece"));
    final long ready = mono(received.get("reconstruction_ready"));
    assertThat(headerReady).isLessThan(firstPiece);
    assertThat(ready).isGreaterThan(firstPiece).isLessThan(mono(received.get("received")));
    assertThat(offsets.stream().mapToLong(Long::longValue).max().orElseThrow())
        .isEqualTo((ready - firstPiece) / 1_000);
  }

  @Test
  void anAggregateDroppedWithItsTrackingWindowIsReportedAsExpired() {
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer1, aggregate, 9, false);

    network.advanceTo((SLOT.longValue() + 3) * SLOT_MILLIS + 500);

    assertThat(names()).containsExactly("pq.aggregate_receive_incomplete");
    assertThat(records.getFirst().errorType()).contains("timeout");
    final Map<String, Object> incomplete = data(records.getFirst());
    assertThat(incomplete)
        .containsEntry("message", message(aggregate))
        .containsEntry("outcome", "expired")
        .containsEntry("reason", "timeout")
        .containsEntry("reconstruction_ready", Map.of("missing", "not_reached"));
    final List<Long> offsets = offsets(map(incomplete.get("waggle_progress")));
    assertThat(offsets.stream().filter(offset -> offset != NEVER_KEPT)).hasSize(2);
    assertThat(offsets.get(0)).isZero();
    assertThat(offsets.get(9)).isNotEqualTo(NEVER_KEPT);
  }

  @Test
  void anAggregateOnlyEverNamedIsReportedAsExpiredWithNothingReached() {
    announce(peer1, bits(0));

    network.advanceTo((SLOT.longValue() + 3) * SLOT_MILLIS + 500);

    final Map<String, Object> incomplete = data(records.getFirst());
    final Map<String, Object> progress = map(incomplete.get("waggle_progress"));
    assertThat(progress)
        .containsEntry("header_ready", Map.of("missing", "not_reached"))
        .containsEntry("first_valid_piece", Map.of("missing", "not_reached"));
    assertThat(offsets(progress)).containsOnly(NEVER_KEPT);
  }

  @Test
  void anAggregateWhoseChunksAreNotACanonicalSplitIsReportedAsFailedOnceReady() {
    final TestAggregate nonCanonical = network.util.nonCanonicalAggregate(SLOT, AGGREGATOR);

    sendAllPieces(peer1, nonCanonical);

    assertThat(names()).containsExactly("pq.aggregate_receive_incomplete");
    assertThat(records.getFirst().errorType()).contains("assembly_error");
    final Map<String, Object> incomplete = data(records.getFirst());
    assertThat(incomplete)
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "assembly_error");
    // Every chunk was kept, so it was ready to reassemble
    assertThat(mono(incomplete.get("reconstruction_ready"))).isPositive();
    assertThat(offsets(map(incomplete.get("waggle_progress")))).doesNotContain(NEVER_KEPT);
  }

  @Test
  void anAggregateGivenUpForAnotherOfItsSlotAndAggregatorIsReportedAsCancelled() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    announce(peer1, bits(0));

    // Another peer brings the header of the other one, which is the one we hold from then on
    sendPiece(peer2, other, 0, true);

    assertThat(names()).containsExactly("pq.aggregate_receive_incomplete");
    assertThat(records.getFirst().errorType()).isEmpty();
    assertThat(data(records.getFirst()))
        .containsEntry("message", message(aggregate))
        .containsEntry("outcome", "cancelled")
        .containsEntry("reason", "cancelled");
  }

  @Test
  void aPublishedAggregateIsReportedAsTakenWithItsFirstFrameToAPeer() {
    final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
    node.tracker.publish(
        aggregate.signedHeader(),
        aggregate.proof(),
        PqMeasurement.wagglePublication(
            node.tracker.getTopic(),
            AGGREGATOR,
            aggregate.id().getHeaderRoot(),
            PqMeasurement.Vote.of(aggregate.signedHeader().getMessage().getAggregate()),
            aggregate.proof(),
            handoff));
    network.pump();

    // Its own aggregate is not one it receives
    assertThat(names()).containsExactly("pq.aggregate_publication");
    final Map<String, Object> published = data(records.getFirst());
    assertThat(published.get("message")).isEqualTo(message(aggregate));
    final Map<String, Object> result = map(published.get("result"));
    assertThat(result).containsEntry("outcome", "accepted").containsEntry("stage", "network");
    final long invoked = mono(published.get("invoked"));
    final long taken = mono(result.get("at"));
    final long dispatched = mono(published.get("origin_dispatch"));
    assertThat(mono(published.get("handoff"))).isLessThan(invoked);
    assertThat(taken).isGreaterThan(invoked).isLessThan(dispatched);
    assertThat(mono(map(published.get("closed")).get("at"))).isGreaterThan(dispatched);
  }

  @Test
  void anAggregatePublishedWithNoPeerHasNoFirstFrame() {
    final TrackerTestNetwork lonely = new TrackerTestNetwork();
    final Node alone = lonely.addNode(0, 1);

    alone.tracker.publish(aggregate.signedHeader(), aggregate.proof(), publication(aggregate));
    lonely.pump();

    assertThat(data(records.getFirst()))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
    assertThat(map(data(records.getFirst()).get("result"))).containsEntry("outcome", "accepted");
  }

  @Test
  void anAggregateNotPublishedAsItsTrackingWindowIsOverIsReportedAsSuppressedAsStale() {
    final TestAggregate old = network.util.aggregate(SLOT.minus(3), AGGREGATOR, PROOF_SIZE, 2);

    node.tracker.publish(old.signedHeader(), old.proof(), publication(old));
    network.pump();

    assertThat(names()).containsExactly("pq.aggregate_publication");
    assertThat(records.getFirst().errorType()).isEmpty();
    final Map<String, Object> published = data(records.getFirst());
    assertThat(mono(published.get("invoked"))).isPositive();
    assertThat(published).containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
    assertThat(map(published.get("result")))
        .containsEntry("outcome", "suppressed")
        .containsEntry("stage", "network")
        .containsEntry("reason", "stale");
  }

  @Test
  void anAggregateNotPublishedAsItsSlotIsAheadOfTheTrackingWindowIsReportedAsFailed() {
    final TestAggregate early = network.util.aggregate(SLOT.plus(3), AGGREGATOR, PROOF_SIZE, 2);

    node.tracker.publish(early.signedHeader(), early.proof(), publication(early));
    network.pump();

    assertThat(names()).containsExactly("pq.aggregate_publication");
    assertThat(records.getFirst().errorType()).contains("other");
    final Map<String, Object> published = data(records.getFirst());
    assertThat(published).containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
    assertThat(map(published.get("result")))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "network")
        .containsEntry("reason", "other");
    assertThat(node.tracker.isTracking(early.id())).isFalse();
  }

  @Test
  void anAggregatePublishedWhileUnsubscribedIsReportedAsFailedLocallyForWantOfTheTopic() {
    node.tracker.unsubscribe().finishStackTrace();
    network.pump();

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof(), publication(aggregate));
    network.pump();

    assertThat(names()).containsExactly("pq.aggregate_publication");
    assertThat(records.getFirst().errorType()).contains("no_topic");
    final Map<String, Object> published = data(records.getFirst());
    assertThat(published)
        .containsEntry("invoked", Map.of("missing", "not_reached"))
        .containsEntry("origin_dispatch", Map.of("missing", "not_reached"));
    assertThat(map(published.get("result")))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "local")
        .containsEntry("reason", "no_topic");
    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void anAggregateALocalAggregatorPublishesIsNoLongerReceived() {
    announce(peer1, bits(0));

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(names()).containsExactly("pq.aggregate_receive_incomplete");
    assertThat(data(records.getFirst())).containsEntry("outcome", "cancelled");
  }

  private PqMeasurement.Publication publication(final TestAggregate target) {
    return PqMeasurement.wagglePublication(
        node.tracker.getTopic(),
        AGGREGATOR,
        target.id().getHeaderRoot(),
        PqMeasurement.Vote.of(target.signedHeader().getMessage().getAggregate()),
        target.proof(),
        PqMeasurement.handoff());
  }

  private Map<String, Object> message(final TestAggregate target) {
    return Map.of(
        "topic",
        node.tracker.getTopic(),
        "transport",
        "waggle",
        "slot",
        target.id().getSlot().longValue(),
        "aggregator_index",
        AGGREGATOR.longValue(),
        "woof_header_root",
        target.id().getHeaderRoot().toHexString());
  }

  private void sendPiece(
      final NodeId from, final TestAggregate target, final int index, final boolean withHeader) {
    network.send(
        from,
        us,
        target.id(),
        Optional.empty(),
        Optional.of(network.util.piece(target, index, withHeader)));
  }

  private void sendAllPieces(final NodeId from, final TestAggregate target) {
    for (int index = 0; index < TOTAL_PROOF_CHUNKS; index++) {
      sendPiece(from, target, index, index == 0);
    }
  }

  private void announce(final NodeId from, final long have) {
    network.send(
        from, us, aggregate.id(), Optional.of(network.util.metadata(have, 0)), Optional.empty());
  }

  private List<String> names() {
    return records.stream().map(TelemetryEvent::name).toList();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent record) {
    return (Map<String, Object>) record.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(final Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Long> offsets(final Map<String, Object> progress) {
    return (List<Long>) progress.get("piece_offsets_us");
  }

  private static String id(final Object ref) {
    return (String) map(ref).get("id");
  }

  private static long mono(final Object point) {
    return Long.parseLong((String) map(point).get("mono_ns"));
  }
}
