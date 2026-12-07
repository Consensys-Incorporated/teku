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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.networking.p2p.waggle.WaggleSubscriptionListener;
import tech.pegasys.teku.networking.p2p.waggle.WaggleTopicHandler;

/**
 * An in-memory Waggle network. Frames are queued, and only delivered when the test asks, in the
 * order they were sent: so per sender, receiver and topic, as Waggle's streams deliver them. A send
 * completes when its frame is delivered, as a frame in flight is one not yet written.
 */
class FakeWaggleHub {

  record Frame(
      NodeId from,
      NodeId to,
      String topic,
      Bytes objectId,
      Optional<Bytes> metadata,
      Optional<Bytes> pieces) {}

  private record Queued(Frame frame, SafeFuture<Void> written) {}

  private final Map<NodeId, Endpoint> endpoints = new LinkedHashMap<>();
  private final Map<NodeId, Set<NodeId>> links = new HashMap<>();
  private final Deque<Queued> queue = new ArrayDeque<>();
  private final List<Frame> sent = new ArrayList<>();
  private final Set<NodeId> stalled = new HashSet<>();
  private Predicate<Frame> lost = frame -> false;
  private Predicate<Frame> refused = frame -> false;

  Endpoint endpoint(final NodeId node) {
    return endpoints.computeIfAbsent(node, Endpoint::new);
  }

  /** Every frame accepted for sending, lost or not, in the order it was sent. */
  List<Frame> getSent() {
    return sent;
  }

  /** Frames matching this are written, so their send succeeds, and never arrive. */
  void loseFrames(final Predicate<Frame> lost) {
    this.lost = lost;
  }

  /**
   * Sends of frames matching this fail without queueing anything, as Waggle refuses a frame when
   * the connection's outbound queue is full.
   */
  void refuseFrames(final Predicate<Frame> refused) {
    this.refused = refused;
  }

  /**
   * Queued frames matching this fail and are dropped, as Waggle refuses a frame after accepting the
   * send, on its own thread.
   */
  void failQueued(final Predicate<Frame> failed) {
    queue.removeIf(
        queued -> {
          if (!failed.test(queued.frame())) {
            return false;
          }
          queued.written().completeExceptionally(new IllegalStateException("Queue full"));
          return true;
        });
  }

  /** Frames to the node stay queued, and so in flight, until it is released. */
  void stall(final NodeId node) {
    stalled.add(node);
  }

  void release(final NodeId node) {
    stalled.remove(node);
  }

  boolean hasDeliverableFrames() {
    return queue.stream().anyMatch(queued -> !stalled.contains(queued.frame().to()));
  }

  void connect(final NodeId a, final NodeId b) {
    links.computeIfAbsent(a, __ -> new HashSet<>()).add(b);
    links.computeIfAbsent(b, __ -> new HashSet<>()).add(a);
    endpoint(a).handlers.keySet().forEach(topic -> endpoint(b).notifySubscribed(a, topic));
    endpoint(b).handlers.keySet().forEach(topic -> endpoint(a).notifySubscribed(b, topic));
  }

  /** Frames queued between the two are dropped, and their sends fail. */
  void disconnect(final NodeId a, final NodeId b) {
    links.getOrDefault(a, Set.of()).remove(b);
    links.getOrDefault(b, Set.of()).remove(a);
    queue.removeIf(
        queued -> {
          final Frame frame = queued.frame();
          final boolean between =
              (frame.from().equals(a) && frame.to().equals(b))
                  || (frame.from().equals(b) && frame.to().equals(a));
          if (between) {
            queued.written().completeExceptionally(new IllegalStateException("Disconnected"));
          }
          return between;
        });
    endpoint(a).handlers.keySet().forEach(topic -> endpoint(b).notifyUnsubscribed(a, topic));
    endpoint(b).handlers.keySet().forEach(topic -> endpoint(a).notifyUnsubscribed(b, topic));
  }

  private boolean linked(final NodeId a, final NodeId b) {
    return links.getOrDefault(a, Set.of()).contains(b);
  }

  /** Delivers the frame queued first to a node that is not stalled, if any. */
  boolean deliverNext() {
    return deliverFirst(frame -> true).isPresent();
  }

  /**
   * Delivers the frame queued first from one node to another, and returns it, if there is one and
   * the receiver is not stalled. Each pair of nodes has a stream of its own, so the frames of two
   * senders can reach a node in any order.
   */
  Optional<Frame> deliverNext(final NodeId from, final NodeId to) {
    return deliverFirst(frame -> frame.from().equals(from) && frame.to().equals(to));
  }

  private Optional<Frame> deliverFirst(final Predicate<Frame> filter) {
    final Optional<Queued> next =
        queue.stream()
            .filter(queued -> !stalled.contains(queued.frame().to()) && filter.test(queued.frame()))
            .findFirst();
    if (next.isEmpty()) {
      return Optional.empty();
    }
    final Queued queued = next.get();
    queue.remove(queued);
    final Frame frame = queued.frame();
    queued.written().complete(null);
    if (!lost.test(frame)) {
      final WaggleTopicHandler handler = endpoint(frame.to()).handlers.get(frame.topic());
      if (handler != null) {
        handler.onMessage(frame.from(), frame.objectId(), frame.metadata(), frame.pieces());
      }
    }
    return Optional.of(frame);
  }

  class Endpoint implements WaggleNetwork {
    private final NodeId node;
    private final Map<String, WaggleTopicHandler> handlers = new HashMap<>();
    private final List<WaggleSubscriptionListener> listeners = new ArrayList<>();

    private Endpoint(final NodeId node) {
      this.node = node;
    }

    @Override
    public SafeFuture<Void> subscribe(final String topic, final WaggleTopicHandler handler) {
      if (handlers.putIfAbsent(topic, handler) != null) {
        return SafeFuture.failedFuture(new IllegalStateException("Already subscribed"));
      }
      links
          .getOrDefault(node, Set.of())
          .forEach(peer -> endpoint(peer).notifySubscribed(node, topic));
      return SafeFuture.COMPLETE;
    }

    @Override
    public SafeFuture<Void> unsubscribe(final String topic) {
      if (handlers.remove(topic) != null) {
        links
            .getOrDefault(node, Set.of())
            .forEach(peer -> endpoint(peer).notifyUnsubscribed(node, topic));
      }
      return SafeFuture.COMPLETE;
    }

    @Override
    public SafeFuture<Void> send(
        final String topic,
        final NodeId peer,
        final Bytes objectId,
        final Optional<Bytes> metadata,
        final Optional<Bytes> pieces) {
      if (!linked(node, peer) || !endpoint(peer).handlers.containsKey(topic)) {
        return SafeFuture.failedFuture(new IllegalStateException("The peer is not subscribed"));
      }
      final Frame frame = new Frame(node, peer, topic, objectId, metadata, pieces);
      if (refused.test(frame)) {
        return SafeFuture.failedFuture(new IllegalStateException("The outbound queue is full"));
      }
      final SafeFuture<Void> written = new SafeFuture<>();
      sent.add(frame);
      queue.add(new Queued(frame, written));
      return written;
    }

    @Override
    public SafeFuture<Set<NodeId>> getSubscribers(final String topic) {
      return SafeFuture.completedFuture(
          links.getOrDefault(node, Set.of()).stream()
              .filter(peer -> endpoint(peer).handlers.containsKey(topic))
              .collect(Collectors.toSet()));
    }

    @Override
    public void addSubscriptionListener(final WaggleSubscriptionListener listener) {
      listeners.add(listener);
    }

    @Override
    public void removeSubscriptionListener(final WaggleSubscriptionListener listener) {
      listeners.remove(listener);
    }

    int getListenerCount() {
      return listeners.size();
    }

    private void notifySubscribed(final NodeId peer, final String topic) {
      listeners.forEach(listener -> listener.onPeerSubscribed(peer, topic));
    }

    private void notifyUnsubscribed(final NodeId peer, final String topic) {
      listeners.forEach(listener -> listener.onPeerUnsubscribed(peer, topic));
    }
  }
}
