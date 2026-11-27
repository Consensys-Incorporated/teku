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
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.networking.p2p.peer.NodeId;

/**
 * Receives every frame of a subscribed Waggle topic. Called on the Waggle thread described in
 * {@link WaggleNetwork}: must not block.
 */
@FunctionalInterface
public interface WaggleTopicHandler {

  /**
   * An absent {@code metadata} or {@code pieces} was not in the frame, which is distinct from an
   * empty one.
   */
  void onMessage(NodeId peer, Bytes objectId, Optional<Bytes> metadata, Optional<Bytes> pieces);
}
