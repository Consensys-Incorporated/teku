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

package tech.pegasys.teku.networking.eth2.gossip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import io.libp2p.core.pubsub.ValidationResult;
import io.libp2p.pubsub.NoPeersForOutboundMessageException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.subnets.AttestationSubnetSubscriptions;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.Eth2TopicHandler;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessage;
import tech.pegasys.teku.networking.p2p.gossip.TopicChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurementMetrics;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.Sampling;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement.VoteKind;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/** The cl-ptc and cl-attestation hooks of the gossip publication and receipt of votes. */
class ClVoteGossipTelemetryTest {

  private static final long START_UNIX = 1_800_000_000_000_000_000L;
  private static final String PROCESS_ID = "33333333-3333-4333-8333-333333333333";

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
  private final RecentChainData recentChainData = storageSystem.recentChainData();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();
  private final GossipNetwork gossipNetwork = mock(GossipNetwork.class);
  private final TopicChannel topicChannel = mock(TopicChannel.class);
  private final GossipEncoding gossipEncoding = GossipEncoding.SSZ_SNAPPY;
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final AtomicLong monoNanos = new AtomicLong(1_000);
  private final List<TelemetryEvent> records = new ArrayList<>();
  // each test's own: a test's subscriptions stay registered until collected
  private static final AtomicInteger SUBSCRIPTIONS = new AtomicInteger();
  private final Bytes4 subscriptionsDigest =
      Bytes4.fromHexString(String.format("0xc1%06x", SUBSCRIPTIONS.incrementAndGet()));
  private ForkInfo forkInfo;
  private Bytes4 forkDigest;

  private final TelemetryEvents events =
      new TelemetryEvents() {
        @Override
        public boolean isEnabled(final String family) {
          return Set.of("cl-ptc", "cl-attestation").contains(family);
        }

        @Override
        public TimePoint now() {
          return new TimePoint(PROCESS_ID, START_UNIX + monoNanos.get(), monoNanos.get());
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
  }

  private void start() {
    storageSystem.chainUpdater().initializeGenesis();
    forkInfo = recentChainData.getCurrentForkInfo().orElseThrow();
    forkDigest = recentChainData.getCurrentForkDigest().orElseThrow();
    when(gossipNetwork.subscribe(anyString(), any())).thenReturn(topicChannel);
    ClVoteMeasurement.configure(
        Map.of(
            VoteKind.PAYLOAD_ATTESTATION, Sampling.of(8, Optional.empty()),
            VoteKind.SINGLE_ATTESTATION, Sampling.of(8, Optional.empty())));
    ClVoteMeasurement.start(
        new ClMeasurement.Context(Bytes32.ZERO, UInt64.ZERO, Duration.ofSeconds(6), "test"),
        events,
        new ClMeasurementMetrics(metricsSystem));
  }

  @Test
  void shouldRecordPtcVotePublication() {
    final PayloadAttestationMessageGossipManager manager = ptcGossipManager();
    when(topicChannel.gossip(any())).thenReturn(SafeFuture.COMPLETE);
    final PayloadAttestationMessage vote = ptcVote();

    manager.publish(vote);

    final TelemetryEvent published = records.getLast();
    assertThat(published.name()).isEqualTo("eth.cl.object_publication");
    assertThat(published.family()).contains("cl-ptc");
    assertThat(body(published))
        .containsEntry("object_kind", "payload_attestation_message")
        .containsEntry("role", "api_submission");
    assertThat(data(published, "result"))
        .containsEntry("outcome", "accepted")
        .containsEntry("stage", "network");
    assertThat(data(published, "object"))
        .containsEntry("signed_vote_root", vote.hashTreeRoot().toHexString())
        .containsEntry("fork_digest", forkDigest.toHexString());
  }

  @Test
  void shouldRecordPtcVotePublicationFailure() {
    final PayloadAttestationMessageGossipManager manager = ptcGossipManager();
    when(topicChannel.gossip(any()))
        .thenReturn(SafeFuture.failedFuture(new NoPeersForOutboundMessageException("none")));

    manager.publish(ptcVote());

    assertThat(records.getLast().errorType()).contains("no_peers");
    assertThat(data(records.getLast(), "result")).containsEntry("reason", "no_peers");
  }

  @Test
  void shouldRecordPtcVoteReceiptAtDeliveryBeforeDecoding() {
    final PayloadAttestationMessageGossipManager manager = ptcGossipManager();
    final PayloadAttestationMessage vote = ptcVote();
    final Eth2TopicHandler<PayloadAttestationMessage> handler = manager.getTopicHandler();
    final PreparedGossipMessage message =
        prepare(
            handler.getTopic(),
            vote,
            SchemaDefinitionsGloas.required(spec.getGenesisSchemaDefinitions())
                .getPayloadAttestationMessageSchema());
    final Map<String, Object> delivered = events.now().toData();

    final SafeFuture<ValidationResult> result = handler.handleMessage(message);
    // decoded on a worker, later
    monoNanos.addAndGet(5_000_000);
    asyncRunner.executeQueuedActions();

    assertThat(safeJoin(result)).isEqualTo(ValidationResult.Valid);
    final TelemetryEvent received = records.getLast();
    assertThat(received.name()).isEqualTo("eth.cl.object_received");
    assertThat(received.family()).contains("cl-ptc");
    assertThat(body(received))
        .containsEntry("received", delivered)
        .containsEntry(
            "message",
            Map.of("topic", handler.getTopic(), "gossip_id", message.getMessageId().toHexString()));
    assertThat(data(received, "object"))
        .containsEntry("signed_vote_root", vote.hashTreeRoot().toHexString());
  }

  @Test
  void shouldCountAnUndecodableVoteAsLost() {
    final PayloadAttestationMessageGossipManager manager = ptcGossipManager();
    final Eth2TopicHandler<PayloadAttestationMessage> handler = manager.getTopicHandler();
    final PreparedGossipMessage message =
        gossipEncoding
            .createPreparedGossipMessageFactory(__ -> Optional.of(SpecMilestone.GLOAS))
            .create(
                handler.getTopic(),
                Bytes.fromHexString("0x0102"),
                SchemaDefinitionsGloas.required(spec.getGenesisSchemaDefinitions())
                    .getPayloadAttestationMessageSchema(),
                spec.getNetworkingConfig(),
                Optional.empty());

    final SafeFuture<ValidationResult> handled = handler.handleMessage(message);
    asyncRunner.executeQueuedActions();

    assertThat(safeJoin(handled)).isEqualTo(ValidationResult.Invalid);
    assertThat(records).extracting(TelemetryEvent::name).doesNotContain("eth.cl.object_received");
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.TELEMETRY_EVENTS,
                "observation_losses_total",
                "eth.cl.object_received",
                "not_decoded"))
        .isEqualTo(1);
  }

  @Test
  void shouldRecordAttestationPublicationOnItsSubnetAndItsReceipt() {
    final AttestationSubnetSubscriptions subscriptions = attestationSubscriptions();
    doReturn(SafeFuture.COMPLETE).when(gossipNetwork).gossip(anyString(), any());
    final SingleAttestation attestation = attestation();

    safeJoin(subscriptions.gossip(attestation));

    final TelemetryEvent published = records.getLast();
    assertThat(published.name()).isEqualTo("eth.cl.object_publication");
    assertThat(published.family()).contains("cl-attestation");
    final int subnet =
        spec.computeSubnetForAttestation(
            safeJoin(recentChainData.getBestState().orElseThrow()), attestation);
    assertThat(body(published))
        .containsEntry("object_kind", "single_attestation")
        .containsEntry("attestation_subnet", (long) subnet);
    assertThat(data(published, "result")).containsEntry("outcome", "accepted");

    subscriptions.subscribeToSubnetId(subnet);
    final Eth2TopicHandler<?> handler = subscriptions.getSubscribedTopicHandler(subnet);
    final SafeFuture<ValidationResult> handled =
        handler.handleMessage(
            prepare(
                handler.getTopic(),
                attestation,
                spec.getGenesisSchemaDefinitions()
                    .toVersionElectra()
                    .orElseThrow()
                    .getSingleAttestationSchema()));
    asyncRunner.executeQueuedActions();

    assertThat(safeJoin(handled)).isEqualTo(ValidationResult.Valid);
    final TelemetryEvent received = records.getLast();
    assertThat(received.name()).isEqualTo("eth.cl.object_received");
    assertThat(body(received)).containsEntry("attestation_subnet", (long) subnet);
  }

  @Test
  void shouldRecordEffectiveSubnetSubscriptionChanges() {
    final AttestationSubnetSubscriptions subscriptions = attestationSubscriptions();
    subscriptions.subscribeToSubnetId(3);
    subscriptions.subscribeToSubnetId(3);
    subscriptions.subscribeToSubnetId(9);
    subscriptions.unsubscribeFromSubnetId(3);
    subscriptions.unsubscribeFromSubnetId(3);
    subscriptions.unsubscribe();
    // requested while unsubscribed from everything, so not effective until resubscribing
    subscriptions.subscribeToSubnetId(5);
    subscriptions.subscribe();

    assertThat(records)
        .filteredOn(
            record ->
                record.name().equals("eth.cl.attestation_subscription")
                    && record.data().get("fork_digest").equals(subscriptionsDigest.toHexString()))
        .extracting(
            record -> record.data().get("subscription_seq"),
            record -> record.data().get("operation"),
            record -> record.data().get("subnets"))
        .containsExactly(
            tuple(0L, "snapshot", List.of()),
            tuple(1L, "subscribe", List.of(3L)),
            tuple(2L, "subscribe", List.of(9L)),
            tuple(3L, "unsubscribe", List.of(3L)),
            // leaving and joining everything reports each subnet, as a snapshot can't differ from
            // the history it continues
            tuple(4L, "unsubscribe", List.of(9L)),
            tuple(5L, "subscribe", List.of(5L)),
            tuple(6L, "subscribe", List.of(9L)));
  }

  private PayloadAttestationMessageGossipManager ptcGossipManager() {
    start();
    @SuppressWarnings("unchecked")
    final OperationProcessor<PayloadAttestationMessage> processor = mock(OperationProcessor.class);
    when(processor.process(any(), any()))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    final PayloadAttestationMessageGossipManager manager =
        new PayloadAttestationMessageGossipManager(
            spec,
            recentChainData,
            asyncRunner,
            gossipNetwork,
            gossipEncoding,
            forkInfo,
            forkDigest,
            processor,
            spec.getNetworkingConfig(),
            DebugDataDumper.NOOP);
    manager.subscribe();
    return manager;
  }

  private AttestationSubnetSubscriptions attestationSubscriptions() {
    storageSystem.chainUpdater().initializeGenesis();
    @SuppressWarnings("unchecked")
    final OperationProcessor<ValidatableAttestation> processor = mock(OperationProcessor.class);
    when(processor.process(any(), any()))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    when(gossipNetwork.subscribe(anyString(), any())).thenReturn(topicChannel);
    final AttestationSubnetSubscriptions subscriptions =
        new AttestationSubnetSubscriptions(
            spec,
            asyncRunner,
            gossipNetwork,
            gossipEncoding,
            recentChainData,
            processor,
            recentChainData.getCurrentForkInfo().orElseThrow(),
            subscriptionsDigest,
            DebugDataDumper.NOOP);
    subscriptions.subscribe();
    startMeasuringOnly();
    return subscriptions;
  }

  private void startMeasuringOnly() {
    forkInfo = recentChainData.getCurrentForkInfo().orElseThrow();
    forkDigest = recentChainData.getCurrentForkDigest().orElseThrow();
    ClVoteMeasurement.configure(
        Map.of(
            VoteKind.PAYLOAD_ATTESTATION, Sampling.of(8, Optional.empty()),
            VoteKind.SINGLE_ATTESTATION, Sampling.of(8, Optional.empty())));
    ClVoteMeasurement.start(
        new ClMeasurement.Context(Bytes32.ZERO, UInt64.ZERO, Duration.ofSeconds(6), "test"),
        events,
        new ClMeasurementMetrics(metricsSystem));
  }

  private PayloadAttestationMessage ptcVote() {
    return dataStructureUtil.randomPayloadAttestationMessage(
        dataStructureUtil.randomPayloadAttestationData(UInt64.ONE));
  }

  private SingleAttestation attestation() {
    return spec.getGenesisSchemaDefinitions()
        .toVersionElectra()
        .orElseThrow()
        .getSingleAttestationSchema()
        .create(
            UInt64.ZERO,
            UInt64.valueOf(3),
            dataStructureUtil.randomAttestationData(UInt64.ONE),
            dataStructureUtil.randomSignature());
  }

  private <T extends SszData> PreparedGossipMessage prepare(
      final String topic, final T message, final SszSchema<T> schema) {
    return gossipEncoding
        .createPreparedGossipMessageFactory(__ -> Optional.of(SpecMilestone.GLOAS))
        .create(
            topic,
            gossipEncoding.encode(message),
            schema,
            spec.getNetworkingConfig(),
            Optional.empty());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> body(final TelemetryEvent record) {
    return (Map<String, Object>) record.data();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent record, final String key) {
    return (Map<String, Object>) record.data().get(key);
  }
}
