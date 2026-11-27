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

package tech.pegasys.teku.networking.p2p.waggle;

import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.networking.p2p.peer.NodeId;

/**
 * The Waggle pubsub protocol (libp2p/specs#732, a draft) at the level of single frames. Waggle is
 * transport only: it never interprets object ids, metadata or pieces, and never caches, answers or
 * forwards anything. What to send to whom is decided by the application built on top of this.
 *
 * <p>Topics are sent as their UTF-8 bytes.
 *
 * <p>Threading: every {@link WaggleTopicHandler} and {@link WaggleSubscriptionListener} callback
 * arrives on one thread, shared by all topics and peers, one callback at a time and in the order
 * the events happened. Callbacks must not block: anything expensive (decoding, signature or proof
 * verification) has to be handed off to another thread. The futures returned here complete on
 * network threads, so what is chained on them must not block either.
 */
public interface WaggleNetwork {

  /**
   * Subscribes to the topic with every current and future peer; every frame a peer sends on it goes
   * to the handler. Fails if the topic is already subscribed.
   */
  SafeFuture<Void> subscribe(String topic, WaggleTopicHandler handler);

  /** Ends our subscription to the topic with every peer. */
  SafeFuture<Void> unsubscribe(String topic);

  /**
   * Sends one frame to a peer that is subscribed to the topic with us; we do not have to be
   * subscribed ourselves. Frames to one peer on one topic are written in the order they were sent.
   * An absent {@code metadata} or {@code pieces} is left out of the frame, which is distinct from
   * an empty one.
   *
   * <p>Completes once the frame is written. Fails, without queueing anything, when the peer is not
   * subscribed to the topic, its connection's outbound queue is full, or the frame is larger than
   * the configured maximum Waggle message size.
   */
  SafeFuture<Void> send(
      String topic, NodeId peer, Bytes objectId, Optional<Bytes> metadata, Optional<Bytes> pieces);

  /** The peers that currently hold a subscription to the topic with us. */
  SafeFuture<Set<NodeId>> getSubscribers(String topic);

  /** Tells the listener whenever a peer subscribes to, or unsubscribes from, a topic with us. */
  void addSubscriptionListener(WaggleSubscriptionListener listener);

  /** The listener is told nothing more, though a call already under way may still arrive. */
  void removeSubscriptionListener(WaggleSubscriptionListener listener);
}
