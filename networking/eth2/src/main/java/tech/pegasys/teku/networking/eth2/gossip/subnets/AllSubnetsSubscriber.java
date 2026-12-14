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

import static java.util.stream.Collectors.toSet;

import java.util.Set;
import java.util.stream.IntStream;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.NetworkingSpecConfig;
import tech.pegasys.teku.spec.datastructures.validator.SubnetSubscription;

public class AllSubnetsSubscriber implements StableSubnetSubscriber {

  public static StableSubnetSubscriber create(
      final AttestationTopicSubscriber subscriber, final NetworkingSpecConfig networkingConfig) {
    return create(subscriber, networkingConfig.getAttestationSubnetCount());
  }

  public static StableSubnetSubscriber create(
      final AttestationTopicSubscriber subscriber, final int attestationSubnetCount) {
    final Set<SubnetSubscription> subscriptions =
        IntStream.range(0, attestationSubnetCount)
            .mapToObj(subnetId -> new SubnetSubscription(subnetId, UInt64.MAX_VALUE))
            .collect(toSet());
    subscriber.subscribeToPersistentSubnets(subscriptions);
    return new AllSubnetsSubscriber();
  }
}
