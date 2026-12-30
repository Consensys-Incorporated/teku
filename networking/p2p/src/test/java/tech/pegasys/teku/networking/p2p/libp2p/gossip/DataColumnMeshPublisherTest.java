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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;
import static tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig.DEFAULT_D;
import static tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig.DEFAULT_D_HIGH;
import static tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig.DEFAULT_FLOOD_PUBLISH_MAX_MESSAGE_SIZE_THRESHOLD;

import io.libp2p.core.Connection;
import io.libp2p.core.PeerId;
import io.libp2p.core.crypto.PubKey;
import io.libp2p.core.multiformats.Multiaddr;
import io.libp2p.core.pubsub.ValidationResult;
import io.libp2p.core.security.SecureChannel;
import io.libp2p.pubsub.PubsubMessage;
import io.libp2p.pubsub.PubsubProtocol;
import io.libp2p.pubsub.gossip.GossipRouter;
import io.libp2p.pubsub.gossip.GossipRouterEventListener;
import io.libp2p.transport.implementation.StreamOverNetty;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.ReferenceCountUtil;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pubsub.pb.Rpc;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessage;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessageFactory;
import tech.pegasys.teku.networking.p2p.gossip.TopicHandler;
import tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.NetworkingSpecConfig;

/**
 * Publishes through the network that {@link LibP2PGossipNetworkBuilder} builds for production, with
 * more subscribed peers than a mesh can hold, and counts the peers each message is sent to.
 */
class DataColumnMeshPublisherTest {
  private static final String COLUMN_TOPIC = "/eth2/aabbccdd/data_column_sidecar_5/ssz_snappy";
  private static final String ATTESTATION_TOPIC = "/eth2/aabbccdd/beacon_attestation_5/ssz_snappy";
  private static final int PEER_COUNT = 30;
  private static final int SMALL = 1000;

  private final EventLoopGroup eventLoopGroup =
      new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
  private final SentMessagesListener sentMessages = new SentMessagesListener();
  private Channel server;
  private GossipRouter router;
  private LibP2PGossipNetwork network;

  @BeforeEach
  void setUp() throws Exception {
    network =
        new LibP2PGossipNetworkBuilder() {
          @Override
          protected GossipRouter createGossipRouter(
              final GossipConfig gossipConfig,
              final NetworkingSpecConfig networkingSpecConfig,
              final GossipTopicFilter gossipTopicFilter,
              final GossipTopicHandlers topicHandlers) {
            router =
                super.createGossipRouter(
                    gossipConfig, networkingSpecConfig, gossipTopicFilter, topicHandlers);
            return router;
          }
        }.metricsSystem(new StubMetricsSystem())
            .gossipConfig(GossipConfig.builder().build())
            .networkingSpecConfig(TestSpecFactory.createMinimalPhase0().getNetworkingConfig())
            .defaultMessageFactory(messageFactory())
            .gossipTopicFilter(topic -> true)
            .timeProvider(StubTimeProvider.withTimeInSeconds(1_000))
            .build();
    router.getEventBroadcaster().getListeners().add(sentMessages);
    server =
        new ServerBootstrap()
            .group(eventLoopGroup)
            .channel(LocalServerChannel.class)
            .childHandler(new DiscardingHandler())
            .bind(LocalAddress.ANY)
            .sync()
            .channel();
    for (int i = 0; i < PEER_COUNT; i++) {
      connectSubscribedPeer();
    }
    waitFor(
        () ->
            assertThat(waitFor(router.getPeerTopics()).values())
                .hasSize(PEER_COUNT)
                .allSatisfy(topics -> assertThat(topics).hasSize(2)));
  }

  @AfterEach
  void tearDown() throws Exception {
    assertThat(
            eventLoopGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS))
        .isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      ints = {
        SMALL,
        DEFAULT_FLOOD_PUBLISH_MAX_MESSAGE_SIZE_THRESHOLD,
        DEFAULT_FLOOD_PUBLISH_MAX_MESSAGE_SIZE_THRESHOLD + 1
      })
  void sendsColumnToMeshSizedSetOfPeersWhenNotSubscribed(final int size) throws Exception {
    waitFor(network.gossip(COLUMN_TOPIC, Bytes.random(size)));

    assertThat(peersColumnWasSentTo()).hasSize(DEFAULT_D);
  }

  @Test
  void sendsColumnToMeshPeersOnlyWhenSubscribed() throws Exception {
    waitFor(network.subscribe(COLUMN_TOPIC, topicHandler()).gossip(Bytes.random(SMALL)));

    assertThat(peersColumnWasSentTo()).hasSizeBetween(DEFAULT_D, DEFAULT_D_HIGH);
  }

  @Test
  void sendsTheColumnUnchanged() throws Exception {
    final Bytes column = Bytes.random(SMALL);
    waitFor(network.gossip(COLUMN_TOPIC, column));

    assertThat(peersColumnWasSentTo()).isNotEmpty();
    assertThat(sentMessages.sent)
        .filteredOn(sent -> sent.message.getTopicIDs(0).equals(COLUMN_TOPIC))
        .allSatisfy(
            sent -> {
              assertThat(Bytes.wrap(sent.message.getData().toByteArray())).isEqualTo(column);
              assertThat(sent.message.hasFrom()).isFalse();
              assertThat(sent.message.hasSeqno()).isFalse();
              assertThat(sent.message.hasSignature()).isFalse();
            });
  }

  @Test
  void stillSendsOtherSmallMessagesToAllPeers() throws Exception {
    waitFor(network.gossip(ATTESTATION_TOPIC, Bytes.random(SMALL)));

    waitFor(() -> assertThat(sentMessages.peersSentTo(ATTESTATION_TOPIC)).hasSize(PEER_COUNT));
  }

  /**
   * Publishing completes with the first peer. A peer gets messages in order, so once all of them
   * have a later message that is sent to everyone, the column has gone to all the peers it will.
   */
  private Set<PeerId> peersColumnWasSentTo() throws Exception {
    waitFor(network.gossip(ATTESTATION_TOPIC, Bytes.random(SMALL)));
    waitFor(() -> assertThat(sentMessages.peersSentTo(ATTESTATION_TOPIC)).hasSize(PEER_COUNT));
    return sentMessages.peersSentTo(COLUMN_TOPIC);
  }

  private void connectSubscribedPeer() throws Exception {
    final Connection connection = mock(Connection.class);
    when(connection.secureSession())
        .thenReturn(
            new SecureChannel.Session(PeerId.random(), PeerId.random(), mock(PubKey.class), null));
    final Channel inbound = addStream(connection, false);
    addStream(connection, true);
    final Rpc.RPC.Builder rpc = Rpc.RPC.newBuilder();
    List.of(COLUMN_TOPIC, ATTESTATION_TOPIC)
        .forEach(
            topic ->
                rpc.addSubscriptions(
                    Rpc.RPC.SubOpts.newBuilder().setSubscribe(true).setTopicid(topic)));
    final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
    rpc.build().writeDelimitedTo(encoded);
    inbound.pipeline().fireChannelRead(Unpooled.wrappedBuffer(encoded.toByteArray()));
  }

  private Channel addStream(final Connection connection, final boolean isInitiator)
      throws Exception {
    final Channel channel =
        new Bootstrap()
            .group(eventLoopGroup)
            .channel(LocalChannel.class)
            .handler(new ChannelInboundHandlerAdapter())
            .connect(server.localAddress())
            .sync()
            .channel();
    final StreamOverNetty stream = new StreamOverNetty(channel, connection, isInitiator);
    stream.getProtocol().complete(PubsubProtocol.Gossip_V_1_2.getAnnounceStr());
    router.addPeer(stream);
    channel.pipeline().fireChannelActive();
    return channel;
  }

  private static PreparedGossipMessageFactory messageFactory() {
    final PreparedGossipMessageFactory factory = mock(PreparedGossipMessageFactory.class);
    when(factory.create(anyString(), any(), any(), any()))
        .thenAnswer(invocation -> preparedMessage(invocation.getArgument(1)));
    return factory;
  }

  private static TopicHandler topicHandler() {
    final TopicHandler handler = mock(TopicHandler.class);
    when(handler.prepareMessage(any(), any()))
        .thenAnswer(invocation -> preparedMessage(invocation.getArgument(0)));
    return handler;
  }

  private static PreparedGossipMessage preparedMessage(final Bytes payload) {
    final PreparedGossipMessage message = mock(PreparedGossipMessage.class);
    when(message.getMessageId()).thenReturn(payload.slice(0, 20));
    return message;
  }

  @Sharable
  private static class DiscardingHandler extends ChannelInboundHandlerAdapter {
    @Override
    public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
      ReferenceCountUtil.release(msg);
    }
  }

  private record SentMessage(PeerId peerId, Rpc.Message message) {}

  private static class SentMessagesListener implements GossipRouterEventListener {
    private final List<SentMessage> sent = new CopyOnWriteArrayList<>();

    private Set<PeerId> peersSentTo(final String topic) {
      return sent.stream()
          .filter(message -> message.message.getTopicIDs(0).equals(topic))
          .map(SentMessage::peerId)
          .collect(Collectors.toSet());
    }

    @Override
    public void notifyRpcSent(@NotNull final PeerId peerId, @NotNull final Rpc.RPC rpc) {
      rpc.getPublishList().forEach(message -> sent.add(new SentMessage(peerId, message)));
    }

    @Override
    public void notifyDisconnected(@NotNull final PeerId peerId) {}

    @Override
    public void notifyConnected(@NotNull final PeerId peerId, @NotNull final Multiaddr addr) {}

    @Override
    public void notifyUnseenMessage(
        @NotNull final PeerId peerId, @NotNull final PubsubMessage msg) {}

    @Override
    public void notifySeenMessage(
        @NotNull final PeerId peerId,
        @NotNull final PubsubMessage msg,
        @NotNull final Optional<ValidationResult> validationResult) {}

    @Override
    public void notifyUnseenValidMessage(
        @NotNull final PeerId peerId, @NotNull final PubsubMessage msg) {}

    @Override
    public void notifyMeshed(@NotNull final PeerId peerId, @NotNull final String topic) {}

    @Override
    public void notifyPruned(@NotNull final PeerId peerId, @NotNull final String topic) {}

    @Override
    public void notifyRouterMisbehavior(@NotNull final PeerId peerId, final int count) {}

    @Override
    public void notifySlowPeer(@NotNull final PeerId peerId) {}
  }
}
