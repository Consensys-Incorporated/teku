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

import tech.pegasys.teku.networking.p2p.peer.NodeId;

/**
 * Told when a peer's subscription to a topic with us begins and ends, for any topic, whether we are
 * subscribed to it or not. Per peer and topic the two calls alternate, starting with {@link
 * #onPeerSubscribed}. Called on the Waggle thread described in {@link WaggleNetwork}: must not
 * block.
 */
public interface WaggleSubscriptionListener {

  /** The peer subscribed to the topic with us: from now on we can send it frames on the topic. */
  void onPeerSubscribed(NodeId peer, String topic);

  /** The peer no longer holds a subscription to the topic with us. */
  void onPeerUnsubscribed(NodeId peer, String topic);
}
