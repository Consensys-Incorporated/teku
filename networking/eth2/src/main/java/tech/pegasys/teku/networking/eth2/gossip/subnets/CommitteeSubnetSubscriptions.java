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

package tech.pegasys.teku.networking.eth2.gossip.subnets;

import com.google.common.annotations.VisibleForTesting;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.Eth2TopicHandler;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;
import tech.pegasys.teku.networking.p2p.gossip.TopicChannel;

abstract class CommitteeSubnetSubscriptions {

  protected final GossipNetwork gossipNetwork;
  protected final GossipEncoding gossipEncoding;

  private final Int2ObjectMap<RequestedSubscription> subnetIdToSubscription =
      new Int2ObjectOpenHashMap<>();
  private boolean subscribed = false;

  protected CommitteeSubnetSubscriptions(
      final GossipNetwork gossipNetwork, final GossipEncoding gossipEncoding) {
    this.gossipNetwork = gossipNetwork;
    this.gossipEncoding = gossipEncoding;
  }

  protected synchronized Optional<TopicChannel> getChannelForSubnet(final int subnetId) {
    return Optional.ofNullable(subnetIdToSubscription.getOrDefault(subnetId, null))
        .flatMap(RequestedSubscription::getChannel);
  }

  public synchronized void subscribeToSubnetId(final int subnetId) {
    final RequestedSubscription subscription =
        subnetIdToSubscription.computeIfAbsent(subnetId, this::createChannelForSubnetId);
    // Don't subscribe if we've been told to unsubscribe from everything
    if (subscribed && subscription.subscribe()) {
      onSubnetJoined(subnetId);
    }
  }

  public synchronized void unsubscribeFromSubnetId(final int subnetId) {
    final RequestedSubscription subscription = subnetIdToSubscription.remove(subnetId);
    if (subscription != null && subscription.unsubscribe()) {
      onSubnetLeft(subnetId);
    }
  }

  /** The subnets whose topics are joined, sorted: none while unsubscribed from everything. */
  protected synchronized List<Integer> effectiveSubnets() {
    final List<Integer> subnets = new ArrayList<>();
    subnetIdToSubscription.forEach(
        (subnetId, subscription) -> {
          if (subscription.getChannel().isPresent()) {
            subnets.add(subnetId);
          }
        });
    Collections.sort(subnets);
    return subnets;
  }

  /**
   * The subnet's topic was joined, alone or as {@link #subscribe()} joins every requested subnet;
   * called holding this object's lock.
   */
  protected void onSubnetJoined(final int subnetId) {}

  /**
   * The subnet's topic was left, alone or as {@link #unsubscribe()} leaves every subnet; called
   * holding this object's lock.
   */
  protected void onSubnetLeft(final int subnetId) {}

  private RequestedSubscription createChannelForSubnetId(final int subnetId) {
    final Eth2TopicHandler<?> topicHandler = createTopicHandler(subnetId);
    return new RequestedSubscription(topicHandler);
  }

  protected abstract Eth2TopicHandler<?> createTopicHandler(final int subnetId);

  public synchronized void subscribe() {
    if (subscribed) {
      return;
    }
    subscribed = true;
    for (final int subnetId : requestedSubnets()) {
      if (subnetIdToSubscription.get(subnetId).subscribe()) {
        onSubnetJoined(subnetId);
      }
    }
  }

  public synchronized void unsubscribe() {
    if (!subscribed) {
      return;
    }
    subscribed = false;
    for (final int subnetId : requestedSubnets()) {
      if (subnetIdToSubscription.get(subnetId).unsubscribe()) {
        onSubnetLeft(subnetId);
      }
    }
  }

  private int[] requestedSubnets() {
    final int[] subnetIds = subnetIdToSubscription.keySet().toIntArray();
    Arrays.sort(subnetIds);
    return subnetIds;
  }

  @VisibleForTesting
  public Eth2TopicHandler<?> getSubscribedTopicHandler(final int subnetId) {
    return subnetIdToSubscription.get(subnetId).topicHandler;
  }

  private class RequestedSubscription {
    private final Eth2TopicHandler<?> topicHandler;
    private Optional<TopicChannel> channel = Optional.empty();

    private RequestedSubscription(final Eth2TopicHandler<?> topicHandler) {
      this.topicHandler = topicHandler;
    }

    /** Joins the topic, returning whether it wasn't joined already. */
    public boolean subscribe() {
      if (channel.isPresent()) {
        return false;
      }
      channel = Optional.of(gossipNetwork.subscribe(topicHandler.getTopic(), topicHandler));
      return true;
    }

    /** Leaves the topic, returning whether it was joined. */
    public boolean unsubscribe() {
      if (channel.isEmpty()) {
        return false;
      }
      channel.get().close();
      channel = Optional.empty();
      return true;
    }

    public Optional<TopicChannel> getChannel() {
      return channel;
    }
  }
}
