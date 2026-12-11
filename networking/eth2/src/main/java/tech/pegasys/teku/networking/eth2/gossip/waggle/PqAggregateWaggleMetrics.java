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

import java.util.List;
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
 *
 * <p>Also the counterparts of Lighthouse's {@code aggregate_dissemination_*} counters, which count
 * differently in places:
 *
 * <ul>
 *   <li>Its {@code chunks_requested_total} is the sum over {@code attempt} of {@code
 *       pq_aggregate_waggle_chunk_requests_total} minus {@code
 *       pq_aggregate_waggle_chunk_requests_refused_total}: it does not count the chunks of a
 *       request it could not queue.
 *   <li>Its {@code chunk_requests_retried_total} is close to {@code attempt="retry"}, a chunk
 *       requested again after its request timed out. Lighthouse also counts a chunk requested again
 *       after its peer left the topic or answered without the header, as it keeps that request
 *       until it times out; we forget it and count the new request as {@code first}. A retry whose
 *       frame is then refused stays counted as a retry.
 *   <li>Its {@code aggregates_superseded_total} is {@code event="superseded"}, an aggregate found
 *       covered once another aggregate of its slot was accepted or published. {@code
 *       event="superseded_at_header"} counts those found covered as their header came to be held,
 *       which Lighthouse does not count; the sum is every aggregate whose chunks we stopped
 *       requesting.
 *   <li>Its {@code aggregates_incomplete_total} is {@code event="incomplete"}.
 * </ul>
 */
public class PqAggregateWaggleMetrics implements AggregateTrackerListener {
  private static final Logger LOG = LogManager.getLogger();

  private final LabelledMetric<Counter> events;
  private final Counter chunksSent;
  private final Counter chunksReceived;
  private final Counter framesShed;
  private final Counter firstChunkRequests;
  private final Counter retriedChunkRequests;
  private final Counter refusedChunkRequests;

  public PqAggregateWaggleMetrics(final MetricsSystem metricsSystem) {
    this.events =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_events_total",
            "PQ aggregate events on Waggle: published, first_piece, received and verified as"
                + " Lighthouse logs them; superseded and incomplete as Lighthouse counts them;"
                + " superseded_at_header, which Lighthouse does not count",
            "event");
    // Created at zero, so that rates over them have data before the first one
    List.of("superseded", "superseded_at_header", "incomplete").forEach(events::labels);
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
    final LabelledMetric<Counter> chunkRequests =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_chunk_requests_total",
            "Proof chunks of PQ aggregates in request frames handed to the network over Waggle, by"
                + " attempt: retry if the previous request of the chunk timed out, first otherwise,"
                + " also after the request was forgotten as its peer left or answered without the"
                + " header, which Lighthouse counts as a retry. Lighthouse's chunks requested are"
                + " the sum minus pq_aggregate_waggle_chunk_requests_refused_total",
            "attempt");
    this.firstChunkRequests = chunkRequests.labels("first");
    this.retriedChunkRequests = chunkRequests.labels("retry");
    this.refusedChunkRequests =
        metricsSystem.createCounter(
            TekuMetricCategory.NETWORK,
            "pq_aggregate_waggle_chunk_requests_refused_total",
            "Proof chunks of PQ aggregates in request frames the network refused over Waggle,"
                + " counted in pq_aggregate_waggle_chunk_requests_total before, retries included");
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
  public void onSuperseded(final AggregateId id) {
    event("superseded", id, Optional.empty(), Optional.empty());
  }

  @Override
  public void onSupersededAtHeader(final AggregateId id) {
    event("superseded_at_header", id, Optional.empty(), Optional.empty());
  }

  @Override
  public void onIncomplete(final AggregateId id) {
    event("incomplete", id, Optional.empty(), Optional.empty());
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

  @Override
  public void onChunkRequested(final boolean retry) {
    (retry ? retriedChunkRequests : firstChunkRequests).inc();
  }

  @Override
  public void onChunkRequestsRefused(final int chunks) {
    refusedChunkRequests.inc(chunks);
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
