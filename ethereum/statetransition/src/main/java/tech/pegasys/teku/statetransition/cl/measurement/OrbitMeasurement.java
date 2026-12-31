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

import static tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.missing;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventFamilies;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.logic.versions.pq.block.AttestationSignaturePhase;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq.BlockAttestations;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.IdentityKey;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.PublicationResult;

/**
 * The Orbit telemetry events of registry 0.19.0 (spec/orbit.md of
 * github.com/ethDreamer/pq-measurement-spec), for PQ slots: the proposal duties of the validator
 * client running in this process and how each ended, each block construction attempt with the
 * packing of its ordinary attestation signatures, and the ordinary attestation signature phase of
 * each block validation.
 *
 * <p>Records are emitted only while measuring; every hook is a no-op otherwise.
 */
public final class OrbitMeasurement {

  private static final Logger LOG = LogManager.getLogger();

  public static final String FAMILY = TelemetryEventFamilies.ORBIT.selector();

  static final String CONTEXT = "eth.orbit.context";
  static final String DUTY_SCHEDULED = "eth.orbit.duty_scheduled";
  static final String DUTY_COMPLETED = "eth.orbit.duty_completed";
  static final String PROPOSAL_ATTEMPT = "eth.orbit.proposal_attempt";
  static final String BLOCK_VERIFICATION = "eth.orbit.block_verification";

  /** A duty or construction attempt still open this many slots after its slot expires. */
  static final int TIMEOUT_SLOTS = 2;

  /** The most duties, and the most construction attempts, tracked at once. */
  static final int MAX_TRACKED = 256;

  static final String DUTY_HOOK =
      "Proposer duties of the validator client running in this process. A duty is scheduled when"
          + " the proposer duty loader first assigns a current or future slot to one of its"
          + " validators, late discovery included, and cancelled (reorg, or other when the"
          + " validator is no longer this client's) when a reload for a new dependent root drops"
          + " it before it is performed. It closes when the block production duty resolves:"
          + " failed with the step that failed (the VRF proof and block signing are signing; the"
          + " unsigned block request is construction; the beacon node's refusal or a failed gossip"
          + " publish is publication), or published once the beacon node accepted the signed"
          + " block and its CL gossip publication closed accepted, with published_at its publish"
          + " invocation, or not_exposed without CL publication telemetry. A duty not closed"
          + " "
          + TIMEOUT_SLOTS
          + " slots after its slot closes as unknown and expired. Teku has no proposal deadline"
          + " cutoff, so no duty is missed_deadline. A validator client in a separate process"
          + " records no duties.";

  static final String PACKING_HOOK =
      "SingleAttestationPoolPq.getAttestationsForBlock, called inline by block production:"
          + " started and finished bracket the whole call, including the XMSS check of each"
          + " candidate, grouping and output assembly. selection_cut is when the call takes the"
          + " pool's lock to order its single attestations by priority. Eligible single"
          + " attestations passed is_valid_single_attestation_for_block, after the pool's"
          + " participation and state filters, before the orbit, attestation and signature caps,"
          + " with scope examined when the signature budget stopped the scan early. ordinary_limit"
          + " is MAX_ATTESTATION_SIGNATURES_PER_BLOCK, which attester slashings do not count towards."
          + " The packing is joined to the only open construction attempt for its slot; an"
          + " ambiguous join leaves it unrecorded.";

  static final String VERIFICATION_HOOK =
      "The attestation signature phase of BlockProcessorPq, as fork choice imports a block,"
          + " inline on the fork choice thread: started before the first attestation is indexed"
          + " and checked, finished with the phase's decision. A position counts as fresh when its"
          + " XMSS verification begins; Teku keeps no verified signature cache, so cache_hits is a"
          + " known zero. input_signatures is summed from the indexed attestations the phase walks,"
          + " and is not exposed when an invalid signature stops it early. A block refused by fork"
          + " choice's preconditions, or failing processing or its block signature before the"
          + " phase, is not_reached with early_gate. The block signature, RANDAO VRF proof,"
          + " slashings and bid are outside the phase.";

  /** The spec revision the records follow. */
  static final String SPEC_REVISION = ClMeasurement.SPEC_REVISION;

  private static volatile Session session;

  private OrbitMeasurement() {}

  /**
   * The effective signature caps of the fork, as the context reports them. Izar has no cap for
   * attester slashings, whose field the record requires.
   */
  public record SignatureLimits(
      long total, long orbit, long attesterSlashing, long xmssSignatureBytes) {}

  /** What the context record says about the chain, the fork and this client. */
  public record Context(
      ClMeasurement.Context chain, Bytes4 forkDigest, SignatureLimits signatureLimits) {}

  /** A slot's proposer, as a proposer duty loader got it, with the key of a local validator. */
  public record Proposer(UInt64 slot, UInt64 proposerIndex, Optional<BLSPublicKey> localKey) {}

  /** Starts measuring, publishing the context record first, if the orbit family is enabled. */
  public static synchronized void start(
      final Context context,
      final Spec spec,
      final TelemetryEvents events,
      final ClMeasurementMetrics metrics) {
    stop();
    if (!events.isEnabled(FAMILY)) {
      return;
    }
    final Session started = new Session(events, metrics, spec, context);
    started.publishContext(context);
    session = started;
    LOG.info("Exporting Orbit telemetry events as process {}", started.processId);
  }

  /** Publishes a new context when the fork digest or signature limits have changed. */
  public static synchronized void update(final Context context) {
    final Session current = session;
    if (current != null && !current.context.equals(context)) {
      current.publishContext(context);
    }
  }

  /**
   * Stops measuring. Open duties and attempts are abandoned and counted as lost, with no synthetic
   * result.
   */
  public static synchronized void stop() {
    final Session current = session;
    session = null;
    if (current != null) {
      current.abandon();
    }
  }

  public static boolean isEnabled() {
    return session != null;
  }

  /** Closes duties and attempts open too long. */
  public static void onSlot(final UInt64 slot) {
    final Session current = session;
    if (current != null) {
      try {
        current.expire(slot);
      } catch (final RuntimeException e) {
        LOG.debug("Could not expire Orbit telemetry summaries", e);
      }
    }
  }

  /**
   * The proposer duty loader got the proposers of {@code epoch}. Schedules a duty for each slot
   * from the current one on whose proposer is a validator of this process and has none yet, and
   * cancels the duties of the epoch not yet performed whose slot is no longer this validator's:
   * with reason reorg when another validator now proposes, and other when the validator is no
   * longer this process's.
   */
  public static void proposerDutiesLoaded(final UInt64 epoch, final List<Proposer> proposers) {
    final Session current = session;
    if (current != null) {
      try {
        current.proposerDutiesLoaded(epoch, proposers);
      } catch (final RuntimeException e) {
        LOG.debug("Could not record proposer duties", e);
      }
    }
  }

  /**
   * The block production duty of the validator with {@code validatorKey} for {@code slot} begins.
   * Returns its run, to report the duty's progress and outcome on, or a no-op when the duty isn't
   * tracked.
   */
  public static DutyRun dutyStarted(final UInt64 slot, final BLSPublicKey validatorKey) {
    final Session current = session;
    if (current == null) {
      return DutyRun.NOOP;
    }
    try {
      return current.startDuty(slot, validatorKey);
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a proposal duty", e);
      return DutyRun.NOOP;
    }
  }

  /** A block construction attempt for {@code slot} begins, before any root exists. */
  public static Attempt proposalAttempt(final UInt64 slot) {
    final Session current = session;
    if (current == null || !current.isPq(slot)) {
      return Attempt.NOOP;
    }
    try {
      return current.openAttempt(slot);
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a proposal attempt", e);
      return Attempt.NOOP;
    }
  }

  /**
   * The ordinary attestation packer is called for a block at {@code slot}. Returns the packing, to
   * report its selection cut and result on, joined to the only open construction attempt for the
   * slot, or a no-op when there is none or more than one.
   */
  public static Packing packing(final UInt64 slot) {
    final Session current = session;
    if (current == null) {
      return Packing.NOOP;
    }
    try {
      return current.packing(slot);
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a packing", e);
      return Packing.NOOP;
    }
  }

  /**
   * The validation of the decoded {@code block}, which can check its ordinary attestation
   * signatures, begins. Returns the observer of its attestation signature phase, whose {@link
   * Verification#close()} emits the record, or a no-op before PQ or when not measuring.
   */
  public static Verification verification(final SignedBeaconBlock block) {
    final Session current = session;
    if (current == null || !current.isPq(block.getSlot())) {
      return Verification.NOOP;
    }
    try {
      return new Verification(current, block);
    } catch (final RuntimeException e) {
      LOG.debug("Could not record a block verification", e);
      return Verification.NOOP;
    }
  }

  static Object root(final Optional<Bytes32> root, final String missingReason) {
    return root.<Object>map(Bytes32::toHexString).orElseGet(() -> missing(missingReason));
  }

  static Map<String, Object> closed(final TimePoint at, final String cause) {
    return ClMeasurement.closed(at, cause);
  }

  private static Map<String, Object> contextData(final Context context, final String processId) {
    final Map<String, Object> common = ClMeasurement.commonContextData(context.chain(), processId);
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("chain", common.get("chain"));
    data.put("fork_digest", context.forkDigest().toHexString());
    data.put("client_revision", common.get("client_revision"));
    data.put(
        "instrumentation_revision",
        "teku-orbit/" + SPEC_REVISION + "/" + context.chain().clientVersion());
    data.put("deployment_ref", common.get("deployment_ref"));
    data.put("clock", common.get("clock"));
    final Map<String, Object> hooks = new LinkedHashMap<>();
    hooks.put("duty", hook(DUTY_HOOK));
    hooks.put("packing", hook(PACKING_HOOK));
    hooks.put("verification", hook(VERIFICATION_HOOK));
    data.put("hooks", hooks);
    final SignatureLimits limits = context.signatureLimits();
    final Map<String, Object> signatureLimits = new LinkedHashMap<>();
    signatureLimits.put("total", limits.total());
    signatureLimits.put("orbit", limits.orbit());
    signatureLimits.put("attester_slashing", limits.attesterSlashing());
    signatureLimits.put("xmss_signature_bytes", limits.xmssSignatureBytes());
    data.put("signature_limits", signatureLimits);
    return data;
  }

  private static Map<String, Object> hook(final String description) {
    final Map<String, Object> hook = new LinkedHashMap<>();
    hook.put("status", "available");
    hook.put("description", description);
    return hook;
  }

  /**
   * One proposal duty of a validator of this process: scheduled once, then closed once, when its
   * block production duty resolves, when a reload drops it, or when it expires.
   */
  static final class Duty {
    private final Session session;
    private final String id;
    private final UInt64 slot;
    private final UInt64 proposerIndex;
    private final BLSPublicKey validatorKey;
    private boolean performing;
    private boolean closed;
    private String stage = "other";
    // not_reached until the duty asks for a block
    private Object attempt = missing("not_reached");
    private Optional<Bytes32> blockRoot = Optional.empty();

    private Duty(
        final Session session,
        final String id,
        final UInt64 slot,
        final UInt64 proposerIndex,
        final BLSPublicKey validatorKey) {
      this.session = session;
      this.id = id;
      this.slot = slot;
      this.proposerIndex = proposerIndex;
      this.validatorKey = validatorKey;
    }

    private Map<String, Object> identity() {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("duty", session.ref(id));
      data.put("revision", 0L);
      data.put("slot", slot.longValue());
      data.put("proposer_index", proposerIndex.longValue());
      return data;
    }

    void scheduled(final TimePoint known) {
      final Map<String, Object> data = identity();
      data.put("known", known.toData());
      data.put("scheduled_publish_unix_ns", Long.toUnsignedString(session.slotStartNanos(slot)));
      session.emit(DUTY_SCHEDULED, known, data, Optional.empty());
    }

    synchronized void stage(final String stage) {
      this.stage = stage;
      if (stage.equals("construction")) {
        attempt = missing("not_exposed");
      }
    }

    synchronized void constructed(final Object block) {
      attempt = session.attemptOf(block).<Object>map(ref -> ref).orElse(missing("not_exposed"));
    }

    synchronized void publishing(final Bytes32 root) {
      stage = "publication";
      blockRoot = Optional.of(root);
    }

    void published(final SignedBeaconBlock signedBlock) {
      synchronized (this) {
        if (closed) {
          return;
        }
      }
      if (!ClMeasurement.whenPublished(signedBlock, this::publicationClosed)) {
        close("published", "none", missing("not_exposed"), missing("not_exposed"));
      }
    }

    private void publicationClosed(final PublicationResult result) {
      if (result.outcome().equals("accepted") || result.outcome().equals("pending")) {
        close(
            "published",
            "none",
            result.publication(),
            result.invoked().<Object>map(TimePoint::toData).orElse(missing("not_exposed")));
      } else {
        close("failed", "publication", result.publication(), missing("not_reached"));
      }
    }

    void failed() {
      final String reason;
      synchronized (this) {
        reason =
            switch (stage) {
              case "signing", "construction", "publication" -> stage;
              default -> "other";
            };
      }
      close(
          "failed",
          reason,
          missing(reason.equals("publication") ? "not_exposed" : "not_reached"),
          missing("not_reached"));
    }

    void cancelled(final String reason) {
      close("cancelled", reason, missing("not_reached"), missing("not_reached"));
    }

    void expire(final TimePoint now) {
      final String unobserved;
      synchronized (this) {
        // a block sent to publish may have been published unobserved
        unobserved = stage.equals("publication") ? "not_exposed" : "not_reached";
      }
      finish(now, "expired", "unknown", "none", missing(unobserved), missing(unobserved));
    }

    private void close(
        final String outcome,
        final String reason,
        final Object clPublication,
        final Object publishedAt) {
      finish(session.now(), "resolved", outcome, reason, clPublication, publishedAt);
    }

    private void finish(
        final TimePoint at,
        final String cause,
        final String outcome,
        final String reason,
        final Object clPublication,
        final Object publishedAt) {
      final Map<String, Object> data = identity();
      synchronized (this) {
        if (closed) {
          return;
        }
        closed = true;
        data.put("closed", closed(at, cause));
        data.put("outcome", outcome);
        data.put("reason", reason);
        data.put("proposal_attempt", attempt);
        data.put(
            "block_root",
            root(blockRoot, outcome.equals("published") ? "not_exposed" : "not_reached"));
        data.put("cl_publication", clPublication);
        data.put("published_at", publishedAt);
      }
      session.untrackDuty(this);
      session.emit(
          DUTY_COMPLETED,
          at,
          data,
          outcome.equals("failed") ? Optional.of(reason) : Optional.empty());
    }

    synchronized boolean isClosed() {
      return closed;
    }
  }

  /** The progress of one block production duty, as its steps begin and end. */
  public static final class DutyRun {

    public static final DutyRun NOOP = new DutyRun(null);

    private final Duty duty;

    private DutyRun(final Duty duty) {
      this.duty = duty;
    }

    /** The VRF proof or RANDAO reveal is being computed. */
    public void signingRandaoReveal() {
      if (duty != null) {
        duty.stage("signing");
      }
    }

    /** The unsigned block is requested from the beacon node. */
    public void constructing() {
      if (duty != null) {
        duty.stage("construction");
      }
    }

    /** The beacon node returned the unsigned {@code block}, which is now being signed. */
    public void constructed(final BeaconBlock block) {
      if (duty != null) {
        duty.constructed(block);
        duty.stage("signing");
      }
    }

    /** The block, signed as {@code blockRoot}, is sent to the beacon node to publish. */
    public void publishing(final Bytes32 blockRoot) {
      if (duty != null) {
        duty.publishing(blockRoot);
      }
    }

    /**
     * The beacon node accepted {@code signedBlock} for publication; the duty closes when its CL
     * gossip publication does.
     */
    public void published(final SignedBeaconBlock signedBlock) {
      if (duty != null) {
        duty.published(signedBlock);
      }
    }

    /** The duty failed at the step it had reached. */
    public void failed() {
      if (duty != null) {
        duty.failed();
      }
    }
  }

  /** The packing of one construction attempt, as the packer reports it. */
  record PackingResult(
      TimePoint started,
      Optional<TimePoint> selectionCut,
      TimePoint finished,
      Optional<BlockAttestations> packed) {

    Map<String, Object> toData() {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put(
          "selection_cut",
          selectionCut.<Object>map(TimePoint::toData).orElse(missing("not_exposed")));
      data.put("started", started.toData());
      data.put("finished", finished.toData());
      data.put("outcome", packed.isPresent() ? "completed" : "failed");
      final Map<String, Object> eligible = new LinkedHashMap<>();
      final Map<String, Object> selected = new LinkedHashMap<>();
      final Map<String, Object> slashings = new LinkedHashMap<>();
      if (packed.isPresent()) {
        final BlockAttestations attestations = packed.get();
        eligible.put("scope", attestations.grouping().examinedAll() ? "snapshot" : "examined");
        eligible.put("core", attestations.grouping().eligibleCore());
        eligible.put("orbit", attestations.grouping().eligibleOrbit());
        selected.put("core", attestations.grouping().selectedCore());
        selected.put("orbit", attestations.grouping().selectedOrbit());
        slashings.put("reserved", missing("not_applicable"));
        slashings.put("selected", missing("not_applicable"));
        data.put("eligible", eligible);
        data.put("selected", selected);
        data.put("attester_slashing", slashings);
        data.put("ordinary_limit", attestations.signatureBudget());
      } else {
        eligible.put("scope", "not_exposed");
        eligible.put("core", missing("not_exposed"));
        eligible.put("orbit", missing("not_exposed"));
        selected.put("core", missing("not_reached"));
        selected.put("orbit", missing("not_reached"));
        slashings.put("reserved", missing("not_applicable"));
        slashings.put("selected", missing("not_exposed"));
        data.put("eligible", eligible);
        data.put("selected", selected);
        data.put("attester_slashing", slashings);
        data.put("ordinary_limit", missing("not_exposed"));
      }
      return data;
    }

    static Map<String, Object> missingData(final String outcome, final String reason) {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("selection_cut", missing(reason));
      data.put("started", missing(reason));
      data.put("finished", missing(reason));
      data.put("outcome", outcome);
      final Map<String, Object> eligible = new LinkedHashMap<>();
      eligible.put("scope", reason);
      eligible.put("core", missing(reason));
      eligible.put("orbit", missing(reason));
      data.put("eligible", eligible);
      final Map<String, Object> selected = new LinkedHashMap<>();
      selected.put("core", missing(reason));
      selected.put("orbit", missing(reason));
      data.put("selected", selected);
      final Map<String, Object> slashings = new LinkedHashMap<>();
      slashings.put("reserved", missing("not_applicable"));
      slashings.put("selected", missing(reason));
      data.put("attester_slashing", slashings);
      data.put("ordinary_limit", missing(reason));
      return data;
    }
  }

  /** One block construction attempt: allocated when it begins, emitted once when it resolves. */
  public static final class Attempt {

    public static final Attempt NOOP = new Attempt(null, "", UInt64.ZERO);

    private final Session session;
    private final String id;
    private final UInt64 slot;
    private Optional<Bytes32> parentRoot = Optional.empty();
    private Optional<UInt64> proposerIndex = Optional.empty();
    private Optional<PackingResult> packing = Optional.empty();
    private boolean closed;

    private Attempt(final Session session, final String id, final UInt64 slot) {
      this.session = session;
      this.id = id;
      this.slot = slot;
    }

    public boolean isRecording() {
      return session != null;
    }

    /** The parent was chosen and the proposer is known, before packing. */
    public synchronized void prepared(
        final Bytes32 parentRoot, final Supplier<UInt64> proposerIndex) {
      if (session != null && !closed) {
        this.parentRoot = Optional.of(parentRoot);
        this.proposerIndex = Optional.of(proposerIndex.get());
      }
    }

    synchronized void packed(final PackingResult result) {
      if (!closed) {
        packing = Optional.of(result);
      }
    }

    /** Construction built the unsigned {@code block}, whose root block production computed. */
    public void built(final BeaconBlock block) {
      if (session == null) {
        return;
      }
      synchronized (this) {
        parentRoot = Optional.of(block.getParentRoot());
        proposerIndex = Optional.of(block.getProposerIndex());
      }
      session.noteAttempt(block, session.ref(id));
      finish(session.now(), "resolved", "built", "none", Optional.of(block.getRoot()));
    }

    /** Construction failed. */
    public void failed() {
      if (session != null) {
        finish(session.now(), "resolved", "failed", "construction", Optional.empty());
      }
    }

    void expire(final TimePoint now) {
      finish(now, "expired", "unknown", "none", Optional.empty());
    }

    private void finish(
        final TimePoint at,
        final String cause,
        final String outcome,
        final String reason,
        final Optional<Bytes32> candidateRoot) {
      final Map<String, Object> data = new LinkedHashMap<>();
      synchronized (this) {
        if (closed) {
          return;
        }
        closed = true;
        session.untrackAttempt(this);
        if (proposerIndex.isEmpty()) {
          // a record needs the proposer, which an attempt that failed before its state was ready
          // never learnt
          session.metrics.lost(PROPOSAL_ATTEMPT, "proposer_unknown");
          return;
        }
        data.put("attempt", session.ref(id));
        data.put("duty", missing("not_exposed"));
        data.put("slot", slot.longValue());
        data.put("proposer_index", proposerIndex.get().longValue());
        data.put("closed", closed(at, cause));
        data.put("outcome", outcome);
        data.put("reason", reason);
        data.put("candidate_root", root(candidateRoot, "not_reached"));
        data.put(
            "packing",
            packing
                .map(PackingResult::toData)
                .orElseGet(
                    () ->
                        outcome.equals("built")
                            ? PackingResult.missingData("unknown", "not_exposed")
                            : PackingResult.missingData("not_reached", "not_reached")));
        data.put("parent_root", root(parentRoot, "not_reached"));
      }
      session.emit(
          PROPOSAL_ATTEMPT,
          at,
          data,
          outcome.equals("failed") ? Optional.of(reason) : Optional.empty());
    }
  }

  /** One call of the ordinary attestation packer, for the construction attempt it serves. */
  public static final class Packing {

    public static final Packing NOOP = new Packing(null, null, null);

    private final Session session;
    private final Attempt attempt;
    private final TimePoint started;
    private TimePoint selectionCut;

    private Packing(final Session session, final Attempt attempt, final TimePoint started) {
      this.session = session;
      this.attempt = attempt;
      this.started = started;
    }

    /** The packer fixed the input snapshot it selects from. */
    public synchronized void selectionCut() {
      if (session != null && selectionCut == null) {
        selectionCut = session.now();
      }
    }

    /** The packer returned {@code packed}, its output assembled. */
    public void completed(final BlockAttestations packed) {
      if (session != null) {
        attempt.packed(
            new PackingResult(
                started, Optional.ofNullable(cut()), session.now(), Optional.of(packed)));
      }
    }

    /** The packer threw. */
    public void failed() {
      if (session != null) {
        attempt.packed(
            new PackingResult(
                started, Optional.ofNullable(cut()), session.now(), Optional.empty()));
      }
    }

    private synchronized TimePoint cut() {
      return selectionCut;
    }
  }

  /**
   * One validation attempt of a decoded block that can check its ordinary attestation signatures,
   * observing that phase on the validating thread.
   */
  public static final class Verification implements AttestationSignaturePhase.Observer {

    public static final Verification NOOP = new Verification();

    private final Session session;
    private final String id;
    private final UInt64 slot;
    private final Bytes32 blockRoot;
    private final Map<String, Object> clProcessing;
    private TimePoint started;
    private TimePoint finished;
    private long freshVerifications;
    private OptionalLong inputSignatures = OptionalLong.empty();
    private String outcome = "unknown";
    private boolean closed;

    private Verification() {
      this.session = null;
      this.id = "";
      this.slot = UInt64.ZERO;
      this.blockRoot = Bytes32.ZERO;
      this.clProcessing = Map.of();
    }

    private Verification(final Session session, final SignedBeaconBlock block) {
      this.session = session;
      this.id = session.nextId("verify");
      this.slot = block.getSlot();
      this.blockRoot = block.getRoot();
      this.clProcessing = ClMeasurement.processingReference(block);
    }

    public boolean isRecording() {
      return session != null;
    }

    @Override
    public void phaseStarted() {
      if (session != null) {
        started = session.now();
      }
    }

    @Override
    public void verificationStarted() {
      if (session != null) {
        freshVerifications++;
      }
    }

    @Override
    public void phaseFinished(final boolean valid, final OptionalLong inputSignatures) {
      if (session != null) {
        finished = session.now();
        this.inputSignatures = inputSignatures;
        outcome = valid ? "valid" : "invalid";
      }
    }

    @Override
    public void phaseFailed(final RuntimeException error) {
      if (session != null) {
        finished = session.now();
        outcome = "failed";
      }
    }

    /** The validation attempt ended; emits its record. */
    public void close() {
      if (session == null || closed) {
        return;
      }
      closed = true;
      try {
        emit();
      } catch (final RuntimeException e) {
        LOG.debug("Could not record a block verification", e);
      }
    }

    private void emit() {
      final TimePoint at = finished == null ? session.now() : finished;
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("attempt", session.ref(id));
      data.put("slot", slot.longValue());
      data.put("block_root", blockRoot.toHexString());
      data.put("cl_processing", clProcessing);
      data.put("closed", closed(at, "resolved"));
      final String reason;
      if (started == null) {
        // an earlier gate ended validation before the phase
        data.put("outcome", "not_reached");
        reason = "early_gate";
        data.put("reason", reason);
        data.put("started", missing("not_reached"));
        data.put("finished", missing("not_reached"));
        data.put("counts_coverage", "not_reached");
        data.put("input_signatures", missing("not_exposed"));
        data.put("fresh_verifications", missing("not_reached"));
        data.put("cache_hits", missing("not_reached"));
      } else {
        final String phaseOutcome = finished == null ? "failed" : outcome;
        reason =
            switch (phaseOutcome) {
              case "valid" -> "none";
              case "invalid" -> "invalid_signature";
              default -> finished == null ? "other" : "backend_error";
            };
        data.put("outcome", phaseOutcome);
        data.put("reason", reason);
        final boolean noVerificationCall =
            phaseOutcome.equals("valid") && inputSignatures.equals(OptionalLong.of(0));
        data.put("started", noVerificationCall ? missing("not_applicable") : started.toData());
        data.put(
            "finished",
            noVerificationCall
                ? missing("not_applicable")
                : finished == null ? missing("not_exposed") : finished.toData());
        data.put("counts_coverage", "complete");
        data.put(
            "input_signatures",
            inputSignatures.isPresent()
                ? (Object) inputSignatures.getAsLong()
                : missing("not_exposed"));
        data.put("fresh_verifications", freshVerifications);
        data.put("cache_hits", 0L);
      }
      final String recordOutcome = (String) data.get("outcome");
      session.emit(
          BLOCK_VERIFICATION,
          at,
          data,
          recordOutcome.equals("invalid") || recordOutcome.equals("failed")
              ? Optional.of(reason)
              : Optional.empty());
    }
  }

  static final class Session {
    private final TelemetryEvents events;
    private final ClMeasurementMetrics metrics;
    private final Spec spec;
    private final String processId;
    private final long genesisTimeNanos;
    private final long slotNanos;
    private final AtomicLong nextId = new AtomicLong();
    private volatile Context context;
    // open duties, oldest first
    private final List<Duty> duties = new ArrayList<>();
    // open construction attempts, oldest first
    private final List<Attempt> attempts = new ArrayList<>();
    // built blocks, for the duty that signs them to find their attempt
    private final Map<IdentityKey, Map<String, Object>> attemptsByBlock = new LinkedHashMap<>();

    private Session(
        final TelemetryEvents events,
        final ClMeasurementMetrics metrics,
        final Spec spec,
        final Context context) {
      this.events = events;
      this.metrics = metrics;
      this.spec = spec;
      this.context = context;
      this.processId = events.now().processId();
      this.genesisTimeNanos =
          Duration.ofSeconds(context.chain().genesisTime().longValue()).toNanos();
      this.slotNanos = context.chain().slotDuration().toNanos();
    }

    void publishContext(final Context context) {
      this.context = context;
      events.publishContext(
          TelemetryEvent.of(CONTEXT, now().unixNanos(), contextData(context, processId)));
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

    boolean isPq(final UInt64 slot) {
      return spec.atSlot(slot).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR);
    }

    long slotStartNanos(final UInt64 slot) {
      return genesisTimeNanos + slot.longValue() * slotNanos;
    }

    private UInt64 slotAt(final TimePoint time) {
      return UInt64.valueOf(Math.max(0, (time.unixNanos() - genesisTimeNanos) / slotNanos));
    }

    void emit(
        final String eventName,
        final TimePoint timestamp,
        final Map<String, Object> data,
        final Optional<String> errorType) {
      try {
        events.emit(new TelemetryEvent(eventName, timestamp.unixNanos(), data, errorType));
      } catch (final RuntimeException e) {
        LOG.debug("Could not emit an Orbit telemetry event", e);
      }
    }

    void proposerDutiesLoaded(final UInt64 epoch, final List<Proposer> proposers) {
      final TimePoint now = now();
      final UInt64 currentSlot = slotAt(now);
      final UInt64 fromSlot = spec.computeStartSlotAtEpoch(epoch);
      final UInt64 toSlot = spec.computeStartSlotAtEpoch(epoch.increment());
      final Map<UInt64, Proposer> proposerBySlot = new LinkedHashMap<>();
      proposers.forEach(proposer -> proposerBySlot.put(proposer.slot(), proposer));
      final List<Map.Entry<Duty, String>> cancelled = new ArrayList<>();
      final List<Duty> scheduled = new ArrayList<>();
      final List<Duty> evicted = new ArrayList<>();
      synchronized (duties) {
        for (final Duty duty : duties) {
          if (duty.performing
              || duty.slot.isLessThan(fromSlot)
              || !duty.slot.isLessThan(toSlot)
              || !proposerBySlot.containsKey(duty.slot)) {
            continue;
          }
          final Proposer proposer = proposerBySlot.get(duty.slot);
          if (!proposer.proposerIndex().equals(duty.proposerIndex)) {
            cancelled.add(Map.entry(duty, "reorg"));
          } else if (proposer.localKey().isEmpty()) {
            cancelled.add(Map.entry(duty, "other"));
          }
        }
        for (final Proposer proposer : proposers) {
          if (proposer.localKey().isEmpty()
              || !isPq(proposer.slot())
              || proposer.slot().isLessThan(currentSlot)
              || proposer.slot().isLessThan(fromSlot)
              || !proposer.slot().isLessThan(toSlot)
              || findDuty(proposer.slot(), proposer.proposerIndex()).isPresent()) {
            continue;
          }
          final Duty duty =
              new Duty(
                  this,
                  nextId("duty"),
                  proposer.slot(),
                  proposer.proposerIndex(),
                  proposer.localKey().get());
          duties.add(duty);
          scheduled.add(duty);
        }
        final Iterator<Duty> oldest = duties.iterator();
        while (duties.size() > MAX_TRACKED) {
          evicted.add(oldest.next());
          oldest.remove();
        }
      }
      cancelled.forEach(entry -> entry.getKey().cancelled(entry.getValue()));
      scheduled.forEach(duty -> duty.scheduled(now));
      evicted.forEach(
          duty -> {
            if (!duty.isClosed()) {
              metrics.lost(DUTY_COMPLETED, "tracking_eviction");
            }
          });
    }

    private Optional<Duty> findDuty(final UInt64 slot, final UInt64 proposerIndex) {
      return duties.stream()
          .filter(duty -> duty.slot.equals(slot) && duty.proposerIndex.equals(proposerIndex))
          .findFirst();
    }

    DutyRun startDuty(final UInt64 slot, final BLSPublicKey validatorKey) {
      synchronized (duties) {
        for (final Duty duty : duties) {
          if (!duty.performing
              && duty.slot.equals(slot)
              && duty.validatorKey.equals(validatorKey)) {
            duty.performing = true;
            return new DutyRun(duty);
          }
        }
      }
      return DutyRun.NOOP;
    }

    void untrackDuty(final Duty duty) {
      synchronized (duties) {
        duties.remove(duty);
      }
    }

    Attempt openAttempt(final UInt64 slot) {
      final Attempt attempt = new Attempt(this, nextId("build"), slot);
      final List<Attempt> evicted = new ArrayList<>();
      synchronized (attempts) {
        attempts.add(attempt);
        final Iterator<Attempt> oldest = attempts.iterator();
        while (attempts.size() > MAX_TRACKED) {
          evicted.add(oldest.next());
          oldest.remove();
        }
      }
      evicted.forEach(__ -> metrics.lost(PROPOSAL_ATTEMPT, "tracking_eviction"));
      return attempt;
    }

    void untrackAttempt(final Attempt attempt) {
      synchronized (attempts) {
        attempts.remove(attempt);
      }
    }

    Packing packing(final UInt64 slot) {
      final List<Attempt> forSlot;
      synchronized (attempts) {
        forSlot = attempts.stream().filter(attempt -> attempt.slot.equals(slot)).toList();
      }
      if (forSlot.size() != 1) {
        return Packing.NOOP;
      }
      return new Packing(this, forSlot.getFirst(), now());
    }

    void noteAttempt(final Object block, final Map<String, Object> ref) {
      synchronized (attemptsByBlock) {
        attemptsByBlock.put(new IdentityKey(block), ref);
        final Iterator<IdentityKey> oldest = attemptsByBlock.keySet().iterator();
        while (attemptsByBlock.size() > MAX_TRACKED) {
          oldest.next();
          oldest.remove();
        }
      }
    }

    Optional<Map<String, Object>> attemptOf(final Object block) {
      synchronized (attemptsByBlock) {
        return Optional.ofNullable(attemptsByBlock.get(new IdentityKey(block)));
      }
    }

    void expire(final UInt64 slot) {
      final TimePoint now = now();
      final List<Duty> expiredDuties = new ArrayList<>();
      synchronized (duties) {
        for (final Duty duty : duties) {
          if (duty.slot.plus(TIMEOUT_SLOTS).isLessThan(slot)) {
            expiredDuties.add(duty);
          }
        }
      }
      expiredDuties.forEach(duty -> duty.expire(now));
      final List<Attempt> expiredAttempts = new ArrayList<>();
      synchronized (attempts) {
        for (final Attempt attempt : attempts) {
          if (attempt.slot.plus(TIMEOUT_SLOTS).isLessThan(slot)) {
            expiredAttempts.add(attempt);
          }
        }
      }
      expiredAttempts.forEach(attempt -> attempt.expire(now));
    }

    void abandon() {
      final int openDuties;
      synchronized (duties) {
        openDuties = duties.size();
        duties.clear();
      }
      final int openAttempts;
      synchronized (attempts) {
        openAttempts = attempts.size();
        attempts.clear();
      }
      for (int i = 0; i < openDuties; i++) {
        metrics.lost(DUTY_COMPLETED, "shutdown");
      }
      for (int i = 0; i < openAttempts; i++) {
        metrics.lost(PROPOSAL_ATTEMPT, "shutdown");
      }
    }
  }
}
