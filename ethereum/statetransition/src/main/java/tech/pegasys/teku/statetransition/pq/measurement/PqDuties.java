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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Missing;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Session;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Time;

/**
 * The PQ duty events of eth.telemetry/0.3: {@code pq.duty_scheduled} when this node learns of a
 * committee aggregation or block proposal duty, and {@code pq.duty_completed} when one closes.
 *
 * <p>The beacon node tracks the duties, whether its validator client runs in process or not: a
 * committee duty is known when the validator client subscribes as the committee's aggregator, a
 * proposal duty when the pool finds the slot's proposer connected. Each duty closes at most once
 * per revision, at an explicit terminal condition; one without is left unfinished, as the contract
 * requires, since the beacon node isn't told when its validator client drops a duty.
 */
public final class PqDuties {

  static final String DUTY_SCHEDULED = "pq.duty_scheduled";
  static final String DUTY_COMPLETED = "pq.duty_completed";

  /** The most duties tracked at once; the oldest is forgotten, unfinished, beyond this. */
  static final int MAX_DUTIES = 4096;

  /** The most attester duties remembered while waiting for their aggregator's subscription. */
  static final int MAX_ATTESTER_DUTIES = 16_384;

  private PqDuties() {}

  /**
   * A validator's attester duty at a PQ slot, as the beacon node served it: what its committee
   * duty's schedule is if it subscribes as the aggregator.
   *
   * @param collectionUnixNanos when the aggregator's collection closes, by its position
   * @param broadcastUnixNanos when the aggregator's aggregate is due, by its position
   */
  public record AttesterDuty(
      UInt64 slot,
      int validatorIndex,
      int committeeIndex,
      int aggregatorPosition,
      int committeeMembers,
      int committeesPerSlot,
      long collectionUnixNanos,
      long broadcastUnixNanos) {}

  /** An aggregator's committee subscription for {@code slot}. */
  public record AggregatorSubscription(UInt64 slot, int committeeIndex, int validatorIndex) {}

  /** Remembers attester duties served, for the subscriptions of the aggregators among them. */
  public static void attesterDutiesServed(final Collection<AttesterDuty> duties) {
    final Session session = PqMeasurement.currentSession();
    if (session != null && !duties.isEmpty()) {
      session.duties().rememberAttesterDuties(duties);
    }
  }

  /**
   * Validators subscribed as aggregators: each committee with one is a duty, scheduled for the
   * lowest aggregator position among them, as the validator client performs only that one.
   */
  public static void aggregatorsSubscribed(final Collection<AggregatorSubscription> subscriptions) {
    final Session session = PqMeasurement.currentSession();
    if (session != null && !subscriptions.isEmpty()) {
      session.duties().aggregatorsSubscribed(session, subscriptions);
    }
  }

  /** This node is to propose the block at {@code slot}, due at {@code proposalUnixNanos}. */
  public static void proposalKnown(final UInt64 slot, final long proposalUnixNanos) {
    final Session session = PqMeasurement.currentSession();
    if (session == null) {
      return;
    }
    final Map<String, Object> schedule = new LinkedHashMap<>();
    schedule.put("kind", "proposal");
    schedule.put("slot", slot.longValue());
    schedule.put("proposal_unix_ns", Long.toUnsignedString(proposalUnixNanos));
    session.duties().schedule(session, Workload.proposalDutyId(slot), schedule, proposalUnixNanos);
  }

  /**
   * The committee's single attestations were collected for its aggregate now: {@code available}
   * unique signers of the selected vote data, of which {@code selected} are aggregated.
   */
  public static void committeeCollected(
      final UInt64 slot, final int committeeIndex, final int available, final int selected) {
    final Session session = PqMeasurement.currentSession();
    if (session == null) {
      return;
    }
    final Map<String, Object> details = new LinkedHashMap<>();
    details.put("collection_closed", session.toData(session.now()));
    details.put("available_signers", (long) available);
    details.put("selected_signers", (long) selected);
    session.duties().details(committeeDutyId(slot, committeeIndex), details);
  }

  /**
   * The committee duty ended without a publication, e.g. {@code no_inputs} or {@code suppressed}
   * because a received aggregate already covers its attesters.
   */
  public static void committeeEnded(
      final UInt64 slot, final int committeeIndex, final String outcome, final String reason) {
    final Session session = PqMeasurement.currentSession();
    if (session != null) {
      session
          .duties()
          .close(session, committeeDutyId(slot, committeeIndex), outcome, reason, false, null);
    }
  }

  /** Proposal block production selected the block's attestations and proof. */
  public static void proposalSelected(
      final UInt64 slot,
      final Bytes32 parentRoot,
      final int attestationRecords,
      final SortedMap<UInt64, Long> claimsBySlot,
      final List<String> selectedOperations) {
    final Session session = PqMeasurement.currentSession();
    if (session == null) {
      return;
    }
    final Map<String, Object> details = new LinkedHashMap<>();
    details.put("selection_time", session.toData(session.now()));
    details.put("selected_operations", selectedOperations.stream().map(session::ref).toList());
    // Reused network aggregates aren't referenced: the pool keeps their proofs, not their ids
    details.put("reused_messages", List.of());
    details.put("parent_root", parentRoot.toHexString());
    details.put("attestation_records", (long) attestationRecords);
    final List<Map<String, Object>> claims = new ArrayList<>();
    claimsBySlot.forEach(
        (voteSlot, count) -> {
          final Map<String, Object> entry = new LinkedHashMap<>();
          entry.put("slot", voteSlot.longValue());
          entry.put("claims", count);
          claims.add(entry);
        });
    details.put("claims_by_slot", claims);
    session.duties().details(Workload.proposalDutyId(slot), details);
  }

  /** A publication of a duty's result: the publish call and its result. */
  public static final class Publication {
    static final Publication NOOP = new Publication(null, "", Optional.empty());

    private final Session session;
    private final String dutyId;
    private final Optional<String> publicationId;
    private Time invoked;

    private Publication(
        final Session session, final String dutyId, final Optional<String> publicationId) {
      this.session = session;
      this.dutyId = dutyId;
      this.publicationId = publicationId;
    }

    public boolean isRecording() {
      return session != null;
    }

    /** The publish call is invoked now. */
    public synchronized void invoked() {
      if (session != null) {
        invoked = session.now();
      }
    }

    /**
     * The publish call's result: success when {@code failureReason} is empty, else why it failed:
     * duplicate, duplicate_suppressed, no_peers or other.
     */
    public synchronized void returned(final Optional<String> failureReason) {
      if (session != null && invoked != null) {
        session.duties().published(session, dutyId, publicationId, invoked, failureReason);
      }
    }
  }

  /** The publication of this node's block for {@code slot}, if it has a proposal duty for it. */
  public static Publication proposalPublication(final UInt64 slot) {
    final Session session = PqMeasurement.currentSession();
    if (session == null || !session.duties().isOpen(Workload.proposalDutyId(slot))) {
      return Publication.NOOP;
    }
    return new Publication(session, Workload.proposalDutyId(slot), Optional.empty());
  }

  /** The publication of the committee's aggregate, recorded as {@code publicationId}. */
  static Publication committeePublication(
      final Session session,
      final UInt64 slot,
      final UInt64 committeeIndex,
      final String publicationId,
      final Time invoked) {
    final Publication publication =
        new Publication(
            session, Workload.aggregationDutyId(slot, committeeIndex), Optional.of(publicationId));
    publication.invoked = invoked;
    return publication;
  }

  private static String committeeDutyId(final UInt64 slot, final int committeeIndex) {
    return Workload.aggregationDutyId(slot, UInt64.valueOf(committeeIndex));
  }

  /** The duty outcomes that carry error.type. */
  private static final Set<String> FAILED = Set.of("failed", "unavailable", "missed_deadline");

  /** A duty: its current revision's schedule, and what its completion record will say. */
  private static final class Duty {
    private final String id;
    private final Map<String, Object> schedule;
    private final int revision;
    private final long deadlineUnixNanos;
    private final Map<String, Object> details = new LinkedHashMap<>();
    private boolean closed;

    private Duty(
        final String id,
        final Map<String, Object> schedule,
        final int revision,
        final long deadlineUnixNanos) {
      this.id = id;
      this.schedule = schedule;
      this.revision = revision;
      this.deadlineUnixNanos = deadlineUnixNanos;
    }

    private boolean isCommittee() {
      return schedule.get("kind").equals("committee");
    }
  }

  private record SlotAndValidator(UInt64 slot, int validatorIndex) {}

  /** The duties of one measurement session. Callers come from several threads. */
  static final class Registry {
    private final PqMeasurementMetrics metrics;
    private final Map<String, Duty> duties = new LinkedHashMap<>();
    private final Map<SlotAndValidator, AttesterDuty> attesterDuties = new LinkedHashMap<>();

    Registry(final PqMeasurementMetrics metrics) {
      this.metrics = metrics;
    }

    /** The current revision of the duty, if it's known. */
    synchronized Optional<Integer> revision(final String dutyId) {
      return Optional.ofNullable(duties.get(dutyId)).map(duty -> duty.revision);
    }

    synchronized boolean isOpen(final String dutyId) {
      final Duty duty = duties.get(dutyId);
      return duty != null && !duty.closed;
    }

    synchronized void rememberAttesterDuties(final Collection<AttesterDuty> served) {
      served.forEach(
          duty ->
              attesterDuties.put(new SlotAndValidator(duty.slot(), duty.validatorIndex()), duty));
      final Iterator<AttesterDuty> oldest = attesterDuties.values().iterator();
      while (attesterDuties.size() > MAX_ATTESTER_DUTIES) {
        oldest.next();
        oldest.remove();
      }
    }

    void aggregatorsSubscribed(
        final Session session, final Collection<AggregatorSubscription> subscriptions) {
      // the lowest position's duty of each committee
      final Map<String, AttesterDuty> byCommittee = new LinkedHashMap<>();
      synchronized (this) {
        for (final AggregatorSubscription subscription : subscriptions) {
          final AttesterDuty duty =
              attesterDuties.get(
                  new SlotAndValidator(subscription.slot(), subscription.validatorIndex()));
          // Without the duty served, its schedule is unknown, and a duty isn't invented
          if (duty == null || duty.committeeIndex() != subscription.committeeIndex()) {
            continue;
          }
          byCommittee.merge(
              committeeDutyId(duty.slot(), duty.committeeIndex()),
              duty,
              (a, b) -> a.aggregatorPosition() <= b.aggregatorPosition() ? a : b);
        }
      }
      byCommittee.forEach(
          (dutyId, duty) -> {
            final Map<String, Object> schedule = new LinkedHashMap<>();
            schedule.put("kind", "committee");
            schedule.put("slot", duty.slot().longValue());
            schedule.put("collection_unix_ns", Long.toUnsignedString(duty.collectionUnixNanos()));
            schedule.put("broadcast_unix_ns", Long.toUnsignedString(duty.broadcastUnixNanos()));
            schedule.put("aggregator_position", (long) duty.aggregatorPosition());
            schedule.put("committee_index", (long) duty.committeeIndex());
            schedule.put("committee_members", (long) duty.committeeMembers());
            schedule.put("committees_per_slot", (long) duty.committeesPerSlot());
            schedule(session, dutyId, schedule, duty.broadcastUnixNanos());
          });
    }

    /**
     * Schedules the duty, unless it's scheduled already the same way. A changed schedule closes the
     * open revision as superseded, and starts the next.
     */
    void schedule(
        final Session session,
        final String dutyId,
        final Map<String, Object> schedule,
        final long deadlineUnixNanos) {
      final List<Duty> evicted = new ArrayList<>();
      final Duty superseded;
      final Duty scheduled;
      synchronized (this) {
        final Duty existing = duties.get(dutyId);
        if (existing != null && existing.schedule.equals(schedule)) {
          return;
        }
        superseded = existing != null && !existing.closed ? existing : null;
        if (superseded != null) {
          superseded.closed = true;
        }
        scheduled =
            new Duty(
                dutyId, schedule, existing == null ? 0 : existing.revision + 1, deadlineUnixNanos);
        // re-inserted, as the newest
        duties.remove(dutyId);
        duties.put(dutyId, scheduled);
        final Iterator<Duty> oldest = duties.values().iterator();
        while (duties.size() > MAX_DUTIES) {
          evicted.add(oldest.next());
          oldest.remove();
        }
      }
      final Time known = session.now();
      if (superseded != null) {
        emitCompleted(session, superseded, known, "superseded", "reorg", false);
      }
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("duty", session.ref(dutyId));
      data.put("revision", (long) scheduled.revision);
      data.put("kind", schedule.get("kind"));
      data.put("slot", schedule.get("slot"));
      data.put("known", session.toData(known));
      schedule.forEach(
          (key, value) -> {
            if (!key.equals("kind") && !key.equals("slot")) {
              data.put(key, value);
            }
          });
      session.emit(DUTY_SCHEDULED, known, data, Optional.empty());
      evicted.stream()
          .filter(duty -> !duty.closed)
          .forEach(__ -> metrics.summaryEvicted(DUTY_COMPLETED));
    }

    /** Adds what the duty's completion will record, while it's open. */
    synchronized void details(final String dutyId, final Map<String, Object> details) {
      final Duty duty = duties.get(dutyId);
      if (duty != null && !duty.closed) {
        duty.details.putAll(details);
      }
    }

    void published(
        final Session session,
        final String dutyId,
        final Optional<String> publicationId,
        final Time invoked,
        final Optional<String> failureReason) {
      final Map<String, Object> details = new LinkedHashMap<>();
      publicationId.ifPresent(id -> details.put("publication", session.ref(id)));
      if (failureReason.isEmpty()) {
        details.put("published_at", session.toData(invoked));
        close(session, dutyId, "published", "none", true, details, invoked);
      } else if (failureReason.get().equals("duplicate_suppressed")) {
        close(session, dutyId, "suppressed", "duplicate_suppressed", false, details, null);
      } else {
        close(
            session,
            dutyId,
            "failed",
            failureReason.get().equals("duplicate") ? "duplicate" : "other",
            false,
            details,
            null);
      }
    }

    void close(
        final Session session,
        final String dutyId,
        final String outcome,
        final String reason,
        final boolean published,
        final Map<String, Object> details) {
      close(session, dutyId, outcome, reason, published, details, null);
    }

    /**
     * Closes the open duty: late when it was published after its deadline.
     *
     * @param publishedAt the publish call's time, for a published duty
     */
    private void close(
        final Session session,
        final String dutyId,
        final String outcome,
        final String reason,
        final boolean published,
        final Map<String, Object> details,
        final Time publishedAt) {
      final Duty duty;
      synchronized (this) {
        duty = duties.get(dutyId);
        if (duty == null || duty.closed) {
          return;
        }
        duty.closed = true;
        if (details != null) {
          duty.details.putAll(details);
        }
      }
      final boolean late =
          published
              && publishedAt != null
              && Long.compareUnsigned(publishedAt.unixNanos(), duty.deadlineUnixNanos) > 0;
      emitCompleted(session, duty, session.now(), outcome, reason, late);
    }

    private static void emitCompleted(
        final Session session,
        final Duty duty,
        final Time terminal,
        final String outcome,
        final String reason,
        final boolean late) {
      final Map<String, Object> data = new LinkedHashMap<>();
      data.put("duty", session.ref(duty.id));
      data.put("revision", (long) duty.revision);
      data.put("kind", duty.schedule.get("kind"));
      data.put("slot", duty.schedule.get("slot"));
      data.put("terminal", session.toData(terminal));
      data.put("outcome", outcome);
      data.put("reason", reason);
      data.put("late", late);
      if (duty.isCommittee()) {
        data.put("collection_closed", session.toData(Missing.NOT_REACHED));
      } else {
        data.put("selection_time", session.toData(Missing.NOT_REACHED));
        data.put("selected_operations", List.of());
        data.put("reused_messages", List.of());
      }
      // complete: details only change while the duty is open
      data.putAll(duty.details);
      session.emit(
          DUTY_COMPLETED,
          terminal,
          data,
          PqMeasurement.errorType(FAILED.contains(outcome), reason, outcome));
    }
  }
}
