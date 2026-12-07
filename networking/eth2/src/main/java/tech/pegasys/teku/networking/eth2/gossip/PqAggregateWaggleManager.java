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

import java.util.Random;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.eventthread.AsyncRunnerEventThread;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTracker;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTrackerChain;
import tech.pegasys.teku.networking.eth2.gossip.waggle.AggregateTrackerListener;
import tech.pegasys.teku.networking.eth2.gossip.waggle.WaggleAggregateDependencies;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * Takes the place of {@link PqAggregateGossipManager} when fast proof broadcast is on: the
 * aggregates of one fork digest travel over Waggle, in chunks, and the {@code
 * beacon_aggregate_and_proof} gossip topic is neither subscribed to nor published on.
 *
 * <p>One tracker serves every subscription, so that what it knows of the aggregates in the tracking
 * window outlives an unsubscription, as when the head goes optimistic for a while. Its event thread
 * is named after the fork digest: the executor metrics of a running node refuse a name twice.
 */
public class PqAggregateWaggleManager implements GossipManager {
  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final Bytes4 forkDigest;
  private final String topic;
  private final WaggleNetwork waggleNetwork;
  private final AggregateTrackerChain chain;
  private final AggregateTracker.PeerPenalizer penalizer;
  private final AggregateTrackerListener listener;
  private final AsyncRunner asyncRunner;
  private final WaggleAggregateDependencies dependencies;

  // Made on the first subscription, as the genesis time may not be known before
  private AggregateTracker tracker;
  private boolean subscribed;
  private int subscriptions;

  public PqAggregateWaggleManager(
      final Spec spec,
      final RecentChainData recentChainData,
      final Bytes4 forkDigest,
      final WaggleNetwork waggleNetwork,
      final AggregateTrackerChain chain,
      final AggregateTracker.PeerPenalizer penalizer,
      final AggregateTrackerListener listener,
      final AsyncRunner asyncRunner,
      final WaggleAggregateDependencies dependencies) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.forkDigest = forkDigest;
    this.topic =
        GossipTopics.getTopic(
            forkDigest, GossipTopicName.BEACON_AGGREGATE_AND_PROOF, GossipEncoding.SSZ_SNAPPY);
    this.waggleNetwork = waggleNetwork;
    this.chain = chain;
    this.penalizer = penalizer;
    this.listener = listener;
    this.asyncRunner = asyncRunner;
    this.dependencies = dependencies;
  }

  @Override
  public synchronized void subscribe() {
    if (subscribed) {
      return;
    }
    if (tracker == null) {
      tracker =
          new AggregateTracker(
              spec,
              recentChainData.getGenesisTime(),
              forkDigest,
              waggleNetwork,
              chain,
              penalizer,
              dependencies.timeProvider(),
              asyncRunner,
              new AsyncRunnerEventThread(
                  "pq_aggregate_waggle_" + forkDigest.toUnprefixedHexString(),
                  dependencies.asyncRunnerFactory()),
              new Random(),
              listener);
    }
    // Only once the tracker was made, and until its subscription failed, so that a call that
    // failed is made again
    subscribed = true;
    final int subscription = ++subscriptions;
    final AggregateTracker subscribing = tracker;
    try {
      subscribing
          .subscribe()
          .finish(
              error -> {
                LOG.error("Unable to subscribe to Waggle topic {}", subscribing.getTopic(), error);
                onSubscriptionFailed(subscription);
              });
    } catch (final RuntimeException e) {
      subscribed = false;
      throw e;
    }
  }

  private synchronized void onSubscriptionFailed(final int subscription) {
    // Unless unsubscribed and subscribed again meanwhile
    if (subscription == subscriptions) {
      subscribed = false;
    }
  }

  @Override
  public synchronized void unsubscribe() {
    if (!subscribed) {
      return;
    }
    subscribed = false;
    tracker.unsubscribe().finishStackTrace();
  }

  /**
   * Publishes an aggregate from this node's validator client, once. It was validated with the
   * aggregator's signature over its header, which is rebuilt here from the proof.
   */
  public synchronized void onNewAggregate(final ValidatableAttestation validatableAttestation) {
    validatableAttestation
        .getPqAggregate()
        .filter(__ -> validatableAttestation.markGossiped())
        .ifPresent(
            signedAggregate -> {
              final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
              final SignedAggregateHeader signedHeader = toSignedHeader(spec, signedAggregate);
              final Bytes proof = signedAggregate.getMessage().getProof();
              final PqMeasurement.Publication publication =
                  PqMeasurement.isEnabled()
                      ? PqMeasurement.wagglePublication(
                          topic,
                          signedHeader.getMessage().getAggregatorIndex(),
                          signedHeader.getMessage().hashTreeRoot(),
                          PqMeasurement.Vote.of(signedAggregate.getMessage().getAggregate()),
                          proof,
                          handoff)
                      : PqMeasurement.Publication.NOOP;
              if (!subscribed) {
                LOG.debug(
                    "Not publishing aggregate of slot {}: not subscribed to the Waggle topic",
                    signedAggregate.getMessage().getAggregate().getData().getSlot());
                publication.noTopic();
                return;
              }
              tracker.publish(signedHeader, proof, publication);
            });
  }

  /** The header an aggregator signed under fast proof broadcast, with the aggregate's signature. */
  static SignedAggregateHeader toSignedHeader(
      final Spec spec, final SignedAggregateAndProofPq signedAggregate) {
    final AggregateAndProofPq aggregateAndProof = signedAggregate.getMessage();
    final ProofBroadcastSchemas schemas =
        SchemaDefinitionsPq.required(
                spec.atSlot(aggregateAndProof.getAggregate().getData().getSlot())
                    .getSchemaDefinitions())
            .getPqAttestationSchemas()
            .getProofBroadcastSchemas();
    return schemas
        .getSignedAggregateHeaderSchema()
        .create(
            schemas
                .getAggregateHeaderSchema()
                .create(
                    aggregateAndProof.getAggregatorIndex(),
                    aggregateAndProof.getAggregate(),
                    ProofChunks.computeProofChunksRoot(aggregateAndProof.getProof())),
            signedAggregate.getSignature());
  }
}
