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
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.networking.eth2.gossip.AbstractGossipManager;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.Eth2TopicHandler;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.SingleAttestationTopicHandler;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;
import tech.pegasys.teku.networking.p2p.gossip.TopicChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SingleAttestationPq;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.storage.client.RecentChainData;

public class AttestationSubnetSubscriptions extends CommitteeSubnetSubscriptions
    implements ClVoteMeasurement.SubnetSubscriptions {

  private final AsyncRunner asyncRunner;
  private final RecentChainData recentChainData;
  private final OperationProcessor<ValidatableAttestation> processor;
  private final ForkInfo forkInfo;
  private final Bytes4 forkDigest;
  private final AttestationSchema<? extends Attestation> attestationSchema;
  private final DebugDataDumper debugDataDumper;
  private final ClVoteMeasurement.SubscriptionHistory subscriptionHistory;

  public AttestationSubnetSubscriptions(
      final Spec spec,
      final AsyncRunner asyncRunner,
      final GossipNetwork gossipNetwork,
      final GossipEncoding gossipEncoding,
      final RecentChainData recentChainData,
      final OperationProcessor<ValidatableAttestation> processor,
      final ForkInfo forkInfo,
      final Bytes4 forkDigest,
      final DebugDataDumper debugDataDumper) {
    super(gossipNetwork, gossipEncoding);
    this.asyncRunner = asyncRunner;
    this.recentChainData = recentChainData;
    this.processor = processor;
    this.forkInfo = forkInfo;
    this.forkDigest = forkDigest;
    final SchemaDefinitions schemaDefinitions =
        spec.atEpoch(forkInfo.getFork().getEpoch()).getSchemaDefinitions();
    attestationSchema =
        schemaDefinitions instanceof SchemaDefinitionsPq
            // PQ single attestations are signed with XMSS
            ? SingleAttestationPq.SSZ_SCHEMA
            : schemaDefinitions
                .toVersionElectra()
                .<AttestationSchema<? extends Attestation>>map(
                    SchemaDefinitionsElectra::getSingleAttestationSchema)
                .orElse(schemaDefinitions.getAttestationSchema());
    this.debugDataDumper = debugDataDumper;
    this.subscriptionHistory = ClVoteMeasurement.subscriptionHistory(forkDigest, this);
  }

  /** Publishes the attestation on its subnet, recording the publication for telemetry. */
  public SafeFuture<?> gossip(final Attestation attestation) {
    return gossip(
        attestation,
        ClVoteMeasurement.publication(
            ClVoteMeasurement.VoteKind.SINGLE_ATTESTATION, attestation, forkDigest));
  }

  private SafeFuture<?> gossip(
      final Attestation attestation, final ClVoteMeasurement.Publication publication) {
    final SafeFuture<?> gossip =
        computeSubnetForAttestation(attestation)
            .thenCompose(
                subnetId -> {
                  if (subnetId.isEmpty()) {
                    throw new IllegalStateException(
                        "Unable to calculate the subnet ID for attestation in slot "
                            + attestation.getData().getSlot()
                            + " because the state was not available");
                  }
                  publication.routed(subnetId.get());
                  final String topic =
                      GossipTopics.getAttestationSubnetTopic(
                          forkDigest, subnetId.get(), gossipEncoding);
                  final Bytes encoded;
                  try {
                    encoded = gossipEncoding.encode(attestation);
                  } catch (final RuntimeException e) {
                    publication.returned(Optional.of("encode_error"));
                    throw e;
                  }
                  publication.invoked();
                  return gossipNetwork.gossip(topic, encoded);
                });
    if (publication.isRecording()) {
      gossip
          .handle(
              (__, error) -> {
                // a subnet that couldn't be computed fails before the call, locally
                publication.returned(
                    Optional.ofNullable(error).map(AbstractGossipManager::publicationFailure));
                return null;
              })
          .finishStackTrace();
    }
    return gossip;
  }

  @Override
  public synchronized void reportSnapshot() {
    subscriptionHistory.snapshot(effectiveSubnets());
  }

  @Override
  protected void onSubnetJoined(final int subnetId) {
    if (subscriptionHistory.isRecording()) {
      subscriptionHistory.changed(true, subnetId, effectiveSubnets());
    }
  }

  @Override
  protected void onSubnetLeft(final int subnetId) {
    if (subscriptionHistory.isRecording()) {
      subscriptionHistory.changed(false, subnetId, effectiveSubnets());
    }
  }

  @Override
  protected void onAllSubnetsChanged() {
    if (subscriptionHistory.isRecording()) {
      subscriptionHistory.snapshot(effectiveSubnets());
    }
  }

  @VisibleForTesting
  SafeFuture<Optional<TopicChannel>> getChannel(final Attestation attestation) {
    return computeSubnetForAttestation(attestation)
        .thenApply(subnetId -> subnetId.flatMap(this::getChannelForSubnet));
  }

  @Override
  protected Eth2TopicHandler<?> createTopicHandler(final int subnetId) {
    return SingleAttestationTopicHandler.createHandler(
        recentChainData,
        asyncRunner,
        processor,
        gossipEncoding,
        forkInfo,
        forkDigest,
        GossipTopicName.getAttestationSubnetTopicName(subnetId),
        attestationSchema,
        subnetId,
        debugDataDumper,
        attestationSchema.equals(SingleAttestationPq.SSZ_SCHEMA));
  }

  private SafeFuture<Optional<Integer>> computeSubnetForAttestation(final Attestation attestation) {
    return recentChainData
        .retrieveStateInEffectAtSlot(attestation.getData().getSlot())
        .thenApply(
            state ->
                state.map(
                    s -> recentChainData.getSpec().computeSubnetForAttestation(s, attestation)));
  }

  @VisibleForTesting
  AttestationSchema<? extends Attestation> getAttestationSchema() {
    return attestationSchema;
  }
}
