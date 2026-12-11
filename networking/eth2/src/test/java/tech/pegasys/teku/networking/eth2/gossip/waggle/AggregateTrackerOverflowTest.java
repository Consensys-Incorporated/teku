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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.bits;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.Decoded;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Event;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Node;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * One tracker whose event thread is behind while a peer sends it more frames than it takes. What
 * the tracker itself has to handle meanwhile is handled all the same, once the event thread gets to
 * it, and only frames are shed.
 */
class AggregateTrackerOverflowTest {
  // 100 bytes per chunk
  private static final int PROOF_SIZE = 6_400;

  /** As many frames as the queue of the event thread holds tasks in production. */
  private static final int FLOOD_FRAMES = AsyncRunnerFactory.DEFAULT_MAX_QUEUE_SIZE;

  // 6 kB per chunk, so that the frames of a flood are more than a tracker lets wait
  private static final int FLOOD_PROOF_SIZE = 384_000;

  private final TrackerTestNetwork network = new TrackerTestNetwork();
  private final BoundedEventThread eventThread =
      new BoundedEventThread(AsyncRunnerFactory.DEFAULT_MAX_QUEUE_SIZE);
  private Node node;
  private NodeId us;
  private TestAggregate aggregate;
  private NodeId peer1;
  private NodeId peer2;
  private NodeId peer3;
  private NodeId flooder;

  @BeforeEach
  void setUp() {
    node = network.addNode(0, 1, eventThread);
    us = node.id;
    aggregate = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
    peer1 = addPeer(1);
    peer2 = addPeer(2);
    peer3 = addPeer(3);
    flooder = addPeer(9);
  }

  private NodeId addPeer(final int id) {
    final NodeId peer = network.addPuppet(id);
    network.connect(us, peer);
    return peer;
  }

  @Test
  void aFrameWrittenDuringAFloodIsNoLongerInFlight() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    assertThat(framesInFlight()).isPositive();

    flood();
    // The frames of the aggregate are written to the peers
    deliverAll();
    catchUp();

    assertThat(framesInFlight()).isZero();
    // Each chunk to the PUSH_PEERS of our peers
    assertThat(node.listener.chunksSent).isEqualTo(2 * TOTAL_PROOF_CHUNKS);
  }

  @Test
  void aHeaderCheckedDuringAFloodIsHeld() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);

    flood();
    check.complete(InternalValidationResult.ACCEPT);
    catchUp();

    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void anAggregateFoundInvalidDuringAFloodIsMarkedInvalid() {
    final SafeFuture<InternalValidationResult> imported = new SafeFuture<>();
    node.chain.setPendingImport(imported);
    IntStream.range(0, TOTAL_PROOF_CHUNKS).forEach(i -> sendPiece(peer1, aggregate, i, i == 0));
    assertThat(node.chain.getImported()).hasSize(1);

    flood();
    imported.complete(InternalValidationResult.reject("Invalid proof"));
    catchUp();

    assertThat(node.listener.events)
        .last()
        .isEqualTo(new Event("verified", aggregate.id(), "invalid"));
    // Its chunks are no longer served
    final int chunksBefore = chunksTo(peer3).size();
    announce(peer3, 0, allChunks());
    assertThat(chunksTo(peer3)).hasSize(chunksBefore);
  }

  @Test
  void aPeerThatSubscribesDuringAFloodIsKept() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    flood();
    final NodeId late = network.addPuppet(4);
    network.hub.connect(us, late);
    catchUp();

    assertThat(node.tracker.getPeers()).contains(late);
    // It is told what we hold
    assertThat(network.framesTo(late)).isNotEmpty();
  }

  @Test
  void aPeerThatUnsubscribesDuringAFloodIsDropped() {
    flood();
    network.hub.disconnect(us, peer1);
    catchUp();

    assertThat(node.tracker.getPeers()).doesNotContain(peer1).contains(peer2, peer3);
  }

  @Test
  void anAggregatePublishedDuringAFloodIsDisseminated() {
    flood();
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    catchUp();

    assertThat(node.listener.events).containsExactly(new Event("published", aggregate.id(), ""));
    assertThat(node.listener.chunksSent).isEqualTo(2 * TOTAL_PROOF_CHUNKS);
  }

  @Test
  void aWakeDueDuringAFloodIsHandled() {
    announce(peer1, allChunks(), 0);
    assertThat(requestsTo(peer1)).isEmpty();

    flood();
    // The timer of the request goes off
    network.time.advanceTimeByMillis(AggregateTracker.REQUEST_DELAY_MILLIS);
    network.asyncRunner.executeDueActions();
    catchUp();

    assertThat(requestsTo(peer1)).hasSize(1);
  }

  // ---- What is shed ---------------------------------------------------------------------------

  @Test
  void onlyFramesAreShedAndTheEventThreadRefusesNothing() {
    flood();
    final int shed = node.listener.framesShed;
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.hub.disconnect(us, peer1);
    catchUp();

    // The frames beyond what the tracker lets wait, each of the same size
    final long frameBytes =
        AggregateTracker.QUEUED_FRAME_OVERHEAD_BYTES
            + aggregate.id().sszSerialize().size()
            + floodPiece().size();
    assertThat(shed)
        .isEqualTo(FLOOD_FRAMES - (int) (AggregateTracker.MAX_QUEUED_FRAME_BYTES / frameBytes));
    assertThat(node.listener.framesShed).isEqualTo(shed);
    assertThat(eventThread.getRefused()).isZero();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void framesAreTakenAgainOnceTheEventThreadCaughtUp() {
    flood();
    catchUp();
    final int shed = node.listener.framesShed;

    announce(peer1, allChunks(), 0);

    assertThat(node.listener.framesShed).isEqualTo(shed);
    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();
  }

  @Test
  void theTrackersOwnEventsAreHandledBeforeTheFramesThatWait() {
    final TestAggregate ours = network.util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 3);
    eventThread.setBusy(true);
    queueAllPieces(peer1, aggregate);
    deliverAll();
    node.tracker.publish(ours.signedHeader(), ours.proof());
    catchUp();

    assertThat(node.listener.events)
        .extracting(Event::event, Event::id)
        .containsExactly(
            tuple("published", ours.id()),
            tuple("first_piece", aggregate.id()),
            tuple("received", aggregate.id()),
            tuple("verified", aggregate.id()));
  }

  @Test
  void aShedChunkIsRequestedOfAnotherPeerAndLeavesNoTrace() {
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    network.advance(AggregateTracker.REQUEST_DELAY_MILLIS);
    // One chunk is requested while no header is held, of either peer
    final NodeId asked = requestsTo(peer1).isEmpty() ? peer2 : peer1;
    final NodeId other = asked.equals(peer1) ? peer2 : peer1;
    assertThat(requestsTo(asked)).hasSize(1);
    assertThat(requestsTo(other)).isEmpty();
    final int index = Long.numberOfTrailingZeros(requestsTo(asked).getFirst());

    flood();
    leaveNoRoom();
    final int shed = node.listener.framesShed;
    // The answer arrives while no more frames are taken
    network.queue(
        asked,
        us,
        aggregate.id(),
        Optional.empty(),
        Optional.of(network.util.piece(aggregate, index, true)));
    assertThat(network.hub.deliverNext(asked, us)).isPresent();
    assertThat(node.listener.framesShed).isEqualTo(shed + 1);
    catchUp();

    assertThat(node.chain.getHeadersChecked()).isEmpty();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isZero();

    // Its request times out like one that was never answered
    network.advance(AggregateTracker.REQUEST_TIMEOUT_MILLIS);
    assertThat(requestsTo(other)).hasSize(1);
    final int next = Long.numberOfTrailingZeros(requestsTo(other).getFirst());
    sendPiece(other, aggregate, next, true);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(next));

    // The chunk that was shed was not noted as received: it is no duplicate if it comes again
    sendPiece(asked, aggregate, index, false);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(next) | bits(index));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aChunkIsNotRequestedAgainWhileItsAnswerWaits() {
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    network.advance(AggregateTracker.REQUEST_DELAY_MILLIS);
    final NodeId asked = requestsTo(peer1).isEmpty() ? peer2 : peer1;
    final NodeId other = asked.equals(peer1) ? peer2 : peer1;
    final long requested = requestsTo(asked).getFirst();
    final int index = Long.numberOfTrailingZeros(requested);

    // The answer arrives in time, but the event thread is behind until the request timed out
    eventThread.setBusy(true);
    network.queue(
        asked,
        us,
        aggregate.id(),
        Optional.empty(),
        Optional.of(network.util.piece(aggregate, index, true)));
    assertThat(network.hub.deliverNext(asked, us)).isPresent();
    network.time.advanceTimeByMillis(2 * AggregateTracker.REQUEST_TIMEOUT_MILLIS);
    network.asyncRunner.executeDueActions();
    catchUp();

    // The wake is handled before the answer, and does not take the request as unanswered: the
    // other peer is asked for nothing until the answer is handled, and never for its chunk
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(requested);
    assertThat(framesTo(other).stream().filter(frame -> frame.request().isPresent()))
        .isNotEmpty()
        .allSatisfy(
            frame -> {
              assertThat(frame.have()).contains(requested);
              assertThat(frame.request().orElseThrow() & requested).isZero();
            });
    assertThat(node.penalties).isEmpty();
  }

  // ---- Events that fail, and an event thread that does not take them
  // -----------------------------

  static Stream<Throwable> failures() {
    return Stream.of(new IllegalStateException("Unable to import"), new AssertionError("Broken"));
  }

  @ParameterizedTest
  @MethodSource("failures")
  void anEventThatFailsIsReportedAtOnceAndTheOnesAfterItAreHandled(final Throwable failure) {
    final TestAggregate second = network.util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 3);
    final TestAggregate third = network.util.aggregate(SLOT, AGGREGATOR.plus(2), PROOF_SIZE, 4);
    // What was reported by the time each import started
    final List<Integer> reportedBefore = new ArrayList<>();
    node.chain.setOnImport(
        () -> {
          reportedBefore.add(eventThread.getReported().size());
          throwUnchecked(failure);
        });
    eventThread.setBusy(true);
    queueAllPieces(peer1, aggregate);
    queueAllPieces(peer2, second);
    network.queue(
        peer3, us, third.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());
    deliverAll();

    assertThatThrownBy(this::catchUp).isSameAs(failure);

    // Each failure on its own, the first before the second import started
    assertThat(eventThread.getReported()).containsExactly(failure, failure);
    assertThat(reportedBefore).containsExactly(0, 1);
    assertThat(failure.getSuppressed()).isEmpty();
    // The frames after the ones whose handling failed, and whatever arrives from then on
    assertThat(node.tracker.isTracking(third.id())).isTrue();
    network.send(
        peer1, us, third.id(), Optional.of(network.util.metadata(bits(1), 0)), Optional.empty());
    assertThat(node.tracker.hasPeerEntry(third.id(), peer1)).isTrue();
  }

  @Test
  void eventsTheEventThreadDidNotTakeAreHandledWithTheNextOne() {
    eventThread.refuseNext();
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(eventThread.getRefused()).isEqualTo(1);
    assertThat(node.listener.events).isEmpty();

    // Any event has the event thread asked again, for everything that waits
    announce(peer1, allChunks(), 0);

    assertThat(eventThread.getRefused()).isEqualTo(1);
    assertThat(node.listener.events).containsExactly(new Event("published", aggregate.id(), ""));
    assertThat(node.tracker.hasPeerEntry(aggregate.id(), peer1)).isTrue();
  }

  @Test
  void nothingMoreIsHandledOnceTheEventThreadIsInterrupted() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 3);
    // The runner of the event thread stops it while it imports the aggregate
    node.chain.setOnImport(() -> Thread.currentThread().interrupt());
    eventThread.setBusy(true);
    queueAllPieces(peer1, aggregate);
    network.queue(
        peer2, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());
    deliverAll();
    try {
      catchUp();

      assertThat(node.chain.getImported()).hasSize(1);
      assertThat(node.tracker.isTracking(other.id())).isFalse();
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private TestAggregate staleAggregate() {
    return network.util.aggregate(
        UInt64.valueOf(SLOT.longValue() - 3), AGGREGATOR, FLOOD_PROOF_SIZE, 2);
  }

  private Bytes floodPiece() {
    return network.util.piece(staleAggregate(), 0, false);
  }

  /**
   * The event thread falls behind, and a peer sends as many frames as its queue holds tasks in
   * production, which is more than the tracker lets wait. They are about an aggregate whose
   * tracking window is over, so each of them is dropped once handled.
   */
  private void flood() {
    final TestAggregate stale = staleAggregate();
    final Optional<Bytes> piece = Optional.of(floodPiece());
    eventThread.setBusy(true);
    for (int i = 0; i < FLOOD_FRAMES; i++) {
      network.queue(flooder, us, stale.id(), Optional.empty(), piece);
    }
    while (network.hub.deliverNext(flooder, us).isPresent()) {
      // Until every frame of the flood is delivered
    }
    assertThat(node.listener.framesShed).isPositive();
  }

  /** After a flood, the smallest of frames are sent until one is shed: no frame fits any more. */
  private void leaveNoRoom() {
    final int shed = node.listener.framesShed;
    final Optional<Bytes> metadata = Optional.of(network.util.metadata(0, 0));
    while (node.listener.framesShed == shed) {
      network.queue(flooder, us, staleAggregate().id(), metadata, Optional.empty());
      assertThat(network.hub.deliverNext(flooder, us)).isPresent();
    }
  }

  private void queueAllPieces(final NodeId from, final TestAggregate target) {
    IntStream.range(0, TOTAL_PROOF_CHUNKS)
        .forEach(
            i ->
                network.queue(
                    from,
                    us,
                    target.id(),
                    Optional.empty(),
                    Optional.of(network.util.piece(target, i, i == 0))));
  }

  private static void throwUnchecked(final Throwable failure) {
    if (failure instanceof Error error) {
      throw error;
    }
    throw (RuntimeException) failure;
  }

  private void deliverAll() {
    while (network.hub.deliverNext()) {
      // Until every frame is delivered
    }
  }

  /** The event thread gets to what waited for it. */
  private void catchUp() {
    eventThread.setBusy(false);
    network.pump();
  }

  private int framesInFlight() {
    return Stream.of(peer1, peer2, peer3).mapToInt(node.tracker::getFramesInFlight).sum();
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

  private void announce(final NodeId from, final long have, final long request) {
    network.send(
        from,
        us,
        aggregate.id(),
        Optional.of(network.util.metadata(have, request)),
        Optional.empty());
  }

  private List<Decoded> framesTo(final NodeId peer) {
    return network.framesTo(peer).stream()
        .filter(decoded -> decoded.id().equals(aggregate.id()))
        .toList();
  }

  private List<Decoded> chunksTo(final NodeId peer) {
    return framesTo(peer).stream().filter(decoded -> decoded.chunkIndex().isPresent()).toList();
  }

  private List<Long> requestsTo(final NodeId peer) {
    return framesTo(peer).stream().flatMap(decoded -> decoded.request().stream()).toList();
  }
}
