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

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.executionlayer.ExecutionPayloadStatus;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * The consensus-object timing events of eth.telemetry/0.6 (registry 0.19.0: spec/cl.md and
 * spec/cl-stages.md of github.com/ethDreamer/pq-measurement-spec), for signed beacon blocks and
 * signed execution payload envelopes: their gossip publication, gossip receipt and processing, and
 * the import, data availability and execution results that make them useful locally. Exported
 * through {@link TelemetryEvents} when {@code --telemetry-events=cl} is given.
 *
 * <p>Off unless {@link #start} is called, in which case every method is a cheap no-op. The session
 * is process-wide, because the events come from the gossip handlers, fork choice and the execution
 * layer. Hooks never wait on telemetry and never change what the node does.
 */
public final class ClMeasurement {

  private static final Logger LOG = LogManager.getLogger();

  public static final String FAMILY = TelemetryEventFamilies.CL.selector();

  static final String CONTEXT = "eth.cl.context";
  static final String OBJECT_PUBLICATION = "eth.cl.object_publication";
  static final String OBJECT_RECEIVED = "eth.cl.object_received";
  static final String OBJECT_PROCESSED = "eth.cl.object_processed";
  static final String OBJECT_STAGE = "eth.cl.object_stage";

  /** Slots a first receipt's message key is remembered for, to recognise later duplicates. */
  static final int DEDUP_SLOTS = 64;

  /** The most receipt keys, pending summaries and stage correlations tracked at once. */
  static final int MAX_TRACKED = 4096;

  /** A processing or publication summary still open this many slots after it began expires. */
  static final int SUMMARY_TIMEOUT_SLOTS = 2;

  /** The most publication roles waiting for their publication. */
  static final int MAX_ROLES = 256;

  /** As Lighthouse declares it, so receivers can tell the two clients' message ids match. */
  public static final String GOSSIP_ID_RULE =
      "ethereum-altair:sha256(domain4||topic_len_le_u64||topic||uncompressed_ssz)[0..20];"
          + "lowercase-0x-hex";

  /** The whole-object gossipsub control, as Lighthouse names it. */
  static final String PROTOCOL_VARIANT = "whole-object-default";

  /** The spec revision the records follow. */
  static final String SPEC_REVISION = "spec-fbd0188-registry-0.19.0";

  /** The processing outcomes that carry error.type. */
  private static final Set<String> FAILED_PROCESSING =
      Set.of("rejected", "decode_error", "error", "dropped");

  /** The stage outcomes that carry error.type. */
  private static final Set<String> FAILED_STAGE = Set.of("invalid", "error");

  private static volatile Session session;

  private ClMeasurement() {}

  /** The two object kinds, and the gossip topics they arrive on. */
  public enum ObjectKind {
    BEACON_BLOCK("beacon_block", "beacon_block"),
    EXECUTION_PAYLOAD_ENVELOPE("execution_payload_envelope", "execution_payload");

    private final String value;
    private final String topicName;

    ObjectKind(final String value, final String topicName) {
      this.value = value;
      this.topicName = topicName;
    }

    /** The object kind of a gossip topic, such as {@code beacon_block}, if it is measured. */
    public static Optional<ObjectKind> forTopicName(final String topicName) {
      for (final ObjectKind kind : values()) {
        if (kind.topicName.equals(topicName)) {
          return Optional.of(kind);
        }
      }
      return Optional.empty();
    }

    String value() {
      return value;
    }
  }

  /** What the context record says about the chain and this client. */
  public record Context(
      Bytes32 genesisValidatorsRoot,
      UInt64 genesisTime,
      Duration slotDuration,
      String clientVersion) {}

  /** Starts measuring, publishing the context record first, if the cl family is enabled. */
  public static synchronized void start(
      final Context context, final TelemetryEvents events, final ClMeasurementMetrics metrics) {
    stop();
    if (!events.isEnabled(FAMILY)) {
      return;
    }
    final Session started = new Session(events, metrics, context);
    events.publishContext(
        TelemetryEvent.of(CONTEXT, started.now().unixNanos(), contextData(context, started)));
    session = started;
    LOG.info("Exporting CL object telemetry events as process {}", started.processId);
  }

  /**
   * Stops measuring. Open summaries are abandoned and counted as lost: their outcome is unknown,
   * and no synthetic result is emitted for them.
   */
  public static synchronized void stop() {
    final Session current = session;
    session = null;
    if (current != null) {
      current.abandonPending();
    }
  }

  public static boolean isEnabled() {
    return session != null;
  }

  /** Closes summaries open too long; called each slot, as well as on new work. */
  public static void expire() {
    final Session current = session;
    if (current != null) {
      try {
        current.expirePending(current.now());
      } catch (final RuntimeException e) {
        LOG.debug("Could not expire CL object summaries", e);
      }
    }
  }

  /**
   * Records the first complete delivery of a gossip message of {@code kind}: after jvm-libp2p's
   * seen cache and before decoding. Returns the processing attempt to report the message's decoding
   * and validation on, or a no-op for a duplicate within the tracked window.
   */
  public static Processing received(
      final ObjectKind kind, final String topic, final Bytes gossipId) {
    final Session current = session;
    if (current == null) {
      return Processing.NOOP;
    }
    try {
      final TimePoint received = current.events.now();
      current.expirePending(received);
      if (!current.firstReceipt(kind, topic, gossipId, received)) {
        return Processing.NOOP;
      }
      final Map<String, Object> message = message(topic, gossipId);
      final Processing processing = new Processing(current, kind, message, current.nextId("rx"));
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("receipt", current.ref(processing.receiptId));
      data.put("object_kind", kind.value());
      data.put("message", message);
      data.put("source", "gossip");
      data.put("received", received.toData());
      current.emit(OBJECT_RECEIVED, received, data, Optional.empty());
      current.track(processing, received);
      return processing;
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a CL object receipt", e);
      return Processing.NOOP;
    }
  }

  /**
   * Notes that the signed block or envelope {@code object}, about to be submitted for publication,
   * was produced for a duty of this node ({@code localDuty}), or was submitted through the API by a
   * caller of unknown provenance.
   *
   * @param dutyReference names this node's record of the duty, for a local one
   */
  public static void submitted(
      final Object object, final boolean localDuty, final String dutyReference) {
    final Session current = session;
    if (current != null) {
      current.noteRole(
          object, localDuty ? Role.originator(dutyReference) : Role.of("api_submission"));
      // no network receipt owns this object's import, data availability or execution
      current.linkObject(object, Link.LOCAL);
    }
  }

  /** Notes that {@code object}, received from the network, is about to be published again. */
  public static void republishing(final Object object) {
    final Session current = session;
    if (current != null) {
      current.noteRole(object, Role.of("republication"));
    }
  }

  /**
   * Records that a complete signed {@code object} is handed to gossip publication on {@code topic},
   * before it is encoded. Returns the publication to report the library call and its result on.
   */
  public static Publication publication(
      final ObjectKind kind, final String topic, final Object object) {
    final Session current = session;
    if (current == null) {
      return Publication.NOOP;
    }
    try {
      final TimePoint handoff = current.events.now();
      current.expirePending(handoff);
      final Publication publication =
          new Publication(
              current,
              kind,
              objectData(kind, object, true),
              current.takeRole(object),
              current.nextId("pub"),
              handoff,
              topic);
      current.track(publication, handoff);
      current.notePublication(object, publication);
      return publication;
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a CL object publication", e);
      return Publication.NOOP;
    }
  }

  /**
   * The reference of the processing attempt that decoded {@code object} from gossip, for a record
   * of later work on it: {@code not_applicable} for an object submitted to this node for
   * publication, and {@code not_exposed} when no attempt is known.
   */
  public static Map<String, Object> processingReference(final Object object) {
    final Session current = session;
    if (current == null) {
      return missing("not_exposed");
    }
    return current
        .link(object)
        .map(link -> link.isLocal() ? missing("not_applicable") : current.ref(link.attemptId()))
        .orElseGet(() -> missing("not_exposed"));
  }

  /** How a gossip publication of a signed object closed, for a record that refers to it. */
  public record PublicationResult(
      Map<String, Object> publication, Optional<TimePoint> invoked, String outcome) {}

  /**
   * Calls {@code listener} once the gossip publication of the signed {@code object} closes, at once
   * if it already has. Returns false, and never calls it, when no publication of the object is
   * tracked. A publication abandoned at shutdown never calls it.
   */
  public static boolean whenPublished(
      final Object object, final Consumer<PublicationResult> listener) {
    final Session current = session;
    if (current == null) {
      return false;
    }
    final Optional<Publication> publication = current.publicationOf(object);
    publication.ifPresent(found -> found.whenClosed(listener));
    return publication.isPresent();
  }

  /** The block was imported: its fork choice and store changes are committed. */
  public static void blockImported(final SignedBeaconBlock block) {
    stage(ObjectKind.BEACON_BLOCK, block, "import", "success", "none");
  }

  /** Importing the block failed after it reached fork choice's import step. */
  public static void blockImportFailed(final SignedBeaconBlock block, final String reason) {
    stage(ObjectKind.BEACON_BLOCK, block, "import", "error", reason);
  }

  /** The envelope was imported: its fork choice and store changes are committed. */
  public static void envelopeImported(final SignedExecutionPayloadEnvelope envelope) {
    stage(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, envelope, "import", "success", "none");
  }

  /** Importing the envelope failed after it reached fork choice's import step. */
  public static void envelopeImportFailed(
      final SignedExecutionPayloadEnvelope envelope, final String reason) {
    stage(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, envelope, "import", "error", reason);
  }

  /**
   * The envelope's data availability check decided: {@code success}, or {@code error} or {@code
   * cancelled} with their reason.
   */
  public static void envelopeDataAvailability(
      final SignedExecutionPayloadEnvelope envelope, final String outcome, final String reason) {
    stage(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, envelope, "data_availability", outcome, reason);
  }

  /** The execution layer answered engine_newPayload for the envelope's payload. */
  public static void envelopeExecuted(
      final SignedExecutionPayloadEnvelope envelope, final PayloadStatus status) {
    if (session == null) {
      return;
    }
    final String outcome;
    final String reason;
    if (status.hasFailedExecution()) {
      outcome = "error";
      reason = "rpc_error";
    } else {
      final Optional<ExecutionPayloadStatus> executionStatus = status.getStatus();
      if (executionStatus.isEmpty()) {
        outcome = "error";
        reason = "other";
      } else {
        outcome =
            switch (executionStatus.get()) {
              case VALID -> "valid";
              case INVALID -> "invalid";
              case SYNCING -> "syncing";
              case ACCEPTED -> "accepted";
            };
        reason = outcome.equals("invalid") ? "invalid_object" : "none";
      }
    }
    stage(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, envelope, "execution", outcome, reason);
  }

  /** The reason of a failed block import: invalid input, an execution failure or missing data. */
  public static String importFailureReason(final BlockImportResult.FailureReason failure) {
    return switch (failure) {
      case FAILED_STATE_TRANSITION,
          DESCENDANT_OF_INVALID_BLOCK,
          FAILED_DATA_AVAILABILITY_CHECK_INVALID ->
          "invalid_object";
      case FAILED_EXECUTION_PAYLOAD_EXECUTION -> "rpc_error";
      case FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE -> "timeout";
      default -> "other";
    };
  }

  /**
   * The reason of a failed envelope import: invalid input, an execution failure or missing data.
   */
  public static String importFailureReason(
      final ExecutionPayloadImportResult.FailureReason failure) {
    return switch (failure) {
      case FAILED_VERIFICATION, FAILED_DATA_AVAILABILITY_CHECK_INVALID -> "invalid_object";
      case FAILED_EXECUTION -> "rpc_error";
      case FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE -> "timeout";
      default -> "other";
    };
  }

  /** The processing outcome and reason of a gossip validation result. */
  static Outcome outcome(final InternalValidationResult result) {
    return switch (result.code()) {
      case ACCEPT -> new Outcome("accepted", "none");
      case REJECT -> new Outcome("rejected", "invalid");
      case IGNORE -> new Outcome("ignored", "none");
      case SAVE_FOR_FUTURE -> new Outcome("deferred", "unknown_parent");
    };
  }

  record Outcome(String outcome, String reason) {}

  private static void stage(
      final ObjectKind kind,
      final Object object,
      final String stage,
      final String outcome,
      final String reason) {
    final Session current = session;
    if (current == null) {
      return;
    }
    try {
      final TimePoint observed = current.events.now();
      final Optional<Link> link = current.link(object);
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("stage_id", current.ref(current.nextId("stage")));
      data.put("object_kind", kind.value());
      data.put("object", objectData(kind, object, true));
      data.put("message", link.<Object>map(Link::message).orElseGet(() -> missing("not_exposed")));
      data.put(
          "related_receipt",
          link.<Object>map(
                  l -> l.isLocal() ? missing("not_applicable") : current.ref(l.receiptId()))
              .orElseGet(() -> missing("not_exposed")));
      data.put(
          "related_attempt",
          link.<Object>map(
                  l -> l.isLocal() ? missing("not_applicable") : current.ref(l.attemptId()))
              .orElseGet(() -> missing("not_exposed")));
      data.put("stage", stage);
      data.put("observed", observed.toData());
      data.put("outcome", outcome);
      data.put("reason", reason);
      current.emit(
          OBJECT_STAGE,
          observed,
          data,
          FAILED_STAGE.contains(outcome) ? Optional.of(reason) : Optional.empty());
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a CL object stage", e);
    }
  }

  /**
   * The decoded identity of a block or envelope. A block's root is only included when {@code
   * withBlockRoot}, where hashing it has already been done by the node.
   */
  static Map<String, Object> objectData(
      final ObjectKind kind, final Object object, final boolean withBlockRoot) {
    final Map<String, Object> data = new LinkedHashMap<>();
    switch (object) {
      case SignedBeaconBlock block -> {
        data.put("kind", ObjectKind.BEACON_BLOCK.value());
        data.put("slot", block.getSlot().longValue());
        data.put(
            "beacon_block_root",
            withBlockRoot ? block.getRoot().toHexString() : missing("not_exposed"));
        data.put("proposer_index", block.getProposerIndex().longValue());
      }
      case SignedExecutionPayloadEnvelope envelope -> {
        data.put("kind", ObjectKind.EXECUTION_PAYLOAD_ENVELOPE.value());
        data.put("slot", envelope.getSlot().longValue());
        data.put("beacon_block_root", envelope.getBeaconBlockRoot().toHexString());
        // a decimal string: BUILDER_INDEX_SELF_BUILD is UINT64_MAX
        data.put("builder_index", envelope.getMessage().getBuilderIndex().toString());
        data.put(
            "execution_block_hash",
            envelope.getMessage().getPayload().getBlockHash().toHexString());
        // hashing a large envelope only for telemetry isn't allowed
        data.put("signed_envelope_root", missing("not_exposed"));
      }
      default -> {
        return missing("not_exposed");
      }
    }
    if (!data.get("kind").equals(kind.value())) {
      return missing("not_exposed");
    }
    return data;
  }

  static Map<String, Object> message(final String topic, final Bytes gossipId) {
    final Map<String, Object> message = new LinkedHashMap<>();
    message.put("topic", topic);
    message.put("gossip_id", gossipId.toHexString());
    return message;
  }

  static Map<String, Object> missing(final String reason) {
    final Map<String, Object> missing = new LinkedHashMap<>();
    missing.put("missing", reason);
    return missing;
  }

  private static Map<String, Object> contextData(final Context context, final Session session) {
    final Map<String, Object> data = commonContextData(context, session.processId);
    data.put("coverage", ClMeasurementCoverage.coverage());
    final Map<String, Object> limits = new LinkedHashMap<>();
    limits.put("dedup_slots", (long) DEDUP_SLOTS);
    limits.put("max_tracked_receipts", (long) MAX_TRACKED);
    limits.put("summary_timeout_slots", (long) SUMMARY_TIMEOUT_SLOTS);
    data.put("limits", limits);
    return data;
  }

  /**
   * The context fields every CL context of this process has: the chain, revisions, protocol and
   * clocks.
   */
  static Map<String, Object> commonContextData(final Context context, final String processId) {
    final Map<String, Object> data = new LinkedHashMap<>();
    final Map<String, Object> chain = new LinkedHashMap<>();
    chain.put("genesis_validators_root", context.genesisValidatorsRoot().toHexString());
    chain.put("genesis_time_unix_seconds", context.genesisTime().longValue());
    chain.put("slot_duration_ns", Long.toString(context.slotDuration().toNanos()));
    data.put("chain", chain);
    data.put("client_revision", context.clientVersion());
    data.put(
        "instrumentation_revision", "teku-cl/" + SPEC_REVISION + "/" + context.clientVersion());
    data.put("protocol", "gossipsub");
    data.put("protocol_variant", PROTOCOL_VARIANT);
    data.put("gossip_id_rule", GOSSIP_ID_RULE);
    data.put("deployment_ref", "deployment mapping of this process's eth.node.id");
    final Map<String, Object> clock = new LinkedHashMap<>();
    clock.put("source_process_id", processId);
    // Instant.now(): microseconds on Linux and macOS
    clock.put("wall_resolution_ns", "1000");
    clock.put("monotonic_resolution_ns", "1");
    clock.put("monotonic_origin", "System.nanoTime when the process's telemetry export started");
    data.put("clock", clock);
    return data;
  }

  /** A summary that closes once: when its work is done, or when it expires. */
  interface Lifecycle {
    void expire(TimePoint now);

    void abandon();
  }

  /** The publication role of an object about to be published, and its origin evidence. */
  record Role(String role, Optional<String> dutyReference) {
    static final Role UNKNOWN = new Role("unknown", Optional.empty());

    static Role of(final String role) {
      return new Role(role, Optional.empty());
    }

    static Role originator(final String dutyReference) {
      return new Role("originator", Optional.of(dutyReference));
    }

    Map<String, Object> origin() {
      final Map<String, Object> origin = new LinkedHashMap<>();
      if (dutyReference.isPresent()) {
        origin.put("basis", "local_duty");
        origin.put("reference", dutyReference.get());
      } else {
        origin.put("basis", "unknown");
      }
      return origin;
    }
  }

  /** The receipt and attempt a decoded object came from, for its later stage results. */
  record Link(String receiptId, String attemptId, Map<String, Object> message) {
    /** An object submitted to this node for publication, so not received from the network. */
    static final Link LOCAL = new Link("", "", missing("not_exposed"));

    @SuppressWarnings("ReferenceEquality")
    boolean isLocal() {
      return this == LOCAL;
    }
  }

  /**
   * One processing attempt of a received gossip message: submission to the queue that decodes and
   * validates it, decoding and gossip validation. Closes with the application decision, the queue's
   * refusal, or when it expires.
   */
  public static final class Processing implements Lifecycle {

    public static final Processing NOOP = new Processing(null, null, Map.of(), "");

    private final Session session;
    private final ObjectKind kind;
    private final Map<String, Object> message;
    private final String receiptId;
    private final String attemptId;
    private TimePoint submitted;
    // not_reached, pending (submitted, not yet running), accepted or rejected
    private String admission = "not_reached";
    private TimePoint admissionRefused;
    private TimePoint decodeStarted;
    private TimePoint decodeFinished;
    private TimePoint validationStarted;
    private TimePoint validationFinished;
    private Object decoded;
    private boolean finished;

    private Processing(
        final Session session,
        final ObjectKind kind,
        final Map<String, Object> message,
        final String receiptId) {
      this.session = session;
      this.kind = kind;
      this.message = message;
      this.receiptId = receiptId;
      this.attemptId = session == null ? "" : session.nextId("attempt");
    }

    public boolean isRecording() {
      return session != null;
    }

    /**
     * The attempt is presented to the queue that decodes and validates it: the topic's in-flight
     * limit ahead of the p2p async runner.
     */
    public synchronized void submitted() {
      if (session != null && !finished) {
        submitted = session.events.now();
        admission = "pending";
      }
    }

    /**
     * The queue refused the attempt, being full. Once its worker has started, a refusal further on
     * drops the attempt instead.
     */
    public synchronized void refused() {
      if (session == null || finished) {
        return;
      }
      if (admission.equals("pending")) {
        admission = "rejected";
        admissionRefused = session.events.now();
        finish("not_reached", "none", "resolved");
      } else {
        finish("dropped", "queue_full", "resolved");
      }
    }

    /** The queue's worker starts decoding the message, so the queue accepted it. */
    public synchronized void decodeStarted() {
      if (session != null && !finished) {
        decodeStarted = session.events.now();
        if (admission.equals("pending")) {
          admission = "accepted";
        }
      }
    }

    /** The message decoded to {@code object}, whose later stage results refer to this attempt. */
    public void decoded(final Object object) {
      if (session == null) {
        return;
      }
      synchronized (this) {
        if (finished) {
          return;
        }
        decodeFinished = session.events.now();
        decoded = object;
      }
      session.linkObject(object, new Link(receiptId, attemptId, message));
    }

    /** Decoding failed: the message is rejected without validating it. */
    public synchronized void decodeFailed() {
      if (session != null && !finished && decodeStarted != null) {
        decodeFinished = session.events.now();
      }
      finish("decode_error", "decode_error", "resolved");
    }

    public synchronized void validationStarted() {
      if (session != null && !finished) {
        validationStarted = session.events.now();
      }
    }

    /** Gossip validation returned {@code result}. */
    public synchronized void validated(final InternalValidationResult result) {
      if (session != null && !finished && validationStarted != null) {
        validationFinished = session.events.now();
      }
      final Outcome outcome = outcome(result);
      finish(outcome.outcome(), outcome.reason(), "resolved");
    }

    /** The attempt ended without its gossip validation result, as {@code outcome}. */
    public synchronized void ended(final String outcome, final String reason) {
      finish(outcome, reason, "resolved");
    }

    /** Still decoding or validating when observation ended. */
    @Override
    public synchronized void expire(final TimePoint now) {
      finish("pending", "none", "expired");
    }

    @Override
    public synchronized void abandon() {
      finished = true;
    }

    private void finish(final String outcome, final String reason, final String cause) {
      if (session == null || finished) {
        return;
      }
      finished = true;
      session.untrack(this);
      try {
        final TimePoint closed = session.events.now();
        final boolean wasDecoded = decoded != null;
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("attempt", session.ref(attemptId));
        data.put("receipt", session.ref(receiptId));
        data.put("object_kind", kind.value());
        // validation hashed the block if it accepted it, so its root is cheap then
        data.put(
            "object",
            wasDecoded
                ? objectData(kind, decoded, outcome.equals("accepted"))
                : missing("not_decoded"));
        data.put("message", message);
        data.put("submitted", point(submitted));
        data.put("admission", admissionData());
        data.put("decode_started", point(decodeStarted));
        data.put("decode_finished", point(decodeFinished));
        data.put("validation_started", point(validationStarted));
        data.put("validation_finished", point(validationFinished));
        data.put("outcome", outcome);
        data.put("reason", reason);
        data.put("closed", closed(closed, cause));
        if (kind == ObjectKind.BEACON_BLOCK) {
          // import, data availability and execution are eth.cl.object_stage results
          final Map<String, Object> gaps = new LinkedHashMap<>();
          gaps.put("data_availability", "not_applicable");
          gaps.put("execution", "not_applicable");
          data.put("readiness_gaps", gaps);
        }
        session.emit(
            OBJECT_PROCESSED,
            closed,
            data,
            FAILED_PROCESSING.contains(outcome)
                ? Optional.of(reason.equals("none") ? outcome : reason)
                : admission.equals("rejected") ? Optional.of("queue_full") : Optional.empty());
      } catch (final RuntimeException e) {
        LOG.debug("Could not record a CL object processing attempt", e);
      }
    }

    private Map<String, Object> admissionData() {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("outcome", admission);
      switch (admission) {
        // Only the worker starting is seen, not when the runner queued the attempt
        case "accepted" -> data.put("at", missing("not_exposed"));
        case "rejected" -> {
          data.put("at", admissionRefused.toData());
          data.put("reason", "queue_full");
        }
        default -> {}
      }
      return data;
    }
  }

  /**
   * One gossip publication of a signed object: its handoff, the library publish call and the call's
   * result.
   */
  public static final class Publication implements Lifecycle {

    public static final Publication NOOP =
        new Publication(null, null, Map.of(), Role.UNKNOWN, "", null, "");

    private final Session session;
    private final ObjectKind kind;
    private final Map<String, Object> object;
    private final Role role;
    private final String publicationId;
    private final TimePoint handoff;
    private final String topic;
    private TimePoint invoked;
    private boolean finished;
    private PublicationResult closedResult;
    private final List<Consumer<PublicationResult>> listeners = new ArrayList<>();

    private Publication(
        final Session session,
        final ObjectKind kind,
        final Map<String, Object> object,
        final Role role,
        final String publicationId,
        final TimePoint handoff,
        final String topic) {
      this.session = session;
      this.kind = kind;
      this.object = object;
      this.role = role;
      this.publicationId = publicationId;
      this.handoff = handoff;
      this.topic = topic;
    }

    public boolean isRecording() {
      return session != null;
    }

    /** The encoded message is passed to the gossip library's publish call. */
    public synchronized void invoked() {
      if (session != null && !finished) {
        invoked = session.events.now();
      }
    }

    /**
     * The publish call's result: success, or the contract's reason it failed ({@code duplicate},
     * {@code no_peers} or {@code other}), or {@code encode_error} when encoding failed before the
     * call.
     */
    public synchronized void returned(final Optional<String> failureReason) {
      if (session == null || finished) {
        return;
      }
      final TimePoint at = session.events.now();
      final Map<String, Object> result = new LinkedHashMap<>();
      if (failureReason.isEmpty()) {
        result.put("outcome", "accepted");
      } else if (failureReason.get().equals("duplicate")) {
        result.put("outcome", "duplicate_suppressed");
      } else {
        result.put("outcome", "failed");
      }
      // a failure before the call, such as encoding, is local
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
      listeners.clear();
    }

    void whenClosed(final Consumer<PublicationResult> listener) {
      final PublicationResult result;
      synchronized (this) {
        if (closedResult == null) {
          if (!finished) {
            listeners.add(listener);
          }
          return;
        }
        result = closedResult;
      }
      listener.accept(result);
    }

    private void finish(
        final Map<String, Object> result, final TimePoint closed, final String cause) {
      if (session == null || finished) {
        return;
      }
      finished = true;
      session.untrack(this);
      closedResult =
          new PublicationResult(
              session.ref(publicationId),
              Optional.ofNullable(invoked),
              (String) result.get("outcome"));
      try {
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("publication", session.ref(publicationId));
        data.put("object_kind", kind.value());
        data.put("object", object);
        // jvm-libp2p computes the published message's id but doesn't return it, and recomputing
        // it only for telemetry isn't allowed
        data.put("message", missing("not_exposed"));
        data.put("role", role.role());
        data.put("origin", role.origin());
        data.put("handoff", handoff.toData());
        data.put("invoked", invoked == null ? missing("not_reached") : invoked.toData());
        data.put("result", result);
        data.put("closed", closed(closed, cause));
        session.emit(
            OBJECT_PUBLICATION,
            closed,
            data,
            result.get("outcome").equals("failed")
                ? Optional.of((String) result.get("reason"))
                : Optional.empty());
      } catch (final RuntimeException e) {
        LOG.debug("Could not record a CL object publication of {}", topic, e);
      }
      final List<Consumer<PublicationResult>> waiting = List.copyOf(listeners);
      listeners.clear();
      waiting.forEach(
          listener -> {
            try {
              listener.accept(closedResult);
            } catch (final RuntimeException e) {
              LOG.debug("A CL object publication listener failed", e);
            }
          });
    }
  }

  static Object point(final TimePoint point) {
    return point == null ? missing("not_reached") : point.toData();
  }

  /** When and why a summary closed. */
  static Map<String, Object> closed(final TimePoint at, final String cause) {
    final Map<String, Object> closed = new LinkedHashMap<>();
    closed.put("at", at.toData());
    closed.put("cause", cause);
    return closed;
  }

  /**
   * An object identified by identity, as the same decoded object reaches fork choice. The object is
   * held weakly: a correlation must never keep a block or envelope reachable after the node is done
   * with it. A key whose object was collected matches nothing, and waits to be evicted as the
   * oldest.
   */
  static final class IdentityKey {
    private final WeakReference<Object> value;
    private final int hash;

    IdentityKey(final Object value) {
      this.value = new WeakReference<>(value);
      this.hash = System.identityHashCode(value);
    }

    boolean isCollected() {
      return value.get() == null;
    }

    @Override
    @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
    public boolean equals(final Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof IdentityKey key) || key.hash != hash) {
        return false;
      }
      final Object referent = value.get();
      return referent != null && referent == key.value.get();
    }

    @Override
    public int hashCode() {
      return hash;
    }
  }

  static final class Session {
    private final TelemetryEvents events;
    private final ClMeasurementMetrics metrics;
    private final String processId;
    private final long genesisTimeNanos;
    private final long slotNanos;
    private final AtomicLong nextId = new AtomicLong();
    // first receipts by kind, topic and message id, with the slot they were received in
    private final Map<String, Long> receipts = new LinkedHashMap<>();
    // open summaries, oldest first, with when they began on the monotonic clock
    private final Map<Lifecycle, Long> pending = new LinkedHashMap<>();
    private final Map<IdentityKey, Link> links = new LinkedHashMap<>();
    private final Map<IdentityKey, Role> roles = new LinkedHashMap<>();
    private final Map<IdentityKey, Publication> publications = new LinkedHashMap<>();

    private Session(
        final TelemetryEvents events, final ClMeasurementMetrics metrics, final Context context) {
      this.events = events;
      this.metrics = metrics;
      this.processId = events.now().processId();
      this.genesisTimeNanos = Duration.ofSeconds(context.genesisTime().longValue()).toNanos();
      this.slotNanos = context.slotDuration().toNanos();
    }

    TimePoint now() {
      return events.now();
    }

    String nextId(final String prefix) {
      return prefix + "-" + nextId.incrementAndGet();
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
        events.emit(new TelemetryEvent(eventName, timestamp.unixNanos(), data, errorType));
      } catch (final RuntimeException e) {
        LOG.debug("Could not emit a CL object telemetry event", e);
      }
    }

    private long slotAt(final TimePoint time) {
      return Math.max(0, (time.unixNanos() - genesisTimeNanos) / slotNanos);
    }

    /** Whether this is the message's first receipt within the tracked window. */
    boolean firstReceipt(
        final ObjectKind kind, final String topic, final Bytes gossipId, final TimePoint received) {
      final long slot = slotAt(received);
      final String key = kind.value() + " " + topic + " " + gossipId.toHexString();
      int evicted = 0;
      synchronized (receipts) {
        final Iterator<Long> oldest = receipts.values().iterator();
        while (oldest.hasNext()) {
          if (oldest.next() + DEDUP_SLOTS > slot) {
            break;
          }
          oldest.remove();
        }
        if (receipts.containsKey(key)) {
          return false;
        }
        receipts.put(key, slot);
        final Iterator<String> oldestKey = receipts.keySet().iterator();
        while (receipts.size() > MAX_TRACKED) {
          oldestKey.next();
          oldestKey.remove();
          evicted++;
        }
      }
      for (int i = 0; i < evicted; i++) {
        metrics.lost(OBJECT_RECEIVED, "dedup_eviction");
      }
      return true;
    }

    void track(final Lifecycle lifecycle, final TimePoint since) {
      final List<Lifecycle> evicted = new ArrayList<>();
      synchronized (pending) {
        pending.put(lifecycle, since.monoNanos());
        final Iterator<Lifecycle> oldest = pending.keySet().iterator();
        while (pending.size() > MAX_TRACKED) {
          evicted.add(oldest.next());
          oldest.remove();
        }
      }
      evicted.forEach(
          evictedLifecycle -> {
            evictedLifecycle.abandon();
            metrics.lost(eventOf(evictedLifecycle), "summary_eviction");
          });
    }

    void untrack(final Lifecycle lifecycle) {
      synchronized (pending) {
        pending.remove(lifecycle);
      }
    }

    /** Closes summaries open for {@link #SUMMARY_TIMEOUT_SLOTS} slots. */
    void expirePending(final TimePoint now) {
      final long timeoutNanos = SUMMARY_TIMEOUT_SLOTS * slotNanos;
      final List<Lifecycle> expired = new ArrayList<>();
      synchronized (pending) {
        final Iterator<Map.Entry<Lifecycle, Long>> oldest = pending.entrySet().iterator();
        while (oldest.hasNext()) {
          final Map.Entry<Lifecycle, Long> entry = oldest.next();
          if (now.monoNanos() - entry.getValue() < timeoutNanos) {
            break;
          }
          expired.add(entry.getKey());
          oldest.remove();
        }
      }
      expired.forEach(lifecycle -> lifecycle.expire(now));
    }

    void abandonPending() {
      final List<Lifecycle> abandoned;
      synchronized (pending) {
        abandoned = new ArrayList<>(pending.keySet());
        pending.clear();
      }
      abandoned.forEach(
          lifecycle -> {
            lifecycle.abandon();
            metrics.lost(eventOf(lifecycle), "shutdown");
          });
    }

    private static String eventOf(final Lifecycle lifecycle) {
      return lifecycle instanceof Publication ? OBJECT_PUBLICATION : OBJECT_PROCESSED;
    }

    void linkObject(final Object object, final Link link) {
      int evicted = 0;
      synchronized (links) {
        links.put(new IdentityKey(object), link);
        final Iterator<IdentityKey> oldest = links.keySet().iterator();
        while (links.size() > MAX_TRACKED) {
          // only a correlation whose object is still around could still be needed
          if (!oldest.next().isCollected()) {
            evicted++;
          }
          oldest.remove();
        }
      }
      for (int i = 0; i < evicted; i++) {
        metrics.lost(OBJECT_STAGE, "correlation_eviction");
      }
    }

    Optional<Link> link(final Object object) {
      synchronized (links) {
        return Optional.ofNullable(links.get(new IdentityKey(object)));
      }
    }

    void noteRole(final Object object, final Role role) {
      synchronized (roles) {
        roles.put(new IdentityKey(object), role);
        final Iterator<Role> oldest = roles.values().iterator();
        while (roles.size() > MAX_ROLES) {
          oldest.next();
          oldest.remove();
        }
      }
    }

    void notePublication(final Object object, final Publication publication) {
      synchronized (publications) {
        publications.put(new IdentityKey(object), publication);
        final Iterator<Publication> oldest = publications.values().iterator();
        while (publications.size() > MAX_ROLES) {
          oldest.next();
          oldest.remove();
        }
      }
    }

    Optional<Publication> publicationOf(final Object object) {
      synchronized (publications) {
        return Optional.ofNullable(publications.get(new IdentityKey(object)));
      }
    }

    Role takeRole(final Object object) {
      synchronized (roles) {
        final Role role = roles.remove(new IdentityKey(object));
        return role == null ? Role.UNKNOWN : role;
      }
    }
  }
}
