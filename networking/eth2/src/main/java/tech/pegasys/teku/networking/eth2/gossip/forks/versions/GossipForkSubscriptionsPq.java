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

package tech.pegasys.teku.networking.eth2.gossip.forks.versions;

import java.util.Optional;
import java.util.function.Supplier;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.p2p.discovery.DiscoveryNetwork;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionProof;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.SignedContributionAndProof;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.ValidatableSyncCommitteeMessage;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.statetransition.datacolumns.log.gossip.DasGossipLogger;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * The PQ topics (p2p-interface.md, "Topics and messages"): the {@code beacon_aggregate_and_proof},
 * {@code sync_committee_contribution_and_proof}, {@code sync_committee_{subnet_id}}, {@code
 * bls_to_execution_change}, {@code voluntary_exit} and light client topics are removed. Messages
 * for a removed topic are not published.
 */
public class GossipForkSubscriptionsPq extends GossipForkSubscriptionsGloas {

  private final int attestationSubnetCount;

  public GossipForkSubscriptionsPq(
      final Fork fork,
      final Spec spec,
      final TimeProvider timeProvider,
      final AsyncRunner asyncRunner,
      final MetricsSystem metricsSystem,
      final DiscoveryNetwork<?> discoveryNetwork,
      final RecentChainData recentChainData,
      final GossipEncoding gossipEncoding,
      final OperationProcessor<SignedBeaconBlock> blockProcessor,
      final OperationProcessor<ValidatableAttestation> attestationProcessor,
      final OperationProcessor<AttesterSlashing> attesterSlashingProcessor,
      final OperationProcessor<ProposerSlashing> proposerSlashingProcessor,
      final OperationProcessor<DataColumnSidecar> dataColumnSidecarOperationProcessor,
      final OperationProcessor<SignedExecutionPayloadEnvelope> executionPayloadOperationProcessor,
      final OperationProcessor<PayloadAttestationMessage>
          payloadAttestationMessageOperationProcessor,
      final OperationProcessor<SignedExecutionPayloadBid> executionPayloadBidOperationProcessor,
      final OperationProcessor<SignedProposerPreferences> proposerPreferencesOperationProcessor,
      final DebugDataDumper debugDataDumper,
      final DasGossipLogger dasGossipLogger,
      final OperationProcessor<ExecutionProof> executionProofOperationProcessor,
      final boolean isExecutionProofTopicEnabled,
      final Supplier<Boolean> isSuperNodeSupplier) {
    super(
        fork,
        spec,
        timeProvider,
        asyncRunner,
        metricsSystem,
        discoveryNetwork,
        recentChainData,
        gossipEncoding,
        blockProcessor,
        OperationProcessor.noop(),
        attestationProcessor,
        OperationProcessor.noop(),
        attesterSlashingProcessor,
        proposerSlashingProcessor,
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        OperationProcessor.noop(),
        Optional.empty(),
        Optional.empty(),
        OperationProcessor.noop(),
        dataColumnSidecarOperationProcessor,
        executionPayloadOperationProcessor,
        payloadAttestationMessageOperationProcessor,
        executionPayloadBidOperationProcessor,
        proposerPreferencesOperationProcessor,
        debugDataDumper,
        dasGossipLogger,
        executionProofOperationProcessor,
        isExecutionProofTopicEnabled,
        isSuperNodeSupplier);
    this.attestationSubnetCount =
        SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig())
            .getAttestationSubnetCountIzar();
  }

  @Override
  protected void addGossipManagers(final ForkInfo forkInfo, final Bytes4 forkDigest) {
    addAttestationGossipManager(forkInfo, forkDigest);
    addBlockGossipManager(forkInfo, forkDigest);
    addProposerSlashingGossipManager(forkInfo, forkDigest);
    addAttesterSlashingGossipManager(forkInfo, forkDigest);
    addExecutionProofGossipManager(forkInfo, forkDigest);
    addDataColumnSidecarGossipManager(forkInfo, forkDigest);
    addExecutionPayloadGossipManager(forkInfo, forkDigest);
    addPayloadAttestationMessageGossipManager(forkInfo, forkDigest);
    addExecutionPayloadBidGossipManager(forkInfo, forkDigest);
    addProposerPreferencesGossipManager(forkInfo, forkDigest);
  }

  /** There is no aggregation: only single attestations are published. */
  @Override
  public void publishAttestation(final ValidatableAttestation attestation) {
    publishUnaggregatedAttestation(attestation);
  }

  /** Voluntary exits are execution layer requests. */
  @Override
  public void publishVoluntaryExit(final SignedVoluntaryExit message) {}

  @Override
  public void publishSyncCommitteeMessage(final ValidatableSyncCommitteeMessage message) {}

  @Override
  public void publishSyncCommitteeContribution(final SignedContributionAndProof message) {}

  /**
   * Izar has {@code ATTESTATION_SUBNET_COUNT_IZAR} attestation subnets. A higher subnet comes from
   * duties before Izar, while these topics are subscribed ahead of the fork.
   */
  @Override
  public void subscribeToAttestationSubnetId(final int subnetId) {
    if (subnetId < attestationSubnetCount) {
      super.subscribeToAttestationSubnetId(subnetId);
    }
  }

  @Override
  public void unsubscribeFromAttestationSubnetId(final int subnetId) {
    if (subnetId < attestationSubnetCount) {
      super.unsubscribeFromAttestationSubnetId(subnetId);
    }
  }

  @Override
  public void subscribeToSyncCommitteeSubnet(final int subnetId) {}

  @Override
  public void unsubscribeFromSyncCommitteeSubnet(final int subnetId) {}
}
