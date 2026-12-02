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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Plan;

/**
 * What a proving or merging backend call computes, and why: for an aggregation duty, or to prepare
 * a block proof.
 */
public final class Workload {

  private final boolean merge;
  private final Optional<Plan> plan;
  private final int planCallIndex;
  private final Map<String, Object> fields;
  private final Optional<String> dutyId;

  private Workload(
      final boolean merge,
      final Optional<Plan> plan,
      final Map<String, Object> fields,
      final Optional<String> dutyId) {
    this.merge = merge;
    this.plan = plan;
    this.planCallIndex = plan.map(Plan::nextCall).orElse(0);
    this.fields = fields;
    this.dutyId = dutyId;
  }

  /** The duty id of aggregating committee {@code committeeIndex} at {@code slot}. */
  static String aggregationDutyId(final UInt64 slot, final UInt64 committeeIndex) {
    return "aggregate-" + slot + "-" + committeeIndex;
  }

  static String proposalDutyId(final UInt64 slot) {
    return "proposal-" + slot;
  }

  static String sequenceId(final UInt64 proposalSlot) {
    return "proposal-sequence-" + proposalSlot;
  }

  /**
   * Proving a committee's single attestations: for its aggregation duty when {@code plan} is empty,
   * or as part of a block proof's plan.
   */
  public static Workload committee(
      final UInt64 voteSlot,
      final int committeeIndex,
      final int committeesPerSlot,
      final int committeeMembers,
      final int signatures,
      final Optional<Plan> plan) {
    final Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("kind", "committee");
    fields.put("vote_slot", voteSlot.longValue());
    fields.put("committee_index", (long) committeeIndex);
    final long perSlot = Math.max(1L, committeesPerSlot);
    fields.put("committees_per_slot", perSlot);
    fields.put("committee_members", (long) committeeMembers);
    fields.put("signatures", (long) signatures);
    return new Workload(
        false,
        plan,
        fields,
        Optional.of(
            plan.map(p -> proposalDutyId(p.proposalSlot()))
                .orElseGet(() -> aggregationDutyId(voteSlot, UInt64.valueOf(committeeIndex)))));
  }

  /**
   * Merging proofs for a block proof.
   *
   * @param voteSlots the slots of the votes the inputs prove
   * @param inputMessages the distinct attestation data the inputs prove
   * @param baseline the operation that made the earlier merged proof among the inputs, if any
   */
  public static Workload merge(
      final Plan plan,
      final Collection<UInt64> voteSlots,
      final int inputProofs,
      final int inputMessages,
      final Optional<String> baseline) {
    final List<Object> slots = new ArrayList<>();
    new TreeSet<>(voteSlots).forEach(slot -> slots.add(slot.longValue()));
    final Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("kind", "merge");
    fields.put("vote_slots", slots);
    fields.put("input_proofs", (long) inputProofs);
    final long messages = Math.max(1L, inputMessages);
    fields.put("input_messages", messages);
    fields.put("raw_signatures", 0L);
    fields.put("attempt_index", (long) plan.nextMergeAttempt());
    final Workload workload =
        new Workload(
            true, Optional.of(plan), fields, Optional.of(proposalDutyId(plan.proposalSlot())));
    baseline.ifPresent(id -> workload.fields.put("baseline_id", id));
    return workload;
  }

  Optional<String> dutyId() {
    return dutyId;
  }

  /** The workload's fields. */
  Map<String, Object> toData(final PqMeasurement.Session session) {
    final Map<String, Object> data = new LinkedHashMap<>();
    fields.forEach(
        (key, value) -> {
          if (!key.equals("baseline_id")) {
            data.put(key, value);
          }
        });
    if (merge) {
      data.put("sequence", plan.orElseThrow().sequenceRef(session));
    }
    if (fields.get("baseline_id") instanceof String baseline) {
      data.put("baseline", session.ref(baseline));
    }
    plan.ifPresent(
        p -> {
          data.put("proposal_slot", p.proposalSlot().longValue());
          data.put("plan", p.ref(session));
          data.put("plan_call_index", (long) planCallIndex);
        });
    data.put("purpose", plan.isPresent() ? "proposal_preparation" : "committee_duty");
    return data;
  }
}
