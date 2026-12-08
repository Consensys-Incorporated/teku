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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind.PAYLOAD_ATTESTATION;
import static tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind.SINGLE_ATTESTATION;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Publication;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Receipt;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Sampling;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.SubscriptionHistory;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteTopic;

class ClVoteMeasurementTest {

  private static final long SECOND = 1_000_000_000L;
  private static final long START_UNIX = 1_800_000_000L * SECOND;
  private static final Duration SLOT = Duration.ofSeconds(12);
  // slot 1000 at the start, the first of epoch 125 of the minimal preset's 8 slots
  private static final long START_SLOT = 1000;
  private static final int SLOTS_PER_EPOCH = 8;
  private static final UUID PROCESS_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
  private static final Bytes4 FORK_DIGEST = Bytes4.fromHexString("0x12345678");
  private static final String PTC_TOPIC = "/eth2/12345678/payload_attestation_message/ssz_snappy";
  private static final Bytes GOSSIP_ID =
      Bytes.fromHexString("0xabababababababababababababababababababab");
  private static final Bytes OTHER_GOSSIP_ID =
      Bytes.fromHexString("0xcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd");

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final AtomicLong monoNanos = new AtomicLong(SECOND);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final List<TelemetryEvent> records = new ArrayList<>();
  private final List<FakeSubscriptions> subscriptions = new ArrayList<>();
  private Set<String> enabledFamilies = Set.of("cl-ptc", "cl-attestation");

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return enabledFamilies.contains(family);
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

  @AfterEach
  void tearDown() {
    ClVoteMeasurement.stop();
    ClVoteMeasurement.configure(Map.of());
    subscriptions.forEach(fake -> fake.active = false);
  }

  private void start(final Map<VoteKind, Sampling> samplings) {
    ClVoteMeasurement.configure(samplings);
    ClVoteMeasurement.start(
        new ClMeasurement.Context(
            Bytes32.fromHexString("0x11" + "11".repeat(31)),
            UInt64.valueOf(START_UNIX / SECOND - START_SLOT * SLOT.toSeconds()),
            SLOT,
            "v26.12.0"),
        events,
        new ClMeasurementMetrics(metricsSystem));
  }

  private void startBoth(final Optional<List<Integer>> ptc, final Optional<List<Integer>> att) {
    start(
        Map.of(
            PAYLOAD_ATTESTATION, Sampling.of(SLOTS_PER_EPOCH, ptc),
            SINGLE_ATTESTATION, Sampling.of(SLOTS_PER_EPOCH, att)));
  }

  private void startAllSlots() {
    startBoth(Optional.empty(), Optional.empty());
  }

  @Test
  void shouldPublishAContextForEachEnabledProfile() {
    startBoth(Optional.of(List.of(6, 2, 4)), Optional.of(List.of(4, 0)));

    assertThat(records).hasSize(2);
    final TelemetryEvent ptc = records.get(0);
    assertThat(ptc.name()).isEqualTo("eth.cl.context");
    assertThat(ptc.family()).contains("cl-ptc");
    assertThat(coverageKinds(ptc)).containsExactly("payload_attestation_message");
    assertThat(data(ptc))
        .containsEntry(
            "ptc_sampling", Map.of("slots_per_epoch", 8L, "slot_positions", List.of(2L, 4L, 6L)))
        .doesNotContainKeys("attestation_sampling", "attestation_subscriptions");
    assertThat(map(data(ptc), "limits"))
        .containsEntry("dedup_slots", 4L)
        .containsEntry("max_tracked_receipts", 4096L);

    final TelemetryEvent attestation = records.get(1);
    assertThat(attestation.family()).contains("cl-attestation");
    assertThat(coverageKinds(attestation)).containsExactly("single_attestation");
    assertThat(data(attestation))
        .containsEntry(
            "attestation_sampling",
            Map.of("slots_per_epoch", 8L, "slot_positions", List.of(0L, 4L)))
        .containsKey("attestation_subscriptions")
        .doesNotContainKey("ptc_sampling");
    assertThat(map(data(attestation), "limits")).containsEntry("max_tracked_receipts", 16384L);
    assertThat(map(data(attestation), "attestation_subscriptions"))
        .containsEntry("status", "available");
  }

  @Test
  void shouldDefaultToEverySlotOfTheEpoch() {
    start(Map.of(PAYLOAD_ATTESTATION, Sampling.of(SLOTS_PER_EPOCH, Optional.empty())));

    assertThat(records).hasSize(1);
    assertThat(map(data(records.getFirst()), "ptc_sampling"))
        .containsEntry("slot_positions", List.of(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L));
    for (long slot = START_SLOT; slot < START_SLOT + SLOTS_PER_EPOCH; slot++) {
      receivePtc(ptcVote(slot, 1), Bytes.ofUnsignedLong(slot));
    }
    assertThat(eventNames()).filteredOn("eth.cl.object_received"::equals).hasSize(8);
  }

  @Test
  void shouldMeasureOnlyTheProfilesWhoseFamilyIsEnabled() {
    enabledFamilies = Set.of("cl-attestation");
    startAllSlots();

    assertThat(records).hasSize(1);
    assertThat(records.getFirst().family()).contains("cl-attestation");
    assertThat(ClVoteMeasurement.isEnabled(PAYLOAD_ATTESTATION)).isFalse();
    assertThat(ClVoteMeasurement.isEnabled(SINGLE_ATTESTATION)).isTrue();
    assertThat(ptcReceipt(GOSSIP_ID).isRecording()).isFalse();
    assertThat(
            ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, ptcVote(START_SLOT, 1), FORK_DIGEST))
        .isSameAs(Publication.NOOP);
  }

  @Test
  void shouldRecordNothingWhenNoProfileIsEnabled() {
    enabledFamilies = Set.of("cl");
    startAllSlots();
    final FakeSubscriptions fake = subscriptions(1, 2);
    fake.change(true, 3);

    assertThat(records).isEmpty();
    assertThat(ptcReceipt(GOSSIP_ID)).isSameAs(Receipt.NOOP);
    assertThat(
            ClVoteMeasurement.publication(
                SINGLE_ATTESTATION, attestation(START_SLOT, 1, 2), FORK_DIGEST))
        .isSameAs(Publication.NOOP);
  }

  @Test
  void shouldRejectInvalidSamplings() {
    assertThatThrownBy(() -> Sampling.of(8, Optional.of(List.of(8))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not in an epoch of 8 slots");
    assertThatThrownBy(() -> Sampling.of(8, Optional.of(List.of(1, 1))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Sampling.of(8, Optional.of(List.of())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Sampling.of(0, Optional.empty()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Sampling.of(65, Optional.empty()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Sampling.of(64, Optional.of(List.of(63, 0))).slotPositions()).containsExactly(0, 63);
  }

  @Test
  void shouldRecordReceiptOfASampledPtcVoteAtItsDeliveryTime() {
    startBoth(Optional.of(List.of(0)), Optional.of(List.of(0)));
    records.clear();
    final PayloadAttestationMessage vote = ptcVote(START_SLOT, 42);
    final Receipt receipt = ptcReceipt(GOSSIP_ID);
    final Map<String, Object> delivered = point();
    monoNanos.addAndGet(5_000_000L);
    receipt.decoded(vote);

    assertThat(records).hasSize(1);
    final TelemetryEvent received = records.getFirst();
    assertThat(received.name()).isEqualTo("eth.cl.object_received");
    assertThat(received.family()).contains("cl-ptc");
    assertThat(received.timestampUnixNanos()).isEqualTo(START_UNIX + SECOND);
    final Map<String, Object> data = data(received);
    assertThat(data)
        .containsEntry("object_kind", "payload_attestation_message")
        .containsEntry("source", "gossip")
        .containsEntry("received", delivered)
        .containsEntry("message", Map.of("topic", PTC_TOPIC, "gossip_id", GOSSIP_ID.toHexString()))
        .doesNotContainKey("attestation_subnet");
    assertThat(map(data, "receipt"))
        .isEqualTo(Map.of("process_id", PROCESS_ID.toString(), "id", "ptc-rx-1"));
    assertThat(map(data, "object"))
        .containsEntry("kind", "payload_attestation_message")
        .containsEntry("fork_digest", "0x12345678")
        .containsEntry("slot", START_SLOT)
        .containsEntry("validator_index", "42")
        .containsEntry("beacon_block_root", vote.getData().getBeaconBlockRoot().toHexString())
        .containsEntry("payload_present", vote.getData().isPayloadPresent())
        .containsEntry("blob_data_available", vote.getData().isBlobDataAvailable())
        .containsEntry("signed_vote_root", vote.hashTreeRoot().toHexString());
  }

  @Test
  void shouldRecordReceiptOfAnAttestationWithItsSubnet() {
    startAllSlots();
    records.clear();
    final SingleAttestation vote = attestation(START_SLOT, 3, 77);
    attestationReceipt(5, GOSSIP_ID).decoded(vote);

    final Map<String, Object> data = data(records.getFirst());
    assertThat(records.getFirst().family()).contains("cl-attestation");
    assertThat(map(data, "receipt")).containsEntry("id", "att-rx-1");
    assertThat(data)
        .containsEntry("object_kind", "single_attestation")
        .containsEntry("attestation_subnet", 5L);
    assertThat(map(data, "object"))
        .containsEntry("kind", "single_attestation")
        .containsEntry("slot", START_SLOT)
        .containsEntry("committee_index", "3")
        .containsEntry("attester_index", "77")
        .containsEntry("beacon_block_root", vote.getData().getBeaconBlockRoot().toHexString())
        .containsEntry("signed_vote_root", vote.hashTreeRoot().toHexString());
  }

  @Test
  void shouldSampleByTheVotesSlotNotTheReceiversSlot() {
    startBoth(Optional.of(List.of(7)), Optional.of(List.of(7)));
    records.clear();
    // slot 1007 is the last of its epoch; its vote arrives late, in the first slot of the next
    monoNanos.addAndGet(8 * SLOT.toNanos());
    receivePtc(ptcVote(START_SLOT + 7, 1), GOSSIP_ID);
    // a vote of the receiver's own slot, position 0, isn't sampled
    receivePtc(ptcVote(START_SLOT + 8, 1), OTHER_GOSSIP_ID);

    assertThat(records).hasSize(1);
    assertThat(map(data(records.getFirst()), "object")).containsEntry("slot", START_SLOT + 7);
  }

  @Test
  void shouldNotHashUnsampledVotes() {
    startBoth(Optional.of(List.of(1)), Optional.of(List.of(1)));
    records.clear();
    final PayloadAttestationMessage vote = spy(ptcVote(START_SLOT, 1));
    receivePtc(vote, GOSSIP_ID);
    ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, vote, FORK_DIGEST);

    assertThat(records).isEmpty();
    verify(vote, never()).hashTreeRoot();
  }

  @Test
  void shouldIgnoreDuplicateDeliveriesWithinFourReceiverSlots() {
    startAllSlots();
    records.clear();
    final PayloadAttestationMessage vote = ptcVote(START_SLOT, 1);
    receivePtc(vote, GOSSIP_ID);
    monoNanos.addAndGet(3 * SLOT.toNanos());
    receivePtc(vote, GOSSIP_ID);
    assertThat(records).hasSize(1);

    monoNanos.addAndGet(SLOT.toNanos());
    receivePtc(vote, GOSSIP_ID);
    assertThat(records).hasSize(2);
  }

  @Test
  void shouldRecordAnAttestationDeliveredOnEachSubnetTopic() {
    startAllSlots();
    records.clear();
    final SingleAttestation vote = attestation(START_SLOT, 0, 1);
    attestationReceipt(1, GOSSIP_ID).decoded(vote);
    attestationReceipt(2, GOSSIP_ID).decoded(vote);
    attestationReceipt(2, GOSSIP_ID).decoded(vote);

    assertThat(records)
        .extracting(record -> data(record).get("attestation_subnet"))
        .containsExactly(1L, 2L);
  }

  @Test
  void shouldLoseNewKeysWhileTheReceiptPoolIsFullAndUntilTheirWindowsEnd() {
    start(Map.of(PAYLOAD_ATTESTATION, Sampling.of(SLOTS_PER_EPOCH, Optional.empty())));
    records.clear();
    final PayloadAttestationMessage vote = ptcVote(START_SLOT, 1);
    for (int i = 0; i < 4096; i++) {
      receivePtc(vote, Bytes.ofUnsignedInt(i));
    }
    assertThat(records).hasSize(4096);

    // full: a new key is lost, so for its window new keys might be its copies
    monoNanos.addAndGet(3 * SLOT.toNanos());
    receivePtc(vote, GOSSIP_ID);
    assertThat(receiptLosses("key_pool_full")).isEqualTo(1);
    // the full pool's keys expired, but the lost key's window, to slot 1007, hasn't
    monoNanos.addAndGet(SLOT.toNanos());
    receivePtc(vote, OTHER_GOSSIP_ID);
    receivePtc(vote, OTHER_GOSSIP_ID);
    assertThat(receiptLosses("incomplete_window")).isEqualTo(1);
    assertThat(records).hasSize(4096);

    monoNanos.addAndGet(3 * SLOT.toNanos());
    receivePtc(vote, GOSSIP_ID);
    assertThat(records).hasSize(4097);
    // a suppressed key stays suppressed through its window, from its latest copy
    receivePtc(vote, OTHER_GOSSIP_ID);
    assertThat(records).hasSize(4097);
    monoNanos.addAndGet(4 * SLOT.toNanos());
    receivePtc(vote, OTHER_GOSSIP_ID);
    assertThat(records).hasSize(4098);
  }

  @Test
  void shouldCountMessagesNotDecodedAsLost() {
    startAllSlots();
    ptcReceipt(GOSSIP_ID).notDecoded();
    final Receipt decoded = ptcReceipt(OTHER_GOSSIP_ID);
    decoded.decoded(ptcVote(START_SLOT, 1));
    decoded.notDecoded();

    assertThat(receiptLosses("not_decoded")).isEqualTo(1);
  }

  @Test
  void shouldRecordPublicationOfADutyVoteAsItsOriginator() {
    startAllSlots();
    records.clear();
    ClVoteMeasurement.dutyServed(PAYLOAD_ATTESTATION, UInt64.valueOf(START_SLOT), 42);
    final PayloadAttestationMessage vote = ptcVote(START_SLOT, 42);
    final Map<String, Object> handoff = point();
    final Publication publication =
        ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, vote, FORK_DIGEST);
    monoNanos.addAndGet(1_000_000L);
    final Map<String, Object> invoked = point();
    publication.invoked();
    monoNanos.addAndGet(1_000_000L);
    final Map<String, Object> returned = point();
    publication.returned(Optional.empty());

    assertThat(records).hasSize(1);
    final TelemetryEvent record = records.getFirst();
    assertThat(record.name()).isEqualTo("eth.cl.object_publication");
    assertThat(record.family()).contains("cl-ptc");
    assertThat(record.errorType()).isEmpty();
    final Map<String, Object> data = data(record);
    assertThat(data)
        .containsEntry(
            "publication", Map.of("process_id", PROCESS_ID.toString(), "id", "ptc-pub-1"))
        .containsEntry("object_kind", "payload_attestation_message")
        .containsEntry("message", Map.of("missing", "not_exposed"))
        .containsEntry("role", "originator")
        .containsEntry(
            "origin",
            Map.of("basis", "local_duty", "reference", "teku-ptc-duty/slot/1000/validator/42"))
        .containsEntry("handoff", handoff)
        .containsEntry("invoked", invoked)
        .containsEntry("result", Map.of("outcome", "accepted", "stage", "network", "at", returned))
        .containsEntry("closed", Map.of("at", returned, "cause", "resolved"))
        .doesNotContainKey("attestation_subnet");
    assertThat(map(data, "object")).containsEntry("validator_index", "42");
  }

  @Test
  void shouldRecordAVoteWithoutAServedDutyAsAnApiSubmission() {
    startAllSlots();
    records.clear();
    ClVoteMeasurement.dutyServed(SINGLE_ATTESTATION, UInt64.valueOf(START_SLOT), 42);
    final Publication publication =
        ClVoteMeasurement.publication(
            SINGLE_ATTESTATION, attestation(START_SLOT, 0, 43), FORK_DIGEST);
    publication.routed(9);
    publication.invoked();
    publication.returned(Optional.of("no_peers"));

    final TelemetryEvent record = records.getFirst();
    assertThat(record.errorType()).contains("no_peers");
    assertThat(data(record))
        .containsEntry("role", "api_submission")
        .containsEntry("origin", Map.of("basis", "unknown"))
        .containsEntry("attestation_subnet", 9L);
    assertThat(map(data(record), "result"))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "network")
        .containsEntry("reason", "no_peers");
  }

  @Test
  void shouldRecordLocalFailuresAndDuplicates() {
    startAllSlots();
    records.clear();
    final Publication local =
        ClVoteMeasurement.publication(
            SINGLE_ATTESTATION, attestation(START_SLOT, 0, 1), FORK_DIGEST);
    local.returned(Optional.of("encode_error"));
    final Publication duplicate =
        ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, ptcVote(START_SLOT, 1), FORK_DIGEST);
    duplicate.invoked();
    duplicate.returned(Optional.of("duplicate"));

    final Map<String, Object> localData = data(records.get(0));
    assertThat(localData)
        .containsEntry("invoked", Map.of("missing", "not_reached"))
        .containsEntry("attestation_subnet", Map.of("missing", "not_exposed"));
    assertThat(map(localData, "result"))
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "local")
        .containsEntry("reason", "encode_error");
    assertThat(records.get(0).errorType()).contains("encode_error");
    assertThat(map(data(records.get(1)), "result"))
        .containsEntry("outcome", "duplicate_suppressed")
        .containsEntry("stage", "network");
    assertThat(records.get(1).errorType()).isEmpty();
  }

  @Test
  void shouldExpirePublicationsWithoutAResultAfterTwoSlots() {
    startAllSlots();
    records.clear();
    final Publication publication =
        ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, ptcVote(START_SLOT, 1), FORK_DIGEST);
    publication.invoked();
    monoNanos.addAndGet(2 * SLOT.toNanos() - 1);
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 1));
    assertThat(records).isEmpty();

    monoNanos.incrementAndGet();
    final Map<String, Object> expired = point();
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 2));
    publication.returned(Optional.empty());

    assertThat(records).hasSize(1);
    assertThat(data(records.getFirst()))
        .containsEntry("result", Map.of("outcome", "pending"))
        .containsEntry("closed", Map.of("at", expired, "cause", "expired"));
  }

  @Test
  void shouldCountPublicationsOpenAtStopAsLost() {
    startAllSlots();
    ClVoteMeasurement.publication(PAYLOAD_ATTESTATION, ptcVote(START_SLOT, 1), FORK_DIGEST);
    ClVoteMeasurement.stop();

    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.cl.object_publication",
                "shutdown"))
        .isEqualTo(1);
  }

  @Test
  void shouldRecordSubscriptionHistoryIncludingUnsampledSlots() {
    final FakeSubscriptions fake = subscriptions(4, 1);
    startBoth(Optional.of(List.of(0)), Optional.of(List.of(0)));
    // the start's snapshot
    assertThat(subscriptionRecords()).hasSize(1);

    // slot 1001 isn't sampled, but its subscriptions are still recorded
    monoNanos.addAndGet(SLOT.toNanos());
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 1));
    fake.change(true, 7);
    fake.change(false, 1);

    final List<Map<String, Object>> history = subscriptionRecords();
    assertThat(history)
        .extracting(
            data -> data.get("subscription_seq"),
            data -> data.get("operation"),
            data -> data.get("subnets"))
        .containsExactly(
            tuple(0L, "snapshot", List.of(1L, 4L)),
            tuple(1L, "subscribe", List.of(7L)),
            tuple(2L, "unsubscribe", List.of(1L)));
    assertThat(history.getFirst())
        .containsEntry("fork_digest", "0x12345678")
        .containsKey("observed");
    assertThat(records)
        .filteredOn(record -> record.name().equals("eth.cl.attestation_subscription"))
        .allSatisfy(record -> assertThat(record.family()).contains("cl-attestation"));
  }

  @Test
  void shouldSnapshotSubscriptionsAtTheFirstSlotOfEachEpoch() {
    final FakeSubscriptions fake = subscriptions(2);
    startAllSlots();
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT));
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 7));
    assertThat(subscriptionRecords()).hasSize(1);

    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 8));
    ClVoteMeasurement.onSlot(UInt64.valueOf(START_SLOT + 8));
    fake.change(true, 3);

    assertThat(subscriptionRecords())
        .extracting(data -> data.get("subscription_seq"), data -> data.get("operation"))
        .containsExactly(tuple(0L, "snapshot"), tuple(1L, "snapshot"), tuple(2L, "subscribe"));
  }

  @Test
  void shouldStartANewSubscriptionStreamInEachSession() {
    final FakeSubscriptions fake = subscriptions(2);
    startAllSlots();
    fake.change(true, 3);
    ClVoteMeasurement.stop();
    fake.change(true, 4);
    records.clear();

    startAllSlots();
    fake.change(false, 2);

    assertThat(subscriptionRecords())
        .extracting(
            data -> data.get("subscription_seq"),
            data -> data.get("operation"),
            data -> data.get("subnets"))
        .containsExactly(
            tuple(0L, "snapshot", List.of(2L, 3L, 4L)), tuple(1L, "unsubscribe", List.of(2L)));
  }

  @Test
  void shouldStartAStreamWithASnapshotWhenItsFirstReportIsAChange() {
    startAllSlots();
    // subscriptions created after the start, as for a new fork
    final FakeSubscriptions fake = subscriptions();
    records.clear();
    fake.change(true, 5);
    fake.change(true, 6);

    assertThat(subscriptionRecords())
        .extracting(
            data -> data.get("subscription_seq"),
            data -> data.get("operation"),
            data -> data.get("subnets"))
        .containsExactly(tuple(0L, "snapshot", List.of(5L)), tuple(1L, "subscribe", List.of(6L)));
  }

  @Test
  void shouldMapVoteTopics() {
    assertThat(VoteTopic.forTopicName("payload_attestation_message"))
        .contains(new VoteTopic(PAYLOAD_ATTESTATION, OptionalInt.empty()));
    assertThat(VoteTopic.forTopicName("beacon_attestation_63"))
        .contains(new VoteTopic(SINGLE_ATTESTATION, OptionalInt.of(63)));
    assertThat(VoteTopic.forTopicName("beacon_aggregate_and_proof")).isEmpty();
    assertThat(VoteTopic.forTopicName("beacon_attestation_x")).isEmpty();
  }

  /** Attestation subnet subscriptions, reporting under their own lock as the real ones do. */
  private static class FakeSubscriptions implements ClVoteMeasurement.SubnetSubscriptions {
    private final Set<Integer> subnets = new TreeSet<>();
    private final SubscriptionHistory history;
    private volatile boolean active = true;

    FakeSubscriptions(final Collection<Integer> initial) {
      subnets.addAll(initial);
      history = ClVoteMeasurement.subscriptionHistory(FORK_DIGEST, this);
    }

    @Override
    public synchronized void reportSnapshot() {
      if (active) {
        history.snapshot(List.copyOf(subnets));
      }
    }

    synchronized void change(final boolean subscribe, final int subnet) {
      if (subscribe ? subnets.add(subnet) : subnets.remove(subnet)) {
        history.changed(subscribe, subnet, List.copyOf(subnets));
      }
    }
  }

  private FakeSubscriptions subscriptions(final Integer... subnets) {
    final FakeSubscriptions fake = new FakeSubscriptions(List.of(subnets));
    subscriptions.add(fake);
    return fake;
  }

  private void receivePtc(final PayloadAttestationMessage vote, final Bytes gossipId) {
    ptcReceipt(gossipId).decoded(vote);
  }

  private Receipt ptcReceipt(final Bytes gossipId) {
    return ClVoteMeasurement.received(
        VoteTopic.forTopicName("payload_attestation_message").orElseThrow(),
        PTC_TOPIC,
        FORK_DIGEST,
        gossipId);
  }

  private Receipt attestationReceipt(final int subnet, final Bytes gossipId) {
    return ClVoteMeasurement.received(
        VoteTopic.forTopicName("beacon_attestation_" + subnet).orElseThrow(),
        "/eth2/12345678/beacon_attestation_" + subnet + "/ssz_snappy",
        FORK_DIGEST,
        gossipId);
  }

  private PayloadAttestationMessage ptcVote(final long slot, final int validatorIndex) {
    return spec.getGenesisSchemaDefinitions()
        .toVersionGloas()
        .orElseThrow()
        .getPayloadAttestationMessageSchema()
        .create(
            UInt64.valueOf(validatorIndex),
            dataStructureUtil.randomPayloadAttestationData(UInt64.valueOf(slot)),
            dataStructureUtil.randomSignature());
  }

  private SingleAttestation attestation(
      final long slot, final int committeeIndex, final int validatorIndex) {
    return spec.getGenesisSchemaDefinitions()
        .toVersionElectra()
        .orElseThrow()
        .getSingleAttestationSchema()
        .create(
            UInt64.valueOf(committeeIndex),
            UInt64.valueOf(validatorIndex),
            dataStructureUtil.randomAttestationData(UInt64.valueOf(slot)),
            dataStructureUtil.randomSignature());
  }

  private Map<String, Object> point() {
    return events.now().toData();
  }

  private long receiptLosses(final String reason) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS,
        "observation_losses_total",
        "eth.cl.object_received",
        reason);
  }

  private List<String> eventNames() {
    return records.stream().map(TelemetryEvent::name).toList();
  }

  private List<Map<String, Object>> subscriptionRecords() {
    return records.stream()
        .filter(record -> record.name().equals("eth.cl.attestation_subscription"))
        .map(ClVoteMeasurementTest::data)
        .toList();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent record) {
    return (Map<String, Object>) record.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(final Map<String, Object> data, final String key) {
    return (Map<String, Object>) data.get(key);
  }

  @SuppressWarnings("unchecked")
  private static List<String> coverageKinds(final TelemetryEvent context) {
    return ((List<Map<String, Object>>) data(context).get("coverage"))
        .stream().map(coverage -> (String) coverage.get("object_kind")).toList();
  }
}
