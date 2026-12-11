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

import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;

/**
 * Counts and logs what the aggregate trackers report, labelled like Lighthouse's {@code PQ
 * aggregate event} log lines ({@code published}, {@code first_piece}, {@code received}, {@code
 * verified}) so that a devnet run can put the two side by side.
 */
public class PqAggregateWaggleMetrics implements AggregateTrackerListener {
  private static final Logger LOG = LogManager.getLogger();

  private final LabelledMetric<Counter> events;
  private final Counter chunksSent;
  private final Counter chunksReceived;
  private final Counter framesShed;

  public PqAggregateWaggleMetrics(final MetricsSystem metricsSystem) {
    this.events =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_events_total",
            "PQ aggregate events on Waggle, as Lighthouse logs them",
            "event");
    final LabelledMetric<Counter> chunks =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_chunks_total",
            "Proof chunks of PQ aggregates sent and received over Waggle",
            "direction");
    this.chunksSent = chunks.labels("sent");
    this.chunksReceived = chunks.labels("received");
    this.framesShed =
        metricsSystem.createCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_frames_shed_total",
            "Waggle frames of peers about PQ aggregates dropped unhandled, as the tracker was"
                + " behind");
  }

  @Override
  public void onPublished(final AggregateId id) {
    event("published", id, Optional.empty(), Optional.empty());
  }

  @Override
  public void onFirstPiece(final AggregateId id, final NodeId peer) {
    event("first_piece", id, Optional.of(peer), Optional.empty());
  }

  @Override
  public void onReceived(final AggregateId id, final NodeId peer) {
    event("received", id, Optional.of(peer), Optional.empty());
  }

  @Override
  public void onVerified(final AggregateId id, final String outcome) {
    event("verified", id, Optional.empty(), Optional.of(outcome));
  }

  @Override
  public void onChunkSent() {
    chunksSent.inc();
  }

  @Override
  public void onChunkReceived() {
    chunksReceived.inc();
  }

  @Override
  public void onFrameShed() {
    framesShed.inc();
  }

  private void event(
      final String event,
      final AggregateId id,
      final Optional<NodeId> peer,
      final Optional<String> outcome) {
    events.labels(event).inc();
    LOG.debug(
        "PQ aggregate event: event={}, slot={}, aggregator_index={}, peer={}, outcome={}",
        event,
        id.getSlot(),
        id.getAggregatorIndex(),
        peer.map(NodeId::toString).orElse("-"),
        outcome.orElse("-"));
  }
}
