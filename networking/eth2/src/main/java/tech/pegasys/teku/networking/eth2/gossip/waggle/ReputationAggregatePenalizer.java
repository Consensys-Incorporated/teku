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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.networking.p2p.network.P2PNetwork;
import tech.pegasys.teku.networking.p2p.peer.NodeId;

/** Penalises a peer through Teku's reputation, as req/resp does, by {@link AggregatePenalty}. */
public class ReputationAggregatePenalizer implements AggregateTracker.PeerPenalizer {
  private static final Logger LOG = LogManager.getLogger();

  private final P2PNetwork<?> network;
  private final LabelledMetric<Counter> penalties;

  public ReputationAggregatePenalizer(
      final P2PNetwork<?> network, final MetricsSystem metricsSystem) {
    this.network = network;
    this.penalties =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_penalties_total",
            "Peers penalised on the Waggle aggregate topic, by Lighthouse's reason",
            "reason");
  }

  @Override
  public void penalize(final NodeId peer, final AggregatePenalty penalty) {
    LOG.debug("Penalising peer {} for {}", peer, penalty.getLighthouseName());
    penalties.labels(penalty.getLighthouseName()).inc();
    network
        .getPeer(peer)
        .ifPresent(connected -> connected.adjustReputation(penalty.getReputationAdjustment()));
  }
}
