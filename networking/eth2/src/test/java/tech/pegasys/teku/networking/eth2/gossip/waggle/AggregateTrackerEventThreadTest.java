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
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.MetricTrackingExecutorFactory;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.AsyncRunnerEventThread;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.Node;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/** A tracker on the event thread production gives it, with its executor and that one's queue. */
class AggregateTrackerEventThreadTest {
  private static final String EVENT_THREAD_NAME = "pq_aggregate_waggle_test";
  private static final int PROOF_SIZE = 6_400;
  // 2 kB per chunk, so that the frames of the flood are more than a tracker lets wait
  private static final int FLOOD_PROOF_SIZE = 128_000;
  // More than the queue of the event thread holds tasks
  private static final int FLOOD_FRAMES = AsyncRunnerFactory.DEFAULT_MAX_QUEUE_SIZE + 500;

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final AsyncRunnerFactory asyncRunnerFactory =
      AsyncRunnerFactory.createDefault(new MetricTrackingExecutorFactory(metricsSystem));
  private final AsyncRunnerEventThread eventThread =
      new AsyncRunnerEventThread(EVENT_THREAD_NAME, asyncRunnerFactory);
  private final TrackerTestNetwork network = new TrackerTestNetwork();

  @AfterEach
  void tearDown() {
    asyncRunnerFactory.shutdown();
  }

  @Test
  void aFloodOfFramesIsNotReportedToTheThreadThatDeliversThem() throws Exception {
    final Node node = network.addNode(0, 1, eventThread, () -> {});
    final NodeId peer = network.addPuppet(1);
    network.connect(node.id, peer);
    final TestAggregate aggregate = network.util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
    final TestAggregate stale =
        network.util.aggregate(
            UInt64.valueOf(SLOT.longValue() - 3), AGGREGATOR, FLOOD_PROOF_SIZE, 2);
    final Bytes floodPiece = network.util.piece(stale, 0, false);

    // The event thread is kept busy by the check of a header
    final CountDownLatch checking = new CountDownLatch(1);
    final CountDownLatch checked = new CountDownLatch(1);
    node.chain.setHeaderCheck(
        __ -> {
          checking.countDown();
          try {
            assertThat(checked.await(30, TimeUnit.SECONDS)).isTrue();
          } catch (final InterruptedException e) {
            throw new IllegalStateException(e);
          }
          return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
        });
    network.send(
        peer,
        node.id,
        aggregate.id(),
        Optional.empty(),
        Optional.of(network.util.piece(aggregate, 0, true)));
    assertThat(checking.await(30, TimeUnit.SECONDS)).isTrue();

    final List<Throwable> reported = new CopyOnWriteArrayList<>();
    final Thread deliverer = Thread.currentThread();
    final Thread.UncaughtExceptionHandler handler = deliverer.getUncaughtExceptionHandler();
    deliverer.setUncaughtExceptionHandler((thread, error) -> reported.add(error));
    try {
      for (int i = 0; i < FLOOD_FRAMES; i++) {
        network.queue(peer, node.id, stale.id(), Optional.empty(), Optional.of(floodPiece));
      }
      while (network.hub.deliverNext(peer, node.id).isPresent()) {
        // Until every frame of the flood is delivered
      }
    } finally {
      deliverer.setUncaughtExceptionHandler(handler);
    }
    checked.countDown();
    // Until the event thread has handled what waited for it
    assertThat(eventThread.execute(() -> null)).succeedsWithin(Duration.ofSeconds(30));

    // The thread that delivers the frames is told nothing: the frames that do not fit are counted
    assertThat(reported).isEmpty();
    final long frameBytes =
        AggregateTracker.QUEUED_FRAME_OVERHEAD_BYTES
            + stale.id().sszSerialize().size()
            + floodPiece.size();
    assertThat(node.listener.framesShed)
        .isEqualTo(FLOOD_FRAMES - (int) (AggregateTracker.MAX_QUEUED_FRAME_BYTES / frameBytes));
    // The event thread was only asked to drain what waits, which it never refuses
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.EXECUTOR, "rejected_execution_total", EVENT_THREAD_NAME))
        .isZero();
    // The result of the check came while the frames waited
    assertThat(node.tracker.holdsHeader(aggregate.id())).isTrue();
  }
}
