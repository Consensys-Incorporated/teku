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
import static org.assertj.core.groups.Tuple.tuple;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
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
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq.BlockAttestations;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq.SingleAttestationGrouping;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement.ObjectKind;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement.Attempt;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement.DutyRun;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement.Packing;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement.Proposer;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement.Verification;

class OrbitMeasurementTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long MILLI = 1_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  private static final Duration SLOT = Duration.ofSeconds(12);
  private static final UUID PROCESS_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
  private static final String BLOCK_TOPIC = "/eth2/12345678/beacon_block/ssz_snappy";
  // slot 1000 at the start
  private static final UInt64 GENESIS_TIME =
      UInt64.valueOf(START_UNIX / SECOND - 1000 * SLOT.toSeconds());
  private static final UInt64 SLOT_1001 = UInt64.valueOf(1001);
  private static final Map<String, Object> NOT_EXPOSED = Map.of("missing", "not_exposed");
  private static final Map<String, Object> NOT_REACHED = Map.of("missing", "not_reached");

  private Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BLSPublicKey validatorKey = dataStructureUtil.randomPublicKey();
  private final AtomicLong monoNanos = new AtomicLong(SECOND);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final List<TelemetryEvent> records = new ArrayList<>();
  private Set<String> enabled = Set.of("orbit");

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return enabled.contains(family);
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

  @AfterEach
  void tearDown() {
    OrbitMeasurement.stop();
    ClMeasurement.stop();
  }

  private void start() {
    final ClMeasurementMetrics metrics = new ClMeasurementMetrics(metricsSystem);
    ClMeasurement.start(chainContext(), events, metrics);
    OrbitMeasurement.start(context(Bytes4.fromHexString("0x12345678")), spec, events, metrics);
  }

  private static ClMeasurement.Context chainContext() {
    return new ClMeasurement.Context(
        Bytes32.fromHexString("0x11" + "11".repeat(31)), GENESIS_TIME, SLOT, "teku/v26.12.0");
  }

  private static OrbitMeasurement.Context context(final Bytes4 forkDigest) {
    return new OrbitMeasurement.Context(
        chainContext(), forkDigest, new OrbitMeasurement.SignatureLimits(1024, 128, 0, 2264));
  }

  @Test
  void shouldNotStartWhenTheFamilyIsNotSelected() {
    OrbitMeasurement.stop();
    records.clear();
    enabled = Set.of("cl");
    start();

    assertThat(OrbitMeasurement.isEnabled()).isFalse();
    assertThat(OrbitMeasurement.proposalAttempt(SLOT_1001)).isSameAs(Attempt.NOOP);
    assertThat(OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey)).isSameAs(DutyRun.NOOP);
    assertThat(OrbitMeasurement.verification(dataStructureUtil.randomSignedBeaconBlock(1001)))
        .isSameAs(Verification.NOOP);
    assertThat(eventNames()).doesNotContain("eth.orbit.context");
  }

  @Test
  void shouldPublishTheContextWithAvailableHooksAndSignatureLimits() {
    final Map<String, Object> data = data(only("eth.orbit.context"));

    assertThat(data.keySet())
        .containsExactly(
            "chain",
            "fork_digest",
            "client_revision",
            "instrumentation_revision",
            "deployment_ref",
            "clock",
            "hooks",
            "signature_limits");
    assertThat(map(data.get("chain")))
        .containsEntry("genesis_validators_root", "0x" + "11".repeat(32))
        .containsEntry("genesis_time_unix_seconds", GENESIS_TIME.longValue())
        .containsEntry("slot_duration_ns", "12000000000");
    assertThat(data)
        .containsEntry("fork_digest", "0x12345678")
        .containsEntry("client_revision", "teku/v26.12.0")
        .containsEntry(
            "instrumentation_revision", "teku-orbit/spec-fbd0188-registry-0.19.0/teku/v26.12.0");
    assertThat(map(data.get("clock"))).containsEntry("source_process_id", PROCESS_ID.toString());
    assertThat(map(data.get("hooks")).values())
        .hasSize(3)
        .allSatisfy(hook -> assertThat(map(hook)).containsEntry("status", "available"));
    assertThat(map(data.get("signature_limits")))
        .isEqualTo(
            Map.of(
                "total", 1024L,
                "orbit", 128L,
                "attester_slashing", 0L,
                "xmss_signature_bytes", 2264L));
  }

  @Test
  void shouldPublishANewContextOnlyWhenItChanges() {
    OrbitMeasurement.update(context(Bytes4.fromHexString("0x12345678")));
    assertThat(named("eth.orbit.context")).hasSize(1);

    OrbitMeasurement.update(context(Bytes4.fromHexString("0x9abcdef0")));
    assertThat(named("eth.orbit.context"))
        .hasSize(2)
        .last()
        .satisfies(context -> assertThat(data(context)).containsEntry("fork_digest", "0x9abcdef0"));
  }

  @Test
  void shouldScheduleEachLocalDutyOnce() {
    loadDuties(proposer(1001, 5, true), proposer(1002, 6, false), proposer(999, 7, true));
    loadDuties(proposer(1001, 5, true), proposer(1002, 6, false), proposer(999, 7, true));

    // the other validator's slot, and the past slot, have no duty
    final Map<String, Object> data = data(only("eth.orbit.duty_scheduled"));
    assertThat(map(data.get("duty"))).containsEntry("process_id", PROCESS_ID.toString());
    assertThat(data)
        .containsEntry("revision", 0L)
        .containsEntry("slot", 1001L)
        .containsEntry("proposer_index", 5L)
        .containsEntry("scheduled_publish_unix_ns", Long.toString(START_UNIX + SLOT.toNanos()));
    assertThat(map(data.get("known"))).containsEntry("mono_ns", Long.toString(SECOND));
  }

  @Test
  void shouldCloseAPublishedDutyWithoutClPublicationTelemetry() {
    ClMeasurement.stop();
    loadDuties(proposer(1001, 5, true));
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1001);

    final DutyRun run = OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey);
    run.signingRandaoReveal();
    run.constructing();
    run.constructed(block.getMessage());
    run.publishing(block.getRoot());
    advance(70 * MILLI);
    run.published(block);

    final TelemetryEvent completed = only("eth.orbit.duty_completed");
    final Map<String, Object> data = data(completed);
    assertThat(data)
        .containsEntry("outcome", "published")
        .containsEntry("reason", "none")
        .containsEntry("proposal_attempt", NOT_EXPOSED)
        .containsEntry("block_root", block.getRoot().toHexString())
        .containsEntry("cl_publication", NOT_EXPOSED)
        .containsEntry("published_at", NOT_EXPOSED);
    assertThat(map(data.get("closed"))).containsEntry("cause", "resolved");
    assertThat(completed.errorType()).isEmpty();
    // a duty runs once
    assertThat(OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey)).isSameAs(DutyRun.NOOP);
  }

  @Test
  void shouldJoinAPublishedDutyToItsAttemptAndClPublication() {
    enabled = Set.of("cl", "orbit");
    start();
    records.clear();
    loadDuties(proposer(1001, 5, true));
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1001);

    final Attempt attempt = OrbitMeasurement.proposalAttempt(SLOT_1001);
    attempt.built(block.getMessage());
    final DutyRun run = OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey);
    run.constructing();
    run.constructed(block.getMessage());
    run.publishing(block.getRoot());
    final ClMeasurement.Publication publication =
        ClMeasurement.publication(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, block);
    advance(10 * MILLI);
    publication.invoked();
    final long invokedMono = monoNanos.get();
    run.published(block);
    assertThat(named("eth.orbit.duty_completed")).isEmpty();
    advance(10 * MILLI);
    publication.returned(Optional.empty());

    final Map<String, Object> data = data(only("eth.orbit.duty_completed"));
    final Map<String, Object> clPublication =
        map(data(only("eth.cl.object_publication")).get("publication"));
    assertThat(data)
        .containsEntry("outcome", "published")
        .containsEntry("proposal_attempt", data(only("eth.orbit.proposal_attempt")).get("attempt"))
        .containsEntry("cl_publication", clPublication);
    assertThat(map(data.get("published_at"))).containsEntry("mono_ns", Long.toString(invokedMono));
  }

  @Test
  void shouldFailADutyWhoseGossipPublicationFailed() {
    enabled = Set.of("cl", "orbit");
    start();
    records.clear();
    loadDuties(proposer(1001, 5, true));
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1001);
    final DutyRun run = OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey);
    run.publishing(block.getRoot());
    final ClMeasurement.Publication publication =
        ClMeasurement.publication(ObjectKind.BEACON_BLOCK, BLOCK_TOPIC, block);
    publication.invoked();
    publication.returned(Optional.of("no_peers"));

    run.published(block);

    final TelemetryEvent completed = only("eth.orbit.duty_completed");
    assertThat(data(completed))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "publication")
        .containsEntry("published_at", NOT_REACHED);
    assertThat(completed.errorType()).contains("publication");
  }

  @Test
  void shouldFailADutyWithTheStepItReached() {
    loadDuties(proposer(1001, 5, true));
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1001);
    final DutyRun run = OrbitMeasurement.dutyStarted(SLOT_1001, validatorKey);
    run.constructing();
    run.constructed(block.getMessage());

    run.failed();

    final TelemetryEvent completed = only("eth.orbit.duty_completed");
    assertThat(data(completed))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "signing")
        .containsEntry("proposal_attempt", NOT_EXPOSED)
        .containsEntry("block_root", NOT_REACHED)
        .containsEntry("cl_publication", NOT_REACHED)
        .containsEntry("published_at", NOT_REACHED);
    assertThat(completed.errorType()).contains("signing");
  }

  @Test
  void shouldCancelDutiesAReloadDrops() {
    loadDuties(proposer(1001, 5, true), proposer(1002, 5, true));

    loadDuties(proposer(1001, 9, false), proposer(1002, 5, false));

    assertThat(named("eth.orbit.duty_completed"))
        .extracting(record -> data(record).get("slot"), record -> data(record).get("reason"))
        .containsExactly(tuple(1001L, "reorg"), tuple(1002L, "other"));
    assertThat(named("eth.orbit.duty_completed"))
        .allSatisfy(
            record ->
                assertThat(data(record))
                    .containsEntry("outcome", "cancelled")
                    .containsEntry("proposal_attempt", NOT_REACHED));
  }

  @Test
  void shouldExpireDutiesAndAttemptsOpenTooLong() {
    loadDuties(proposer(1001, 5, true));
    final Attempt attempt = OrbitMeasurement.proposalAttempt(SLOT_1001);
    attempt.prepared(Bytes32.ZERO, () -> UInt64.valueOf(5));

    OrbitMeasurement.onSlot(UInt64.valueOf(1003));
    assertThat(named("eth.orbit.duty_completed")).isEmpty();
    OrbitMeasurement.onSlot(UInt64.valueOf(1004));

    final Map<String, Object> duty = data(only("eth.orbit.duty_completed"));
    assertThat(duty).containsEntry("outcome", "unknown").containsEntry("reason", "none");
    assertThat(map(duty.get("closed"))).containsEntry("cause", "expired");
    final Map<String, Object> built = data(only("eth.orbit.proposal_attempt"));
    assertThat(built).containsEntry("outcome", "unknown");
    assertThat(map(built.get("closed"))).containsEntry("cause", "expired");
    assertThat(map(built.get("packing"))).containsEntry("outcome", "not_reached");
  }

  @Test
  void shouldRecordABuiltAttemptWithItsPacking() {
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock(1001);
    final Attempt attempt = OrbitMeasurement.proposalAttempt(SLOT_1001);
    attempt.prepared(block.getParentRoot(), () -> block.getProposerIndex());
    advance(MILLI);
    final Packing packing = OrbitMeasurement.packing(SLOT_1001);
    advance(MILLI);
    packing.selectionCut();
    advance(MILLI);
    packing.completed(
        new BlockAttestations(
            List.of(), new SingleAttestationGrouping(List.of(), 10, 3, false, 8, 2), 1024));
    advance(MILLI);

    attempt.built(block);

    final Map<String, Object> data = data(only("eth.orbit.proposal_attempt"));
    assertThat(data)
        .containsEntry("duty", NOT_EXPOSED)
        .containsEntry("slot", 1001L)
        .containsEntry("proposer_index", block.getProposerIndex().longValue())
        .containsEntry("outcome", "built")
        .containsEntry("reason", "none")
        .containsEntry("candidate_root", block.getRoot().toHexString())
        .containsEntry("parent_root", block.getParentRoot().toHexString());
    final Map<String, Object> packed = map(data.get("packing"));
    assertThat(packed).containsEntry("outcome", "completed").containsEntry("ordinary_limit", 1024L);
    assertThat(mono(packed.get("started"))).isEqualTo(SECOND + MILLI);
    assertThat(mono(packed.get("selection_cut"))).isEqualTo(SECOND + 2 * MILLI);
    assertThat(mono(packed.get("finished"))).isEqualTo(SECOND + 3 * MILLI);
    assertThat(map(packed.get("eligible")))
        .isEqualTo(Map.of("scope", "examined", "core", 10L, "orbit", 3L));
    assertThat(map(packed.get("selected"))).isEqualTo(Map.of("core", 8L, "orbit", 2L));
    assertThat(map(packed.get("attester_slashing")))
        .containsEntry("reserved", Map.of("missing", "not_applicable"))
        .containsEntry("selected", Map.of("missing", "not_applicable"));
  }

  @Test
  void shouldRecordAFailedAttemptOnlyOnceItsProposerIsKnown() {
    OrbitMeasurement.proposalAttempt(SLOT_1001).failed();
    assertThat(named("eth.orbit.proposal_attempt")).isEmpty();
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.orbit.proposal_attempt",
                "proposer_unknown"))
        .isEqualTo(1);

    final Attempt attempt = OrbitMeasurement.proposalAttempt(SLOT_1001);
    attempt.prepared(Bytes32.ZERO, () -> UInt64.valueOf(5));
    attempt.failed();

    final TelemetryEvent failed = only("eth.orbit.proposal_attempt");
    assertThat(data(failed))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "construction")
        .containsEntry("candidate_root", NOT_REACHED)
        .containsEntry("parent_root", Bytes32.ZERO.toHexString());
    assertThat(map(data(failed).get("packing"))).containsEntry("outcome", "not_reached");
    assertThat(failed.errorType()).contains("construction");
  }

  @Test
  void shouldLeaveAnAmbiguousPackingUnjoined() {
    OrbitMeasurement.proposalAttempt(SLOT_1001);
    OrbitMeasurement.proposalAttempt(SLOT_1001);

    assertThat(OrbitMeasurement.packing(SLOT_1001)).isSameAs(Packing.NOOP);
    assertThat(OrbitMeasurement.packing(UInt64.valueOf(1002))).isSameAs(Packing.NOOP);
  }

  @Test
  void shouldIgnoreSlotsBeforePq() {
    OrbitMeasurement.stop();
    spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.valueOf(200));
    start();

    assertThat(OrbitMeasurement.proposalAttempt(SLOT_1001)).isSameAs(Attempt.NOOP);
    loadDuties(proposer(1001, 5, true));
    assertThat(named("eth.orbit.duty_scheduled")).isEmpty();
  }

  @Test
  void shouldRecordAValidVerificationPhase() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1001);
    final Verification verification = OrbitMeasurement.verification(block);
    verification.phaseStarted();
    advance(MILLI);
    verification.verificationStarted();
    verification.verificationStarted();
    verification.verificationStarted();
    advance(MILLI);
    verification.phaseFinished(true, OptionalLong.of(3));
    verification.close();
    verification.close();

    final TelemetryEvent record = only("eth.orbit.block_verification");
    final Map<String, Object> data = data(record);
    assertThat(data)
        .containsEntry("slot", 1001L)
        .containsEntry("block_root", block.getRoot().toHexString())
        .containsEntry("cl_processing", NOT_EXPOSED)
        .containsEntry("outcome", "valid")
        .containsEntry("reason", "none")
        .containsEntry("counts_coverage", "complete")
        .containsEntry("input_signatures", 3L)
        .containsEntry("fresh_verifications", 3L)
        .containsEntry("cache_hits", 0L);
    assertThat(mono(data.get("started"))).isEqualTo(SECOND);
    assertThat(mono(data.get("finished"))).isEqualTo(SECOND + 2 * MILLI);
    assertThat(map(data.get("closed"))).isEqualTo(ClMeasurement.closed(at(2 * MILLI), "resolved"));
    assertThat(record.errorType()).isEmpty();
  }

  @Test
  void shouldRecordAnInvalidSignature() {
    final Verification verification =
        OrbitMeasurement.verification(dataStructureUtil.randomSignedBeaconBlock(1001));
    verification.phaseStarted();
    verification.verificationStarted();
    verification.verificationStarted();
    verification.phaseFinished(false, OptionalLong.empty());
    verification.close();

    final TelemetryEvent record = only("eth.orbit.block_verification");
    assertThat(data(record))
        .containsEntry("outcome", "invalid")
        .containsEntry("reason", "invalid_signature")
        .containsEntry("counts_coverage", "complete")
        .containsEntry("input_signatures", NOT_EXPOSED)
        .containsEntry("fresh_verifications", 2L);
    assertThat(record.errorType()).contains("invalid_signature");
  }

  @Test
  void shouldRecordAVerificationThatNeverReachedThePhase() {
    OrbitMeasurement.verification(dataStructureUtil.randomSignedBeaconBlock(1001)).close();

    assertThat(data(only("eth.orbit.block_verification")))
        .containsEntry("outcome", "not_reached")
        .containsEntry("reason", "early_gate")
        .containsEntry("started", NOT_REACHED)
        .containsEntry("finished", NOT_REACHED)
        .containsEntry("counts_coverage", "not_reached")
        .containsEntry("fresh_verifications", NOT_REACHED)
        .containsEntry("cache_hits", NOT_REACHED);
  }

  @Test
  void shouldRecordAnEmptyBlockWithNoVerificationTiming() {
    final Verification verification =
        OrbitMeasurement.verification(dataStructureUtil.randomSignedBeaconBlock(1001));
    verification.phaseStarted();
    verification.phaseFinished(true, OptionalLong.of(0));
    verification.close();

    assertThat(data(only("eth.orbit.block_verification")))
        .containsEntry("outcome", "valid")
        .containsEntry("started", Map.of("missing", "not_applicable"))
        .containsEntry("finished", Map.of("missing", "not_applicable"))
        .containsEntry("input_signatures", 0L)
        .containsEntry("fresh_verifications", 0L);
  }

  @Test
  void shouldRecordABackendError() {
    final Verification verification =
        OrbitMeasurement.verification(dataStructureUtil.randomSignedBeaconBlock(1001));
    verification.phaseStarted();
    verification.verificationStarted();
    verification.phaseFailed(new IllegalStateException("backend"));
    verification.close();

    final TelemetryEvent record = only("eth.orbit.block_verification");
    assertThat(data(record))
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "backend_error")
        .containsEntry("fresh_verifications", 1L);
    assertThat(record.errorType()).contains("backend_error");
  }

  @Test
  void shouldAbandonOpenWorkOnStop() {
    loadDuties(proposer(1001, 5, true));
    OrbitMeasurement.proposalAttempt(SLOT_1001);

    OrbitMeasurement.stop();

    assertThat(named("eth.orbit.duty_completed")).isEmpty();
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.orbit.duty_completed",
                "shutdown"))
        .isEqualTo(1);
  }

  private void loadDuties(final Proposer... proposers) {
    OrbitMeasurement.proposerDutiesLoaded(
        spec.computeEpochAtSlot(proposers[0].slot()), List.of(proposers));
  }

  private Proposer proposer(final long slot, final long index, final boolean local) {
    return new Proposer(
        UInt64.valueOf(slot),
        UInt64.valueOf(index),
        local ? Optional.of(validatorKey) : Optional.empty());
  }

  private TimePoint at(final long offsetNanos) {
    return new TimePoint(
        PROCESS_ID.toString(), START_UNIX + SECOND + offsetNanos, SECOND + offsetNanos);
  }

  private void advance(final long nanos) {
    monoNanos.addAndGet(nanos);
  }

  private List<String> eventNames() {
    return records.stream().map(TelemetryEvent::name).toList();
  }

  private List<TelemetryEvent> named(final String name) {
    return records.stream().filter(record -> record.name().equals(name)).toList();
  }

  private TelemetryEvent only(final String name) {
    final List<TelemetryEvent> named = named(name);
    assertThat(named).hasSize(1);
    return named.getFirst();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent event) {
    return (Map<String, Object>) event.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(final Object value) {
    return (Map<String, Object>) value;
  }

  private static long mono(final Object point) {
    return Long.parseLong((String) map(point).get("mono_ns"));
  }
}
