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

package tech.pegasys.teku.networking.p2p.libp2p.gossip;

import io.libp2p.core.PeerId;
import io.libp2p.core.multiformats.Multiaddr;
import io.libp2p.core.pubsub.ValidationResult;
import io.libp2p.pubsub.PubsubMessage;
import io.libp2p.pubsub.gossip.GossipRouter;
import io.libp2p.pubsub.gossip.GossipRouterEventListener;
import java.util.Optional;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * Counts gossipsub router events that point at an unhealthy peer, such as a peer that can't keep up
 * with its outbound queue. These events are rare and cheap to count, so unlike {@link
 * GossipMetricsListener} they are in the default {@link TekuMetricCategory#LIBP2P} category.
 *
 * <p>Every {@code notify*} callback runs synchronously on the gossip event thread.
 */
public class GossipPeerHealthMetricsListener implements GossipRouterEventListener {

  private final Counter routerMisbehaviourEvents;
  private final Counter slowPeerEvents;

  public GossipPeerHealthMetricsListener(final MetricsSystem metricsSystem) {
    routerMisbehaviourEvents =
        metricsSystem.createCounter(
            TekuMetricCategory.LIBP2P,
            "gossipsub_router_misbehaviour_events_total",
            "Number of gossip router misbehaviour penalties applied to peers");
    slowPeerEvents =
        metricsSystem.createCounter(
            TekuMetricCategory.LIBP2P,
            "gossipsub_slow_peer_events_total",
            "Number of times a peer's outbound queue stayed above the slow-peer threshold");
  }

  /** Attaches to {@code router}, unless {@link TekuMetricCategory#LIBP2P} is disabled. */
  public static Optional<GossipPeerHealthMetricsListener> attachTo(
      final MetricsSystem metricsSystem, final GossipRouter router) {
    if (!metricsSystem.isCategoryEnabled(TekuMetricCategory.LIBP2P)) {
      return Optional.empty();
    }
    final GossipPeerHealthMetricsListener listener =
        new GossipPeerHealthMetricsListener(metricsSystem);
    router.getEventBroadcaster().getListeners().add(listener);
    return Optional.of(listener);
  }

  @Override
  public void notifyRouterMisbehavior(final PeerId peerId, final int count) {
    routerMisbehaviourEvents.inc();
  }

  @Override
  public void notifySlowPeer(final PeerId peerId) {
    slowPeerEvents.inc();
  }

  @Override
  public void notifyConnected(final PeerId peerId, final Multiaddr peerAddress) {}

  @Override
  public void notifyDisconnected(final PeerId peerId) {}

  @Override
  public void notifyUnseenMessage(final PeerId peerId, final PubsubMessage msg) {}

  @Override
  public void notifySeenMessage(
      final PeerId peerId, final PubsubMessage msg, final Optional<ValidationResult> ignored) {}

  @Override
  public void notifyUnseenValidMessage(final PeerId peerId, final PubsubMessage msg) {}

  @Override
  public void notifyMeshed(final PeerId peerId, final String topic) {}

  @Override
  public void notifyPruned(final PeerId peerId, final String topic) {}
}
