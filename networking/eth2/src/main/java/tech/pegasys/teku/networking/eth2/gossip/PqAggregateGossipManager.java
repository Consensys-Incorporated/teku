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

import com.google.common.base.Throwables;
import io.libp2p.pubsub.MessageAlreadySeenException;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.DecodedPrefixFilter;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.Eth2TopicHandler;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.GossipInFlightLimiter;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.PqGossipTiming;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqTraffic;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * The beacon_aggregate_and_proof topic from PQ on, whose messages are SignedAggregateAndProofPq.
 * Received aggregates go to the same processor as earlier forks' aggregates, which validates them
 * with the PQ aggregate validator.
 */
public class PqAggregateGossipManager extends AbstractGossipManager<SignedAggregateAndProofPq> {

  public PqAggregateGossipManager(
      final Spec spec,
      final RecentChainData recentChainData,
      final AsyncRunner asyncRunner,
      final GossipNetwork gossipNetwork,
      final GossipEncoding gossipEncoding,
      final ForkInfo forkInfo,
      final Bytes4 forkDigest,
      final OperationProcessor<ValidatableAttestation> processor,
      final DebugDataDumper debugDataDumper) {
    super(
        recentChainData,
        GossipTopicName.BEACON_AGGREGATE_AND_PROOF,
        asyncRunner,
        gossipNetwork,
        gossipEncoding,
        forkInfo,
        forkDigest,
        (signedAggregate, arrivalTimestamp) ->
            processor.process(
                ValidatableAttestation.pqAggregateFromNetwork(spec, signedAggregate),
                arrivalTimestamp),
        SchemaDefinitionsPq.required(
                spec.atEpoch(forkInfo.getFork().getEpoch()).getSchemaDefinitions())
            .getPqAttestationSchemas()
            .getSignedAggregateAndProofSchema(),
        message -> Optional.of(message.getMessage().getAggregate().getData().getSlot()),
        message -> spec.computeEpochAtSlot(message.getMessage().getAggregate().getData().getSlot()),
        spec.getNetworkingConfig(),
        GossipFailureLogger.createSuppressing(
            GossipTopicName.BEACON_AGGREGATE_AND_PROOF.toString()),
        debugDataDumper,
        DecodedPrefixFilter.ACCEPT_ALL,
        GossipInFlightLimiter.UNLIMITED,
        Optional.of(PqGossipTiming.aggregate()));
  }

  /** Publishes an aggregate from this node's validator client, once. */
  public void onNewAggregate(final ValidatableAttestation validatableAttestation) {
    validatableAttestation
        .getPqAggregate()
        .filter(__ -> validatableAttestation.markGossiped())
        .ifPresent(
            aggregate -> {
              if (PqMeasurement.isEnabled()) {
                publishMeasured(aggregate);
              } else {
                publishMessage(aggregate);
              }
            });
  }

  /** Why publishing failed, as the PQ measurement contract names it. */
  private static String reason(final Throwable error) {
    return Throwables.getRootCause(error) instanceof MessageAlreadySeenException
        ? "duplicate_suppressed"
        : "other";
  }

  /**
   * Publishes the aggregate, recording the publish call and its result for the PQ measurement
   * export, with the message id its receivers see.
   */
  private void publishMeasured(final SignedAggregateAndProofPq aggregate) {
    final PqMeasurement.Handoff handoff = PqMeasurement.handoff();
    final Bytes encoded = encode(aggregate);
    final Eth2TopicHandler<SignedAggregateAndProofPq> topicHandler = getTopicHandler();
    final Bytes gossipId = topicHandler.prepareMessage(encoded, Optional.empty()).getMessageId();
    final PqMeasurement.Publication publication =
        PqMeasurement.publication(
            topicHandler.getTopic(),
            gossipId,
            PqGossipTiming.vote(aggregate),
            new PqMeasurement.Sizes(
                aggregate.getSchema().getSszSize(aggregate.getBackingNode()),
                encoded.size(),
                aggregate.getMessage().getProof().size()),
            handoff,
            Optional.of(aggregate.getMessage().getProof()));
    final SafeFuture<Void> gossip = gossipEncoded(encoded);
    gossip
        .handle(
            (__, error) -> {
              publication.returned(
                  Optional.ofNullable(error).map(PqAggregateGossipManager::reason));
              return null;
            })
        .finishStackTrace();
    logGossipResult(aggregate, gossip).finishStackTrace();
  }

  @Override
  public void subscribe() {
    super.subscribe();
    PqTraffic.topicSubscribed(getTopicHandler().getTopic());
  }

  @Override
  public void unsubscribe() {
    super.unsubscribe();
    PqTraffic.topicUnsubscribed(getTopicHandler().getTopic());
  }
}
