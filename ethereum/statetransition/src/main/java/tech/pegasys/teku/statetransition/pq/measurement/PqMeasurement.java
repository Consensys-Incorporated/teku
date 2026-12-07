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

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.pq.timing.PqTiming;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * The PQ measurement events of eth.telemetry/0.6 (github.com/ethDreamer/pq-measurement-spec):
 * aggregate receipt, validation, pool insertion and publication, and committee proving and proof
 * merging. Exported through {@link TelemetryEvents} when {@code --telemetry-events=pq} is given.
 *
 * <p>Off unless {@link #start} is called, in which case every method is a cheap no-op. The session
 * is process-wide, like {@link PqTiming}, because the events come from gossip handlers, the
 * attestation pool and block production.
 */
public final class PqMeasurement {

  private static final Logger LOG = LogManager.getLogger();

  public static final String FAMILY = TelemetryEventFamilies.PQ.selector();

  static final String CONTEXT = "pq.context";
  static final String AGGREGATE_RECEIVED = "pq.aggregate_received";
  static final String AGGREGATE_RECEIVE_INCOMPLETE = "pq.aggregate_receive_incomplete";
  static final String AGGREGATE_PROCESSED = "pq.aggregate_processed";
  static final String AGGREGATE_PUBLICATION = "pq.aggregate_publication";
  static final String OPERATION_ADMITTED = "pq.operation_admitted";

  /** The scheduling layer the operations' concurrency snapshots count. */
  static final String OPERATION_POOL = "teku-pq-backend-calls";

  /** The most aggregate proofs remembered for their publication's operation reference. */
  static final int MAX_AGGREGATE_OPERATIONS = 256;

  static final String OPERATION_COMPLETED = "pq.operation_completed";

  /** The most aggregation bits a record carries; longer bitlists are marked limit_exceeded. */
  static final int MAX_AGGREGATION_BITS = 2048;

  /** How long an accepted aggregate's record waits for the pool to keep it. */
  static final long POOL_WAIT_NANOS = Duration.ofSeconds(24).toNanos();

  /** At most this many accepted aggregates wait for the pool; older ones are given up on. */
  static final int MAX_AWAITING_POOL = 1024;

  /** Proposal sequences more than this many slots old are forgotten. */
  private static final int SEQUENCE_SLOTS = 64;

  /** The processing outcomes that carry error.type. */
  private static final Set<String> PROCESSING_FAILURES =
      Set.of("rejected", "error", "dropped", "decode_error");

  /** The transport aggregates are disseminated by. */
  static final String GOSSIPSUB = "gossipsub";

  static final String WAGGLE = "waggle";

  /** The chunks a proof travels in over Waggle: woof_all_64_v1 has an offset for each. */
  static final int WAGGLE_PIECES = 64;

  /** The woof_all_64_v1 offset of a chunk the tracker never kept. */
  static final long PIECE_NEVER_KEPT = 4_294_967_295L;

  /**
   * The most publications waiting for their payload's first send to a peer; older ones are no
   * longer matched.
   */
  static final int MAX_AWAITING_DISPATCH = 64;

  /** What the hooks measure, as the context record describes them. */
  static final Map<String, Object> HOOKS = hooks(false);

  /** What the hooks measure when aggregates travel over Waggle. */
  static final Map<String, Object> WAGGLE_HOOKS = hooks(true);

  /** The aggregate transports' identity rules and hooks, as the context record describes them. */
  static final Map<String, Object> AGGREGATE_TRANSPORTS = aggregateTransports();

  private static volatile Session session;

  private PqMeasurement() {}

  /**
   * What the context record says about the chain, this client and its prover.
   *
   * @param hardwareRef the deployment's record of this node's CPU, CPU allocation, memory limit and
   *     execution environment, if the operator names one
   * @param waggle how aggregates are disseminated over Waggle, when they travel over it in place of
   *     gossipsub
   */
  public record Context(
      String network,
      Bytes32 genesisValidatorsRoot,
      UInt64 genesisTime,
      Duration slotDuration,
      String clientVersion,
      Optional<String> proverRevision,
      Optional<Integer> proverThreads,
      Optional<String> hardwareRef,
      Map<String, Object> proofParameters,
      Optional<WagglePolicy> waggle) {

    /** A context whose aggregates travel over gossipsub. */
    public Context(
        final String network,
        final Bytes32 genesisValidatorsRoot,
        final UInt64 genesisTime,
        final Duration slotDuration,
        final String clientVersion,
        final Optional<String> proverRevision,
        final Optional<Integer> proverThreads,
        final Optional<String> hardwareRef,
        final Map<String, Object> proofParameters) {
      this(
          network,
          genesisValidatorsRoot,
          genesisTime,
          slotDuration,
          clientVersion,
          proverRevision,
          proverThreads,
          hardwareRef,
          proofParameters,
          Optional.empty());
    }

    /** A context whose prover's proof parameters are unavailable. */
    public Context(
        final String network,
        final Bytes32 genesisValidatorsRoot,
        final UInt64 genesisTime,
        final Duration slotDuration,
        final String clientVersion,
        final Optional<String> proverRevision,
        final Optional<Integer> proverThreads,
        final Optional<String> hardwareRef) {
      this(
          network,
          genesisValidatorsRoot,
          genesisTime,
          slotDuration,
          clientVersion,
          proverRevision,
          proverThreads,
          hardwareRef,
          Map.of());
    }
  }

  /**
   * How this node disseminates aggregates over Waggle: for how long it pushes on the chunks it
   * receives, and how long it waits before requesting the ones it misses.
   */
  public record WagglePolicy(long pushPhaseMillis, long requestDelayMillis) {}

  /**
   * An aggregate's decoded vote: what the message claims, not that it is valid.
   *
   * @param committeeIndex empty when the committee bits don't select exactly one committee
   * @param aggregationBits the canonical SSZ bitlist, including its delimiter
   */
  public record Vote(
      UInt64 slot,
      Optional<UInt64> committeeIndex,
      Bytes32 attestationDataRoot,
      int signers,
      int bitLength,
      Bytes aggregationBits) {

    /** The vote of a decoded aggregate, whatever its validity. */
    public static Vote of(final Attestation aggregate) {
      final SszBitlist bits = aggregate.getAggregationBits();
      final Optional<UInt64> committeeIndex =
          aggregate
              .getCommitteeBits()
              .map(
                  committeeBits ->
                      committeeBits.getBitCount() == 1
                          ? Optional.of(firstCommittee(committeeBits))
                          : Optional.<UInt64>empty())
              .orElseGet(() -> Optional.of(aggregate.getData().getIndex()));
      return new Vote(
          aggregate.getData().getSlot(),
          committeeIndex,
          aggregate.getData().hashTreeRoot(),
          bits.getBitCount(),
          bits.size(),
          bits.size() > MAX_AGGREGATION_BITS ? Bytes.EMPTY : bits.sszSerialize());
    }

    private static UInt64 firstCommittee(final SszBitvector committeeBits) {
      return UInt64.valueOf(committeeBits.streamAllSetBits().findFirst().orElseThrow());
    }

    Map<String, Object> toData(final Map<String, Object> committee) {
      final Map<String, Object> vote = new LinkedHashMap<>();
      vote.put("slot", slot.longValue());
      vote.put(
          "committee_index",
          committeeIndex.<Object>map(UInt64::longValue).orElse(missing("invalid_committee_bits")));
      vote.put("attestation_data_root", attestationDataRoot.toHexString());
      vote.put("signers", (long) signers);
      final Map<String, Object> bits = new LinkedHashMap<>();
      bits.put("bit_length", (long) bitLength);
      if (bitLength > MAX_AGGREGATION_BITS) {
        bits.put("missing", "limit_exceeded");
      } else {
        bits.put("ssz", aggregationBits.toHexString());
      }
      vote.put("aggregation_bits", bits);
      vote.put("committee", committee);
      return vote;
    }
  }

  /**
   * An aggregate's uncompressed SSZ, compressed gossip payload and proof sizes. A negative size is
   * not exposed.
   */
  public record Sizes(int sszBytes, int compressedPayloadBytes, int proofBytes) {

    /** Of an aggregate that travels over Waggle, in chunks: no gossip object or payload exists. */
    public static Sizes ofWaggle(final int proofBytes) {
      return new Sizes(-1, -1, proofBytes);
    }

    Map<String, Object> toData() {
      final Map<String, Object> sizes = new LinkedHashMap<>();
      sizes.put("ssz_bytes", toData(sszBytes));
      sizes.put("compressed_payload_bytes", toData(compressedPayloadBytes));
      sizes.put("proof_bytes", toData(proofBytes));
      return sizes;
    }

    private static Object toData(final int bytes) {
      return bytes < 0 ? missing("not_exposed") : (Object) (long) bytes;
    }
  }

  /** A timing point: captured, or the reason there is none. */
  sealed interface Point permits Time, Missing {}

  /** A captured time: UTC and the telemetry process's monotonic nanoseconds. */
  record Time(long unixNanos, long monoNanos) implements Point {}

  enum Missing implements Point {
    NOT_REACHED("not_reached"),
    NOT_EXPOSED("not_exposed"),
    NOT_APPLICABLE("not_applicable");

    private final String value;

    Missing(final String value) {
      this.value = value;
    }
  }

  /** Starts measuring, publishing the context record first, if the pq family is enabled. */
  public static void start(
      final Context context, final TelemetryEvents events, final PqMeasurementMetrics metrics) {
    start(context, events, metrics, System::nanoTime);
  }

  static synchronized void start(
      final Context context,
      final TelemetryEvents events,
      final PqMeasurementMetrics metrics,
      final LongSupplier nanoTime) {
    stop();
    if (!events.isEnabled(FAMILY)) {
      return;
    }
    final Session started = new Session(events, metrics, nanoTime);
    events.publishContext(
        TelemetryEvent.of(CONTEXT, started.now().unixNanos(), contextData(context)));
    session = started;
    LOG.info("Exporting PQ measurement events as process {}", started.processId);
  }

  /** Gives up on aggregates still waiting for the pool. */
  public static synchronized void stop() {
    final Session current = session;
    session = null;
    if (current != null) {
      // completed traffic windows are flushed; the unfinished one stays unknown
      current.traffic().advance(current, current.now().monoNanos());
      current.flushAwaitingPool(true);
    }
  }

  public static boolean isEnabled() {
    return session != null;
  }

  /** The current session, or null when not measuring. */
  static Session currentSession() {
    return session;
  }

  /** Records an aggregate's first delivery to this node. Nothing is decoded yet. */
  public static AggregateAttempt aggregateReceived(final String topic, final Bytes gossipId) {
    final Session current = session;
    if (current == null) {
      return AggregateAttempt.NOOP;
    }
    current.flushAwaitingPool(false);
    final AggregateAttempt attempt =
        new AggregateAttempt(current, message(topic, gossipId), current.nextId("rx"));
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("message", attempt.message);
    data.put("attempt", current.ref(attempt.id));
    data.put("received", current.toData(attempt.received));
    current.emit(AGGREGATE_RECEIVED, attempt.received, data, Optional.empty());
    return attempt;
  }

  /**
   * Validation of the received aggregate {@code message} passed its cheap gates, and its expensive
   * phase starts now: the state checks and cryptography. A message no attempt is recorded for, such
   * as a local aggregate, is ignored.
   */
  public static void aggregateValidationStarted(final Object message) {
    final Session current = session;
    if (current != null) {
      current.withAttempt(message, AggregateAttempt::validationStarted);
    }
  }

  /**
   * Validation of the received aggregate {@code message} returned {@code result}, before the result
   * is acted on: an accepted aggregate goes to the pool next. A message no attempt is recorded for,
   * such as a local aggregate, is ignored.
   */
  public static void aggregateValidated(
      final Object message, final InternalValidationResult result) {
    final Session current = session;
    if (current != null) {
      current.withAttempt(message, attempt -> attempt.validated(outcome(result)));
    }
  }

  /** The contract's validation outcome of a validation result. */
  public static String outcome(final InternalValidationResult result) {
    return switch (result.code()) {
      case ACCEPT -> "accepted";
      case REJECT -> "rejected";
      case IGNORE -> "ignored";
      case SAVE_FOR_FUTURE -> "deferred";
    };
  }

  /** Validation of the received aggregate {@code message} had no state to check it against. */
  public static void aggregateStateMissing(final Object message) {
    final Session current = session;
    if (current != null) {
      current.withAttempt(message, attempt -> attempt.committee(missing("missing_state")));
    }
  }

  /**
   * Validation of the received aggregate {@code message} read its committee, of {@code members}
   * validators, from the state it validates against.
   */
  public static void aggregateCommittee(final Object message, final int members) {
    final Session current = session;
    if (current != null) {
      final Map<String, Object> committee = new LinkedHashMap<>();
      committee.put("members", (long) members);
      // Hashing the whole state only for this isn't allowed, and its root isn't kept
      committee.put("state_root", missing("not_exposed"));
      current.withAttempt(message, attempt -> attempt.committee(committee));
    }
  }

  /**
   * Runs the verification of the received aggregate {@code message}'s proof, timing it as its
   * record's {@code proof_verify_ns}.
   */
  public static <T> T timeAggregateProofVerification(
      final Object message, final Supplier<T> verification) {
    final Session current = session;
    if (current == null) {
      return verification.get();
    }
    final long start = current.nanoTime.getAsLong();
    try {
      return verification.get();
    } finally {
      final long nanos = current.nanoTime.getAsLong() - start;
      current.withAttempt(message, attempt -> attempt.proofVerified(nanos));
    }
  }

  /**
   * Completes the record of the received aggregate {@code message} that validation accepted, now
   * the pool has kept it or not. A message no attempt waits for, such as a local aggregate, is
   * ignored.
   *
   * @param kept the attesters it adds, 0 when kept aggregates already include them all
   * @param insertable false when the pool can't keep it, e.g. without its proof
   */
  public static void aggregatePooled(
      final Object message, final boolean insertable, final int kept) {
    final Session current = session;
    if (current != null) {
      current.pooled(
          message,
          !insertable ? "not_inserted" : kept > 0 ? "inserted" : "already_available",
          insertable ? Optional.empty() : Optional.of("other"));
    }
  }

  /**
   * The gossip message of the received aggregate {@code message}, decoded from it and not yet
   * pooled, to refer to it from the proposals that reuse its proof.
   */
  public static Optional<Map<String, Object>> receivedMessage(final Object message) {
    final Session current = session;
    if (current == null) {
      return Optional.empty();
    }
    final List<Map<String, Object>> found = new ArrayList<>(1);
    current.withAttempt(message, attempt -> found.add(attempt.message));
    return found.stream().findFirst();
  }

  /**
   * Records requesting the publication of a local aggregate, immediately before the gossip publish
   * call.
   */
  public static Publication publication(
      final String topic, final Bytes gossipId, final Vote vote, final Sizes sizes) {
    return publication(topic, gossipId, vote, sizes, Handoff.NOOP, Optional.empty());
  }

  /**
   * Records requesting the publication of a local aggregate, immediately before the gossip publish
   * call, after it was handed to publication at {@code handoff}, and with its {@code proof}, to
   * refer to the backend call that proved it.
   */
  public static Publication publication(
      final String topic,
      final Bytes gossipId,
      final Vote vote,
      final Sizes sizes,
      final Handoff handoff,
      final Optional<Bytes> proof) {
    return publication(topic, gossipId, vote, sizes, handoff, proof, Optional.empty());
  }

  /**
   * Records requesting the publication of a local aggregate, immediately before the gossip publish
   * call, after it was handed to publication at {@code handoff}, and with its {@code proof}, to
   * refer to the backend call that proved it.
   *
   * @param payload the encoded payload it publishes, to see it first sent to a peer ({@link
   *     #payloadSent}); without it, that send isn't exposed
   */
  public static Publication publication(
      final String topic,
      final Bytes gossipId,
      final Vote vote,
      final Sizes sizes,
      final Handoff handoff,
      final Optional<Bytes> proof,
      final Optional<Bytes> payload) {
    final Session current = session;
    if (current == null) {
      return Publication.NOOP;
    }
    final Publication publication =
        new Publication(
            current,
            message(topic, gossipId),
            vote,
            Optional.of(sizes),
            current.nextId("pub"),
            Optional.of(current.now()),
            handoff.time(),
            proof.flatMap(current::aggregateOperation));
    payload.ifPresent(encoded -> current.awaitDispatch(topic, encoded, publication));
    return publication;
  }

  /**
   * Records that this node starts to track an aggregate another node disseminates over Waggle on
   * {@code topic}, as a peer named it. Nothing of it is checked yet.
   */
  public static WaggleTracking waggleTracking(
      final String topic,
      final UInt64 slot,
      final UInt64 aggregatorIndex,
      final Bytes32 headerRoot) {
    final Session current = session;
    if (current == null) {
      return WaggleTracking.NOOP;
    }
    return new WaggleTracking(
        current, waggleMessage(topic, slot, aggregatorIndex, headerRoot), current.nextId("trk"));
  }

  /**
   * Records requesting the publication of a local aggregate over Waggle on {@code topic},
   * immediately before it is given to the tracker that disseminates it, after it was handed to
   * publication at {@code handoff}. Its first send to a peer is watched for.
   */
  public static Publication wagglePublication(
      final String topic,
      final UInt64 aggregatorIndex,
      final Bytes32 headerRoot,
      final Vote vote,
      final Bytes proof,
      final Handoff handoff) {
    final Session current = session;
    if (current == null) {
      return Publication.NOOP;
    }
    final Publication publication =
        new Publication(
            current,
            waggleMessage(topic, vote.slot(), aggregatorIndex, headerRoot),
            vote,
            Optional.of(Sizes.ofWaggle(proof.size())),
            current.nextId("pub"),
            Optional.of(current.now()),
            handoff.time(),
            current.aggregateOperation(proof));
    publication.awaitingDispatch();
    return publication;
  }

  /**
   * Whether a local aggregate's publication waits for its payload's first send to a peer, so the
   * gossip router's outbound RPCs are worth matching against it.
   */
  public static boolean awaitsDispatch() {
    final Session current = session;
    return current != null && current.awaitsDispatch();
  }

  /**
   * Whether a local aggregate publication on {@code topic} whose payload is {@code size} bytes is
   * waiting for its first send, so that the gossip router's write of such a payload needs
   * comparing.
   */
  public static boolean awaitsDispatch(final String topic, final int size) {
    final Session current = session;
    return current != null && current.awaitsDispatch(topic, size);
  }

  /**
   * The gossip router writes an RPC carrying {@code payload}, published on {@code topic}, to a
   * peer's stream now. The first such write of a local aggregate's payload is its publication's
   * origin dispatch.
   */
  public static void payloadSent(final String topic, final Bytes payload) {
    final Session current = session;
    if (current != null) {
      current.dispatched(topic, payload);
    }
  }

  /**
   * Records a local aggregate's publication failing before the publish call because it couldn't be
   * encoded, so no gossip message was created.
   */
  public static void encodeFailed(
      final String topic, final Vote vote, final Handoff handoff, final Optional<Bytes> proof) {
    final Session current = session;
    if (current == null) {
      return;
    }
    final Map<String, Object> message = new LinkedHashMap<>();
    message.put("topic", topic);
    message.put("transport", GOSSIPSUB);
    message.put("missing", "not_created");
    new Publication(
            current,
            message,
            vote,
            Optional.empty(),
            current.nextId("pub"),
            Optional.empty(),
            // a local failure needs its handoff, which predates measuring if it isn't known
            Optional.of(handoff.time().orElseGet(current::now)),
            proof.flatMap(current::aggregateOperation))
        .returned(Optional.of("encode_error"));
  }

  /** When a local aggregate is handed to publication, before it's encoded. */
  public record Handoff(Optional<Time> time) {
    static final Handoff NOOP = new Handoff(Optional.empty());
  }

  /** Now, as a local aggregate is handed to publication. */
  public static Handoff handoff() {
    final Session current = session;
    return current == null ? Handoff.NOOP : new Handoff(Optional.of(current.now()));
  }

  /**
   * The committee aggregate whose proof is {@code proof} was proved by {@code operation}, so its
   * publication can refer to that backend call.
   */
  public static void aggregateProved(final Bytes proof, final Operation operation) {
    final Session current = session;
    if (current != null) {
      operation.id().ifPresent(id -> current.rememberAggregateOperation(proof, id));
    }
  }

  /**
   * A proof merge plan for a block at {@code proposalSlot}: one block proof's committee proofs and
   * the merge of them.
   */
  public static Plan plan(final UInt64 proposalSlot) {
    final Session current = session;
    if (current == null) {
      return Plan.NOOP;
    }
    return new Plan(current, proposalSlot, current.nextId("plan"));
  }

  /**
   * Admits a proving or merging backend call, recording when its inputs were fixed. {@code
   * workload} is only called while measuring. Experiments prove what no duty asks for, outside
   * production measurements, so they aren't recorded.
   */
  public static Operation operation(final Supplier<Workload> workload) {
    final Session current = session;
    if (current == null || PqTiming.isInExperiment()) {
      return Operation.NOOP;
    }
    final Time queued = current.now();
    final Operation operation =
        new Operation(
            current, current.nextId("op"), workload.get(), queued, current.admitOperation(queued));
    current.emit(
        OPERATION_ADMITTED,
        operation.queued,
        operation.identity(new LinkedHashMap<>()),
        Optional.empty());
    return operation;
  }

  private static Map<String, Object> message(final String topic, final Bytes gossipId) {
    final Map<String, Object> message = new LinkedHashMap<>();
    message.put("topic", topic);
    message.put("transport", GOSSIPSUB);
    message.put("gossip_message_id", gossipId.toHexString());
    return message;
  }

  private static Map<String, Object> waggleMessage(
      final String topic,
      final UInt64 slot,
      final UInt64 aggregatorIndex,
      final Bytes32 headerRoot) {
    final Map<String, Object> message = new LinkedHashMap<>();
    message.put("topic", topic);
    message.put("transport", WAGGLE);
    message.put("slot", slot.longValue());
    message.put("aggregator_index", aggregatorIndex.longValue());
    message.put("woof_header_root", headerRoot.toHexString());
    return message;
  }

  static Map<String, Object> missing(final String reason) {
    return Map.of("missing", reason);
  }

  /** The error.type of a failure outcome: its reason, or the outcome when the reason is none. */
  static Optional<String> errorType(
      final boolean failure, final String reason, final String outcome) {
    return failure ? Optional.of(reason.equals("none") ? outcome : reason) : Optional.empty();
  }

  private static Map<String, Object> contextData(final Context context) {
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("network", context.network());
    data.put("genesis_root", context.genesisValidatorsRoot().toHexString());
    data.put("genesis_unix_ns", context.genesisTime().times(1_000_000_000L).toString());
    data.put("slot_ns", Long.toString(context.slotDuration().toNanos()));
    data.put("client_commit", context.clientVersion());
    context.proverRevision().ifPresent(revision -> data.put("prover_revision", revision));
    context
        .proverThreads()
        .ifPresent(threads -> data.put("effective_prover_threads", (long) threads));
    if (!context.proofParameters().isEmpty()) {
      data.put("proof_parameters", new LinkedHashMap<>(context.proofParameters()));
    }
    data.put(
        "hardware_ref",
        context
            .hardwareRef()
            .orElse(
                "unavailable: CPU model, CPU allocation, quota and affinity, memory limit and"
                    + " execution environment; the deployment must supply host metadata"));
    // The deployment maps the eth.node.id resource attribute to the node's host, Prometheus and
    // Xatu selectors
    data.put("metrics_node_ref", "deployment mapping of this process's eth.node.id");
    data.put(
        "schedule_ref",
        "network config "
            + context.network()
            + ": staggered aggregation cutoffs and aggregate due times by aggregator position."
            + " pq.duty_scheduled records each duty's times: a committee duty when the validator"
            + " client subscribes as its aggregator (the lowest local position), a proposal duty"
            + " a slot ahead when its proposer is connected. Duties the validator client drops"
            + " aren't reported to the beacon node, so stay unfinished. Reused network"
            + " aggregates aren't referenced in reused_messages");
    data.put(
        "aggregate_transports",
        context.waggle().map(PqMeasurement::waggleTransports).orElse(AGGREGATE_TRANSPORTS));
    data.put("instrumentation_revision", "teku-pq-measurement-0.6-" + context.clientVersion());
    data.put("hooks", context.waggle().isPresent() ? WAGGLE_HOOKS : HOOKS);
    final List<Object> unavailable = new ArrayList<>();
    if (context.proverThreads().isEmpty()) {
      unavailable.add("effective_prover_threads");
    }
    if (context.proverRevision().isEmpty()) {
      unavailable.add("prover_revision");
    }
    if (context.proofParameters().isEmpty()) {
      unavailable.add("proof_parameters");
    }
    data.put("unavailable", unavailable);
    return data;
  }

  /**
   * The transport aggregates travel by unless fast proof broadcast is on: gossipsub through
   * jvm-libp2p, with its message ids, receipt and publication hooks.
   */
  private static Map<String, Object> aggregateTransports() {
    final Map<String, Object> receipt = new LinkedHashMap<>();
    receipt.put(
        "code_location",
        "Eth2TopicHandler.handleMessage entry, the application's gossip callback, which jvm-libp2p"
            + " calls with the complete publish payload");
    // Computing the message id uncompresses the payload, after the seen cache
    receipt.put("decompression", "before");
    receipt.put("deduplication", "before");
    final Map<String, Object> incompleteReceive = new LinkedHashMap<>();
    incompleteReceive.put("coverage", "not_applicable");
    incompleteReceive.put(
        "code_location",
        "Not applicable: jvm-libp2p delivers only complete gossipsub messages, so nothing is"
            + " tracked before delivery");
    final Map<String, Object> publish = new LinkedHashMap<>();
    publish.put(
        "code_location",
        "PqAggregateGossipManager: handoff before Snappy encoding; invoked immediately before"
            + " TopicChannel.gossip with the encoded payload; result when jvm-libp2p's publish"
            + " future completes: accepted, duplicate_suppressed (MessageAlreadySeenException),"
            + " failed no_peers (NoPeersForOutboundMessageException) or failed other. The future"
            + " succeeds when the first selected peer's write of the message completes, or at once"
            + " without any send when every selected peer sent IDONTWANT for it. jvm-libp2p"
            + " doesn't report recipients, and acceptance isn't evidence of receipt.");
    publish.put("acceptance", "peer_queue");
    publish.put(
        "origin_dispatch",
        "PqAggregateTrafficListener.notifyRpcSent: the first time jvm-libp2p's GossipRouter takes"
            + " an outbound RPC batch carrying the published payload from a peer's pending RPC"
            + " queue and writes it to that peer's gossip stream, matched by topic and encoded"
            + " payload. The earlier enqueue to the per-peer pending queue isn't exposed. An"
            + " accepted result that no batch carried (every selected peer sent IDONTWANT) has"
            + " not_reached; a publication still unsent after "
            + MAX_AWAITING_DISPATCH
            + " later ones is no longer matched and has not_exposed.");
    final Map<String, Object> gossipsub = new LinkedHashMap<>();
    gossipsub.put("identity_rule", ClMeasurement.GOSSIP_ID_RULE);
    gossipsub.put("receipt", receipt);
    gossipsub.put("incomplete_receive", incompleteReceive);
    gossipsub.put("publish", publish);
    return Map.of(GOSSIPSUB, gossipsub);
  }

  /**
   * The transport aggregates travel by when fast proof broadcast is on: Waggle, in the chunks of
   * EIP-8529, with their identity, the hooks of the tracker that receives and disseminates them,
   * and its dissemination policy.
   */
  private static Map<String, Object> waggleTransports(final WagglePolicy policy) {
    final Map<String, Object> receipt = new LinkedHashMap<>();
    receipt.put(
        "code_location",
        "PqAggregateTrackerChain.importAggregate, called by AggregateTracker.handOver on the"
            + " tracker's event thread once the proof is reassembled from the 64 chunks: after the"
            + " SignedAggregateAndProof is rebuilt from the header and that proof, before it is"
            + " handed to validation");
    // Chunks aren't compressed; a tracker hands an aggregate over once
    receipt.put("decompression", "before");
    receipt.put("deduplication", "before");
    final Map<String, Object> incompleteReceive = new LinkedHashMap<>();
    incompleteReceive.put("coverage", "observed");
    incompleteReceive.put(
        "code_location",
        "AggregateTracker, when it stops tracking an aggregate another node disseminates before"
            + " handing it over: failed assembly_error when its 64 valid chunks aren't a canonical"
            + " split of a proof (handOver); expired timeout when its slot leaves the tracking"
            + " window (cleanUp); cancelled when the header of another aggregate of its slot and"
            + " aggregator is held instead (onHeaderHeld, onHeaderVerified) or a local aggregator"
            + " publishes it (onPublish). A tracker starts when a peer first names an aggregate of"
            + " an eligible aggregator in the window. Trackers kept while the topic is not"
            + " subscribed to are reported the same way; those still open at shutdown aren't.");
    final Map<String, Object> publish = new LinkedHashMap<>();
    publish.put(
        "code_location",
        "PqAggregateWaggleManager.onNewAggregate: handoff at its entry, before the header is"
            + " rebuilt; invoked immediately before AggregateTracker.publish, which queues the"
            + " aggregate to the tracker's event thread. Result in AggregateTracker.onPublish:"
            + " accepted when the tracker holds the header and every chunk, before anything is"
            + " sent; suppressed stale when the slot's tracking window is over (its duty"
            + " suppressed other), and failed other when the slot has not started yet or the"
            + " header of another aggregate of the slot and aggregator is held, and nothing is"
            + " disseminated;"
            + " failed no_topic at stage local, with no invocation, when the topic is not"
            + " subscribed to, in onNewAggregate or onPublish.");
    publish.put("acceptance", "origin_admission");
    publish.put(
        "origin_dispatch",
        "AggregateTracker.sendFrame: the first frame of the aggregate, a pushed chunk or the"
            + " announcement of its chunks, that onPublish hands to jvm-libp2p's Waggle protocol"
            + " for a peer, captured when that call returns. Without a peer subscribed to the"
            + " topic at that time it has not_reached, although later subscribers are announced"
            + " to.");
    final Map<String, Object> reconstruction = new LinkedHashMap<>();
    reconstruction.put("coverage", "observed");
    reconstruction.put(
        "code_location",
        "AggregateTracker.handleChunk, when the last of the 64 chunks passed its inclusion proof"
            + " against the held header, immediately before TrackedAggregate.onChunkValid keeps it"
            + " and pushes it on");
    reconstruction.put(
        "condition",
        "The signed header is held, its aggregator and signature checked, and all 64 chunks are"
            + " kept, each verified against the header's proof_chunks_root");
    final Map<String, Object> pieceProgress = new LinkedHashMap<>();
    pieceProgress.put("coverage", "observed");
    pieceProgress.put(
        "code_location",
        "AggregateTracker: header_ready when the header's check returns valid and it is held"
            + " (onHeaderVerified); each chunk at the reconstruction hook, including the chunks"
            + " that waited for the header check");
    pieceProgress.put(
        "sampling_policy",
        "Every tracker of an aggregate another node disseminates, from its start; none of local"
            + " aggregates. A tracker hands an aggregate over at most once.");
    pieceProgress.put("format", "woof_all_64_v1");
    final Map<String, Object> policyData = new LinkedHashMap<>();
    policyData.put("push_phase_ms", policy.pushPhaseMillis());
    policyData.put("request_delay_ms", policy.requestDelayMillis());
    final Map<String, Object> waggle = new LinkedHashMap<>();
    waggle.put("identity_rule", "woof-aggregate-id-v1");
    waggle.put("receipt", receipt);
    waggle.put("incomplete_receive", incompleteReceive);
    waggle.put("publish", publish);
    waggle.put("reconstruction", reconstruction);
    waggle.put("piece_progress", pieceProgress);
    waggle.put("dissemination_policy", policyData);
    return Map.of(WAGGLE, waggle);
  }

  private static Map<String, Object> hooks(final boolean waggle) {
    final Map<String, Object> hooks = new LinkedHashMap<>();
    final String validationStart =
        "AggregateAttestationValidatorPq.validate, after its cheap gates (one committee bit,"
            + " target epoch of the slot, slot not from the future nor before the previous epoch,"
            + " seen aggregation bits, first aggregate of the aggregator and epoch) and before getting"
            + " the attestation's state for the state checks and XMSS signature and STARK proof"
            + " verification. Decoded metadata is read from the decoded SignedAggregateAndProof"
            + " before the fork check; the committee is the one validation reads from that state,"
            + " whose state_root is not exposed because the state's root isn't kept and hashing"
            + " the state only for this isn't allowed. Published aggregates' committees are not"
            + " exposed.";
    hooks.put(
        "validation_start",
        waggle
            ? validationStart
                + " Over Waggle the aggregate is the one rebuilt from the header and the"
                + " reassembled proof, and its XMSS signature isn't verified here: it was, over"
                + " the header, when the first chunk arrived. There is no admission queue: the"
                + " tracker's event thread hands the rebuilt aggregate to validation itself, so"
                + " submitted and admission are not_applicable."
            : validationStart
                + " Submission is in Eth2TopicHandler.handleMessage: submitted when the"
                + " aggregate is presented to the topic's in-flight byte limit ahead of the p2p"
                + " async runner, which decodes and then validates it. Admission is rejected"
                + " (queue_full) when the limit or the runner refuses it, and accepted when the"
                + " runner starts the work; the instant the runner queued it is not exposed.");
    hooks.put(
        "validation_finish",
        "AttestationManager.addAggregate, when AggregateAttestationValidatorPq's result future"
            + " completes and before that result is acted on (an accepted aggregate is then"
            + " inserted into the pool); "
            + (waggle ? "PqAggregateTrackerChain" : "Eth2TopicHandler")
            + "'s later view of the result only when that hook didn't run");
    hooks.put(
        "usable",
        "AggregatingAttestationPoolPq.add, after keeping the network aggregate in the pool that"
            + " block proofs are merged from");
    hooks.put(
        "backend_start",
        "AggregatingAttestationPoolPq, immediately before StarkProver.proveAggregates or"
            + " StarkProver.mergeProofs");
    hooks.put("backend_finish", "AggregatingAttestationPoolPq, when that StarkProver call returns");
    hooks.put(
        "backend_scope",
        "One synchronous StarkProver call into lean-pq (JNI): proveAggregates for a committee,"
            + " mergeProofs for a merge. Includes Java-to-native conversion and leanVM's internal"
            + " lock wait; not CPU time.");
    hooks.put(
        "caller_scope",
        "Unavailable: the StarkProver call is synchronous on the calling thread, so there is no"
            + " separate caller interval. Concurrency pool "
            + OPERATION_POOL
            + ": every PQ backend call this process admits, from whichever thread; queued is"
            + " admitted but not yet running, active is running, including waits inside the"
            + " backend.");
    hooks.put(
        "proof_verify_scope",
        "Caller: AttestationUtilPq.isValidAggregateProof in AggregateAttestationValidatorPq, which"
            + " builds the aggregate's statement from the state (its committee's public keys) and"
            + " verifies the STARK proof through StarkProofVerifier (lean-pq JNI). Includes"
            + " Java-to-native conversion and internal lock waiting; not CPU time.");
    hooks.put("validation_batching", "individual");
    hooks.put(
        "validation_batch",
        "Not applicable: AggregateAttestationValidatorPq verifies each aggregate's signature and"
            + " proof with its own calls; aggregates are never verified in a shared batch.");
    return hooks;
  }

  /** One processing attempt of a received aggregate, from receipt to its final result. */
  public static final class AggregateAttempt {
    public static final AggregateAttempt NOOP = new AggregateAttempt(null, Map.of(), "");

    private final Session session;
    private final Map<String, Object> message;
    private final String id;
    private final Time received;
    private Point submitted = Missing.NOT_REACHED;
    // not_reached, pending (submitted, not yet running), accepted or rejected
    private String admission = "not_reached";
    private Time admissionRefused;
    private Point started = Missing.NOT_REACHED;
    private Point finished = Missing.NOT_REACHED;
    private Optional<Vote> vote = Optional.empty();
    private Optional<Sizes> sizes = Optional.empty();
    private Map<String, Object> committee = missing("not_checked");
    // the application decision, empty until it is made
    private volatile String outcome = "";
    private String reason = "none";
    private Optional<String> decisionStage = Optional.empty();
    private long proofVerifyNanos = -1;
    private Object decoded;
    private boolean emitted;

    private AggregateAttempt(
        final Session session, final Map<String, Object> message, final String id) {
      this.session = session;
      this.message = message;
      this.id = id;
      this.received = session == null ? new Time(0, 0) : session.now();
    }

    /** Whether this attempt is recorded, rather than a no-op one. */
    public boolean isRecording() {
      return session != null;
    }

    /**
     * The aggregate is presented to the queue that decodes and validates it: the topic's in-flight
     * limit ahead of the p2p async runner.
     */
    public synchronized void submitted() {
      if (session != null && !emitted) {
        submitted = session.now();
        admission = "pending";
      }
    }

    /** No queue stands between the aggregate's receipt and its validation. */
    public synchronized void unqueued() {
      if (session != null && !emitted) {
        submitted = Missing.NOT_APPLICABLE;
        admission = "not_applicable";
      }
    }

    /** The queue's worker started on the aggregate, so the queue accepted it. */
    public synchronized void dispatched() {
      if (session != null && !emitted && admission.equals("pending")) {
        admission = "accepted";
      }
    }

    /**
     * The queue refused the aggregate, being full. Once its worker has started, a refusal further
     * on drops the aggregate instead.
     */
    public void refused() {
      synchronized (this) {
        if (session == null || emitted) {
          return;
        }
        if (admission.equals("pending")) {
          admission = "rejected";
          admissionRefused = session.now();
          outcome = "not_reached";
        } else {
          decide("dropped", "queue_full", vote.isPresent() ? "validation" : "queue");
        }
      }
      session.forgetAwaitingPool(this);
      finish("not_applicable", Missing.NOT_REACHED, Optional.empty(), "resolved");
    }

    /**
     * The aggregate was decoded and goes to validation.
     *
     * @param decoded the decoded message, which the validator and then the pool are handed
     */
    public void decoded(final Object decoded, final Vote vote, final Sizes sizes) {
      if (session == null) {
        return;
      }
      synchronized (this) {
        this.vote = Optional.of(vote);
        this.sizes = Optional.of(sizes);
        this.decoded = decoded;
      }
      session.awaitPool(decoded, this);
    }

    private synchronized void proofVerified(final long nanos) {
      if (!emitted) {
        proofVerifyNanos = nanos;
      }
    }

    private synchronized void committee(final Map<String, Object> committee) {
      if (!emitted) {
        this.committee = committee;
      }
    }

    private synchronized void validationStarted() {
      if (!emitted && started instanceof Missing) {
        started = session.now();
      }
    }

    private void decide(final String outcome, final String reason, final String stage) {
      this.outcome = outcome;
      this.reason = reason;
      this.decisionStage = Optional.of(stage);
    }

    /**
     * Validation returned {@code outcome}: accepted, rejected, ignored or deferred. An accepted or
     * deferred aggregate's record waits for the pool to keep it. Only the first report counts: the
     * validator's own, which precedes pool insertion, or else the gossip handler's.
     */
    public void validated(final String outcome) {
      final boolean awaitsPool;
      synchronized (this) {
        if (session == null || emitted || !this.outcome.isEmpty()) {
          return;
        }
        finished = session.now();
        // The cheap gates reject malformed committee bits and ignore duplicates
        final boolean precheck = started instanceof Missing;
        decide(
            outcome,
            switch (outcome) {
              case "rejected" -> "invalid";
              case "ignored" -> precheck ? "duplicate" : "other";
              default -> "none";
            },
            precheck ? "precheck" : "validation");
        awaitsPool = outcome.equals("accepted") || outcome.equals("deferred");
      }
      if (!awaitsPool) {
        session.forgetAwaitingPool(this);
        finish("not_applicable", Missing.NOT_REACHED, Optional.empty(), "resolved");
      }
    }

    /** The pool kept or refused the aggregate, which it only does for accepted ones. */
    private synchronized void pooled() {
      if (outcome.isEmpty()) {
        // The validator's verdict wasn't seen, but the pool only takes accepted aggregates
        decide("accepted", "none", "validation");
      }
    }

    /**
     * The attempt ended before validation: {@code stage} is decode or precheck, and {@code outcome}
     * the application decision.
     */
    public void endedEarly(final String stage, final String outcome, final String reason) {
      synchronized (this) {
        if (session == null || emitted) {
          return;
        }
        decide(outcome, reason, stage);
      }
      session.forgetAwaitingPool(this);
      finish("not_applicable", Missing.NOT_REACHED, Optional.empty(), "resolved");
    }

    /** Validation threw instead of returning a result. */
    public void failed() {
      synchronized (this) {
        if (session == null || emitted) {
          return;
        }
        final boolean wasDecoded = vote.isPresent();
        if (wasDecoded) {
          finished = session.now();
        }
        decide("error", "other", wasDecoded ? "validation" : "decode");
      }
      session.forgetAwaitingPool(this);
      finish("not_applicable", Missing.NOT_REACHED, Optional.empty(), "resolved");
    }

    /**
     * Closes the record with the pool's result.
     *
     * @param cause resolved, or expired or interrupted when observation ended first
     */
    void finish(
        final String poolOutcome,
        final Point usable,
        final Optional<String> poolReason,
        final String cause) {
      final Map<String, Object> data = new LinkedHashMap<>();
      final Time closed;
      final Optional<String> errorType;
      synchronized (this) {
        if (emitted) {
          return;
        }
        emitted = true;
        // Still validating when observation ended
        final String processingOutcome = outcome.isEmpty() ? "pending" : outcome;
        final boolean isDecoded = vote.isPresent();
        final String metadataStatus =
            isDecoded ? "decoded" : reason.equals("decode_error") ? "malformed" : "not_decoded";
        data.put("message", message);
        data.put("attempt", session.ref(id));
        data.put("receipt_attempt", session.ref(id));
        data.put("metadata_status", metadataStatus);
        vote.ifPresent(v -> data.put("vote", v.toData(committee)));
        sizes.ifPresent(s -> data.put("sizes", s.toData()));
        data.put("submitted", session.toData(submitted));
        data.put("admission", admissionData());
        // Without a decoded aggregate, validation never started
        data.put("started", session.toData(isDecoded ? started : Missing.NOT_REACHED));
        data.put("finished", session.toData(isDecoded ? finished : Missing.NOT_REACHED));
        data.put("usable", session.toData(isDecoded ? usable : Missing.NOT_REACHED));
        data.put("outcome", processingOutcome);
        decisionStage.ifPresent(stage -> data.put("decision_stage", stage));
        data.put("reason", reason);
        data.put("pool_outcome", poolOutcome);
        poolReason.ifPresent(r -> data.put("pool_reason", r));
        if (proofVerifyNanos >= 0) {
          data.put("proof_verify_ns", Long.toString(proofVerifyNanos));
          data.put("proof_verify_scope", "caller");
        }
        closed = usable instanceof Time time ? time : session.now();
        data.put("closed", session.closed(closed, cause));
        errorType =
            PROCESSING_FAILURES.contains(processingOutcome)
                ? errorType(true, reason, processingOutcome)
                : admission.equals("rejected") ? Optional.of("queue_full") : Optional.empty();
      }
      session.emit(AGGREGATE_PROCESSED, closed, data, errorType);
    }

    private Map<String, Object> admissionData() {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("outcome", admission);
      switch (admission) {
        // Only the worker starting is seen, not when the runner queued the aggregate
        case "accepted" -> data.put("at", missing("not_exposed"));
        case "rejected" -> {
          data.put("at", session.toData(admissionRefused));
          data.put("reason", "queue_full");
        }
        default -> {}
      }
      return data;
    }
  }

  /** A local aggregate's publication, from the publish call to its result. */
  public static final class Publication {
    public static final Publication NOOP =
        new Publication(
            null,
            Map.of(),
            null,
            Optional.empty(),
            "",
            Optional.empty(),
            Optional.empty(),
            Optional.empty());

    private final Session session;
    private final Map<String, Object> message;
    private final Vote vote;
    private final Optional<Sizes> sizes;
    private final String id;
    // empty when the publication failed locally, before the publish call
    private final Optional<Time> invoked;
    private final Optional<Time> handoff;
    private final Optional<String> operationId;
    // not_exposed unless its payload's first send is watched for
    private Point originDispatch = Missing.NOT_EXPOSED;
    // when the publish call's result was known, if before the record closes
    private Time resultAt;
    private boolean emitted;

    private Publication(
        final Session session,
        final Map<String, Object> message,
        final Vote vote,
        final Optional<Sizes> sizes,
        final String id,
        final Optional<Time> invoked,
        final Optional<Time> handoff,
        final Optional<String> operationId) {
      this.session = session;
      this.message = message;
      this.vote = vote;
      this.sizes = sizes;
      this.id = id;
      this.invoked = invoked;
      this.handoff = handoff;
      this.operationId = operationId;
    }

    /** Its payload's first send to a peer is watched for, and hasn't happened yet. */
    private synchronized void awaitingDispatch() {
      originDispatch = Missing.NOT_REACHED;
    }

    /** Its payload was first written to a peer's stream {@code at}. */
    private synchronized void dispatched(final Time at) {
      if (!emitted && originDispatch == Missing.NOT_REACHED) {
        originDispatch = at;
      }
    }

    /** Over Waggle: the first frame of the aggregate was handed to the network for a peer now. */
    public void dispatched() {
      if (session != null) {
        dispatched(session.now());
      }
    }

    /**
     * Over Waggle: the tracker took the aggregate to disseminate now, before sending any of it. The
     * record closes with {@link #returned}, once what it sends at once was handed to the network.
     */
    public synchronized void admitted() {
      if (session != null && !emitted && resultAt == null) {
        resultAt = session.now();
      }
    }

    /** Its payload's first send is no longer watched for, although it may yet happen. */
    private synchronized void dispatchUnwatched() {
      if (!emitted && originDispatch == Missing.NOT_REACHED) {
        originDispatch = Missing.NOT_EXPOSED;
      }
    }

    /**
     * The publish call's future completed: successfully when {@code failureReason} is empty, or
     * else failed for that reason: duplicate (the message was already seen), no_peers or other.
     * Without a publish call, it failed locally with encode_error.
     */
    public void returned(final Optional<String> failureReason) {
      close(
          failureReason.isEmpty()
              ? "accepted"
              : failureReason.get().equals("duplicate") ? "duplicate_suppressed" : "failed",
          failureReason,
          invoked);
    }

    /**
     * Over Waggle: the aggregate's topic is not subscribed to, so no tracker took it. It failed
     * locally, with no_topic, before any publish call.
     */
    public void noTopic() {
      close("failed", Optional.of("no_topic"), Optional.empty());
    }

    /**
     * Over Waggle: the tracker did not take the aggregate, as its tracking window is over, and
     * sends nothing of it. The publish call was a no-op: suppressed, as stale.
     */
    public void stale() {
      close("suppressed", Optional.of("stale"), invoked);
    }

    /** Emits the record, with the time of the publish call, if one was made. */
    private void close(
        final String outcome, final Optional<String> failureReason, final Optional<Time> called) {
      if (session == null) {
        return;
      }
      final Time closed = session.now();
      // jvm-libp2p writes the payload to a peer before its publish future completes
      session.forgetDispatch(this);
      final Point dispatch;
      final Time returned;
      synchronized (this) {
        if (emitted) {
          return;
        }
        emitted = true;
        returned = resultAt == null ? closed : resultAt;
        // A suppressed or local publication sends nothing
        dispatch =
            called.isEmpty() || outcome.endsWith("suppressed")
                ? Missing.NOT_REACHED
                : originDispatch;
      }
      final Map<String, Object> result = new LinkedHashMap<>();
      result.put("outcome", outcome);
      result.put("stage", called.isPresent() ? "network" : "local");
      result.put("at", session.toData(returned));
      failureReason.ifPresent(reason -> result.put("reason", reason));
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("message", message);
      data.put("publication", session.ref(id));
      data.put("invoked", session.toData(called.<Point>map(t -> t).orElse(Missing.NOT_REACHED)));
      data.put("origin_dispatch", session.toData(dispatch));
      operationId.ifPresent(operation -> data.put("operation", session.ref(operation)));
      handoff.ifPresent(time -> data.put("handoff", session.toData(time)));
      vote.committeeIndex()
          .ifPresent(
              committeeIndex ->
                  session.dutyRef(Workload.aggregationDutyId(vote.slot(), committeeIndex), data));
      data.put("metadata_status", "decoded");
      // The validator client chose the committee; this path doesn't see it
      data.put("vote", vote.toData(missing("not_exposed")));
      sizes.ifPresent(s -> data.put("sizes", s.toData()));
      data.put("result", result);
      data.put("closed", session.closed(closed, "resolved"));
      session.emit(
          AGGREGATE_PUBLICATION,
          closed,
          data,
          outcome.equals("failed") ? failureReason : Optional.empty());
      // Without a publish call, the duty's aggregate wasn't published
      called.ifPresent(
          invokedAt ->
              vote.committeeIndex()
                  .ifPresent(
                      committeeIndex ->
                          PqDuties.committeePublication(
                                  session, vote.slot(), committeeIndex, id, invokedAt)
                              .returned(
                                  failureReason.map(
                                      reason ->
                                          reason.equals("duplicate")
                                              ? "duplicate_suppressed"
                                              : reason))));
    }
  }

  /**
   * One tracker's reception of an aggregate another node disseminates over Waggle: from the first
   * time a peer names it to its hand over as a complete aggregate, or to the tracker dropping it
   * first. It times the header, each of the chunks and the moment the last of them is kept.
   */
  public static final class WaggleTracking {
    public static final WaggleTracking NOOP = new WaggleTracking(null, Map.of(), "");

    private final Session session;
    private final Map<String, Object> message;
    private final String id;
    private final long[] pieceOffsetsMicros;
    private Point headerReady = Missing.NOT_REACHED;
    private Point firstValidPiece = Missing.NOT_REACHED;
    private Point reconstructionReady = Missing.NOT_REACHED;
    private int piecesKept;
    // an offset that doesn't fit: the vector is left out of the record
    private boolean progressLost;
    private boolean closed;

    private WaggleTracking(
        final Session session, final Map<String, Object> message, final String id) {
      this.session = session;
      this.message = message;
      this.id = id;
      this.pieceOffsetsMicros = session == null ? new long[0] : new long[WAGGLE_PIECES];
      Arrays.fill(pieceOffsetsMicros, PIECE_NEVER_KEPT);
    }

    /** The aggregate's signed header passed its check and is held from now on. */
    public synchronized void headerHeld() {
      if (session != null && !closed && headerReady instanceof Missing) {
        headerReady = session.now();
      }
    }

    /**
     * The chunk at {@code index} passed its check against the held header and is kept now, for the
     * first time. With the last of them, the aggregate is ready to be reassembled.
     */
    public synchronized void pieceKept(final int index) {
      if (session == null
          || closed
          || index < 0
          || index >= WAGGLE_PIECES
          || pieceOffsetsMicros[index] != PIECE_NEVER_KEPT) {
        return;
      }
      final Time now = session.now();
      if (!(firstValidPiece instanceof Time)) {
        firstValidPiece = now;
      }
      final long offsetMicros = (now.monoNanos() - ((Time) firstValidPiece).monoNanos()) / 1_000;
      if (offsetMicros < 0 || offsetMicros >= PIECE_NEVER_KEPT) {
        progressLost = true;
      } else {
        pieceOffsetsMicros[index] = offsetMicros;
      }
      piecesKept++;
      if (piecesKept == WAGGLE_PIECES) {
        reconstructionReady = now;
      }
    }

    /**
     * The complete aggregate is rebuilt from the header and the reassembled proof, and goes to
     * validation next: its first complete delivery, and the start of its processing attempt.
     */
    public AggregateAttempt received() {
      if (session == null) {
        return AggregateAttempt.NOOP;
      }
      final Map<String, Object> data = new LinkedHashMap<>();
      final AggregateAttempt attempt;
      synchronized (this) {
        if (closed) {
          return AggregateAttempt.NOOP;
        }
        closed = true;
        attempt = new AggregateAttempt(session, message, session.nextId("rx"));
        data.put("message", message);
        data.put("attempt", session.ref(attempt.id));
        data.put("received", session.toData(attempt.received));
        data.put("tracking", session.ref(id));
        // Handed over, so every chunk was kept, even if this record didn't see when
        data.put(
            "reconstruction_ready",
            session.toData(
                reconstructionReady instanceof Time ? reconstructionReady : Missing.NOT_EXPOSED));
        progress().ifPresent(progress -> data.put("waggle_progress", progress));
      }
      session.flushAwaitingPool(false);
      session.emit(AGGREGATE_RECEIVED, attempt.received, data, Optional.empty());
      return attempt;
    }

    /**
     * The tracker stopped tracking the aggregate before handing it over: {@code outcome} is failed,
     * expired or cancelled, for {@code reason}. Ignored once it was handed over.
     */
    public void ended(final String outcome, final String reason) {
      if (session == null) {
        return;
      }
      final Map<String, Object> data = new LinkedHashMap<>();
      final Time terminal = session.now();
      synchronized (this) {
        if (closed) {
          return;
        }
        closed = true;
        data.put("message", message);
        data.put("tracking", session.ref(id));
        data.put("terminal", session.toData(terminal));
        data.put("outcome", outcome);
        data.put("reason", reason);
        data.put("reconstruction_ready", session.toData(reconstructionReady));
        progress().ifPresent(progress -> data.put("waggle_progress", progress));
      }
      session.emit(
          AGGREGATE_RECEIVE_INCOMPLETE,
          terminal,
          data,
          outcome.equals("cancelled") ? Optional.empty() : Optional.of(reason));
    }

    private Optional<Map<String, Object>> progress() {
      if (progressLost) {
        return Optional.empty();
      }
      final List<Object> offsets = new ArrayList<>(WAGGLE_PIECES);
      for (final long offset : pieceOffsetsMicros) {
        offsets.add(offset);
      }
      final Map<String, Object> progress = new LinkedHashMap<>();
      progress.put("format", "woof_all_64_v1");
      progress.put("header_ready", session.toData(headerReady));
      progress.put("first_valid_piece", session.toData(firstValidPiece));
      progress.put("piece_offsets_us", offsets);
      return Optional.of(progress);
    }
  }

  /** The backend calls that make one block proof, numbered in the order they are admitted. */
  public static final class Plan {
    static final Plan NOOP = new Plan(null, UInt64.ZERO, "plan-0");

    private final Session session;
    private final UInt64 proposalSlot;
    private final String id;
    private final AtomicInteger calls = new AtomicInteger();

    private Plan(final Session session, final UInt64 proposalSlot, final String id) {
      this.session = session;
      this.proposalSlot = proposalSlot;
      this.id = id;
    }

    UInt64 proposalSlot() {
      return proposalSlot;
    }

    int nextCall() {
      return calls.incrementAndGet();
    }

    int nextMergeAttempt() {
      return session == null ? 1 : session.nextMergeAttempt(proposalSlot);
    }

    Map<String, Object> ref(final Session current) {
      return current.ref(id);
    }

    Map<String, Object> sequenceRef(final Session current) {
      return current.ref(Workload.sequenceId(proposalSlot));
    }
  }

  /** One proving or merging backend call, from admission to its result. */
  public static final class Operation {
    public static final Operation NOOP = new Operation(null, "", null, new Time(0, 0), Map.of());

    private final Session session;
    private final String id;
    private final Workload workload;
    private final Time queued;
    private final Map<String, Object> submissionConcurrency;
    private Map<String, Object> concurrency = Map.of();
    private boolean waiting = true;
    private Point started = Missing.NOT_REACHED;
    private Point backendFinished = Missing.NOT_REACHED;
    private int outputProofBytes;

    private Operation(
        final Session session,
        final String id,
        final Workload workload,
        final Time queued,
        final Map<String, Object> submissionConcurrency) {
      this.session = session;
      this.id = id;
      this.workload = workload;
      this.queued = queued;
      this.submissionConcurrency = submissionConcurrency;
    }

    /** This operation's id, to refer to its result as a later merge's baseline. */
    public Optional<String> id() {
      return session == null ? Optional.empty() : Optional.of(id);
    }

    /**
     * Times the backend call. If it throws, the operation is recorded as failed and the exception
     * rethrown.
     */
    public Bytes run(final Supplier<Bytes> backend) {
      if (session == null) {
        return backend.get();
      }
      started = session.now();
      synchronized (this) {
        waiting = false;
        concurrency = session.startOperation();
      }
      final Bytes proof;
      try {
        proof = backend.get();
      } catch (final RuntimeException | Error e) {
        backendFinished = session.now();
        session.finishOperation();
        complete("failed", "backend_error", Missing.NOT_REACHED, Optional.empty(), false);
        throw e;
      }
      backendFinished = session.now();
      session.finishOperation();
      outputProofBytes = proof.size();
      return proof;
    }

    /**
     * The result is installed for its consumer now: {@code readyKind} is committee, intermediate or
     * proposal.
     *
     * @param planReady whether this installs the plan's result, so the plan is ready too
     */
    public void ready(
        final String readyKind, final Optional<Claims> claims, final boolean planReady) {
      if (session != null) {
        complete("success", "none", session.now(), Optional.of(readyKind), planReady, claims);
      }
    }

    private void complete(
        final String outcome,
        final String reason,
        final Point ready,
        final Optional<String> readyKind,
        final boolean planReady) {
      complete(outcome, reason, ready, readyKind, planReady, Optional.empty());
    }

    private void complete(
        final String outcome,
        final String reason,
        final Point ready,
        final Optional<String> readyKind,
        final boolean planReady,
        final Optional<Claims> claims) {
      final Time terminal = ready instanceof Time time ? time : session.now();
      synchronized (this) {
        if (waiting) {
          // ended without running
          waiting = false;
          session.abandonOperation();
        }
      }
      final Map<String, Object> data = identity(new LinkedHashMap<>());
      data.put("started", session.toData(started));
      data.put("backend_finished", session.toData(backendFinished));
      data.put("ready", session.toData(ready));
      data.put("terminal", session.toData(terminal));
      data.put("timing_scope", "backend");
      data.put("outcome", outcome);
      data.put("reason", reason);
      if (outcome.equals("success")) {
        data.put("output_proof_bytes", (long) outputProofBytes);
      }
      claims.ifPresent(c -> data.put("claims", c.toData()));
      readyKind.ifPresent(kind -> data.put("ready_kind", kind));
      synchronized (this) {
        if (!concurrency.isEmpty()) {
          data.put("concurrency", concurrency);
        }
      }
      if (planReady) {
        data.put("plan_ready", session.toData(ready));
      }
      session.emit(
          OPERATION_COMPLETED,
          terminal,
          data,
          errorType(!outcome.equals("success"), reason, outcome));
    }

    private Map<String, Object> identity(final Map<String, Object> data) {
      data.put("operation", session.ref(id));
      workload.dutyId().ifPresent(dutyId -> session.dutyRef(dutyId, data));
      data.put("workload", workload.toData(session));
      data.put("queued", session.toData(queued));
      if (!submissionConcurrency.isEmpty()) {
        data.put("submission_concurrency", submissionConcurrency);
      }
      return data;
    }
  }

  /** Claim counts, as the contract defines them; a negative count is unavailable and left out. */
  public record Claims(
      long inputSum, long inputUnique, long baselineUnique, long outputUnique, long addedUnique) {

    /** Only the output's unique claims, as for a committee proof. */
    public static Claims outputOnly(final long outputUnique) {
      return new Claims(-1, -1, -1, outputUnique, -1);
    }

    Map<String, Object> toData() {
      final Map<String, Object> claims = new LinkedHashMap<>();
      putIfAvailable(claims, "input_sum", inputSum);
      putIfAvailable(claims, "input_unique", inputUnique);
      putIfAvailable(claims, "baseline_unique", baselineUnique);
      putIfAvailable(claims, "output_unique", outputUnique);
      putIfAvailable(claims, "added_unique", addedUnique);
      return claims;
    }

    private static void putIfAvailable(
        final Map<String, Object> claims, final String key, final long count) {
      if (count >= 0) {
        claims.put(key, count);
      }
    }
  }

  /** An object identified by identity, as the pool sees the same decoded aggregate. */
  private record IdentityKey(Object value) {
    @Override
    @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
    public boolean equals(final Object other) {
      return other instanceof IdentityKey key && key.value == value;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(value);
    }
  }

  private record Awaiting(AggregateAttempt attempt, long sinceNanos) {}

  private record AwaitingDispatch(String topic, Bytes payload, Publication publication) {}

  static final class Session {
    private final TelemetryEvents events;
    private final PqMeasurementMetrics metrics;
    private final LongSupplier nanoTime;
    private final String processId;
    private final AtomicLong nextId = new AtomicLong();
    private final Map<IdentityKey, Awaiting> awaitingPool = new LinkedHashMap<>();
    private final Map<UInt64, AtomicInteger> mergeAttempts = new ConcurrentHashMap<>();
    private final PqDuties.Registry duties;
    private final PqTraffic.Windows traffic;
    private final AtomicInteger queuedOperations = new AtomicInteger();
    private final AtomicInteger activeOperations = new AtomicInteger();
    private final Map<Bytes, String> aggregateOperations = new LinkedHashMap<>();
    private final ArrayDeque<AwaitingDispatch> awaitingDispatch = new ArrayDeque<>();
    private volatile boolean anyAwaitingDispatch;

    private Session(
        final TelemetryEvents events,
        final PqMeasurementMetrics metrics,
        final LongSupplier nanoTime) {
      this.events = events;
      this.metrics = metrics;
      this.duties = new PqDuties.Registry(metrics);
      this.traffic = new PqTraffic.Windows(metrics, events.now(), PqTraffic.subscribedTopics());
      this.nanoTime = nanoTime;
      this.processId = events.now().processId();
    }

    /** Now, on the clocks of the telemetry process every record refers to. */
    Time now() {
      final TimePoint now = events.now();
      return new Time(now.unixNanos(), now.monoNanos());
    }

    String nextId(final String prefix) {
      return prefix + "-" + nextId.incrementAndGet();
    }

    PqDuties.Registry duties() {
      return duties;
    }

    /** Admits an operation, giving the pool's jobs just before it was admitted. */
    Map<String, Object> admitOperation(final Time sampled) {
      final Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("sampled", toData(sampled));
      snapshot.put("pool", OPERATION_POOL);
      snapshot.put("active_jobs_excluding_self", (long) activeOperations.get());
      snapshot.put("queued_jobs_excluding_self", (long) queuedOperations.getAndIncrement());
      return snapshot;
    }

    /** An admitted operation starts running, giving the pool's jobs including it. */
    Map<String, Object> startOperation() {
      final int queued = Math.max(0, queuedOperations.decrementAndGet());
      final Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("active_jobs_including_self", (long) activeOperations.incrementAndGet());
      snapshot.put("queued_jobs_excluding_self", (long) queued);
      snapshot.put("pool", OPERATION_POOL);
      return snapshot;
    }

    void finishOperation() {
      activeOperations.decrementAndGet();
    }

    /** An admitted operation ended without running. */
    void abandonOperation() {
      queuedOperations.decrementAndGet();
    }

    void rememberAggregateOperation(final Bytes proof, final String operationId) {
      synchronized (aggregateOperations) {
        aggregateOperations.put(proof, operationId);
        final Iterator<String> oldest = aggregateOperations.values().iterator();
        while (aggregateOperations.size() > MAX_AGGREGATE_OPERATIONS) {
          oldest.next();
          oldest.remove();
        }
      }
    }

    Optional<String> aggregateOperation(final Bytes proof) {
      synchronized (aggregateOperations) {
        return Optional.ofNullable(aggregateOperations.get(proof));
      }
    }

    PqTraffic.Windows traffic() {
      return traffic;
    }

    boolean awaitsDispatch() {
      return anyAwaitingDispatch;
    }

    boolean awaitsDispatch(final String topic, final int size) {
      if (!anyAwaitingDispatch) {
        return false;
      }
      synchronized (awaitingDispatch) {
        for (final AwaitingDispatch awaiting : awaitingDispatch) {
          if (awaiting.payload().size() == size && awaiting.topic().equals(topic)) {
            return true;
          }
        }
        return false;
      }
    }

    /** Watches for the first send of {@code publication}'s {@code payload} on {@code topic}. */
    void awaitDispatch(final String topic, final Bytes payload, final Publication publication) {
      publication.awaitingDispatch();
      final List<Publication> unwatched = new ArrayList<>();
      synchronized (awaitingDispatch) {
        awaitingDispatch.addLast(new AwaitingDispatch(topic, payload, publication));
        while (awaitingDispatch.size() > MAX_AWAITING_DISPATCH) {
          unwatched.add(awaitingDispatch.removeFirst().publication());
        }
        anyAwaitingDispatch = true;
      }
      unwatched.forEach(Publication::dispatchUnwatched);
    }

    /** {@code payload} was written to a peer: the first send of the oldest publication of it. */
    void dispatched(final String topic, final Bytes payload) {
      Publication first = null;
      synchronized (awaitingDispatch) {
        final Iterator<AwaitingDispatch> oldest = awaitingDispatch.iterator();
        while (oldest.hasNext()) {
          final AwaitingDispatch awaiting = oldest.next();
          if (awaiting.payload().size() == payload.size()
              && awaiting.topic().equals(topic)
              && awaiting.payload().equals(payload)) {
            oldest.remove();
            first = awaiting.publication();
            break;
          }
        }
        anyAwaitingDispatch = !awaitingDispatch.isEmpty();
      }
      if (first != null) {
        first.dispatched(now());
      }
    }

    @SuppressWarnings("ReferenceComparison")
    void forgetDispatch(final Publication publication) {
      synchronized (awaitingDispatch) {
        awaitingDispatch.removeIf(awaiting -> awaiting.publication() == publication);
        anyAwaitingDispatch = !awaitingDispatch.isEmpty();
      }
    }

    /** A timing point of this process at the given clock values. */
    Map<String, Object> point(final long unixNanos, final long monoNanos) {
      final Map<String, Object> point = new LinkedHashMap<>();
      point.put("process_id", processId);
      point.put("unix_ns", Long.toUnsignedString(unixNanos));
      point.put("mono_ns", Long.toUnsignedString(monoNanos));
      return point;
    }

    void emit(final TelemetryEvent event) {
      try {
        events.emit(event);
      } catch (final RuntimeException e) {
        LOG.debug("Could not emit a PQ measurement event", e);
      }
    }

    /**
     * Refers {@code data} to the duty and its current revision. Committee and proposal work always
     * names its duty, as the contract requires; one this node hasn't recorded is at revision 0.
     */
    void dutyRef(final String dutyId, final Map<String, Object> data) {
      data.put("duty", ref(dutyId));
      data.put("duty_revision", (long) duties.revision(dutyId).orElse(0));
    }

    Map<String, Object> ref(final String id) {
      final Map<String, Object> ref = new LinkedHashMap<>();
      ref.put("process_id", processId);
      ref.put("id", id);
      return ref;
    }

    Map<String, Object> toData(final Point point) {
      return switch (point) {
        case Time time -> {
          final Map<String, Object> data = new LinkedHashMap<>();
          data.put("process_id", processId);
          data.put("unix_ns", Long.toUnsignedString(time.unixNanos()));
          data.put("mono_ns", Long.toUnsignedString(time.monoNanos()));
          yield data;
        }
        case Missing missing -> missing(missing.value);
      };
    }

    void emit(
        final String eventName,
        final Time timestamp,
        final Map<String, Object> data,
        final Optional<String> errorType) {
      try {
        events.emit(new TelemetryEvent(eventName, timestamp.unixNanos(), data, errorType));
      } catch (final RuntimeException e) {
        LOG.debug("Could not emit a PQ measurement event", e);
      }
    }

    int nextMergeAttempt(final UInt64 proposalSlot) {
      if (mergeAttempts.size() > SEQUENCE_SLOTS) {
        mergeAttempts.keySet().removeIf(slot -> slot.plus(SEQUENCE_SLOTS).isLessThan(proposalSlot));
      }
      return mergeAttempts
          .computeIfAbsent(proposalSlot, __ -> new AtomicInteger())
          .incrementAndGet();
    }

    void awaitPool(final Object decoded, final AggregateAttempt attempt) {
      final List<AggregateAttempt> evicted = new ArrayList<>();
      synchronized (awaitingPool) {
        awaitingPool.put(new IdentityKey(decoded), new Awaiting(attempt, nanoTime.getAsLong()));
        final Iterator<Awaiting> oldest = awaitingPool.values().iterator();
        while (awaitingPool.size() > MAX_AWAITING_POOL) {
          evicted.add(oldest.next().attempt());
          oldest.remove();
        }
      }
      evicted.forEach(
          evictedAttempt -> {
            metrics.summaryEvicted(AGGREGATE_PROCESSED);
            // Its pool result, and perhaps its verdict, can no longer be observed
            evictedAttempt.finish("unknown", Missing.NOT_EXPOSED, Optional.empty(), "interrupted");
          });
    }

    /** Runs {@code action} on the attempt recorded for the decoded {@code message}, if any. */
    void withAttempt(final Object message, final Consumer<AggregateAttempt> action) {
      final Awaiting awaiting;
      synchronized (awaitingPool) {
        awaiting = awaitingPool.get(new IdentityKey(message));
      }
      if (awaiting != null) {
        action.accept(awaiting.attempt());
      }
    }

    @SuppressWarnings("ReferenceComparison")
    void forgetAwaitingPool(final AggregateAttempt attempt) {
      final Object decoded;
      synchronized (attempt) {
        decoded = attempt.decoded;
      }
      if (decoded == null) {
        return;
      }
      synchronized (awaitingPool) {
        final IdentityKey key = new IdentityKey(decoded);
        final Awaiting awaiting = awaitingPool.get(key);
        if (awaiting != null && awaiting.attempt() == attempt) {
          awaitingPool.remove(key);
        }
      }
    }

    void pooled(final Object decoded, final String poolOutcome, final Optional<String> poolReason) {
      final Awaiting awaiting;
      synchronized (awaitingPool) {
        awaiting = awaitingPool.remove(new IdentityKey(decoded));
      }
      if (awaiting != null) {
        awaiting.attempt().pooled();
        awaiting
            .attempt()
            .finish(
                poolOutcome,
                switch (poolOutcome) {
                  case "inserted" -> now();
                  case "already_available" -> Missing.NOT_APPLICABLE;
                  default -> Missing.NOT_REACHED;
                },
                poolReason,
                "resolved");
      }
    }

    /**
     * Closes the records of accepted aggregates the pool hasn't kept in {@link #POOL_WAIT_NANOS},
     * as expired, or of all of them on shutdown, as interrupted. Whether the pool kept them is
     * unknown.
     */
    void flushAwaitingPool(final boolean shutdown) {
      final long now = nanoTime.getAsLong();
      final List<AggregateAttempt> expired = new ArrayList<>();
      synchronized (awaitingPool) {
        final Iterator<Awaiting> oldest = awaitingPool.values().iterator();
        while (oldest.hasNext()) {
          final Awaiting awaiting = oldest.next();
          if (!shutdown && now - awaiting.sinceNanos() < POOL_WAIT_NANOS) {
            break;
          }
          // Not yet validated: validation completes the record itself
          if (!awaiting.attempt().outcome.isEmpty() || shutdown) {
            expired.add(awaiting.attempt());
            oldest.remove();
          }
        }
      }
      expired.forEach(
          attempt ->
              attempt.finish(
                  "unknown",
                  Missing.NOT_EXPOSED,
                  Optional.empty(),
                  shutdown ? "interrupted" : "expired"));
    }

    /** When and why a summary closed. */
    Map<String, Object> closed(final Time at, final String cause) {
      final Map<String, Object> closed = new LinkedHashMap<>();
      closed.put("at", toData(at));
      closed.put("cause", cause);
      return closed;
    }
  }
}
