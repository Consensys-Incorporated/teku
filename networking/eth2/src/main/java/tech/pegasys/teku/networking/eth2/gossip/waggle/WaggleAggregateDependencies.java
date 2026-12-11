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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import java.util.function.Predicate;
import tech.pegasys.teku.infrastructure.async.AsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;

/**
 * What PQ aggregates need beyond a gossip topic's inputs to travel over Waggle: the check of a
 * header that arrives with a first chunk, whether a valid aggregate covering an aggregate is known
 * (see {@link AggregateTrackerChain#isSupersetKnown}), a factory for each tracker's own event
 * thread, and a clock for its timers.
 */
public record WaggleAggregateDependencies(
    OperationProcessor<SignedAggregateHeader> headerProcessor,
    Predicate<AttestationPq> supersetKnown,
    AsyncRunnerFactory asyncRunnerFactory,
    TimeProvider timeProvider) {}
