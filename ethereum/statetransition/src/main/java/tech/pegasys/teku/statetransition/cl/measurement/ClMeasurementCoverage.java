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

/**
 * The context record's coverage of each object kind: where Teku captures each hook, and which it
 * can't. Keep these descriptions in step with the hooks.
 */
final class ClMeasurementCoverage {

  private static final String NETWORK_RESULT =
      "invoked: before LibP2PTopicChannel.gossip, the jvm-libp2p 1.4 publish call, after Teku's"
          + " SSZ and snappy encoding; an encoding failure is a local failed result, encode_error."
          + " result: when that call's future completes, which jvm-libp2p does after the first"
          + " peer write: accepted, MessageAlreadySeenException duplicate_suppressed,"
          + " NoPeersForOutboundMessageException failed no_peers, other failures failed other."
          + " jvm-libp2p doesn't report recipients. A publication's gossip message id is"
          + " not_exposed: jvm-libp2p computes it but doesn't return it.";

  private static final String RECEIPT =
      "Eth2TopicHandler.handleMessage on the %s topic, on the libp2p event thread: after"
          + " jvm-libp2p's seen cache, which snappy-decompresses the payload to compute the message"
          + " id, and before Teku's decoded-prefix and in-flight gates, decoding and the p2p"
          + " validation queue. Only gossip receipts are recorded; RPC, sync and API ingress isn't.";

  private static final String DECODE =
      "Eth2TopicHandler.deserialize on the p2p async runner: snappy decompression and SSZ decoding"
          + " of the %s. submitted is when the attempt is presented to the topic's in-flight byte"
          + " limit ahead of that runner. Admission is rejected (queue_full) when the limit or the"
          + " runner refuses it, and accepted when the runner starts decoding; the instant the"
          + " runner queued it is not exposed.";

  private static final String NOT_APPLICABLE_TO_BLOCKS =
      "Not applicable: in this split-envelope profile a block carries no execution payload; data"
          + " availability and execution are results of its execution payload envelope.";

  private ClMeasurementCoverage() {}

  static List<Map<String, Object>> coverage() {
    return List.of(beaconBlock(), envelope());
  }

  private static Map<String, Object> beaconBlock() {
    final Map<String, Object> hooks = new LinkedHashMap<>();
    hooks.put(
        "handoff",
        hook(
            "available",
            "BlockGossipManager.publishBlock: the complete signed block is handed to gossip,"
                + " before encoding. Blocks this node produced for a proposer duty are originator"
                + " with a local_duty reference; other API submissions are api_submission."));
    hooks.put("network_result", hook("available", NETWORK_RESULT));
    hooks.put("receipt", hook("available", RECEIPT.formatted("beacon_block")));
    hooks.put("decode", hook("available", DECODE.formatted("SignedBeaconBlock")));
    hooks.put(
        "validation",
        hook(
            "available",
            "From OperationProcessor.process (BlockManager.validateAndImportBlock) until its gossip"
                + " validation result from BlockGossipValidator, which can finish on another"
                + " thread after an asynchronous state fetch. Deferred (SAVE_FOR_FUTURE) blocks"
                + " retried later from the pending pools are not new attempts and aren't"
                + " recorded."));
    hooks.put(
        "import",
        hook(
            "available",
            "eth.cl.object_stage import: ForkChoice.importBlockAndState on the fork choice"
                + " thread, success right after the store transaction commits, or error for the"
                + " result it returns otherwise: invalid_object for an invalid block, descendant"
                + " of an invalid block or invalid data, rpc_error for an execution failure,"
                + " timeout for unavailable data. Covers blocks from every source; failures before that"
                + " step (state transition, unknown parent) are validation and emit no result."
                + " Optimistic import is import."));
    hooks.put("payload_available", hook("not_applicable", NOT_APPLICABLE_TO_BLOCKS));
    hooks.put("execution_validation", hook("not_applicable", NOT_APPLICABLE_TO_BLOCKS));
    return coverage("beacon_block", hooks, List.of("originator", "api_submission", "unknown"));
  }

  private static Map<String, Object> envelope() {
    final Map<String, Object> hooks = new LinkedHashMap<>();
    hooks.put(
        "handoff",
        hook(
            "available",
            "ExecutionPayloadGossipManager.publish: the complete signed envelope is handed to"
                + " gossip, before encoding. A self-built envelope for a block this node produced"
                + " is originator with a local_duty reference; other API submissions are"
                + " api_submission, and API submissions deferred until their block is imported"
                + " and published once accepted are republication."));
    hooks.put("network_result", hook("available", NETWORK_RESULT));
    hooks.put("receipt", hook("available", RECEIPT.formatted("execution_payload")));
    hooks.put("decode", hook("available", DECODE.formatted("SignedExecutionPayloadEnvelope")));
    hooks.put(
        "validation",
        hook(
            "available",
            "From OperationProcessor.process"
                + " (DefaultExecutionPayloadManager.validateAndImportExecutionPayload) until its"
                + " gossip validation result from ExecutionPayloadGossipValidator. An envelope"
                + " received before its block is imported has its gossip result held while it is"
                + " kept pending, so its validation ends with the result of validating it again"
                + " once the block is imported, or deferred when it is not kept or no longer"
                + " kept, from the slot after next on."));
    hooks.put(
        "import",
        hook(
            "available",
            "eth.cl.object_stage import: ForkChoice.importExecutionPayload on the fork choice"
                + " thread, success right after the store transaction commits, or error for the"
                + " result it returns otherwise: invalid_object for a failed verification or"
                + " invalid data, rpc_error for an execution failure, timeout for unavailable data."
                + " Covers envelopes from every source."));
    hooks.put(
        "payload_available",
        hook(
            "available",
            "eth.cl.object_stage data_availability: the result of the envelope's"
                + " DataColumnSidecarAvailabilityChecker in"
                + " ForkChoice.verifyAndImportExecutionPayloadEnvelope, where Teku signals"
                + " onExecutionPayloadAvailable. The check starts once envelope verification has"
                + " issued engine_newPayload, so it runs alongside the execution layer and isn't"
                + " gated by it. It resolves when the sampled custody columns are verified,"
                + " whether they arrive before or after the envelope (gossip, RPC, EL fetch or"
                + " reconstruction), or fails after its timeout (error, timeout) or on invalid data (error,"
                + " invalid_object). No blob"
                + " commitments resolve at once as success."));
    hooks.put(
        "execution_validation",
        hook(
            "available",
            "eth.cl.object_stage execution: ForkChoicePayloadExecutorGloas, when the"
                + " engine_newPayload future for the envelope's payload completes, before fork"
                + " choice maps the status to optimistic or verified. A failed call is error,"
                + " rpc_error."));
    return coverage(
        "execution_payload_envelope",
        hooks,
        List.of("originator", "api_submission", "republication", "unknown"));
  }

  private static Map<String, Object> coverage(
      final String objectKind, final Map<String, Object> hooks, final List<String> roles) {
    final Map<String, Object> coverage = new LinkedHashMap<>();
    coverage.put("object_kind", objectKind);
    coverage.put("hooks", hooks);
    coverage.put("receipt_after_decompression", "yes");
    coverage.put("receipt_after_deduplication", "yes");
    coverage.put("receipt_after_validation_queue", "no");
    coverage.put("receive_sources", List.of("gossip"));
    coverage.put("publication_roles", roles);
    return coverage;
  }

  private static Map<String, Object> hook(final String status, final String description) {
    final Map<String, Object> hook = new LinkedHashMap<>();
    hook.put("status", status);
    hook.put("description", description);
    return hook;
  }
}
