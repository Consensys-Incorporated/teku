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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import io.libp2p.core.pubsub.ValidationResult;
import io.libp2p.pubsub.NoPeersForOutboundMessageException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessage;
import tech.pegasys.teku.networking.p2p.gossip.TopicChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurementMetrics;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

public class BlockGossipManagerTest {

  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();
  private final GossipNetwork gossipNetwork = mock(GossipNetwork.class);
  private final GossipEncoding gossipEncoding = GossipEncoding.SSZ_SNAPPY;
  private final TopicChannel topicChannel = mock(TopicChannel.class);
  private final ForkInfo forkInfo =
      new ForkInfo(spec.fork(UInt64.ZERO), dataStructureUtil.randomBytes32());
  private final Bytes4 forkDigest = dataStructureUtil.randomBytes4();

  @SuppressWarnings("unchecked")
  private final OperationProcessor<SignedBeaconBlock> processor = mock(OperationProcessor.class);

  private final List<TelemetryEvent> records = new ArrayList<>();

  private BlockGossipManager blockGossipManager;

  @BeforeEach
  public void setup() {
    storageSystem.chainUpdater().initializeGenesis();
    doReturn(topicChannel)
        .when(gossipNetwork)
        .subscribe(contains(GossipTopicName.BEACON_BLOCK.toString()), any());
    blockGossipManager =
        new BlockGossipManager(
            storageSystem.recentChainData(),
            spec,
            storeTimeProvider(storageSystem.recentChainData()),
            new StubMetricsSystem(),
            asyncRunner,
            gossipNetwork,
            gossipEncoding,
            forkInfo,
            forkDigest,
            processor,
            DebugDataDumper.NOOP);
    blockGossipManager.subscribe();
  }

  @AfterEach
  public void tearDown() {
    ClMeasurement.stop();
  }

  @Test
  public void publishBlock_recordsPublicationWhenClTelemetryIsOn() {
    startClMeasurement();
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    when(topicChannel.gossip(any())).thenReturn(SafeFuture.COMPLETE);

    safeJoin(blockGossipManager.publishBlock(block));

    assertThat(records).extracting(TelemetryEvent::name).contains("eth.cl.object_publication");
    final Map<String, ?> published = records.getLast().data();
    assertThat(published.get("result"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("outcome", "accepted")
        .containsEntry("stage", "network");
    assertThat(published.get("object_kind")).isEqualTo("beacon_block");
    assertThat(published.get("invoked")).isInstanceOf(Map.class);
  }

  @Test
  public void publishBlock_recordsNoPeersFailure() {
    startClMeasurement();
    when(topicChannel.gossip(any()))
        .thenReturn(SafeFuture.failedFuture(new NoPeersForOutboundMessageException("none")));

    // the failure is logged, not returned
    safeJoin(blockGossipManager.publishBlock(dataStructureUtil.randomSignedBeaconBlock(1)));

    final TelemetryEvent published = records.getLast();
    assertThat(published.data().get("result"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsEntry("outcome", "failed")
        .containsEntry("reason", "no_peers");
    assertThat(published.errorType()).contains("no_peers");
  }

  @Test
  public void handleMessage_recordsReceiptAndProcessingWhenClTelemetryIsOn() {
    startClMeasurement();
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    when(processor.process(any(), any()))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    final PreparedGossipMessage message =
        gossipEncoding
            .createPreparedGossipMessageFactory(__ -> Optional.of(SpecMilestone.PHASE0))
            .create(
                blockGossipManager.getTopicHandler().getTopic(),
                gossipEncoding.encode(block),
                spec.getGenesisSchemaDefinitions().getSignedBeaconBlockSchema(),
                spec.getNetworkingConfig(),
                Optional.empty());

    final SafeFuture<ValidationResult> result =
        blockGossipManager.getTopicHandler().handleMessage(message);
    asyncRunner.executeQueuedActions();

    assertThat(safeJoin(result)).isEqualTo(ValidationResult.Valid);
    assertThat(records)
        .extracting(TelemetryEvent::name)
        .containsExactly("eth.cl.context", "eth.cl.object_received", "eth.cl.object_processed");
    final Map<String, ?> processed = records.getLast().data();
    assertThat(processed.get("outcome")).isEqualTo("accepted");
    // submitted to the in-flight limit, and accepted once the runner started decoding it
    assertThat(processed.get("submitted"))
        .asInstanceOf(InstanceOfAssertFactories.MAP)
        .containsKey("unix_ns");
    assertThat(processed.get("admission"))
        .isEqualTo(Map.of("outcome", "accepted", "at", Map.of("missing", "not_exposed")));
    assertThat(processed.get("message"))
        .isEqualTo(
            Map.of(
                "topic",
                blockGossipManager.getTopicHandler().getTopic(),
                "gossip_id",
                message.getMessageId().toHexString()));
  }

  private void startClMeasurement() {
    ClMeasurement.start(
        new ClMeasurement.Context(Bytes32.ZERO, UInt64.ZERO, Duration.ofSeconds(6), "test"),
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return family.equals("cl");
          }

          @Override
          public TimePoint now() {
            final long nanos = System.nanoTime();
            return new TimePoint("33333333-3333-4333-8333-333333333333", nanos, nanos);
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
        },
        ClMeasurementMetrics.NOOP);
  }

  @Test
  public void onBlockProposed() {
    // Should gossip new blocks received from event bus
    SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    Bytes serialized = gossipEncoding.encode(block);
    safeJoin(blockGossipManager.publishBlock(block));

    verify(topicChannel).gossip(serialized);
  }
}
