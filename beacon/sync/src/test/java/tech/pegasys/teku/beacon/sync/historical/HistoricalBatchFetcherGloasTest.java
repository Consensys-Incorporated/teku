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

package tech.pegasys.teku.beacon.sync.historical;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.SpecMilestone.GLOAS;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.bls.BLSTestUtil;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SyncAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.RespondingEth2Peer;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.BlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadHeader;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionPayloadGloas;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionPayloadHeaderGloas;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderGloas;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.LocalSigner;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.statetransition.blobs.BlobSidecarManager;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

@TestSpecContext(milestone = {GLOAS})
public class HistoricalBatchFetcherGloasTest {

  private final AsyncBLSSignatureVerifier signatureVerifier = mock(AsyncBLSSignatureVerifier.class);
  private final BlobSidecarManager blobSidecarManager = mock(BlobSidecarManager.class);
  private final StorageUpdateChannel storageUpdateChannel = mock(StorageUpdateChannel.class);

  @SuppressWarnings("unchecked")
  private final ArgumentCaptor<Collection<SignedBeaconBlock>> blockCaptor =
      ArgumentCaptor.forClass(Collection.class);

  @SuppressWarnings("unchecked")
  private final ArgumentCaptor<Map<Bytes32, SignedBlindedExecutionPayloadEnvelope>>
      blindedExecutionPayloadsCaptor = ArgumentCaptor.forClass(Map.class);

  private final int maxRequests = 5;

  private Spec spec;
  private ChainBuilder chainBuilder;
  private StorageSystem storageSystem;
  private CombinedChainDataClient chainDataClient;
  private List<SignedBeaconBlock> blockBatch;
  private Map<Bytes32, SignedBlindedExecutionPayloadEnvelope> expectedBlindedPayloads;
  private SignedBeaconBlock firstBlockInBatch;
  private SignedBeaconBlock lastBlockInBatch;
  private HistoricalBatchFetcher fetcher;
  private RespondingEth2Peer peer;

  @BeforeEach
  public void setup(final SpecContext specContext) {
    spec = specContext.getSpec();
    chainBuilder = ChainBuilder.create(spec);
    storageSystem = InMemoryStorageSystemBuilder.create().specProvider(spec).build();
    storageSystem.chainUpdater().initializeGenesis();

    when(blobSidecarManager.isAvailabilityRequiredAtSlot(any())).thenReturn(false);
    when(storageUpdateChannel.onFinalizedBlocks(any(), any(), any(), any()))
        .thenReturn(SafeFuture.COMPLETE);

    chainBuilder.generateGenesis();
    chainBuilder.generateBlocksUpToSlot(20);

    blockBatch =
        chainBuilder
            .streamBlocksAndStates(10, 20)
            .map(SignedBlockAndState::getBlock)
            .collect(Collectors.toList());
    lastBlockInBatch = chainBuilder.getLatestBlockAndState().getBlock();
    firstBlockInBatch = blockBatch.getFirst();

    final SchemaDefinitionsGloas schemaDefinitionsGloas =
        SchemaDefinitionsGloas.required(
            spec.atSlot(lastBlockInBatch.getSlot()).getSchemaDefinitions());
    expectedBlindedPayloads =
        chainBuilder
            .streamExecutionPayloads(10, 20)
            .collect(
                Collectors.toMap(
                    SignedExecutionPayloadEnvelope::getBeaconBlockRoot,
                    envelope -> envelope.blind(schemaDefinitionsGloas)));

    chainDataClient =
        new CombinedChainDataClient(
            storageSystem.recentChainData(), mock(StorageQueryChannel.class), spec);

    peer = RespondingEth2Peer.create(spec, chainBuilder);
    fetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            signatureVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            peer,
            lastBlockInBatch.getSlot(),
            lastBlockInBatch.getRoot(),
            UInt64.valueOf(blockBatch.size()),
            Optional.empty(),
            maxRequests);

    when(signatureVerifier.verify(any(), any(), anyList()))
        .thenReturn(SafeFuture.completedFuture(true));
  }

  @TestTemplate
  public void run_returnAllBlocksAndExecutionPayloadEnvelopesOnFirstRequest() {
    assertThat(peer.getOutstandingRequests()).isEqualTo(0);
    final SafeFuture<SignedBeaconBlock> future = fetcher.run();

    assertThat(peer.getOutstandingRequests()).isEqualTo(2);
    peer.completePendingRequests();
    assertThat(peer.getOutstandingRequests()).isEqualTo(0);
    assertThat(future).isCompletedWithValue(firstBlockInBatch);

    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactlyElementsOf(blockBatch);
    assertThat(blindedExecutionPayloadsCaptor.getValue()).isEqualTo(expectedBlindedPayloads);
    // Block and eligible envelope signatures are verified together in a single batch
    verify(signatureVerifier, times(1)).verify(any(), any(), anyList());
  }

  @TestTemplate
  public void run_verifiesSelfBuiltEnvelopeSignatureWithProposerPublicKey() {
    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final HistoricalBatchFetcher selfBuildFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            peer,
            lastBlockInBatch.getSlot(),
            lastBlockInBatch.getRoot(),
            UInt64.valueOf(blockBatch.size()),
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = selfBuildFetcher.run();
    peer.completePendingRequests();
    assertThat(future).isCompletedWithValue(firstBlockInBatch);

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final List<SignedExecutionPayloadEnvelope> envelopes =
        chainBuilder.streamExecutionPayloads(10, 20).toList();
    assertThat(captured.signatures()).hasSize(blockBatch.size() + envelopes.size());
    assertThat(captured.signatures())
        .containsAll(blockBatch.stream().map(SignedBeaconBlock::getSignature).toList())
        .containsAll(envelopes.stream().map(SignedExecutionPayloadEnvelope::getSignature).toList());

    final BeaconState bestState = chainDataClient.getBestState().orElseThrow().join();
    for (final SignedBeaconBlock block : blockBatch) {
      final BLSPublicKey proposerPubKey =
          spec.getValidatorPubKey(bestState, block.getMessage().getProposerIndex()).orElseThrow();
      assertThat(Collections.frequency(captured.publicKeys(), List.of(proposerPubKey)))
          .isGreaterThanOrEqualTo(2);
    }

    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactlyElementsOf(blockBatch);
    assertThat(blindedExecutionPayloadsCaptor.getValue()).isEqualTo(expectedBlindedPayloads);
  }

  @TestTemplate
  public void run_rejectsInvalidSelfBuiltEnvelopeSignature() {
    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final SignedBeaconBlock targetBlock = chainBuilder.getBlockAtSlot(15);
    final SignedExecutionPayloadEnvelope validEnvelope =
        chainBuilder.getExecutionPayload(targetBlock.getRoot()).orElseThrow();
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(targetBlock.getSlot()).getSchemaDefinitions());
    final SignedExecutionPayloadEnvelope invalidEnvelope =
        schemaDefinitions
            .getSignedExecutionPayloadEnvelopeSchema()
            .create(validEnvelope.getMessage(), BLSSignature.empty());

    final RespondingEth2Peer tamperedPeer = createSingleBlockPeer(targetBlock, invalidEnvelope);
    final HistoricalBatchFetcher selfBuildFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            tamperedPeer,
            targetBlock.getSlot(),
            targetBlock.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = selfBuildFetcher.run();
    tamperedPeer.completePendingRequests();
    assertThat(future)
        .isCompletedExceptionally()
        .failsWithin(Duration.ZERO)
        .withThrowableThat()
        .withRootCauseInstanceOf(IllegalArgumentException.class)
        .withMessageContaining("Batch signature verification failed");

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final BeaconState bestState = chainDataClient.getBestState().orElseThrow().join();
    final BLSPublicKey proposerPubKey =
        spec.getValidatorPubKey(bestState, targetBlock.getMessage().getProposerIndex())
            .orElseThrow();
    assertThat(captured.publicKeys())
        .containsExactlyInAnyOrder(List.of(proposerPubKey), List.of(proposerPubKey));
    assertThat(captured.signatures())
        .containsExactlyInAnyOrder(targetBlock.getSignature(), invalidEnvelope.getSignature());
    verify(storageUpdateChannel, never()).onFinalizedBlocks(any(), any(), any(), any());
  }

  @TestTemplate
  public void run_verifiesOriginalBuilderEnvelopeSignatureWithBuilderPublicKey() {
    final BLSKeyPair builderKeyPair = BLSTestUtil.randomKeyPair(1234);
    final UInt64 builderIndex = UInt64.ZERO;
    final SignedBeaconBlock originalBlock = chainBuilder.getBlockAtSlot(10);
    final UInt64 envelopeEpoch = spec.computeEpochAtSlot(originalBlock.getSlot());
    assertThat(envelopeEpoch).isGreaterThan(UInt64.ZERO);

    final SignedBeaconBlock blockWithBuilder = withBuilderIndex(originalBlock, builderIndex);
    final SignedExecutionPayloadEnvelope signedEnvelope =
        createSignedEnvelopeForBlock(
            chainBuilder.getExecutionPayload(originalBlock.getRoot()).orElseThrow(),
            blockWithBuilder,
            builderIndex,
            builderKeyPair);

    final BeaconState bestStateWithBuilder =
        stateWithBuilder(
            chainBuilder.getLatestBlockAndState().getState(),
            builderKeyPair.getPublicKey(),
            UInt64.ZERO);
    final CombinedChainDataClient mockedChainDataClient = mock(CombinedChainDataClient.class);
    when(mockedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestStateWithBuilder)));

    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final RespondingEth2Peer customPeer = createSingleBlockPeer(blockWithBuilder, signedEnvelope);
    final HistoricalBatchFetcher builderFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            mockedChainDataClient,
            spec,
            blobSidecarManager,
            customPeer,
            blockWithBuilder.getSlot(),
            blockWithBuilder.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = builderFetcher.run();
    customPeer.completePendingRequests();
    assertThat(future).isCompletedWithValue(blockWithBuilder);

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final BLSPublicKey proposerPubKey =
        spec.getValidatorPubKey(
                bestStateWithBuilder, blockWithBuilder.getMessage().getProposerIndex())
            .orElseThrow();
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(
            spec.atSlot(blockWithBuilder.getSlot()).getSchemaDefinitions());
    final SignedBlindedExecutionPayloadEnvelope blindedEnvelope =
        signedEnvelope.blind(schemaDefinitions);
    final Bytes expectedSigningRoot =
        new SigningRootUtil(spec)
            .signingRootForSignExecutionPayloadEnvelope(
                blindedEnvelope.getMessage(), bestStateWithBuilder.getForkInfo());

    assertThat(captured.publicKeys())
        .containsExactlyInAnyOrder(List.of(proposerPubKey), List.of(builderKeyPair.getPublicKey()));
    assertThat(captured.signingRoots()).contains(expectedSigningRoot);
    assertThat(captured.signatures())
        .containsExactlyInAnyOrder(blockWithBuilder.getSignature(), signedEnvelope.getSignature());

    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactly(blockWithBuilder);
    assertThat(blindedExecutionPayloadsCaptor.getValue())
        .containsExactlyEntriesOf(Map.of(blockWithBuilder.getRoot(), blindedEnvelope));
  }

  @TestTemplate
  public void run_rejectsInvalidOriginalBuilderEnvelopeSignature() {
    final BLSKeyPair builderKeyPair = BLSTestUtil.randomKeyPair(1234);
    final BLSKeyPair wrongKeyPair = BLSTestUtil.randomKeyPair(5678);
    final UInt64 builderIndex = UInt64.ZERO;
    final SignedBeaconBlock originalBlock = chainBuilder.getBlockAtSlot(10);
    final SignedBeaconBlock blockWithBuilder = withBuilderIndex(originalBlock, builderIndex);
    final SignedExecutionPayloadEnvelope invalidEnvelope =
        createSignedEnvelopeForBlock(
            chainBuilder.getExecutionPayload(originalBlock.getRoot()).orElseThrow(),
            blockWithBuilder,
            builderIndex,
            wrongKeyPair);

    final BeaconState bestStateWithBuilder =
        stateWithBuilder(
            chainBuilder.getLatestBlockAndState().getState(),
            builderKeyPair.getPublicKey(),
            UInt64.ZERO);
    final CombinedChainDataClient mockedChainDataClient = mock(CombinedChainDataClient.class);
    when(mockedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestStateWithBuilder)));

    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final RespondingEth2Peer customPeer = createSingleBlockPeer(blockWithBuilder, invalidEnvelope);
    final HistoricalBatchFetcher builderFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            mockedChainDataClient,
            spec,
            blobSidecarManager,
            customPeer,
            blockWithBuilder.getSlot(),
            blockWithBuilder.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = builderFetcher.run();
    customPeer.completePendingRequests();
    assertThat(future)
        .isCompletedExceptionally()
        .failsWithin(Duration.ZERO)
        .withThrowableThat()
        .withRootCauseInstanceOf(IllegalArgumentException.class)
        .withMessageContaining("Batch signature verification failed");

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final BLSPublicKey proposerPubKey =
        spec.getValidatorPubKey(
                bestStateWithBuilder, blockWithBuilder.getMessage().getProposerIndex())
            .orElseThrow();
    assertThat(captured.publicKeys())
        .containsExactlyInAnyOrder(List.of(proposerPubKey), List.of(builderKeyPair.getPublicKey()));
    assertThat(captured.signatures())
        .containsExactlyInAnyOrder(blockWithBuilder.getSignature(), invalidEnvelope.getSignature());
    verify(storageUpdateChannel, never()).onFinalizedBlocks(any(), any(), any(), any());
  }

  @TestTemplate
  public void run_skipsSignatureVerificationForReusedBuilderIndex() {
    final BLSKeyPair originalBuilderKeyPair = BLSTestUtil.randomKeyPair(1234);
    final BLSKeyPair reusedBuilderKeyPair = BLSTestUtil.randomKeyPair(9999);
    final UInt64 builderIndex = UInt64.ZERO;
    final SignedBeaconBlock originalBlock = chainBuilder.getBlockAtSlot(10);
    final UInt64 envelopeEpoch = spec.computeEpochAtSlot(originalBlock.getSlot());

    final SignedBeaconBlock blockWithBuilder = withBuilderIndex(originalBlock, builderIndex);
    final SignedExecutionPayloadEnvelope signedEnvelope =
        createSignedEnvelopeForBlock(
            chainBuilder.getExecutionPayload(originalBlock.getRoot()).orElseThrow(),
            blockWithBuilder,
            builderIndex,
            originalBuilderKeyPair);

    // Current builder at index 0 has deposit_epoch >= envelopeEpoch, so the index was reused
    final BeaconState bestStateWithReusedBuilder =
        stateWithBuilder(
            chainBuilder.getLatestBlockAndState().getState(),
            reusedBuilderKeyPair.getPublicKey(),
            envelopeEpoch);
    final CombinedChainDataClient mockedChainDataClient = mock(CombinedChainDataClient.class);
    when(mockedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestStateWithReusedBuilder)));

    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final RespondingEth2Peer customPeer = createSingleBlockPeer(blockWithBuilder, signedEnvelope);
    final HistoricalBatchFetcher builderFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            mockedChainDataClient,
            spec,
            blobSidecarManager,
            customPeer,
            blockWithBuilder.getSlot(),
            blockWithBuilder.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = builderFetcher.run();
    customPeer.completePendingRequests();
    assertThat(future).isCompletedWithValue(blockWithBuilder);

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final BLSPublicKey proposerPubKey =
        spec.getValidatorPubKey(
                bestStateWithReusedBuilder, blockWithBuilder.getMessage().getProposerIndex())
            .orElseThrow();
    assertThat(captured.publicKeys()).containsExactly(List.of(proposerPubKey));
    assertThat(captured.publicKeys())
        .doesNotContain(
            List.of(reusedBuilderKeyPair.getPublicKey()),
            List.of(originalBuilderKeyPair.getPublicKey()));
    assertThat(captured.signatures()).containsExactly(blockWithBuilder.getSignature());
    assertThat(captured.signatures()).doesNotContain(signedEnvelope.getSignature());

    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(
            spec.atSlot(blockWithBuilder.getSlot()).getSchemaDefinitions());
    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactly(blockWithBuilder);
    assertThat(blindedExecutionPayloadsCaptor.getValue())
        .containsExactlyEntriesOf(
            Map.of(blockWithBuilder.getRoot(), signedEnvelope.blind(schemaDefinitions)));
  }

  @TestTemplate
  public void run_skipsSignatureVerificationForInvalidBuilderIndex() {
    final BLSKeyPair registeredBuilderKeyPair = BLSTestUtil.randomKeyPair(1234);
    final BLSKeyPair arbitraryKeyPair = BLSTestUtil.randomKeyPair(7777);
    final SignedBeaconBlock originalBlock = chainBuilder.getBlockAtSlot(10);

    final BeaconState bestStateWithBuilder =
        stateWithBuilder(
            chainBuilder.getLatestBlockAndState().getState(),
            registeredBuilderKeyPair.getPublicKey(),
            UInt64.ZERO);
    final UInt64 invalidBuilderIndex =
        UInt64.valueOf(BeaconStateGloas.required(bestStateWithBuilder).getBuilders().size());

    final SignedBeaconBlock blockWithBuilder = withBuilderIndex(originalBlock, invalidBuilderIndex);
    final SignedExecutionPayloadEnvelope signedEnvelope =
        createSignedEnvelopeForBlock(
            chainBuilder.getExecutionPayload(originalBlock.getRoot()).orElseThrow(),
            blockWithBuilder,
            invalidBuilderIndex,
            arbitraryKeyPair);

    final CombinedChainDataClient mockedChainDataClient = mock(CombinedChainDataClient.class);
    when(mockedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestStateWithBuilder)));

    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final RespondingEth2Peer customPeer = createSingleBlockPeer(blockWithBuilder, signedEnvelope);
    final HistoricalBatchFetcher builderFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            mockedChainDataClient,
            spec,
            blobSidecarManager,
            customPeer,
            blockWithBuilder.getSlot(),
            blockWithBuilder.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = builderFetcher.run();
    customPeer.completePendingRequests();
    assertThat(future).isCompletedWithValue(blockWithBuilder);

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    final BLSPublicKey proposerPubKey =
        spec.getValidatorPubKey(
                bestStateWithBuilder, blockWithBuilder.getMessage().getProposerIndex())
            .orElseThrow();
    assertThat(captured.publicKeys()).containsExactly(List.of(proposerPubKey));
    assertThat(captured.publicKeys())
        .doesNotContain(
            List.of(registeredBuilderKeyPair.getPublicKey()),
            List.of(arbitraryKeyPair.getPublicKey()));
    assertThat(captured.signatures()).containsExactly(blockWithBuilder.getSignature());
    assertThat(captured.signatures()).doesNotContain(signedEnvelope.getSignature());

    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(
            spec.atSlot(blockWithBuilder.getSlot()).getSchemaDefinitions());
    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactly(blockWithBuilder);
    assertThat(blindedExecutionPayloadsCaptor.getValue())
        .containsExactlyEntriesOf(
            Map.of(blockWithBuilder.getRoot(), signedEnvelope.blind(schemaDefinitions)));
  }

  @TestTemplate
  public void run_rejectsInconsistentEnvelopeWhenSignatureVerificationIsSkipped() {
    final BLSKeyPair originalBuilderKeyPair = BLSTestUtil.randomKeyPair(1234);
    final BLSKeyPair reusedBuilderKeyPair = BLSTestUtil.randomKeyPair(9999);
    final UInt64 builderIndex = UInt64.ZERO;
    final SignedBeaconBlock originalBlock = chainBuilder.getBlockAtSlot(10);
    final UInt64 envelopeEpoch = spec.computeEpochAtSlot(originalBlock.getSlot());

    final SignedBeaconBlock blockWithBuilder = withBuilderIndex(originalBlock, builderIndex);
    final SignedExecutionPayloadEnvelope signedEnvelope =
        createSignedEnvelopeForBlock(
            chainBuilder.getExecutionPayload(originalBlock.getRoot()).orElseThrow(),
            blockWithBuilder,
            builderIndex,
            originalBuilderKeyPair);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(
            spec.atSlot(blockWithBuilder.getSlot()).getSchemaDefinitions());
    final ExecutionPayloadEnvelope originalEnvelopeMessage = signedEnvelope.getMessage();
    final Bytes32 tamperedParentBeaconBlockRoot = blockWithBuilder.getParentRoot().not();
    final ExecutionPayloadEnvelope envelopeWithTamperedParentRoot =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                originalEnvelopeMessage.getPayload(),
                originalEnvelopeMessage.getExecutionRequests(),
                originalEnvelopeMessage.getBuilderIndex(),
                originalEnvelopeMessage.getBeaconBlockRoot(),
                tamperedParentBeaconBlockRoot);
    // Recompute blockHash so processExecutionPayload passes EIP-4788 block hash validation
    // and importBatch reaches envelope consistency validation after skipping signature verification
    final Bytes32 recomputedBlockHash =
        spec.computeExecutionPayloadBlockHash(envelopeWithTamperedParentRoot);
    final ExecutionPayloadEnvelope tamperedEnvelopeMessage =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                copyPayloadWithBlockHash(originalEnvelopeMessage.getPayload(), recomputedBlockHash),
                originalEnvelopeMessage.getExecutionRequests(),
                originalEnvelopeMessage.getBuilderIndex(),
                originalEnvelopeMessage.getBeaconBlockRoot(),
                tamperedParentBeaconBlockRoot);
    final SignedExecutionPayloadEnvelope tamperedEnvelope =
        schemaDefinitions
            .getSignedExecutionPayloadEnvelopeSchema()
            .create(tamperedEnvelopeMessage, signedEnvelope.getSignature());

    final BeaconState bestStateWithReusedBuilder =
        stateWithBuilder(
            chainBuilder.getLatestBlockAndState().getState(),
            reusedBuilderKeyPair.getPublicKey(),
            envelopeEpoch);
    final CombinedChainDataClient mockedChainDataClient = mock(CombinedChainDataClient.class);
    when(mockedChainDataClient.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestStateWithReusedBuilder)));

    final AsyncBLSSignatureVerifier realVerifier =
        spy(AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final RespondingEth2Peer customPeer = createSingleBlockPeer(blockWithBuilder, tamperedEnvelope);
    final HistoricalBatchFetcher builderFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            realVerifier,
            mockedChainDataClient,
            spec,
            blobSidecarManager,
            customPeer,
            blockWithBuilder.getSlot(),
            blockWithBuilder.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = builderFetcher.run();
    customPeer.completePendingRequests();

    assertThat(future)
        .isCompletedExceptionally()
        .failsWithin(Duration.ZERO)
        .withThrowableThat()
        .withRootCauseInstanceOf(IllegalArgumentException.class)
        .withMessageContaining("parent beacon block root")
        .withMessageContaining(blockWithBuilder.getRoot().toHexString());

    final VerificationBatch captured = captureSingleVerificationBatch(realVerifier);
    assertThat(captured.signatures()).containsExactly(blockWithBuilder.getSignature());
    verify(storageUpdateChannel, never()).onFinalizedBlocks(any(), any(), any(), any());
  }

  @TestTemplate
  public void processExecutionPayload_throwsWhenPayloadBlockHashDoesNotMatchComputedHash() {
    final SignedExecutionPayloadEnvelope original =
        chainBuilder.getExecutionPayloadAtSlot(UInt64.valueOf(15)).orElseThrow();
    final ExecutionPayloadEnvelope originalEnvelope = original.getMessage();
    final ExecutionPayload tamperedPayload =
        copyPayloadWithStateRoot(
            originalEnvelope.getPayload(), originalEnvelope.getPayload().getStateRoot().not());
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(
            spec.atSlot(originalEnvelope.getSlot()).getSchemaDefinitions());
    final ExecutionPayloadEnvelope tamperedEnvelope =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                tamperedPayload,
                originalEnvelope.getExecutionRequests(),
                originalEnvelope.getBuilderIndex(),
                originalEnvelope.getBeaconBlockRoot(),
                originalEnvelope.getParentBeaconBlockRoot());
    final SignedExecutionPayloadEnvelope signedTamperedEnvelope =
        schemaDefinitions
            .getSignedExecutionPayloadEnvelopeSchema()
            .create(tamperedEnvelope, original.getSignature());

    assertThatThrownBy(() -> fetcher.processExecutionPayload(signedTamperedEnvelope))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Execution payload block hash mismatch")
        .hasMessageContaining(originalEnvelope.getBeaconBlockRoot().toHexString());
  }

  @TestTemplate
  public void validateExecutionPayloadEnvelopesPresence_throwsWhenDeliveredEnvelopeIsMissing() {
    final SignedBeaconBlock withheldBlock = chainBuilder.getBlockAtSlot(15);

    chainBuilder
        .streamExecutionPayloads(10, 20)
        .filter(envelope -> !envelope.getBeaconBlockRoot().equals(withheldBlock.getRoot()))
        .forEach(fetcher::processExecutionPayload);

    assertThatThrownBy(() -> fetcher.validateExecutionPayloadEnvelopesPresence(blockBatch))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Missing execution payload envelope")
        .hasMessageContaining(withheldBlock.getRoot().toHexString());
  }

  @TestTemplate
  public void
      validateExecutionPayloadEnvelopesPresence_handlesUnorderedBlocksWhenDeliveredEnvelopeIsMissing() {
    final SignedBeaconBlock withheldBlock = chainBuilder.getBlockAtSlot(15);

    chainBuilder
        .streamExecutionPayloads(10, 20)
        .filter(envelope -> !envelope.getBeaconBlockRoot().equals(withheldBlock.getRoot()))
        .forEach(fetcher::processExecutionPayload);

    final List<SignedBeaconBlock> unorderedBlockBatch = new ArrayList<>(blockBatch);
    Collections.reverse(unorderedBlockBatch);

    assertThatThrownBy(() -> fetcher.validateExecutionPayloadEnvelopesPresence(unorderedBlockBatch))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Missing execution payload envelope")
        .hasMessageContaining(withheldBlock.getRoot().toHexString());
  }

  @TestTemplate
  public void
      validateExecutionPayloadEnvelopesPresence_throwsWhenLastBlockEnvelopeIsMissingAndNextBlockDeliveredIt() {
    chainBuilder.generateBlockAtSlot(21);
    final SignedBeaconBlock successor = chainBuilder.getBlockAtSlot(21);
    final HistoricalBatchFetcher fetcherWithSuccessor =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            signatureVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            peer,
            lastBlockInBatch.getSlot(),
            lastBlockInBatch.getRoot(),
            UInt64.valueOf(blockBatch.size()),
            Optional.of(successor),
            maxRequests);

    // Withhold only the envelope for the last block in the batch, so the loop inside the batch
    // cannot catch it
    chainBuilder
        .streamExecutionPayloads(10, 20)
        .filter(envelope -> !envelope.getBeaconBlockRoot().equals(lastBlockInBatch.getRoot()))
        .forEach(fetcherWithSuccessor::processExecutionPayload);

    assertThatThrownBy(
            () -> fetcherWithSuccessor.validateExecutionPayloadEnvelopesPresence(blockBatch))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Missing execution payload envelope")
        .hasMessageContaining(lastBlockInBatch.getRoot().toHexString());
  }

  @TestTemplate
  public void validateExecutionPayloadEnvelope_acceptsMatchingEnvelope() {
    final SignedBeaconBlock block = chainBuilder.getBlockAtSlot(15);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(block.getSlot()).getSchemaDefinitions());
    final SignedBlindedExecutionPayloadEnvelope blindedEnvelope =
        chainBuilder.getExecutionPayload(block.getRoot()).orElseThrow().blind(schemaDefinitions);

    fetcher.validateExecutionPayloadEnvelope(blindedEnvelope, block);
  }

  @TestTemplate
  public void validateExecutionPayloadEnvelope_throwsWhenPayloadHeaderDoesNotMatchBid() {
    final SignedBeaconBlock block = chainBuilder.getBlockAtSlot(16);
    final SignedBeaconBlock otherBlock = chainBuilder.getBlockAtSlot(15);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(block.getSlot()).getSchemaDefinitions());
    final SignedBlindedExecutionPayloadEnvelope originalBlindedEnvelope =
        chainBuilder
            .getExecutionPayload(otherBlock.getRoot())
            .orElseThrow()
            .blind(schemaDefinitions);
    final ExecutionPayloadHeader targetSlotPayloadHeader =
        copyPayloadHeaderWithSlot(
            schemaDefinitions,
            originalBlindedEnvelope.getMessage().getPayloadHeader(),
            block.getSlot());
    final ExecutionPayloadBid blockBid = getExecutionPayloadBid(block);
    final BlindedExecutionPayloadEnvelope tamperedEnvelope =
        schemaDefinitions
            .getBlindedExecutionPayloadEnvelopeSchema()
            .create(
                targetSlotPayloadHeader,
                originalBlindedEnvelope.getMessage().getExecutionRequests(),
                blockBid.getBuilderIndex(),
                block.getRoot(),
                block.getParentRoot());
    final SignedBlindedExecutionPayloadEnvelope signedTampered =
        schemaDefinitions
            .getSignedBlindedExecutionPayloadEnvelopeSchema()
            .create(tamperedEnvelope, originalBlindedEnvelope.getSignature());

    assertThatThrownBy(() -> fetcher.validateExecutionPayloadEnvelope(signedTampered, block))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("parent block hash")
        .hasMessageContaining(block.getRoot().toHexString());
  }

  @TestTemplate
  public void validateExecutionPayloadEnvelope_throwsWhenParentBeaconBlockRootDoesNotMatchBlock() {
    final SignedBeaconBlock block = chainBuilder.getBlockAtSlot(15);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(block.getSlot()).getSchemaDefinitions());
    final SignedBlindedExecutionPayloadEnvelope original =
        chainBuilder.getExecutionPayload(block.getRoot()).orElseThrow().blind(schemaDefinitions);
    final BlindedExecutionPayloadEnvelope tamperedEnvelope =
        schemaDefinitions
            .getBlindedExecutionPayloadEnvelopeSchema()
            .create(
                original.getMessage().getPayloadHeader(),
                original.getMessage().getExecutionRequests(),
                original.getMessage().getBuilderIndex(),
                block.getRoot(),
                block.getParentRoot().not());
    final SignedBlindedExecutionPayloadEnvelope signedTampered =
        schemaDefinitions
            .getSignedBlindedExecutionPayloadEnvelopeSchema()
            .create(tamperedEnvelope, original.getSignature());

    assertThatThrownBy(() -> fetcher.validateExecutionPayloadEnvelope(signedTampered, block))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("parent beacon block root")
        .hasMessageContaining(block.getRoot().toHexString());
  }

  @TestTemplate
  public void run_dropsEnvelopeOfLastBlockWhenSuccessorBuiltOnEmptyParent() {
    // built on a fork, so the peer serving this chain does not return the successor's envelope
    final ChainBuilder successorChain = chainBuilder.fork();
    final UInt64 successorSlot = UInt64.valueOf(21);
    successorChain.generateBlockAtSlot(
        successorSlot, successorChain.createBlockOptionsBuildingOnEmptyParent(successorSlot));
    final SignedBeaconBlock successor = successorChain.getBlockAtSlot(successorSlot);
    // the envelope of the last block is still served, but the chain did not build on it
    assertThat(expectedBlindedPayloads).containsKey(lastBlockInBatch.getRoot());
    fetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            signatureVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            peer,
            lastBlockInBatch.getSlot(),
            lastBlockInBatch.getRoot(),
            UInt64.valueOf(blockBatch.size()),
            Optional.of(successor),
            maxRequests);

    final SafeFuture<SignedBeaconBlock> future = fetcher.run();
    peer.completePendingRequests();

    assertThat(future).isCompletedWithValue(firstBlockInBatch);
    verify(storageUpdateChannel)
        .onFinalizedBlocks(
            blockCaptor.capture(), any(), blindedExecutionPayloadsCaptor.capture(), any());
    assertThat(blockCaptor.getValue()).containsExactlyElementsOf(blockBatch);
    final Map<Bytes32, SignedBlindedExecutionPayloadEnvelope> expectedWithoutLast =
        new HashMap<>(expectedBlindedPayloads);
    expectedWithoutLast.remove(lastBlockInBatch.getRoot());
    assertThat(blindedExecutionPayloadsCaptor.getValue()).isEqualTo(expectedWithoutLast);
  }

  private ExecutionPayloadBid getExecutionPayloadBid(final SignedBeaconBlock block) {
    return block
        .getMessage()
        .getBody()
        .toVersionGloas()
        .orElseThrow()
        .getSignedExecutionPayloadBid()
        .getMessage();
  }

  private ExecutionPayload copyPayloadWithStateRoot(
      final ExecutionPayload payload, final Bytes32 stateRoot) {
    return copyPayload(payload, stateRoot, payload.getBlockHash());
  }

  private ExecutionPayload copyPayloadWithBlockHash(
      final ExecutionPayload payload, final Bytes32 blockHash) {
    return copyPayload(payload, payload.getStateRoot(), blockHash);
  }

  private ExecutionPayload copyPayload(
      final ExecutionPayload payload, final Bytes32 stateRoot, final Bytes32 blockHash) {
    final ExecutionPayloadGloas gloasPayload = ExecutionPayloadGloas.required(payload);
    return gloasPayload
        .getSchema()
        .createExecutionPayload(
            builder ->
                builder
                    .parentHash(gloasPayload.getParentHash())
                    .feeRecipient(gloasPayload.getFeeRecipient())
                    .stateRoot(stateRoot)
                    .receiptsRoot(gloasPayload.getReceiptsRoot())
                    .logsBloom(gloasPayload.getLogsBloom())
                    .prevRandao(gloasPayload.getPrevRandao())
                    .blockNumber(gloasPayload.getBlockNumber())
                    .gasLimit(gloasPayload.getGasLimit())
                    .gasUsed(gloasPayload.getGasUsed())
                    .timestamp(gloasPayload.getTimestamp())
                    .extraData(gloasPayload.getExtraData())
                    .baseFeePerGas(gloasPayload.getBaseFeePerGas())
                    .blockHash(blockHash)
                    .transactions(
                        gloasPayload.getTransactions().stream().map(Transaction::getBytes).toList())
                    .withdrawals(gloasPayload.getWithdrawals()::asList)
                    .blobGasUsed(gloasPayload::getBlobGasUsed)
                    .excessBlobGas(gloasPayload::getExcessBlobGas)
                    .blockAccessList(() -> gloasPayload.getBlockAccessList().getBytes())
                    .slotNumber(gloasPayload::getSlotNumber));
  }

  private ExecutionPayloadHeader copyPayloadHeaderWithSlot(
      final SchemaDefinitionsGloas schemaDefinitions,
      final ExecutionPayloadHeader payloadHeader,
      final UInt64 slot) {
    final ExecutionPayloadHeaderGloas gloasPayloadHeader =
        ExecutionPayloadHeaderGloas.required(payloadHeader);
    return schemaDefinitions
        .getExecutionPayloadHeaderSchema()
        .createExecutionPayloadHeader(
            builder ->
                builder
                    .parentHash(gloasPayloadHeader.getParentHash())
                    .feeRecipient(gloasPayloadHeader.getFeeRecipient())
                    .stateRoot(gloasPayloadHeader.getStateRoot())
                    .receiptsRoot(gloasPayloadHeader.getReceiptsRoot())
                    .logsBloom(gloasPayloadHeader.getLogsBloom())
                    .prevRandao(gloasPayloadHeader.getPrevRandao())
                    .blockNumber(gloasPayloadHeader.getBlockNumber())
                    .gasLimit(gloasPayloadHeader.getGasLimit())
                    .gasUsed(gloasPayloadHeader.getGasUsed())
                    .timestamp(gloasPayloadHeader.getTimestamp())
                    .extraData(gloasPayloadHeader.getExtraData())
                    .baseFeePerGas(gloasPayloadHeader.getBaseFeePerGas())
                    .blockHash(gloasPayloadHeader.getBlockHash())
                    .transactionsRoot(gloasPayloadHeader.getTransactionsRoot())
                    .withdrawalsRoot(gloasPayloadHeader::getWithdrawalsRoot)
                    .blobGasUsed(gloasPayloadHeader::getBlobGasUsed)
                    .excessBlobGas(gloasPayloadHeader::getExcessBlobGas)
                    .blockAccessListRoot(gloasPayloadHeader::getBlockAccessListRoot)
                    .slotNumber(() -> slot));
  }

  private record VerificationBatch(
      List<List<BLSPublicKey>> publicKeys,
      List<Bytes> signingRoots,
      List<BLSSignature> signatures) {}

  @SuppressWarnings("unchecked")
  private VerificationBatch captureSingleVerificationBatch(
      final AsyncBLSSignatureVerifier verifier) {
    final ArgumentCaptor<List<List<BLSPublicKey>>> publicKeysCaptor =
        ArgumentCaptor.forClass(List.class);
    final ArgumentCaptor<List<Bytes>> signingRootsCaptor = ArgumentCaptor.forClass(List.class);
    final ArgumentCaptor<List<BLSSignature>> signaturesCaptor = ArgumentCaptor.forClass(List.class);
    verify(verifier, times(1))
        .verify(
            publicKeysCaptor.capture(), signingRootsCaptor.capture(), signaturesCaptor.capture());
    return new VerificationBatch(
        publicKeysCaptor.getValue(), signingRootsCaptor.getValue(), signaturesCaptor.getValue());
  }

  private RespondingEth2Peer createSingleBlockPeer(
      final SignedBeaconBlock block, final SignedExecutionPayloadEnvelope envelope) {
    final RespondingEth2Peer spiedPeer = spy(peer);
    doAnswer(
            invocation -> {
              final RpcResponseListener<SignedBeaconBlock> listener = invocation.getArgument(2);
              return listener.onResponse(block).toVoid();
            })
        .when(spiedPeer)
        .requestBlocksByRange(any(), any(), any());
    doAnswer(
            invocation -> {
              final RpcResponseListener<SignedExecutionPayloadEnvelope> listener =
                  invocation.getArgument(2);
              return listener.onResponse(envelope).toVoid();
            })
        .when(spiedPeer)
        .requestExecutionPayloadEnvelopesByRange(any(), any(), any());
    return spiedPeer;
  }

  private SignedBeaconBlock withBuilderIndex(
      final SignedBeaconBlock originalBlock, final UInt64 builderIndex) {
    final UInt64 slot = originalBlock.getSlot();
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
    final BeaconBlock originalMessage = originalBlock.getMessage();
    final BeaconBlockBodyGloas originalBody =
        BeaconBlockBodyGloas.required(originalMessage.getBody());
    final SignedExecutionPayloadBid originalSignedBid = originalBody.getSignedExecutionPayloadBid();
    final ExecutionPayloadBid originalBid = originalSignedBid.getMessage();
    final ExecutionPayloadBid updatedBid =
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .create(
                originalBid.getParentBlockHash(),
                originalBid.getParentBlockRoot(),
                originalBid.getBlockHash(),
                originalBid.getPrevRandao(),
                originalBid.getFeeRecipient(),
                originalBid.getGasLimit(),
                builderIndex,
                originalBid.getSlot(),
                originalBid.getValue(),
                originalBid.getExecutionPayment(),
                originalBid.getBlobKzgCommitments(),
                originalBid.getExecutionRequestsRoot());
    final SignedExecutionPayloadBid updatedSignedBid =
        schemaDefinitions
            .getSignedExecutionPayloadBidSchema()
            .create(updatedBid, originalSignedBid.getSignature());
    final BeaconBlockBodyGloas updatedBody =
        BeaconBlockBodyGloas.required(
            schemaDefinitions
                .getBeaconBlockBodySchema()
                .createBlockBody(
                    builder -> {
                      builder
                          .randaoReveal(originalBody.getRandaoReveal())
                          .eth1Data(originalBody.getEth1Data())
                          .graffiti(originalBody.getGraffiti())
                          .proposerSlashings(originalBody.getProposerSlashings())
                          .attesterSlashings(originalBody.getAttesterSlashings())
                          .attestations(originalBody.getAttestations())
                          .deposits(originalBody.getDeposits())
                          .voluntaryExits(originalBody.getVoluntaryExits())
                          .syncAggregate(originalBody.getSyncAggregate())
                          .blsToExecutionChanges(originalBody.getBlsToExecutionChanges())
                          .signedExecutionPayloadBid(updatedSignedBid)
                          .payloadAttestations(originalBody.getPayloadAttestations())
                          .parentExecutionRequests(originalBody.getParentExecutionRequests());
                      return SafeFuture.COMPLETE;
                    })
                .join());
    final BeaconBlock updatedBlock =
        schemaDefinitions
            .getBeaconBlockSchema()
            .create(
                slot,
                originalMessage.getProposerIndex(),
                originalMessage.getParentRoot(),
                originalMessage.getStateRoot(),
                updatedBody);
    final ForkInfo forkInfo =
        new ForkInfo(
            spec.fork(spec.computeEpochAtSlot(slot)),
            chainBuilder
                .getLatestBlockAndState()
                .getState()
                .getForkInfo()
                .getGenesisValidatorsRoot());
    final BLSSignature blockSignature =
        chainBuilder
            .getSigner(originalMessage.getProposerIndex().intValue())
            .signBlock(updatedBlock, forkInfo)
            .join();
    return SignedBeaconBlock.create(spec, updatedBlock, blockSignature);
  }

  private SignedExecutionPayloadEnvelope createSignedEnvelopeForBlock(
      final SignedExecutionPayloadEnvelope originalEnvelope,
      final SignedBeaconBlock block,
      final UInt64 builderIndex,
      final BLSKeyPair signerKeyPair) {
    final UInt64 slot = block.getSlot();
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
    final ExecutionPayloadEnvelope envelopeMessage =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                originalEnvelope.getMessage().getPayload(),
                originalEnvelope.getMessage().getExecutionRequests(),
                builderIndex,
                block.getRoot(),
                block.getParentRoot());
    final ForkInfo forkInfo =
        new ForkInfo(
            spec.fork(spec.computeEpochAtSlot(slot)),
            chainBuilder
                .getLatestBlockAndState()
                .getState()
                .getForkInfo()
                .getGenesisValidatorsRoot());
    final Signer builderSigner = new LocalSigner(spec, signerKeyPair, SyncAsyncRunner.SYNC_RUNNER);
    final BLSSignature signature =
        builderSigner.signExecutionPayloadEnvelope(envelopeMessage, forkInfo).join();
    return schemaDefinitions
        .getSignedExecutionPayloadEnvelopeSchema()
        .create(envelopeMessage, signature);
  }

  private BeaconState stateWithBuilder(
      final BeaconState baseState, final BLSPublicKey builderPubKey, final UInt64 depositEpoch) {
    return baseState
        .toVersionGloas()
        .orElseThrow()
        .updatedGloas(
            mutableState ->
                mutableState
                    .getBuilders()
                    .append(
                        new BuilderGloas(
                            builderPubKey,
                            0,
                            Eth1Address.ZERO,
                            UInt64.ONE,
                            depositEpoch,
                            FAR_FUTURE_EPOCH)));
  }
}
