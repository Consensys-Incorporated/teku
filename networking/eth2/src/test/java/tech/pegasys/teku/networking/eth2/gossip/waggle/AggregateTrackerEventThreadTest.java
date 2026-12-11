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
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT_MILLIS;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingFutureSupplier;
import tech.pegasys.teku.infrastructure.async.MetricTrackingExecutorFactory;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.AsyncRunnerEventThread;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.networking.p2p.waggle.WaggleSubscriptionListener;
import tech.pegasys.teku.networking.p2p.waggle.WaggleTopicHandler;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * A tracker on the event thread production gives it, with its executor and that one's queue. The
 * test delivers frames on its own thread, as Waggle does on its own, so everything the tracker is
 * given here is safe to use from two threads, and the tracker is only read on its event thread.
 */
class AggregateTrackerEventThreadTest {
  private static final String EVENT_THREAD_NAME = "pq_aggregate_waggle_test";
  private static final Bytes4 FORK_DIGEST = Bytes4.fromHexString("0x01020304");
  private static final int PROOF_SIZE = 6_400;
  // 6 kB per chunk, so that the frames of the flood are more than a tracker lets wait
  private static final int FLOOD_PROOF_SIZE = 384_000;
  // More than the queue of the event thread holds tasks
  private static final int FLOOD_FRAMES = AsyncRunnerFactory.DEFAULT_MAX_QUEUE_SIZE + 500;

  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final ProofBroadcastTestUtil util = new ProofBroadcastTestUtil(spec);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final AsyncRunnerFactory asyncRunnerFactory =
      AsyncRunnerFactory.createDefault(new MetricTrackingExecutorFactory(metricsSystem));
  private final AsyncRunnerEventThread eventThread =
      new AsyncRunnerEventThread(EVENT_THREAD_NAME, asyncRunnerFactory);

  private final AtomicReference<WaggleTopicHandler> handler = new AtomicReference<>();
  private final AtomicInteger framesShed = new AtomicInteger();
  private final AtomicInteger chunkFramesHandled = new AtomicInteger();
  private final AtomicInteger published = new AtomicInteger();
  private final AtomicInteger penalties = new AtomicInteger();
  private final CountDownLatch checking = new CountDownLatch(1);
  private final CountDownLatch checked = new CountDownLatch(1);

  /** No peer ever subscribes, so nothing is sent. */
  private final WaggleNetwork network =
      new WaggleNetwork() {
        @Override
        public SafeFuture<Void> subscribe(final String topic, final WaggleTopicHandler handler) {
          AggregateTrackerEventThreadTest.this.handler.set(handler);
          return SafeFuture.COMPLETE;
        }

        @Override
        public SafeFuture<Void> unsubscribe(final String topic) {
          return SafeFuture.COMPLETE;
        }

        @Override
        public SafeFuture<Void> send(
            final String topic,
            final NodeId peer,
            final Bytes objectId,
            final Optional<Bytes> metadata,
            final Optional<Bytes> pieces) {
          return SafeFuture.COMPLETE;
        }

        @Override
        public SafeFuture<Set<NodeId>> getSubscribers(final String topic) {
          return SafeFuture.completedFuture(Set.of());
        }

        @Override
        public void addSubscriptionListener(final WaggleSubscriptionListener listener) {}

        @Override
        public void removeSubscriptionListener(final WaggleSubscriptionListener listener) {}
      };

  /** The check of a header keeps the event thread busy until the test lets it end. */
  private final AggregateTrackerChain chain =
      new AggregateTrackerChain() {
        @Override
        public boolean isEligibleAggregator(final UInt64 slot, final UInt64 aggregatorIndex) {
          return true;
        }

        @Override
        public SafeFuture<Void> prepareState(final UInt64 epoch) {
          return SafeFuture.COMPLETE;
        }

        @Override
        public Bytes4 getForkDigest(final UInt64 epoch) {
          return FORK_DIGEST;
        }

        @Override
        public boolean isSupersetKnown(final AttestationPq aggregate) {
          return false;
        }

        @Override
        public SafeFuture<InternalValidationResult> validateHeader(
            final SignedAggregateHeader signedHeader) {
          checking.countDown();
          try {
            return checked.await(30, TimeUnit.SECONDS)
                ? SafeFuture.completedFuture(InternalValidationResult.ACCEPT)
                : SafeFuture.failedFuture(new IllegalStateException("The check was not ended"));
          } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return SafeFuture.failedFuture(e);
          }
        }

        @Override
        public SafeFuture<InternalValidationResult> importAggregate(
            final SignedAggregateHeader signedHeader,
            final Bytes proof,
            final PqMeasurement.WaggleTracking tracking) {
          return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
        }
      };

  /** No timer ever goes off. */
  private final AsyncRunner timers =
      new AsyncRunner() {
        @Override
        public <U> SafeFuture<U> runAsync(final ExceptionThrowingFutureSupplier<U> action) {
          return new SafeFuture<>();
        }

        @Override
        public <U> SafeFuture<U> runAfterDelay(
            final ExceptionThrowingFutureSupplier<U> action, final Duration delay) {
          return new SafeFuture<>();
        }

        @Override
        public void shutdown() {}
      };

  private final AggregateTracker tracker =
      new AggregateTracker(
          spec,
          UInt64.ZERO,
          FORK_DIGEST,
          network,
          chain,
          (peer, penalty) -> penalties.incrementAndGet(),
          StubTimeProvider.withTimeInMillis(SLOT.longValue() * SLOT_MILLIS + 1_000),
          timers,
          eventThread,
          new Random(1),
          new AggregateTrackerListener() {
            @Override
            public void onFrameShed() {
              framesShed.incrementAndGet();
            }

            @Override
            public void onChunkReceived() {
              chunkFramesHandled.incrementAndGet();
            }

            @Override
            public void onPublished(final AggregateId id) {
              published.incrementAndGet();
            }
          });

  @AfterEach
  void tearDown() {
    checked.countDown();
    asyncRunnerFactory.shutdown();
  }

  @Test
  void aFloodOfFramesIsNotReportedToTheThreadThatDeliversThem() throws Exception {
    final NodeId peer = new MockNodeId(1);
    final TestAggregate aggregate = util.aggregate(SLOT, AGGREGATOR, PROOF_SIZE, 1);
    final TestAggregate stale =
        util.aggregate(UInt64.valueOf(SLOT.longValue() - 3), AGGREGATOR, FLOOD_PROOF_SIZE, 2);
    final Bytes staleId = stale.id().sszSerialize();
    final Optional<Bytes> floodPiece = Optional.of(util.piece(stale, 0, false));
    assertThat(tracker.subscribe()).succeedsWithin(Duration.ofSeconds(30));

    // The event thread is kept busy by the check of the header this piece brings
    handler
        .get()
        .onMessage(
            peer,
            aggregate.id().sszSerialize(),
            Optional.empty(),
            Optional.of(util.piece(aggregate, 0, true)));
    assertThat(checking.await(30, TimeUnit.SECONDS)).isTrue();

    final List<Throwable> reported = new CopyOnWriteArrayList<>();
    final Thread deliverer = Thread.currentThread();
    final Thread.UncaughtExceptionHandler uncaughtExceptionHandler =
        deliverer.getUncaughtExceptionHandler();
    deliverer.setUncaughtExceptionHandler((thread, error) -> reported.add(error));
    try {
      for (int i = 0; i < FLOOD_FRAMES; i++) {
        handler.get().onMessage(peer, staleId, Optional.empty(), floodPiece);
      }
    } finally {
      deliverer.setUncaughtExceptionHandler(uncaughtExceptionHandler);
    }
    checked.countDown();

    // Read on the event thread, once it has handled what waited for it
    assertThat(eventThread.execute(() -> tracker.holdsHeader(aggregate.id())))
        .succeedsWithin(Duration.ofSeconds(30))
        // The result of the check came while the frames waited
        .isEqualTo(true);
    // The thread that delivers the frames is told nothing: the frames that do not fit are counted
    assertThat(reported).isEmpty();
    final long frameBytes =
        AggregateTracker.QUEUED_FRAME_OVERHEAD_BYTES + staleId.size() + floodPiece.get().size();
    assertThat(framesShed)
        .hasValue(FLOOD_FRAMES - (int) (AggregateTracker.MAX_QUEUED_FRAME_BYTES / frameBytes));
    // The event thread was only asked to drain what waits, which it never refuses
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.EXECUTOR, "rejected_execution_total", EVENT_THREAD_NAME))
        .isZero();
  }

  /**
   * Threads queue events while the event thread drains, and stop: whichever event was queued last
   * is handled, though the drain that was under way may have looked at the queues just before.
   */
  @Test
  void eventsQueuedFromSeveralThreadsAreAllHandled() throws Exception {
    final int threads = 4;
    final int rounds = 200;
    final int framesPerRound = 4;
    final int roundsPerPublication = 20;
    // No check holds the event thread up
    checked.countDown();
    // Every thread sends each chunk of these as a peer of its own, a few per round
    final List<TestAggregate> received =
        IntStream.range(0, rounds * framesPerRound / TOTAL_PROOF_CHUNKS + 1)
            .mapToObj(i -> util.aggregate(SLOT, UInt64.valueOf(i + 1), PROOF_SIZE, i))
            .toList();
    final List<Bytes> ids = received.stream().map(a -> a.id().sszSerialize()).toList();
    final List<List<Optional<Bytes>>> pieces =
        received.stream()
            .map(
                a ->
                    IntStream.range(0, TOTAL_PROOF_CHUNKS)
                        .mapToObj(i -> Optional.of(util.piece(a, i, true)))
                        .toList())
            .toList();
    // And publishes one of these every few rounds
    final List<TestAggregate> ours =
        IntStream.range(0, threads * rounds / roundsPerPublication)
            .mapToObj(i -> util.aggregate(SLOT, UInt64.valueOf(1_000 + i), PROOF_SIZE, 1_000 + i))
            .toList();
    assertThat(tracker.subscribe()).succeedsWithin(Duration.ofSeconds(30));

    final ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      for (int r = 0; r < rounds; r++) {
        final int round = r;
        final List<Future<?>> queued = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
          final int thread = t;
          queued.add(
              executor.submit(
                  () -> {
                    final NodeId peer = new MockNodeId(thread + 1);
                    for (int f = 0; f < framesPerRound; f++) {
                      final int frame = round * framesPerRound + f;
                      handler
                          .get()
                          .onMessage(
                              peer,
                              ids.get(frame / TOTAL_PROOF_CHUNKS),
                              Optional.empty(),
                              pieces
                                  .get(frame / TOTAL_PROOF_CHUNKS)
                                  .get(frame % TOTAL_PROOF_CHUNKS));
                    }
                    if (round % roundsPerPublication == 0) {
                      final TestAggregate aggregate =
                          ours.get(
                              thread * rounds / roundsPerPublication
                                  + round / roundsPerPublication);
                      tracker.publish(aggregate.signedHeader(), aggregate.proof());
                    }
                  }));
        }
        for (final Future<?> future : queued) {
          future.get(30, TimeUnit.SECONDS);
        }
        // Once the event thread is done with the drain that was asked for last, nothing waits
        assertThat(eventThread.execute(() -> null)).succeedsWithin(Duration.ofSeconds(30));
        assertThat(chunkFramesHandled).hasValue((round + 1) * threads * framesPerRound);
        assertThat(published).hasValue((round / roundsPerPublication + 1) * threads);
      }
    } finally {
      executor.shutdownNow();
    }
    assertThat(framesShed).hasValue(0);
  }

  /**
   * A second event is queued just as the drain of the first one ends, over and over, so that some
   * are queued after the event thread last looked at the queues and before it said it was done.
   * Nothing else arrives, so those are only handled because it looks again.
   */
  @Test
  void anEventQueuedAsADrainEndsIsHandledWithoutAnotherOne() throws Exception {
    final NodeId peer = new MockNodeId(1);
    // Penalised when handled, which is the last an event does, and leaves nothing behind
    final Bytes malformed = Bytes.of(1, 2, 3);
    checked.countDown();
    assertThat(tracker.subscribe()).succeedsWithin(Duration.ofSeconds(30));
    assertThat(eventThread.execute(() -> null)).succeedsWithin(Duration.ofSeconds(30));

    for (int i = 0; i < 20_000; i++) {
      final int handled = penalties.get();
      handler.get().onMessage(peer, malformed, Optional.empty(), Optional.empty());
      awaitPenalties(handled + 1);
      // A little later each time, to sweep over the end of the drain
      for (int spin = i % 200; spin > 0; spin--) {
        Thread.onSpinWait();
      }
      handler.get().onMessage(peer, malformed, Optional.empty(), Optional.empty());
      awaitPenalties(handled + 2);
    }
  }

  private void awaitPenalties(final int count) {
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (penalties.get() < count) {
      assertThat(System.nanoTime()).as("An event was left waiting").isLessThan(deadline);
      Thread.onSpinWait();
    }
  }
}
