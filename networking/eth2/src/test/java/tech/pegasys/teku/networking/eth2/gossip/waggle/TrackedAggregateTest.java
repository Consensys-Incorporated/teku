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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_INTERVAL_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_PEERS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_RETRY_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_TIMEOUT_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.bit;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.TopicPeer;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Context;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Held;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk;

/** One tracked aggregate, handed its chunks as the tracker hands them over. */
class TrackedAggregateTest {
  private static final long TRACKED_SINCE = 1_000;
  private static final long REQUESTS_FROM = TRACKED_SINCE + REQUEST_DELAY_MILLIS;
  private static final Map<NodeId, TopicPeer> NO_PEERS = Map.of();
  private static final NodeId SENDER = new MockNodeId(0);

  // 1000 bytes per chunk but for the last one, which has 937
  private static final int PROOF_SIZE = 63_937;
  private static final int LAST_CHUNK = 63;
  // REQUEST_TIMEOUT, and 16 microseconds for each of the 1000 bytes of a chunk
  private static final long TIMEOUT_OF_FULL_CHUNKS = 516;
  // 16 microseconds for each of its 937 bytes are 14.992 milliseconds
  private static final long TIMEOUT_OF_LAST_CHUNK = 514;

  private final ProofBroadcastTestUtil util =
      new ProofBroadcastTestUtil(TestSpecFactory.createMainnetPq());
  private final TestAggregate aggregate = util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
  // The peer each frame was sent to
  private final List<NodeId> sentTo = new ArrayList<>();

  /** A frame handed to the network and not refused. */
  private record Frame(NodeId peer, boolean withMetadata, boolean withPieces) {}

  private final List<Frame> frames = new ArrayList<>();
  // The frames to these peers stay in flight until the test ends them, as the network's do
  private Predicate<NodeId> held = __ -> false;
  private final Map<NodeId, SafeFuture<Void>> inFlight = new LinkedHashMap<>();
  private final Context context =
      new Context(
          (peer, objectId, metadata, pieces) -> {
            sentTo.add(peer);
            frames.add(new Frame(peer, metadata.isPresent(), pieces.isPresent()));
            if (held.test(peer)) {
              final SafeFuture<Void> result = new SafeFuture<>();
              inFlight.put(peer, result);
              return result;
            }
            return SafeFuture.COMPLETE;
          },
          new AggregatePieceCodec(util.getSchemas()),
          util.getSchemas(),
          new Random(1),
          () -> TRACKED_SINCE,
          AggregateTrackerListener.NOOP);
  private final TrackedAggregate tracked =
      new TrackedAggregate(aggregate.id(), TRACKED_SINCE, context);

  @Test
  void chunksCountAsEmptyForTheRequestTimeoutUntilOneIsHeld() {
    assertThat(tracked.requestTimeout()).isEqualTo(REQUEST_TIMEOUT_MILLIS);
  }

  @Test
  void theRequestTimeoutCountsTheBytesOfAChunkReceived() {
    receive(0);

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theLongestChunkHeldStandsForAllInTheRequestTimeout() {
    receive(LAST_CHUNK);

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_LAST_CHUNK);

    receive(0);

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theShorterLastChunkDoesNotLowerTheRequestTimeout() {
    receive(0);
    receive(LAST_CHUNK);

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theRequestTimeoutCountsTheBytesOfTheChunksOfAPublishedAggregate() {
    tracked.holdAll(aggregate.chunks());

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theRequestTimeoutCountsTheChunksPublishedAfterAShorterOneWasReceived() {
    receive(LAST_CHUNK);

    tracked.holdAll(aggregate.chunks());

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theNextWakeIsWhenARequestTimesOutByTheLengthOfTheChunksHeld() {
    final NodeId peer = new MockNodeId(1);
    final Map<NodeId, TopicPeer> peers = Map.of(peer, new TopicPeer());
    tracked.setHeader(new Held(aggregate.signedHeader()));
    tracked.onMetadata(peer, allChunks(), 0, peers);
    tracked.onChunkValid(0, aggregate.chunk(0), peer, peers, TRACKED_SINCE, TRACKED_SINCE);

    tracked.requestMissingChunks(peers, REQUESTS_FROM, REQUESTS_FROM);

    assertThat(tracked.nextWake(REQUESTS_FROM, REQUESTS_FROM))
        .isEqualTo(REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS);
  }

  /**
   * While the event thread is behind, the answer to a request may be among the frames that wait:
   * the peer is not late, we are.
   */
  @Test
  void aRequestIsNotTakenAsUnansweredWhileFramesFromBeforeItsTimeoutWait() {
    final NodeId sender = new MockNodeId(1);
    final Map<NodeId, TopicPeer> peers =
        Map.of(sender, new TopicPeer(), new MockNodeId(2), new TopicPeer());
    tracked.setHeader(new Held(aggregate.signedHeader()));
    peers.keySet().forEach(peer -> tracked.onMetadata(peer, allChunks(), 0, peers));
    tracked.onChunkValid(0, aggregate.chunk(0), sender, peers, TRACKED_SINCE, TRACKED_SINCE);
    tracked.requestMissingChunks(peers, REQUESTS_FROM, REQUESTS_FROM);
    final int sent = sentTo.size();
    final long timesOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;

    // The oldest frame that waits arrived just before the requests timed out
    tracked.requestMissingChunks(peers, timesOutAt, timesOutAt - 1);

    assertThat(sentTo).hasSize(sent);
    assertThat(tracked.nextWake(timesOutAt, timesOutAt - 1))
        .isEqualTo(timesOutAt + REQUEST_RETRY_DELAY_MILLIS);

    // Once every frame from before the timeout is handled, the chunks are requested again
    assertThat(tracked.nextWake(timesOutAt, timesOutAt)).isEqualTo(TrackedAggregate.NEVER);
    tracked.requestMissingChunks(peers, timesOutAt, timesOutAt);

    assertThat(sentTo).hasSizeGreaterThan(sent);
  }

  @Test
  void aSupersededAggregateRequestsNothingAndHasNoWakeForRequests() {
    final NodeId peer = new MockNodeId(1);
    final Map<NodeId, TopicPeer> peers = Map.of(peer, new TopicPeer());
    tracked.setHeader(new Held(aggregate.signedHeader()));
    tracked.onMetadata(peer, allChunks(), 0, peers);
    tracked.onChunkValid(0, aggregate.chunk(0), peer, peers, TRACKED_SINCE, TRACKED_SINCE);
    // With no request delay, the wake that goes away is that of the request made right away
    tracked.requestMissingChunks(peers, REQUESTS_FROM, REQUESTS_FROM);
    assertThat(tracked.nextWake(REQUESTS_FROM, REQUESTS_FROM))
        .isEqualTo(REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS);

    tracked.markSuperseded();

    assertThat(tracked.requestsChunks()).isFalse();
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(TrackedAggregate.NEVER);
    assertThat(tracked.nextWake(REQUESTS_FROM, REQUESTS_FROM)).isEqualTo(TrackedAggregate.NEVER);
  }

  @Test
  void aChunkAnotherPeerSendsOnceTheRequestTimedOutCountsOnceAsUnansweredByThePeerAsked() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);
    final long timedOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;

    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, timedOutAt, timedOutAt);

    assertThat(peers.get(asked).getUnansweredRequests()).isEqualTo(1);
    assertThat(peers.get(other).getUnansweredRequests()).isZero();

    // The chunk is held, so its request counts no more
    tracked.requestMissingChunks(
        peers, timedOutAt + TIMEOUT_OF_FULL_CHUNKS, timedOutAt + TIMEOUT_OF_FULL_CHUNKS);

    assertThat(peers.get(asked).getUnansweredRequests()).isEqualTo(1);
  }

  @Test
  void aChunkAnotherPeerSendsBeforeTheRequestTimedOutCountsAsUnansweredByNobody() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);

    final long inTime = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS - 1;
    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, inTime, inTime);

    assertThat(peers.get(asked).getUnansweredRequests()).isZero();
  }

  /**
   * The event thread may be behind: what counts is when the copy arrived, as the answer of the peer
   * asked may wait behind it.
   */
  @Test
  void aCopyThatArrivedBeforeTheRequestTimedOutCountsAsUnansweredByNobodyHoweverLateItIsHandled() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);
    final long timedOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;

    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, timedOutAt + 300, timedOutAt - 1);

    assertThat(peers.get(asked).getUnansweredRequests()).isZero();
  }

  @Test
  void aCopyThatArrivedOnceTheRequestTimedOutCountsAsUnansweredByThePeerAskedWhenHandledLater() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);
    final long timedOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;

    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, timedOutAt + 300, timedOutAt);

    assertThat(peers.get(asked).getUnansweredRequests()).isEqualTo(1);
  }

  /**
   * A copy is judged late by the request timeout once it is held, the one requests are made by from
   * then on: the first chunk kept counts for it, so a copy kept after {@code REQUEST_TIMEOUT} but
   * within the timeout that counts its bytes is not late.
   */
  @Test
  void aCopyKeptWithinTheTimeoutThatCountsItsBytesCountsAsUnansweredByNobody() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    tracked.setHeader(new Held(aggregate.signedHeader()));
    tracked.onMetadata(asked, bit(1), 0, peers);
    tracked.requestMissingChunks(peers, REQUESTS_FROM, REQUESTS_FROM);

    final long inTime = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS - 1;
    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, inTime, inTime);

    assertThat(REQUEST_TIMEOUT_MILLIS).isLessThan(TIMEOUT_OF_FULL_CHUNKS - 1);
    assertThat(peers.get(asked).getUnansweredRequests()).isZero();
  }

  @Test
  void aChunkRequestedAgainOfAnotherPeerCountsOnceAsUnansweredByThePeerAskedFirst() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);
    tracked.onMetadata(other, bit(1), 0, peers);
    final long timedOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;

    tracked.requestMissingChunks(peers, timedOutAt, timedOutAt);

    assertThat(peers.get(asked).getUnansweredRequests()).isEqualTo(1);

    // The request it answers is the one made of the other peer, which did not time out
    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, timedOutAt + 1, timedOutAt + 1);

    assertThat(peers.get(asked).getUnansweredRequests()).isEqualTo(1);
    assertThat(peers.get(other).getUnansweredRequests()).isZero();
  }

  @Test
  void aRequestForgottenAsItsPeerLeftCountsAsUnansweredByNobody() {
    final NodeId asked = new MockNodeId(1);
    final NodeId other = new MockNodeId(2);
    final Map<NodeId, TopicPeer> peers = Map.of(asked, new TopicPeer(), other, new TopicPeer());
    requestChunk1Of(asked, peers);
    tracked.onMetadata(other, bit(1), 0, peers);

    tracked.forgetRequestsTo(asked);
    final long timedOutAt = REQUESTS_FROM + TIMEOUT_OF_FULL_CHUNKS;
    tracked.onChunkValid(1, aggregate.chunk(1), other, peers, timedOutAt, timedOutAt);

    assertThat(peers.get(asked).getUnansweredRequests()).isZero();
  }

  /** Holds the header and chunk 0, and requests chunk 1 of {@code peer}, which announced it. */
  private void requestChunk1Of(final NodeId peer, final Map<NodeId, TopicPeer> peers) {
    tracked.setHeader(new Held(aggregate.signedHeader()));
    tracked.onChunkValid(0, aggregate.chunk(0), SENDER, peers, TRACKED_SINCE, TRACKED_SINCE);
    tracked.onMetadata(peer, bit(1), 0, peers);
    tracked.requestMissingChunks(peers, REQUESTS_FROM, REQUESTS_FROM);
  }

  /**
   * The tracker asks every aggregate that lacks chunks for its next wake after every event, and
   * reading the bytes of a chunk serializes it: with up to 64 chunks of 3 KB read per aggregate and
   * event, that took nearly all the time of the event thread under load.
   */
  @Test
  void theChunksReceivedAreNotReadForTheRequestTimeout() {
    final List<ProofChunk> chunks = List.of(spy(aggregate.chunk(0)), spy(aggregate.chunk(1)));
    tracked.onChunkValid(0, chunks.get(0), SENDER, NO_PEERS, TRACKED_SINCE, TRACKED_SINCE);
    tracked.onChunkValid(1, chunks.get(1), SENDER, NO_PEERS, TRACKED_SINCE, TRACKED_SINCE);
    clearInvocations(chunks.toArray());

    assertThat(tracked.nextWake(REQUESTS_FROM, REQUESTS_FROM)).isEqualTo(TrackedAggregate.NEVER);
    tracked.requestMissingChunks(NO_PEERS, REQUESTS_FROM, REQUESTS_FROM);
    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);

    verifyNoInteractions(chunks.toArray());
  }

  @Test
  void theChunksOfAPublishedAggregateAreNotReadForTheRequestTimeout() {
    final List<ProofChunk> chunks = aggregate.chunks().stream().map(chunk -> spy(chunk)).toList();
    tracked.holdAll(chunks);
    clearInvocations(chunks.toArray());

    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);

    verifyNoInteractions(chunks.toArray());
  }

  /** The length of a chunk is read from the size of its list, which does not serialize it. */
  @Test
  void aChunkReceivedIsHeldWithoutReadingItsBytes() {
    final ProofChunk chunk = spy(aggregate.chunk(0));

    tracked.onChunkValid(0, chunk, SENDER, NO_PEERS, TRACKED_SINCE, TRACKED_SINCE);

    verify(chunk, never()).getChunk();
    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  @Test
  void theChunksOfAPublishedAggregateAreHeldWithoutReadingTheirBytes() {
    final List<ProofChunk> chunks = aggregate.chunks().stream().map(chunk -> spy(chunk)).toList();

    tracked.holdAll(chunks);

    chunks.forEach(chunk -> verify(chunk, never()).getChunk());
    assertThat(tracked.requestTimeout()).isEqualTo(TIMEOUT_OF_FULL_CHUNKS);
  }

  // ---- Rounds of announcements -----------------------------------------------------------------

  @Test
  void aRoundTellsAtMostAnnouncePeersPeersAndTheNextOneIsHeldBackForTheInterval() {
    assertThat(ANNOUNCE_PEERS).isEqualTo(6);
    final Map<NodeId, TopicPeer> peers = topicPeers(20);
    holdChunk0WithoutRequests();
    assertThat(tracked.isAnnouncementPendingAndDue(TRACKED_SINCE)).isTrue();

    tracked.announce(peers, TRACKED_SINCE);

    assertThat(takeAnnouncements()).hasSize(ANNOUNCE_PEERS).doesNotHaveDuplicates();
    final long nextRoundAt = TRACKED_SINCE + ANNOUNCE_INTERVAL_MILLIS;
    assertThat(tracked.isAnnouncementPendingAndDue(nextRoundAt - 1)).isFalse();
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(nextRoundAt);
    assertThat(tracked.isAnnouncementPendingAndDue(nextRoundAt)).isTrue();
  }

  @Test
  void everyPeerIsToldOnceWithinTheRoundsItTakesAtAnnouncePeersPeersPerRound() {
    final Map<NodeId, TopicPeer> peers = topicPeers(20);
    holdChunk0WithoutRequests();
    final int rounds = (peers.size() + ANNOUNCE_PEERS - 1) / ANNOUNCE_PEERS;
    final Set<NodeId> told = new HashSet<>();

    long now = TRACKED_SINCE;
    for (int round = 0; round < rounds; round++) {
      assertThat(tracked.isAnnouncementPendingAndDue(now)).isTrue();
      tracked.announce(peers, now);
      final List<NodeId> announced = takeAnnouncements();
      assertThat(announced).hasSize(Math.min(ANNOUNCE_PEERS, peers.size() - told.size()));
      assertThat(announced).allSatisfy(peer -> assertThat(told.add(peer)).isTrue());
      now += ANNOUNCE_INTERVAL_MILLIS;
    }

    // No peer is left to be told, so there are no more rounds and nothing to wake up for
    assertThat(told).isEqualTo(peers.keySet());
    assertThat(tracked.isAnnouncementPendingAndDue(now)).isFalse();
    assertThat(tracked.nextWake(now, now)).isEqualTo(TrackedAggregate.NEVER);
  }

  @Test
  void peersToldAlongWithAChunkAndPeersWhoseAnnouncementIsOmittedTakeNoPlaceInARound() {
    final Map<NodeId, TopicPeer> peers = topicPeers(11);
    tracked.setHeader(new Held(aggregate.signedHeader()));
    holdChunk0WithoutRequests();
    // Peers 1 to 3 hold every chunk, so their announcement is omitted, and peer 4 is banned
    for (int i = 1; i <= 3; i++) {
      tracked.onMetadata(new MockNodeId(i), allChunks(), 0, peers);
    }
    tracked.banPeer(new MockNodeId(4));
    // Peer 5 asks for chunk 0, which brings what we have along
    tracked.onMetadata(new MockNodeId(5), 0, bit(0), peers);
    assertThat(frames).containsExactly(new Frame(new MockNodeId(5), true, true));
    frames.clear();

    tracked.announce(peers, TRACKED_SINCE);

    // The six others are told in one round, and no peer is left for the next
    assertThat(takeAnnouncements())
        .containsExactlyInAnyOrderElementsOf(
            List.of(
                new MockNodeId(6),
                new MockNodeId(7),
                new MockNodeId(8),
                new MockNodeId(9),
                new MockNodeId(10),
                new MockNodeId(11)));
    assertThat(tracked.isAnnouncementPendingAndDue(TRACKED_SINCE + ANNOUNCE_INTERVAL_MILLIS))
        .isFalse();
  }

  /**
   * If what we have changing started the order over, the peers at its end would never be told while
   * chunks keep becoming valid.
   */
  @Test
  void theOrderGoesOnAcrossChangesOfWhatWeHave() {
    final Map<NodeId, TopicPeer> peers = topicPeers(20);
    holdChunk0WithoutRequests();
    final List<List<NodeId>> rounds = new ArrayList<>();

    long now = TRACKED_SINCE;
    for (int round = 0; round < 4; round++) {
      if (round > 0) {
        receive(round);
      }
      tracked.announce(peers, now);
      rounds.add(takeAnnouncements());
      now += ANNOUNCE_INTERVAL_MILLIS;
    }

    // Three rounds tell 18 peers, and the fourth the two left, then the first ones again
    final Set<NodeId> firstThree = new HashSet<>();
    rounds.subList(0, 3).forEach(firstThree::addAll);
    assertThat(firstThree).hasSize(18);
    final List<NodeId> fourth = rounds.get(3);
    assertThat(fourth).hasSize(ANNOUNCE_PEERS);
    assertThat(fourth.subList(0, 2)).doesNotContainAnyElementsOf(firstThree);
    assertThat(fourth.subList(2, ANNOUNCE_PEERS))
        .containsExactlyElementsOf(rounds.get(0).subList(0, ANNOUNCE_PEERS - 2));
  }

  @Test
  void roundsResumeWhenWhatWeHaveChanges() {
    final Map<NodeId, TopicPeer> peers = topicPeers(3);
    holdChunk0WithoutRequests();
    tracked.announce(peers, TRACKED_SINCE);
    assertThat(takeAnnouncements()).hasSize(3);
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(TrackedAggregate.NEVER);

    receive(1);

    final long nextRoundAt = TRACKED_SINCE + ANNOUNCE_INTERVAL_MILLIS;
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(nextRoundAt);
    tracked.announce(peers, nextRoundAt);
    assertThat(takeAnnouncements()).containsExactlyInAnyOrderElementsOf(peers.keySet());
  }

  @Test
  void noRoundIsMadeWhileNoPeerIsToBeToldSoTheNextOneIsNotHeldBack() {
    final Map<NodeId, TopicPeer> peers = topicPeers(2);
    holdChunk0WithoutRequests();
    peers.keySet().forEach(peer -> tracked.onMetadata(peer, allChunks(), 0, peers));
    tracked.announce(peers, TRACKED_SINCE);
    assertThat(takeAnnouncements()).isEmpty();
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(TrackedAggregate.NEVER);

    // A peer subscribes
    final NodeId newPeer = new MockNodeId(3);
    peers.put(newPeer, new TopicPeer());
    tracked.markAnnouncementPending();

    assertThat(tracked.isAnnouncementPendingAndDue(TRACKED_SINCE + 1)).isTrue();
    tracked.announce(peers, TRACKED_SINCE + 1);
    assertThat(takeAnnouncements()).containsExactly(newPeer);
  }

  /**
   * A frame fails only after it was handed to the network, once the round that sent it is over: the
   * peer took its place in that round, and is told again once the rounds come back to it, without
   * holding back the rounds of the other peers.
   */
  @Test
  void aPeerWhoseAnnouncementFailsIsToldAgainInTurnAndHoldsBackNoRound() {
    final Map<NodeId, TopicPeer> peers = topicPeers(12);
    holdChunk0WithoutRequests();
    // The first announcement of the round stays in flight
    final AtomicBoolean heldOne = new AtomicBoolean();
    held = __ -> heldOne.compareAndSet(false, true);

    tracked.announce(peers, TRACKED_SINCE);

    final List<NodeId> first = takeAnnouncements();
    assertThat(first).hasSize(ANNOUNCE_PEERS);
    final NodeId failed = first.getFirst();
    assertThat(inFlight).containsOnlyKeys(failed);

    // It fails once the round is over
    inFlight.get(failed).completeExceptionally(new IllegalStateException("Refused"));

    // The next round is an interval later, and tells the six peers that were not told yet
    final long second = TRACKED_SINCE + ANNOUNCE_INTERVAL_MILLIS;
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(second);
    tracked.announce(peers, second);
    assertThat(takeAnnouncements()).hasSize(ANNOUNCE_PEERS).doesNotContainAnyElementsOf(first);

    // The one after it tells the peer whose announcement failed, in its turn
    final long third = second + ANNOUNCE_INTERVAL_MILLIS;
    assertThat(tracked.nextWake(second, second)).isEqualTo(third);
    tracked.announce(peers, third);
    assertThat(takeAnnouncements()).containsExactly(failed);
    assertThat(tracked.nextWake(third, third)).isEqualTo(TrackedAggregate.NEVER);
  }

  @Test
  void twoAggregatesMakeTheirRoundsIndependentlyAndInTheirOwnOrder() {
    final Map<NodeId, TopicPeer> peers = topicPeers(20);
    final TestAggregate otherAggregate = util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 2);
    final TrackedAggregate other =
        new TrackedAggregate(otherAggregate.id(), TRACKED_SINCE, context);
    holdChunk0WithoutRequests();
    other.markSuperseded();
    other.onChunkValid(0, otherAggregate.chunk(0), SENDER, NO_PEERS, TRACKED_SINCE, TRACKED_SINCE);

    tracked.announce(peers, TRACKED_SINCE);
    final List<NodeId> toldOfOne = takeAnnouncements();
    other.announce(peers, TRACKED_SINCE);
    final List<NodeId> toldOfOther = takeAnnouncements();

    assertThat(toldOfOne).hasSize(ANNOUNCE_PEERS);
    assertThat(toldOfOther).hasSize(ANNOUNCE_PEERS);
    assertThat(toldOfOther).isNotEqualTo(toldOfOne);
    final long nextRoundAt = TRACKED_SINCE + ANNOUNCE_INTERVAL_MILLIS;
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(nextRoundAt);
    assertThat(other.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(nextRoundAt);
  }

  private static Map<NodeId, TopicPeer> topicPeers(final int count) {
    final Map<NodeId, TopicPeer> peers = new LinkedHashMap<>();
    for (int i = 1; i <= count; i++) {
      peers.put(new MockNodeId(i), new TopicPeer());
    }
    return peers;
  }

  /**
   * Holds chunk 0, pushed to no peer, of an aggregate that is superseded, so that it has no
   * requests to wake up for.
   */
  private void holdChunk0WithoutRequests() {
    tracked.markSuperseded();
    receive(0);
  }

  /** The peers announced to on their own since the last call, in the order they were told. */
  private List<NodeId> takeAnnouncements() {
    final List<NodeId> announced =
        frames.stream()
            .filter(frame -> frame.withMetadata() && !frame.withPieces())
            .map(Frame::peer)
            .toList();
    frames.clear();
    return announced;
  }

  private void receive(final int index) {
    tracked.onChunkValid(
        index, aggregate.chunk(index), SENDER, NO_PEERS, TRACKED_SINCE, TRACKED_SINCE);
  }
}
