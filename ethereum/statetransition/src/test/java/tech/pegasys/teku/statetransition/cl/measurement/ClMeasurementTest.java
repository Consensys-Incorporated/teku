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

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.ObjectKind;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

class ClMeasurementTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long MILLI = 1_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  private static final Duration SLOT = Duration.ofSeconds(12);
  private static final UUID PROCESS_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
  private static final String BLOCK_TOPIC = "/eth2/12345678/beacon_block/ssz_snappy";
  private static final String ENVELOPE_TOPIC = "/eth2/12345678/execution_payload/ssz_snappy";
  private static final Bytes GOSSIP_ID =
      Bytes.fromHexString("0xabababababababababababababababababababab");
  private static final Bytes OTHER_GOSSIP_ID =
      Bytes.fromHexString("0xcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd");

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final AtomicLong monoNanos = new AtomicLong(SECOND);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final List<TelemetryEvent> records = new ArrayList<>();
  private boolean enabled = true;

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return enabled && family.equals("cl");
        }

        @Override
        public TimePoint now() {
          return new TimePoint(
              PROCESS_ID.toString(), START_UNIX + monoNanos.get(), monoNanos.get());
        }

        @Override
        public void publishContext(final TelemetryEvent context) {
          records.add(context);
        }

        @Override
        public void emit(final TelemetryEvent event) {
          records.add(event);
        }

        @Override
        public void close() {}
      };

  @BeforeEach
  void setUp() {
    start();
  }

  private void start() {
    ClMeasurement.start(
        new ClMeasurement.Context(
            Bytes32.fromHexString("0x11" + "11".repeat(31)),
            // slot 1000 at the start
            UInt64.valueOf(START_UNIX / SECOND - 1000 * SLOT.toSeconds()),
            SLOT,
            "v26.12.0"),
        events,
        new ClMeasurementMetrics(metricsSystem));
  }

  @AfterEach
  void tearDown() {
    ClMeasurement.stop();
  }

  @Test
  void shouldNotStartWhenTheFamilyIsNotSelected() {
    ClMeasurement.stop();
    records.clear();
    enabled = false;
    start();

    assertThat(ClMeasurement.isEnabled()).isFalse();
    assertThat(ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID))
        .isSameAs(ClMeasurement.Processing.NOOP);
    assertThat(records).isEmpty();
  }

  @Test
  void shouldPublishContextWithCoverageOfBothKinds() {
    assertThat(records).hasSize(1);
    final TelemetryEvent context = records.getFirst();
    assertThat(context.name()).isEqualTo("eth.cl.context");
    final Map<String, Object> data = data(context);
    assertThat(map(data.get("chain")))
        .containsEntry("genesis_validators_root", "0x" + "11".repeat(32))
        .containsEntry("slot_duration_ns", "12000000000");
    assertThat(data)
        .containsEntry("protocol", "gossipsub")
        .containsEntry("protocol_variant", "whole-object-default")
        .containsEntry("gossip_id_rule", ClMeasurement.GOSSIP_ID_RULE);
    assertThat(map(data.get("clock"))).containsEntry("source_process_id", PROCESS_ID.toString());
    assertThat(map(data.get("limits")))
        .containsEntry("dedup_slots", 64L)
        .containsEntry("max_tracked_receipts", 4096L)
        .containsEntry("summary_timeout_slots", 2L);
    final List<?> coverage = (List<?>) data.get("coverage");
    assertThat(coverage).hasSize(2);
    final Map<String, Object> block = map(coverage.get(0));
    assertThat(block).containsEntry("object_kind", "beacon_block");
    assertThat(map(map(block.get("hooks")).get("payload_available")))
        .containsEntry("status", "not_applicable");
    final Map<String, Object> envelope = map(coverage.get(1));
    assertThat(envelope).containsEntry("object_kind", "execution_payload_envelope");
    assertThat(map(map(envelope.get("hooks")).get("execution_validation")))
        .containsEntry("status", "available");
  }

  @Test
  void shouldRecordAcceptedGossipBlockAndItsImport() {
    final SignedBeaconBlock block = block();
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    advance(MILLI);
    processing.submitted();
    advance(MILLI);
    processing.decodeStarted();
    advance(2 * MILLI);
    processing.decoded(block);
    advance(MILLI);
    processing.validationStarted();
    advance(10 * MILLI);
    processing.validated(InternalValidationResult.ACCEPT);
    advance(30 * MILLI);
    ClMeasurement.blockImported(block);

    assertThat(eventNames())
        .containsExactly(
            "eth.cl.context",
            "eth.cl.object_received",
            "eth.cl.object_processed",
            "eth.cl.object_stage");
    final Map<String, Object> received = data(records.get(1));
    assertThat(received)
        .containsEntry("object_kind", "beacon_block")
        .containsEntry("source", "gossip")
        .containsEntry("message", message(BLOCK_TOPIC, GOSSIP_ID));
    assertThat(records.get(1).timestampUnixNanos()).isEqualTo(START_UNIX + SECOND);

    final TelemetryEvent processedRecord = records.get(2);
    final Map<String, Object> processed = data(processedRecord);
    assertThat(processed)
        .containsEntry("outcome", "accepted")
        .containsEntry("reason", "none")
        .containsEntry("receipt", received.get("receipt"))
        .containsEntry("message", message(BLOCK_TOPIC, GOSSIP_ID));
    assertThat(map(processed.get("object")))
        .containsEntry("kind", "beacon_block")
        .containsEntry("slot", 1000L)
        .containsEntry("beacon_block_root", block.getRoot().toHexString())
        .containsEntry("proposer_index", block.getProposerIndex().longValue());
    assertThat(mono(processed.get("submitted"))).isEqualTo(SECOND + MILLI);
    // only the worker starting is seen, not when the runner queued it
    assertThat(processed)
        .containsEntry("admission", Map.of("outcome", "accepted", "at", NOT_EXPOSED));
    assertThat(mono(processed.get("decode_started"))).isEqualTo(SECOND + 2 * MILLI);
    assertThat(mono(processed.get("decode_finished"))).isEqualTo(SECOND + 4 * MILLI);
    assertThat(mono(processed.get("validation_started"))).isEqualTo(SECOND + 5 * MILLI);
    assertThat(mono(processed.get("validation_finished"))).isEqualTo(SECOND + 15 * MILLI);
    assertThat(mono(map(processed.get("closed")).get("at"))).isEqualTo(SECOND + 15 * MILLI);
    assertThat(map(processed.get("closed"))).containsEntry("cause", "resolved");
    assertThat(processedRecord.timestampUnixNanos()).isEqualTo(START_UNIX + SECOND + 15 * MILLI);
    assertThat(processedRecord.errorType()).isEmpty();
    // import is an object_stage result; a block has no data availability or execution
    assertThat(processed)
        .containsEntry(
            "readiness_gaps",
            Map.of("data_availability", "not_applicable", "execution", "not_applicable"))
        .doesNotContainKeys("readiness", "admitted", "terminal");

    final Map<String, Object> stage = data(records.get(3));
    assertThat(stage)
        .containsEntry("stage", "import")
        .containsEntry("outcome", "success")
        .containsEntry("reason", "none")
        .containsEntry("related_receipt", received.get("receipt"))
        .containsEntry("related_attempt", processed.get("attempt"))
        .containsEntry("message", message(BLOCK_TOPIC, GOSSIP_ID));
    assertThat(mono(stage.get("observed"))).isEqualTo(SECOND + 45 * MILLI);
  }

  @Test
  void shouldNotExposeTheRootOfABlockThatWasNotAccepted() {
    final SignedBeaconBlock block = block();
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    processing.decodeStarted();
    processing.decoded(block);
    processing.validationStarted();
    processing.validated(InternalValidationResult.reject("bad"));

    final TelemetryEvent processed = records.get(2);
    assertThat(data(processed)).containsEntry("outcome", "rejected");
    assertThat(map(data(processed).get("object")))
        .containsEntry("beacon_block_root", Map.of("missing", "not_exposed"));
    assertThat(processed.errorType()).contains("invalid");
  }

  @Test
  void shouldRecordDeferredAndIgnoredOutcomesWithoutErrorType() {
    final ClMeasurement.Processing deferred =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    deferred.decodeStarted();
    deferred.decoded(block());
    deferred.validationStarted();
    deferred.validated(InternalValidationResult.SAVE_FOR_FUTURE);
    final ClMeasurement.Processing ignored =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, OTHER_GOSSIP_ID);
    ignored.ended("ignored", "none");

    assertThat(data(records.get(2)))
        .containsEntry("outcome", "deferred")
        .containsEntry("reason", "unknown_parent");
    assertThat(records.get(2).errorType()).isEmpty();
    final Map<String, Object> early = data(records.get(4));
    // stopped by a gate before it was submitted
    assertThat(early)
        .containsEntry("outcome", "ignored")
        .containsEntry("object", Map.of("missing", "not_decoded"))
        .containsEntry("submitted", Map.of("missing", "not_reached"))
        .containsEntry("admission", Map.of("outcome", "not_reached"))
        .containsEntry("decode_started", Map.of("missing", "not_reached"));
    assertThat(records.get(4).errorType()).isEmpty();
  }

  @Test
  void shouldRecordDecodeFailureWithItsCost() {
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    processing.decodeStarted();
    advance(3 * MILLI);
    processing.decodeFailed();
    // reporting the error to the handler again changes nothing
    processing.ended("error", "other");

    assertThat(eventNames()).hasSize(3);
    final Map<String, Object> processed = data(records.get(2));
    assertThat(processed)
        .containsEntry("outcome", "decode_error")
        .containsEntry("reason", "decode_error")
        .containsEntry("object", Map.of("missing", "not_decoded"))
        .containsEntry("validation_started", Map.of("missing", "not_reached"));
    assertThat(mono(processed.get("decode_finished"))).isEqualTo(SECOND + 3 * MILLI);
    assertThat(records.get(2).errorType()).contains("decode_error");
  }

  @Test
  void shouldRecordAnAttemptTheQueueRefuses() {
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    advance(MILLI);
    processing.submitted();
    advance(MILLI);
    processing.refused();

    final Map<String, Object> processed = data(records.get(2));
    assertThat(processed)
        .containsEntry("outcome", "not_reached")
        .containsEntry("reason", "none")
        .containsEntry("decode_started", Map.of("missing", "not_reached"))
        .containsEntry("validation_started", Map.of("missing", "not_reached"));
    assertThat(mono(processed.get("submitted"))).isEqualTo(SECOND + MILLI);
    final Map<String, Object> admission = map(processed.get("admission"));
    assertThat(admission)
        .containsEntry("outcome", "rejected")
        .containsEntry("reason", "queue_full");
    assertThat(mono(admission.get("at"))).isEqualTo(SECOND + 2 * MILLI);
    assertThat(map(processed.get("closed"))).containsEntry("cause", "resolved");
    assertThat(records.get(2).errorType()).contains("queue_full");
  }

  @Test
  void shouldDropAnAttemptRefusedAfterItsWorkerStarted() {
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    processing.submitted();
    processing.decodeStarted();
    processing.refused();

    assertThat(data(records.get(2)))
        .containsEntry("outcome", "dropped")
        .containsEntry("reason", "queue_full")
        .containsEntry("admission", Map.of("outcome", "accepted", "at", NOT_EXPOSED));
    assertThat(records.get(2).errorType()).contains("queue_full");
  }

  @Test
  void shouldGiveInvalidInputAsTheReasonOfAFailedImport() {
    assertThat(
            ClMeasurement.importFailureReason(
                BlockImportResult.FailureReason.FAILED_STATE_TRANSITION))
        .isEqualTo("invalid_object");
    assertThat(
            ClMeasurement.importFailureReason(
                BlockImportResult.FailureReason.DESCENDANT_OF_INVALID_BLOCK))
        .isEqualTo("invalid_object");
    assertThat(
            ClMeasurement.importFailureReason(
                BlockImportResult.FailureReason.FAILED_EXECUTION_PAYLOAD_EXECUTION))
        .isEqualTo("rpc_error");
    assertThat(
            ClMeasurement.importFailureReason(
                BlockImportResult.FailureReason.FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE))
        .isEqualTo("timeout");
    assertThat(ClMeasurement.importFailureReason(BlockImportResult.FailureReason.INTERNAL_ERROR))
        .isEqualTo("other");
    assertThat(
            ClMeasurement.importFailureReason(
                ExecutionPayloadImportResult.FailureReason.FAILED_VERIFICATION))
        .isEqualTo("invalid_object");
    assertThat(
            ClMeasurement.importFailureReason(
                ExecutionPayloadImportResult.FailureReason.FAILED_DATA_AVAILABILITY_CHECK_INVALID))
        .isEqualTo("invalid_object");
    assertThat(
            ClMeasurement.importFailureReason(
                ExecutionPayloadImportResult.FailureReason.FAILED_EXECUTION))
        .isEqualTo("rpc_error");
  }

  @Test
  void shouldRecordAnInvalidImportWithItsErrorTypeButNotACancellation() {
    final SignedExecutionPayloadEnvelope envelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(1000);
    ClMeasurement.envelopeImportFailed(envelope, "invalid_object");
    ClMeasurement.envelopeDataAvailability(envelope, "cancelled", "cancelled");

    assertThat(data(records.get(1)))
        .containsEntry("stage", "import")
        .containsEntry("outcome", "error")
        .containsEntry("reason", "invalid_object");
    assertThat(records.get(1).errorType()).contains("invalid_object");
    // cancellation isn't a failure in 0.5
    assertThat(data(records.get(2))).containsEntry("outcome", "cancelled");
    assertThat(records.get(2).errorType()).isEmpty();
  }

  @Test
  void shouldIgnoreDuplicateReceiptWithinTheWindow() {
    ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID)
        .ended("ignored", "none");
    assertThat(ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID))
        .isSameAs(ClMeasurement.Processing.NOOP);
    // another topic is another message
    assertThat(
            ClMeasurement.received(ObjectKind.BEACON_BLOCK, "/eth2/other/beacon_block", GOSSIP_ID))
        .isNotSameAs(ClMeasurement.Processing.NOOP);

    advance(64 * SLOT.toNanos());
    assertThat(ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID))
        .isNotSameAs(ClMeasurement.Processing.NOOP);
  }

  @Test
  void shouldExpireAttemptStillOpenAfterTwoSlots() {
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    processing.decodeStarted();
    processing.decoded(block());
    processing.validationStarted();

    advance(2 * SLOT.toNanos() - 1);
    ClMeasurement.expire();
    assertThat(eventNames()).hasSize(2);

    advance(1);
    ClMeasurement.expire();
    final TelemetryEvent expired = records.get(2);
    assertThat(data(expired))
        .containsEntry("outcome", "pending")
        .containsEntry("reason", "none")
        .containsEntry("validation_finished", Map.of("missing", "not_reached"));
    assertThat(map(data(expired).get("closed"))).containsEntry("cause", "expired");
    assertThat(expired.errorType()).isEmpty();

    // the late result doesn't change the closed summary
    processing.validated(InternalValidationResult.ACCEPT);
    assertThat(eventNames()).hasSize(3);
  }

  @Test
  void shouldRecordLocalDutyPublication() {
    final SignedBeaconBlock block = block();
    ClMeasurement.submitted(block, true, "teku-block-production/slot/1000");
    final ClMeasurement.Publication publication =
        ClMeasurement.publication(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, block);
    advance(4 * MILLI);
    publication.invoked();
    advance(6 * MILLI);
    publication.returned(Optional.empty());

    final TelemetryEvent published = records.get(1);
    assertThat(published.name()).isEqualTo("eth.cl.object_publication");
    final Map<String, Object> data = data(published);
    assertThat(data)
        .containsEntry("role", "originator")
        .containsEntry(
            "origin", Map.of("basis", "local_duty", "reference", "teku-block-production/slot/1000"))
        .containsEntry("message", Map.of("missing", "not_exposed"))
        .doesNotContainKeys("outcome", "reason", "returned", "terminal");
    assertThat(map(data.get("result")))
        .containsEntry("outcome", "accepted")
        .containsEntry("stage", "network")
        .doesNotContainKey("reason");
    assertThat(mono(map(data.get("result")).get("at"))).isEqualTo(SECOND + 10 * MILLI);
    assertThat(map(data.get("closed"))).containsEntry("cause", "resolved");
    assertThat(map(data.get("object")))
        .containsEntry("beacon_block_root", block.getRoot().toHexString());
    assertThat(mono(data.get("handoff"))).isEqualTo(SECOND);
    assertThat(mono(data.get("invoked"))).isEqualTo(SECOND + 4 * MILLI);
    assertThat(mono(map(data.get("closed")).get("at"))).isEqualTo(SECOND + 10 * MILLI);
    assertThat(published.timestampUnixNanos()).isEqualTo(START_UNIX + SECOND + 10 * MILLI);
    assertThat(published.errorType()).isEmpty();
  }

  @Test
  void shouldRecordPublicationFailures() {
    final SignedExecutionPayloadEnvelope envelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(1000);
    ClMeasurement.submitted(envelope, false, "unused");
    final ClMeasurement.Publication duplicate =
        ClMeasurement.publication(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, ENVELOPE_TOPIC, envelope);
    duplicate.invoked();
    duplicate.returned(Optional.of("duplicate"));
    ClMeasurement.republishing(envelope);
    final ClMeasurement.Publication noPeers =
        ClMeasurement.publication(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, ENVELOPE_TOPIC, envelope);
    noPeers.invoked();
    noPeers.returned(Optional.of("no_peers"));
    final ClMeasurement.Publication encodeError =
        ClMeasurement.publication(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, ENVELOPE_TOPIC, envelope);
    encodeError.returned(Optional.of("encode_error"));

    assertThat(data(records.get(1)))
        .containsEntry("role", "api_submission")
        .containsEntry("origin", Map.of("basis", "unknown"));
    assertThat(result(records.get(1)))
        .containsEntry("outcome", "duplicate_suppressed")
        .containsEntry("stage", "network")
        .containsEntry("reason", "duplicate");
    assertThat(records.get(1).errorType()).isEmpty();
    assertThat(data(records.get(2))).containsEntry("role", "republication");
    assertThat(result(records.get(2)))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "network")
        .containsEntry("reason", "no_peers");
    assertThat(records.get(2).errorType()).contains("no_peers");
    // encoding failed before the publish call
    assertThat(data(records.get(3)))
        .containsEntry("role", "unknown")
        .containsEntry("invoked", Map.of("missing", "not_reached"));
    assertThat(result(records.get(3)))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "local")
        .containsEntry("reason", "encode_error");
    assertThat(records.get(3).errorType()).contains("encode_error");
    final Map<String, Object> object = map(data(records.get(1)).get("object"));
    assertThat(object)
        .containsEntry("kind", "execution_payload_envelope")
        .containsEntry("builder_index", envelope.getMessage().getBuilderIndex().toString())
        .containsEntry("beacon_block_root", envelope.getBeaconBlockRoot().toHexString())
        .containsEntry(
            "execution_block_hash", envelope.getMessage().getPayload().getBlockHash().toHexString())
        .containsEntry("signed_envelope_root", Map.of("missing", "not_exposed"));
  }

  @Test
  void shouldExpirePublicationWithoutResult() {
    final SignedBeaconBlock block = block();
    final ClMeasurement.Publication publication =
        ClMeasurement.publication(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, block);
    publication.invoked();
    advance(2 * SLOT.toNanos());
    ClMeasurement.expire();

    // the publish call is still outstanding
    assertThat(data(records.get(1))).containsEntry("result", Map.of("outcome", "pending"));
    assertThat(map(data(records.get(1)).get("closed"))).containsEntry("cause", "expired");
    assertThat(records.get(1).errorType()).isEmpty();
  }

  @Test
  void shouldRecordEnvelopeStagesInTheOrderTheyHappen() {
    final SignedExecutionPayloadEnvelope envelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(1000);
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.EXECUTION_PAYLOAD_ENVELOPE, ENVELOPE_TOPIC, GOSSIP_ID);
    processing.decodeStarted();
    processing.decoded(envelope);
    processing.validationStarted();
    processing.validated(InternalValidationResult.ACCEPT);
    ClMeasurement.envelopeExecuted(envelope, PayloadStatus.SYNCING);
    ClMeasurement.envelopeDataAvailability(envelope, "success", "none");
    ClMeasurement.envelopeExecuted(
        envelope, PayloadStatus.invalid(Optional.empty(), Optional.of("bad")));
    ClMeasurement.envelopeExecuted(
        envelope, PayloadStatus.failedExecution(new IllegalStateException("down")));
    ClMeasurement.envelopeImported(envelope);

    final List<Map<String, Object>> stages =
        records.stream()
            .filter(record -> record.name().equals("eth.cl.object_stage"))
            .map(ClMeasurementTest::data)
            .toList();
    assertThat(stages)
        .extracting(
            stage -> stage.get("stage") + ":" + stage.get("outcome") + ":" + stage.get("reason"))
        .containsExactly(
            "execution:syncing:none",
            "data_availability:success:none",
            "execution:invalid:invalid_object",
            "execution:error:rpc_error",
            "import:success:none");
    assertThat(stages).extracting(stage -> stage.get("stage_id")).doesNotHaveDuplicates();
    assertThat(map(stages.getFirst().get("related_receipt"))).containsKey("id");
    assertThat(map(stages.getFirst().get("object")))
        .containsEntry("kind", "execution_payload_envelope");
    assertThat(
            records.stream()
                .filter(record -> record.name().equals("eth.cl.object_stage"))
                .map(record -> record.errorType().orElse("")))
        .containsExactly("", "", "invalid_object", "rpc_error", "");
  }

  @Test
  void shouldNotKeepAnImportedBlockReachable() throws InterruptedException {
    final WeakReference<SignedBeaconBlock> imported = receiveAndImport(block());

    awaitCollected(imported);
  }

  @Test
  void shouldNotCountCollectedObjectsAsLostCorrelations() throws InterruptedException {
    awaitCollected(receiveAndImport(block()));
    // the collected block's link is the oldest, and makes room without a loss
    final List<Object> live = new ArrayList<>();
    for (int i = 0; i < ClMeasurement.MAX_TRACKED; i++) {
      final Object object = new Object();
      live.add(object);
      ClMeasurement.submitted(object, false, "");
    }
    assertThat(correlationEvictions()).isZero();

    ClMeasurement.submitted(new Object(), false, "");
    assertThat(correlationEvictions()).isEqualTo(1);
    assertThat(live).hasSize(ClMeasurement.MAX_TRACKED);
  }

  /** Receives, validates and imports {@code block}, keeping no reference to it here. */
  private WeakReference<SignedBeaconBlock> receiveAndImport(final SignedBeaconBlock block) {
    final ClMeasurement.Processing processing =
        ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    processing.decoded(block);
    processing.validated(InternalValidationResult.ACCEPT);
    ClMeasurement.blockImported(block);
    assertThat(data(records.getLast())).containsKey("related_receipt");
    return new WeakReference<>(block);
  }

  private static void awaitCollected(final WeakReference<?> reference) throws InterruptedException {
    for (int i = 0; i < 100 && reference.get() != null; i++) {
      System.gc();
      Thread.sleep(10);
    }
    assertThat(reference.get()).describedAs("still reachable after GC").isNull();
  }

  private long correlationEvictions() {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS,
        "observation_losses_total",
        "eth.cl.object_stage",
        "correlation_eviction");
  }

  @Test
  void shouldMarkStagesOfSubmittedObjectsAsHavingNoReceipt() {
    final SignedBeaconBlock block = block();
    ClMeasurement.submitted(block, true, "teku-block-production/slot/1000");
    ClMeasurement.blockImported(block);

    assertThat(data(records.get(1)))
        .containsEntry("message", Map.of("missing", "not_exposed"))
        .containsEntry("related_receipt", Map.of("missing", "not_applicable"))
        .containsEntry("related_attempt", Map.of("missing", "not_applicable"));
  }

  @Test
  void shouldNotRelateStagesOfObjectsNotReceivedByGossip() {
    final SignedBeaconBlock block = block();
    ClMeasurement.blockImportFailed(block, "timeout");

    final Map<String, Object> stage = data(records.get(1));
    assertThat(stage)
        .containsEntry("outcome", "error")
        .containsEntry("reason", "timeout")
        .containsEntry("message", Map.of("missing", "not_exposed"))
        .containsEntry("related_receipt", Map.of("missing", "not_exposed"))
        .containsEntry("related_attempt", Map.of("missing", "not_exposed"));
    assertThat(records.get(1).errorType()).contains("timeout");
  }

  @Test
  void shouldCountOpenSummariesAbandonedOnStop() {
    ClMeasurement.received(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, GOSSIP_ID);
    ClMeasurement.publication(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, block());
    ClMeasurement.stop();

    assertThat(eventNames()).containsExactly("eth.cl.context", "eth.cl.object_received");
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.cl.object_processed",
                "shutdown"))
        .isEqualTo(1);
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.cl.object_publication",
                "shutdown"))
        .isEqualTo(1);
  }

  /** A block at slot 1000 with a real-world proposer index, unlike a random one. */
  private SignedBeaconBlock block() {
    final BeaconBlock random = dataStructureUtil.randomBeaconBlock(1000);
    final BeaconBlock message =
        random
            .getSchema()
            .create(
                random.getSlot(),
                UInt64.valueOf(42),
                random.getParentRoot(),
                random.getStateRoot(),
                random.getBody());
    return SignedBeaconBlock.create(spec, message, dataStructureUtil.randomSignature());
  }

  private void advance(final long nanos) {
    monoNanos.addAndGet(nanos);
  }

  private List<String> eventNames() {
    return records.stream().map(TelemetryEvent::name).toList();
  }

  private static Map<String, Object> message(final String topic, final Bytes gossipId) {
    return Map.of("topic", topic, "gossip_id", gossipId.toHexString());
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> data(final TelemetryEvent event) {
    return (Map<String, Object>) event.data();
  }

  private static final Map<String, Object> NOT_EXPOSED = Map.of("missing", "not_exposed");

  private static Map<String, Object> result(final TelemetryEvent event) {
    return map(data(event).get("result"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(final Object value) {
    return (Map<String, Object>) value;
  }

  private static long mono(final Object point) {
    return Long.parseLong((String) map(point).get("mono_ns"));
  }
}
