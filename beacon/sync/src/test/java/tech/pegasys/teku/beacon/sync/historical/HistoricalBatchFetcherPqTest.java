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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.RespondingEth2Peer;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.statetransition.blobs.BlobSidecarManager;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/**
 * Backfilled PQ blocks and envelopes carry XMSS signatures (verify_block_signature,
 * verify_backfilled_execution_payload_envelope_signature).
 */
class HistoricalBatchFetcherPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final AsyncBLSSignatureVerifier signatureVerifier = mock(AsyncBLSSignatureVerifier.class);
  private final BlobSidecarManager blobSidecarManager = mock(BlobSidecarManager.class);
  private final StorageUpdateChannel storageUpdateChannel = mock(StorageUpdateChannel.class);
  private final ChainBuilder chainBuilder = ChainBuilder.create(spec);

  @SuppressWarnings("unchecked")
  private final ArgumentCaptor<Collection<SignedBeaconBlock>> blockCaptor =
      ArgumentCaptor.forClass(Collection.class);

  @SuppressWarnings("unchecked")
  private final ArgumentCaptor<Map<Bytes32, SignedBlindedExecutionPayloadEnvelope>> envelopeCaptor =
      ArgumentCaptor.forClass(Map.class);

  private List<SignedBeaconBlock> blockBatch;
  private CombinedChainDataClient chainDataClient;
  private RespondingEth2Peer peer;
  private HistoricalBatchFetcher fetcher;

  @BeforeEach
  void setUp() {
    final StorageSystem storageSystem =
        InMemoryStorageSystemBuilder.create().specProvider(spec).build();
    storageSystem.chainUpdater().initializeGenesis();
    when(blobSidecarManager.isAvailabilityRequiredAtSlot(any())).thenReturn(false);
    when(storageUpdateChannel.onFinalizedBlocks(any(), any(), any(), any()))
        .thenReturn(SafeFuture.COMPLETE);

    chainBuilder.generateGenesis();
    chainBuilder.generateBlocksUpToSlot(10);
    blockBatch =
        chainBuilder.streamBlocksAndStates(5, 10).map(SignedBlockAndState::getBlock).toList();
    final SignedBeaconBlock lastBlockInBatch = blockBatch.getLast();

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
            5);
  }

  @Test
  void importsBlocksSignedWithTheirProposersXmssKeys() {
    assertThat(blockBatch).allMatch(SignedBeaconBlock::isXmssSigned);

    final SafeFuture<SignedBeaconBlock> future = fetcher.run();
    peer.completePendingRequests();

    assertThat(future).isCompletedWithValue(blockBatch.getFirst());
    verify(storageUpdateChannel).onFinalizedBlocks(blockCaptor.capture(), any(), any(), any());
    assertThat(blockCaptor.getValue()).containsExactlyElementsOf(blockBatch);
    verifyNoInteractions(signatureVerifier);
  }

  @Test
  void failsWhenABlockIsSignedWithAnotherKey() {
    peer.setBlockRequestFilter(
        blocks ->
            blocks.stream()
                .map(block -> block.getSlot().equals(UInt64.valueOf(7)) ? resign(block) : block)
                .toList());

    final SafeFuture<SignedBeaconBlock> future = fetcher.run();
    peer.completePendingRequests();

    assertThat(future)
        .failsWithin(Duration.ZERO)
        .withThrowableThat()
        .withRootCauseInstanceOf(IllegalArgumentException.class)
        .withMessageContaining("Batch signature verification failed");
  }

  @Test
  void importsEnvelopesSignedWithXmss() {
    final List<SignedExecutionPayloadEnvelope> envelopes =
        chainBuilder.streamExecutionPayloads(5, 10).toList();
    assertThat(envelopes).isNotEmpty().allMatch(SignedExecutionPayloadEnvelope::isXmssSigned);

    final SafeFuture<SignedBeaconBlock> future = fetcher.run();
    peer.completePendingRequests();

    assertThat(future).isCompletedWithValue(blockBatch.getFirst());
    verify(storageUpdateChannel).onFinalizedBlocks(any(), any(), envelopeCaptor.capture(), any());
    assertThat(envelopeCaptor.getValue()).hasSize(envelopes.size());
    verifyNoInteractions(signatureVerifier);
  }

  @Test
  void failsWhenAnEnvelopeIsSignedWithAnotherKey() {
    final SignedBeaconBlock block = chainBuilder.getBlockAtSlot(7);
    final SignedExecutionPayloadEnvelope envelope =
        chainBuilder.getExecutionPayload(block.getRoot()).orElseThrow();
    final RespondingEth2Peer tamperedPeer = spy(peer);
    doAnswer(
            invocation -> {
              final RpcResponseListener<SignedBeaconBlock> listener = invocation.getArgument(2);
              return listener.onResponse(block).toVoid();
            })
        .when(tamperedPeer)
        .requestBlocksByRange(any(), any(), any());
    doAnswer(
            invocation -> {
              final RpcResponseListener<SignedExecutionPayloadEnvelope> listener =
                  invocation.getArgument(2);
              return listener.onResponse(resign(envelope)).toVoid();
            })
        .when(tamperedPeer)
        .requestExecutionPayloadEnvelopesByRange(any(), any(), any());
    final HistoricalBatchFetcher singleBlockFetcher =
        new HistoricalBatchFetcher(
            storageUpdateChannel,
            signatureVerifier,
            chainDataClient,
            spec,
            blobSidecarManager,
            tamperedPeer,
            block.getSlot(),
            block.getRoot(),
            UInt64.ONE,
            Optional.empty(),
            5);

    final SafeFuture<SignedBeaconBlock> future = singleBlockFetcher.run();
    tamperedPeer.completePendingRequests();

    assertThat(future)
        .failsWithin(Duration.ZERO)
        .withThrowableThat()
        .withRootCauseInstanceOf(IllegalArgumentException.class)
        .withMessageContaining("Batch signature verification failed");
    verify(storageUpdateChannel, never()).onFinalizedBlocks(any(), any(), any(), any());
  }

  private SignedExecutionPayloadEnvelope resign(final SignedExecutionPayloadEnvelope envelope) {
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignExecutionPayloadEnvelope(
                envelope.getMessage(),
                chainBuilder.getLatestBlockAndState().getState().getForkInfo());
    final int proposerIndex =
        chainBuilder.getBlockAtSlot(envelope.getSlot()).getProposerIndex().intValue();
    return SchemaDefinitionsGloas.required(spec.atSlot(envelope.getSlot()).getSchemaDefinitions())
        .getSignedExecutionPayloadEnvelopeSchema()
        .create(envelope.getMessage(), PqTestKeys.sign(proposerIndex + 1, signingRoot));
  }

  private SignedBeaconBlock resign(final SignedBeaconBlock block) {
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignBlock(
                block.getMessage(), chainBuilder.getLatestBlockAndState().getState().getForkInfo());
    return spec.atSlot(block.getSlot())
        .getSchemaDefinitions()
        .getSignedBeaconBlockSchema()
        .create(
            block.getMessage(),
            PqTestKeys.sign(block.getProposerIndex().intValue() + 1, signingRoot));
  }
}
