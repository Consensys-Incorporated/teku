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

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;

class PqAggregateWaggleMetricsTest {
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final PqAggregateWaggleMetrics metrics = new PqAggregateWaggleMetrics(metricsSystem);
  private final AggregateId id =
      new ProofBroadcastTestUtil(TestSpecFactory.createMinimalPq())
          .aggregate(UInt64.ONE, UInt64.valueOf(3), 640, 1)
          .id();

  @Test
  void aggregateEventsAreCountedByLighthousesNames() {
    metrics.onPublished(id);
    metrics.onFirstPiece(id, new MockNodeId(1));
    metrics.onReceived(id, new MockNodeId(1));
    metrics.onVerified(id, "valid");
    metrics.onVerified(id, "invalid");

    assertThat(events("published")).isEqualTo(1);
    assertThat(events("first_piece")).isEqualTo(1);
    assertThat(events("received")).isEqualTo(1);
    assertThat(events("verified")).isEqualTo(2);
  }

  @Test
  void chunksAreCountedByDirection() {
    metrics.onChunkSent();
    metrics.onChunkSent();
    metrics.onChunkReceived();

    assertThat(chunks("sent")).isEqualTo(2);
    assertThat(chunks("received")).isEqualTo(1);
  }

  @Test
  void shedFramesAreCounted() {
    metrics.onFrameShed();
    metrics.onFrameShed();

    assertThat(
            metricsSystem.getCounterValue(
                TekuMetricCategory.NETWORK, "pq_aggregate_waggle_frames_shed_total"))
        .isEqualTo(2);
  }

  private long events(final String event) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.NETWORK, "pq_aggregate_waggle_events_total", event);
  }

  private long chunks(final String direction) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.NETWORK, "pq_aggregate_waggle_chunks_total", direction);
  }
}
