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

package tech.pegasys.teku.networking.eth2.gossip.forks.versions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.p2p.discovery.DiscoveryNetwork;
import tech.pegasys.teku.networking.p2p.gossip.TopicChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientFinalityUpdate;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientOptimisticUpdate;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.SignedContributionAndProof;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.ValidatableSyncCommitteeMessage;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.logic.versions.fulu.helpers.BlobParameters;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.log.gossip.DasGossipLogger;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.storage.client.MemoryOnlyRecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData;

class GossipForkSubscriptionsPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final Fork fork = spec.getForkSchedule().getFork(UInt64.ZERO);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final GossipEncoding gossipEncoding = GossipEncoding.SSZ_SNAPPY;
  private final Bytes4 forkDigest = dataStructureUtil.randomBytes4();

  @SuppressWarnings("rawtypes")
  private final DiscoveryNetwork discoveryNetwork = mock(DiscoveryNetwork.class);

  private final GossipForkSubscriptionsPq subscriptions = createSubscriptions();

  @BeforeEach
  void setUp() {
    when(discoveryNetwork.subscribe(anyString(), any())).thenReturn(mock(TopicChannel.class));
  }

  @Test
  void shouldSubscribeToThePqTopicsOnly() {
    start();

    assertThat(subscribedTopics())
        .containsExactlyInAnyOrder(
            topic("beacon_block"),
            topic("proposer_slashing"),
            topic("attester_slashing"),
            topic("execution_payload"),
            topic("payload_attestation_message"),
            topic("execution_payload_bid"),
            topic("proposer_preferences"));
  }

  @Test
  void shouldSubscribeToTheAttestationSubnet() {
    start();
    subscriptions.subscribeToAttestationSubnetId(0);

    assertThat(subscribedTopics()).contains(topic("beacon_attestation_0"));
  }

  @Test
  void shouldIgnoreSubnetsIzarDoesNotHave() {
    start();
    subscriptions.subscribeToAttestationSubnetId(29);
    subscriptions.unsubscribeFromAttestationSubnetId(29);

    assertThat(subscribedTopics()).doesNotContain(topic("beacon_attestation_29")).hasSize(7);
  }

  @Test
  void shouldNotPublishToRemovedTopics() {
    start();
    final ValidatableAttestation aggregate = mock(ValidatableAttestation.class);
    when(aggregate.isAggregate()).thenReturn(true);
    when(aggregate.markGossiped()).thenReturn(true);

    subscriptions.publishAttestation(aggregate);
    subscriptions.publishVoluntaryExit(mock(SignedVoluntaryExit.class));
    subscriptions.publishSyncCommitteeMessage(mock(ValidatableSyncCommitteeMessage.class));
    subscriptions.publishSyncCommitteeContribution(mock(SignedContributionAndProof.class));
    subscriptions.subscribeToSyncCommitteeSubnet(0);
    subscriptions.unsubscribeFromSyncCommitteeSubnet(0);
    subscriptions.publishSignedBlsToExecutionChangeMessage(mock(SignedBlsToExecutionChange.class));
    subscriptions.publishLightClientFinalityUpdate(mock(LightClientFinalityUpdate.class));
    subscriptions.publishLightClientOptimisticUpdate(mock(LightClientOptimisticUpdate.class));

    verify(discoveryNetwork, never()).gossip(anyString(), any());
    assertThat(subscribedTopics()).hasSize(7);
  }

  @Test
  void bpoSubscriptionsShouldActivateAtTheBpoEpoch() {
    final BlobParameters bpo = new BlobParameters(UInt64.valueOf(5), 12);
    final RecentChainData recentChainData = MemoryOnlyRecentChainData.create(spec);
    final GossipForkSubscriptionsPqBpo bpoSubscriptions =
        new GossipForkSubscriptionsPqBpo(
            fork,
            spec,
            storeTimeProvider(recentChainData),
            new StubAsyncRunner(),
            new StubMetricsSystem(),
            discoveryNetwork,
            recentChainData,
            gossipEncoding,
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            OperationProcessor.noop(),
            DebugDataDumper.NOOP,
            DasGossipLogger.NOOP,
            bpo,
            false,
            () -> false);

    assertThat(bpoSubscriptions.getActivationEpoch()).isEqualTo(UInt64.valueOf(5));
  }

  private void start() {
    subscriptions.addGossipManagers(
        new ForkInfo(fork, dataStructureUtil.randomBytes32()), forkDigest);
    subscriptions.startGossip(dataStructureUtil.randomBytes32(), false);
  }

  @SuppressWarnings("unchecked")
  private List<String> subscribedTopics() {
    final ArgumentCaptor<String> topics = ArgumentCaptor.forClass(String.class);
    verify(discoveryNetwork, atLeast(0)).subscribe(topics.capture(), any());
    return topics.getAllValues();
  }

  private String topic(final String name) {
    return GossipTopics.getTopic(forkDigest, name, gossipEncoding);
  }

  @SuppressWarnings("unchecked")
  private GossipForkSubscriptionsPq createSubscriptions() {
    final RecentChainData recentChainData = MemoryOnlyRecentChainData.create(spec);
    return new GossipForkSubscriptionsPq(
        fork,
        spec,
        storeTimeProvider(recentChainData),
        new StubAsyncRunner(),
        new StubMetricsSystem(),
        discoveryNetwork,
        recentChainData,
        gossipEncoding,
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        DebugDataDumper.NOOP,
        DasGossipLogger.NOOP,
        OperationProcessor.noop(),
        false,
        () -> false);
  }
}
