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

import com.google.protobuf.ByteString;
import io.libp2p.core.pubsub.PubsubPublisherApi;
import io.libp2p.core.pubsub.Topic;
import io.libp2p.etc.types.WBytes;
import io.libp2p.pubsub.AbstractPubsubMessage;
import io.libp2p.pubsub.PubsubMessage;
import io.libp2p.pubsub.gossip.GossipRouter;
import io.netty.buffer.ByteBuf;
import java.util.concurrent.CompletableFuture;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pubsub.pb.Rpc.Message;

/**
 * Publishes data column sidecars to mesh peers only, never to every peer of the topic (flood
 * publish), whatever their size.
 *
 * <p>A proposer publishes all the columns of a block at once. Flood publishing the ones below the
 * size limit uses up its upload bandwidth and delays the block itself.
 */
class DataColumnMeshPublisher implements PubsubPublisherApi {

  private static final String DATA_COLUMN_SIDECAR = "data_column_sidecar";

  private final GossipRouter router;
  private final PubsubPublisherApi publisher;

  DataColumnMeshPublisher(final GossipRouter router, final PubsubPublisherApi publisher) {
    this.router = router;
    this.publisher = publisher;
  }

  @NotNull
  @Override
  public CompletableFuture<Unit> publishExt(
      @NotNull final ByteBuf data,
      @Nullable final byte[] from,
      @Nullable final Long seqId,
      @NotNull final Topic... topics) {
    if (topics.length != 1
        || !GossipTopicShape.of(topics[0].getTopic()).equals(DATA_COLUMN_SIDECAR)) {
      return publisher.publishExt(data, from, seqId, topics);
    }
    final Message message =
        Message.newBuilder()
            .addTopicIDs(topics[0].getTopic())
            .setData(ByteString.copyFrom(data.nioBuffer()))
            .build();
    return router.publish(new MeshOnlyMessage(router.getMessageFactory().invoke(message)));
  }

  /** The router flood publishes by size only, so this message reports one above any limit. */
  private static class MeshOnlyMessage extends AbstractPubsubMessage {

    private final PubsubMessage message;

    private MeshOnlyMessage(final PubsubMessage message) {
      this.message = message;
    }

    @Override
    public int getSize() {
      return Integer.MAX_VALUE;
    }

    @NotNull
    @Override
    public Message getProtobufMessage() {
      return message.getProtobufMessage();
    }

    @NotNull
    @Override
    public WBytes getMessageId() {
      return message.getMessageId();
    }
  }
}
