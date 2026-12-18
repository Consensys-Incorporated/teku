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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.LIBP2P;

import io.libp2p.core.PeerId;
import io.libp2p.pubsub.gossip.GossipRouter;
import io.libp2p.pubsub.gossip.GossipRouterEventBroadcaster;
import java.util.Optional;
import java.util.Set;
import org.hyperledger.besu.plugin.services.metrics.MetricCategory;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;

class GossipPeerHealthMetricsListenerTest {

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final GossipPeerHealthMetricsListener listener =
      new GossipPeerHealthMetricsListener(metricsSystem);

  @Test
  void countsMisbehaviourAndSlowPeerEvents() {
    listener.notifyRouterMisbehavior(PeerId.random(), 5);
    listener.notifySlowPeer(PeerId.random());
    listener.notifySlowPeer(PeerId.random());

    assertThat(metricsSystem.getCounterValue(LIBP2P, "gossipsub_router_misbehaviour_events_total"))
        .isEqualTo(1);
    assertThat(metricsSystem.getCounterValue(LIBP2P, "gossipsub_slow_peer_events_total"))
        .isEqualTo(2);
  }

  @Test
  void doesNotAttachWhenTheCategoryIsDisabled() {
    // StubMetricsSystem reports no enabled categories.
    assertThat(GossipPeerHealthMetricsListener.attachTo(metricsSystem, mock(GossipRouter.class)))
        .isEmpty();
  }

  @Test
  void attachesAndRegistersItselfWhenTheCategoryIsEnabled() {
    final GossipRouterEventBroadcaster broadcaster = new GossipRouterEventBroadcaster();
    final GossipRouter router = mock(GossipRouter.class);
    when(router.getEventBroadcaster()).thenReturn(broadcaster);

    final Optional<GossipPeerHealthMetricsListener> attached =
        GossipPeerHealthMetricsListener.attachTo(
            new StubMetricsSystem() {
              @Override
              public Set<MetricCategory> getEnabledCategories() {
                return Set.of(LIBP2P);
              }
            },
            router);

    assertThat(attached).isPresent();
    assertThat(broadcaster.getListeners()).containsExactly(attached.orElseThrow());
  }
}
