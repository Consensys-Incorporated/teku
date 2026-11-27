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

package tech.pegasys.teku.networking.p2p.libp2p.waggle;

import io.libp2p.core.Connection;
import io.libp2p.core.PeerId;
import io.libp2p.pubsub.waggle.Waggle;
import io.libp2p.pubsub.waggle.WaggleEventListener;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.networking.p2p.libp2p.LibP2PNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.networking.p2p.waggle.WaggleSubscriptionListener;
import tech.pegasys.teku.networking.p2p.waggle.WaggleTopicHandler;

/**
 * {@link WaggleNetwork} on jvm-libp2p's {@link Waggle}. Callbacks arrive on Waggle's own event
 * thread.
 */
public class LibP2PWaggleNetwork implements WaggleNetwork {
  private static final Logger LOG = LogManager.getLogger();

  private final Waggle waggle;
  private final Subscribers<WaggleSubscriptionListener> subscriptionListeners =
      Subscribers.create(true);
  private final Map<WaggleSubscriptionListener, Long> subscriptionListenerIds =
      new ConcurrentHashMap<>();

  /**
   * Waggle reports subscriptions per connection; listeners are told per peer. Counts the peer's
   * connections that hold a subscription to the topic. Confined to Waggle's event thread.
   */
  private final Map<PeerTopic, Integer> subscribedConnections = new HashMap<>();

  public LibP2PWaggleNetwork(final Waggle waggle) {
    this.waggle = waggle;
    waggle.addListener(new EventListener());
  }

  /** The protocol binding to register on the libp2p host. */
  public Waggle getWaggle() {
    return waggle;
  }

  @Override
  public SafeFuture<Void> subscribe(final String topic, final WaggleTopicHandler handler) {
    return SafeFuture.of(
            waggle.subscribe(
                topicId(topic),
                (peer, connection, objectId, metadata, pieces) ->
                    handler.onMessage(
                        new LibP2PNodeId(peer),
                        Bytes.wrap(objectId),
                        Optional.ofNullable(metadata).map(Bytes::wrap),
                        Optional.ofNullable(pieces).map(Bytes::wrap))))
        .toVoid();
  }

  @Override
  public SafeFuture<Void> unsubscribe(final String topic) {
    return SafeFuture.of(waggle.unsubscribe(topicId(topic))).toVoid();
  }

  @Override
  public SafeFuture<Void> send(
      final String topic,
      final NodeId peer,
      final Bytes objectId,
      final Optional<Bytes> metadata,
      final Optional<Bytes> pieces) {
    return SafeFuture.of(
            waggle.send(
                topicId(topic),
                new PeerId(peer.toBytes().toArrayUnsafe()),
                objectId.toArrayUnsafe(),
                metadata.map(Bytes::toArrayUnsafe).orElse(null),
                pieces.map(Bytes::toArrayUnsafe).orElse(null)))
        .toVoid();
  }

  @Override
  public SafeFuture<Set<NodeId>> getSubscribers(final String topic) {
    return SafeFuture.of(waggle.subscribers(topicId(topic)))
        .thenApply(
            peers -> peers.stream().map(LibP2PNodeId::new).collect(Collectors.toUnmodifiableSet()));
  }

  @Override
  public void addSubscriptionListener(final WaggleSubscriptionListener listener) {
    subscriptionListenerIds.put(listener, subscriptionListeners.subscribe(listener));
  }

  @Override
  public void removeSubscriptionListener(final WaggleSubscriptionListener listener) {
    final Long id = subscriptionListenerIds.remove(listener);
    if (id != null) {
      subscriptionListeners.unsubscribe(id);
    }
  }

  private static byte[] topicId(final String topic) {
    return topic.getBytes(StandardCharsets.UTF_8);
  }

  private record PeerTopic(NodeId peer, String topic) {}

  private class EventListener implements WaggleEventListener {

    @Override
    public void onSubscribed(final PeerId peerId, final Connection connection, final byte[] topic) {
      final PeerTopic peerTopic = peerTopic(peerId, topic);
      if (subscribedConnections.merge(peerTopic, 1, Integer::sum) == 1) {
        subscriptionListeners.forEach(
            listener -> listener.onPeerSubscribed(peerTopic.peer(), peerTopic.topic()));
      }
    }

    @Override
    public void onUnsubscribed(
        final PeerId peerId, final Connection connection, final byte[] topic) {
      final PeerTopic peerTopic = peerTopic(peerId, topic);
      final Integer count = subscribedConnections.get(peerTopic);
      if (count == null) {
        return;
      }
      if (count > 1) {
        subscribedConnections.put(peerTopic, count - 1);
        return;
      }
      subscribedConnections.remove(peerTopic);
      subscriptionListeners.forEach(
          listener -> listener.onPeerUnsubscribed(peerTopic.peer(), peerTopic.topic()));
    }

    @Override
    public void onStreamFailed(
        final PeerId peerId,
        final Connection connection,
        final byte[] topic,
        final Throwable cause,
        final boolean willRetry) {
      LOG.debug(
          "Waggle subscription stream to {} for topic {} failed (will retry: {})",
          peerId,
          new String(topic, StandardCharsets.UTF_8),
          willRetry,
          cause);
    }

    private PeerTopic peerTopic(final PeerId peerId, final byte[] topic) {
      return new PeerTopic(new LibP2PNodeId(peerId), new String(topic, StandardCharsets.UTF_8));
    }
  }
}
