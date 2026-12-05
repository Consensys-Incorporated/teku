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

package tech.pegasys.teku.networking.eth2.gossip;

import com.google.protobuf.ByteString;
import io.libp2p.core.PeerId;
import io.libp2p.core.multiformats.Multiaddr;
import io.libp2p.core.pubsub.ValidationResult;
import io.libp2p.pubsub.PubsubMessage;
import io.libp2p.pubsub.gossip.GossipRouterEventListener;
import java.nio.ByteBuffer;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import pubsub.pb.Rpc;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqTraffic;

/**
 * Counts the payload copies of the PQ aggregate topics in the gossip router's inbound and outbound
 * RPCs, for {@code pq.aggregate_traffic}, and sees local aggregates' first sends to peers, for
 * their publications' {@code origin_dispatch}. Its events all arrive on the gossip event thread.
 */
public class PqAggregateTrafficListener implements GossipRouterEventListener {

  // The router reports an RPC it drops after receiving it as both received and dropped
  private Rpc.RPC lastReceived;

  @Override
  public void notifyRpcReceived(final PeerId peerId, final Rpc.RPC rpc) {
    lastReceived = rpc;
    if (PqMeasurement.isEnabled()) {
      count(rpc, true);
    }
  }

  @Override
  @SuppressWarnings({"ReferenceEquality", "ReferenceComparison"})
  public void notifyRpcDropped(final PeerId peerId, final Rpc.RPC rpc) {
    // a gated peer's RPC is dropped without being received first
    if (rpc != lastReceived && PqMeasurement.isEnabled()) {
      count(rpc, true);
    }
  }

  @Override
  public void notifyRpcSent(final PeerId peerId, final Rpc.RPC rpc) {
    if (PqMeasurement.isEnabled()) {
      count(rpc, false);
      if (PqMeasurement.awaitsDispatch()) {
        dispatched(rpc);
      }
    }
  }

  /**
   * The router takes {@code rpc} from a peer's pending queue and writes it to the peer's stream:
   * the first such write of a local aggregate is its origin dispatch. A payload is only looked at
   * when a waiting publication has its topic and size, so other sends cost no more than that check.
   */
  private static void dispatched(final Rpc.RPC rpc) {
    for (final Rpc.Message message : rpc.getPublishList()) {
      final ByteString data = message.getData();
      for (final String topic : message.getTopicIDsList()) {
        if (PqMeasurement.awaitsDispatch(topic, data.size())) {
          // a view of the data, from its position: a ByteString may be a slice of a larger array
          final ByteBuffer buffer = data.asReadOnlyByteBuffer();
          PqMeasurement.payloadSent(
              topic, Bytes.wrapByteBuffer(buffer, buffer.position(), buffer.remaining()));
        }
      }
    }
  }

  private static void count(final Rpc.RPC rpc, final boolean received) {
    for (final Rpc.Message message : rpc.getPublishList()) {
      for (final String topic : message.getTopicIDsList()) {
        if (received) {
          PqTraffic.received(topic, message.getData().size());
        } else {
          PqTraffic.sent(topic, message.getData().size());
        }
      }
    }
  }

  @Override
  public void notifyDisconnected(final PeerId peerId) {}

  @Override
  public void notifyConnected(final PeerId peerId, final Multiaddr peerAddress) {}

  @Override
  public void notifyUnseenMessage(final PeerId peerId, final PubsubMessage msg) {}

  @Override
  public void notifySeenMessage(
      final PeerId peerId,
      final PubsubMessage msg,
      final Optional<ValidationResult> validationResult) {}

  @Override
  public void notifyUnseenValidMessage(final PeerId peerId, final PubsubMessage msg) {}

  @Override
  public void notifyMeshed(final PeerId peerId, final String topic) {}

  @Override
  public void notifyPruned(final PeerId peerId, final String topic) {}

  @Override
  public void notifyRouterMisbehavior(final PeerId peerId, final int count) {}

  @Override
  public void notifySlowPeer(final PeerId peerId) {}
}
