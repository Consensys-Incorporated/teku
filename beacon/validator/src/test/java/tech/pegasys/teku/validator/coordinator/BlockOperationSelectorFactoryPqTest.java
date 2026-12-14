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

package tech.pegasys.teku.validator.coordinator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.VrfProofSchema;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderConfig;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadContext;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadResult;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerBlockProductionManager;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.spec.util.pq.PqTestVrfTrees;
import tech.pegasys.teku.statetransition.OperationPool;
import tech.pegasys.teku.statetransition.SimpleOperationPool;
import tech.pegasys.teku.statetransition.attestation.SingleAttestationPoolPq;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager.BidForBlock;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadManager;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoiceNotifier;
import tech.pegasys.teku.statetransition.payloadattestation.PayloadAttestationPool;
import tech.pegasys.teku.statetransition.synccommittee.SyncCommitteeContributionPool;
import tech.pegasys.teku.statetransition.validation.OperationValidator;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.validator.api.ClientGraffitiAppendFormat;

/**
 * A PQ block body (validator.md, Constructing the BeaconBlockBody): the proposer's VRF proof as its
 * RANDAO reveal, attester slashings first and split, attestations within the signatures they leave,
 * and none of the operations PQ removes. Limits are lowered so that 64 validators reach them: at
 * most 4 attester slashing signatures (2 indices a slashing) and 10 signatures in all.
 */
class BlockOperationSelectorFactoryPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final UInt64 SLOT = UInt64.valueOf(2);

  private final Spec spec =
      TestSpecFactory.createMinimalPq(
          builder ->
              builder.pqBuilder(
                  pq ->
                      pq.maxAttestationSignaturesPerBlock(10)
                          .maxAttesterSlashingSignaturesPerBlock(4)));
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final ChainBuilder chainBuilder =
      ChainBuilder.create(
          spec, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT));

  private final SingleAttestationPoolPq attestationPool =
      new SingleAttestationPoolPq(spec, mock(RecentChainData.class), metricsSystem, 1000);

  @SuppressWarnings("unchecked")
  private final OperationValidator<AttesterSlashing> attesterSlashingValidator =
      mock(OperationValidator.class);

  private final OperationPool<AttesterSlashing> attesterSlashingPool =
      new SimpleOperationPool<>(
          "attester_slashing",
          metricsSystem,
          slot ->
              spec.atSlot(slot)
                  .getSchemaDefinitions()
                  .getBeaconBlockBodySchema()
                  .getAttesterSlashingsSchema(),
          attesterSlashingValidator);

  @SuppressWarnings("unchecked")
  private final OperationPool<ProposerSlashing> proposerSlashingPool = mock(OperationPool.class);

  @SuppressWarnings("unchecked")
  private final OperationPool<SignedVoluntaryExit> voluntaryExitPool = mock(OperationPool.class);

  @SuppressWarnings("unchecked")
  private final OperationPool<SignedBlsToExecutionChange> blsToExecutionChangePool =
      mock(OperationPool.class);

  private final SyncCommitteeContributionPool contributionPool =
      mock(SyncCommitteeContributionPool.class);
  private final PayloadAttestationPool payloadAttestationPool = mock(PayloadAttestationPool.class);
  private final DepositProvider depositProvider = mock(DepositProvider.class);
  private final Eth1DataCache eth1DataCache = mock(Eth1DataCache.class);
  private final ForkChoiceNotifier forkChoiceNotifier = mock(ForkChoiceNotifier.class);
  private final ExecutionLayerBlockProductionManager executionLayer =
      mock(ExecutionLayerBlockProductionManager.class);
  private final ExecutionPayloadBidManager executionPayloadBidManager =
      mock(ExecutionPayloadBidManager.class);
  private final ExecutionPayloadManager executionPayloadManager =
      mock(ExecutionPayloadManager.class);

  private final BlockOperationSelectorFactory factory =
      new BlockOperationSelectorFactory(
          spec,
          attestationPool,
          attesterSlashingPool,
          proposerSlashingPool,
          voluntaryExitPool,
          blsToExecutionChangePool,
          contributionPool,
          payloadAttestationPool,
          depositProvider,
          eth1DataCache,
          new GraffitiBuilder(ClientGraffitiAppendFormat.DISABLED),
          forkChoiceNotifier,
          executionLayer,
          executionPayloadBidManager,
          executionPayloadManager,
          metricsSystem,
          StubTimeProvider.withTimeInMillis(UInt64.ZERO));

  private SignedBlockAndState parent;
  private BeaconState blockSlotState;
  private int proposerIndex;

  @BeforeEach
  void setUp() throws Exception {
    chainBuilder.generateGenesis();
    parent = chainBuilder.generateBlockAtSlot(1);
    // The chain's own block at the slot gives a bid and parent requests valid for its parent
    final BeaconBlockBodyPq chainBody =
        BeaconBlockBodyPq.required(
            chainBuilder.generateBlockAtSlot(SLOT).getBlock().getMessage().getBody());
    blockSlotState = spec.processSlots(parent.getState(), SLOT);
    proposerIndex = spec.getBeaconProposerIndex(blockSlotState, SLOT);

    when(proposerSlashingPool.getItemsForBlock(any(), any(Integer.class), any(), any()))
        .thenReturn(
            spec.atSlot(SLOT)
                .getSchemaDefinitions()
                .getBeaconBlockBodySchema()
                .getProposerSlashingsSchema()
                .of());
    when(attesterSlashingValidator.validateForGossip(any()))
        .thenReturn(SafeFuture.completedFuture(ACCEPT));
    final ExecutionPayloadContext executionPayloadContext =
        dataStructureUtil.randomPayloadExecutionContext(false);
    when(forkChoiceNotifier.getPayloadId(any(), any()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(executionPayloadContext)));
    when(executionLayer.initiateBlockProduction(any(), any(), eq(false), any(), any()))
        .thenReturn(
            ExecutionPayloadResult.createForLocalFlow(
                executionPayloadContext,
                SafeFuture.completedFuture(
                    new GetPayloadResponse(dataStructureUtil.randomExecutionPayload()))));
    when(executionPayloadManager.getParentExecutionRequestsForBlock(any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(chainBody.getParentExecutionRequests()));
    when(executionPayloadBidManager.getBidForBlock(any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                new BidForBlock(
                    chainBody.getSignedExecutionPayloadBid(), UInt256.ZERO, Optional.empty())));
  }

  @Test
  void producesABlockThatPassesTheStateTransitionWithEverySignatureChecked() throws Exception {
    // Every attester of the parent's slot, eight singles
    final List<SingleAttestation> singles = new ArrayList<>();
    for (final UInt64 committeeIndex : List.of(UInt64.ZERO, UInt64.ONE)) {
      singles.addAll(signedSingles(committeeIndex));
    }
    singles.forEach(single -> attestationPool.add(ValidatableAttestation.from(spec, single)));
    // A double vote by three validators, which only two signatures of each attestation can carry
    final List<UInt64> doubleVoters =
        List.of(UInt64.valueOf(3), UInt64.valueOf(7), UInt64.valueOf(11));
    safeJoin(attesterSlashingPool.addLocal(doubleVote(doubleVoters)));

    final BeaconBlockAndState blockAndState =
        safeJoin(
            spec.createNewUnsignedBlock(
                SLOT,
                proposerIndex,
                blockSlotState,
                parent.getRoot(),
                factory.createSelector(context().withVrfRandaoReveal(vrfProof())),
                BlockProductionPerformance.NOOP));

    final BeaconBlock block = blockAndState.getBlock();
    final BeaconBlockBodyPq body = BeaconBlockBodyPq.required(block.getBody());
    // The first two double voters, in one slashing of two indices: four signatures
    assertThat(body.getAttesterSlashings()).hasSize(1);
    assertThat(body.getAttesterSlashings().get(0).getIntersectingValidatorIndices())
        .containsExactlyInAnyOrder(doubleVoters.get(0), doubleVoters.get(1));
    // The attestations take the six signatures left
    assertThat(
            body.getAttestations().stream()
                .mapToInt(attestation -> attestation.getAggregationBits().getBitCount())
                .sum())
        .isEqualTo(6);
    assertThat(BeaconStateAccessorsPq.getAttestationSignatureCount(body)).isEqualTo(10);
    verifyNoInteractions(eth1DataCache, depositProvider, voluntaryExitPool);

    final SignedBeaconBlock signedBlock =
        SignedBeaconBlock.create(
            spec,
            block,
            PqTestKeys.sign(
                proposerIndex,
                new SigningRootUtil(spec)
                    .signingRootForSignBlock(block, blockSlotState.getForkInfo())));
    final BeaconState postState =
        spec.processBlock(
            parent.getState(), signedBlock, BLSSignatureVerifier.SIMPLE, Optional.empty());

    assertThat(postState.hashTreeRoot()).isEqualTo(blockAndState.getState().hashTreeRoot());
    assertThat(postState.getValidators().get(3).isSlashed()).isTrue();
    assertThat(postState.getValidators().get(7).isSlashed()).isTrue();
    assertThat(postState.getValidators().get(11).isSlashed()).isFalse();
  }

  @Test
  void refusesToBuildAPqBodyWithoutAVrfProof() {
    assertThatThrownBy(
            () ->
                safeJoin(
                    spec.createNewUnsignedBlock(
                        SLOT,
                        proposerIndex,
                        blockSlotState,
                        parent.getRoot(),
                        factory.createSelector(context()),
                        BlockProductionPerformance.NOOP)))
        .hasStackTraceContaining("A PQ block reveals RANDAO with a VRF proof, but none was given");
  }

  private BlockProductionContext context() {
    return new BlockProductionContext(
        SLOT,
        blockSlotState,
        ForkChoiceNode.createFull(parent.getRoot()),
        Bytes32.ZERO,
        dataStructureUtil.randomSignature(),
        Optional.empty(),
        false,
        Optional.of(BuilderConfig.NO_OP),
        BlockProductionPerformance.NOOP);
  }

  private SszVector<SszByteVector> vrfProof() {
    return VrfProofSchema.INSTANCE.create(PqTestVrfTrees.getProof(proposerIndex, SLOT));
  }

  private List<SingleAttestation> signedSingles(final UInt64 committeeIndex) {
    // A vote for the block of its own slot: its index must be zero
    final AttestationData data =
        spec.getGenericAttestationData(
            parent.getSlot(), parent.getState(), parent.getBlock().getMessage(), UInt64.ZERO);
    final IntList committee =
        spec.getBeaconCommittee(parent.getState(), parent.getSlot(), committeeIndex);
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignAttestationData(data, parent.getState().getForkInfo());
    return committee
        .intStream()
        .mapToObj(
            attester ->
                SchemaDefinitionsElectra.required(spec.atSlot(SLOT).getSchemaDefinitions())
                    .getSingleAttestationSchema()
                    .create(
                        committeeIndex,
                        UInt64.valueOf(attester),
                        data,
                        PqTestKeys.sign(attester, signingRoot)))
        .toList();
  }

  private AttesterSlashing doubleVote(final List<UInt64> attesters) {
    final AttestationData data =
        spec.getGenericAttestationData(
            parent.getSlot(), parent.getState(), parent.getBlock().getMessage(), UInt64.ZERO);
    final AttestationData otherHead =
        new AttestationData(
            data.getSlot(),
            data.getIndex(),
            Bytes32.repeat((byte) 0x0d),
            data.getSource(),
            data.getTarget());
    return spec.atSlot(SLOT)
        .getSchemaDefinitions()
        .getAttesterSlashingSchema()
        .create(indexedAttestation(data, attesters), indexedAttestation(otherHead, attesters));
  }

  private IndexedAttestation indexedAttestation(
      final AttestationData data, final List<UInt64> attesters) {
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignAttestationData(data, parent.getState().getForkInfo());
    final IndexedAttestationSchema schema =
        spec.atSlot(SLOT).getSchemaDefinitions().getIndexedAttestationSchema();
    return schema.create(
        schema.getAttestingIndicesSchema().of(attesters),
        data,
        attesters.stream()
            .map(attester -> PqTestKeys.sign(attester.intValue(), signingRoot))
            .toList());
  }
}
