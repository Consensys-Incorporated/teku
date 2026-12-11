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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.allChunks;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.PqAggregateWaggleManager;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.Decoded;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.storage.client.RecentChainData;

/** The manager's subscriptions, with a tracker on a {@link FakeWaggleHub}. */
class PqAggregateWaggleManagerSubscriptionTest {
  private static final UInt64 SLOT = UInt64.valueOf(10);
  private static final UInt64 AGGREGATOR = UInt64.valueOf(5);

  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final ProofBroadcastTestUtil util = new ProofBroadcastTestUtil(spec);
  private final StubTimeProvider time =
      StubTimeProvider.withTimeInMillis(SLOT.longValue() * 12_000 + 1_000);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(time);
  private final StubAsyncRunnerFactory asyncRunnerFactory = new StubAsyncRunnerFactory();
  private final FakeWaggleHub hub = new FakeWaggleHub();
  private final FakeAggregateTrackerChain chain = new FakeAggregateTrackerChain();
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final NodeId us = new MockNodeId(0);
  private final TestAggregate aggregate = util.aggregate(SLOT, AGGREGATOR, 10_000, 1);

  private final PqAggregateWaggleManager manager =
      new PqAggregateWaggleManager(
          spec,
          recentChainData,
          FakeAggregateTrackerChain.FORK_DIGEST,
          hub.endpoint(us),
          chain,
          (peer, penalty) -> {
            throw new AssertionError("Penalised " + peer + " for " + penalty);
          },
          new TrackerTestNetwork.RecordingListener(),
          asyncRunner,
          new WaggleAggregateDependencies(
              OperationProcessor.noop(), __ -> false, asyncRunnerFactory, time));

  private final String topic =
      GossipTopics.getTopic(
          FakeAggregateTrackerChain.FORK_DIGEST,
          GossipTopicName.BEACON_AGGREGATE_AND_PROOF,
          GossipEncoding.SSZ_SNAPPY);

  @BeforeEach
  void setUp() {
    when(recentChainData.getGenesisTime()).thenReturn(UInt64.ZERO);
  }

  @Test
  void whatTheTrackerHoldsSurvivesAnUnsubscription() {
    manager.subscribe();
    final NodeId peer1 = addPeer(1);
    IntStream.range(0, TOTAL_PROOF_CHUNKS)
        .forEach(
            i ->
                hub.endpoint(peer1)
                    .send(
                        topic,
                        us,
                        aggregate.id().sszSerialize(),
                        Optional.empty(),
                        Optional.of(util.piece(aggregate, i, i == 0)))
                    .finishStackTrace());
    pump();
    assertThat(chain.getImported()).hasSize(1);

    // Past the push phase, so that a new peer is only told what we hold
    time.advanceTimeByMillis(1_000);
    manager.unsubscribe();
    pump();
    manager.subscribe();
    pump();
    final NodeId peer2 = addPeer(2);

    // A peer that comes after is told we hold the aggregate, and nothing is imported again
    assertThat(framesTo(peer2)).extracting(Decoded::have).containsExactly(Optional.of(allChunks()));
    assertThat(chain.getImported()).hasSize(1);
  }

  private NodeId addPeer(final int id) {
    final NodeId peer = new MockNodeId(id);
    hub.endpoint(peer)
        .subscribe(topic, (from, objectId, metadata, pieces) -> {})
        .finishStackTrace();
    hub.connect(us, peer);
    pump();
    return peer;
  }

  private List<Decoded> framesTo(final NodeId peer) {
    return hub.getSent().stream()
        .filter(frame -> frame.to().equals(peer))
        .map(util::decode)
        .toList();
  }

  private void pump() {
    for (int i = 0; i < 100; i++) {
      while (hub.deliverNext()) {
        // Deliver everything queued
      }
      asyncRunnerFactory.getStubAsyncRunners().forEach(StubAsyncRunner::executeQueuedActions);
      asyncRunner.executeDueActions();
    }
  }
}
