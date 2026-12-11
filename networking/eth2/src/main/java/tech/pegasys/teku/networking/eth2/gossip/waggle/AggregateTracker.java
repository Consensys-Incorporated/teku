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

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.NEVER;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.fromSsz;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import com.google.common.annotations.VisibleForTesting;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.EventThread;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.DecodingException;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Context;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Held;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.PendingPiece;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Unknown;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.Verifying;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.networking.p2p.waggle.WaggleSubscriptionListener;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunkMetadata;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * Tracks the aggregates of one Waggle {@code beacon_aggregate_and_proof} topic, that is of one fork
 * digest, and exchanges their proof chunks with peers as "Fast leanVM Proof Broadcast" specifies:
 * the Aggregate state, Validation, Header and Dissemination sections of the note. Where the note
 * leaves room, it does what Lighthouse's {@code aggregate.rs} does, the other implementation and
 * the peer this one has to get along with.
 *
 * <p>Thread model: all state is confined to {@code eventThread}, which the tracker starts when it
 * is made and never stops. Waggle callbacks, timers and the futures of the network and of the chain
 * hand over to it at once, by queueing an event: an event is never handled in the middle of the
 * code that queued it. After every event the tracker requests what became requestable, announces
 * what is due, and sets one timer for the next thing that is due if nothing happens meanwhile.
 *
 * <p>The events wait in two queues of the tracker's own, and the event thread is only ever asked to
 * drain them, one task at a time, so its own queue never fills. What the tracker has to handle to
 * stay right is never refused, and goes first: the end of a send, the result of a check, a wake, a
 * peer that subscribes or unsubscribes, an aggregate to publish. There are as many of those as
 * frames the tracker sent, checks it started and timers it set, beside the aggregates of our
 * validators and the peers that come and go. The frames of peers come after, and are what is shed
 * while the event thread is behind: no more than {@link #MAX_QUEUED_FRAME_BYTES} of them wait, and
 * a frame that arrives beyond that is dropped unhandled and counted, see {@link #onFrame}.
 *
 * <p>The tracker can leave the topic and join it again any number of times, and what it knows of
 * the aggregates in the tracking window stays: peers keep counting what we told them we hold for as
 * long as an aggregate is tracked, and Lighthouse penalises a request for a chunk we announced.
 * While it is not subscribed, it has no peers.
 */
public class AggregateTracker {
  private static final Logger LOG = LogManager.getLogger();

  /** Peers each valid chunk is pushed to, if as many are not known to have it. */
  static final int PUSH_PEERS = 2;

  /**
   * How long after the first chunk of an aggregate became valid its chunks are pushed. Zero, as the
   * note recommends: only the aggregator pushes, every other node announces and serves.
   */
  static final long PUSH_PHASE_MILLIS = 0;

  /**
   * Lighthouse's limit on what one peer gets of our pushes of an aggregate, in multiples of an even
   * share. Without it, the {@code PUSH_PEERS} least busy peers would get every chunk of an
   * aggregate we publish, and the others none.
   */
  static final int MAX_PUSH_SHARE = 2;

  /**
   * How long after we start tracking an aggregate we wait before requesting its chunks. Zero, as
   * the note recommends: a chunk is requested as soon as a peer announced it.
   */
  static final long REQUEST_DELAY_MILLIS = 0;

  /** What the PQ measurement export says of how this node disseminates aggregates. */
  public static final PqMeasurement.WagglePolicy MEASURED_POLICY =
      new PqMeasurement.WagglePolicy(PUSH_PHASE_MILLIS, REQUEST_DELAY_MILLIS);

  static final long REQUEST_TIMEOUT_MILLIS = 500;
  static final long REQUEST_TIMEOUT_MICROS_PER_BYTE = 16;

  /**
   * How far apart the rounds of announcements of an aggregate are, each telling what we have by
   * then to at most {@link #ANNOUNCE_PEERS} peers. Holding back the news of a valid chunk lets one
   * announcement cover several. The first round is made right away if none was made for this long,
   * so at most this long after a chunk became valid.
   */
  static final long ANNOUNCE_INTERVAL_MILLIS = 50;

  /**
   * The most peers each round of announcements tells what we have of an aggregate (EIP-8529). The
   * others are told by the rounds that follow, in turn, see {@link TrackedAggregate#announce}.
   * Without a limit every valid chunk would be announced to every peer, most of which get it
   * elsewhere in the meantime. The peers told along with a chunk or a request, and those whose
   * announcement is omitted, do not count.
   */
  static final int ANNOUNCE_PEERS = 6;

  /** Lighthouse's wait before requesting again, when a request could not be queued. */
  static final long REQUEST_RETRY_DELAY_MILLIS = 100;

  static final int MAX_REQUESTS_PER_PEER = 1;

  /** How long after a header check came to nothing the header is checked again. */
  static final long HEADER_RECHECK_DELAY_MILLIS = 500;

  /**
   * How long a header check may run before one more is started, should its answer never come: well
   * above the time a check takes, which the slot's state is made for ahead of time.
   */
  static final long HEADER_CHECK_WATCHDOG_MILLIS = 4_000;

  /**
   * How late a wake is taken as lost, its timer refused or dropped without a word, so that the next
   * event schedules another.
   */
  static final long LOST_WAKE_MILLIS = 1_000;

  /**
   * How much of the frames of peers waits for the event thread, each frame counting {@link
   * #QUEUED_FRAME_OVERHEAD_BYTES} beside what it carries. With 68 peers and 36 aggregates per slot
   * of 250 kB proofs, about 31,000 frames reach a node over a slot, 6,300 of them with a chunk, and
   * count 36 MB here: so a node that stood still while the frames of a slot arrived sheds none of
   * them, while a peer cannot make the node hold more than this.
   */
  static final long MAX_QUEUED_FRAME_BYTES = 48L * 1024 * 1024;

  /** What a frame that waits takes beside its object id, metadata and pieces, roughly. */
  static final long QUEUED_FRAME_OVERHEAD_BYTES = 256;

  private static final int AGGREGATE_ID_LENGTH = 48;

  @FunctionalInterface
  public interface PeerPenalizer {
    void penalize(NodeId peer, AggregatePenalty penalty);
  }

  /** A peer subscribed to the topic with us: one we can send to. */
  static final class TopicPeer {
    private int inFlight;

    /**
     * The requests the peer left unanswered, of any aggregate, less the chunks we lacked that it
     * sent us since, much as Lighthouse counts them. Among the peers that have a chunk, the ones
     * that left the fewest unanswered are asked first. A peer is still asked for the chunks only it
     * has, and is not penalised: an honest one with a slow uplink leaves requests unanswered too.
     *
     * <p>Unlike Lighthouse, a request the peer answered with a chunk without the header while we
     * hold none is not counted: the peer did answer, and the request is forgotten so that the chunk
     * is requested of another peer at once, see {@link TrackedAggregate#onChunkWithoutHeader}.
     * Lighthouse leaves it outstanding and counts it when it requests the chunk again.
     */
    private int unansweredRequests;

    int getInFlight() {
      return inFlight;
    }

    int getUnansweredRequests() {
      return unansweredRequests;
    }

    /** The peer did not send a chunk we requested of it within the timeout. */
    void requestTimedOut() {
      unansweredRequests++;
    }

    /** The peer sent us a chunk we lacked, which makes up for an unanswered request. */
    void sentNewChunk() {
      unansweredRequests = Math.max(0, unansweredRequests - 1);
    }
  }

  private record SlotAndAggregator(UInt64 slot, UInt64 aggregatorIndex) {
    static SlotAndAggregator of(final AggregateId id) {
      return new SlotAndAggregator(id.getSlot(), id.getAggregatorIndex());
    }
  }

  private record Message(
      AggregateId id, Optional<ProofChunkMetadata> metadata, Optional<AggregatePiece> piece) {}

  /** A frame of a peer that waits for the event thread since {@code arrivedAt}. */
  private record Frame(
      NodeId peer,
      Bytes objectId,
      Optional<Bytes> metadata,
      Optional<Bytes> pieces,
      long arrivedAt) {
    long queuedBytes() {
      return QUEUED_FRAME_OVERHEAD_BYTES
          + objectId.size()
          + metadata.map(Bytes::size).orElse(0)
          + pieces.map(Bytes::size).orElse(0);
    }
  }

  private final Spec spec;
  private final UInt64 genesisTimeMillis;
  private final Bytes4 forkDigest;
  private final String topic;
  private final WaggleNetwork network;
  private final AggregateTrackerChain chain;
  private final PeerPenalizer penalizer;
  private final AggregateTrackerListener listener;
  private final TimeProvider timeProvider;
  private final AsyncRunner asyncRunner;
  private final EventThread eventThread;
  private final ProofBroadcastSchemas schemas;
  private final AggregatePieceCodec codec;
  private final Context context;
  private final int minAttestationInclusionDelay;
  private final long maximumGossipClockDisparityMillis;

  private final SubscriptionListener subscriptionListener = new SubscriptionListener();

  // What waits for the event thread: the tracker's own events, then the frames of peers
  private final Queue<Runnable> ownEvents = new ConcurrentLinkedQueue<>();
  private final Queue<Frame> frames = new ConcurrentLinkedQueue<>();
  private final AtomicLong queuedFrameBytes = new AtomicLong();
  // Whether the event thread was asked to drain the queues, and has not finished doing so
  private final AtomicBoolean draining = new AtomicBoolean();
  // Whether the event thread did not take the last drain it was asked for
  private final AtomicBoolean drainRefused = new AtomicBoolean();

  // Each change of subscription waits for the one before, as Waggle refuses a second subscription
  // to a topic
  private SafeFuture<Void> subscriptionChange = SafeFuture.COMPLETE;

  // Confined to the event thread
  private boolean subscribed;
  private final Map<NodeId, TopicPeer> peers = new HashMap<>();
  private final Map<AggregateId, TrackedAggregate> aggregates = new HashMap<>();

  /** The header root of the aggregate whose header we hold, per slot and aggregator. */
  private final Map<SlotAndAggregator, Bytes32> held = new HashMap<>();

  /**
   * What each peer named of a slot and aggregator, i.e. sent us a message about: the header root of
   * one aggregate, or nothing once it named several. An honest peer names one, as a node holds one
   * header per slot and aggregator and only asks the peers that announced an aggregate for it.
   */
  private final Map<SlotAndAggregator, Map<NodeId, Optional<Bytes32>>> namedBy = new HashMap<>();

  /** The aggregates a peer may have made chunks requestable of since we last requested any. */
  private final Set<AggregateId> requestsPending = new LinkedHashSet<>();

  // The local aggregate whose first frames onPublish is sending, to see the first one go
  private PqMeasurement.Publication publishing;

  private long nextCleanUp = NEVER;
  // When the wake scheduled can run: never before it was scheduled
  private long scheduledWake = NEVER;
  // After a refused wake, none is scheduled to run before this
  private long noWakeBefore = 0;
  // Completed on whatever thread the chain makes the state on
  private final AtomicBoolean preparingState = new AtomicBoolean();

  public AggregateTracker(
      final Spec spec,
      final UInt64 genesisTime,
      final Bytes4 forkDigest,
      final WaggleNetwork network,
      final AggregateTrackerChain chain,
      final PeerPenalizer penalizer,
      final TimeProvider timeProvider,
      final AsyncRunner asyncRunner,
      final EventThread eventThread,
      final Random random,
      final AggregateTrackerListener listener) {
    this.spec = spec;
    this.genesisTimeMillis = genesisTime.times(1000);
    this.forkDigest = forkDigest;
    this.topic =
        GossipTopics.getTopic(
            forkDigest, GossipTopicName.BEACON_AGGREGATE_AND_PROOF, GossipEncoding.SSZ_SNAPPY);
    this.network = network;
    this.chain = chain;
    this.penalizer = penalizer;
    this.listener = listener;
    this.timeProvider = timeProvider;
    this.asyncRunner = asyncRunner;
    this.eventThread = eventThread;
    final SpecVersion pq = spec.forMilestone(SpecMilestone.PQ);
    this.schemas =
        SchemaDefinitionsPq.required(pq.getSchemaDefinitions())
            .getPqAttestationSchemas()
            .getProofBroadcastSchemas();
    this.codec = new AggregatePieceCodec(schemas);
    this.context = new Context(this::sendFrame, codec, schemas, random, this::now, listener);
    this.minAttestationInclusionDelay =
        SpecConfigPq.required(pq.getConfig()).getMinAttestationInclusionDelayPq();
    this.maximumGossipClockDisparityMillis =
        spec.getNetworkingConfig().getMaximumGossipClockDisparity();
    // Before any event can be queued: an event thread that is not started drops what it is given
    eventThread.start();
  }

  public String getTopic() {
    return topic;
  }

  /** Subscribes to the topic. If the subscription fails, the tracker is left unsubscribed. */
  public synchronized SafeFuture<Void> subscribe() {
    runEvent(() -> subscribed = true);
    network.addSubscriptionListener(subscriptionListener);
    final SafeFuture<Void> subscription =
        subscriptionChange
            .exceptionally(__ -> null)
            .thenCompose(__ -> network.subscribe(topic, this::onFrame))
            // Peers that subscribed before we did
            .thenCompose(__ -> network.getSubscribers(topic))
            .thenAccept(
                subscribers ->
                    runEvent(
                        () -> {
                          if (subscribed) {
                            subscribers.forEach(this::onPeerSubscribed);
                          }
                        }));
    subscriptionChange = subscription;
    subscription.finish(
        () -> {},
        __ -> {
          network.removeSubscriptionListener(subscriptionListener);
          runEvent(this::onUnsubscribed);
        });
    return subscription;
  }

  /**
   * Unsubscribes from the topic. The aggregates tracked are kept, and every peer is taken as gone
   * until the next subscription. Frames that arrive before the network has unsubscribed are still
   * handled: what they carry may be kept, though nothing is sent back, as no peer is kept.
   */
  public synchronized SafeFuture<Void> unsubscribe() {
    network.removeSubscriptionListener(subscriptionListener);
    runEvent(this::onUnsubscribed);
    subscriptionChange =
        subscriptionChange.exceptionally(__ -> null).thenCompose(__ -> network.unsubscribe(topic));
    return subscriptionChange;
  }

  /**
   * Starts disseminating an aggregate of a local aggregator, which was checked in full: {@code
   * proof} is its serialized proof, which {@code signedHeader} commits to.
   */
  public void publish(final SignedAggregateHeader signedHeader, final Bytes proof) {
    publish(signedHeader, proof, PqMeasurement.Publication.NOOP);
  }

  /**
   * As {@link #publish(SignedAggregateHeader, Bytes)}, recording in {@code publication} whether the
   * aggregate is taken to disseminate, and when the first of it goes to a peer.
   */
  public void publish(
      final SignedAggregateHeader signedHeader,
      final Bytes proof,
      final PqMeasurement.Publication publication) {
    checkArgument(
        ProofChunks.computeProofChunksRoot(proof)
            .equals(signedHeader.getMessage().getProofChunksRoot()),
        "The header does not commit to the proof");
    runEvent(() -> onPublish(signedHeader, proof, publication));
  }

  @VisibleForTesting
  Set<NodeId> getPeers() {
    return Set.copyOf(peers.keySet());
  }

  /** The frames handed to the network for the peer whose send is not known to have ended. */
  @VisibleForTesting
  int getFramesInFlight(final NodeId peer) {
    final TopicPeer topicPeer = peers.get(peer);
    return topicPeer == null ? 0 : topicPeer.getInFlight();
  }

  @VisibleForTesting
  boolean isTracking(final AggregateId id) {
    return aggregates.containsKey(id);
  }

  @VisibleForTesting
  boolean hasPeerEntry(final AggregateId id, final NodeId peer) {
    final TrackedAggregate aggregate = aggregates.get(id);
    return aggregate != null && aggregate.existingPeer(peer).isPresent();
  }

  @VisibleForTesting
  long getHeldChunks(final AggregateId id) {
    final TrackedAggregate aggregate = aggregates.get(id);
    return aggregate == null ? 0 : aggregate.have();
  }

  @VisibleForTesting
  int getUnansweredRequests(final NodeId peer) {
    final TopicPeer topicPeer = peers.get(peer);
    return topicPeer == null ? 0 : topicPeer.getUnansweredRequests();
  }

  @VisibleForTesting
  boolean holdsHeader(final AggregateId id) {
    final TrackedAggregate aggregate = aggregates.get(id);
    return aggregate != null && aggregate.heldHeader().isPresent();
  }

  // ---- Event thread -----------------------------------------------------------------------------

  private long now() {
    return timeProvider.getTimeInMillis().longValue();
  }

  /**
   * Queues an event of the tracker's own for the event thread, from any thread. It is never
   * refused, and handled before the frames that wait.
   */
  private void runEvent(final Runnable event) {
    ownEvents.add(event);
    drainOnEventThread();
  }

  /**
   * Has the event thread drain the queues, unless it was asked to and is not done: so no more than
   * one such task waits for it at any time, and it has no reason to refuse one. Should it not take
   * the task all the same, as when it cannot start a thread, what waits is left to the next event,
   * which asks again.
   */
  private void drainOnEventThread() {
    if (!draining.compareAndSet(false, true)) {
      return;
    }
    eventThread
        .execute(
            () -> {
              drain();
              return null;
            })
        .finish(
            error -> {
              draining.set(false);
              // Once, not for every event until the event thread takes one again
              if (drainRefused.compareAndSet(false, true)) {
                LOG.warn(
                    "The event thread of the Waggle aggregate tracker took no events, they wait"
                        + " for the next one",
                    error);
              }
            });
  }

  /**
   * Handles what waits, the tracker's own events before the frames. An event that fails is reported
   * as an uncaught exception of the event thread, and the ones after it are handled all the same.
   * What follows every event follows a failed one too: it sets the timer of the next wake, which
   * the event may just have cleared.
   *
   * <p>Nothing more is handled once the event thread is interrupted, which is how its runner stops
   * it: the chain and the network are then stopping too, and what waits is of no use any more.
   */
  private void drain() {
    drainRefused.set(false);
    final Thread thread = Thread.currentThread();
    do {
      try {
        while (!thread.isInterrupted()) {
          final Runnable event = nextEvent();
          if (event == null) {
            break;
          }
          runAndReport(event);
          runAndReport(this::afterEvent);
        }
      } finally {
        draining.set(false);
      }
      // An event queued after the last look, by a thread that saw the queues being drained
    } while (!thread.isInterrupted() && hasEvents() && draining.compareAndSet(false, true));
  }

  private static void runAndReport(final Runnable action) {
    try {
      action.run();
    } catch (final Throwable failure) {
      SafeFuture.failedFuture(failure).finishStackTrace();
    }
  }

  private boolean hasEvents() {
    return !ownEvents.isEmpty() || !frames.isEmpty();
  }

  private Runnable nextEvent() {
    final Runnable ownEvent = ownEvents.poll();
    if (ownEvent != null) {
      return ownEvent;
    }
    final Frame frame = frames.poll();
    if (frame == null) {
      return null;
    }
    queuedFrameBytes.addAndGet(-frame.queuedBytes());
    return () ->
        onMessage(
            frame.peer(), frame.objectId(), frame.metadata(), frame.pieces(), frame.arrivedAt());
  }

  /**
   * When the frames that arrived before are all handled: now, unless frames wait. A request is
   * taken as unanswered once that is past its timeout, and not while its answer may be among the
   * frames that wait: when the event thread is behind, the peer is not.
   */
  private long handledUpTo(final long now) {
    final Frame oldest = frames.peek();
    return oldest == null ? now : Math.min(now, oldest.arrivedAt());
  }

  private void afterEvent() {
    final long now = now();
    final long handledUpTo = handledUpTo(now);
    final List<AggregateId> pending = new ArrayList<>(requestsPending);
    requestsPending.clear();
    for (final AggregateId id : pending) {
      final TrackedAggregate aggregate = aggregates.get(id);
      if (aggregate != null) {
        aggregate.requestMissingChunks(peers, now, handledUpTo);
      }
    }
    for (final TrackedAggregate aggregate : aggregates.values()) {
      aggregate.retryPushes(peers, now);
      if (aggregate.isAnnouncementPendingAndDue(now)) {
        aggregate.announce(peers, now);
      }
    }
    scheduleWake(now, handledUpTo);
  }

  private void scheduleWake(final long now, final long handledUpTo) {
    if (nextCleanUp == NEVER) {
      nextCleanUp = nextCleanUpAfter(now);
    }
    long wake = nextCleanUp;
    for (final TrackedAggregate aggregate : aggregates.values()) {
      final long aggregateWake = aggregate.nextWake(now, handledUpTo);
      if (aggregateWake != NEVER) {
        wake = Math.min(wake, aggregateWake);
      }
    }
    // A wake that is due already runs as soon as it can: when it is scheduled
    final long wakeAt = Math.max(wake, Math.max(now, noWakeBefore));
    // One scheduled to run as early is kept, unless it is so late that it is taken as lost: then
    // one more, and no other until that one is as late
    if (scheduledWake != NEVER
        && scheduledWake <= wakeAt
        && now - scheduledWake < LOST_WAKE_MILLIS) {
      return;
    }
    scheduledWake = wakeAt;
    asyncRunner
        .runAfterDelay(
            () ->
                runEvent(
                    () -> {
                      if (scheduledWake == wakeAt) {
                        scheduledWake = NEVER;
                      }
                      onWake();
                    }),
            Duration.ofMillis(wakeAt - now))
        .finish(
            error -> {
              LOG.debug(
                  "The wake of the Waggle aggregate tracker failed, scheduling another", error);
              runEvent(
                  () -> {
                    if (scheduledWake == wakeAt) {
                      scheduledWake = NEVER;
                      // Not at once: what refused it likely refuses the next one too
                      noWakeBefore = now() + REQUEST_RETRY_DELAY_MILLIS;
                    }
                  });
            });
  }

  private void onWake() {
    final long now = now();
    if (now >= nextCleanUp) {
      cleanUp(now);
      nextCleanUp = nextCleanUpAfter(now);
      prepareStateOfNextSlot(now);
    }
    checkHeadersDue(now);
    requestsPending.addAll(aggregates.keySet());
  }

  /**
   * Has the chain make ahead of time the state eligibility is read from for the next slot, one at a
   * time: frames only read it.
   */
  private void prepareStateOfNextSlot(final long now) {
    if (!subscribed || !preparingState.compareAndSet(false, true)) {
      return;
    }
    final UInt64 epoch = spec.computeEpochAtSlot(slotAtMillis(now).increment());
    final SafeFuture<Void> prepared;
    try {
      prepared = chain.prepareState(epoch);
    } catch (final RuntimeException e) {
      LOG.debug("Unable to prepare the state of epoch {}", epoch, e);
      preparingState.set(false);
      return;
    }
    prepared.finish(
        __ -> preparingState.set(false),
        error -> {
          LOG.debug("Unable to prepare the state of epoch {}", epoch, error);
          preparingState.set(false);
        });
  }

  private SafeFuture<Void> sendFrame(
      final NodeId peer,
      final Bytes objectId,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    final TopicPeer topicPeer = peers.get(peer);
    if (topicPeer != null) {
      topicPeer.inFlight++;
    }
    final SafeFuture<Void> result = new SafeFuture<>();
    final SafeFuture<Void> sent = network.send(topic, peer, objectId, metadata, pieces);
    if (publishing != null) {
      // The first frame of the aggregate being published is with the network
      publishing.dispatched();
      publishing = null;
    }
    sent.finish(
        () -> runEvent(() -> onFrameDone(topicPeer, result, Optional.empty())),
        error -> runEvent(() -> onFrameDone(topicPeer, result, Optional.of(error))));
    return result;
  }

  private void onFrameDone(
      final TopicPeer topicPeer, final SafeFuture<Void> result, final Optional<Throwable> error) {
    if (topicPeer != null) {
      topicPeer.inFlight--;
    }
    error.ifPresentOrElse(result::completeExceptionally, () -> result.complete(null));
  }

  // ---- Peers ------------------------------------------------------------------------------------

  private class SubscriptionListener implements WaggleSubscriptionListener {
    @Override
    public void onPeerSubscribed(final NodeId peer, final String peerTopic) {
      if (topic.equals(peerTopic)) {
        runEvent(() -> AggregateTracker.this.onPeerSubscribed(peer));
      }
    }

    @Override
    public void onPeerUnsubscribed(final NodeId peer, final String peerTopic) {
      if (topic.equals(peerTopic)) {
        runEvent(() -> AggregateTracker.this.onPeerUnsubscribed(peer));
      }
    }
  }

  /** A late call of the subscription listener may still bring a peer, which is not kept. */
  private void onUnsubscribed() {
    subscribed = false;
    List.copyOf(peers.keySet()).forEach(this::onPeerUnsubscribed);
  }

  /**
   * Leaves a new peer to be told what we hold by the next round of announcements of each aggregate,
   * unless it is one that comes back and is known to hold every chunk, and pushes it the chunks not
   * pushed to enough peers yet. That round is made after the event, unless one was made less than
   * {@code ANNOUNCE_INTERVAL} ago.
   */
  private void onPeerSubscribed(final NodeId peer) {
    if (!subscribed || peers.containsKey(peer)) {
      return;
    }
    peers.put(peer, new TopicPeer());
    final long now = now();
    final List<Integer> allChunks = IntStream.range(0, TOTAL_PROOF_CHUNKS).boxed().toList();
    for (final TrackedAggregate aggregate : aggregates.values()) {
      aggregate.onPeerResubscribed(peer);
      // A peer that named another aggregate of the slot and aggregator is not served this one
      if (namedAnother(peer, aggregate.getId())) {
        aggregate.banPeer(peer);
      }
      aggregate.pushChunks(allChunks, peers, now);
      aggregate.markAnnouncementPending();
    }
    // It may have chunks we lack, as it told us before
    requestsPending.addAll(aggregates.keySet());
  }

  /**
   * The chunks requested from the peer are requested elsewhere. What we know about the peer is kept
   * for as long as the aggregate is tracked, as Lighthouse does: if it comes back, it still counts
   * what it got from us, and a chunk sent again would be penalised. A peer that carries nothing of
   * the aggregate is forgotten at the next clean up.
   *
   * <p>This is handled before the frames the peer sent, if any still wait. They are handled after
   * it like those of any peer that is gone: what they bring is kept, and nothing is sent back. A
   * chunk whose answer is among them is requested elsewhere meanwhile, and comes twice.
   */
  private void onPeerUnsubscribed(final NodeId peer) {
    if (peers.remove(peer) == null) {
      return;
    }
    for (final TrackedAggregate aggregate : aggregates.values()) {
      aggregate.forgetRequestsTo(peer);
    }
    requestsPending.addAll(aggregates.keySet());
  }

  private void penalize(
      final NodeId peer,
      final Optional<TrackedAggregate> aggregate,
      final AggregatePenalty penalty) {
    LOG.debug(
        "Penalising {} for {} about aggregate {}",
        peer,
        penalty,
        aggregate.map(TrackedAggregate::getId));
    // The peer is ignored for the rest of the aggregate, as Lighthouse does
    aggregate.ifPresent(tracked -> tracked.banPeer(peer));
    penalizer.penalize(peer, penalty);
  }

  // ---- Messages ---------------------------------------------------------------------------------

  /**
   * Queues a frame of a peer for the event thread, on Waggle's thread. While {@link
   * #MAX_QUEUED_FRAME_BYTES} of frames wait, the frame is shed: dropped unhandled, as if it were
   * lost on the way, and counted. Nothing the tracker holds says that it arrived. Its sender takes
   * it as delivered and does not send it again: a chunk we requested is requested of another peer
   * once the request times out, and what the peer told us it holds we learn from its next
   * announcement, if it makes one.
   */
  private void onFrame(
      final NodeId peer,
      final Bytes objectId,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    final Frame frame = new Frame(peer, objectId, metadata, pieces, now());
    final long bytes = frame.queuedBytes();
    if (queuedFrameBytes.addAndGet(bytes) > MAX_QUEUED_FRAME_BYTES) {
      queuedFrameBytes.addAndGet(-bytes);
      listener.onFrameShed();
    } else {
      frames.add(frame);
    }
    // Also for a frame that is shed: if the event thread did not take the last drain, what waits
    // is only handled once something asks again, and frames may be all that arrives
    drainOnEventThread();
  }

  private void onMessage(
      final NodeId peer,
      final Bytes objectId,
      final Optional<Bytes> encodedMetadata,
      final Optional<Bytes> encodedPieces,
      final long arrivedAt) {
    final long now = now();
    final Message message;
    try {
      message = decode(objectId, encodedMetadata, encodedPieces);
    } catch (final DecodingException e) {
      LOG.debug("Malformed message from {}: {}", peer, e.getMessage());
      penalize(peer, Optional.empty(), AggregatePenalty.MALFORMED_MESSAGE);
      return;
    }
    final AggregateId id = message.id();
    if (!aggregates.containsKey(id) && !isOfKnownAggregator(id, now)) {
      return;
    }
    if (!namesOneAggregate(peer, id)) {
      return;
    }
    if (!aggregates.containsKey(id)) {
      // [IGNORE] We do not hold the header of another aggregate of the slot and aggregator
      if (held.containsKey(SlotAndAggregator.of(id))) {
        return;
      }
      final TrackedAggregate tracked = new TrackedAggregate(id, now, context);
      tracked.setMeasurement(
          PqMeasurement.waggleTracking(
              topic, id.getSlot(), id.getAggregatorIndex(), id.getHeaderRoot()));
      aggregates.put(id, tracked);
    }
    final TrackedAggregate aggregate = aggregates.get(id);
    if (aggregate.peer(peer).isBanned()) {
      return;
    }
    // Whatever the peer tells us may make chunks requestable
    requestsPending.add(id);

    if (message.piece().isPresent()) {
      listener.onChunkReceived();
    }
    if (message.piece().isPresent()
        && !handlePiece(peer, aggregate, message.piece().get(), now, arrivedAt)) {
      // The message is dropped, and nothing from it is used
      return;
    }
    // A valid chunk is used even if the metadata now gets the message dropped: the inclusion
    // proof makes the chunk valid whoever sent it
    message
        .metadata()
        .ifPresent(
            metadata -> {
              if (!aggregate.peer(peer).isBanned()) {
                aggregate
                    .onMetadata(
                        peer,
                        fromSsz(metadata.getHave()),
                        fromSsz(metadata.getRequest()),
                        message.piece().isPresent(),
                        peers)
                    .ifPresent(penalty -> penalize(peer, Optional.of(aggregate), penalty));
              }
            });
  }

  private Message decode(
      final Bytes objectId, final Optional<Bytes> metadata, final Optional<Bytes> pieces)
      throws DecodingException {
    if (objectId.size() != AGGREGATE_ID_LENGTH) {
      throw new DecodingException("Object id of " + objectId.size() + " bytes");
    }
    final AggregateId id;
    final Optional<ProofChunkMetadata> decodedMetadata;
    try {
      id = schemas.getAggregateIdSchema().sszDeserialize(objectId);
      decodedMetadata = metadata.map(schemas.getProofChunkMetadataSchema()::sszDeserialize);
    } catch (final RuntimeException e) {
      throw new DecodingException("Malformed object id or metadata", e);
    }
    final Optional<AggregatePiece> piece =
        pieces.isPresent() ? Optional.of(codec.decode(pieces.get())) : Optional.empty();
    return new Message(id, decodedMetadata, piece);
  }

  /**
   * Whether an aggregate a peer sent a message about, and we do not track, is one we could track:
   * its slot and aggregator let us drop messages about aggregates no eligible aggregator can have
   * signed, before we hold a header. The header root cannot be checked yet.
   *
   * <p>An aggregator not eligible to us is ignored, where the EIP rejects it. Aggregation
   * committees depend on a RANDAO mix two epochs back, so a peer on another fork can honestly
   * announce aggregators we do not see, and penalising it isolated nodes.
   */
  private boolean isOfKnownAggregator(final AggregateId id, final long now) {
    if (!isTrackedSlot(id.getSlot(), now)
        || !chain.getForkDigest(spec.computeEpochAtSlot(id.getSlot())).equals(forkDigest)) {
      return false;
    }
    if (!chain.isEligibleAggregator(id.getSlot(), id.getAggregatorIndex())) {
      LOG.debug(
          "Ignoring aggregate {}: validator {} is not known to us as an aggregator of slot {}",
          id,
          id.getAggregatorIndex(),
          id.getSlot());
      return false;
    }
    return true;
  }

  /**
   * [REJECT] The peer named no other aggregate of the slot and aggregator. Returns whether its
   * message is to be used. An aggregate counts as named from here on, whatever becomes of the
   * message, also if we hold the header of another one.
   *
   * <p>This is what bounds the aggregates we track before we hold a header: one per peer.
   */
  private boolean namesOneAggregate(final NodeId peer, final AggregateId id) {
    final SlotAndAggregator key = SlotAndAggregator.of(id);
    final Map<NodeId, Optional<Bytes32>> named =
        namedBy.computeIfAbsent(key, __ -> new HashMap<>());
    final Optional<Bytes32> first = named.get(peer);
    if (first == null) {
      named.put(peer, Optional.of(id.getHeaderRoot()));
      // If we hold the header of another one, the peer has no use for ours
      heldOf(key)
          .filter(other -> !other.getId().equals(id))
          .ifPresent(other -> other.banPeer(peer));
      return true;
    }
    if (first.isEmpty()) {
      // It was penalised when it named the second one
      return false;
    }
    if (first.get().equals(id.getHeaderRoot())) {
      return true;
    }
    named.put(peer, Optional.empty());
    LOG.debug(
        "{} named a second aggregate of validator {} at slot {}",
        peer,
        key.aggregatorIndex(),
        key.slot());
    // We are done with the peer as to the aggregate it named first too
    penalize(
        peer,
        Optional.ofNullable(aggregates.get(idOf(key, first.get()))),
        AggregatePenalty.SECOND_AGGREGATE_ID);
    heldOf(key).ifPresent(other -> other.banPeer(peer));
    return false;
  }

  /** Whether the peer named an aggregate of the slot and aggregator of {@code id} other than it. */
  private boolean namedAnother(final NodeId peer, final AggregateId id) {
    final Optional<Bytes32> named =
        namedBy.getOrDefault(SlotAndAggregator.of(id), Map.of()).get(peer);
    return named != null && !named.equals(Optional.of(id.getHeaderRoot()));
  }

  /** The aggregate of the slot and aggregator whose header we hold. */
  private Optional<TrackedAggregate> heldOf(final SlotAndAggregator key) {
    return Optional.ofNullable(held.get(key))
        .map(headerRoot -> aggregates.get(idOf(key, headerRoot)));
  }

  private AggregateId idOf(final SlotAndAggregator key, final Bytes32 headerRoot) {
    return schemas.getAggregateIdSchema().create(key.slot(), key.aggregatorIndex(), headerRoot);
  }

  /**
   * Handles a piece of a tracked aggregate, whose frame arrived at {@code arrivedAt}. Returns
   * whether the rest of the message is to be used.
   */
  private boolean handlePiece(
      final NodeId peer,
      final TrackedAggregate aggregate,
      final AggregatePiece piece,
      final long now,
      final long arrivedAt) {
    final ProofChunk chunk = piece.getChunk();
    final int index = chunk.getIndex();
    // Load-bearing: the inclusion proof only covers the low bits of the index
    if (index >= TOTAL_PROOF_CHUNKS) {
      penalize(peer, Optional.of(aggregate), AggregatePenalty.CHUNK_INDEX_OUT_OF_BOUNDS);
      return false;
    }
    if (aggregate.getHeader() instanceof Held) {
      return handleChunk(peer, aggregate, chunk, false, now, arrivedAt);
    }
    if (aggregate.getHeader() instanceof Verifying verifying) {
      if (aggregate.peer(peer).sentUs(index)) {
        penalize(peer, Optional.of(aggregate), AggregatePenalty.DUPLICATE_CHUNK);
        return false;
      }
      if (piece.getSignedHeader().isPresent()
          && !headerMatchesId(piece.getSignedHeader().get(), aggregate.getId())) {
        penalize(peer, Optional.of(aggregate), AggregatePenalty.HEADER_MISMATCH);
        return false;
      }
      // Checked now, against the root of the header being checked: that header is the one the ID
      // names, whoever signed it, so no other root can make the chunk valid. Only valid chunks
      // wait, and each of them once, which bounds what waits without dropping a piece. A dropped
      // piece is lost for good: its sender takes us to have the chunk, and never sends it again
      final Optional<ProofChunk> waiting = verifying.waitingChunk(index);
      final boolean valid =
          waiting
              .map(chunk::equals)
              .orElseGet(
                  () ->
                      ProofChunks.verifyProofChunkInclusionProof(
                          chunk, verifying.signedHeader().getMessage().getProofChunksRoot()));
      if (!valid) {
        penalize(peer, Optional.of(aggregate), AggregatePenalty.INVALID_CHUNK);
        return false;
      }
      aggregate.setReceivedFrom(peer, index, true);
      verifying.add(peer, piece.getSignedHeader(), waiting.orElse(chunk), arrivedAt);
      return true;
    }
    if (piece.getSignedHeader().isEmpty()) {
      // The peer is not at fault: it had reason to believe we hold the header. We get it with the
      // first chunk of another peer. The peer may leave the header out of what it sends next, so
      // it is not asked for a request timeout; unlike Lighthouse, it is asked after that, as a Teku
      // peer sends the header again when asked
      aggregate.onChunkWithoutHeader(peer, index, now);
      return false;
    }
    if (aggregate.peer(peer).sentUs(index)) {
      penalize(peer, Optional.of(aggregate), AggregatePenalty.DUPLICATE_CHUNK);
      return false;
    }
    final SignedAggregateHeader signedHeader = piece.getSignedHeader().get();
    if (!headerMatchesId(signedHeader, aggregate.getId())) {
      penalize(peer, Optional.of(aggregate), AggregatePenalty.HEADER_MISMATCH);
      return false;
    }
    // A header is only kept with a valid chunk; the chunk is cheap to check, unlike the header's
    // signature
    if (!ProofChunks.verifyProofChunkInclusionProof(
        chunk, signedHeader.getMessage().getProofChunksRoot())) {
      penalize(peer, Optional.of(aggregate), AggregatePenalty.INVALID_CHUNK);
      return false;
    }
    aggregate.setReceivedFrom(peer, index, true);
    final List<PendingPiece> pending = new ArrayList<>();
    pending.add(new PendingPiece(peer, Optional.of(signedHeader), chunk, arrivedAt));
    listener.onFirstPiece(aggregate.getId(), peer);
    verifyHeader(aggregate, new Verifying(peer, signedHeader, pending));
    return true;
  }

  private static boolean headerMatchesId(
      final SignedAggregateHeader signedHeader, final AggregateId id) {
    return signedHeader.getMessage().getAggregate().getData().getSlot().equals(id.getSlot())
        && signedHeader.getMessage().getAggregatorIndex().equals(id.getAggregatorIndex())
        && signedHeader.getMessage().hashTreeRoot().equals(id.getHeaderRoot());
  }

  /**
   * Handles a chunk of an aggregate whose header we hold. Returns whether it is valid. {@code
   * waited} is whether it waited for the header: it was then noted as received from the peer, and
   * checked against the header, when it arrived, which was at {@code arrivedAt}.
   */
  private boolean handleChunk(
      final NodeId peer,
      final TrackedAggregate aggregate,
      final ProofChunk chunk,
      final boolean waited,
      final long now,
      final long arrivedAt) {
    final Optional<SignedAggregateHeader> signedHeader = aggregate.heldHeader();
    if (signedHeader.isEmpty() || aggregate.peer(peer).isBanned()) {
      return false;
    }
    final int index = chunk.getIndex();
    if (!waited) {
      if (aggregate.peer(peer).sentUs(index)) {
        penalize(peer, Optional.of(aggregate), AggregatePenalty.DUPLICATE_CHUNK);
        return false;
      }
      aggregate.setReceivedFrom(peer, index, true);
    }
    final TrackedAggregate.ChunkState local = aggregate.chunk(index);
    final boolean valid =
        waited
            || (local.isValid()
                ? local.getChunk().equals(chunk)
                : ProofChunks.verifyProofChunkInclusionProof(
                    chunk, signedHeader.get().getMessage().getProofChunksRoot()));
    if (!valid) {
      penalize(peer, Optional.of(aggregate), AggregatePenalty.INVALID_CHUNK);
      return false;
    }
    // A peer that holds a chunk verified it against the header
    aggregate.setKnowsHeader(peer);
    if (!local.isValid()) {
      // Before the chunk is pushed on, which is no part of receiving it
      aggregate.getMeasurement().pieceKept(index);
      if (aggregate.onChunkValid(index, chunk, peer, peers, now, arrivedAt)) {
        handOver(aggregate, signedHeader.get(), peer);
      }
    }
    return true;
  }

  // ---- Headers ----------------------------------------------------------------------------------

  private void verifyHeader(final TrackedAggregate aggregate, final Verifying verifying) {
    aggregate.setHeader(verifying);
    final AggregateId id = aggregate.getId();
    final SafeFuture<InternalValidationResult> checked;
    try {
      checked = chain.validateHeader(verifying.signedHeader());
    } catch (final RuntimeException e) {
      LOG.debug("Unable to check the header of aggregate {}", id, e);
      verifying.checkAgainAt(now() + HEADER_RECHECK_DELAY_MILLIS);
      return;
    }
    final int check = verifying.startCheck(now());
    checked
        .exceptionally(
            error -> {
              LOG.debug("Unable to check the header of aggregate {}", id, error);
              return InternalValidationResult.IGNORE;
            })
        .thenAccept(result -> runEvent(() -> onHeaderVerified(id, verifying, check, result)))
        .finishStackTrace();
  }

  /**
   * Only a reject drops the header and the pieces of its sender. An ignore says nothing about the
   * header, which is checked again: its sender and the peers whose chunks wait with it never send
   * them again. The accept or reject of any check of the header counts, while an ignore from a
   * check that a later one followed is left to that one.
   */
  private void onHeaderVerified(
      final AggregateId id,
      final Verifying verifying,
      final int check,
      final InternalValidationResult result) {
    final TrackedAggregate aggregate = aggregates.get(id);
    // The aggregate was published or dropped meanwhile, or the header rejected
    if (aggregate == null || !verifying.equals(aggregate.getHeader())) {
      return;
    }
    if (!result.isAccept() && !result.isReject()) {
      if (!verifying.isLastCheck(check)) {
        return;
      }
      LOG.debug(
          "The header of aggregate {} from {} is checked again: {}", id, verifying.from(), result);
      verifying.checkAgainAt(now() + HEADER_RECHECK_DELAY_MILLIS);
      return;
    }
    aggregate.setHeader(new Unknown());
    requestsPending.add(id);
    if (result.isAccept()) {
      final Bytes32 heldRoot = held.get(SlotAndAggregator.of(id));
      if (heldRoot != null && !heldRoot.equals(id.getHeaderRoot())) {
        // We hold the header of another aggregate of this slot and aggregator by now
        aggregates.remove(id);
        aggregate.getMeasurement().ended("cancelled", "cancelled");
        return;
      }
      aggregate.setHeader(new Held(verifying.signedHeader()));
      aggregate.getMeasurement().headerHeld();
      // The peers whose chunks waited hold the header: they sent it, or sent a chunk without it
      // as they took us to hold it, so the chunks pushed on below do not bring it to them again
      verifying.pending().forEach(piece -> aggregate.setKnowsHeader(piece.peer()));
      onHeaderHeld(id);
      final long now = now();
      for (final PendingPiece piece : verifying.pending()) {
        handleChunk(piece.peer(), aggregate, piece.chunk(), true, now, piece.arrivedAt());
      }
      // A valid aggregate with all of its attesters may be known already
      updateSuperseded(aggregate);
      if (aggregate.isSuperseded()) {
        listener.onSupersededAtHeader(id);
      }
      return;
    }
    LOG.debug("The header of aggregate {} from {} is invalid: {}", id, verifying.from(), result);
    // The pieces of the peer go with its header: it did not send us chunks we could use
    final List<PendingPiece> pending = new ArrayList<>(verifying.pending());
    pending.removeIf(piece -> piece.peer().equals(verifying.from()));
    aggregate.clearReceivedFrom(verifying.from());
    penalize(verifying.from(), Optional.of(aggregate), AggregatePenalty.INVALID_HEADER);
    verifyNextPendingHeader(aggregate, pending);
  }

  /**
   * Has the next header among the pieces that waited checked. If none of them carries one, they are
   * dropped like chunks that arrive with no header while we hold none: their senders are held, and
   * the requests they answered forgotten, see {@link TrackedAggregate#onChunkWithoutHeader}. The
   * chunk a header arrived with is valid, as every chunk that waits is.
   */
  private void verifyNextPendingHeader(
      final TrackedAggregate aggregate, final List<PendingPiece> pending) {
    final Optional<PendingPiece> next =
        pending.stream()
            .filter(
                piece ->
                    piece.signedHeader().isPresent() && !aggregate.peer(piece.peer()).isBanned())
            .findFirst();
    if (next.isEmpty()) {
      final long now = now();
      pending.forEach(
          piece -> {
            aggregate.setReceivedFrom(piece.peer(), piece.chunk().getIndex(), false);
            aggregate.onChunkWithoutHeader(piece.peer(), piece.chunk().getIndex(), now);
          });
      return;
    }
    verifyHeader(
        aggregate,
        new Verifying(next.get().peer(), next.get().signedHeader().orElseThrow(), pending));
  }

  /**
   * We hold the header of the aggregate from now on, and track no other of its slot and aggregator.
   *
   * <p>Nothing about the aggregate is sent to the peers that named another one of its slot and
   * aggregator. We may have requested chunks of that one from them, so they would reject what we
   * tell them about this one, as we do in {@link #namesOneAggregate}. Nor have they any use for it:
   * they hold another header.
   */
  private void onHeaderHeld(final AggregateId id) {
    final SlotAndAggregator key = SlotAndAggregator.of(id);
    held.put(key, id.getHeaderRoot());
    final TrackedAggregate aggregate = aggregates.get(id);
    namedBy
        .getOrDefault(key, Map.of())
        .keySet()
        .forEach(
            peer -> {
              if (namedAnother(peer, id)) {
                aggregate.banPeer(peer);
              }
            });
    aggregates
        .values()
        .removeIf(
            other -> {
              if (other.getId().equals(id) || !SlotAndAggregator.of(other.getId()).equals(key)) {
                return false;
              }
              other.getMeasurement().ended("cancelled", "cancelled");
              return true;
            });
  }

  /** Checks again the headers whose last check came to nothing, or whose answer is overdue. */
  private void checkHeadersDue(final long now) {
    final List<TrackedAggregate> due =
        aggregates.values().stream()
            .filter(
                aggregate ->
                    aggregate.getHeader() instanceof Verifying verifying
                        && verifying.nextCheckAt() != NEVER
                        && now >= verifying.nextCheckAt())
            .toList();
    for (final TrackedAggregate aggregate : due) {
      if (aggregate.getHeader() instanceof Verifying verifying) {
        LOG.debug("Checking the header of aggregate {} again", aggregate.getId());
        verifyHeader(aggregate, verifying);
      }
    }
  }

  // ---- Completion -------------------------------------------------------------------------------

  /**
   * Reassembles the proof of an aggregate whose every chunk is valid, and hands it over. The
   * canonical length of each chunk is checked in place of recomputing the root, which the note
   * allows: chunks that verify against the root and have those lengths are the proof's chunks.
   */
  private void handOver(
      final TrackedAggregate aggregate,
      final SignedAggregateHeader signedHeader,
      final NodeId lastSender) {
    final AggregateId id = aggregate.getId();
    listener.onReceived(id, lastSender);
    final Optional<Bytes> proof =
        ProofChunks.reassembleProof(
            aggregate.validChunks().orElseThrow().stream().map(ProofChunk::getChunk).toList());
    if (proof.isEmpty()) {
      LOG.debug("The chunks of aggregate {} are not a canonical split of a proof", id);
      aggregate.getMeasurement().ended("failed", "assembly_error");
      onAggregateInvalid(aggregate);
      return;
    }
    chain
        .importAggregate(signedHeader, proof.get(), aggregate.getMeasurement())
        .exceptionally(
            error -> {
              LOG.debug("Unable to import aggregate {}", id, error);
              return InternalValidationResult.IGNORE;
            })
        .thenAccept(result -> runEvent(() -> onAggregateChecked(id, result)))
        .finishStackTrace();
  }

  /**
   * Only a reject makes an aggregate invalid: an ignore says nothing about its proof. A valid one
   * may supersede others of its slot.
   */
  private void onAggregateChecked(final AggregateId id, final InternalValidationResult result) {
    final TrackedAggregate aggregate = aggregates.get(id);
    if (aggregate != null && result.isReject()) {
      onAggregateInvalid(aggregate);
      return;
    }
    if (result.isAccept()) {
      updateSuperseded(id.getSlot());
    }
    listener.onVerified(
        id, result.isAccept() ? "valid" : result.isSaveForFuture() ? "deferred" : "ignored");
  }

  /** Nobody is penalised: the aggregator committed to every chunk. */
  private void onAggregateInvalid(final TrackedAggregate aggregate) {
    LOG.debug("Aggregate {} is invalid, its chunks are no longer disseminated", aggregate.getId());
    aggregate.markInvalid();
    listener.onVerified(aggregate.getId(), "invalid");
  }

  // ---- Publishing -------------------------------------------------------------------------------

  private void onPublish(
      final SignedAggregateHeader signedHeader,
      final Bytes proof,
      final PqMeasurement.Publication publication) {
    final long now = now();
    final AggregateId id = schemas.getAggregateIdSchema().of(signedHeader.getMessage());
    if (!subscribed) {
      LOG.debug("Not publishing aggregate {}, as the topic is not subscribed to", id);
      publication.noTopic();
      return;
    }
    if (!isTrackedSlot(id.getSlot(), now)) {
      if (id.getSlot().isLessThan(earliestTrackedSlot(now))) {
        LOG.debug("Not publishing aggregate {}, as its tracking window is over", id);
        publication.stale();
      } else {
        LOG.warn("Not publishing aggregate {}, as its slot has not started yet", id);
        publication.returned(Optional.of("other"));
      }
      return;
    }
    final Bytes32 heldRoot = held.get(SlotAndAggregator.of(id));
    if (heldRoot != null && !heldRoot.equals(id.getHeaderRoot())) {
      LOG.warn(
          "Not publishing the aggregate of validator {} at slot {}, as we hold another one of it",
          id.getAggregatorIndex(),
          id.getSlot());
      publication.returned(Optional.of("other"));
      return;
    }
    final TrackedAggregate aggregate =
        aggregates.computeIfAbsent(id, __ -> new TrackedAggregate(id, now, context));
    // No longer received from others, if it was: it is ours
    aggregate.getMeasurement().ended("cancelled", "cancelled");
    // Pieces that wait for a header check are dropped: we have every chunk
    aggregate.setHeader(new Held(signedHeader));
    // First, so that nothing goes to a peer that named another aggregate of ours
    onHeaderHeld(id);
    final List<Integer> added =
        aggregate.holdAll(ProofChunks.createProofChunks(schemas.getProofChunkSchema(), proof));
    publication.admitted();
    publishing = publication;
    aggregate.pushChunks(added, peers, now);
    // Tell our peers what we have, so that they request what we do not push to them: the first
    // round of announcements is made right away, unless one was made less than ANNOUNCE_INTERVAL
    // ago. The peers it leaves out are told by the rounds that follow
    aggregate.markAnnouncementPending();
    if (aggregate.isAnnouncementDue(now)) {
      aggregate.announce(peers, now);
    }
    publishing = null;
    publication.returned(Optional.empty());
    listener.onPublished(id);
    // Its validation made it known, so the aggregates it supersedes need not be requested
    updateSuperseded(id.getSlot());
  }

  // ---- Superseded aggregates --------------------------------------------------------------------

  /** Marks the aggregates of the slot we hold the header of and lack chunks of as superseded. */
  private void updateSuperseded(final UInt64 slot) {
    aggregates.values().stream()
        .filter(aggregate -> aggregate.getId().getSlot().equals(slot))
        .forEach(
            aggregate -> {
              final boolean superseded = aggregate.isSuperseded();
              updateSuperseded(aggregate);
              if (!superseded && aggregate.isSuperseded()) {
                listener.onSuperseded(aggregate.getId());
              }
            });
  }

  /**
   * Marks the aggregate as superseded if a valid aggregate with its attestation data and committee
   * is known by now whose attesters include all of its own, as Lighthouse does: the gossip
   * validation would ignore it, so its chunks need not be requested (EIP-8529). A complete
   * aggregate is never marked.
   */
  private void updateSuperseded(final TrackedAggregate aggregate) {
    if (aggregate.isComplete() || aggregate.isSuperseded()) {
      return;
    }
    aggregate
        .heldHeader()
        .filter(signedHeader -> chain.isSupersetKnown(signedHeader.getMessage().getAggregate()))
        .ifPresent(
            __ -> {
              LOG.debug(
                  "Aggregate {} is superseded, its chunks are no longer requested",
                  aggregate.getId());
              aggregate.markSuperseded();
            });
  }

  // ---- Tracking window --------------------------------------------------------------------------

  private UInt64 slotAtMillis(final long millis) {
    return spec.getCurrentSlotFromTimeMillis(
        UInt64.valueOf(Math.max(0, millis)), genesisTimeMillis);
  }

  /**
   * The aggregates of a slot are tracked until {@code MAXIMUM_GOSSIP_CLOCK_DISPARITY} after the end
   * of slot {@code slot + MIN_ATTESTATION_INCLUSION_DELAY_PQ}, and not before the slot started,
   * with the same allowance.
   */
  private boolean isTrackedSlot(final UInt64 slot, final long now) {
    final UInt64 latestCurrentSlot = slotAtMillis(now + maximumGossipClockDisparityMillis);
    return slot.isGreaterThanOrEqualTo(earliestTrackedSlot(now))
        && slot.isLessThanOrEqualTo(latestCurrentSlot);
  }

  private UInt64 earliestTrackedSlot(final long now) {
    return slotAtMillis(now - maximumGossipClockDisparityMillis)
        .minusMinZero(minAttestationInclusionDelay);
  }

  /** When the tracking window next moves on: once the earliest current slot is over. */
  private long nextCleanUpAfter(final long now) {
    final UInt64 earliestCurrentSlot = slotAtMillis(now - maximumGossipClockDisparityMillis);
    return spec.computeTimeMillisAtSlot(earliestCurrentSlot.plus(1), genesisTimeMillis).longValue()
        + maximumGossipClockDisparityMillis;
  }

  private void cleanUp(final long now) {
    aggregates
        .values()
        .removeIf(
            aggregate -> {
              if (isTrackedSlot(aggregate.getId().getSlot(), now)) {
                return false;
              }
              aggregate.getMeasurement().ended("expired", "timeout");
              // The aggregates we never held the header of may not exist
              if (aggregate.heldHeader().isPresent()
                  && !aggregate.isComplete()
                  && !aggregate.isSuperseded()) {
                listener.onIncomplete(aggregate.getId());
              }
              return true;
            });
    aggregates.values().forEach(aggregate -> aggregate.forgetIdlePeersExcept(peers.keySet()));
    held.keySet().removeIf(key -> !isTrackedSlot(key.slot(), now));
    namedBy.keySet().removeIf(key -> !isTrackedSlot(key.slot(), now));
  }
}
