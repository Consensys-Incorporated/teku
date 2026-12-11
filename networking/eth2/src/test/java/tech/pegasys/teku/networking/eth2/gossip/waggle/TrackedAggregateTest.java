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
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_RETRY_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_TIMEOUT_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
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
  private final Context context =
      new Context(
          (peer, objectId, metadata, pieces) -> {
            sentTo.add(peer);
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
    tracked.onMetadata(peer, allChunks(), 0, false, peers);
    tracked.onChunkValid(0, aggregate.chunk(0), peers, TRACKED_SINCE);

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
    final Map<NodeId, TopicPeer> peers =
        Map.of(new MockNodeId(1), new TopicPeer(), new MockNodeId(2), new TopicPeer());
    tracked.setHeader(new Held(aggregate.signedHeader()));
    peers.keySet().forEach(peer -> tracked.onMetadata(peer, allChunks(), 0, false, peers));
    tracked.onChunkValid(0, aggregate.chunk(0), peers, TRACKED_SINCE);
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
    tracked.onMetadata(peer, allChunks(), 0, false, peers);
    tracked.onChunkValid(0, aggregate.chunk(0), peers, TRACKED_SINCE);
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(REQUESTS_FROM);

    tracked.markSuperseded();

    assertThat(tracked.requestsChunks()).isFalse();
    assertThat(tracked.nextWake(TRACKED_SINCE, TRACKED_SINCE)).isEqualTo(TrackedAggregate.NEVER);
    assertThat(tracked.nextWake(REQUESTS_FROM, REQUESTS_FROM)).isEqualTo(TrackedAggregate.NEVER);
  }

  /**
   * The tracker asks every aggregate that lacks chunks for its next wake after every event, and
   * reading the bytes of a chunk serializes it: with up to 64 chunks of 3 KB read per aggregate and
   * event, that took nearly all the time of the event thread under load.
   */
  @Test
  void theChunksReceivedAreNotReadForTheRequestTimeout() {
    final List<ProofChunk> chunks = List.of(spy(aggregate.chunk(0)), spy(aggregate.chunk(1)));
    tracked.onChunkValid(0, chunks.get(0), NO_PEERS, TRACKED_SINCE);
    tracked.onChunkValid(1, chunks.get(1), NO_PEERS, TRACKED_SINCE);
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

    tracked.onChunkValid(0, chunk, NO_PEERS, TRACKED_SINCE);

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

  private void receive(final int index) {
    tracked.onChunkValid(index, aggregate.chunk(index), NO_PEERS, TRACKED_SINCE);
  }
}
