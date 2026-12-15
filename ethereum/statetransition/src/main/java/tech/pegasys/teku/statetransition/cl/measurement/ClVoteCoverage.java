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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Sampling;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind;

/**
 * The context record of each vote profile: where Teku captures each hook, and which it can't. Keep
 * these descriptions in step with the hooks.
 */
final class ClVoteCoverage {

  private static final String NETWORK_RESULT =
      "invoked: before the jvm-libp2p 1.4 publish call, after Teku's SSZ and snappy encoding; an"
          + " encoding failure is a local failed result, encode_error. result: when that call's"
          + " future completes, which jvm-libp2p does after the first peer write: accepted,"
          + " MessageAlreadySeenException duplicate_suppressed, NoPeersForOutboundMessageException"
          + " failed no_peers, other failures failed other. jvm-libp2p doesn't report recipients."
          + " A publication's gossip message id is not_exposed: jvm-libp2p computes it but doesn't"
          + " return it; signed_vote_root identifies the vote instead.";

  private static final String RECEIPT =
      "Eth2TopicHandler.handleMessage on the %s topic, on the libp2p event thread: after"
          + " jvm-libp2p's seen cache, which snappy-decompresses the payload to compute the message"
          + " id, and before decoding and the p2p validation queue. That delivery time is carried"
          + " to the p2p async runner, where the record is made once SSZ decoding reads the vote's"
          + " slot, and before validation; a vote of an unsampled slot, or a message refused by"
          + " the queue or failing to decode, makes none. The signed vote root is computed then."
          + " Only gossip receipts are recorded; API and self submissions aren't.";

  private static final String DECODE =
      "Not exposed: decoding happens on the p2p async runner after the receipt, and its duration"
          + " isn't recorded for votes.";

  private static final String VALIDATION =
      "Not exposed: gossip validation follows the receipt and isn't recorded for votes.";

  private static final String NOT_APPLICABLE = "This individual vote has no such operation.";

  private ClVoteCoverage() {}

  static Map<String, Object> contextData(
      final VoteKind kind,
      final ClMeasurement.Context context,
      final String processId,
      final Sampling sampling) {
    final Map<String, Object> data = ClMeasurement.commonContextData(context, processId);
    data.put(
        "coverage",
        List.of(kind == VoteKind.PAYLOAD_ATTESTATION ? ptcCoverage() : attestationCoverage()));
    final Map<String, Object> limits = new LinkedHashMap<>();
    limits.put("dedup_slots", (long) ClVoteMeasurement.DEDUP_SLOTS);
    limits.put("max_tracked_receipts", (long) kind.maxReceipts());
    limits.put("summary_timeout_slots", (long) ClMeasurement.SUMMARY_TIMEOUT_SLOTS);
    data.put("limits", limits);
    if (kind == VoteKind.PAYLOAD_ATTESTATION) {
      data.put("ptc_sampling", sampling.toData());
    } else {
      data.put("attestation_sampling", sampling.toData());
      data.put(
          "attestation_subscriptions",
          hook(
              "available",
              "Teku's attestation subnet subscriptions of each fork digest"
                  + " (AttestationSubnetSubscriptions), under the lock that orders them: a"
                  + " subscribe or unsubscribe when Teku joins or leaves a subnet's topic, which"
                  + " jvm-libp2p then applies on its event thread, and a snapshot of the effective"
                  + " set when measuring starts, at the first slot of each epoch, and when the"
                  + " fork's topics are all joined or left. Duty, stable and all-subnet"
                  + " subscriptions are all included."));
    }
    return data;
  }

  private static Map<String, Object> ptcCoverage() {
    final Map<String, Object> hooks = new LinkedHashMap<>();
    hooks.put(
        "handoff",
        hook(
            "available",
            "PayloadAttestationMessageGossipManager.publish (BLS) or"
                + " PqPayloadAttestationMessageGossipManager.publish (XMSS): a vote submitted"
                + " through the validator API and accepted is handed to gossip, before encoding."
                + " A vote by a validator whose PTC duty for the slot this beacon node served is"
                + " originator with a local_duty reference; others are api_submission."));
    hooks.put("network_result", hook("available", NETWORK_RESULT));
    hooks.put("receipt", hook("available", RECEIPT.formatted("payload_attestation_message")));
    return coverage(VoteKind.PAYLOAD_ATTESTATION, hooks);
  }

  private static Map<String, Object> attestationCoverage() {
    final Map<String, Object> hooks = new LinkedHashMap<>();
    hooks.put(
        "handoff",
        hook(
            "available",
            "AttestationSubnetSubscriptions.gossip, from"
                + " AttestationGossipManager.onNewAttestation: a single attestation submitted"
                + " through the validator API and accepted is handed to gossip, before its subnet is"
                + " computed from the state and it is encoded; a subnet that can't be computed is"
                + " a local failure, other. Received attestations are forwarded by jvm-libp2p,"
                + " not published again. A vote by a validator whose attester duty for the slot"
                + " this beacon node served is originator with a local_duty reference; others"
                + " are api_submission."));
    hooks.put("network_result", hook("available", NETWORK_RESULT));
    hooks.put("receipt", hook("available", RECEIPT.formatted("beacon_attestation_{subnet}")));
    return coverage(VoteKind.SINGLE_ATTESTATION, hooks);
  }

  private static Map<String, Object> coverage(
      final VoteKind kind, final Map<String, Object> hooks) {
    hooks.put("decode", hook("not_exposed", DECODE));
    hooks.put("validation", hook("not_exposed", VALIDATION));
    hooks.put("import", hook("not_applicable", NOT_APPLICABLE));
    hooks.put("payload_available", hook("not_applicable", NOT_APPLICABLE));
    hooks.put("execution_validation", hook("not_applicable", NOT_APPLICABLE));
    final Map<String, Object> coverage = new LinkedHashMap<>();
    coverage.put("object_kind", kind.value());
    coverage.put("hooks", hooks);
    coverage.put("receipt_after_decompression", "yes");
    coverage.put("receipt_after_deduplication", "yes");
    coverage.put("receipt_after_validation_queue", "no");
    coverage.put("receive_sources", List.of("gossip"));
    coverage.put("publication_roles", List.of("originator", "api_submission"));
    coverage.put("receipt_identity", "gossip_id");
    return coverage;
  }

  private static Map<String, Object> hook(final String status, final String description) {
    final Map<String, Object> hook = new LinkedHashMap<>();
    hook.put("status", status);
    hook.put("description", description);
    return hook;
  }
}
