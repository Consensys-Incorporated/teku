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
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.bits;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.networking.eth2.gossip.waggle.FakeAggregateTrackerChain.Imported;
import tech.pegasys.teku.networking.eth2.gossip.waggle.FakeWaggleHub.Frame;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.Decoded;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Node;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Penalty;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * Two to four trackers wired through one in-memory network. After every run, every frame the
 * network carried is checked for the obligations Lighthouse penalises.
 */
class AggregateTrackerScenarioTest {
  // About the size of a real proof: 3,125 bytes per chunk
  private static final int PROOF_SIZE = 200_000;

  private final TrackerTestNetwork network = new TrackerTestNetwork();
  private final TestAggregate aggregate = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);

  @AfterEach
  void checkObligations() {
    // The trackers' frames: puppets break the rules on purpose
    network.util.assertSendersKeptTheirObligations(
        network.hub.getSent().stream().filter(frame -> network.isTracker(frame.from())).toList());
  }

  @Test
  void anAggregatePublishedAtOneEndCompletesAtEveryNode() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    // A line, so that C only gets what B passes on
    network.connect(a.id, b.id);
    network.connect(b.id, c.id);

    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertImportedOnce(b, aggregate);
    assertImportedOnce(c, aggregate);
    // The publisher hands nothing over: it has the aggregate already
    assertThat(a.chain.getImported()).isEmpty();
    assertNoPenalties(a, b, c);
  }

  @Test
  void anAggregateCompletesThoughTwoPeersPushedEveryChunkWhileItsHeaderWasChecked() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    // A triangle, so that C gets every chunk twice: from the aggregator, and from B passing it on
    network.connect(a.id, b.id);
    network.connect(a.id, c.id);
    network.connect(b.id, c.id);
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    c.chain.setHeaderCheck(__ -> check);
    // Frames to C only move when the test says
    network.hub.stall(c.id);
    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    network.hub.release(c.id);

    // B's connection is the faster one: two of its frames reach C for each of A's
    final List<Integer> chunksReachingC = new ArrayList<>();
    for (boolean delivered = true; delivered; ) {
      delivered = false;
      for (final NodeId from : List.of(a.id, b.id, b.id)) {
        final Optional<Frame> frame = network.hub.deliverNext(from, c.id);
        delivered |= frame.isPresent();
        frame.ifPresent(f -> network.util.decode(f).chunkIndex().ifPresent(chunksReachingC::add));
      }
    }
    assertThat(chunksReachingC).hasSize(2 * TOTAL_PROOF_CHUNKS);
    // As many pieces as a proof has chunks reached C without bringing it every chunk
    assertThat(Set.copyOf(chunksReachingC.subList(0, TOTAL_PROOF_CHUNKS)))
        .hasSizeLessThan(TOTAL_PROOF_CHUNKS);
    assertThat(c.chain.getImported()).isEmpty();

    check.complete(InternalValidationResult.ACCEPT);
    network.advance(3_000);

    // Neither peer sends a chunk again, so C has to have kept each of them
    assertImportedOnce(c, aggregate);
    assertNoPenalties(a, b, c);
  }

  @Test
  void aNodeThatJoinsLateCatchesUp() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    network.connect(a.id, b.id);
    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertImportedOnce(b, aggregate);
    network.advance(1_000);

    final Node c = network.addNode(3, 3);
    network.connect(b.id, c.id);
    network.advance(200);

    assertImportedOnce(c, aggregate);
    // Past the push phase, so C requested every chunk, one at a time
    assertThat(requests(b.id, c.id)).isEmpty();
    assertThat(requests(c.id, b.id)).hasSize(TOTAL_PROOF_CHUNKS);
    assertNoPenalties(a, b, c);
  }

  @Test
  void aChunkRequestThatIsNeverAnsweredIsMadeOfAnotherPeer() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    network.connect(a.id, b.id);
    network.connect(a.id, c.id);
    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    network.advance(1_000);
    // B announces what it has to D, and never sends it a chunk
    final NodeId dId = new MockNodeId(4);
    network.hub.loseFrames(
        frame -> frame.from().equals(b.id) && frame.to().equals(dId) && frame.pieces().isPresent());

    final Node d = network.addNode(4, 4);
    network.connect(b.id, d.id);
    network.connect(c.id, d.id);
    network.advance(2_000);

    assertImportedOnce(d, aggregate);
    final List<Integer> askedOfB = requestedChunks(d.id, b.id);
    final List<Integer> askedOfC = requestedChunks(d.id, c.id);
    assertThat(askedOfB).isNotEmpty();
    assertThat(askedOfC).containsAll(askedOfB);
    assertNoPenalties(a, b, c, d);
  }

  @Test
  void ofTwoHeadersAnAggregatorSignedForASlotEachNodeKeepsTheFirstAndIgnoresTheOther() {
    final TestAggregate equivocation = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    final NodeId aggregator = network.addPuppet(9);
    network.connect(aggregator, a.id);
    network.connect(aggregator, b.id);
    network.connect(a.id, b.id);
    network.connect(b.id, c.id);

    // Both first chunks are on their way before either node passes anything on
    network.queue(
        aggregator,
        a.id,
        aggregate.id(),
        Optional.empty(),
        Optional.of(network.util.piece(aggregate, 0, true)));
    network.queue(
        aggregator,
        b.id,
        equivocation.id(),
        Optional.empty(),
        Optional.of(network.util.piece(equivocation, 0, true)));
    network.pump();
    sendAll(aggregator, a.id, aggregate, Optional.empty(), 1);
    sendAll(aggregator, b.id, equivocation, Optional.empty(), 1);
    network.advance(1_000);

    assertImportedOnce(a, aggregate);
    assertImportedOnce(b, equivocation);
    assertImportedOnce(c, equivocation);
    assertNoPenalties(a, b, c);
  }

  @Test
  void aPeerSendingAnInvalidChunkIsPenalisedAndTheAggregateStillCompletes() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final NodeId attacker = network.addPuppet(9);
    network.connect(a.id, b.id);
    network.connect(attacker, b.id);
    network.send(
        attacker,
        b.id,
        aggregate.id(),
        Optional.empty(),
        Optional.of(
            network.util.piece(
                network.util.corrupted(aggregate.chunk(7)),
                Optional.of(aggregate.signedHeader()))));

    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertImportedOnce(b, aggregate);
    assertThat(b.penalties).containsExactly(new Penalty(attacker, AggregatePenalty.INVALID_CHUNK));
    assertNoPenalties(a);
  }

  @Test
  void aPeerWhoseHaveShrinksIsPenalised() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final NodeId liar = network.addPuppet(9);
    network.connect(a.id, b.id);
    network.connect(liar, b.id);
    network.send(
        liar,
        b.id,
        aggregate.id(),
        Optional.of(network.util.metadata(bits(0, 1), 0)),
        Optional.empty());

    network.send(
        liar,
        b.id,
        aggregate.id(),
        Optional.of(network.util.metadata(bits(0), 0)),
        Optional.empty());
    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(b.penalties).containsExactly(new Penalty(liar, AggregatePenalty.LOST_CHUNK));
    assertImportedOnce(b, aggregate);
  }

  @Test
  void anAggregateOfANonCanonicalSplitEndsInvalidWithNobodyPenalised() {
    final TestAggregate nonCanonical = network.util.nonCanonicalAggregate(SLOT, AGGREGATOR);
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    final NodeId aggregator = network.addPuppet(9);
    network.connect(aggregator, a.id);
    network.connect(a.id, b.id);
    network.connect(b.id, c.id);

    sendAll(aggregator, a.id, nonCanonical, Optional.empty(), 0);
    network.advance(1_000);

    for (final Node node : List.of(a, b, c)) {
      assertThat(node.tracker.getHeldChunks(nonCanonical.id())).isEqualTo(allChunks());
      assertThat(node.chain.getImported()).isEmpty();
    }
    assertNoPenalties(a, b, c);
  }

  @Test
  void aPeerLeavingMidObjectIsReplacedByAnother() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    final Node c = network.addNode(3, 3);
    network.connect(a.id, b.id);
    network.connect(a.id, c.id);
    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    network.advance(1_000);
    final Node d = network.addNode(4, 4);
    // Frames to D only move when the test says, so that B can leave halfway
    network.hub.stall(d.id);
    network.connect(b.id, d.id);
    network.connect(c.id, d.id);
    network.advance(100);
    for (int guard = 0;
        Long.bitCount(d.tracker.getHeldChunks(aggregate.id())) < TOTAL_PROOF_CHUNKS / 2;
        guard++) {
      assertThat(guard).isLessThan(10_000);
      network.hub.release(d.id);
      network.hub.deliverNext();
      network.hub.stall(d.id);
      network.advance(5);
    }
    network.hub.release(d.id);

    network.disconnect(b.id, d.id);
    network.advance(100);

    assertImportedOnce(d, aggregate);
    assertNoPenalties(a, b, c, d);
  }

  @Test
  void aNodeCompletesThoughTheFirstFrameWithTheHeaderSentToItWasRefused() {
    final Node a = network.addNode(1, 1);
    final Node b = network.addNode(2, 2);
    // Refused for a full queue, while the smaller frames queued after it went through
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.from().equals(a.id)
                && network.util.decode(frame).withHeader()
                && refusedOne.compareAndSet(false, true));
    network.connect(a.id, b.id);

    a.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.advance(2_000);

    assertThat(refusedOne).isTrue();
    assertImportedOnce(b, aggregate);
    assertNoPenalties(a, b);
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private void sendAll(
      final NodeId from,
      final NodeId to,
      final TestAggregate target,
      final Optional<Bytes> metadata,
      final int firstIndex) {
    for (int i = firstIndex; i < TOTAL_PROOF_CHUNKS; i++) {
      network.send(
          from, to, target.id(), metadata, Optional.of(network.util.piece(target, i, i == 0)));
    }
  }

  private static void assertImportedOnce(final Node node, final TestAggregate target) {
    assertThat(node.chain.getImported())
        .containsExactly(new Imported(target.signedHeader(), target.proof()));
  }

  private static void assertNoPenalties(final Node... nodes) {
    for (final Node node : nodes) {
      assertThat(node.penalties).describedAs("Penalties given by %s", node.id).isEmpty();
    }
  }

  private List<Decoded> framesBetween(final NodeId from, final NodeId to) {
    final List<Decoded> frames = new ArrayList<>();
    for (final Frame frame : network.hub.getSent()) {
      if (frame.from().equals(from) && frame.to().equals(to)) {
        frames.add(network.util.decode(frame));
      }
    }
    return frames;
  }

  private List<Long> requests(final NodeId from, final NodeId to) {
    return framesBetween(from, to).stream().flatMap(decoded -> decoded.request().stream()).toList();
  }

  private List<Integer> requestedChunks(final NodeId from, final NodeId to) {
    final List<Integer> chunks = new ArrayList<>();
    for (final long request : requests(from, to)) {
      for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
        if ((request & bits(i)) != 0) {
          chunks.add(i);
        }
      }
    }
    return chunks;
  }
}
