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

import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_INTERVAL_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.ANNOUNCE_PEERS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.MAX_PUSH_SHARE;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.MAX_REQUESTS_PER_PEER;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.PUSH_PEERS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.PUSH_PHASE_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_RETRY_DELAY_MILLIS;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_TIMEOUT_MICROS_PER_BYTE;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.REQUEST_TIMEOUT_MILLIS;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker.TopicPeer;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;

/**
 * An aggregate the {@link AggregateTracker} tracks, and its dissemination: pushing, announcing,
 * requesting and serving its chunks. Modelled on {@code Aggregate} of Lighthouse's {@code
 * aggregate.rs}, so that the two can be compared method by method.
 *
 * <p>Confined to the tracker's event thread, like everything the tracker holds. Chunk sets are
 * {@code long} bitmaps, bit {@code i} for chunk {@code i}, as a proof has exactly 64 chunks.
 */
final class TrackedAggregate {
  private static final Logger LOG = LogManager.getLogger();

  static final long NEVER = -1;

  static {
    if (TOTAL_PROOF_CHUNKS != Long.SIZE) {
      throw new IllegalStateException("Chunk bitmaps assume 64 chunks per proof");
    }
  }

  /** Sends a frame about an aggregate; the returned future completes on the event thread. */
  @FunctionalInterface
  interface Sender {
    SafeFuture<Void> send(
        NodeId peer, Bytes objectId, Optional<Bytes> metadata, Optional<Bytes> pieces);
  }

  record Context(
      Sender sender,
      AggregatePieceCodec codec,
      ProofBroadcastSchemas schemas,
      Random random,
      LongSupplier clock,
      AggregateTrackerListener listener) {}

  /**
   * A frame of ours with the header in flight to a peer, and the chunks handed over to it without
   * the header after that frame and before the next one with it.
   */
  private static final class HeaderFrame {
    private final int frame;
    private long relying;

    private HeaderFrame(final int frame) {
      this.frame = frame;
    }
  }

  /** What we have of the header of the aggregate. */
  sealed interface HeaderState permits Unknown, Verifying, Held {}

  /** None. Chunks that arrive without one are dropped, as they cannot be verified. */
  record Unknown() implements HeaderState {}

  /**
   * A header that arrived with a valid chunk is being checked. The pieces that wait for it are in
   * the order they arrived, the first one being the piece the header came with. Their chunks were
   * checked against the header, so that what waits is bounded by the chunks of a proof and the
   * peers, however many pieces arrive: no piece with a valid chunk is dropped.
   *
   * <p>A check runs for as long as it takes. Should its answer never come (lost on the way, or a
   * check that never ends), one more starts once {@link
   * AggregateTracker#HEADER_CHECK_WATCHDOG_MILLIS} passed, and so on, one per period: the answer of
   * any of them counts. A check that comes to nothing (an ignore) leaves the header and what waits
   * with it as they are, and the header is checked again, unless a later check runs: the peers that
   * pushed us the chunks never send them again, nor the header.
   *
   * <p>Not a record: a check's result applies only to the very instance it was started for, as the
   * header may have been rejected and another one taken up meanwhile.
   */
  static final class Verifying implements HeaderState {
    private final NodeId from;
    private final SignedAggregateHeader signedHeader;
    private final List<PendingPiece> pending;
    private boolean checking;
    private int checksStarted;
    private long checkStartedAt = NEVER;
    private long checkAgainAt = NEVER;

    Verifying(
        final NodeId from,
        final SignedAggregateHeader signedHeader,
        final List<PendingPiece> pending) {
      this.from = from;
      this.signedHeader = signedHeader;
      this.pending = pending;
    }

    NodeId from() {
      return from;
    }

    /** A check started at {@code now}: its number. */
    int startCheck(final long now) {
      checking = true;
      checkStartedAt = now;
      checkAgainAt = NEVER;
      return ++checksStarted;
    }

    /** Whether {@code check} is the last one started. */
    boolean isLastCheck(final int check) {
      return check == checksStarted;
    }

    /** The check came to nothing: the header is checked again at {@code at}. */
    void checkAgainAt(final long at) {
      checking = false;
      checkAgainAt = at;
    }

    /** When the next check starts: if one runs, once its answer is overdue. */
    long nextCheckAt() {
      return checking
          ? checkStartedAt + AggregateTracker.HEADER_CHECK_WATCHDOG_MILLIS
          : checkAgainAt;
    }

    SignedAggregateHeader signedHeader() {
      return signedHeader;
    }

    List<PendingPiece> pending() {
      return pending;
    }

    /** The chunk at {@code index} that waits, if a piece brought it. */
    Optional<ProofChunk> waitingChunk(final int index) {
      return pending.stream()
          .map(PendingPiece::chunk)
          .filter(chunk -> chunk.getIndex() == index)
          .findFirst();
    }

    /**
     * Adds a piece of {@code peer} whose chunk is valid. To keep one copy of a chunk that several
     * peers sent, {@code chunk} is the one that {@link #waitingChunk} returns if there is one. Of
     * the headers a peer sent, only the first can come to be checked, so only that one is kept.
     */
    void add(
        final NodeId peer,
        final Optional<SignedAggregateHeader> signedHeader,
        final ProofChunk chunk,
        final long arrivedAt) {
      final boolean keepsHeaderOfPeer =
          pending.stream()
              .anyMatch(piece -> piece.peer().equals(peer) && piece.signedHeader().isPresent());
      pending.add(
          new PendingPiece(
              peer, keepsHeaderOfPeer ? Optional.empty() : signedHeader, chunk, arrivedAt));
    }
  }

  /** A header that passed the checks; the chunks we hold were verified against it. */
  record Held(SignedAggregateHeader signedHeader) implements HeaderState {}

  /**
   * A piece that waits for a header check since its frame arrived, at {@code arrivedAt}. Its chunk
   * is valid if the header is. Its own header, if it brought one, is checked instead of the one
   * being checked, if that one fails.
   */
  record PendingPiece(
      NodeId peer,
      Optional<SignedAggregateHeader> signedHeader,
      ProofChunk chunk,
      long arrivedAt) {}

  static final class ChunkState {
    /** Set once valid: we only keep chunks verified against the header we hold. */
    private ProofChunk chunk;

    /** The peer we last requested the chunk from, while we do not have it. */
    private NodeId requestedFrom;

    private long requestedAt = NEVER;

    /**
     * Our own encodings, also of chunks we received: forwarding a peer's bytes would pass on a
     * compression made bad on purpose.
     */
    private Bytes encoded;

    private Bytes encodedWithHeader;

    /** The number of peers we pushed the chunk to, see {@code PUSH_PEERS}. */
    private int pushes;

    boolean isValid() {
      return chunk != null;
    }

    ProofChunk getChunk() {
      return chunk;
    }
  }

  /** What we know about one peer regarding this aggregate. */
  static final class AggregatePeer {
    private boolean toldUsHave;

    /** The chunks the peer last told us it has, once it told us anything. */
    private long has;

    private long sentTo;
    private long receivedFrom;

    private boolean announcedTo;

    /** The chunks we last told the peer we have, once we told it anything. */
    private long announced;

    /** Chunks pushed to the peer, i.e. sent without it requesting them. */
    private int pushes;

    private boolean banned;

    /** Its place in the order of the rounds of announcements, once a round looked at it. */
    private AnnouncePlace announcePlace;

    /**
     * When it last sent us a chunk without the header while we held none, {@link #NEVER} if it did
     * not since it last subscribed. It takes us to hold the header then, and may leave it out of
     * what it sends next, so it is not asked for {@link #requestTimeout} after that while we hold
     * no header: another peer normally brings the header well within that time.
     *
     * <p>Lighthouse never asks such a peer again while it holds no header. We do once the hold is
     * over: a chunk without the header does not tell a peer that leaves it out for good from a Teku
     * peer whose frame with the header was refused after the chunks queued behind it went through,
     * which sends the header again when asked with an empty {@code have}, see {@link
     * TrackedAggregate#onMetadata}, and may be the only peer that can. A peer that answers without
     * the header again holds itself again, so it is asked at most once per request timeout.
     */
    private long headerlessAt = NEVER;

    /** Whether it is not to be asked at {@code now} while we hold no header. */
    private boolean isHeld(final long now, final long timeout) {
      return headerlessAt != NEVER && now - headerlessAt < timeout;
    }

    /**
     * It announced a non-empty {@code have}, sent us a valid chunk, or a frame of ours with the
     * header was handed to the network for it, as the note counts it and Lighthouse does. A chunk
     * we send it carries the header unless this is set. Undone once every such frame in flight is
     * refused, unless the peer showed it holds the header by then.
     */
    private boolean knowsHeader;

    /**
     * Our frames with the header not known to be written yet, oldest first, none once one is
     * written. Waggle refuses a frame (its queue to the peer being full) only after it was handed
     * over, and the smaller frames handed over after it can still go through: the peer then drops
     * their chunks, unless a frame with the header reached it before them. A refusal is reported
     * before any frame handed over after it is written. A second one is in flight when the peer
     * told us it holds no chunk while the first was.
     */
    private final List<HeaderFrame> headerFrames = new ArrayList<>();

    /** The chunks handed over without the header whose header frame was refused, in flight. */
    private long headerRefused;

    /**
     * Chunks written to the peer without the header, after the frame with it was refused: it may
     * have dropped them, and a request for them is served again. They are not pushed again, as it
     * may hold them, if it got the header from another peer first.
     */
    private long mayHaveDropped;

    /**
     * Chunks whose push to the peer was refused: they are pushed to other peers, as a peer whose
     * sends fail at once would otherwise be the least busy and be chosen again every time.
     */
    private long pushRefused;

    boolean carriesNothing() {
      return sentTo == 0 && receivedFrom == 0 && !toldUsHave && !banned && pushes == 0;
    }

    /** It told us it has chunks, or sent us one: it holds the header, from us or another peer. */
    boolean showedHeader() {
      return (toldUsHave && has != 0) || receivedFrom != 0;
    }

    boolean knows(final int index) {
      return isSet(knownChunks(), index);
    }

    long knownChunks() {
      return sentTo | receivedFrom | (toldUsHave ? has : 0);
    }

    boolean sentUs(final int index) {
      return isSet(receivedFrom, index);
    }

    /**
     * It is known to hold every chunk, as Lighthouse counts it: each one it told us it has, it sent
     * us, or we sent it. A chunk of ours does not count while the peer may have dropped it for want
     * of the header, see {@link #mayHaveDropped}, or will if it is written, see {@link
     * #headerRefused}: it may still request that one from us.
     */
    boolean holdsAll() {
      final long kept = sentTo & ~(mayHaveDropped | headerRefused);
      final long held = kept | receivedFrom | (toldUsHave ? has : 0);
      return Long.bitCount(held) == TOTAL_PROOF_CHUNKS;
    }

    /**
     * Whether the peer is to be told that we have {@code have}: it is not banned, it is news to it,
     * and it does not hold every chunk. What we have is of no use to a peer that holds every chunk,
     * as it has nothing to request from us, so the note lets the announcement to it be omitted. A
     * peer that holds the same chunks as us and no more is still told, or it could push us a chunk
     * we already have.
     */
    boolean needsAnnouncement(final long have) {
      return !banned && !holdsAll() && !(announcedTo && announced == have);
    }

    boolean isBanned() {
      return banned;
    }
  }

  private final AggregateId id;
  private final Bytes objectId;
  private final Context context;
  private final long trackedSince;
  private final ChunkState[] chunks = new ChunkState[TOTAL_PROOF_CHUNKS];
  private final Map<NodeId, AggregatePeer> peers = new HashMap<>();

  private HeaderState header = new Unknown();

  /** The application has the complete aggregate: it gave it to us, or we handed it over. */
  private boolean complete;

  /**
   * Found invalid once complete: its chunks are no longer pushed, announced, requested or served.
   */
  private boolean invalid;

  /**
   * A valid aggregate with its attestation data and committee and all of its attesters is known,
   * which the gossip validation would ignore it for: its chunks are no longer requested. Those we
   * hold are still pushed, announced and served (EIP-8529).
   */
  private boolean superseded;

  /**
   * Whether a peer may be to be told what we have, so that a round of announcements is to be made,
   * see {@link #announce}: what we have changed, a peer subscribed or told us what it has, or the
   * last round left peers for the next one.
   */
  private boolean announcementPending;

  /** When we last made a round of announcements, see {@code ANNOUNCE_INTERVAL}. */
  private long lastAnnounced = NEVER;

  /**
   * Decides the order in which the rounds of announcements take our peers, see {@link
   * #announcePlace}. Keyed with a random seed, so that the order and the peer it starts from differ
   * from one aggregate to the next.
   */
  private final HashFunction announceOrder;

  /**
   * The place of the peer that the last round of announcements took last; the next round goes on
   * behind it. A place in the order of all peers rather than in a list of them, so it holds as
   * peers come and go, and as what we have changes. Null before the first round.
   */
  private AnnouncePlace announceCursor;

  /** When the first chunk a peer sent us became valid, see {@code PUSH_PHASE}. */
  private long firstChunkAt = NEVER;

  /** When to request again, after a request could not be queued for its peer. */
  private long requestRetryAt = NEVER;

  /** The number of frames we handed to the network about the aggregate, which tells them apart. */
  private int frames;

  /** The chunks whose push failed, pushed again at {@code pushRetryAt}. */
  private long pushRetry;

  private long pushRetryAt = NEVER;

  /** The length of the longest chunk we hold, kept by {@link #hold} for {@link #requestTimeout}. */
  private int longestChunkLength;

  private PqMeasurement.WaggleTracking measurement = PqMeasurement.WaggleTracking.NOOP;

  TrackedAggregate(final AggregateId id, final long now, final Context context) {
    this.id = id;
    this.objectId = id.sszSerialize();
    this.context = context;
    this.trackedSince = now;
    this.announceOrder = Hashing.sipHash24(context.random().nextLong(), 0);
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      chunks[i] = new ChunkState();
    }
  }

  static long bit(final int index) {
    return 1L << index;
  }

  static boolean isSet(final long bits, final int index) {
    return (bits & bit(index)) != 0;
  }

  static long fromSsz(final SszBitvector bits) {
    final long[] words = bits.getAsBitSet().toLongArray();
    return words.length == 0 ? 0 : words[0];
  }

  /** The measurement of this aggregate's reception, when another node disseminates it. */
  PqMeasurement.WaggleTracking getMeasurement() {
    return measurement;
  }

  void setMeasurement(final PqMeasurement.WaggleTracking measurement) {
    this.measurement = measurement;
  }

  AggregateId getId() {
    return id;
  }

  HeaderState getHeader() {
    return header;
  }

  void setHeader(final HeaderState header) {
    this.header = header;
  }

  Optional<SignedAggregateHeader> heldHeader() {
    return header instanceof Held(final SignedAggregateHeader signedHeader)
        ? Optional.of(signedHeader)
        : Optional.empty();
  }

  ChunkState chunk(final int index) {
    return chunks[index];
  }

  boolean isComplete() {
    return complete;
  }

  void markComplete() {
    complete = true;
  }

  boolean isInvalid() {
    return invalid;
  }

  void markInvalid() {
    invalid = true;
    announcementPending = false;
  }

  boolean isSuperseded() {
    return superseded;
  }

  void markSuperseded() {
    superseded = true;
  }

  void markAnnouncementPending() {
    announcementPending = !invalid;
  }

  /**
   * Makes a round of announcements pending if {@code peerId} is to be told what we have, see {@link
   * AggregatePeer#needsAnnouncement}: a round that would tell nobody is not worth looking at every
   * peer for.
   */
  void markAnnouncementPendingFor(final NodeId peerId) {
    final long have = have();
    if (invalid || have == 0) {
      return;
    }
    final AggregatePeer aggregatePeer = peers.get(peerId);
    if (aggregatePeer == null || aggregatePeer.needsAnnouncement(have)) {
      announcementPending = true;
    }
  }

  AggregatePeer peer(final NodeId peerId) {
    return peers.computeIfAbsent(peerId, __ -> new AggregatePeer());
  }

  Optional<AggregatePeer> existingPeer(final NodeId peerId) {
    return Optional.ofNullable(peers.get(peerId));
  }

  /**
   * Forgets the peers that are gone and carry nothing we must remember should they come back:
   * nothing sent either way, nothing they told us, no ban and no push.
   */
  void forgetIdlePeersExcept(final Set<NodeId> current) {
    peers
        .entrySet()
        .removeIf(entry -> !current.contains(entry.getKey()) && entry.getValue().carriesNothing());
  }

  void banPeer(final NodeId peerId) {
    peer(peerId).banned = true;
    forgetRequestsTo(peerId);
  }

  /** Marks that the peer sent us the chunk at {@code index}, or forgets it if it was of no use. */
  void setReceivedFrom(final NodeId peerId, final int index, final boolean received) {
    final AggregatePeer aggregatePeer = peer(peerId);
    aggregatePeer.receivedFrom =
        received
            ? aggregatePeer.receivedFrom | bit(index)
            : aggregatePeer.receivedFrom & ~bit(index);
  }

  void clearReceivedFrom(final NodeId peerId) {
    existingPeer(peerId).ifPresent(aggregatePeer -> aggregatePeer.receivedFrom = 0);
  }

  void setKnowsHeader(final NodeId peerId) {
    peer(peerId).knowsHeader = true;
  }

  /**
   * The peer sent us the chunk at {@code index} without the header while we hold none, and we
   * dropped it: the peer is held, see {@link AggregatePeer#headerlessAt}, unless it is banned, as
   * it is not asked anyway. If we requested the chunk of it, the request is forgotten, as answered.
   * Lighthouse leaves it outstanding until it times out; here the chunk is requested of another
   * peer right away, as the peer did answer, and the peer is not counted an unanswered request, see
   * {@link TopicPeer#getUnansweredRequests}.
   */
  void onChunkWithoutHeader(final NodeId peerId, final int index, final long now) {
    final AggregatePeer aggregatePeer = peer(peerId);
    if (aggregatePeer.banned) {
      return;
    }
    aggregatePeer.headerlessAt = now;
    final ChunkState chunk = chunks[index];
    if (!chunk.isValid() && peerId.equals(chunk.requestedFrom)) {
      chunk.requestedFrom = null;
      chunk.requestedAt = NEVER;
    }
  }

  /**
   * The peer may have reconnected, and what we queued for it before may not have reached it: what
   * we announced, and the header. What it knew of us may be gone too, so it may send us the header
   * again, see {@link AggregatePeer#headerlessAt}.
   */
  void onPeerResubscribed(final NodeId peerId) {
    existingPeer(peerId)
        .ifPresent(
            aggregatePeer -> {
              aggregatePeer.announcedTo = false;
              aggregatePeer.knowsHeader = aggregatePeer.showedHeader();
              aggregatePeer.headerFrames.clear();
              aggregatePeer.headerRefused = 0;
              aggregatePeer.pushRefused = 0;
              aggregatePeer.headerlessAt = NEVER;
            });
  }

  long have() {
    long have = 0;
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      if (chunks[i].isValid()) {
        have |= bit(i);
      }
    }
    return have;
  }

  /** Every chunk, if each of them is valid. */
  Optional<List<ProofChunk>> validChunks() {
    final List<ProofChunk> valid = new ArrayList<>(TOTAL_PROOF_CHUNKS);
    for (final ChunkState chunk : chunks) {
      if (!chunk.isValid()) {
        return Optional.empty();
      }
      valid.add(chunk.chunk);
    }
    return Optional.of(valid);
  }

  void forgetRequestsTo(final NodeId peerId) {
    for (final ChunkState chunk : chunks) {
      if (!chunk.isValid() && peerId.equals(chunk.requestedFrom)) {
        chunk.requestedFrom = null;
        chunk.requestedAt = NEVER;
      }
    }
  }

  /**
   * Whether a round of announcements may be made at {@code now}: {@code ANNOUNCE_INTERVAL} after
   * the last one, or right away if there was none. Rounds are never closer to each other, whatever
   * we got in the meantime, also once we have every chunk. Nor further apart: an announcement that
   * failed holds back no round, see {@link #onSendFailed}.
   */
  boolean isAnnouncementDue(final long now) {
    return now >= announcementDueAt();
  }

  private long announcementDueAt() {
    return lastAnnounced == NEVER ? 0 : lastAnnounced + ANNOUNCE_INTERVAL_MILLIS;
  }

  boolean isAnnouncementPendingAndDue(final long now) {
    return announcementPending && isAnnouncementDue(now);
  }

  /**
   * When the tracker is to wake up for this aggregate after {@code now} if nothing else happens,
   * {@link #NEVER} if it need not: to make a round of announcements that is held back, to check a
   * header again, to push chunks again, or to request chunks. The frames that arrived before {@code
   * handledUpTo} are all handled.
   */
  long nextWake(final long now, final long handledUpTo) {
    long wake = NEVER;
    if (announcementPending && !isAnnouncementDue(now)) {
      wake = announcementDueAt();
    }
    if (header instanceof Verifying verifying) {
      wake = earliest(wake, verifying.nextCheckAt());
    }
    if (pushRetry != 0) {
      wake = earliest(wake, pushRetryAt);
    }
    return earliest(wake, nextRequestAt(now, handledUpTo));
  }

  private static long earliest(final long a, final long b) {
    if (a == NEVER) {
      return b;
    }
    return b == NEVER ? a : Math.min(a, b);
  }

  /**
   * Not once we have every chunk, nor if it is invalid or superseded, nor while its header is being
   * checked.
   */
  boolean requestsChunks() {
    return !complete && !invalid && !superseded && !(header instanceof Verifying);
  }

  /**
   * Once {@code REQUEST_DELAY} passed, and from then on whenever a request times out or is to be
   * tried again, or, while we hold no header, a peer is no longer held, see {@link
   * AggregatePeer#headerlessAt}. A chunk whose request timed out and that no peer can be asked for
   * is requested once a peer tells us more, so there is nothing to wake up for. A request whose
   * timeout passed while frames from before it still wait is looked at again after {@code
   * REQUEST_RETRY_DELAY}.
   */
  private long nextRequestAt(final long now, final long handledUpTo) {
    if (!requestsChunks()) {
      return NEVER;
    }
    final long requestAt = trackedSince + REQUEST_DELAY_MILLIS;
    if (now < requestAt) {
      return requestAt;
    }
    final long timeout = requestTimeout();
    long next = NEVER;
    for (final ChunkState chunk : chunks) {
      if (chunk.isValid() || chunk.requestedAt == NEVER) {
        continue;
      }
      final long timesOutAt = chunk.requestedAt + timeout;
      if (timesOutAt > now) {
        next = earliest(next, timesOutAt);
      } else if (timesOutAt > handledUpTo) {
        next = earliest(next, now + REQUEST_RETRY_DELAY_MILLIS);
      }
    }
    if (requestRetryAt > now) {
      next = earliest(next, requestRetryAt);
    }
    if (header instanceof Unknown) {
      // Only for the holds of peers that can be asked once they end
      for (final AggregatePeer aggregatePeer : peers.values()) {
        if (!aggregatePeer.banned
            && aggregatePeer.toldUsHave
            && aggregatePeer.isHeld(now, timeout)) {
          next = earliest(next, aggregatePeer.headerlessAt + timeout);
        }
      }
    }
    return next;
  }

  /**
   * {@code REQUEST_TIMEOUT} plus {@code REQUEST_TIMEOUT_PER_BYTE} for every byte of a chunk. The
   * chunks of a proof are equally long but for the last ones, so, as Lighthouse does, the longest
   * chunk we have stands for all; until we have one, chunks count as empty.
   *
   * <p>The tracker asks after every event, for every aggregate that lacks chunks, so no chunk is
   * read here: reading the bytes of a chunk serializes it.
   */
  long requestTimeout() {
    return REQUEST_TIMEOUT_MILLIS + (REQUEST_TIMEOUT_MICROS_PER_BYTE * longestChunkLength) / 1000;
  }

  /** Keeps the chunk at {@code index}, which is valid and which we did not hold. */
  private void hold(final int index, final ProofChunk chunk) {
    final ChunkState held = chunks[index];
    held.chunk = chunk;
    held.requestedFrom = null;
    held.requestedAt = NEVER;
    longestChunkLength = Math.max(longestChunkLength, chunk.getChunkLength());
  }

  /**
   * Keeps the chunk at {@code index}, which just became valid and which {@code from} sent us, and
   * pushes it on. Returns whether that made the aggregate complete, for the caller to hand it over.
   *
   * <p>As Lighthouse does, the chunk makes up for an unanswered request of its sender, and counts
   * as one of the peer we last requested it of, if that request had timed out and the chunk came
   * from another peer. Not if that peer sent us the chunk too: its piece may have waited for a
   * header check that took longer than the timeout, behind the copy of another peer.
   *
   * <p>The copy is late by {@link #requestTimeout} once the chunk is held, which counts the longest
   * chunk held and so the one that arrived: the timeout {@link #requestMissingChunks} applies from
   * then on, so that both decide alike. Lighthouse's {@code accept_chunk} counts the length of the
   * chunk that arrived, which differs for the shorter last chunk.
   *
   * <p>The request had timed out if the frame of the copy arrived, at {@code arrivedAt}, after its
   * timeout, not if the copy was only handled after it. Frames are handled in the order they
   * arrived, so no answer of the peer we requested the chunk of arrived before the copy: the peer
   * was late if the copy came after the timeout, however far behind the event thread is, and was
   * not if the copy came before, as a tracker that keeps up would have held the chunk by then.
   */
  boolean onChunkValid(
      final int index,
      final ProofChunk chunk,
      final NodeId from,
      final Map<NodeId, TopicPeer> topicPeers,
      final long now,
      final long arrivedAt) {
    final ChunkState local = chunks[index];
    final NodeId requestedFrom = local.requestedFrom;
    final long requestedAt = local.requestedAt;
    hold(index, chunk);
    if (requestedFrom != null
        && !requestedFrom.equals(from)
        && arrivedAt - requestedAt >= requestTimeout()
        && !peer(requestedFrom).sentUs(index)) {
      Optional.ofNullable(topicPeers.get(requestedFrom)).ifPresent(TopicPeer::requestTimedOut);
    }
    Optional.ofNullable(topicPeers.get(from)).ifPresent(TopicPeer::sentNewChunk);
    if (firstChunkAt == NEVER) {
      firstChunkAt = now;
    }
    pushChunks(List.of(index), topicPeers, now);
    markAnnouncementPending();
    if (!complete && validChunks().isPresent()) {
      complete = true;
      return true;
    }
    return false;
  }

  /**
   * Holds every chunk of an aggregate a local aggregator published. Returns the indices that are
   * new to us.
   */
  List<Integer> holdAll(final List<ProofChunk> proofChunks) {
    final List<Integer> added = new ArrayList<>();
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      if (!chunks[i].isValid()) {
        hold(i, proofChunks.get(i));
        added.add(i);
      }
    }
    complete = true;
    return added;
  }

  // ---- Sending ----------------------------------------------------------------------------------

  private Bytes encodedChunk(final int index, final boolean withHeader) {
    final SignedAggregateHeader signedHeader = heldHeader().orElseThrow();
    final ChunkState chunk = chunks[index];
    if (withHeader) {
      if (chunk.encodedWithHeader == null) {
        chunk.encodedWithHeader =
            context
                .codec()
                .encode(
                    context
                        .schemas()
                        .getAggregatePieceSchema()
                        .create(Optional.of(signedHeader), chunk.chunk));
      }
      return chunk.encodedWithHeader;
    }
    if (chunk.encoded == null) {
      chunk.encoded =
          context
              .codec()
              .encode(
                  context
                      .schemas()
                      .getAggregatePieceSchema()
                      .create(Optional.empty(), chunk.chunk));
    }
    return chunk.encoded;
  }

  private Bytes encodedMetadata(final long have, final long request) {
    final var schema = context.schemas().getProofChunkMetadataSchema();
    final var bits = schema.getBitsSchema();
    return schema
        .create(
            bits.wrapBitSet(TOTAL_PROOF_CHUNKS, BitSet.valueOf(new long[] {have})),
            bits.wrapBitSet(TOTAL_PROOF_CHUNKS, BitSet.valueOf(new long[] {request})))
        .sszSerialize();
  }

  /**
   * Sends {@code peerId} a message about the aggregate: the valid chunk at {@code chunkIndex} if
   * not negative, pushed or served as {@code push} says, and our metadata, that we have {@code
   * have} and request {@code request}. Returns whether there was anything to send.
   *
   * <p>The chunk carries the header unless the peer is known to hold it. The metadata is left out
   * if we request nothing and the peer need not be told what we have: it knows that we have {@code
   * have}, it holds every chunk, or it is banned, see {@link AggregatePeer#needsAnnouncement}. A
   * request always carries {@code have}, also to a peer that holds every chunk. A holder of no
   * chunk has nothing to announce, and only sends metadata to request.
   */
  private boolean send(
      final NodeId peerId,
      final long have,
      final long request,
      final int chunkIndex,
      final boolean push) {
    final AggregatePeer aggregatePeer = peer(peerId);
    final boolean withChunk = chunkIndex >= 0;
    final boolean withHeader = withChunk && !aggregatePeer.knowsHeader;
    final boolean announce = request != 0 || (have != 0 && aggregatePeer.needsAnnouncement(have));
    if (!announce && !withChunk) {
      return false;
    }
    final Optional<Bytes> pieces =
        withChunk ? Optional.of(encodedChunk(chunkIndex, withHeader)) : Optional.empty();
    final Optional<Bytes> metadata =
        announce ? Optional.of(encodedMetadata(have, request)) : Optional.empty();

    // Whether the frame tells the peer a have it was not told, taken before we mark it as told: a
    // failure undoes only that
    final boolean tellsNews =
        announce && !(aggregatePeer.announcedTo && aggregatePeer.announced == have);

    final int frame = ++frames;
    if (withChunk) {
      aggregatePeer.sentTo |= bit(chunkIndex);
      aggregatePeer.mayHaveDropped &= ~bit(chunkIndex);
      if (withHeader) {
        aggregatePeer.knowsHeader = true;
        aggregatePeer.headerFrames.add(new HeaderFrame(frame));
      } else if (!aggregatePeer.headerFrames.isEmpty()) {
        aggregatePeer.headerFrames.getLast().relying |= bit(chunkIndex);
      }
    }
    if (announce) {
      aggregatePeer.announcedTo = true;
      aggregatePeer.announced = have;
    }
    context
        .sender()
        .send(peerId, objectId, metadata, pieces)
        .finish(
            () -> onSendWritten(peerId, frame, chunkIndex),
            error -> onSendFailed(peerId, frame, chunkIndex, push, request, tellsNews, error));
    return true;
  }

  /** The stream delivers in order, so the peer has the header before anything we write next. */
  private void onSendWritten(final NodeId peerId, final int frame, final int chunkIndex) {
    if (chunkIndex >= 0) {
      context.listener().onChunkSent();
    }
    final AggregatePeer aggregatePeer = peers.get(peerId);
    if (aggregatePeer == null) {
      return;
    }
    // The peer holds the header before every frame handed over after this one
    if (aggregatePeer.headerFrames.stream().anyMatch(headerFrame -> headerFrame.frame == frame)) {
      aggregatePeer.headerFrames.clear();
    }
    if (chunkIndex >= 0 && isSet(aggregatePeer.headerRefused, chunkIndex)) {
      aggregatePeer.headerRefused &= ~bit(chunkIndex);
      // A peer that holds the header kept it, and serving it again would be a duplicate
      if (!aggregatePeer.showedHeader()) {
        aggregatePeer.mayHaveDropped |= bit(chunkIndex);
      }
    }
  }

  /**
   * The chunks that relied on a refused frame with the header rely on the one before it, if one is
   * still in flight; else no header reached the peer before them, and it dropped them. The peer
   * holds the header as long as a frame with it is in flight, or if it showed us it holds it, from
   * another peer.
   */
  private static void onHeaderFrameFailed(final AggregatePeer aggregatePeer, final int frame) {
    final List<HeaderFrame> headerFrames = aggregatePeer.headerFrames;
    for (int i = 0; i < headerFrames.size(); i++) {
      final HeaderFrame refused = headerFrames.get(i);
      if (refused.frame != frame) {
        continue;
      }
      headerFrames.remove(i);
      if (i > 0) {
        headerFrames.get(i - 1).relying |= refused.relying;
      } else if (!aggregatePeer.showedHeader()) {
        aggregatePeer.headerRefused |= refused.relying;
      }
      if (headerFrames.isEmpty()) {
        aggregatePeer.knowsHeader = aggregatePeer.showedHeader();
      }
      return;
    }
  }

  /**
   * A frame that failed was never queued, so the peer did not get it: what we noted as sent is
   * undone. Requests are tried again after {@code REQUEST_RETRY_DELAY}, as Lighthouse does when a
   * peer's queue is full. A peer whose announcement failed is to be told again, and a round is made
   * pending for it: Lighthouse leaves that to its next news, but a complete aggregate has none, and
   * the note wants every peer told whenever our {@code have} changed since we last told it, unless
   * it holds every chunk. The peer is taken again once the rounds come back to it in turn, and
   * holds back no round: one peer whose queue is full would otherwise slow down the rounds of every
   * other peer of the aggregate.
   *
   * <p>A round is made pending only if the peer is to be told, see {@link
   * AggregatePeer#needsAnnouncement}: its frame told it a {@code have} it had not been told, or it
   * no longer holds every chunk as its frame failed and was not told what we came to have
   * meanwhile. A request that failed to a peer that had been told the {@code have} it carried, that
   * holds every chunk, or that was banned since, leaves nothing to announce, and neither does one
   * that failed while we hold no chunk.
   */
  private void onSendFailed(
      final NodeId peerId,
      final int frame,
      final int chunkIndex,
      final boolean push,
      final long request,
      final boolean toldNews,
      final Throwable error) {
    LOG.debug(
        "Unable to send a message about aggregate {} to {}: {}", id, peerId, error.getMessage());
    final AggregatePeer aggregatePeer = peers.get(peerId);
    if (aggregatePeer == null) {
      return;
    }
    final long now = context.clock().getAsLong();
    final boolean heldAll = aggregatePeer.holdsAll();
    onHeaderFrameFailed(aggregatePeer, frame);
    if (chunkIndex >= 0) {
      aggregatePeer.sentTo &= ~bit(chunkIndex);
      aggregatePeer.headerFrames.forEach(headerFrame -> headerFrame.relying &= ~bit(chunkIndex));
      aggregatePeer.headerRefused &= ~bit(chunkIndex);
    }
    if (push) {
      // Pushed to one peer fewer, the chunk is pushed again, to whichever other peer is least busy
      aggregatePeer.pushes--;
      aggregatePeer.pushRefused |= bit(chunkIndex);
      chunks[chunkIndex].pushes--;
      pushRetry |= bit(chunkIndex);
      pushRetryAt = now + REQUEST_RETRY_DELAY_MILLIS;
    }
    if (toldNews) {
      aggregatePeer.announcedTo = false;
    }
    final long have = have();
    if ((toldNews || heldAll) && have != 0 && aggregatePeer.needsAnnouncement(have)) {
      markAnnouncementPending();
    }
    if (request != 0) {
      context.listener().onChunkRequestsRefused(Long.bitCount(request));
      for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
        if (isSet(request, i) && peerId.equals(chunks[i].requestedFrom)) {
          chunks[i].requestedFrom = null;
          chunks[i].requestedAt = NEVER;
        }
      }
      requestRetryAt = now + REQUEST_RETRY_DELAY_MILLIS;
    }
  }

  // ---- Serving ----------------------------------------------------------------------------------

  /**
   * Handles the metadata of {@code peerId}, which is not banned. Returns the penalty it earns, if
   * any; nothing of a penalised message is used.
   */
  Optional<AggregatePenalty> onMetadata(
      final NodeId peerId,
      final long have,
      final long request,
      final Map<NodeId, TopicPeer> topicPeers) {
    final AggregatePeer aggregatePeer = peer(peerId);
    if (aggregatePeer.toldUsHave && (aggregatePeer.has & ~have) != 0) {
      return Optional.of(AggregatePenalty.LOST_CHUNK);
    }
    aggregatePeer.toldUsHave = true;
    aggregatePeer.has = have;
    // A node holds the header exactly when it holds a chunk. A peer can drop a piece of ours
    // without noting it, as when its check of our header was ignored, and then asks for its first
    // chunk again with an empty have. Chunks we sent it are still not sent again: a request can
    // cross a chunk of ours in flight, and that would be a duplicate
    aggregatePeer.knowsHeader = have != 0;
    if ((request & (have | aggregatePeer.receivedFrom)) != 0) {
      return Optional.of(AggregatePenalty.REQUEST_FOR_HELD_CHUNK);
    }
    if (invalid) {
      return Optional.empty();
    }
    final boolean canSend = topicPeers.containsKey(peerId);
    if (canSend) {
      final long ours = have();
      // Served right away, and never twice
      for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
        if (isSet(request, i)
            && chunks[i].isValid()
            && (!isSet(aggregatePeer.sentTo, i) || isSet(aggregatePeer.mayHaveDropped, i))) {
          send(peerId, ours, 0, i, false);
        }
      }
    }
    // The peer is told what we have, if it does not know yet, by the round of announcements that
    // reaches it in turn, within ceil(P / ANNOUNCE_PEERS) rounds of P peers, unless a chunk we
    // served it brought our metadata along. Not right away: our peers tell us what they have
    // whenever it changes, and answering each of them would announce what we have to more peers
    // than a round may
    if (canSend) {
      markAnnouncementPendingFor(peerId);
    }
    return Optional.empty();
  }

  // ---- Pushing ----------------------------------------------------------------------------------

  /**
   * {@code MAX_PUSH_SHARE} times what each peer would get if our pushes, {@code PUSH_PEERS} per
   * chunk, were spread evenly over them. With few peers this is more than a proof has chunks, and
   * so no limit.
   */
  private static int maxPushesPerPeer(final int peerCount) {
    final int total = TOTAL_PROOF_CHUNKS * PUSH_PEERS * MAX_PUSH_SHARE;
    final int peers = Math.max(1, peerCount);
    return (total + peers - 1) / peers;
  }

  private static final class PushCandidate {
    private final NodeId peerId;
    private int queued;
    private int remainingPushes;

    /**
     * The chunks the peer is known to have or refused to be pushed, and the ones we tried to push
     * to it since.
     */
    private long skip;

    private PushCandidate(
        final NodeId peerId, final int queued, final int remainingPushes, final long skip) {
      this.peerId = peerId;
      this.queued = queued;
      this.remainingPushes = remainingPushes;
      this.skip = skip;
    }
  }

  /**
   * Pushes the valid chunks at {@code indices} to peers not known to have them, until each went to
   * {@code PUSH_PEERS} peers, preferring the peers with the fewest frames in flight. Every chunk is
   * pushed to a first peer before any goes to a second, and the chunks pushed the least go first,
   * in random order among them, as Lighthouse does: a send queue is sent in order, and a proof is
   * of use only once every chunk arrived, so pushing one chunk everywhere before the next would
   * have the last chunk leave last for every peer.
   */
  void pushChunks(
      final List<Integer> indexList, final Map<NodeId, TopicPeer> topicPeers, final long now) {
    if (invalid) {
      return;
    }
    // PUSH_PHASE does not apply to the aggregator, which never had a chunk become valid
    if (firstChunkAt != NEVER && now - firstChunkAt >= PUSH_PHASE_MILLIS) {
      return;
    }
    final List<Integer> indices = new ArrayList<>();
    for (final int index : indexList) {
      if (chunks[index].isValid() && chunks[index].pushes < PUSH_PEERS) {
        indices.add(index);
      }
    }
    if (indices.isEmpty()) {
      return;
    }
    final int maxPushes = maxPushesPerPeer(topicPeers.size());
    final List<PushCandidate> candidates = new ArrayList<>();
    topicPeers.forEach(
        (peerId, topicPeer) -> {
          final AggregatePeer aggregatePeer = peers.get(peerId);
          final int pushed = aggregatePeer == null ? 0 : aggregatePeer.pushes;
          if ((aggregatePeer != null && aggregatePeer.banned) || pushed >= maxPushes) {
            return;
          }
          candidates.add(
              new PushCandidate(
                  peerId,
                  topicPeer.getInFlight(),
                  maxPushes - pushed,
                  aggregatePeer == null
                      ? 0
                      : aggregatePeer.knownChunks() | aggregatePeer.pushRefused));
        });
    if (candidates.isEmpty()) {
      return;
    }
    // Ties between equally busy peers are broken randomly
    Collections.shuffle(candidates, context.random());

    final long have = have();
    for (int round = 0; round < PUSH_PEERS && !indices.isEmpty(); round++) {
      Collections.shuffle(indices, context.random());
      indices.sort(Comparator.comparingInt(index -> chunks[index].pushes));
      // A chunk that cannot be pushed to another peer now cannot be later in this call
      indices.removeIf(index -> !pushChunkToOne(index, candidates, have));
    }
  }

  /** Pushes again the chunks whose push failed, once it is time to. */
  void retryPushes(final Map<NodeId, TopicPeer> topicPeers, final long now) {
    if (pushRetry == 0 || now < pushRetryAt) {
      return;
    }
    final List<Integer> indices = new ArrayList<>();
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      if (isSet(pushRetry, i)) {
        indices.add(i);
      }
    }
    pushRetry = 0;
    pushRetryAt = NEVER;
    pushChunks(indices, topicPeers, now);
  }

  private boolean pushChunkToOne(
      final int index, final List<PushCandidate> candidates, final long have) {
    if (chunks[index].pushes >= PUSH_PEERS) {
      return false;
    }
    PushCandidate chosen = null;
    for (final PushCandidate candidate : candidates) {
      if (candidate.remainingPushes > 0
          && !isSet(candidate.skip, index)
          && (chosen == null || candidate.queued < chosen.queued)) {
        chosen = candidate;
      }
    }
    if (chosen == null) {
      return false;
    }
    chosen.skip |= bit(index);
    send(chosen.peerId, have, 0, index, true);
    chosen.queued++;
    chosen.remainingPushes--;
    peer(chosen.peerId).pushes++;
    chunks[index].pushes++;
    return true;
  }

  // ---- Announcing -------------------------------------------------------------------------------

  /** The place of a peer in the order in which the rounds of announcements take our peers. */
  private record AnnouncePlace(long position, NodeId peerId) implements Comparable<AnnouncePlace> {
    @Override
    public int compareTo(final AnnouncePlace other) {
      final int byPosition = Long.compare(position, other.position);
      return byPosition != 0 ? byPosition : peerId.toBytes().compareTo(other.peerId.toBytes());
    }
  }

  /**
   * The place of {@code peerId} in the order in which the rounds of announcements take our peers,
   * see {@link #announce}. It only depends on the peer and on the seed of the aggregate, so the
   * order is random for each aggregate and the same in every round, whichever peers come and go in
   * the meantime. It is worked out once per peer and kept with it: the rounds run on the event
   * thread, every {@code ANNOUNCE_INTERVAL} for every aggregate with peers left to tell.
   */
  private AnnouncePlace announcePlace(final NodeId peerId, final AggregatePeer aggregatePeer) {
    if (aggregatePeer.announcePlace == null) {
      aggregatePeer.announcePlace =
          new AnnouncePlace(
              announceOrder.hashBytes(peerId.toBytes().toArrayUnsafe()).asLong(), peerId);
    }
    return aggregatePeer.announcePlace;
  }

  /**
   * Makes a round of announcements at {@code now}, which is due, see {@link #isAnnouncementDue}:
   * sends our metadata to up to {@code ANNOUNCE_PEERS} of the peers that are still to be told what
   * we have now. The peers that are left are told by the rounds that follow, {@code
   * ANNOUNCE_INTERVAL} apart, which the round leaves pending.
   *
   * <p>A peer is still to be told unless it was told what we have now, on its own or along with a
   * chunk or a request, or its announcement is omitted, see {@link
   * AggregatePeer#needsAnnouncement}. Only the peers that are told in the round count toward {@code
   * ANNOUNCE_PEERS}: the others take none of its announcements. A peer counts as told once its
   * frame is handed to the network; should the frame fail later, the peer is to be told again, and
   * is taken again once the rounds come back to it, see {@link #onSendFailed}.
   *
   * <p>The peers are taken in turn, in an order that is random for each aggregate, see {@link
   * #announcePlace}, from where the last round stopped. With {@code P} peers, each of them is so
   * told within {@code ceil(P / ANNOUNCE_PEERS)} rounds. What we have changing does not start the
   * order over: if it did, the peers at its end would never be told while chunks keep becoming
   * valid. A round tells its peers what we have by then, so a peer is told once of the chunks that
   * became valid since it was last told.
   *
   * <p>There are no more rounds once no peer is left to be told, until what we have changes or a
   * peer subscribes or tells us what it has. If no peer is to be told, no round is made, and the
   * next one need not wait for the interval to pass.
   */
  void announce(final Map<NodeId, TopicPeer> topicPeers, final long now) {
    announcementPending = false;
    final long have = have();
    // Nothing to announce while we hold no chunk, nor of an invalid aggregate, whose chunks we no
    // longer serve
    if (invalid || have == 0) {
      return;
    }
    final List<AnnouncePlace> untold = new ArrayList<>();
    for (final NodeId peerId : topicPeers.keySet()) {
      // A peer we knew nothing about was told nothing, and is to be told
      final AggregatePeer aggregatePeer = peer(peerId);
      if (aggregatePeer.needsAnnouncement(have)) {
        untold.add(announcePlace(peerId, aggregatePeer));
      }
    }
    if (untold.isEmpty()) {
      return;
    }
    lastAnnounced = now;

    // In turn, from behind the peer that the last round took last
    Collections.sort(untold);
    int start = 0;
    if (announceCursor != null) {
      while (start < untold.size() && untold.get(start).compareTo(announceCursor) <= 0) {
        start++;
      }
    }
    final int told = Math.min(untold.size(), ANNOUNCE_PEERS);
    for (int i = 0; i < told; i++) {
      final AnnouncePlace place = untold.get((start + i) % untold.size());
      announceCursor = place;
      announceTo(place.peerId(), have);
    }
    // The peers that this round left out are told by the next ones
    if (told < untold.size()) {
      markAnnouncementPending();
    }
  }

  /**
   * Tells the peer that we have {@code have}, which is what we have now. Whether the peer is to be
   * told is up to the caller, see {@link #announce}.
   */
  private void announceTo(final NodeId peerId, final long have) {
    send(peerId, have, 0, -1, false);
  }

  // ---- Requesting -------------------------------------------------------------------------------

  private static final class RequestCandidate {
    private final NodeId peerId;
    private final long has;
    private final int unanswered;
    private int outstanding;
    private long request;

    private RequestCandidate(
        final NodeId peerId, final long has, final int unanswered, final int outstanding) {
      this.peerId = peerId;
      this.has = has;
      this.unanswered = unanswered;
      this.outstanding = outstanding;
    }
  }

  /**
   * Requests the chunks we lack from the peers that announced them, once {@code REQUEST_DELAY}
   * passed since we started to track the aggregate. A chunk is requested from one peer, and again
   * once that times out, from another peer if one announced it. No peer gets more than {@code
   * MAX_REQUESTS_PER_PEER} outstanding requests; the chunks the fewest peers have go first. A chunk
   * requested again counts as an unanswered request of the peer it was requested of before, see
   * {@link TopicPeer#getUnansweredRequests}.
   *
   * <p>A request times out once the frames that arrived before its timeout are all handled, which
   * is at {@code handledUpTo}: until then its answer may be one of those that wait.
   *
   * <p>As Lighthouse does, we request the same way while we hold no header, from every peer that
   * announced chunks we lack: the first chunk each of them sends brings the header, so one slow
   * peer does not hold up the aggregate. A peer that sent us a chunk without the header is not
   * asked for a request timeout after that, see {@link AggregatePeer#headerlessAt}, also if it is
   * the only peer that announced chunks we lack. Unlike Lighthouse, which never asks it again while
   * it holds no header, we do once that time passed: a Teku peer sends the header again when asked,
   * and may be the only one that can. While a header is checked nothing is requested, and the
   * pieces that arrive meanwhile wait for its verdict.
   */
  void requestMissingChunks(
      final Map<NodeId, TopicPeer> topicPeers, final long now, final long handledUpTo) {
    if (!requestsChunks() || now - trackedSince < REQUEST_DELAY_MILLIS) {
      return;
    }
    requestRetryAt = NEVER;
    final boolean lacksHeader = header instanceof Unknown;
    final long timeout = requestTimeout();
    final List<Integer> missing = new ArrayList<>();
    long missingBits = 0;
    final Map<NodeId, Integer> outstanding = new HashMap<>();
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final ChunkState chunk = chunks[i];
      if (chunk.isValid()) {
        continue;
      }
      if (chunk.requestedFrom != null && handledUpTo - chunk.requestedAt < timeout) {
        outstanding.merge(chunk.requestedFrom, 1, Integer::sum);
      } else {
        missing.add(i);
        missingBits |= bit(i);
      }
    }
    if (missing.isEmpty()) {
      return;
    }

    final List<RequestCandidate> candidates = new ArrayList<>();
    for (final NodeId peerId : topicPeers.keySet()) {
      final AggregatePeer aggregatePeer = peers.get(peerId);
      // A peer that told us nothing yet has no chunk to ask for
      if (aggregatePeer == null
          || aggregatePeer.banned
          || (lacksHeader && aggregatePeer.isHeld(now, timeout))
          || !aggregatePeer.toldUsHave
          || (aggregatePeer.has & missingBits) == 0) {
        continue;
      }
      candidates.add(
          new RequestCandidate(
              peerId,
              aggregatePeer.has,
              topicPeers.get(peerId).getUnansweredRequests(),
              outstanding.getOrDefault(peerId, 0)));
    }
    if (candidates.stream().allMatch(c -> c.outstanding >= MAX_REQUESTS_PER_PEER)) {
      return;
    }
    // Ties between peers and between chunks are broken randomly
    Collections.shuffle(candidates, context.random());
    Collections.shuffle(missing, context.random());
    // Otherwise a peer that has a rare chunk could be asked for a common one, and have no
    // requests left
    missing.sort(
        Comparator.comparingLong(
            index -> candidates.stream().filter(c -> isSet(c.has, index)).count()));

    for (final int index : missing) {
      final Comparator<RequestCandidate> rank = requestRank(chunks[index].requestedFrom);
      RequestCandidate chosen = null;
      for (final RequestCandidate candidate : candidates) {
        if (candidate.outstanding >= MAX_REQUESTS_PER_PEER || !isSet(candidate.has, index)) {
          continue;
        }
        if (chosen == null || rank.compare(candidate, chosen) < 0) {
          chosen = candidate;
        }
      }
      if (chosen == null) {
        continue;
      }
      chosen.outstanding++;
      chosen.request |= bit(index);
    }

    final long have = have();
    for (final RequestCandidate candidate : candidates) {
      if (candidate.request == 0) {
        continue;
      }
      send(candidate.peerId, have, candidate.request, -1, false);
      IntStream.range(0, TOTAL_PROOF_CHUNKS)
          .filter(i -> isSet(candidate.request, i))
          .forEach(
              i -> {
                context.listener().onChunkRequested(chunks[i].requestedFrom != null);
                // A chunk is only requested again once its previous request timed out
                if (chunks[i].requestedFrom != null) {
                  Optional.ofNullable(topicPeers.get(chunks[i].requestedFrom))
                      .ifPresent(TopicPeer::requestTimedOut);
                }
                chunks[i].requestedFrom = candidate.peerId;
                chunks[i].requestedAt = now;
              });
    }
  }

  /**
   * As Lighthouse ranks them: the peer that let the request of the chunk time out comes last, and
   * the others come by the requests they left unanswered, the fewest first, then by how busy they
   * are.
   */
  private static Comparator<RequestCandidate> requestRank(final NodeId timedOut) {
    return Comparator.<RequestCandidate>comparingInt(
            candidate -> candidate.peerId.equals(timedOut) ? 1 : 0)
        .thenComparingInt(candidate -> candidate.unanswered)
        .thenComparingInt(candidate -> candidate.outstanding);
  }
}
