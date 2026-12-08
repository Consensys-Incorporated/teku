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

package tech.pegasys.teku.statetransition.cl.measurement;

import static tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.closed;
import static tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.missing;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamily;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.pq.PayloadAttestationMessagePq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;

/**
 * The optional vote timing profiles of eth.telemetry/0.6, registry 0.16.0 (spec/cl-ptc.md and
 * spec/cl-attestation.md of github.com/ethDreamer/pq-measurement-spec): the gossip publication and
 * receipt of individual PTC votes ({@code --telemetry-events=cl-ptc}) and of single attestations
 * ({@code cl-attestation}), and the history of this node's attestation subnet subscriptions. Each
 * profile has a context of its own, and measures only the votes of the slot positions its sampling
 * selects ({@code --telemetry-ptc-slots}, {@code --telemetry-attestation-slots}).
 *
 * <p>Off unless {@link #start} is called, in which case every method is a cheap no-op. Hooks never
 * wait on telemetry and never change what the node does.
 */
public final class ClVoteMeasurement {

  private static final Logger LOG = LogManager.getLogger();

  static final String ATTESTATION_SUBSCRIPTION = "eth.cl.attestation_subscription";

  /** Receiver slots a first receipt's key is remembered for, to recognise later duplicates. */
  static final int DEDUP_SLOTS = 4;

  /** The most publications waiting for their result, per profile. */
  static final int MAX_PENDING = 4096;

  /** The most duties served to validator clients remembered, per profile. */
  static final int MAX_DUTIES = 32_768;

  private static final Map<VoteKind, Sampling> CONFIGURED =
      Collections.synchronizedMap(new EnumMap<>(VoteKind.class));
  private static final Map<VoteKind, ServedDuties> SERVED_DUTIES =
      Collections.synchronizedMap(new EnumMap<>(VoteKind.class));
  private static volatile Session ptcSession;
  private static volatile Session attestationSession;

  // Every attestation subnet subscription history, held weakly through its subscriptions
  private static final Set<SubscriptionHistory> HISTORIES =
      Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

  private ClVoteMeasurement() {}

  /** The two kinds of vote, each with its own profile. */
  public enum VoteKind {
    PAYLOAD_ATTESTATION(
        "payload_attestation_message", TelemetryEventFamilies.CL_PTC, 4096, "teku-ptc-duty", "ptc"),
    SINGLE_ATTESTATION(
        "single_attestation",
        TelemetryEventFamilies.CL_ATTESTATION,
        16_384,
        "teku-attester-duty",
        "att");

    private final String value;
    private final TelemetryEventFamily family;
    private final int maxReceipts;
    private final String dutyReference;
    // receipt and publication ids are unique per process: this keeps them apart from the other
    // profile's and the cl family's
    private final String idPrefix;

    VoteKind(
        final String value,
        final TelemetryEventFamily family,
        final int maxReceipts,
        final String dutyReference,
        final String idPrefix) {
      this.value = value;
      this.family = family;
      this.maxReceipts = maxReceipts;
      this.dutyReference = dutyReference;
      this.idPrefix = idPrefix;
    }

    String value() {
      return value;
    }

    public TelemetryEventFamily family() {
      return family;
    }

    int maxReceipts() {
      return maxReceipts;
    }
  }

  /**
   * A gossip topic votes arrive on: {@code payload_attestation_message}, or an attestation subnet's
   * {@code beacon_attestation_<subnet>}.
   */
  public record VoteTopic(VoteKind kind, OptionalInt subnet) {
    private static final String ATTESTATION_TOPIC_PREFIX = "beacon_attestation_";

    public static Optional<VoteTopic> forTopicName(final String topicName) {
      if (topicName.equals("payload_attestation_message")) {
        return Optional.of(new VoteTopic(VoteKind.PAYLOAD_ATTESTATION, OptionalInt.empty()));
      }
      if (topicName.startsWith(ATTESTATION_TOPIC_PREFIX)) {
        try {
          return Optional.of(
              new VoteTopic(
                  VoteKind.SINGLE_ATTESTATION,
                  OptionalInt.of(
                      Integer.parseInt(topicName.substring(ATTESTATION_TOPIC_PREFIX.length())))));
        } catch (final NumberFormatException e) {
          return Optional.empty();
        }
      }
      return Optional.empty();
    }
  }

  /**
   * The slot positions within an epoch whose votes a profile measures, sorted.
   *
   * @param slotsPerEpoch the network's epoch length
   * @param slotPositions the measured positions, at least one
   */
  public record Sampling(int slotsPerEpoch, List<Integer> slotPositions) {

    public Sampling(final int slotsPerEpoch, final List<Integer> slotPositions) {
      this.slotsPerEpoch = slotsPerEpoch;
      this.slotPositions = List.copyOf(slotPositions);
    }

    /**
     * The sampling of a profile: the configured positions, or every slot.
     *
     * @throws IllegalArgumentException for an epoch length no list can describe, or a position
     *     outside the epoch
     */
    public static Sampling of(final int slotsPerEpoch, final Optional<List<Integer>> configured) {
      if (slotsPerEpoch < 1 || slotsPerEpoch > TelemetryEventFamilies.MAX_SLOTS_PER_EPOCH) {
        throw new IllegalArgumentException(
            "Vote slot sampling supports epochs of 1 to "
                + TelemetryEventFamilies.MAX_SLOTS_PER_EPOCH
                + " slots, not "
                + slotsPerEpoch);
      }
      if (configured.isEmpty()) {
        final List<Integer> all = new ArrayList<>();
        for (int position = 0; position < slotsPerEpoch; position++) {
          all.add(position);
        }
        return new Sampling(slotsPerEpoch, all);
      }
      final List<Integer> positions = new ArrayList<>(new LinkedHashSet<>(configured.get()));
      if (positions.isEmpty() || positions.size() != configured.get().size()) {
        throw new IllegalArgumentException("Sampled slot positions must be distinct and nonempty");
      }
      for (final int position : positions) {
        if (position < 0 || position >= slotsPerEpoch) {
          throw new IllegalArgumentException(
              "Slot position " + position + " is not in an epoch of " + slotsPerEpoch + " slots");
        }
      }
      Collections.sort(positions);
      return new Sampling(slotsPerEpoch, positions);
    }

    boolean includes(final UInt64 slot) {
      return slotPositions.contains((int) slot.mod(slotsPerEpoch).longValue());
    }

    Map<String, Object> toData() {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("slots_per_epoch", (long) slotsPerEpoch);
      data.put("slot_positions", slotPositions.stream().map(Integer::longValue).toList());
      return data;
    }
  }

  /**
   * Prepares the profiles selected, with their samplings, before measuring starts: from then on,
   * the duties served to validator clients for measured slots are remembered, as the origin of the
   * votes they come back with.
   */
  public static void configure(final Map<VoteKind, Sampling> samplings) {
    synchronized (CONFIGURED) {
      CONFIGURED.clear();
      CONFIGURED.putAll(samplings);
      SERVED_DUTIES.clear();
      samplings.keySet().forEach(kind -> SERVED_DUTIES.put(kind, new ServedDuties()));
    }
  }

  /**
   * Starts measuring each configured profile whose family is enabled, publishing its context first.
   */
  public static synchronized void start(
      final ClMeasurement.Context context,
      final TelemetryEvents events,
      final ClMeasurementMetrics metrics) {
    stop();
    final Map<VoteKind, Sampling> samplings;
    synchronized (CONFIGURED) {
      samplings = new EnumMap<>(CONFIGURED);
    }
    for (final Map.Entry<VoteKind, Sampling> entry : samplings.entrySet()) {
      final VoteKind kind = entry.getKey();
      if (!events.isEnabled(kind.family().selector())) {
        continue;
      }
      final Session started = new Session(kind, entry.getValue(), events, metrics, context);
      events.publishContext(
          TelemetryEvent.of(
                  ClMeasurement.CONTEXT,
                  started.now().unixNanos(),
                  ClVoteCoverage.contextData(kind, context, started.processId, entry.getValue()))
              .inFamily(kind.family().selector()));
      switch (kind) {
        case PAYLOAD_ATTESTATION -> ptcSession = started;
        case SINGLE_ATTESTATION -> attestationSession = started;
      }
      LOG.info(
          "Exporting {} telemetry events for slot positions {} of each epoch as process {}",
          kind.family().selector(),
          entry.getValue().slotPositions(),
          started.processId);
    }
    if (attestationSession != null) {
      snapshotSubscriptions();
    }
  }

  /** Stops measuring. Open publications are abandoned and counted as lost. */
  public static synchronized void stop() {
    for (final Session current : sessions()) {
      current.abandonPending();
    }
    ptcSession = null;
    attestationSession = null;
  }

  private static Session[] sessions() {
    final Session ptc = ptcSession;
    final Session attestation = attestationSession;
    if (ptc != null && attestation != null) {
      return new Session[] {ptc, attestation};
    }
    if (ptc != null) {
      return new Session[] {ptc};
    }
    return attestation != null ? new Session[] {attestation} : new Session[0];
  }

  public static boolean isEnabled(final VoteKind kind) {
    return session(kind) != null;
  }

  private static Session session(final VoteKind kind) {
    return switch (kind) {
      case PAYLOAD_ATTESTATION -> ptcSession;
      case SINGLE_ATTESTATION -> attestationSession;
    };
  }

  /**
   * Closes publications open too long, and snapshots the attestation subnet subscriptions at the
   * first slot of each epoch; called each slot.
   */
  public static void onSlot(final UInt64 slot) {
    for (final Session current : sessions()) {
      try {
        current.expirePending(current.now());
      } catch (final RuntimeException e) {
        LOG.debug("Could not expire vote publications", e);
      }
    }
    final Session attestation = attestationSession;
    if (attestation != null && attestation.isNewEpoch(slot)) {
      snapshotSubscriptions();
    }
  }

  /**
   * Remembers that this beacon node served a validator client the duty to vote at {@code slot} as
   * {@code validatorIndex}: the vote it then submits is published as the duty's originator.
   */
  public static void dutyServed(final VoteKind kind, final UInt64 slot, final int validatorIndex) {
    final ServedDuties duties = SERVED_DUTIES.get(kind);
    if (duties == null) {
      return;
    }
    final Sampling sampling = CONFIGURED.get(kind);
    if (sampling != null && sampling.includes(slot)) {
      duties.add(slot.longValue(), validatorIndex);
    }
  }

  /** Whether duties of {@code kind} are being remembered, so callers can skip describing them. */
  public static boolean isTrackingDuties(final VoteKind kind) {
    return SERVED_DUTIES.containsKey(kind);
  }

  /**
   * Records the first complete delivery of a gossip message on a vote topic: after jvm-libp2p's
   * seen cache and before decoding. Whether it is measured depends on its vote's slot, so its
   * receipt is recorded once {@link Receipt#decoded} reads it, with this delivery time.
   */
  public static Receipt received(
      final VoteTopic topic,
      final String fullTopic,
      final Bytes4 forkDigest,
      final Bytes gossipId) {
    final Session current = session(topic.kind());
    if (current == null) {
      return Receipt.NOOP;
    }
    try {
      return new Receipt(current, topic, fullTopic, forkDigest, gossipId, current.now());
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a vote receipt", e);
      return Receipt.NOOP;
    }
  }

  /**
   * Records that a complete signed {@code vote} is handed to gossip publication, before its subnet
   * is chosen and it is encoded. Returns the publication to report its route, the library call and
   * the call's result on, or a no-op when its slot isn't measured.
   */
  public static Publication publication(
      final VoteKind kind, final Object vote, final Bytes4 forkDigest) {
    final Session current = session(kind);
    if (current == null) {
      return Publication.NOOP;
    }
    try {
      final TimePoint handoff = current.now();
      current.expirePending(handoff);
      final Optional<Identity> identity = identity(kind, vote);
      if (identity.isEmpty() || !current.sampling.includes(identity.get().slot())) {
        return Publication.NOOP;
      }
      final Publication publication =
          new Publication(
              current,
              kind,
              identity.get().toData(kind, forkDigest, vote),
              current.role(identity.get()),
              current.nextId("pub"),
              handoff);
      current.track(publication, handoff);
      return publication;
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a vote publication", e);
      return Publication.NOOP;
    }
  }

  /**
   * The history of the effective attestation subnet subscriptions of {@code forkDigest}, which
   * {@code subscriptions} report their snapshots and changes to.
   */
  public static SubscriptionHistory subscriptionHistory(
      final Bytes4 forkDigest, final SubnetSubscriptions subscriptions) {
    final SubscriptionHistory history = new SubscriptionHistory(forkDigest, subscriptions);
    HISTORIES.add(history);
    return history;
  }

  private static void snapshotSubscriptions() {
    final List<SubscriptionHistory> current;
    synchronized (HISTORIES) {
      current = new ArrayList<>(HISTORIES);
    }
    for (final SubscriptionHistory history : current) {
      try {
        history.subscriptions.reportSnapshot();
      } catch (final RuntimeException e) {
        LOG.debug("Could not snapshot attestation subnet subscriptions", e);
      }
    }
  }

  /** The decoded identity of a measured vote. */
  record Identity(
      UInt64 slot, UInt64 voterIndex, PayloadAttestationData ptcData, Attestation attestation) {

    Map<String, Object> toData(final VoteKind kind, final Bytes4 forkDigest, final Object vote) {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("kind", kind.value());
      data.put("fork_digest", forkDigest.toHexString());
      data.put("slot", slot.longValue());
      if (kind == VoteKind.PAYLOAD_ATTESTATION) {
        data.put("validator_index", voterIndex.toString());
        data.put("beacon_block_root", ptcData.getBeaconBlockRoot().toHexString());
        data.put("payload_present", ptcData.isPayloadPresent());
        data.put("blob_data_available", ptcData.isBlobDataAvailable());
      } else {
        data.put("beacon_block_root", attestation.getData().getBeaconBlockRoot().toHexString());
        data.put("attester_index", voterIndex.toString());
        data.put("committee_index", attestation.getFirstCommitteeIndex().toString());
      }
      // The whole signed vote's root, signature included; tree-backed, so validation reuses it
      data.put("signed_vote_root", ((SszData) vote).hashTreeRoot().toHexString());
      return data;
    }
  }

  /**
   * The identity of a vote of {@code kind}, or empty for another object, such as a pre-Electra one.
   */
  static Optional<Identity> identity(final VoteKind kind, final Object vote) {
    return switch (kind) {
      case PAYLOAD_ATTESTATION ->
          switch (vote) {
            case PayloadAttestationMessage message ->
                Optional.of(
                    new Identity(
                        message.getData().getSlot(),
                        message.getValidatorIndex(),
                        message.getData(),
                        null));
            case PayloadAttestationMessagePq message ->
                Optional.of(
                    new Identity(
                        message.getData().getSlot(),
                        message.getValidatorIndex(),
                        message.getData(),
                        null));
            default -> Optional.empty();
          };
      case SINGLE_ATTESTATION ->
          vote instanceof Attestation attestation && attestation.isSingleAttestation()
              ? Optional.of(
                  new Identity(
                      attestation.getData().getSlot(),
                      attestation.getValidatorIndexRequired(),
                      null,
                      attestation))
              : Optional.empty();
    };
  }

  /** A first delivery on a vote topic, recorded once its vote is decoded. */
  public static final class Receipt {

    public static final Receipt NOOP = new Receipt(null, null, "", null, Bytes.EMPTY, null);

    private final Session session;
    private final VoteTopic topic;
    private final String fullTopic;
    private final Bytes4 forkDigest;
    private final Bytes gossipId;
    private final TimePoint received;
    private volatile boolean decoded;

    private Receipt(
        final Session session,
        final VoteTopic topic,
        final String fullTopic,
        final Bytes4 forkDigest,
        final Bytes gossipId,
        final TimePoint received) {
      this.session = session;
      this.topic = topic;
      this.fullTopic = fullTopic;
      this.forkDigest = forkDigest;
      this.gossipId = gossipId;
      this.received = received;
    }

    public boolean isRecording() {
      return session != null;
    }

    /**
     * The message decoded to {@code vote}, before it is validated: records the receipt, at the time
     * it was delivered, if the vote's slot is measured and this is its first delivery in the
     * window.
     */
    public void decoded(final Object vote) {
      if (session == null) {
        return;
      }
      decoded = true;
      try {
        session.received(this, vote);
      } catch (final RuntimeException e) {
        LOG.debug("Could not record a vote receipt", e);
      }
    }

    /** The message wasn't decoded, being refused before decoding or failing it. */
    public void notDecoded() {
      if (session != null && !decoded) {
        session.metrics.lost(ClMeasurement.OBJECT_RECEIVED, "not_decoded");
      }
    }
  }

  /** One gossip publication of a signed vote: its handoff, route, publish call and its result. */
  public static final class Publication implements ClMeasurement.Lifecycle {

    public static final Publication NOOP =
        new Publication(null, null, Map.of(), ClMeasurement.Role.UNKNOWN, "", null);

    private final Session session;
    private final VoteKind kind;
    private final Map<String, Object> object;
    private final ClMeasurement.Role role;
    private final String publicationId;
    private final TimePoint handoff;
    private OptionalInt subnet = OptionalInt.empty();
    private TimePoint invoked;
    private boolean finished;

    private Publication(
        final Session session,
        final VoteKind kind,
        final Map<String, Object> object,
        final ClMeasurement.Role role,
        final String publicationId,
        final TimePoint handoff) {
      this.session = session;
      this.kind = kind;
      this.object = object;
      this.role = role;
      this.publicationId = publicationId;
      this.handoff = handoff;
    }

    public boolean isRecording() {
      return session != null;
    }

    /** The attestation's subnet was computed, choosing the topic it is published on. */
    public synchronized void routed(final int subnetId) {
      if (session != null && !finished) {
        subnet = OptionalInt.of(subnetId);
      }
    }

    /** The encoded message is passed to the gossip library's publish call. */
    public synchronized void invoked() {
      if (session != null && !finished) {
        invoked = session.now();
      }
    }

    /**
     * The publish call's result: success, or the contract's reason it failed ({@code duplicate},
     * {@code no_peers} or {@code other}); or a local failure before the call, such as {@code
     * encode_error}, or {@code other} when the subnet couldn't be computed.
     */
    public synchronized void returned(final Optional<String> failureReason) {
      if (session == null || finished) {
        return;
      }
      final TimePoint at = session.now();
      final Map<String, Object> result = new LinkedHashMap<>();
      if (failureReason.isEmpty()) {
        result.put("outcome", "accepted");
      } else if (failureReason.get().equals("duplicate")) {
        result.put("outcome", "duplicate_suppressed");
      } else {
        result.put("outcome", "failed");
      }
      result.put("stage", invoked == null ? "local" : "network");
      result.put("at", at.toData());
      failureReason.ifPresent(reason -> result.put("reason", reason));
      finish(result, at, "resolved");
    }

    /** The publish call hadn't returned when observation ended. */
    @Override
    public synchronized void expire(final TimePoint now) {
      final Map<String, Object> result = new LinkedHashMap<>();
      result.put("outcome", "pending");
      finish(result, now, "expired");
    }

    @Override
    public synchronized void abandon() {
      finished = true;
    }

    private void finish(
        final Map<String, Object> result, final TimePoint closed, final String cause) {
      if (session == null || finished) {
        return;
      }
      finished = true;
      session.untrack(this);
      try {
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("publication", session.ref(publicationId));
        data.put("object_kind", kind.value());
        data.put("object", object);
        // jvm-libp2p computes the published message's id but doesn't return it; the signed vote
        // root identifies the vote instead
        data.put("message", missing("not_exposed"));
        data.put("role", role.role());
        data.put("origin", role.origin());
        data.put("handoff", handoff.toData());
        data.put("invoked", invoked == null ? missing("not_reached") : invoked.toData());
        data.put("result", result);
        data.put("closed", closed(closed, cause));
        if (kind == VoteKind.SINGLE_ATTESTATION) {
          data.put(
              "attestation_subnet",
              subnet.isPresent() ? (Object) (long) subnet.getAsInt() : missing("not_exposed"));
        }
        session.emit(
            ClMeasurement.OBJECT_PUBLICATION,
            closed,
            data,
            result.get("outcome").equals("failed")
                ? Optional.of((String) result.get("reason"))
                : Optional.empty());
      } catch (final RuntimeException e) {
        LOG.debug("Could not record a vote publication", e);
      }
    }
  }

  /**
   * The effective attestation subnet subscriptions of one fork digest, as reported by its {@link
   * SubnetSubscriptions}: a snapshot to start with and at each epoch, and each change since.
   */
  public interface SubnetSubscriptions {
    /**
     * Reports the current effective subnets to the history's {@link SubscriptionHistory#snapshot},
     * under the lock that orders changes to them.
     */
    void reportSnapshot();
  }

  /**
   * The {@code eth.cl.attestation_subscription} stream of one fork digest, numbered consecutively
   * from a snapshot. Its methods are called under the lock of its {@link SubnetSubscriptions}.
   */
  public static final class SubscriptionHistory {
    private final Bytes4 forkDigest;
    private final SubnetSubscriptions subscriptions;
    // The session the sequence numbers belong to: another session starts a new stream
    private Session session;
    private long nextSeq;

    private SubscriptionHistory(final Bytes4 forkDigest, final SubnetSubscriptions subscriptions) {
      this.forkDigest = forkDigest;
      this.subscriptions = subscriptions;
    }

    public boolean isRecording() {
      return attestationSession != null;
    }

    /** The complete effective set of subnets now. */
    @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
    public void snapshot(final Collection<Integer> subnets) {
      final Session current = attestationSession;
      if (current == null) {
        return;
      }
      if (session != current) {
        session = current;
        nextSeq = 0;
      }
      emit(current, "snapshot", subnets);
    }

    /**
     * The node joined ({@code subscribed}) or left a subnet, after which the effective set is
     * {@code effective}. A stream not yet started in this session starts with that set instead.
     */
    @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
    public void changed(
        final boolean subscribed, final int subnet, final Collection<Integer> effective) {
      final Session current = attestationSession;
      if (current == null) {
        return;
      }
      if (session != current) {
        snapshot(effective);
        return;
      }
      emit(current, subscribed ? "subscribe" : "unsubscribe", List.of(subnet));
    }

    private void emit(
        final Session current, final String operation, final Collection<Integer> subnets) {
      try {
        final TimePoint observed = current.now();
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("fork_digest", forkDigest.toHexString());
        data.put("subscription_seq", nextSeq++);
        data.put("operation", operation);
        data.put("subnets", subnets.stream().sorted().map(Integer::longValue).toList());
        data.put("observed", observed.toData());
        current.emit(ATTESTATION_SUBSCRIPTION, observed, data, Optional.empty());
      } catch (final RuntimeException e) {
        LOG.debug("Could not record an attestation subnet subscription", e);
      }
    }
  }

  /** The duties served for measured slots, oldest first, as (slot, validator index) pairs. */
  private static final class ServedDuties {
    private final Set<DutyKey> duties = new LinkedHashSet<>();

    synchronized void add(final long slot, final int validatorIndex) {
      duties.add(new DutyKey(slot, validatorIndex));
      final Iterator<DutyKey> oldest = duties.iterator();
      while (duties.size() > MAX_DUTIES) {
        oldest.next();
        oldest.remove();
      }
    }

    synchronized boolean contains(final long slot, final long validatorIndex) {
      return validatorIndex <= Integer.MAX_VALUE
          && duties.contains(new DutyKey(slot, (int) validatorIndex));
    }
  }

  private record DutyKey(long slot, int validatorIndex) {}

  /**
   * A receipt key's window, from the receiver slot it began in: a receipt, or only suppressing
   * copies.
   */
  private record Observed(long firstSlot, boolean suppressed) {}

  static final class Session {
    private final VoteKind kind;
    private final Sampling sampling;
    private final TelemetryEvents events;
    private final ClMeasurementMetrics metrics;
    private final String processId;
    private final long genesisTimeNanos;
    private final long slotNanos;
    private final AtomicLong nextId = new AtomicLong();
    private final AtomicLong snapshotEpoch = new AtomicLong(-1);
    // observed keys by topic and message id, oldest first
    private final Map<String, Observed> receipts = new LinkedHashMap<>();
    // until this receiver slot, new keys may be copies of a key the full pool lost
    private long incompleteUntilSlot = -1;
    // open publications, oldest first, with when they began on the monotonic clock
    private final Map<Publication, Long> pending = new LinkedHashMap<>();

    private Session(
        final VoteKind kind,
        final Sampling sampling,
        final TelemetryEvents events,
        final ClMeasurementMetrics metrics,
        final ClMeasurement.Context context) {
      this.kind = kind;
      this.sampling = sampling;
      this.events = events;
      this.metrics = metrics;
      this.processId = events.now().processId();
      this.genesisTimeNanos = Duration.ofSeconds(context.genesisTime().longValue()).toNanos();
      this.slotNanos = context.slotDuration().toNanos();
      // the session starts with a snapshot, so the next is due in the next epoch
      snapshotEpoch.set(slotAt(events.now()) / sampling.slotsPerEpoch());
    }

    TimePoint now() {
      return events.now();
    }

    String nextId(final String prefix) {
      return kind.idPrefix + "-" + prefix + "-" + nextId.incrementAndGet();
    }

    Map<String, Object> ref(final String id) {
      final Map<String, Object> ref = new LinkedHashMap<>();
      ref.put("process_id", processId);
      ref.put("id", id);
      return ref;
    }

    void emit(
        final String eventName,
        final TimePoint timestamp,
        final Map<String, Object> data,
        final Optional<String> errorType) {
      try {
        events.emit(
            new TelemetryEvent(eventName, timestamp.unixNanos(), data, errorType)
                .inFamily(kind.family().selector()));
      } catch (final RuntimeException e) {
        LOG.debug("Could not emit a vote telemetry event", e);
      }
    }

    private long slotAt(final TimePoint time) {
      return Math.max(0, (time.unixNanos() - genesisTimeNanos) / slotNanos);
    }

    /** Whether {@code slot} is the first seen of a later epoch than the last snapshot's. */
    boolean isNewEpoch(final UInt64 slot) {
      final long epoch = slot.longValue() / sampling.slotsPerEpoch();
      final long previous = snapshotEpoch.get();
      return epoch > previous && snapshotEpoch.compareAndSet(previous, epoch);
    }

    ClMeasurement.Role role(final Identity identity) {
      final ServedDuties duties = SERVED_DUTIES.get(kind);
      if (duties != null
          && duties.contains(identity.slot().longValue(), identity.voterIndex().longValue())) {
        return ClMeasurement.Role.originator(
            kind.dutyReference
                + "/slot/"
                + identity.slot()
                + "/validator/"
                + identity.voterIndex());
      }
      return ClMeasurement.Role.of("api_submission");
    }

    void received(final Receipt receipt, final Object vote) {
      final Optional<Identity> identity = identity(kind, vote);
      if (identity.isEmpty() || !sampling.includes(identity.get().slot())) {
        return;
      }
      if (!firstReceipt(receipt.fullTopic, receipt.gossipId, slotAt(receipt.received))) {
        return;
      }
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("receipt", ref(nextId("rx")));
      data.put("object_kind", kind.value());
      data.put("message", ClMeasurement.message(receipt.fullTopic, receipt.gossipId));
      data.put("source", "gossip");
      data.put("received", receipt.received.toData());
      data.put("object", identity.get().toData(kind, receipt.forkDigest, vote));
      receipt.topic.subnet().ifPresent(subnet -> data.put("attestation_subnet", (long) subnet));
      emit(ClMeasurement.OBJECT_RECEIVED, receipt.received, data, Optional.empty());
    }

    /**
     * Whether this is the message's first receipt within its window, following the reference {@code
     * observe_delivery} of the spec's {@code cl_lifecycle}: a receipt starts a window of {@link
     * #DEDUP_SLOTS} receiver slots in which copies are duplicates. The topic is part of the key, so
     * a vote delivered on another subnet's topic is received again. When the key pool is full a new
     * key is lost, and until that key's window would have ended, new keys only suppress their
     * copies: one of them might be a copy of the lost one.
     */
    boolean firstReceipt(final String topic, final Bytes gossipId, final long slot) {
      final String key = topic + " " + gossipId.toHexString();
      final String loss;
      synchronized (receipts) {
        final Iterator<Observed> oldest = receipts.values().iterator();
        while (oldest.hasNext()) {
          if (oldest.next().firstSlot() + DEDUP_SLOTS > slot) {
            break;
          }
          oldest.remove();
        }
        Observed prior = receipts.get(key);
        if (prior != null && prior.firstSlot() + DEDUP_SLOTS <= slot) {
          // expired, though behind a key still in its window
          receipts.remove(key);
          prior = null;
        }
        if (prior != null && !prior.suppressed()) {
          return false;
        }
        if (prior == null && receipts.size() >= kind.maxReceipts()) {
          incompleteUntilSlot = Math.max(incompleteUntilSlot, slot + DEDUP_SLOTS);
          loss = "key_pool_full";
        } else if (prior != null || slot < incompleteUntilSlot) {
          receipts.remove(key);
          receipts.put(key, new Observed(slot, true));
          loss = prior == null ? "incomplete_window" : null;
        } else {
          receipts.put(key, new Observed(slot, false));
          return true;
        }
      }
      if (loss != null) {
        metrics.lost(ClMeasurement.OBJECT_RECEIVED, loss);
      }
      return false;
    }

    void track(final Publication publication, final TimePoint since) {
      final List<Publication> evicted = new ArrayList<>();
      synchronized (pending) {
        pending.put(publication, since.monoNanos());
        final Iterator<Publication> oldest = pending.keySet().iterator();
        while (pending.size() > MAX_PENDING) {
          evicted.add(oldest.next());
          oldest.remove();
        }
      }
      evicted.forEach(
          evictedPublication -> {
            evictedPublication.abandon();
            metrics.lost(ClMeasurement.OBJECT_PUBLICATION, "summary_eviction");
          });
    }

    void untrack(final Publication publication) {
      synchronized (pending) {
        pending.remove(publication);
      }
    }

    void expirePending(final TimePoint now) {
      final long timeoutNanos = ClMeasurement.SUMMARY_TIMEOUT_SLOTS * slotNanos;
      final List<Publication> expired = new ArrayList<>();
      synchronized (pending) {
        final Iterator<Map.Entry<Publication, Long>> oldest = pending.entrySet().iterator();
        while (oldest.hasNext()) {
          final Map.Entry<Publication, Long> entry = oldest.next();
          if (now.monoNanos() - entry.getValue() < timeoutNanos) {
            break;
          }
          expired.add(entry.getKey());
          oldest.remove();
        }
      }
      expired.forEach(publication -> publication.expire(now));
    }

    void abandonPending() {
      final List<Publication> abandoned;
      synchronized (pending) {
        abandoned = new ArrayList<>(pending.keySet());
        pending.clear();
      }
      abandoned.forEach(
          publication -> {
            publication.abandon();
            metrics.lost(ClMeasurement.OBJECT_PUBLICATION, "shutdown");
          });
    }
  }
}
