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
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.network.P2PNetwork;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.peer.Peer;
import tech.pegasys.teku.networking.p2p.reputation.ReputationAdjustment;

class ReputationAggregatePenalizerTest {
  private final NodeId nodeId = new MockNodeId(1);
  private final Peer peer = mock(Peer.class);

  @SuppressWarnings("unchecked")
  private final P2PNetwork<Peer> network = mock(P2PNetwork.class);

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final ReputationAggregatePenalizer penalizer =
      new ReputationAggregatePenalizer(network, metricsSystem);

  /** Lighthouse's low tolerance errors weigh more than its mid tolerance ones. */
  @ParameterizedTest
  @CsvSource({
    "MALFORMED_MESSAGE, LARGE_PENALTY",
    "INELIGIBLE_AGGREGATOR, LARGE_PENALTY",
    "CHUNK_INDEX_OUT_OF_BOUNDS, LARGE_PENALTY",
    "HEADER_MISMATCH, LARGE_PENALTY",
    "INVALID_CHUNK, LARGE_PENALTY",
    "INVALID_HEADER, LARGE_PENALTY",
    "DUPLICATE_CHUNK, SMALL_PENALTY",
    "LOST_CHUNK, SMALL_PENALTY",
    "REQUEST_FOR_HELD_CHUNK, SMALL_PENALTY"
  })
  void aPenaltyAdjustsThePeersReputationAsLighthouseWeighsIt(
      final AggregatePenalty penalty, final ReputationAdjustment adjustment) {
    when(network.getPeer(nodeId)).thenReturn(Optional.of(peer));

    penalizer.penalize(nodeId, penalty);

    verify(peer).adjustReputation(adjustment);
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.NETWORK,
                "pq_aggregate_waggle_penalties_total",
                penalty.getLighthouseName()))
        .isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(AggregatePenalty.class)
  void aPeerThatIsGoneIsOnlyCounted(final AggregatePenalty penalty) {
    when(network.getPeer(nodeId)).thenReturn(Optional.empty());

    assertThatNoException().isThrownBy(() -> penalizer.penalize(nodeId, penalty));
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.NETWORK,
                "pq_aggregate_waggle_penalties_total",
                penalty.getLighthouseName()))
        .isEqualTo(1);
  }
}
