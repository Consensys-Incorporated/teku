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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.libp2p.pubsub.waggle.PeerNotSubscribedException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.Waiter;
import tech.pegasys.teku.network.p2p.DiscoveryNetworkFactory;
import tech.pegasys.teku.networking.p2p.discovery.DiscoveryNetwork;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.networking.p2p.waggle.WaggleSubscriptionListener;

class LibP2PWaggleNetworkTest {
  private static final String TOPIC = "/eth2/00000000/beacon_aggregate_and_proof/ssz_snappy";
  private static final int MAX_MESSAGE_SIZE = 1024;

  private final DiscoveryNetworkFactory networkFactory = new DiscoveryNetworkFactory();

  @AfterEach
  void tearDown() throws Exception {
    networkFactory.stopAll();
  }

  @Test
  void shouldExchangeFramesBetweenSubscribedPeers() throws Exception {
    final Node node1 = startNode();
    final Node node2 = startNode();
    final NodeId id1 = node1.network.getNodeId();
    final NodeId id2 = node2.network.getNodeId();
    // A listener that was removed is told nothing
    final List<Event> removedListenerEvents = new CopyOnWriteArrayList<>();
    final WaggleSubscriptionListener removed =
        new WaggleSubscriptionListener() {
          @Override
          public void onPeerSubscribed(final NodeId peer, final String topic) {
            removedListenerEvents.add(new Event(true, peer, topic));
          }

          @Override
          public void onPeerUnsubscribed(final NodeId peer, final String topic) {
            removedListenerEvents.add(new Event(false, peer, topic));
          }
        };
    node1.waggle.addSubscriptionListener(removed);
    node1.waggle.removeSubscriptionListener(removed);

    Waiter.waitFor(node1.waggle.subscribe(TOPIC, node1::onMessage));
    Waiter.waitFor(node2.waggle.subscribe(TOPIC, node2::onMessage));
    Waiter.waitFor(node1.network.connect(node1.network.createPeerAddress(node2.firstAddress())));

    Waiter.waitFor(
        () -> {
          assertThat(node1.events).containsExactly(new Event(true, id2, TOPIC));
          assertThat(node2.events).containsExactly(new Event(true, id1, TOPIC));
        });
    assertThat(Waiter.waitFor(node1.waggle.getSubscribers(TOPIC))).containsExactly(id2);
    assertThat(Waiter.waitFor(node2.waggle.getSubscribers(TOPIC))).containsExactly(id1);
    assertThat(removedListenerEvents).isEmpty();

    // Absent and empty fields stay distinct, in both directions
    Waiter.waitFor(
        node1.waggle.send(
            TOPIC, id2, Bytes.fromHexString("0x01"), Optional.empty(), Optional.of(Bytes.EMPTY)));
    Waiter.waitFor(
        node2.waggle.send(
            TOPIC,
            id1,
            Bytes.fromHexString("0x02"),
            Optional.of(Bytes.EMPTY),
            Optional.of(Bytes.fromHexString("0xaabb"))));
    Waiter.waitFor(
        node2.waggle.send(
            TOPIC,
            id1,
            Bytes.fromHexString("0x03"),
            Optional.of(Bytes.fromHexString("0xccdd")),
            Optional.empty()));

    Waiter.waitFor(
        () -> {
          assertThat(node2.received)
              .containsExactly(
                  new Frame(
                      id1,
                      Bytes.fromHexString("0x01"),
                      Optional.empty(),
                      Optional.of(Bytes.EMPTY)));
          assertThat(node1.received)
              .containsExactly(
                  new Frame(
                      id2,
                      Bytes.fromHexString("0x02"),
                      Optional.of(Bytes.EMPTY),
                      Optional.of(Bytes.fromHexString("0xaabb"))),
                  new Frame(
                      id2,
                      Bytes.fromHexString("0x03"),
                      Optional.of(Bytes.fromHexString("0xccdd")),
                      Optional.empty()));
        });

    // The size limit is the configured one
    assertThatThrownBy(
            () ->
                Waiter.waitFor(
                    node1.waggle.send(
                        TOPIC,
                        id2,
                        Bytes.fromHexString("0x04"),
                        Optional.empty(),
                        Optional.of(Bytes.wrap(new byte[MAX_MESSAGE_SIZE])))))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);

    Waiter.waitFor(node2.waggle.unsubscribe(TOPIC));

    Waiter.waitFor(
        () ->
            assertThat(node1.events)
                .containsExactly(new Event(true, id2, TOPIC), new Event(false, id2, TOPIC)));
    assertThat(Waiter.waitFor(node1.waggle.getSubscribers(TOPIC))).isEmpty();
    assertThatThrownBy(
            () ->
                Waiter.waitFor(
                    node1.waggle.send(
                        TOPIC,
                        id2,
                        Bytes.fromHexString("0x05"),
                        Optional.empty(),
                        Optional.empty())))
        .hasRootCauseInstanceOf(PeerNotSubscribedException.class);
    // Node 1 is still subscribed with node 2
    assertThat(node2.events).containsExactly(new Event(true, id1, TOPIC));
  }

  private Node startNode() throws Exception {
    final DiscoveryNetwork<?> network =
        networkFactory.builder().waggleEnabled(MAX_MESSAGE_SIZE).buildAndStart();
    final Node node = new Node(network, network.getWaggleNetwork().orElseThrow());
    node.waggle.addSubscriptionListener(node);
    return node;
  }

  private record Event(boolean subscribed, NodeId peer, String topic) {}

  private record Frame(
      NodeId peer, Bytes objectId, Optional<Bytes> metadata, Optional<Bytes> pieces) {}

  private static class Node implements WaggleSubscriptionListener {
    private final DiscoveryNetwork<?> network;
    private final WaggleNetwork waggle;
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final List<Frame> received = new CopyOnWriteArrayList<>();

    private Node(final DiscoveryNetwork<?> network, final WaggleNetwork waggle) {
      this.network = network;
      this.waggle = waggle;
    }

    private String firstAddress() {
      return network.getNodeAddresses().getFirst();
    }

    private void onMessage(
        final NodeId peer,
        final Bytes objectId,
        final Optional<Bytes> metadata,
        final Optional<Bytes> pieces) {
      received.add(new Frame(peer, objectId, metadata, pieces));
    }

    @Override
    public void onPeerSubscribed(final NodeId peer, final String topic) {
      events.add(new Event(true, peer, topic));
    }

    @Override
    public void onPeerUnsubscribed(final NodeId peer, final String topic) {
      events.add(new Event(false, peer, topic));
    }
  }
}
