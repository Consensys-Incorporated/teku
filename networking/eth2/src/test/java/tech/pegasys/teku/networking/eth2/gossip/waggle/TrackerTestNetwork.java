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

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.RejectedExecutionException;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingFutureSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.waggle.FakeWaggleHub.Frame;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.Decoded;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;

/**
 * Trackers and scripted peers ("puppets") on one {@link FakeWaggleHub}, sharing a clock that only
 * the test moves. Time starts one second into slot {@link #SLOT}, genesis being at time zero.
 */
class TrackerTestNetwork {
  static final UInt64 SLOT = UInt64.valueOf(10);
  static final UInt64 AGGREGATOR = UInt64.valueOf(5);
  static final long SLOT_MILLIS = 12_000;

  record Penalty(NodeId peer, AggregatePenalty penalty) {}

  /** An event as Lighthouse logs it: the event, and the peer or outcome where there is one. */
  record Event(String event, AggregateId id, String detail) {}

  static class RecordingListener implements AggregateTrackerListener {
    final List<Event> events = new ArrayList<>();
    final List<AggregateId> superseded = new ArrayList<>();
    final List<AggregateId> supersededAtHeader = new ArrayList<>();
    final List<AggregateId> incomplete = new ArrayList<>();
    int chunksSent;
    int chunksReceived;
    int framesShed;
    // Every chunk requested, retries included
    int chunkRequests;
    int chunkRequestRetries;
    int refusedChunkRequests;

    @Override
    public void onPublished(final AggregateId id) {
      events.add(new Event("published", id, ""));
    }

    @Override
    public void onFirstPiece(final AggregateId id, final NodeId peer) {
      events.add(new Event("first_piece", id, peer.toString()));
    }

    @Override
    public void onReceived(final AggregateId id, final NodeId peer) {
      events.add(new Event("received", id, peer.toString()));
    }

    @Override
    public void onVerified(final AggregateId id, final String outcome) {
      events.add(new Event("verified", id, outcome));
    }

    @Override
    public void onChunkSent() {
      chunksSent++;
    }

    @Override
    public void onChunkReceived() {
      chunksReceived++;
    }

    @Override
    public void onFrameShed() {
      framesShed++;
    }

    @Override
    public void onChunkRequested(final boolean retry) {
      chunkRequests++;
      if (retry) {
        chunkRequestRetries++;
      }
    }

    @Override
    public void onChunkRequestsRefused(final int chunks) {
      refusedChunkRequests += chunks;
    }

    @Override
    public void onSuperseded(final AggregateId id) {
      superseded.add(id);
    }

    @Override
    public void onSupersededAtHeader(final AggregateId id) {
      supersededAtHeader.add(id);
    }

    @Override
    public void onIncomplete(final AggregateId id) {
      incomplete.add(id);
    }
  }

  class Node {
    final NodeId id;
    final FakeAggregateTrackerChain chain = new FakeAggregateTrackerChain();
    final BoundedEventThread eventThread;
    final List<Penalty> penalties = new ArrayList<>();
    final RecordingListener listener = new RecordingListener();
    final AggregateTracker tracker;

    private Node(final NodeId id, final long seed, final BoundedEventThread eventThread) {
      this.id = id;
      this.eventThread = eventThread;
      this.tracker =
          new AggregateTracker(
              spec,
              UInt64.ZERO,
              FakeAggregateTrackerChain.FORK_DIGEST,
              hub.endpoint(id),
              chain,
              (peer, penalty) -> penalties.add(new Penalty(peer, penalty)),
              time,
              trackerAsyncRunner,
              eventThread,
              new Random(seed),
              listener);
    }
  }

  final Spec spec = TestSpecFactory.createMainnetPq();
  final ProofBroadcastTestUtil util = new ProofBroadcastTestUtil(spec);
  final StubTimeProvider time =
      StubTimeProvider.withTimeInMillis(SLOT.longValue() * SLOT_MILLIS + 1_000);
  final StubAsyncRunner asyncRunner = new StubAsyncRunner(time);

  /** What becomes of the next delayed action a tracker asks for. */
  enum DelayedAction {
    RUN,
    // refused, as by an executor that is full or shut down
    REFUSE,
    // lost: it never runs and its future never completes
    DROP,
    // the runner fails outright
    THROW
  }

  DelayedAction nextDelayedAction = DelayedAction.RUN;

  /** The delay of every delayed action trackers asked for, in order. */
  final List<Duration> delaysAskedFor = new ArrayList<>();

  /**
   * While set, delayed actions wait, as behind a backlog on a busy runner, until {@link
   * #releaseHeldActions()}.
   */
  boolean holdDelayedActions;

  private final List<Runnable> heldActions = new ArrayList<>();

  void releaseHeldActions() {
    holdDelayedActions = false;
    final List<Runnable> released = List.copyOf(heldActions);
    heldActions.clear();
    released.forEach(Runnable::run);
  }

  private final AsyncRunner trackerAsyncRunner =
      new AsyncRunner() {
        @Override
        public <U> SafeFuture<U> runAsync(final ExceptionThrowingFutureSupplier<U> action) {
          return asyncRunner.runAsync(action);
        }

        @Override
        public <U> SafeFuture<U> runAfterDelay(
            final ExceptionThrowingFutureSupplier<U> action, final Duration delay) {
          delaysAskedFor.add(delay);
          final DelayedAction what = nextDelayedAction;
          nextDelayedAction = DelayedAction.RUN;
          if (what == DelayedAction.RUN && holdDelayedActions) {
            final SafeFuture<U> result = new SafeFuture<>();
            heldActions.add(() -> asyncRunner.runAfterDelay(action, delay).propagateTo(result));
            return result;
          }
          return switch (what) {
            case RUN -> asyncRunner.runAfterDelay(action, delay);
            case REFUSE -> SafeFuture.failedFuture(new RejectedExecutionException("Refused"));
            case DROP -> new SafeFuture<>();
            case THROW -> throw new IllegalStateException("The runner failed");
          };
        }

        @Override
        public void shutdown() {
          asyncRunner.shutdown();
        }
      };
  final FakeWaggleHub hub = new FakeWaggleHub();
  private final List<Node> nodes = new ArrayList<>();
  private final Map<NodeId, List<Frame>> inboxes = new HashMap<>();
  private String topic;

  Node addNode(final int id, final long seed) {
    return addNode(id, seed, new BoundedEventThread(AsyncRunnerFactory.DEFAULT_MAX_QUEUE_SIZE));
  }

  /** A tracker on an event thread the test holds, to say when it is behind. */
  Node addNode(final int id, final long seed, final BoundedEventThread eventThread) {
    final Node node = new Node(new MockNodeId(id), seed, eventThread);
    nodes.add(node);
    topic = node.tracker.getTopic();
    node.tracker.subscribe().finishStackTrace();
    pump();
    return node;
  }

  boolean isTracker(final NodeId id) {
    return nodes.stream().anyMatch(node -> node.id.equals(id));
  }

  /** A peer the test scripts: it records what it is sent and only sends what the test says. */
  NodeId addPuppet(final int id) {
    final NodeId puppet = new MockNodeId(id);
    final List<Frame> inbox = new ArrayList<>();
    inboxes.put(puppet, inbox);
    hub.endpoint(puppet)
        .subscribe(
            topic,
            (from, objectId, metadata, pieces) ->
                inbox.add(new Frame(from, puppet, topic, objectId, metadata, pieces)))
        .finishStackTrace();
    return puppet;
  }

  void connect(final NodeId a, final NodeId b) {
    hub.connect(a, b);
    pump();
  }

  void disconnect(final NodeId a, final NodeId b) {
    hub.disconnect(a, b);
    pump();
  }

  void send(
      final NodeId from,
      final NodeId to,
      final AggregateId id,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    hub.endpoint(from).send(topic, to, id.sszSerialize(), metadata, pieces).finishStackTrace();
    pump();
  }

  /** Queues a frame without delivering anything. */
  void queue(
      final NodeId from,
      final NodeId to,
      final AggregateId id,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    hub.endpoint(from).send(topic, to, id.sszSerialize(), metadata, pieces).finishStackTrace();
  }

  void sendRaw(
      final NodeId from,
      final NodeId to,
      final Bytes objectId,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    hub.endpoint(from).send(topic, to, objectId, metadata, pieces).finishStackTrace();
    pump();
  }

  /** What the puppet was sent, decoded. */
  List<Decoded> framesTo(final NodeId puppet) {
    return inboxes.get(puppet).stream().map(util::decode).toList();
  }

  /** Delivers every frame and runs every timer that is due, until nothing is left to do. */
  void pump() {
    for (int i = 0; i < 1_000; i++) {
      boolean delivered = false;
      while (hub.deliverNext()) {
        delivered = true;
      }
      nodes.forEach(node -> node.eventThread.runPendingTasks());
      asyncRunner.executeDueActions();
      nodes.forEach(node -> node.eventThread.runPendingTasks());
      if (!delivered && !hub.hasDeliverableFrames()) {
        return;
      }
    }
    throw new IllegalStateException("The network did not settle");
  }

  /** Moves the clock in small steps, so that every timer fires about when it is due. */
  void advance(final long millis) {
    for (long elapsed = 0; elapsed < millis; ) {
      final long step = Math.min(5, millis - elapsed);
      time.advanceTimeByMillis(step);
      elapsed += step;
      pump();
    }
  }

  void advanceTo(final long timeMillis) {
    while (time.getTimeInMillis().longValue() < timeMillis) {
      final long step = Math.min(100, timeMillis - time.getTimeInMillis().longValue());
      time.advanceTimeByMillis(step);
      pump();
    }
  }
}
