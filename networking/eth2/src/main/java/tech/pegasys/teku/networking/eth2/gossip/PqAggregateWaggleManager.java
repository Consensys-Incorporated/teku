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
 * <p>A tracker cannot start again once stopped, so each subscription gets a new one, with its own
 * event thread; what the previous one tracked is dropped with it.
 */
public class PqAggregateWaggleManager implements GossipManager {
  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final Bytes4 forkDigest;
  private final WaggleNetwork waggleNetwork;
  private final AggregateTrackerChain chain;
  private final AggregateTracker.PeerPenalizer penalizer;
  private final AggregateTrackerListener listener;
  private final AsyncRunner asyncRunner;
  private final WaggleAggregateDependencies dependencies;

  private AggregateTracker tracker;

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
    this.waggleNetwork = waggleNetwork;
    this.chain = chain;
    this.penalizer = penalizer;
    this.listener = listener;
    this.asyncRunner = asyncRunner;
    this.dependencies = dependencies;
  }

  @Override
  public synchronized void subscribe() {
    if (tracker != null) {
      return;
    }
    final AggregateTracker newTracker =
        new AggregateTracker(
            spec,
            recentChainData.getGenesisTime(),
            forkDigest,
            waggleNetwork,
            chain,
            penalizer,
            dependencies.timeProvider(),
            asyncRunner,
            new AsyncRunnerEventThread("pq_aggregate_waggle", dependencies.asyncRunnerFactory()),
            new Random(),
            listener);
    tracker = newTracker;
    newTracker
        .start()
        .finish(
            error ->
                LOG.error("Unable to subscribe to Waggle topic {}", newTracker.getTopic(), error));
  }

  @Override
  public synchronized void unsubscribe() {
    if (tracker == null) {
      return;
    }
    tracker.stop().finishStackTrace();
    tracker = null;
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
              if (tracker == null) {
                LOG.debug(
                    "Not publishing aggregate of slot {}: not subscribed to the Waggle topic",
                    signedAggregate.getMessage().getAggregate().getData().getSlot());
                return;
              }
              final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
              final SignedAggregateHeader signedHeader = toSignedHeader(spec, signedAggregate);
              final Bytes proof = signedAggregate.getMessage().getProof();
              tracker.publish(
                  signedHeader,
                  proof,
                  PqMeasurement.isEnabled()
                      ? PqMeasurement.wagglePublication(
                          tracker.getTopic(),
                          signedHeader.getMessage().getAggregatorIndex(),
                          signedHeader.getMessage().hashTreeRoot(),
                          PqMeasurement.Vote.of(signedAggregate.getMessage().getAggregate()),
                          proof,
                          handoff)
                      : PqMeasurement.Publication.NOOP);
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
