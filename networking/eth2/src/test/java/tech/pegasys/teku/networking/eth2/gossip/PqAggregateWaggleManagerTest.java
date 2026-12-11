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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.prometheus.PrometheusMetricsSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.DefaultAsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.MetricTrackingExecutorFactory;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTrackerChain;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTrackerListener;
import tech.pegasys.teku.networking.eth2.gossip.waggle.WaggleAggregateDependencies;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurementMetrics;
import tech.pegasys.teku.storage.client.RecentChainData;

class PqAggregateWaggleManagerTest {
  private static final UInt64 SLOT = UInt64.valueOf(3);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Bytes4 forkDigest = Bytes4.fromHexString("0x01020304");
  private final String topic =
      GossipTopics.getTopic(
          forkDigest, GossipTopicName.BEACON_AGGREGATE_AND_PROOF, GossipEncoding.SSZ_SNAPPY);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final WaggleNetwork waggleNetwork = mock(WaggleNetwork.class);
  private final AggregateTrackerListener listener = mock(AggregateTrackerListener.class);
  private final StubTimeProvider timeProvider =
      StubTimeProvider.withTimeInMillis(
          spec.computeTimeMillisAtSlot(SLOT, UInt64.ZERO).plus(1_000));
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(timeProvider);
  private final StubAsyncRunnerFactory asyncRunnerFactory = new StubAsyncRunnerFactory();
  private final PrometheusMetricsSystem metricsSystem =
      new PrometheusMetricsSystem(Set.of(TekuMetricCategory.EXECUTOR), true);

  private final PqAggregateWaggleManager manager = manager(forkDigest, asyncRunnerFactory);

  @BeforeEach
  void setUp() {
    when(recentChainData.getGenesisTime()).thenReturn(UInt64.ZERO);
    when(waggleNetwork.subscribe(any(), any())).thenReturn(SafeFuture.COMPLETE);
    when(waggleNetwork.unsubscribe(any())).thenReturn(SafeFuture.COMPLETE);
    when(waggleNetwork.getSubscribers(any())).thenReturn(SafeFuture.completedFuture(Set.of()));
  }

  @AfterEach
  void tearDown() {
    // The metrics are registered in a registry all metrics systems share
    metricsSystem.shutdown();
    PqMeasurement.stop();
  }

  @Test
  void aSubscriptionThatFailedToStartTheTrackerIsMadeAgainOnTheNextCall() {
    when(recentChainData.getGenesisTime())
        .thenThrow(new IllegalStateException("No genesis yet"))
        .thenReturn(UInt64.ZERO);

    assertThatThrownBy(manager::subscribe).isInstanceOf(IllegalStateException.class);
    assertNotSubscribed();
    manager.subscribe();
    runEventThreads();

    verify(waggleNetwork).subscribe(eq(topic), any());
  }

  @Test
  void aSubscriptionTheNetworkRefusedIsMadeAgainOnTheNextCall() {
    when(waggleNetwork.subscribe(any(), any()))
        .thenReturn(SafeFuture.failedFuture(new IllegalStateException("Refused")))
        .thenReturn(SafeFuture.COMPLETE);
    manager.subscribe();
    runEventThreads();

    assertNotSubscribed();
    manager.subscribe();
    runEventThreads();

    verify(waggleNetwork, times(2)).subscribe(eq(topic), any());
  }

  /** Nothing to unsubscribe from, and a local aggregate is reported as not published. */
  private void assertNotSubscribed() {
    final List<TelemetryEvent> records = startMeasurement();
    manager.unsubscribe();
    manager.onNewAggregate(
        ValidatableAttestation.pqAggregateFromValidator(spec, signedAggregate()));
    runEventThreads();

    verify(waggleNetwork, never()).unsubscribe(any());
    verify(listener, never()).onPublished(any());
    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("pq.aggregate_publication");
    assertThat(records.getFirst().errorType()).contains("no_topic");
    PqMeasurement.stop();
  }

  @Test
  void subscribingStartsATrackerOnTheWaggleTopic() {
    manager.subscribe();
    runEventThreads();

    verify(waggleNetwork).subscribe(eq(topic), any());
    verify(waggleNetwork).addSubscriptionListener(any());
  }

  @Test
  void unsubscribingStopsTheTracker() {
    manager.subscribe();
    runEventThreads();

    manager.unsubscribe();

    verify(waggleNetwork).unsubscribe(topic);
    verify(waggleNetwork).removeSubscriptionListener(any());
  }

  @Test
  void aSecondSubscriptionWorksWithTheMetricsOfARunningNode() {
    final DefaultAsyncRunnerFactory realAsyncRunnerFactory = realAsyncRunnerFactory();
    try {
      final PqAggregateWaggleManager realManager = manager(forkDigest, realAsyncRunnerFactory);

      realManager.subscribe();
      realManager.unsubscribe();
      realManager.subscribe();

      verify(waggleNetwork, times(2)).subscribe(eq(topic), any());
    } finally {
      realAsyncRunnerFactory.shutdown();
    }
  }

  @Test
  void theManagersOfTwoForkDigestsCanBeSubscribedAtOnce() {
    final DefaultAsyncRunnerFactory realAsyncRunnerFactory = realAsyncRunnerFactory();
    final Bytes4 otherForkDigest = Bytes4.fromHexString("0x05060708");
    try {
      manager(forkDigest, realAsyncRunnerFactory).subscribe();
      manager(otherForkDigest, realAsyncRunnerFactory).subscribe();

      verify(waggleNetwork).subscribe(eq(topic), any());
      verify(waggleNetwork)
          .subscribe(
              eq(
                  GossipTopics.getTopic(
                      otherForkDigest,
                      GossipTopicName.BEACON_AGGREGATE_AND_PROOF,
                      GossipEncoding.SSZ_SNAPPY)),
              any());
    } finally {
      realAsyncRunnerFactory.shutdown();
    }
  }

  @Test
  void aLocalAggregateIsPublishedOnceWithTheHeaderItsAggregatorSigned() {
    final SignedAggregateAndProofPq signedAggregate = signedAggregate();
    final ValidatableAttestation attestation =
        ValidatableAttestation.pqAggregateFromValidator(spec, signedAggregate);
    manager.subscribe();
    runEventThreads();

    manager.onNewAggregate(attestation);
    manager.onNewAggregate(attestation);
    runEventThreads();

    final AggregateId id =
        AggregateId.AggregateIdSchema.INSTANCE.of(
            PqAggregateWaggleManager.toSignedHeader(spec, signedAggregate).getMessage());
    verify(listener, times(1)).onPublished(id);
  }

  @Test
  void anAggregateIsNotPublishedWhileUnsubscribed() {
    manager.onNewAggregate(
        ValidatableAttestation.pqAggregateFromValidator(spec, signedAggregate()));
    runEventThreads();

    verify(listener, never()).onPublished(any());
    verify(waggleNetwork, never()).send(any(), any(), any(), any(), any());
  }

  @Test
  void anAggregateNotPublishedWhileUnsubscribedIsReportedAsFailedLocallyForWantOfTheTopic() {
    final List<TelemetryEvent> records = startMeasurement();

    manager.onNewAggregate(
        ValidatableAttestation.pqAggregateFromValidator(spec, signedAggregate()));
    runEventThreads();

    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("pq.aggregate_publication");
    assertThat(records.getFirst().errorType()).contains("no_topic");
    @SuppressWarnings("unchecked")
    final Map<String, Object> published = (Map<String, Object>) records.getFirst().data();
    assertThat(published).containsEntry("invoked", Map.of("missing", "not_reached"));
    assertThat(published.get("message")).asInstanceOf(MAP).containsEntry("topic", topic);
    assertThat(published.get("result"))
        .asInstanceOf(MAP)
        .containsEntry("outcome", "failed")
        .containsEntry("stage", "local")
        .containsEntry("reason", "no_topic");
  }

  @Test
  void theHeaderCommitsToTheProofWithTheAggregatesSignature() {
    final SignedAggregateAndProofPq signedAggregate = signedAggregate();

    final SignedAggregateHeader signedHeader =
        PqAggregateWaggleManager.toSignedHeader(spec, signedAggregate);

    final AggregateHeader header = signedHeader.getMessage();
    assertThat(header.getAggregatorIndex())
        .isEqualTo(signedAggregate.getMessage().getAggregatorIndex());
    assertThat(header.getAggregate()).isEqualTo(signedAggregate.getMessage().getAggregate());
    assertThat(header.getProofChunksRoot())
        .isEqualTo(ProofChunks.computeProofChunksRoot(signedAggregate.getMessage().getProof()));
    assertThat(signedHeader.getSignature()).isEqualTo(signedAggregate.getSignature());
  }

  private PqAggregateWaggleManager manager(
      final Bytes4 forkDigest, final AsyncRunnerFactory asyncRunnerFactory) {
    return new PqAggregateWaggleManager(
        spec,
        recentChainData,
        forkDigest,
        waggleNetwork,
        mock(AggregateTrackerChain.class),
        mock(AggregateTracker.PeerPenalizer.class),
        listener,
        asyncRunner,
        new WaggleAggregateDependencies(
            OperationProcessor.noop(), __ -> false, asyncRunnerFactory, timeProvider));
  }

  /** A factory whose runners register their metrics, as on a running node. */
  private DefaultAsyncRunnerFactory realAsyncRunnerFactory() {
    return AsyncRunnerFactory.createDefault(new MetricTrackingExecutorFactory(metricsSystem));
  }

  private List<TelemetryEvent> startMeasurement() {
    final List<TelemetryEvent> records = new ArrayList<>();
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(12),
            "test",
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Optional.of(AggregateTracker.MEASURED_POLICY)),
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return family.equals("pq");
          }

          @Override
          public TimePoint now() {
            final long now = System.nanoTime();
            return new TimePoint("66666666-6666-4666-8666-666666666666", now, now);
          }

          @Override
          public void publishContext(final TelemetryEvent context) {}

          @Override
          public void emit(final TelemetryEvent event) {
            records.add(event);
          }

          @Override
          public void close() {}
        },
        new PqMeasurementMetrics(new StubMetricsSystem()));
    return records;
  }

  private void runEventThreads() {
    for (int i = 0; i < 10; i++) {
      asyncRunnerFactory.getStubAsyncRunners().forEach(StubAsyncRunner::executeQueuedActions);
      asyncRunner.executeDueActions();
    }
  }

  private SignedAggregateAndProofPq signedAggregate() {
    final PqAttestationSchemas schemas =
        SchemaDefinitionsPq.required(spec.atSlot(SLOT).getSchemaDefinitions())
            .getPqAttestationSchemas();
    final AttestationPqSchema attestationSchema = schemas.getAttestationSchema();
    final AttestationPq aggregate =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(4, 0, 2),
            dataStructureUtil.randomAttestationData(SLOT),
            attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
    final byte[] proof = new byte[1_000];
    new Random(1).nextBytes(proof);
    return schemas
        .getSignedAggregateAndProofSchema()
        .create(
            schemas
                .getAggregateAndProofSchema()
                .create(UInt64.valueOf(7), aggregate, Bytes.wrap(proof)),
            Bytes.wrap(new byte[SszXmssSignatureSchema.XMSS_SIGNATURE_SIZE]));
  }
}
