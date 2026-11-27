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

package tech.pegasys.teku.networking.eth2;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSKeyGenerator;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.DelayedExecutorAsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.Waiter;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.p2p.waggle.WaggleNetwork;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ProcessedAttestationListener;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.client.MemoryOnlyRecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * Two in-process nodes with fast proof broadcast on: a locally produced aggregate travels over the
 * real jvm-libp2p Waggle, in chunks, through the real trackers and codec, and comes out whole at
 * the other node. Only the header check is stubbed, as the other gossip integration tests stub
 * their processors.
 */
public class PqAggregateWaggleIntegrationTest {
  private static final UInt64 PQ_FORK_EPOCH = UInt64.ONE;
  private static final String AGGREGATE_TOPIC = "beacon_aggregate_and_proof";

  private final AsyncRunner asyncRunner = DelayedExecutorAsyncRunner.create();
  // The test chain builder makes no genesis in the PQ fork, so the chain crosses into it
  private final Spec spec = TestSpecFactory.createMinimalWithPqForkEpoch(PQ_FORK_EPOCH);
  private final UInt64 slot = spec.computeStartSlotAtEpoch(PQ_FORK_EPOCH).plus(1);
  private final List<BLSKeyPair> validatorKeys = BLSKeyGenerator.generateKeyPairs(16);
  private final Eth2P2PNetworkFactory networkFactory = new Eth2P2PNetworkFactory();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @AfterEach
  public void tearDown() throws Exception {
    networkFactory.stopAll();
  }

  @Test
  public void aLocallyProducedAggregateReachesThePeersAggregateProcessorOverWaggle()
      throws Exception {
    final List<ValidatableAttestation> received = new CopyOnWriteArrayList<>();
    final AtomicReference<ProcessedAttestationListener> publisher = new AtomicReference<>();

    final NodeManager node1 =
        createNode(b -> b.processedAttestationSubscriptionProvider(publisher::set));
    final NodeManager node2 =
        createNode(
            b ->
                b.gossipedAggregateProcessor(
                    (attestation, __) -> {
                      received.add(attestation);
                      return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
                    }));
    waitFor(node1.connect(node2));
    final String topic =
        GossipTopics.getTopic(
            node1.storageClient().getForkDigest(PQ_FORK_EPOCH),
            GossipTopicName.BEACON_AGGREGATE_AND_PROOF,
            GossipEncoding.SSZ_SNAPPY);
    final WaggleNetwork waggle1 = node1.network().getWaggleNetwork().orElseThrow();
    final WaggleNetwork waggle2 = node2.network().getWaggleNetwork().orElseThrow();
    // Both trackers subscribed, each with the other
    Waiter.waitFor(
        () -> {
          assertThat(waitFor(waggle1.getSubscribers(topic)))
              .containsExactly(node2.network().getNodeId());
          assertThat(waitFor(waggle2.getSubscribers(topic)))
              .containsExactly(node1.network().getNodeId());
        });

    final SignedAggregateAndProofPq signedAggregate = signedAggregate(node2.storageClient());
    publisher.get().accept(ValidatableAttestation.pqAggregateFromValidator(spec, signedAggregate));

    Waiter.waitFor(() -> assertThat(received).hasSize(1));
    final ValidatableAttestation completed = received.getFirst();
    assertThat(completed.isPqAggregateHeaderVerified()).isTrue();
    assertThat(completed.getPqAggregate()).contains(signedAggregate);
    // Aggregates do not travel on gossip under the PQ fork digest
    for (final NodeManager node : List.of(node1, node2)) {
      assertThat(node.network().getSubscribersByTopic().keySet())
          .anyMatch(gossipTopic -> gossipTopic.contains("beacon_block"))
          .noneMatch(gossipTopic -> gossipTopic.contains(AGGREGATE_TOPIC));
    }
  }

  private NodeManager createNode(
      final Consumer<Eth2P2PNetworkFactory.Eth2P2PNetworkBuilder> configure) throws Exception {
    final RecentChainData storageClient = MemoryOnlyRecentChainData.create(spec);
    final ChainBuilder chainBuilder = ChainBuilder.create(spec, validatorKeys);
    final ChainUpdater chainUpdater = new ChainUpdater(storageClient, chainBuilder, spec);
    chainUpdater.initializeGenesis();
    chainUpdater.updateBestBlock(chainUpdater.advanceChain(slot));
    chainUpdater.setCurrentSlot(slot);
    // The trackers' clock: a second into the slot, so that its aggregates are tracked
    final StubTimeProvider timeProvider =
        StubTimeProvider.withTimeInMillis(
            spec.computeTimeMillisAtSlot(slot, storageClient.getGenesisTime().times(1000))
                .plus(1_000));
    return NodeManager.create(
        spec,
        asyncRunner,
        networkFactory,
        builder -> {
          builder
              .timeProvider(timeProvider)
              .waggleAggregates(
                  (header, __) -> SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
          configure.accept(builder);
        },
        storageClient,
        chainBuilder,
        chainUpdater);
  }

  /** An aggregate of the slot by one of its aggregators, as the receiver's head state has them. */
  private SignedAggregateAndProofPq signedAggregate(final RecentChainData recentChainData) {
    final BeaconState state = recentChainData.getBestState().orElseThrow().getImmediately();
    final UInt64 aggregatorIndex =
        UInt64.valueOf(
            ((BeaconStateAccessorsPq) spec.atSlot(slot).beaconStateAccessors())
                .getAggregationCommittee(state, slot, UInt64.ZERO)
                .getInt(0));
    final PqAttestationSchemas schemas =
        SchemaDefinitionsPq.required(spec.atSlot(slot).getSchemaDefinitions())
            .getPqAttestationSchemas();
    final AttestationPqSchema attestationSchema = schemas.getAttestationSchema();
    final AttestationPq aggregate =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(4, 0, 2),
            dataStructureUtil.randomAttestationData(slot),
            attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
    // A proof of about the size of a real one, so that its chunks are a few kilobytes each
    final byte[] proof = new byte[200_000];
    new Random(1).nextBytes(proof);
    return schemas
        .getSignedAggregateAndProofSchema()
        .create(
            schemas
                .getAggregateAndProofSchema()
                .create(aggregatorIndex, aggregate, Bytes.wrap(proof)),
            Bytes.wrap(new byte[SszXmssSignatureSchema.XMSS_SIGNATURE_SIZE]));
  }
}
