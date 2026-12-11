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
import static org.assertj.core.api.Assertions.tuple;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_INTERVAL_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_PEERS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.PUSH_PEERS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.PUSH_PHASE_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_RETRY_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_TIMEOUT_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.bits;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT_MILLIS;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.Decoded;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Event;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Node;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Penalty;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/** One tracker, and puppets that send it what each test needs and record what they get. */
class AggregateTrackerTest {
  // 100 bytes per chunk
  private static final int PROOF_SIZE = 6_400;

  /**
   * Past the push phase, and past the interval after the rounds of announcements made at its start,
   * the one made at once and the one made an interval later of what became valid meanwhile, so that
   * the next round is made as soon as it is pending.
   */
  private static final long PAST_PUSH_PHASE_AND_ROUND =
      Math.max(PUSH_PHASE_MILLIS, 2 * ANNOUNCE_INTERVAL_MILLIS);

  private TrackerTestNetwork network = new TrackerTestNetwork();
  private Node node;
  private NodeId us;
  private TestAggregate aggregate;
  private NodeId peer1;
  private NodeId peer2;
  private NodeId peer3;

  @BeforeEach
  void setUp() {
    setUp(1);
  }

  private void setUp(final long seed) {
    network = new TrackerTestNetwork();
    node = network.addNode(0, seed);
    us = node.id;
    aggregate = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
    peer1 = addPeer(1);
    peer2 = addPeer(2);
    peer3 = addPeer(3);
  }

  private NodeId addPeer(final int id) {
    final NodeId peer = network.addPuppet(id);
    network.connect(us, peer);
    return peer;
  }

  // ---- Message checks ---------------------------------------------------------------------------

  @Test
  void aMalformedObjectIdIsPenalised() {
    network.sendRaw(
        peer1,
        us,
        Bytes.of(1, 2, 3),
        Optional.of(network.util.metadata(bits(0), 0)),
        Optional.empty());

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.MALFORMED_MESSAGE));
  }

  @Test
  void piecesThatDoNotDecodeArePenalised() {
    send(peer1, Optional.empty(), Optional.of(Bytes.fromHexString("0xffffffffffffffff")));

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.MALFORMED_MESSAGE));
    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void metadataThatDoesNotDecodeIsPenalised() {
    send(peer1, Optional.of(Bytes.of(1, 2, 3)), Optional.empty());

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.MALFORMED_MESSAGE));
  }

  @Test
  void theAggregateOfAnAggregatorIneligibleToUsIsIgnoredWithoutPenalty() {
    node.chain.setEligible(AGGREGATOR, false);

    announce(peer1, bits(0), 0);

    assertThat(node.penalties).isEmpty();
    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"-3, false", "-2, true", "0, true", "1, false"})
  void onlyAggregatesInTheirTrackingWindowAreTracked(final int slotOffset, final boolean tracked) {
    final TestAggregate other =
        network.util.aggregate(
            UInt64.valueOf(SLOT.longValue() + slotOffset), AGGREGATOR, PROOF_SIZE, 2);

    network.send(
        peer1, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());

    assertThat(node.tracker.isTracking(other.id())).isEqualTo(tracked);
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aggregatesOfAnotherForkAreIgnored() {
    node.chain.setForkDigest(Bytes4.fromHexString("0xaabbccdd"));

    announce(peer1, bits(0), 0);

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void oneHeaderIsHeldPerSlotAndAggregator() {
    final TestAggregate equivocation = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    sendPiece(peer1, aggregate, 0, true);

    network.send(
        peer2,
        us,
        equivocation.id(),
        Optional.empty(),
        Optional.of(network.util.piece(equivocation, 0, true)));

    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
    assertThat(node.tracker.isTracking(equivocation.id())).isFalse();
    assertThat(node.chain.getHeadersChecked()).containsExactly(aggregate.signedHeader());
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatNamesASecondAggregateOfASlotAndAggregatorIsPenalisedOnce() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    announce(peer1, bits(0), 0);

    network.send(
        peer1, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());

    assertThat(node.penalties)
        .containsExactly(penalty(peer1, AggregatePenalty.SECOND_AGGREGATE_ID));
    assertThat(node.tracker.isTracking(other.id())).isFalse();

    // Nothing it says about either is used from then on, and it is not penalised again
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer1, other, 0, true);

    assertThat(node.penalties).hasSize(1);
    assertThat(node.chain.getHeadersChecked()).isEmpty();
  }

  @Test
  void peersCanNameDifferentAggregatesOfASlotAndAggregatorUntilAHeaderIsHeld() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    announce(peer1, bits(0), 0);

    network.send(
        peer2, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());

    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();
    assertThat(node.tracker.isTracking(other.id())).isTrue();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void nothingAboutTheAggregateWeComeToHoldIsSentToAPeerThatNamedAnother() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    // We may request chunks of it from the peer, which would reject ours as a second aggregate
    network.send(
        peer2, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());

    sendAllPieces(peer1, aggregate);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
    assertThat(framesTo(peer2)).isEmpty();
    assertThat(framesTo(peer3)).isNotEmpty();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatNamesAnotherAggregateThanTheOneWeHoldIsSentNothingMoreAboutOurs() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);
    sendPiece(peer1, aggregate, 0, true);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    final int sentBefore = framesTo(peer2).size();

    network.send(
        peer2, us, other.id(), Optional.of(network.util.metadata(bits(0), 0)), Optional.empty());
    sendPiece(peer1, aggregate, 1, false);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(framesTo(peer2)).hasSize(sentBefore);
    assertThat(framesTo(peer3)).hasSizeGreaterThan(sentBefore);
    assertThat(node.tracker.isTracking(other.id())).isFalse();
    assertThat(node.penalties).isEmpty();
  }

  // ---- Header -----------------------------------------------------------------------------------

  @Test
  void aChunkWithoutAHeaderIsDroppedWithoutPenaltyWhileNoneIsHeld() {
    sendPiece(peer1, aggregate, 0, false);

    assertThat(node.penalties).isEmpty();
    assertThat(node.chain.getHeadersChecked()).isEmpty();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isZero();

    // The chunk was not noted as received, so it may come again, with the header
    sendPiece(peer1, aggregate, 0, true);

    assertThat(node.penalties).isEmpty();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void chunksAreOnlyKeptOnceTheHeaderTheyCameWithPassed() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer2, aggregate, 1, false);

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isZero();

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void nothingIsRequestedWhileTheHeaderIsChecked() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, allChunks(), 0);

    network.advance(300);

    assertThat(requestsTo(peer2)).isEmpty();

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(requestsTo(peer2)).hasSize(1);
  }

  @Test
  void everyChunkThatWaitsForAHeaderIsKeptHoweverManyPiecesBringThem() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    // Twice as many pieces as a proof has chunks, the first half of them bringing half the chunks
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      sendPiece(peer1, aggregate, i, i == 0);
      sendPiece(peer2, aggregate, i, i == 0);
    }

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    // A peer never sends a chunk again, so a piece that was dropped would be lost for good
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(allChunks());
    assertThat(node.chain.getImported()).hasSize(1);
    assertThat(node.penalties).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void aChunkThatDoesNotFitTheHeaderBeingCheckedIsPenalisedAndDoesNotWait(final int index) {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);

    // Whether or not the chunk at its index waits already
    send(
        peer2,
        Optional.empty(),
        Optional.of(
            network.util.piece(network.util.corrupted(aggregate.chunk(index)), Optional.empty())));

    assertThat(node.penalties).containsExactly(penalty(peer2, AggregatePenalty.INVALID_CHUNK));

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
    assertThat(node.penalties).hasSize(1);
  }

  @Test
  void theHeaderThatCameWithAChunkThatWaitedAlreadyIsCheckedNext() {
    final Queue<SafeFuture<InternalValidationResult>> checks = new ArrayDeque<>();
    final SafeFuture<InternalValidationResult> first = new SafeFuture<>();
    checks.add(first);
    checks.add(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    node.chain.setHeaderCheck(__ -> checks.remove());
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer2, aggregate, 0, true);

    first.complete(InternalValidationResult.reject("Invalid signature"));
    network.pump();

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.INVALID_HEADER));
    assertThat(node.chain.getHeadersChecked()).hasSize(2);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void aHeaderThatDoesNotMatchItsIdIsPenalised() {
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 2);

    send(peer1, Optional.empty(), Optional.of(network.util.piece(other, 0, true)));

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.HEADER_MISMATCH));
    assertThat(node.chain.getHeadersChecked()).isEmpty();
  }

  @Test
  void anInvalidHeaderIsPenalisedAndTheNextOneChecked() {
    final Queue<SafeFuture<InternalValidationResult>> checks = new ArrayDeque<>();
    final SafeFuture<InternalValidationResult> first = new SafeFuture<>();
    checks.add(first);
    checks.add(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    node.chain.setHeaderCheck(__ -> checks.remove());
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer2, aggregate, 1, true);

    first.complete(InternalValidationResult.reject("Invalid signature"));
    network.pump();

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.INVALID_HEADER));
    assertThat(node.chain.getHeadersChecked()).hasSize(2);
    // The chunk of the peer whose header failed went with it
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(1));
  }

  @Test
  void aSlowHeaderCheckIsWaitedForAndItsAnswerAppliesThoughAnotherOneStarted() {
    final SafeFuture<InternalValidationResult> first = new SafeFuture<>();
    node.chain.setHeaderCheck(
        __ -> node.chain.getHeadersChecked().size() == 1 ? first : new SafeFuture<>());
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer2, aggregate, 1, true);

    network.advance(AggregateTracker.HEADER_CHECK_WATCHDOG_MILLIS - 100);
    assertThat(node.chain.getHeadersChecked()).hasSize(1);
    // Past the watchdog, one more check starts, and the first one still counts
    network.advance(200);
    assertThat(node.chain.getHeadersChecked()).hasSize(2);
    first.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(node.penalties).isEmpty();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0, 1));
  }

  @Test
  void aHeaderCheckThatNeverAnswersIsStartedAgainOncePerWatchdogPeriod() {
    node.chain.setHeaderCheck(__ -> new SafeFuture<>());
    sendPiece(peer1, aggregate, 0, true);

    network.advance(3 * AggregateTracker.HEADER_CHECK_WATCHDOG_MILLIS + 100);

    assertThat(node.chain.getHeadersChecked()).hasSize(4);
  }

  @Test
  void anIgnoreFromAnEarlierCheckDoesNotStartOneMore() {
    final SafeFuture<InternalValidationResult> first = new SafeFuture<>();
    node.chain.setHeaderCheck(
        __ -> node.chain.getHeadersChecked().size() == 1 ? first : new SafeFuture<>());
    sendPiece(peer1, aggregate, 0, true);
    network.advance(AggregateTracker.HEADER_CHECK_WATCHDOG_MILLIS + 100);
    assertThat(node.chain.getHeadersChecked()).hasSize(2);

    first.complete(InternalValidationResult.IGNORE);
    network.advance(AggregateTracker.HEADER_CHECK_WATCHDOG_MILLIS / 2);

    // The second check runs still: the first one's ignore says nothing of it
    assertThat(node.chain.getHeadersChecked()).hasSize(2);
  }

  @Test
  void aHeaderCheckThatThrowsIsStartedAgain() {
    node.chain.setHeaderCheck(
        __ -> {
          if (node.chain.getHeadersChecked().size() == 1) {
            throw new IllegalStateException("Thrown on purpose");
          }
          return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
        });
    sendPiece(peer1, aggregate, 0, true);

    network.advance(1_000);

    assertThat(node.chain.getHeadersChecked()).hasSize(2);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void anIgnoredHeaderIsCheckedAgainAndTheAggregateCompletesWithTheChunksThatWaited() {
    final Queue<SafeFuture<InternalValidationResult>> checks = new ArrayDeque<>();
    final SafeFuture<InternalValidationResult> first = new SafeFuture<>();
    checks.add(first);
    checks.add(SafeFuture.completedFuture(InternalValidationResult.IGNORE));
    checks.add(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    node.chain.setHeaderCheck(__ -> checks.remove());
    // The peer pushes every chunk while the header is checked, and never sends one again
    sendAllPieces(peer1, aggregate);

    first.complete(InternalValidationResult.IGNORE);
    network.advance(5_000);

    assertThat(node.chain.getHeadersChecked()).hasSize(3);
    assertThat(node.chain.getImported()).hasSize(1);
    assertThat(requestsTo(peer1)).isEmpty();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aHeaderIsNotCheckedIfItsChunkIsInvalid() {
    send(
        peer1,
        Optional.empty(),
        Optional.of(
            network.util.piece(
                network.util.corrupted(aggregate.chunk(0)),
                Optional.of(aggregate.signedHeader()))));

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.INVALID_CHUNK));
    assertThat(node.chain.getHeadersChecked()).isEmpty();
  }

  // ---- Chunks -----------------------------------------------------------------------------------

  @Test
  void aChunkIndexOutOfBoundsIsPenalised() {
    send(
        peer1,
        Optional.empty(),
        Optional.of(
            network.util.piece(
                network.util.withIndex(aggregate.chunk(0), TOTAL_PROOF_CHUNKS),
                Optional.of(aggregate.signedHeader()))));

    assertThat(node.penalties)
        .containsExactly(penalty(peer1, AggregatePenalty.CHUNK_INDEX_OUT_OF_BOUNDS));
  }

  @Test
  void aChunkThePeerSentBeforeIsPenalised() {
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer1, aggregate, 1, false);

    sendPiece(peer1, aggregate, 1, false);

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.DUPLICATE_CHUNK));
  }

  @Test
  void aChunkWithAnInvalidInclusionProofIsPenalisedAndNotKept() {
    sendPiece(peer1, aggregate, 0, true);

    send(
        peer2,
        Optional.empty(),
        Optional.of(
            network.util.piece(network.util.corrupted(aggregate.chunk(2)), Optional.empty())));

    assertThat(node.penalties).containsExactly(penalty(peer2, AggregatePenalty.INVALID_CHUNK));
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void aPenalisedPeerIsIgnoredForTheRestOfTheAggregate() {
    sendPiece(peer1, aggregate, 0, true);
    send(
        peer2,
        Optional.empty(),
        Optional.of(
            network.util.piece(network.util.corrupted(aggregate.chunk(2)), Optional.empty())));

    sendPiece(peer2, aggregate, 3, false);

    assertThat(node.penalties).hasSize(1);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0));
  }

  @Test
  void aValidChunkIsKeptEvenIfTheMetadataItCameWithIsRejected() {
    sendPiece(peer1, aggregate, 0, true);

    send(
        peer2,
        Optional.of(network.util.metadata(0, bits(1))),
        Optional.of(network.util.piece(aggregate, 1, false)));

    assertThat(node.penalties)
        .containsExactly(penalty(peer2, AggregatePenalty.REQUEST_FOR_HELD_CHUNK));
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0, 1));
  }

  // ---- Metadata ---------------------------------------------------------------------------------

  @Test
  void aHaveThatShrinksIsPenalised() {
    announce(peer1, bits(0, 1), 0);

    announce(peer1, bits(0), 0);

    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.LOST_CHUNK));
  }

  @Test
  void aRequestForAChunkThePeerAnnouncedIsPenalised() {
    announce(peer1, bits(0), bits(0));

    assertThat(node.penalties)
        .containsExactly(penalty(peer1, AggregatePenalty.REQUEST_FOR_HELD_CHUNK));
  }

  // ---- Pushing ----------------------------------------------------------------------------------

  @Test
  void aPublishedChunkIsPushedToPushPeersPeersNotKnownToHoldIt() {
    final NodeId peer4 = addPeer(4);
    announce(peer2, bits(0), 0);

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(Stream.of(peer1, peer3, peer4).filter(peer -> wasSentChunk(peer, 0)))
        .hasSize(PUSH_PEERS);
    assertThat(wasSentChunk(peer2, 0)).isFalse();
  }

  @Test
  void aChunkAPeerSentIsNotPushed() {
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer1, aggregate, 1, false);

    assertThat(chunksTo(peer2)).isEmpty();
    assertThat(chunksTo(peer3)).isEmpty();
  }

  @Test
  void theHeaderGoesWithAChunkOnlyToPeersNotKnownToHoldIt() {
    sendPiece(peer1, aggregate, 0, true);
    sendPiece(peer1, aggregate, 1, false);

    // Peer 2 holds a chunk, and so the header; peer 3 holds nothing until we send it one
    announce(peer2, bits(5), bits(0));
    announce(peer2, bits(5), bits(1));
    announce(peer3, 0, bits(0));
    announce(peer3, bits(0), bits(1));

    assertThat(chunksTo(peer2)).containsExactly(chunk(0, false), chunk(1, false));
    assertThat(chunksTo(peer3)).containsExactly(chunk(0, true), chunk(1, false));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
  void pushesPreferThePeersWithTheFewestFramesInFlight(final long seed) {
    setUp(seed);
    final NodeId peer4 = addPeer(4);
    // Frames to peers 3 and 4 stay in flight
    network.hub.stall(peer3);
    network.hub.stall(peer4);
    final TestAggregate other = network.util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 2);
    node.tracker.publish(other.signedHeader(), other.proof());
    network.pump();

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    // Peers 1 and 2 have nothing in flight: every chunk goes to one of them before it goes to a
    // peer that is behind
    assertThat(
            Stream.of(peer1, peer2)
                .flatMap(peer -> chunksTo(peer).stream())
                .map(SentChunk::index)
                .distinct())
        .hasSize(TOTAL_PROOF_CHUNKS);
  }

  @Test
  void thePushPhaseDoesNotApplyToTheAggregator() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);

    network.advance(1_000);
    network.connect(us, peer2);

    final List<SentChunk> pushed = chunksTo(peer2);
    assertThat(pushed).hasSize(TOTAL_PROOF_CHUNKS);
    // Pushed in one go: the first carries the header
    assertThat(pushed.getFirst().withHeader()).isTrue();
    assertThat(pushed).filteredOn(SentChunk::withHeader).hasSize(1);
  }

  // ---- Announcing -------------------------------------------------------------------------------

  @Test
  void chunksThatBecomeValidTogetherAreAnnouncedTogether() {
    sendPiece(peer1, aggregate, 0, true);
    network.advance(10);
    sendPiece(peer1, aggregate, 1, false);
    network.advance(10);
    sendPiece(peer1, aggregate, 2, false);

    assertThat(announcementsTo(peer1)).containsExactly(bits(0));

    network.advance(30);

    assertThat(announcementsTo(peer1)).containsExactly(bits(0), bits(0, 1, 2));
  }

  @Test
  void aNewPeerIsToldWhatWeHoldByTheNextRound() {
    sendPiece(peer1, aggregate, 0, true);

    final NodeId peer4 = addPeer(4);

    // A round was just made, and the next one waits for the interval
    assertThat(announcementsTo(peer4)).isEmpty();

    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer4)).containsExactly(bits(0));
  }

  @Test
  void aPeerThatSubscribesOnceEveryPeerWasToldIsToldAtOnce() {
    sendPiece(peer1, aggregate, 0, true);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    final NodeId peer4 = addPeer(4);

    assertThat(announcementsTo(peer4)).containsExactly(bits(0));
  }

  @Test
  void publishingTellsAtMostAnnouncePeersPeersAtOnceAndTheOthersByTheRoundsThatFollow() {
    final List<NodeId> receivers = addPeers(14);
    // A peer sent us a chunk of the aggregate of our validator, which it got from another node of
    // ours, and its push phase is over: publishing pushes no chunk
    sendPiece(peer1, aggregate, 0, true);
    network.advance(Math.max(PUSH_PHASE_MILLIS, 3 * ANNOUNCE_INTERVAL_MILLIS));
    final int chunksSent = node.listener.chunksSent;

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(node.listener.chunksSent).isEqualTo(chunksSent);
    assertThat(toldAllChunks(receivers)).hasSize(ANNOUNCE_PEERS);

    network.advance(ANNOUNCE_INTERVAL_MILLIS - 1);
    assertThat(toldAllChunks(receivers)).hasSize(ANNOUNCE_PEERS);
    network.advance(1);
    assertThat(toldAllChunks(receivers)).hasSize(2 * ANNOUNCE_PEERS);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    assertThat(toldAllChunks(receivers)).hasSize(receivers.size());

    // Each of them once
    network.advance(2 * ANNOUNCE_INTERVAL_MILLIS);
    assertThat(receivers)
        .allSatisfy(peer -> assertThat(announcementsTo(peer)).containsOnlyOnce(allChunks()));
  }

  @Test
  void publishingMakesNoRoundAheadOfTheInterval() {
    final List<NodeId> receivers = addPeers(14);
    sendPiece(peer1, aggregate, 0, true);
    network.advance(Math.max(PUSH_PHASE_MILLIS, 3 * ANNOUNCE_INTERVAL_MILLIS));
    // Another chunk becomes valid, and a round of announcements is made just now
    sendPiece(peer1, aggregate, 1, false);
    assertThat(receivers.stream().filter(peer -> announcementsTo(peer).contains(bits(0, 1))))
        .hasSize(ANNOUNCE_PEERS);
    network.advance(ANNOUNCE_INTERVAL_MILLIS - 1);

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(toldAllChunks(receivers)).isEmpty();

    // The round is made once the interval passed
    network.advance(1);
    assertThat(toldAllChunks(receivers)).hasSize(ANNOUNCE_PEERS);
  }

  @Test
  void theTrackerWakesUpForARoundHeldBackAtTheIntervalAndNoLongerOnceEveryPeerIsTold() {
    final List<NodeId> receivers = addPeers(14);
    sendPiece(peer1, aggregate, 0, true);
    final int toldFirst = toldOf(receivers, bits(0)).size();
    assertThat(toldFirst).isLessThan(receivers.size());

    // Nothing but a wake makes the next round
    network.advance(ANNOUNCE_INTERVAL_MILLIS - 1);
    assertThat(toldOf(receivers, bits(0))).hasSize(toldFirst);
    network.advance(1);
    assertThat(toldOf(receivers, bits(0))).hasSize(toldFirst + ANNOUNCE_PEERS);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    assertThat(toldOf(receivers, bits(0))).hasSize(receivers.size());

    // Every peer was told: no wake comes before the next thing to do, which is far off
    final int asked = network.delaysAskedFor.size();
    network.advance(4 * ANNOUNCE_INTERVAL_MILLIS);
    assertThat(network.delaysAskedFor.subList(asked, network.delaysAskedFor.size()))
        .allSatisfy(
            delay -> assertThat(delay.toMillis()).isGreaterThan(4 * ANNOUNCE_INTERVAL_MILLIS));
    assertThat(receivers)
        .allSatisfy(peer -> assertThat(announcementsTo(peer)).containsOnlyOnce(bits(0)));
  }

  @Test
  void aPeerThatAnnouncedEveryChunkIsNotToldWhatWeHold() {
    announce(peer2, allChunks(), 0);
    final int index = chunkNotRequestedOf(peer2, 0);

    sendPiece(peer1, aggregate, index, true);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer2)).isEmpty();
    assertThat(announcementsTo(peer3)).containsExactly(bits(index));

    // Nor is an announcement of it answered with ours
    announce(peer2, allChunks(), 0);

    assertThat(announcementsTo(peer2)).isEmpty();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatHoldsTheSameChunksAsUsIsStillToldWhatWeHold() {
    announce(peer2, bits(0), 0);

    sendPiece(peer1, aggregate, 0, true);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    // It is still pushing, and could push us the chunk if it did not know we hold it
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
  }

  @Test
  void aRequestToAPeerThatHoldsEveryChunkStillCarriesWhatWeHold() {
    // Nothing is requested while the header is checked, so the first request is made once we hold
    // a chunk
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, allChunks(), 0);
    network.advance(AggregateTracker.REQUEST_DELAY_MILLIS);

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(announcementsTo(peer2)).isEmpty();
    assertThat(requestsTo(peer2)).hasSize(1);
    assertThat(framesTo(peer2)).hasSize(1);
    assertThat(framesTo(peer2).getFirst().have()).contains(bits(0));
  }

  @Test
  void aPeerIsNoLongerToldWhatWeHoldOnceItAnnouncedEveryChunk() {
    sendPiece(peer1, aggregate, 0, true);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));

    announce(peer2, allChunks(), 0);
    final int index = chunkNotRequestedOf(peer2, 1);
    sendPiece(peer1, aggregate, index, false);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, index));
  }

  @Test
  void aPeerThatSentUsEveryChunkIsNotToldWhatWeHold() {
    sendAllPieces(peer1, aggregate);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    // It announced nothing, and was told what we held until it had sent us every chunk
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(allChunks());
    assertThat(announcementsTo(peer1)).isNotEmpty().doesNotContain(allChunks());
  }

  @Test
  void aPeerWeSentEveryChunkIsNotToldWhatWeHoldWhenItComesBack() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);
    // It told us nothing, and was told what we hold with the first chunk
    assertThat(announcementsTo(peer1)).containsExactly(allChunks());

    network.disconnect(us, peer1);
    network.connect(us, peer1);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer1)).containsExactly(allChunks());
  }

  @Test
  void aPeerIsNotToldWhatWeHoldOnceWhatItAnnouncedSentUsAndWasSentCoversEveryChunk() {
    sendPiece(peer1, aggregate, 0, true);
    // It asks for chunk 0, which it is sent unless it was pushed it, and then sends us chunk 1
    announce(peer2, allChunks() & ~bits(0, 1), bits(0));
    assertThat(chunksTo(peer2)).extracting(SentChunk::index).containsExactly(0);

    sendPiece(peer2, aggregate, 1, false);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerKnownToHoldEveryChunkButOneIsStillToldWhatWeHold() {
    sendPiece(peer1, aggregate, 0, true);
    // Nothing tells us that it holds chunk 2
    announce(peer2, allChunks() & ~bits(0, 1, 2), bits(0));
    assertThat(chunksTo(peer2)).extracting(SentChunk::index).containsExactly(0);

    sendPiece(peer2, aggregate, 1, false);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer2)).containsExactly(bits(0), bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerKnownToHoldEveryChunkIsNotToldWhatWeHoldWhenItComesBack() {
    announce(peer2, allChunks(), 0);
    final int index = chunkNotRequestedOf(peer2, 0);
    sendPiece(peer1, aggregate, index, true);

    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    network.connect(us, peer2);
    network.connect(us, peer3);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer2)).isEmpty();
    // What we queued for a peer before may not have reached it, so it is told again
    assertThat(announcementsTo(peer3)).containsExactly(bits(index), bits(index));
  }

  // ---- Requesting -------------------------------------------------------------------------------

  @Test
  void aChunkIsRequestedRightAwayWhileNoHeaderIsHeld() {
    announce(peer1, allChunks(), 0);

    assertThat(requestsTo(peer1)).hasSize(1);
    assertThat(Long.bitCount(requestsTo(peer1).getFirst())).isEqualTo(1);
    assertThat(framesTo(peer1).getLast().have()).contains(0L);
  }

  @Test
  void everyAnnouncerIsAskedForADifferentChunkWhileNoHeaderIsHeld() {
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    announce(peer3, allChunks(), 0);

    network.advance(REQUEST_DELAY_MILLIS);

    final List<Long> requests =
        Stream.of(peer1, peer2, peer3).flatMap(peer -> requestsTo(peer).stream()).toList();
    assertThat(requests).hasSize(3).allMatch(request -> Long.bitCount(request) == 1);
    assertThat(requests.stream().reduce(0L, (a, b) -> a | b))
        .matches(all -> Long.bitCount(all) == 3);
  }

  @Test
  void aPeerThatPushedAChunkWithoutTheHeaderIsNotAskedWhileItIsHeld() {
    sendPiece(peer1, aggregate, 5, false);
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);

    network.advance(REQUEST_DELAY_MILLIS);

    assertThat(requestsTo(peer1)).isEmpty();
    assertThat(requestsTo(peer2)).hasSize(1);
    assertThat(node.penalties).isEmpty();
  }

  /**
   * Its chunk does not tell a peer that leaves the header out for good from a Teku peer whose frame
   * with the header was refused after the chunks queued behind it went through, which sends the
   * header again once asked. No event but the wake for the end of the hold comes.
   */
  @Test
  void aHeldPeerThatIsTheOnlyAnnouncerIsAskedOnceTheRequestTimeoutPassed() {
    final long heldAt = now();
    sendPiece(peer1, aggregate, 5, false);
    announce(peer1, allChunks(), 0);

    network.advanceTo(heldAt + REQUEST_TIMEOUT_MILLIS - 5);

    assertThat(requestsTo(peer1)).isEmpty();

    network.advance(10);

    assertThat(requestsTo(peer1)).hasSize(1);
  }

  @Test
  void aHeldPeerIsAskedOnceTheRequestTimeoutPassedThoughAnotherAnnouncerWasAsked() {
    final long heldAt = now();
    sendPiece(peer1, aggregate, 5, false);
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer2)).hasSize(1);

    network.advanceTo(heldAt + REQUEST_TIMEOUT_MILLIS + 5);

    assertThat(requestsTo(peer1)).hasSize(1);
  }

  @Test
  void aChunkAnsweredWithoutTheHeaderIsRequestedOfAnotherPeerRightAway() {
    final int index = requestAChunkOfPeer1();
    announce(peer2, bits(index), 0);
    assertThat(requestsTo(peer2)).isEmpty();

    sendPiece(peer1, aggregate, index, false);

    assertThat(requestsTo(peer2)).containsExactly(bits(index));
    assertThat(requestsTo(peer1)).hasSize(1);
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatAnswersWithoutTheHeaderIsAskedAtMostOncePerRequestTimeout() {
    final int index = requestAChunkOfPeer1();
    final long firstAnswerAt = now();
    sendPiece(peer1, aggregate, index, false);
    network.advanceTo(firstAnswerAt + REQUEST_TIMEOUT_MILLIS - 5);
    assertThat(requestsTo(peer1)).hasSize(1);
    network.advance(10);
    assertThat(requestsTo(peer1)).hasSize(2);

    final long secondAnswerAt = now();
    sendPiece(peer1, aggregate, Long.numberOfTrailingZeros(requestsTo(peer1).getLast()), false);
    network.advanceTo(secondAnswerAt + REQUEST_TIMEOUT_MILLIS - 5);

    assertThat(requestsTo(peer1)).hasSize(2);

    network.advance(10);

    assertThat(requestsTo(peer1)).hasSize(3);
  }

  @Test
  void theSendersOfChunksDroppedWithARejectedHeaderAreHeldAndTheirRequestsForgotten() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    final List<Integer> requested = requestAChunkOfPeer1AndPeer2();
    final int withHeader = chunkOtherThan(requested);
    sendPiece(peer3, aggregate, withHeader, true);
    sendPiece(peer1, aggregate, requested.get(0), false);
    sendPiece(peer2, aggregate, requested.get(1), false);

    check.complete(InternalValidationResult.reject("Invalid signature"));
    network.pump();

    assertThat(node.penalties).containsExactly(penalty(peer3, AggregatePenalty.INVALID_HEADER));
    // Held, they are not asked again for now
    assertThat(requestsTo(peer1)).hasSize(1);
    assertThat(requestsTo(peer2)).hasSize(1);
    // Both chunks they answered are requested of other peers right away
    final NodeId peer4 = addPeer(4);
    final NodeId peer5 = addPeer(5);
    announce(peer4, bits(requested.get(0)), 0);
    announce(peer5, bits(requested.get(1)), 0);
    assertThat(requestsTo(peer4)).containsExactly(bits(requested.get(0)));
    assertThat(requestsTo(peer5)).containsExactly(bits(requested.get(1)));
  }

  @Test
  void aHeldPeerIsAskedAgainOnceItResubscribes() {
    sendPiece(peer1, aggregate, 5, false);
    announce(peer1, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).isEmpty();

    network.disconnect(us, peer1);
    network.connect(us, peer1);

    assertThat(requestsTo(peer1)).hasSize(1);
  }

  @Test
  void aHeldPeerIsAskedOnceAHeaderIsHeld() {
    sendPiece(peer1, aggregate, 5, false);
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).isEmpty();

    sendPiece(peer2, aggregate, Long.numberOfTrailingZeros(requestsTo(peer2).getFirst()), true);

    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
    assertThat(requestsTo(peer1)).hasSize(1);
    assertThat(node.penalties).isEmpty();
  }

  /** Has peer1, the only peer to announce chunks, asked for one while no header is held. */
  private int requestAChunkOfPeer1() {
    announce(peer1, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).hasSize(1);
    return Long.numberOfTrailingZeros(requestsTo(peer1).getFirst());
  }

  /** Has peer1 and peer2 announce every chunk and each asked for one; returns those chunks. */
  private List<Integer> requestAChunkOfPeer1AndPeer2() {
    announce(peer1, allChunks(), 0);
    announce(peer2, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).hasSize(1);
    assertThat(requestsTo(peer2)).hasSize(1);
    return Stream.of(peer1, peer2)
        .map(peer -> Long.numberOfTrailingZeros(requestsTo(peer).getFirst()))
        .toList();
  }

  private static int chunkOtherThan(final List<Integer> indices) {
    return IntStream.range(0, TOTAL_PROOF_CHUNKS)
        .filter(index -> !indices.contains(index))
        .findFirst()
        .orElseThrow();
  }

  private long now() {
    return network.time.getTimeInMillis().longValue();
  }

  @Test
  void theChunksOfEveryAnnouncerThatArriveWhileTheHeaderIsCheckedAreKept() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    final List<NodeId> announcers = List.of(peer1, peer2, peer3);
    announcers.forEach(peer -> announce(peer, allChunks(), 0));
    network.advance(REQUEST_DELAY_MILLIS);
    final List<Integer> requested =
        announcers.stream()
            .map(peer -> Long.numberOfTrailingZeros(requestsTo(peer).getFirst()))
            .toList();

    // Each of them brings the header with its first chunk; the first one is checked
    for (int i = 0; i < announcers.size(); i++) {
      sendPiece(announcers.get(i), aggregate, requested.get(i), true);
    }
    assertThat(node.chain.getHeadersChecked()).hasSize(1);
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isZero();

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(node.tracker.getHeldChunks(aggregate.id()))
        .isEqualTo(bits(requested.get(0), requested.get(1), requested.get(2)));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void theRarestChunksAreRequestedFirstAndOneAtATimeFromEachPeer() {
    // Nothing is requested while the header is checked, so both announcements are known by then
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, bits(1, 2), 0);
    announce(peer3, bits(2), 0);

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(requestsTo(peer2)).containsExactly(bits(1));
    assertThat(requestsTo(peer3)).containsExactly(bits(2));
  }

  @Test
  void aRequestThatTimesOutIsMadeOfAnotherPeer() {
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, bits(1), 0);
    announce(peer3, bits(1), 0);
    assertThat(requestsTo(peer2)).containsExactly(bits(1));

    // REQUEST_TIMEOUT, and 16 microseconds for each of the 100 bytes of a chunk
    network.advance(495);

    assertThat(requestsTo(peer3)).isEmpty();

    network.advance(10);

    assertThat(requestsTo(peer3)).containsExactly(bits(1));
    assertThat(requestsTo(peer2)).hasSize(1);
  }

  @Test
  void aRequestTimesOutLaterTheLongerTheChunksHeldAre() {
    // 3125 bytes per chunk
    aggregate = network.util.aggregate(SLOT, AGGREGATOR, 200_000, 1);
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, bits(1), 0);
    announce(peer3, bits(1), 0);
    assertThat(requestsTo(peer2)).containsExactly(bits(1));

    // REQUEST_TIMEOUT, and 16 microseconds for each of the 3125 bytes of a chunk
    network.advance(545);

    assertThat(requestsTo(peer3)).isEmpty();

    network.advance(10);

    assertThat(requestsTo(peer3)).containsExactly(bits(1));
    assertThat(requestsTo(peer2)).hasSize(1);
  }

  @Test
  void theRequestsMadeOfAPeerThatLeftAreMadeElsewhere() {
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, bits(1), 0);
    announce(peer3, bits(1), 0);
    assertThat(requestsTo(peer2)).containsExactly(bits(1));

    network.disconnect(us, peer2);

    assertThat(requestsTo(peer3)).containsExactly(bits(1));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
  void aPeerThatLeftARequestOfAnotherAggregateUnansweredIsAskedLast(final long seed) {
    setUp(seed);
    letPeer1LeaveARequestUnanswered();
    final TestAggregate other = otherAggregate();
    // Both announce the chunk while its header is checked, so that both can be asked at once
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer3, other, 0, true);
    announce(peer1, other, bits(1));
    announce(peer2, other, bits(1));

    check.complete(InternalValidationResult.ACCEPT);
    network.pump();
    network.advance(REQUEST_DELAY_MILLIS);

    assertThat(requestsTo(peer2, other)).containsExactly(bits(1));
    assertThat(requestsTo(peer1, other)).isEmpty();
  }

  @Test
  void aPeerThatLeftARequestUnansweredIsStillAskedForTheChunksOnlyItHas() {
    letPeer1LeaveARequestUnanswered();
    final TestAggregate other = otherAggregate();
    sendPiece(peer3, other, 0, true);
    announce(peer1, other, bits(1));

    network.advance(REQUEST_DELAY_MILLIS);

    assertThat(requestsTo(peer1, other)).containsExactly(bits(1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aChunkWeLackedPaysBackOneUnansweredRequestOfItsSender() {
    letPeer1LeaveARequestUnanswered();

    sendPiece(peer1, aggregate, 1, false);

    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();

    // Not below zero
    sendPiece(peer1, aggregate, 2, false);

    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(0, 1, 2));
  }

  @Test
  void theUnansweredRequestsOfAPeerAreForgottenOnceItLeavesTheTopic() {
    letPeer1LeaveARequestUnanswered();

    network.disconnect(us, peer1);
    network.connect(us, peer1);

    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
  }

  @Test
  void aRequestForgottenAsItsPeerWasBannedIsNotUnanswered() {
    sendPiece(peer3, aggregate, 0, true);
    announce(peer1, bits(1, 2), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).hasSize(1);

    // Its have shrinks
    announce(peer1, bits(1), 0);
    assertThat(node.penalties).containsExactly(penalty(peer1, AggregatePenalty.LOST_CHUNK));
    announce(peer2, bits(1, 2), 0);
    network.advance(REQUEST_DELAY_MILLIS + 2 * REQUEST_TIMEOUT_MILLIS);

    assertThat(requestsTo(peer2)).isNotEmpty();
    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
  }

  @Test
  void aRequestThatCouldNotBeSentIsNotUnanswered() {
    sendPiece(peer3, aggregate, 0, true);
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).request().isPresent()
                && refusedOne.compareAndSet(false, true));
    announce(peer1, bits(1), 0);

    network.advance(REQUEST_DELAY_MILLIS + REQUEST_RETRY_DELAY_MILLIS + 10);

    assertThat(refusedOne).isTrue();
    assertThat(requestsTo(peer1)).containsExactly(bits(1));
    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
  }

  @Test
  void aChunkAnsweredWithoutTheHeaderIsNotAnUnansweredRequest() {
    final int index = requestAChunkOfPeer1();
    announce(peer2, bits(index), 0);
    sendPiece(peer1, aggregate, index, false);
    assertThat(requestsTo(peer2)).containsExactly(bits(index));

    network.advance(REQUEST_TIMEOUT_MILLIS + 10);
    sendPiece(peer2, aggregate, index, true);

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(index));
    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
  }

  @Test
  void aChunkAnsweredWithoutTheHeaderThatWaitedForARejectedHeaderIsNotAnUnansweredRequest() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    // Each the only one to announce its chunk, so that it is asked for it again
    announce(peer1, bits(1), 0);
    announce(peer2, bits(2), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).containsExactly(bits(1));
    assertThat(requestsTo(peer2)).containsExactly(bits(2));
    sendPiece(peer3, aggregate, 0, true);
    sendPiece(peer1, aggregate, 1, false);
    sendPiece(peer2, aggregate, 2, false);
    check.complete(InternalValidationResult.reject("Invalid signature"));
    network.pump();
    final long rejectedAt = now();

    network.advanceTo(rejectedAt + REQUEST_TIMEOUT_MILLIS + 5);

    // Asked again once their holds are over, and charged nothing for what they answered
    assertThat(requestsTo(peer1)).containsExactly(bits(1), bits(1));
    assertThat(requestsTo(peer2)).containsExactly(bits(2), bits(2));
    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
    assertThat(node.tracker.getUnansweredRequests(peer2)).isZero();
  }

  /**
   * The chunk the peer asked sent us waited for a header check that took longer than the request
   * timeout, behind the copy of another peer, which is kept first.
   */
  @Test
  void aPeerThatSentTheChunkRequestedOfItIsNotChargedForTheCopyOfAnotherPeer() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    final int index = requestAChunkOfPeer1();
    announce(peer2, allChunks(), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    final int other = Long.numberOfTrailingZeros(requestsTo(peer2).getFirst());
    sendPiece(peer2, aggregate, other, true);
    sendPiece(peer3, aggregate, index, true);
    sendPiece(peer1, aggregate, index, true);

    network.advance(REQUEST_TIMEOUT_MILLIS + 10);
    check.complete(InternalValidationResult.ACCEPT);
    network.pump();

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(bits(index, other));
    assertThat(node.tracker.getUnansweredRequests(peer1)).isZero();
    assertThat(node.penalties).isEmpty();
  }

  /**
   * Has peer1 let the request of chunk 1 of the aggregate time out, the only peer to announce it,
   * so that the chunk is requested of it again.
   */
  private void letPeer1LeaveARequestUnanswered() {
    sendPiece(peer3, aggregate, 0, true);
    announce(peer1, bits(1), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    assertThat(requestsTo(peer1)).containsExactly(bits(1));

    network.advance(REQUEST_TIMEOUT_MILLIS + 10);

    assertThat(requestsTo(peer1)).containsExactly(bits(1), bits(1));
    assertThat(node.tracker.getUnansweredRequests(peer1)).isEqualTo(1);
  }

  private TestAggregate otherAggregate() {
    return network.util.aggregate(SLOT, AGGREGATOR.plus(1), PROOF_SIZE, 2);
  }

  @Test
  void requestsAreServedRightAwayOnceAndWithTheHeader() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final NodeId peer4 = addPeer(4);
    assertThat(chunksTo(peer4)).isEmpty();

    announce(peer4, 0, bits(3));
    announce(peer4, 0, bits(3));

    assertThat(chunksTo(peer4)).containsExactly(chunk(3, true));
    assertThat(node.penalties).isEmpty();
  }

  // ---- Superseded aggregates -------------------------------------------------------------------

  @Test
  void anAggregateIsNoLongerRequestedOnceAValidOneWithAllOfItsAttestersIsImported() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 0, 1);
    final TestAggregate other =
        network.util.aggregate(AGGREGATOR.plus(2), PROOF_SIZE, 3, data, 0, 3);
    for (final TestAggregate target : List.of(subset, other)) {
      sendPiece(peer1, target, 0, true);
      announce(peer2, target, allChunks());
    }
    network.advance(100);
    assertThat(requestsTo(peer2, subset)).hasSize(1);
    assertThat(requestsTo(peer2, other)).hasSize(1);

    sendAllPieces(peer3, superset);
    assertThat(node.chain.getImported()).hasSize(1);
    // Another peer can be asked for what the first one did not send in time
    announce(peer3, subset, allChunks());
    announce(peer3, other, allChunks());
    network.advance(1_000);

    // The gossip validation would ignore it
    assertThat(requestsTo(peer2, subset)).hasSize(1);
    assertThat(requestsTo(peer3, subset)).isEmpty();
    // It has an attester the valid one lacks
    assertThat(requestsTo(peer3, other)).isNotEmpty();
  }

  @Test
  void anAggregateWhoseHeaderArrivesOnceAValidOneWithAllOfItsAttestersIsKnownRequestsNothing() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 1, 2);
    sendAllPieces(peer1, superset);

    sendPiece(peer1, subset, 0, true);
    announce(peer2, subset, allChunks());
    network.advance(1_000);

    assertThat(node.tracker.holdsHeader(subset.id())).isTrue();
    assertThat(requestsTo(peer2, subset)).isEmpty();
  }

  @Test
  void aSupersededAggregateStillServesTheChunksItHoldsAndTakesTheChunksThatArrive() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset = network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 1);
    sendAllPieces(peer1, superset);
    sendPiece(peer1, subset, 0, true);
    final NodeId peer4 = addPeer(4);

    network.send(
        peer4, us, subset.id(), Optional.of(network.util.metadata(0, bits(0))), Optional.empty());
    sendPiece(peer2, subset, 1, false);

    // It is served the chunk it asked for, once. Chunk 1 may be pushed to it
    assertThat(
            network.framesTo(peer4).stream()
                .filter(decoded -> decoded.id().equals(subset.id()))
                .flatMap(decoded -> decoded.chunkIndex().stream().boxed()))
        .containsOnlyOnce(0);
    assertThat(node.tracker.getHeldChunks(subset.id())).isEqualTo(bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPublishedAggregateSupersedesTheAggregatesOfItsSlotItHasAllTheAttestersOf() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate ours = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 0, 2);
    final TestAggregate other = network.util.aggregate(AGGREGATOR.plus(2), PROOF_SIZE, 3, data, 3);
    for (final TestAggregate target : List.of(subset, other)) {
      sendPiece(peer1, target, 0, true);
      announce(peer2, target, allChunks());
    }

    // With no request delay, a chunk of each was requested as soon as it was announced
    final List<Long> subsetRequests = requestsTo(peer2, subset);
    final List<Long> otherRequests = requestsTo(peer2, other);

    // Its validation made it known before it is published
    node.chain.addValidAggregate(ours.signedHeader().getMessage().getAggregate());
    node.tracker.publish(ours.signedHeader(), ours.proof());
    // Past the request timeout: a chunk still wanted is requested again
    network.advance(1_000);

    assertThat(requestsTo(peer2, subset)).isEqualTo(subsetRequests);
    assertThat(requestsTo(peer2, other)).hasSizeGreaterThan(otherRequests.size());
  }

  // ---- Completion -------------------------------------------------------------------------------

  @Test
  void aCompleteAggregateIsHandedOverWithItsProof() {
    sendAllPieces(peer1, aggregate);

    assertThat(node.chain.getImported())
        .containsExactly(
            new FakeAggregateTrackerChain.Imported(aggregate.signedHeader(), aggregate.proof()));
  }

  @Test
  void anInvalidAggregateIsNoLongerDisseminatedAndNobodyIsPenalised() {
    node.chain.setImportResult(InternalValidationResult.reject("Invalid proof"));
    sendAllPieces(peer1, aggregate);
    final NodeId peer4 = addPeer(4);

    announce(peer4, 0, bits(5));

    assertThat(network.framesTo(peer4)).isEmpty();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void anAggregateWhoseChunksAreNotACanonicalSplitIsInvalidAndNobodyIsPenalised() {
    final TestAggregate nonCanonical = network.util.nonCanonicalAggregate(SLOT, AGGREGATOR);

    sendAllPieces(peer1, nonCanonical);
    final NodeId peer4 = addPeer(4);

    assertThat(node.tracker.getHeldChunks(nonCanonical.id())).isEqualTo(allChunks());
    assertThat(node.chain.getImported()).isEmpty();
    assertThat(network.framesTo(peer4)).isEmpty();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void anIgnoredAggregateIsStillServed() {
    node.chain.setImportResult(InternalValidationResult.IGNORE);
    sendAllPieces(peer1, aggregate);
    final NodeId peer4 = addPeer(4);

    announce(peer4, 0, bits(5));

    assertThat(chunksTo(peer4)).containsExactly(chunk(5, true));
  }

  // ---- Lifecycle --------------------------------------------------------------------------------

  @Test
  void anAggregateIsDroppedOnceItsTrackingWindowIsOver() {
    announce(peer1, bits(0), 0);
    // MAXIMUM_GOSSIP_CLOCK_DISPARITY after the end of slot SLOT + MIN_ATTESTATION_INCLUSION_DELAY
    final long windowEnd = (SLOT.longValue() + 3) * SLOT_MILLIS + 500;

    network.advanceTo(windowEnd - 1);

    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();

    network.advanceTo(windowEnd);

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void anAggregateOutsideItsTrackingWindowIsNotPublished() {
    final TestAggregate old = network.util.aggregate(SLOT.minus(3), AGGREGATOR, PROOF_SIZE, 2);

    node.tracker.publish(old.signedHeader(), old.proof());
    network.pump();

    assertThat(node.tracker.isTracking(old.id())).isFalse();
    assertThat(network.framesTo(peer1)).isEmpty();
  }

  @Test
  void nothingArrivesWhileUnsubscribed() {
    node.tracker.unsubscribe().finishStackTrace();
    network.pump();

    announce(peer1, bits(0), 0);

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void theAggregatesTrackedAreKeptWhileUnsubscribed() {
    sendAllPieces(peer1, aggregate);
    node.tracker.unsubscribe().finishStackTrace();
    network.advance(1_000);

    node.tracker.subscribe().finishStackTrace();
    network.pump();

    assertThat(node.tracker.getHeldChunks(aggregate.id())).isEqualTo(allChunks());
    assertThat(node.chain.getImported()).hasSize(1);
    // The peers are back, and are told what we hold
    assertThat(announcementsTo(peer2)).endsWith(allChunks());
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void whatAPeerHoldsOfAnAggregateIsKeptAcrossAnUnsubscriptionAndACleanUp() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);

    node.tracker.unsubscribe().finishStackTrace();
    // Into the next slot, past a clean up, with the aggregate still in its window
    network.advance(SLOT_MILLIS);
    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();
    node.tracker.subscribe().finishStackTrace();
    network.pump();

    // Nothing peer1 was sent is pushed to it again
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);
  }

  @Test
  void aPeerThatLeftCarryingNothingOfAnAggregateIsForgottenAtCleanUp() {
    network.disconnect(us, peer3);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    // Past the push phase, peer3 is only told we hold the aggregate
    network.advance(1_000);
    network.connect(us, peer3);
    network.pump();
    assertThat(framesTo(peer3)).isNotEmpty();
    assertThat(chunksTo(peer3)).isEmpty();

    network.disconnect(us, peer3);
    network.disconnect(us, peer1);
    // Into the next slot, past a clean up, with the aggregate still in its window
    network.advance(SLOT_MILLIS);
    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();

    assertThat(node.tracker.hasPeerEntry(aggregate.id(), peer3)).isFalse();
    // What peer1 holds is kept, should it come back
    assertThat(node.tracker.hasPeerEntry(aggregate.id(), peer1)).isTrue();
  }

  @Test
  void whatAPeerHoldsOfAnAggregateIsKeptWhenItComesBackAfterACleanUp() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    network.disconnect(us, peer1);
    network.advance(SLOT_MILLIS);
    network.connect(us, peer1);
    network.pump();

    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);
  }

  @Test
  void aRefusedWakeDoesNotStopTheTimers() {
    // The wake for the request this announcement starts is refused
    network.nextDelayedAction = TrackerTestNetwork.DelayedAction.REFUSE;
    announce(peer1, bits(0), 0);
    assertThat(node.tracker.isTracking(aggregate.id())).isTrue();

    // Past the end of the aggregate's tracking window
    network.advance(4 * SLOT_MILLIS);

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void aLostWakeDoesNotStopTheTimers() {
    network.nextDelayedAction = TrackerTestNetwork.DelayedAction.DROP;
    announce(peer1, bits(0), 0);

    network.advance(4 * SLOT_MILLIS);
    // Anything that happens after the lost wake was due gets the timers going again
    announce(peer2, bits(0), 0);
    network.pump();

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void aLateWakeIsReplacedOnceAndNotOnEveryEvent() {
    announce(peer1, bits(0), 0);
    // A backlog on the runner holds every wake, past the end of the slot's tracking window
    network.holdDelayedActions = true;
    network.advance(3 * SLOT_MILLIS);
    final int asked = network.delaysAskedFor.size();

    announce(peer2, bits(1), 0);
    announce(peer3, bits(2), 0);
    network.advance(500);
    announce(peer2, bits(1, 3), 0);

    // One replacement for the late wake, not one per event
    assertThat(network.delaysAskedFor.size() - asked).isEqualTo(1);
    network.releaseHeldActions();
    network.pump();
    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
  }

  @Test
  void theWakeAfterARefusedOneIsNotScheduledAtOnce() {
    announce(peer1, bits(0), 0);
    network.holdDelayedActions = true;
    network.advance(3 * SLOT_MILLIS);
    network.holdDelayedActions = false;
    final int asked = network.delaysAskedFor.size();

    // The replacement of the late wake is refused
    network.nextDelayedAction = TrackerTestNetwork.DelayedAction.REFUSE;
    announce(peer2, bits(1), 0);

    // The refused wake, then the one after it
    assertThat(network.delaysAskedFor.subList(asked, network.delaysAskedFor.size()))
        .hasSizeGreaterThanOrEqualTo(2)
        .element(1)
        .satisfies(
            delay ->
                assertThat(delay.toMillis())
                    .isGreaterThanOrEqualTo(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS));
  }

  @Test
  void theStateOfTheNextSlotIsPreparedFromTheClockOneAtATime() {
    final SafeFuture<Void> making = new SafeFuture<>();
    node.chain.setStatePreparation(__ -> making);

    // Slots go by and frames arrive while the state is being made
    network.advance(SLOT_MILLIS);
    announce(peer1, bits(0), 0);
    network.advance(2 * SLOT_MILLIS);
    announce(peer2, bits(1), 0);
    assertThat(node.chain.getStatesPrepared()).hasSize(1);

    making.complete(null);
    network.advance(SLOT_MILLIS);

    assertThat(node.chain.getStatesPrepared()).hasSize(2);
    final UInt64 nextSlot =
        network
            .spec
            .getCurrentSlotFromTimeMillis(network.time.getTimeInMillis(), UInt64.ZERO)
            .increment();
    assertThat(node.chain.getStatesPrepared().getLast())
        .isEqualTo(network.spec.computeEpochAtSlot(nextSlot));
  }

  // ---- Frames that fail or are lost ------------------------------------------------------------

  @Test
  void onlyTheFirstChunkHandedToAPeerCarriesTheHeader() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS);
    assertThat(chunksTo(peer1)).filteredOn(SentChunk::withHeader).hasSize(1);
    assertThat(chunksTo(peer1).getFirst().withHeader()).isTrue();
  }

  @Test
  void theChunksSentAfterARefusedFrameWithTheHeaderAreServedAgainWithIt() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    // The frame with the header is refused; the frames queued after it, without it, are not
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).withHeader()
                && refusedOne.compareAndSet(false, true));
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertThat(refusedOne).isTrue();
    final int sentBefore = chunksTo(peer1).size();
    assertThat(chunksTo(peer1)).noneMatch(SentChunk::withHeader);

    // The peer dropped those chunks, as it holds no header, and asks for them
    announce(peer1, 0, allChunks());

    final List<SentChunk> served = chunksTo(peer1).subList(sentBefore, chunksTo(peer1).size());
    assertThat(served).hasSize(TOTAL_PROOF_CHUNKS);
    assertThat(served.getFirst().withHeader()).isTrue();
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aChunkWhosePushFailedIsPushedAgain() {
    // Each chunk is pushed to PUSH_PEERS of the three peers; the first push of each to peer1 fails
    final Set<Integer> refused = new HashSet<>();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).chunkIndex().isPresent()
                && refused.add(network.util.decode(frame).chunkIndex().getAsInt()));

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.advance(500);

    assertThat(refused).isNotEmpty();
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final int index = i;
      assertThat(
              Stream.of(peer1, peer2, peer3)
                  .filter(peer -> chunksTo(peer).stream().anyMatch(sent -> sent.index() == index))
                  .count())
          .describedAs("Peers chunk %s was pushed to", index)
          .isEqualTo(AggregateTracker.PUSH_PEERS);
    }
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatShowedItHoldsTheHeaderIsNotSentItAgainWhenTheFrameWithItIsRefused() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    network.hub.stall(peer1);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    // It got the header from another peer, and tells us it has a chunk
    announce(peer1, bits(63), 0);
    network.hub.failQueued(
        frame -> frame.to().equals(peer1) && network.util.decode(frame).withHeader());
    network.hub.release(peer1);
    network.pump();
    final List<SentChunk> written = chunksTo(peer1);
    assertThat(written).hasSize(TOTAL_PROOF_CHUNKS - 1).noneMatch(SentChunk::withHeader);

    // It asks for one of the chunks written to it: it was not dropped, as the peer holds the header
    announce(peer1, bits(63), bits(written.getFirst().index()));

    assertThat(chunksTo(peer1)).isEqualTo(written);
  }

  @Test
  void theChunksAfterARefusedFrameWithTheHeaderAreServedAgainThoughAnotherHeaderFrameFollowed() {
    // Each chunk is pushed to two of the three peers
    network.hub.stall(peer1);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final Set<Integer> pushed = new HashSet<>();
    network.hub.getSent().stream()
        .filter(frame -> frame.to().equals(peer1))
        .forEach(frame -> network.util.decode(frame).chunkIndex().ifPresent(pushed::add));
    final int notPushed =
        IntStream.range(0, TOTAL_PROOF_CHUNKS)
            .filter(index -> !pushed.contains(index))
            .findFirst()
            .orElseThrow();
    // It lost the header, and asks for a chunk it was not pushed: served with the header again
    announce(peer1, 0, bits(notPushed));
    // Neither frame with the header gets to it
    network.hub.failQueued(
        frame -> frame.to().equals(peer1) && network.util.decode(frame).withHeader());
    network.hub.release(peer1);
    network.pump();
    final List<SentChunk> written = chunksTo(peer1);
    assertThat(written).hasSize(pushed.size() - 1).noneMatch(SentChunk::withHeader);

    // It dropped the chunks written to it, for want of the header, and asks for one again
    announce(peer1, 0, bits(written.getFirst().index()));

    assertThat(chunksTo(peer1))
        .hasSize(written.size() + 1)
        .last()
        .isEqualTo(chunk(written.getFirst().index(), true));
  }

  @Test
  void theChunksBetweenARefusedFrameWithTheHeaderAndAWrittenOneAreServedAgain() {
    final List<Integer> notPushed = twoHeaderFramesInFlightToPeer1();
    // The first frame with the header is refused, the second one is written
    network.hub.failQueued(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).withHeader()
                && network.util.decode(frame).chunkIndex().getAsInt() != notPushed.getFirst());
    network.hub.release(peer1);
    network.pump();
    final List<SentChunk> written = chunksTo(peer1);
    assertThat(written.getLast()).isEqualTo(chunk(notPushed.getFirst(), true));

    // It dropped the chunks written before the header reached it, and asks for one again
    announce(peer1, bits(notPushed.getFirst()), bits(written.getFirst().index()));

    assertThat(chunksTo(peer1))
        .hasSize(written.size() + 1)
        .last()
        .isEqualTo(chunk(written.getFirst().index(), false));
  }

  @Test
  void theChunksAWrittenFrameBroughtTheHeaderForAreNotServedAgainWhenALaterOneIsRefused() {
    final List<Integer> notPushed = twoHeaderFramesInFlightToPeer1();
    // The second frame with the header is refused, the first one is written
    network.hub.failQueued(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).chunkIndex().getAsInt() == notPushed.getFirst());
    network.hub.release(peer1);
    network.pump();
    final List<SentChunk> written = chunksTo(peer1);
    assertThat(written.getFirst().withHeader()).isTrue();

    // A request that crossed the chunks in flight: they reached it with the header, and are not
    // sent twice
    announce(peer1, 0, bits(written.get(1).index()));

    assertThat(chunksTo(peer1)).hasSize(written.size());
  }

  /**
   * Publishes with every frame to peer1 held, the first chunk to it with the header. Then peer1,
   * having lost the header, asks for a chunk it was not pushed, served with the header again: two
   * frames with the header in flight. Returns two chunks not pushed to it, the first one asked for.
   */
  private List<Integer> twoHeaderFramesInFlightToPeer1() {
    network.hub.stall(peer1);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final Set<Integer> pushed = new HashSet<>();
    network.hub.getSent().stream()
        .filter(frame -> frame.to().equals(peer1))
        .forEach(frame -> network.util.decode(frame).chunkIndex().ifPresent(pushed::add));
    final List<Integer> notPushed =
        IntStream.range(0, TOTAL_PROOF_CHUNKS)
            .filter(index -> !pushed.contains(index))
            .limit(2)
            .boxed()
            .toList();
    assertThat(notPushed).hasSize(2);
    announce(peer1, 0, bits(notPushed.getFirst()));
    return notPushed;
  }

  @Test
  void aChunkIsNotPushedAgainToAPeerThatRefusedIt() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    // peer1 is still taken to be subscribed, but every frame to it fails
    final List<Integer> attempts = new ArrayList<>();
    network.hub.refuseFrames(
        frame -> {
          network.util.decode(frame).chunkIndex().ifPresent(attempts::add);
          return frame.to().equals(peer1);
        });

    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.advance(2_000);

    assertThat(attempts).doesNotHaveDuplicates().hasSize(TOTAL_PROOF_CHUNKS);
    // Nothing was written to a peer
    assertThat(node.listener.chunksSent).isZero();
  }

  @Test
  void aPeerThatAnnouncesAnEmptyHaveIsSentTheHeaderAgain() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final NodeId peer4 = addPeer(4);
    announce(peer4, 0, bits(3));
    assertThat(chunksTo(peer4)).containsExactly(chunk(3, true));

    // It holds no chunk, so it dropped what we sent: it holds no header either
    announce(peer4, 0, bits(4));

    assertThat(chunksTo(peer4)).containsExactly(chunk(3, true), chunk(4, true));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aRefusedAnnouncementIsMadeAgain() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final NodeId peer4 = network.addPuppet(4);
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer4)
                && frame.pieces().isEmpty()
                && refusedOne.compareAndSet(false, true));

    network.connect(us, peer4);
    network.advance(200);

    assertThat(refusedOne).isTrue();
    assertThat(announcementsTo(peer4)).containsExactly(allChunks());
  }

  @Test
  void aPeerThatMayHaveDroppedTheChunksWeSentItIsToldWhatWeHoldAfterItsAnnouncement() {
    final int refused = publishToPeer1WithTheHeaderFrameRefused();

    // It got the chunk we did not send it from another peer. Those we sent it reached it before
    // any header: it holds none of them, and needs to know that we have them to request them
    announce(peer1, bits(refused), 0);

    // By the next round of announcements, not in answer to its own
    assertThat(announcementsTo(peer1)).isEmpty();
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);

    assertThat(announcementsTo(peer1)).containsExactly(allChunks());
  }

  @Test
  void aPeerThatMayHaveDroppedTheChunksWeSentItIsToldWhatWeHoldOnceTheAnnouncementIsMadeAgain() {
    final int refused = publishToPeer1WithTheHeaderFrameRefused();

    // It sends us the chunk we did not send it, and tells us nothing
    sendPiece(peer1, aggregate, refused, false);
    assertThat(announcementsTo(peer1)).isEmpty();
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);

    assertThat(announcementsTo(peer1)).containsExactly(allChunks());
    assertThat(node.penalties).isEmpty();
  }

  /**
   * We publish with peer1 as our only peer, and the frame with the header, which tells it what we
   * hold, is refused: the chunks after it are written without a header. Returns the chunk of the
   * refused frame.
   */
  private int publishToPeer1WithTheHeaderFrameRefused() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    final List<Integer> refused = new ArrayList<>();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).withHeader()
                && refused.isEmpty()
                && refused.add(network.util.decode(frame).chunkIndex().getAsInt()));
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    assertThat(refused).hasSize(1);
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS - 1).noneMatch(SentChunk::withHeader);
    assertThat(announcementsTo(peer1)).isEmpty();
    return refused.getFirst();
  }

  @Test
  void aPeerWhoseChunksInFlightLostTheirHeaderIsStillToldWhatWeHold() {
    network.disconnect(us, peer2);
    network.disconnect(us, peer3);
    network.hub.stall(peer1);
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();
    final int refused =
        network.hub.getSent().stream()
            .map(network.util::decode)
            .filter(Decoded::withHeader)
            .findFirst()
            .orElseThrow()
            .chunkIndex()
            .getAsInt();
    // The frame with the header, which tells peer1 what we hold, is refused with the other chunks
    // in flight behind it. The announcement is made again, and queued behind them
    network.hub.failQueued(
        frame -> frame.to().equals(peer1) && network.util.decode(frame).withHeader());
    network.pump();
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);
    // It asks for the chunk of the refused frame: every chunk was handed over for it now
    announce(peer1, 0, bits(refused));
    // That announcement is refused too, and made again
    network.hub.failQueued(frame -> frame.to().equals(peer1) && frame.pieces().isEmpty());
    network.pump();
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);

    network.hub.release(peer1);
    network.pump();

    // It dropped the chunks written before a header reached it, and needs to know that we have
    // them to request them
    assertThat(chunksTo(peer1)).hasSize(TOTAL_PROOF_CHUNKS).last().isEqualTo(chunk(refused, true));
    assertThat(announcementsTo(peer1)).containsExactly(allChunks());
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatRefusedTheLastChunkItLackedIsToldWhatItWasNotToldMeanwhile() {
    network.disconnect(us, peer2);
    sendPiece(peer1, aggregate, 0, true);
    // Past the push phase peer2 is not pushed the chunk, only told that we hold it
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    network.connect(us, peer2);
    network.pump();
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(chunksTo(peer2)).isEmpty();

    // The chunk it asks for stays in flight, and it sends us chunk 1: it holds every chunk now
    network.hub.stall(peer2);
    announce(peer2, allChunks() & ~bits(0, 1), bits(0));
    sendPiece(peer2, aggregate, 1, false);
    // Past ANNOUNCE_INTERVAL after peer3 was told, so that only the retry delay holds back what
    // peer2 is told next
    network.advance(2 * ANNOUNCE_INTERVAL_MILLIS);
    assertThat(announcementsTo(peer3)).contains(bits(0, 1));

    network.hub.failQueued(
        frame -> frame.to().equals(peer2) && network.util.decode(frame).chunkIndex().isPresent());
    network.hub.release(peer2);
    network.pump();
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);

    assertThat(chunksTo(peer2)).isEmpty();
    assertThat(announcementsTo(peer2)).containsExactly(bits(0), bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aRefusedChunkToAPeerThatKnowsWhatWeHoldDoesNotHoldBackTheNextAnnouncement() {
    network.disconnect(us, peer2);
    sendPiece(peer1, aggregate, 0, true);
    // Past the push phase peer2 is not pushed the chunk, only told that we hold it
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    network.connect(us, peer2);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    // The chunk it asks for, the last one it lacks, is refused
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).chunkIndex().isPresent()
                && refusedOne.compareAndSet(false, true));
    announce(peer2, allChunks() & ~bits(0), bits(0));
    assertThat(refusedOne).isTrue();

    sendPiece(peer1, aggregate, 1, false);

    // peer2 knew what we held, so there is no announcement to make again and to wait for
    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, 1));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aRefusedChunkToAPeerThatDidNotHoldEveryChunkDoesNotHoldBackThePendingAnnouncement() {
    network.disconnect(us, peer2);
    sendPiece(peer1, aggregate, 0, true);
    // Past the push phase peer2 is not pushed the chunk, only told that we hold it
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    network.connect(us, peer2);
    network.advance(ANNOUNCE_INTERVAL_MILLIS);
    sendPiece(peer1, aggregate, 1, false);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0), bits(0, 1));
    // The chunk peer2 asks for stays in flight, and is refused once we hold chunk 2, which is
    // announced after ANNOUNCE_INTERVAL
    network.hub.stall(peer2);
    announce(peer2, bits(5), bits(0));
    sendPiece(peer1, aggregate, 2, false);
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.failQueued(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).chunkIndex().isPresent()
                && refusedOne.compareAndSet(false, true));
    network.pump();
    assertThat(refusedOne).isTrue();

    network.advance(ANNOUNCE_INTERVAL_MILLIS);

    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, 1), bits(0, 1, 2));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void refusedRequestsToAPeerThatHoldsEveryChunkDoNotHoldBackTheNextAnnouncement() {
    sendPiece(peer1, aggregate, 0, true);
    // Past the push phase a chunk reaches peer3 only as an announcement
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    assertThat(announcementsTo(peer3)).containsExactly(bits(0));
    // Every request made of peer2, the only peer that announced chunks, is refused
    final AtomicInteger refused = new AtomicInteger();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).request().isPresent()
                && refused.incrementAndGet() > 0);
    announce(peer2, allChunks(), 0);
    assertThat(refused).hasValue(1);
    // The request is made again, and refused again, half of REQUEST_RETRY_DELAY ago
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS + ANNOUNCE_INTERVAL_MILLIS);
    assertThat(refused).hasValue(2);

    sendPiece(peer1, aggregate, 1, false);

    // peer2 is not to be told what we hold, so there is no announcement to make again and to wait
    // for
    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, 1));
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void refusedRequestsToAPeerThatKnewWhatWeHoldDoNotHoldBackTheNextAnnouncement() {
    sendPiece(peer1, aggregate, 0, true);
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(announcementsTo(peer3)).containsExactly(bits(0));
    // Every request made of peer2 is refused, each telling it what it was told already
    final AtomicInteger refused = new AtomicInteger();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).request().isPresent()
                && refused.incrementAndGet() > 0);
    announce(peer2, bits(1), 0);
    assertThat(refused).hasValue(1);
    // The request is made again, and refused again, half of REQUEST_RETRY_DELAY ago
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS + ANNOUNCE_INTERVAL_MILLIS);
    assertThat(refused).hasValue(2);

    sendPiece(peer1, aggregate, 2, false);

    // peer2 knew what we held, so there is no announcement to make again and to wait for
    assertThat(announcementsTo(peer3)).containsExactly(bits(0), bits(0, 2));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatARefusedRequestToldNothingNewIsNotToldWhatItKnowsAgain() {
    sendPiece(peer1, aggregate, 0, true);
    network.advance(AggregateTracker.PUSH_PHASE_MILLIS);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    // Every request made of peer2 is refused, each telling it what it was told already
    final AtomicInteger refused = new AtomicInteger();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).request().isPresent()
                && refused.incrementAndGet() > 0);
    announce(peer2, bits(1), 0);
    assertThat(refused).hasValue(1);

    // Its announcement is answered with ours only if it does not know what we hold
    announce(peer2, bits(1), 0);

    assertThat(refused).hasValue(2);
    assertThat(announcementsTo(peer2)).containsExactly(bits(0));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aRefusedRequestWhileWeHoldNothingDoesNotHoldBackTheFirstAnnouncement() {
    final List<Long> refused = new ArrayList<>();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).request().isPresent()
                && refused.add(network.util.decode(frame).have().orElseThrow()));
    announce(peer1, bits(0), 0);
    network.advance(AggregateTracker.REQUEST_DELAY_MILLIS);
    // The request tells peer1 that we hold nothing, which is nothing to announce
    assertThat(refused).containsExactly(0L);

    sendPiece(peer2, aggregate, 0, true);

    assertThat(announcementsTo(peer1)).containsExactly(bits(0));
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void aPeerThatARefusedRequestDidNotTellWhatWeHoldIsToldOnceItNoLongerHoldsEveryChunk() {
    network.disconnect(us, peer2);
    IntStream.range(0, 62).forEach(i -> sendPiece(peer1, aggregate, i, i == 0));
    final long held = allChunks() & ~bits(62, 63);
    // Past the push phase peer2 is not pushed the chunks, only told that we hold them
    network.advance(PAST_PUSH_PHASE_AND_ROUND);
    network.connect(us, peer2);
    assertThat(announcementsTo(peer2)).containsExactly(held);
    assertThat(chunksTo(peer2)).isEmpty();

    // What we send peer2 stays in flight: chunk 0, which it asks for, and our request for chunk 62
    network.hub.stall(peer2);
    announce(peer2, allChunks() & ~bits(0, 63), bits(0));
    // It sends us chunk 62 and tells us it has chunk 63: with chunk 0 in flight, it holds every
    // chunk, and is not told that we hold chunk 62. Our request for chunk 63 tells it
    send(
        peer2,
        Optional.of(network.util.metadata(allChunks() & ~bits(0), 0)),
        Optional.of(network.util.piece(aggregate, 62, false)));
    final long have = allChunks() & ~bits(63);
    assertThat(sentTo(peer2))
        .filteredOn(decoded -> decoded.request().isPresent())
        .extracting(Decoded::have, Decoded::request)
        .containsExactly(
            tuple(Optional.of(held), Optional.of(bits(62))),
            tuple(Optional.of(have), Optional.of(bits(63))));
    // Once that request timed out, chunk 63 is requested of peer3
    announce(peer3, bits(63), 0);
    network.advance(
        AggregateTracker.REQUEST_TIMEOUT_MILLIS + AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);
    assertThat(requestsTo(peer3)).containsExactly(bits(63));

    // The request for chunk 63 is refused while peer2 still holds every chunk, so there is
    // nothing to announce to it yet
    final AtomicInteger refusedRequests = new AtomicInteger();
    network.hub.failQueued(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).request().equals(Optional.of(bits(63)))
                && refusedRequests.incrementAndGet() > 0);
    network.pump();
    assertThat(refusedRequests).hasValue(1);
    // Only then chunk 0 is refused: peer2 no longer holds every chunk, and was not told that we
    // hold chunk 62
    final AtomicInteger refusedChunks = new AtomicInteger();
    network.hub.failQueued(
        frame ->
            frame.to().equals(peer2)
                && network.util.decode(frame).chunkIndex().isPresent()
                && refusedChunks.incrementAndGet() > 0);
    assertThat(refusedChunks).hasValue(1);
    network.hub.release(peer2);
    network.pump();
    network.advance(AggregateTracker.REQUEST_RETRY_DELAY_MILLIS);

    assertThat(chunksTo(peer2)).isEmpty();
    assertThat(announcementsTo(peer2)).containsExactly(held, have);
    assertThat(node.penalties).isEmpty();
  }

  @Test
  void anUnsubscribedTrackerListensForPeersOnlyOnceSubscribedAgain() {
    assertThat(network.hub.endpoint(us).getListenerCount()).isEqualTo(1);

    node.tracker.unsubscribe().finishStackTrace();
    network.pump();
    assertThat(network.hub.endpoint(us).getListenerCount()).isZero();

    node.tracker.subscribe().finishStackTrace();
    network.pump();
    assertThat(network.hub.endpoint(us).getListenerCount()).isEqualTo(1);
  }

  @Test
  void aHeaderCheckThatEndsWhileUnsubscribedIsKept() {
    final SafeFuture<InternalValidationResult> check = new SafeFuture<>();
    node.chain.setHeaderCheck(__ -> check);
    sendPiece(peer1, aggregate, 0, true);

    node.tracker.unsubscribe().finishStackTrace();
    network.pump();
    final int framesSent = network.hub.getSent().size();
    check.complete(InternalValidationResult.ACCEPT);
    network.advance(1_000);

    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
    // It has no peers to push the chunk to while unsubscribed
    assertThat(network.hub.getSent()).hasSize(framesSent);
  }

  // ---- Reporting --------------------------------------------------------------------------------

  @Test
  void aReceivedAggregateIsReportedAsLighthouseLogsIt() {
    sendAllPieces(peer1, aggregate);

    assertThat(node.listener.events)
        .containsExactly(
            new Event("first_piece", aggregate.id(), peer1.toString()),
            new Event("received", aggregate.id(), peer1.toString()),
            new Event("verified", aggregate.id(), "valid"));
    assertThat(node.listener.chunksReceived).isEqualTo(TOTAL_PROOF_CHUNKS);
  }

  @Test
  void anInvalidAggregateIsReportedAsSuch() {
    node.chain.setImportResult(InternalValidationResult.reject("Invalid proof"));

    sendAllPieces(peer1, aggregate);

    assertThat(node.listener.events)
        .last()
        .isEqualTo(new Event("verified", aggregate.id(), "invalid"));
  }

  @Test
  void anAggregateKeptForWhenItsBlockIsImportedIsReportedAsDeferred() {
    node.chain.setImportResult(InternalValidationResult.SAVE_FOR_FUTURE);

    sendAllPieces(peer1, aggregate);

    assertThat(node.listener.events)
        .last()
        .isEqualTo(new Event("verified", aggregate.id(), "deferred"));
  }

  @Test
  void aPublishedAggregateIsReportedAndItsChunksCounted() {
    node.tracker.publish(aggregate.signedHeader(), aggregate.proof());
    network.pump();

    assertThat(node.listener.events).containsExactly(new Event("published", aggregate.id(), ""));
    // Each chunk to the PUSH_PEERS of our three peers
    assertThat(node.listener.chunksSent).isEqualTo(2 * TOTAL_PROOF_CHUNKS);
  }

  @Test
  void aFirstRequestOfAChunkIsNotCountedAsARetry() {
    sendPiece(peer3, aggregate, 0, true);
    announce(peer1, bits(1), 0);

    network.advance(REQUEST_DELAY_MILLIS);

    assertThat(requestsTo(peer1)).containsExactly(bits(1));
    assertThat(node.listener.chunkRequests).isEqualTo(1);
    assertThat(node.listener.chunkRequestRetries).isZero();
  }

  @Test
  void aChunkRequestedAgainAfterItsRequestTimedOutIsCountedAsARetry() {
    letPeer1LeaveARequestUnanswered();

    assertThat(node.listener.chunkRequests).isEqualTo(2);
    assertThat(node.listener.chunkRequestRetries).isEqualTo(1);
  }

  @Test
  void aChunkRequestedAgainAfterItsPeerLeftIsNotCountedAsARetry() {
    sendPiece(peer1, aggregate, 0, true);
    announce(peer2, bits(1), 0);
    announce(peer3, bits(1), 0);
    network.advance(REQUEST_DELAY_MILLIS);
    final NodeId first = requestsTo(peer2).isEmpty() ? peer3 : peer2;
    final NodeId second = first.equals(peer2) ? peer3 : peer2;

    network.disconnect(us, first);

    assertThat(requestsTo(second)).containsExactly(bits(1));
    assertThat(node.listener.chunkRequests).isEqualTo(2);
    assertThat(node.listener.chunkRequestRetries).isZero();
  }

  @Test
  void aChunkRequestedAgainAfterItsFrameCouldNotBeSentIsNotCountedAsARetry() {
    sendPiece(peer3, aggregate, 0, true);
    final AtomicBoolean refusedOne = new AtomicBoolean();
    network.hub.refuseFrames(
        frame ->
            frame.to().equals(peer1)
                && network.util.decode(frame).request().isPresent()
                && refusedOne.compareAndSet(false, true));
    announce(peer1, bits(1), 0);

    network.advance(REQUEST_DELAY_MILLIS + REQUEST_RETRY_DELAY_MILLIS + 10);

    assertThat(refusedOne).isTrue();
    assertThat(requestsTo(peer1)).containsExactly(bits(1));
    // The refused frame was handed to the network too
    assertThat(node.listener.chunkRequests).isEqualTo(2);
    assertThat(node.listener.refusedChunkRequests).isEqualTo(1);
    assertThat(node.listener.chunkRequestRetries).isZero();
  }

  @Test
  void aSupersededAggregateIsReportedOnce() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 0, 1);
    // It has an attester the first one lacks, so it is not superseded itself
    final TestAggregate wider =
        network.util.aggregate(AGGREGATOR.plus(2), PROOF_SIZE, 3, data, 0, 1, 2, 3);
    sendPiece(peer1, subset, 0, true);

    sendAllPieces(peer2, superset);
    // Another valid aggregate of the slot checks the aggregates of the slot again
    sendAllPieces(peer3, wider);

    assertThat(node.chain.getImported()).hasSize(2);
    assertThat(node.listener.superseded).containsExactly(subset.id());
    assertThat(node.listener.supersededAtHeader).isEmpty();
  }

  @Test
  void anAggregateFoundSupersededAsItsHeaderIsHeldIsReportedApart() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 1, 2);
    sendAllPieces(peer1, superset);

    sendPiece(peer1, subset, 0, true);

    assertThat(node.tracker.holdsHeader(subset.id())).isTrue();
    assertThat(node.listener.supersededAtHeader).containsExactly(subset.id());
    assertThat(node.listener.superseded).isEmpty();
  }

  @Test
  void anAggregateWhoseHeaderIsHeldAndThatLacksAChunkIsReportedIncompleteWhenItExpires() {
    sendPiece(peer1, aggregate, 0, true);

    expireSlot();

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
    assertThat(node.listener.incomplete).containsExactly(aggregate.id());
  }

  @Test
  void anAggregateWhoseHeaderWasNeverHeldIsNotReportedIncompleteWhenItExpires() {
    announce(peer1, allChunks(), 0);

    expireSlot();

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
    assertThat(node.listener.incomplete).isEmpty();
  }

  @Test
  void aCompleteAggregateIsNotReportedIncompleteWhenItExpires() {
    sendAllPieces(peer1, aggregate);

    expireSlot();

    assertThat(node.tracker.isTracking(aggregate.id())).isFalse();
    assertThat(node.listener.incomplete).isEmpty();
  }

  @Test
  void aSupersededAggregateIsNotReportedIncompleteWhenItExpires() {
    final AttestationData data = network.util.attestationData(SLOT);
    final TestAggregate superset = network.util.aggregate(AGGREGATOR, PROOF_SIZE, 1, data, 0, 1, 2);
    final TestAggregate subset =
        network.util.aggregate(AGGREGATOR.plus(1), PROOF_SIZE, 2, data, 0, 1);
    sendPiece(peer1, subset, 0, true);
    sendAllPieces(peer2, superset);
    assertThat(node.listener.superseded).containsExactly(subset.id());

    expireSlot();

    assertThat(node.tracker.isTracking(subset.id())).isFalse();
    assertThat(node.listener.incomplete).isEmpty();
  }

  /** Moves past the end of the tracking window of {@link TrackerTestNetwork#SLOT}. */
  private void expireSlot() {
    network.advanceTo((SLOT.longValue() + 3) * SLOT_MILLIS + 500);
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private static Penalty penalty(final NodeId peer, final AggregatePenalty penalty) {
    return new Penalty(peer, penalty);
  }

  private record SentChunk(int index, boolean withHeader) {}

  private static SentChunk chunk(final int index, final boolean withHeader) {
    return new SentChunk(index, withHeader);
  }

  private void send(
      final NodeId from, final Optional<Bytes> metadata, final Optional<Bytes> pieces) {
    network.send(from, us, aggregate.id(), metadata, pieces);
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
    IntStream.range(0, TOTAL_PROOF_CHUNKS).forEach(i -> sendPiece(from, target, i, i == 0));
  }

  private void announce(final NodeId from, final long have, final long request) {
    send(from, Optional.of(network.util.metadata(have, request)), Optional.empty());
  }

  private List<Decoded> framesTo(final NodeId peer) {
    return network.framesTo(peer).stream()
        .filter(decoded -> decoded.id().equals(aggregate.id()))
        .toList();
  }

  /** What was handed to the network for the peer, also the frames that did not reach it yet. */
  private List<Decoded> sentTo(final NodeId peer) {
    return network.hub.getSent().stream()
        .filter(frame -> frame.to().equals(peer))
        .map(network.util::decode)
        .filter(decoded -> decoded.id().equals(aggregate.id()))
        .toList();
  }

  private List<Decoded> chunksFramesTo(final NodeId peer) {
    return framesTo(peer).stream().filter(decoded -> decoded.chunkIndex().isPresent()).toList();
  }

  private List<SentChunk> chunksTo(final NodeId peer) {
    return chunksFramesTo(peer).stream()
        .map(decoded -> chunk(decoded.chunkIndex().getAsInt(), decoded.withHeader()))
        .toList();
  }

  private boolean wasSentChunk(final NodeId peer, final int index) {
    return chunksTo(peer).stream().anyMatch(sent -> sent.index() == index);
  }

  private void announce(final NodeId from, final TestAggregate target, final long have) {
    network.send(
        from, us, target.id(), Optional.of(network.util.metadata(have, 0)), Optional.empty());
  }

  private List<Long> requestsTo(final NodeId peer, final TestAggregate target) {
    return network.framesTo(peer).stream()
        .filter(decoded -> decoded.id().equals(target.id()))
        .flatMap(decoded -> decoded.request().stream())
        .toList();
  }

  private List<Long> requestsTo(final NodeId peer) {
    return framesTo(peer).stream().flatMap(decoded -> decoded.request().stream()).toList();
  }

  /**
   * The first chunk from {@code from} on that we did not request of {@code peer}. Once another peer
   * brings a chunk requested of it, the next request made of it carries what we hold, which would
   * tell it what an announcement would.
   */
  private int chunkNotRequestedOf(final NodeId peer, final int from) {
    final long requested = requestsTo(peer).stream().reduce(0L, (a, b) -> a | b);
    return IntStream.range(from, TOTAL_PROOF_CHUNKS)
        .filter(index -> (requested & bits(index)) == 0)
        .findFirst()
        .orElseThrow();
  }

  /** Our peers, peer1 to peer3 and as many more as it takes to have {@code count}. */
  private List<NodeId> addPeers(final int count) {
    final List<NodeId> receivers = new ArrayList<>(List.of(peer1, peer2, peer3));
    for (int id = 4; id <= count; id++) {
      receivers.add(addPeer(id));
    }
    return receivers;
  }

  /** The peers told, on its own or along with a chunk, that we have {@code have}. */
  private List<NodeId> toldOf(final List<NodeId> receivers, final long have) {
    return receivers.stream().filter(peer -> announcementsTo(peer).contains(have)).toList();
  }

  private List<NodeId> toldAllChunks(final List<NodeId> receivers) {
    return toldOf(receivers, allChunks());
  }

  private List<Long> announcementsTo(final NodeId peer) {
    return framesTo(peer).stream()
        .filter(decoded -> decoded.request().isEmpty())
        .flatMap(decoded -> decoded.have().stream())
        .toList();
  }
}
