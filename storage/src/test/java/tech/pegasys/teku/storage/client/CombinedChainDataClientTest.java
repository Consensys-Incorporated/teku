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

package tech.pegasys.teku.storage.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.dataproviders.lookup.BlockProvider;
import tech.pegasys.teku.dataproviders.lookup.EarliestBlobSidecarSlotProvider;
import tech.pegasys.teku.dataproviders.lookup.ExecutionPayloadProvider;
import tech.pegasys.teku.dataproviders.lookup.StateAndBlockSummaryProvider;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.async.SyncAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.KZGProof;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientBootstrap;
import tech.pegasys.teku.spec.datastructures.metadata.BlockAndMetaData;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.CommitteeAssignment;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.altair.BeaconStateAltair;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.protoarray.ForkChoiceStrategy;
import tech.pegasys.teku.storage.store.StoreBuilder;
import tech.pegasys.teku.storage.store.UpdatableStore;

/** Note: Most tests should be added to the integration-test directory */
class CombinedChainDataClientTest {
  private final Spec spec = TestSpecFactory.createMinimalDeneb();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final ForkChoiceStrategy forkChoiceStrategy = mock(ForkChoiceStrategy.class);
  private final StorageQueryChannel historicalChainData = mock(StorageQueryChannel.class);
  private final UpdatableStore store = mock(UpdatableStore.class);
  private final CombinedChainDataClient client =
      new CombinedChainDataClient(recentChainData, historicalChainData, spec);
  private final ChainHead chainHead = mock(ChainHead.class);

  final List<SignedBeaconBlock> nonCanonicalBlocks = new ArrayList<>();
  final SignedBeaconBlock firstBlock = dataStructureUtil.randomSignedBeaconBlock(1);
  final SignedBeaconBlock secondBlock = dataStructureUtil.randomSignedBeaconBlock(1);
  final BlobSidecar sidecar = dataStructureUtil.randomBlobSidecar();
  final BlobSidecar sidecar2 = dataStructureUtil.randomBlobSidecar();

  @BeforeEach
  void setUp() {
    when(recentChainData.getForkChoiceStrategy()).thenReturn(Optional.of(forkChoiceStrategy));
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ZERO);
    when(forkChoiceStrategy.isOptimistic(any())).thenReturn(Optional.of(true));
    when(chainHead.isOptimistic()).thenReturn(false);
    when(chainHead.getSlot()).thenReturn(UInt64.valueOf(8428924L));
  }

  @Test
  void getCustodyDataColumnIdentifiers_delegatesRangeAsOneQuery() {
    final UInt64 startSlot = UInt64.valueOf(100);
    final UInt64 endSlot = UInt64.valueOf(1000);
    final SafeFuture<List<DataColumnSlotAndIdentifier>> result = new SafeFuture<>();
    when(historicalChainData.getCustodyDataColumnIdentifiers(startSlot, endSlot))
        .thenReturn(result);

    assertThat(client.getCustodyDataColumnIdentifiers(startSlot, endSlot)).isSameAs(result);

    verify(historicalChainData).getCustodyDataColumnIdentifiers(startSlot, endSlot);
    verify(historicalChainData, never()).getCustodyDataColumnIdentifiers(any());
  }

  @Test
  public void getCommitteesFromStateWithCache_shouldReturnCommitteeAssignments() {
    BeaconState state = dataStructureUtil.randomBeaconState();
    List<CommitteeAssignment> data =
        client.getCommitteesFromState(state, spec.getCurrentEpoch(state));
    assertThat(data.size()).isEqualTo(spec.getSlotsPerEpoch(state.getSlot()));
  }

  @Test
  void getAllBlocksAtSlot_shouldNotFinalizeForkBlockWhenFinalityAdvancesDuringLookup() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final SignedBeaconBlock canonicalBlock = dataStructureUtil.randomSignedBeaconBlock(slot);
    final SignedBeaconBlock forkBlock = dataStructureUtil.randomSignedBeaconBlock(slot);
    final SafeFuture<Optional<SignedBeaconBlock>> pendingForkBlock = new SafeFuture<>();
    when(chainHead.getRoot()).thenReturn(canonicalBlock.getRoot());
    when(forkChoiceStrategy.getAncestor(canonicalBlock.getRoot(), slot))
        .thenReturn(Optional.of(canonicalBlock.getRoot()));
    when(recentChainData.getAllBlockRootsAtSlot(slot))
        .thenReturn(List.of(canonicalBlock.getRoot(), forkBlock.getRoot()));
    when(recentChainData.retrieveSignedBlockByRoot(canonicalBlock.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(canonicalBlock)));
    when(recentChainData.retrieveSignedBlockByRoot(forkBlock.getRoot()))
        .thenReturn(pendingForkBlock);

    final SafeFuture<List<BlockAndMetaData>> result = client.getAllBlocksAtSlot(slot, chainHead);
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);
    pendingForkBlock.complete(Optional.of(forkBlock));

    assertThat(SafeFutureAssert.safeJoin(result))
        .extracting(block -> block.getData().getRoot(), BlockAndMetaData::isFinalized)
        .containsExactly(tuple(canonicalBlock.getRoot(), true), tuple(forkBlock.getRoot(), false));
  }

  @Test
  public void mergeNonCanonicalAndCanonicalBlocks_shouldAddCanonicalBlockIfPresent() {
    nonCanonicalBlocks.add(firstBlock);
    assertThat(
            client
                .mergeNonCanonicalAndCanonicalBlocks(
                    nonCanonicalBlocks, chainHead, Optional.of(secondBlock))
                .stream()
                .map(BlockAndMetaData::getData))
        .containsExactlyInAnyOrder(firstBlock, secondBlock);
  }

  @Test
  public void mergeNonCanonicalAndCanonicalBlocks_shouldReturnNonCanonicalOnly() {
    nonCanonicalBlocks.add(firstBlock);
    nonCanonicalBlocks.add(secondBlock);

    assertThat(
            client
                .mergeNonCanonicalAndCanonicalBlocks(
                    nonCanonicalBlocks, chainHead, Optional.empty())
                .stream()
                .map(BlockAndMetaData::getData))
        .containsExactlyInAnyOrder(firstBlock, secondBlock);
  }

  @Test
  public void mergeNonCanonicalAndCanonicalBlocks_shouldReturnCanonicalOnly() {
    assertThat(
            client
                .mergeNonCanonicalAndCanonicalBlocks(
                    nonCanonicalBlocks, chainHead, Optional.of(secondBlock))
                .stream()
                .map(BlockAndMetaData::getData))
        .containsExactlyInAnyOrder(secondBlock);
  }

  @Test
  void isOptimistic_shouldReturnOptimisticStatusOfKnownBlocks() {
    when(forkChoiceStrategy.isOptimistic(firstBlock.getRoot())).thenReturn(Optional.of(true));
    when(forkChoiceStrategy.isOptimistic(secondBlock.getRoot())).thenReturn(Optional.of(false));

    assertThat(client.isOptimisticBlock(firstBlock.getRoot())).isTrue();
    assertThat(client.isOptimisticBlock(secondBlock.getRoot())).isFalse();
  }

  @Test
  void isOptimistic_shouldReturnOptimisticStatusOfFinalizedBlockForUnknownBlocks() {
    final Checkpoint finalized = dataStructureUtil.randomCheckpoint();
    when(recentChainData.getFinalizedCheckpoint()).thenReturn(Optional.of(finalized));
    when(forkChoiceStrategy.isOptimistic(firstBlock.getRoot())).thenReturn(Optional.empty());
    when(forkChoiceStrategy.isOptimistic(finalized.getRoot())).thenReturn(Optional.of(true));

    assertThat(client.isOptimisticBlock(firstBlock.getRoot())).isTrue();
  }

  @Test
  void getsEarliestAvailableBlobSidecarSlot() {
    when(historicalChainData.getEarliestAvailableBlobSidecarSlot())
        .thenReturn(SafeFuture.completedFuture(Optional.of(UInt64.ONE)));

    final Optional<UInt64> result =
        SafeFutureAssert.safeJoin(client.getEarliestAvailableBlobSidecarSlot());

    assertThat(result).hasValue(UInt64.ONE);
  }

  @Test
  void getStateAtSlotExact_shouldFallBackWhenAnchorStateIsLaterThanRequestedSlot()
      throws Exception {
    final ChainBuilder chain = ChainBuilder.create(spec);
    chain.generateGenesis();
    final UInt64 checkpointSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final SignedBlockAndState block = chain.generateBlockAtSlot(checkpointSlot.minus(1));
    final AnchorPoint anchor =
        AnchorPoint.fromInitialState(spec, spec.processSlots(block.getState(), checkpointSlot));
    final UpdatableStore anchorStore =
        StoreBuilder.create()
            .onDiskStoreData(StoreBuilder.forkChoiceStoreBuilder(spec, anchor, UInt64.ZERO, false))
            .asyncRunner(SyncAsyncRunner.SYNC_RUNNER)
            .metricsSystem(new StubMetricsSystem())
            .specProvider(spec)
            .blockProvider(BlockProvider.NOOP)
            .stateProvider(StateAndBlockSummaryProvider.NOOP)
            .earliestBlobSidecarSlotProvider(EarliestBlobSidecarSlotProvider.NOOP)
            .build();
    when(recentChainData.getStore()).thenReturn(anchorStore);
    when(recentChainData.getBlockRootInEffectBySlot(block.getSlot()))
        .thenReturn(Optional.of(anchor.getRoot()));
    final CombinedChainDataClient clientWithHistoricalState = spy(client);
    doReturn(SafeFuture.completedFuture(Optional.of(block.toUnsigned())))
        .when(clientWithHistoricalState)
        .getBlockAndStateInEffectAtSlot(block.getSlot());

    assertThat(clientWithHistoricalState.getStateAtSlotExact(block.getSlot()))
        .isCompletedWithValue(Optional.of(block.getState()));
    verify(clientWithHistoricalState).getBlockAndStateInEffectAtSlot(block.getSlot());
  }

  @Test
  void getSignedBlockAndStateInEffectAtSlot_shouldLookUpStateOfFinalizedBlockBySlot() {
    final SignedBlockAndState blockAndState = dataStructureUtil.randomSignedBlockAndState(5);
    final UInt64 slot = blockAndState.getSlot().plus(2);
    givenBlockInEffectFromFinalizedStorage(slot, blockAndState.getBlock(), UInt64.valueOf(100));
    when(historicalChainData.getLatestFinalizedStateAtSlot(blockAndState.getSlot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockAndState.getState())));

    assertThat(client.getSignedBlockAndStateInEffectAtSlot(slot))
        .isCompletedWithValue(Optional.of(blockAndState));
    verify(store, never()).retrieveBlockState(any(Bytes32.class));
    verify(historicalChainData, never()).getFinalizedStateByBlockRoot(any());
    verify(historicalChainData, never()).getFinalizedSlotByBlockRoot(any());
  }

  @Test
  void getSignedBlockAndStateInEffectAtSlot_shouldReturnEmptyWhenFinalizedStateIsNotAvailable() {
    final SignedBlockAndState blockAndState = dataStructureUtil.randomSignedBlockAndState(5);
    final UInt64 slot = blockAndState.getSlot().plus(2);
    givenBlockInEffectFromFinalizedStorage(slot, blockAndState.getBlock(), UInt64.valueOf(100));
    when(historicalChainData.getLatestFinalizedStateAtSlot(blockAndState.getSlot()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(client.getSignedBlockAndStateInEffectAtSlot(slot))
        .isCompletedWithValue(Optional.empty());
    verify(store, never()).retrieveBlockState(any(Bytes32.class));
    verify(historicalChainData, never()).getFinalizedStateByBlockRoot(any());
    verify(historicalChainData, never()).getFinalizedSlotByBlockRoot(any());
  }

  @Test
  void getSignedBlockAndStateInEffectAtSlot_shouldUseStoreForLatestFinalizedBlock() {
    final SignedBlockAndState blockAndState = dataStructureUtil.randomSignedBlockAndState(5);
    final UInt64 slot = blockAndState.getSlot().plus(2);
    givenBlockInEffectFromFinalizedStorage(slot, blockAndState.getBlock(), blockAndState.getSlot());
    when(store.retrieveBlockState(blockAndState.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockAndState.getState())));

    assertThat(client.getSignedBlockAndStateInEffectAtSlot(slot))
        .isCompletedWithValue(Optional.of(blockAndState));
    verify(store).retrieveBlockState(blockAndState.getRoot());
    verify(historicalChainData, never()).getLatestFinalizedStateAtSlot(any());
  }

  @Test
  void getSignedBlockAndStateInEffectAtSlot_shouldUseStoreWhenBlockIsAfterLatestFinalizedBlock() {
    final SignedBlockAndState blockAndState = dataStructureUtil.randomSignedBlockAndState(5);
    final UInt64 slot = blockAndState.getSlot().plus(2);
    // The database has recorded a finalization that the store has not caught up with yet
    givenBlockInEffectFromFinalizedStorage(
        slot, blockAndState.getBlock(), blockAndState.getSlot().minus(1));
    when(store.retrieveBlockState(blockAndState.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockAndState.getState())));

    assertThat(client.getSignedBlockAndStateInEffectAtSlot(slot))
        .isCompletedWithValue(Optional.of(blockAndState));
    verify(store).retrieveBlockState(blockAndState.getRoot());
    verify(historicalChainData, never()).getLatestFinalizedStateAtSlot(any());
  }

  @Test
  void getSignedBlockAndStateInEffectAtSlot_shouldUseStoreForRecentBlock() {
    final SignedBlockAndState blockAndState = dataStructureUtil.randomSignedBlockAndState(5);
    final UInt64 slot = blockAndState.getSlot().plus(2);
    when(recentChainData.getStore()).thenReturn(store);
    when(recentChainData.getBlockRootInEffectBySlot(slot))
        .thenReturn(Optional.of(blockAndState.getRoot()));
    when(recentChainData.retrieveSignedBlockByRoot(blockAndState.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockAndState.getBlock())));
    when(store.retrieveBlockState(blockAndState.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockAndState.getState())));

    assertThat(client.getSignedBlockAndStateInEffectAtSlot(slot))
        .isCompletedWithValue(Optional.of(blockAndState));
    verify(store).retrieveBlockState(blockAndState.getRoot());
    verify(historicalChainData, never()).getLatestFinalizedBlockAtSlot(any());
    verify(historicalChainData, never()).getLatestFinalizedStateAtSlot(any());
  }

  private void givenBlockInEffectFromFinalizedStorage(
      final UInt64 slot, final SignedBeaconBlock block, final UInt64 latestFinalizedBlockSlot) {
    when(recentChainData.getStore()).thenReturn(store);
    when(recentChainData.getBlockRootInEffectBySlot(slot)).thenReturn(Optional.empty());
    when(store.getLatestFinalizedBlockSlot()).thenReturn(latestFinalizedBlockSlot);
    when(historicalChainData.getLatestFinalizedBlockAtSlot(slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
  }

  @Test
  void getStateForBlockProduction_retrievesStateUsingSelectedParentRoot() {
    final UInt64 proposalSlot = UInt64.valueOf(2);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final BeaconState state = dataStructureUtil.randomBeaconState(proposalSlot);
    final SlotAndBlockRoot slotAndBlockRoot = new SlotAndBlockRoot(proposalSlot, parentRoot);
    when(recentChainData.getStore()).thenReturn(store);
    when(chainHead.getRoot()).thenReturn(parentRoot);
    when(store.retrieveBlockState(slotAndBlockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(state)));

    final SafeFuture<BeaconState> future =
        client.getStateForBlockProduction(chainHead, proposalSlot);

    SafeFutureAssert.assertThatSafeFuture(future).isCompletedWithValue(state);
    verify(store).retrieveBlockState(slotAndBlockRoot);
    verify(chainHead, never()).getState();
  }

  @Test
  void getsBlobSidecarBySlotAndBlockRootAndBlobIndex() {
    final SlotAndBlockRootAndBlobIndex correctKey =
        new SlotAndBlockRootAndBlobIndex(
            sidecar.getSlot(), sidecar.getBlockRoot(), sidecar.getIndex());
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final SlotAndBlockRootAndBlobIndex incorrectKey =
        new SlotAndBlockRootAndBlobIndex(sidecar.getSlot(), blockRoot, sidecar.getIndex());
    setupGetBlobSidecar(correctKey, sidecar);

    final Optional<BlobSidecar> correctResult =
        SafeFutureAssert.safeJoin(client.getBlobSidecarByKey(correctKey));
    assertThat(correctResult).hasValue(sidecar);

    final Optional<BlobSidecar> incorrectResult =
        SafeFutureAssert.safeJoin(client.getBlobSidecarByKey(incorrectKey));
    assertThat(incorrectResult).isEmpty();
  }

  @Test
  void getBlobSidecars_shouldReturnSidecarsInIndexOrderWhateverOrderIndicesAreRequestedIn() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> sidecars = dataStructureUtil.randomBlobSidecarsForBlock(block);
    final List<UInt64> indices = List.of(UInt64.valueOf(2), UInt64.ZERO);

    when(recentChainData.getBlobSidecars(block.getSlotAndBlockRoot()))
        .thenReturn(Optional.of(sidecars));
    assertThat(
            SafeFutureAssert.safeJoin(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices)))
        .containsExactly(sidecars.get(0), sidecars.get(2));

    // not in memory: read from the database
    when(recentChainData.getBlobSidecars(block.getSlotAndBlockRoot())).thenReturn(Optional.empty());
    when(historicalChainData.getBlobSidecarKeys(block.getSlotAndBlockRoot()))
        .thenReturn(
            SafeFuture.completedFuture(
                sidecars.stream()
                    .map(
                        blobSidecar ->
                            new SlotAndBlockRootAndBlobIndex(
                                blobSidecar.getSlot(),
                                blobSidecar.getBlockRoot(),
                                blobSidecar.getIndex()))
                    .toList()));
    when(historicalChainData.getBlobSidecar(any()))
        .thenAnswer(
            args -> {
              final SlotAndBlockRootAndBlobIndex key = args.getArgument(0);
              return SafeFuture.completedFuture(
                  Optional.of(sidecars.get(key.getBlobIndex().intValue())));
            });
    assertThat(
            SafeFutureAssert.safeJoin(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices)))
        .containsExactly(sidecars.get(0), sidecars.get(2));
  }

  @Test
  void getsBlobSidecarBySlotAndBlobIndex() {
    final SlotAndBlockRootAndBlobIndex key =
        new SlotAndBlockRootAndBlobIndex(
            sidecar.getSlot(), sidecar.getBlockRoot(), sidecar.getIndex());
    setupGetBlobSidecar(key, sidecar);
    setupGetSlotForBlockRoot(sidecar.getBlockRoot(), sidecar.getSlot());
    setupGetRecentlyValidatedBlobSidecar(sidecar2.getBlockRoot(), sidecar2.getIndex(), sidecar2);

    final Optional<BlobSidecar> result =
        SafeFutureAssert.safeJoin(
            client.getBlobSidecarByBlockRootAndIndex(sidecar.getBlockRoot(), sidecar.getIndex()));
    assertThat(result).hasValue(sidecar);

    final Optional<BlobSidecar> result2 =
        SafeFutureAssert.safeJoin(
            client.getBlobSidecarByBlockRootAndIndex(sidecar2.getBlockRoot(), sidecar2.getIndex()));
    assertThat(result2).hasValue(sidecar2);

    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    setupGetSlotForBlockRoot(blockRoot, sidecar.getSlot().plus(1));
    final Optional<BlobSidecar> incorrectResult =
        SafeFutureAssert.safeJoin(
            client.getBlobSidecarByBlockRootAndIndex(blockRoot, sidecar.getIndex()));
    assertThat(incorrectResult).isEmpty();
  }

  @Test
  void getsDataColumnSidecarsBySlotAndBlockRoot() {
    final UInt64 slot = UInt64.valueOf(42);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final DataColumnSlotAndIdentifier firstIdentifier =
        new DataColumnSlotAndIdentifier(slot, blockRoot, UInt64.ZERO);
    final DataColumnSlotAndIdentifier secondIdentifier =
        new DataColumnSlotAndIdentifier(slot, blockRoot, UInt64.ONE);
    final DataColumnSlotAndIdentifier otherBlockIdentifier =
        new DataColumnSlotAndIdentifier(slot, dataStructureUtil.randomBytes32(), UInt64.ZERO);
    final DataColumnSidecar firstSidecar = mock(DataColumnSidecar.class);
    final DataColumnSidecar secondSidecar = mock(DataColumnSidecar.class);

    when(historicalChainData.getDataColumnIdentifiers(slot))
        .thenReturn(
            SafeFuture.completedFuture(
                List.of(firstIdentifier, otherBlockIdentifier, secondIdentifier)));
    when(historicalChainData.getSidecars(List.of(firstIdentifier, secondIdentifier)))
        .thenReturn(SafeFuture.completedFuture(List.of(firstSidecar, secondSidecar)));

    final List<DataColumnSidecar> result =
        SafeFutureAssert.safeJoin(
            client.getDataColumnSidecars(new SlotAndBlockRoot(slot, blockRoot), List.of()));

    assertThat(result).containsExactly(firstSidecar, secondSidecar);
    verify(historicalChainData).getSidecars(List.of(firstIdentifier, secondIdentifier));
    verify(historicalChainData, never()).getSidecar(any());
  }

  @Test
  void getsSelectedDataColumnSidecarsInOneBatchAfterFilteringIdentifiers() {
    final SlotAndBlockRoot block =
        new SlotAndBlockRoot(UInt64.valueOf(42), dataStructureUtil.randomBytes32());
    final List<DataColumnSlotAndIdentifier> identifiers =
        List.of(
            new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), UInt64.ZERO),
            new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), UInt64.ONE));
    final List<DataColumnSidecar> sidecars = List.of(mock(DataColumnSidecar.class));
    when(historicalChainData.getDataColumnIdentifiers(block.getSlot()))
        .thenReturn(SafeFuture.completedFuture(identifiers));
    when(historicalChainData.getSidecars(identifiers))
        .thenReturn(SafeFuture.completedFuture(sidecars));

    assertThat(client.getDataColumnSidecars(block, List.of(UInt64.ONE, UInt64.ZERO, UInt64.ONE)))
        .isCompletedWithValue(sidecars);
    verify(historicalChainData).getSidecars(identifiers);
    verify(historicalChainData).getDataColumnIdentifiers(block.getSlot());
    verify(historicalChainData, never()).getSidecar(any());
  }

  @Test
  void getsNonCanonicalDataColumnSidecarsWhenBlockHasNoCanonicalOnes() {
    final SlotAndBlockRoot block =
        new SlotAndBlockRoot(UInt64.valueOf(42), dataStructureUtil.randomBytes32());
    final DataColumnSlotAndIdentifier requestedIdentifier =
        new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), UInt64.ZERO);
    final DataColumnSlotAndIdentifier otherIndexIdentifier =
        new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), UInt64.ONE);
    final DataColumnSlotAndIdentifier otherBlockIdentifier =
        new DataColumnSlotAndIdentifier(
            block.getSlot(), dataStructureUtil.randomBytes32(), UInt64.ZERO);
    final DataColumnSlotAndIdentifier otherNonCanonicalIdentifier =
        new DataColumnSlotAndIdentifier(
            block.getSlot(), dataStructureUtil.randomBytes32(), UInt64.ZERO);
    final DataColumnSidecar sidecar = mock(DataColumnSidecar.class);
    when(historicalChainData.getDataColumnIdentifiers(block.getSlot()))
        .thenReturn(SafeFuture.completedFuture(List.of(otherBlockIdentifier)));
    when(historicalChainData.getSidecars(List.of()))
        .thenReturn(SafeFuture.completedFuture(List.of()));
    when(historicalChainData.getNonCanonicalDataColumnIdentifiers(block.getSlot()))
        .thenReturn(
            SafeFuture.completedFuture(
                List.of(requestedIdentifier, otherIndexIdentifier, otherNonCanonicalIdentifier)));
    when(historicalChainData.getNonCanonicalSidecar(requestedIdentifier))
        .thenReturn(SafeFuture.completedFuture(Optional.of(sidecar)));

    assertThat(client.getDataColumnSidecars(block, List.of(UInt64.ZERO)))
        .isCompletedWithValue(List.of(sidecar));
  }

  @Test
  void getDataColumnSidecarProofs_returnsStoredProofs() {
    final UInt64 slot = UInt64.valueOf(42);
    final List<List<KZGProof>> proofs =
        List.of(
            List.of(dataStructureUtil.randomKZGProof(), dataStructureUtil.randomKZGProof()),
            List.of(dataStructureUtil.randomKZGProof()));
    when(historicalChainData.getDataColumnSidecarsProofs(slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(proofs)));

    assertThat(SafeFutureAssert.safeJoin(client.getDataColumnSidecarProofs(slot)))
        .isEqualTo(proofs);
  }

  @Test
  void getDataColumnSidecarProofs_returnsEmptyListWhenAbsent() {
    final UInt64 slot = UInt64.valueOf(42);
    when(historicalChainData.getDataColumnSidecarsProofs(slot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(SafeFutureAssert.safeJoin(client.getDataColumnSidecarProofs(slot))).isEmpty();
  }

  @Test
  void getBestFinalizedState_fetchesFinalizedState()
      throws ExecutionException, InterruptedException {
    final Checkpoint finalized = dataStructureUtil.randomCheckpoint(1024);
    when(recentChainData.getStore()).thenReturn(store);
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.valueOf(1024));
    final BeaconState state = dataStructureUtil.randomBeaconState(slot);
    when(store.getFinalizedCheckpoint()).thenReturn(finalized);
    when(recentChainData.getBlockRootInEffectBySlot(any()))
        .thenReturn(Optional.of(state.getLatestBlockHeader().getBodyRoot()));
    when(store.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(state)));

    final SafeFuture<Optional<BeaconState>> maybeFinalizedState = client.getBestFinalizedState();
    // don't care about result, checking we called the right function with the right slot

    assertThat(maybeFinalizedState.get().orElseThrow().getSlot()).isEqualTo(slot);
    verify(recentChainData, times(1)).getBlockRootInEffectBySlot(slot);
  }

  @Test
  void getBestFinalizedState_gracefulIfNotReady() throws ExecutionException, InterruptedException {
    when(recentChainData.getStore()).thenReturn(null);
    final SafeFuture<Optional<BeaconState>> maybeFinalizedState = client.getBestFinalizedState();
    assertThat(maybeFinalizedState.get()).isEmpty();
  }

  @Test
  void getSlotByBlockRoot_shouldReturnSlotFromRecentChainData() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(5);
    when(recentChainData.getSlotForBlockRoot(block.getRoot()))
        .thenReturn(Optional.of(block.getSlot()));

    final Optional<UInt64> result =
        SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(block.getRoot()));

    assertThat(result).hasValue(block.getSlot());
    verify(historicalChainData, never()).getFinalizedSlotByBlockRoot(any());
    verify(historicalChainData, never()).getNonCanonicalBlockByRoot(any());
  }

  @Test
  void isCanonicalBlock_shouldBeTrueForFinalizedBlockNotYetIndexedInStorage() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 headRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);
    when(forkChoiceStrategy.getAncestor(headRoot, slot)).thenReturn(Optional.of(blockRoot));
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(client.isCanonicalBlock(slot, blockRoot, headRoot)).isCompletedWithValue(true);
  }

  @Test
  void isCanonicalBlock_shouldNotWalkForkChoiceForFinalizedBlockIndexedInStorage() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 headRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(slot)));

    assertThat(client.isCanonicalBlock(slot, blockRoot, headRoot)).isCompletedWithValue(true);
    verify(forkChoiceStrategy, never()).getAncestor(any(), any());
  }

  @Test
  void isCanonicalBlock_shouldBeFalseForNonCanonicalBlockAtFinalizedSlot() {
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 headRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);
    when(forkChoiceStrategy.getAncestor(headRoot, slot)).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(client.isCanonicalBlock(slot, blockRoot, headRoot)).isCompletedWithValue(false);
  }

  @Test
  void getSlotByBlockRoot_shouldFallBackToFinalizedSlotLookup() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final UInt64 slot = UInt64.valueOf(42);
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(slot)));

    final Optional<UInt64> result = SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(blockRoot));

    assertThat(result).hasValue(slot);
    verify(historicalChainData, never()).getNonCanonicalBlockByRoot(any());
  }

  @Test
  void getSlotByBlockRoot_shouldFallBackToNonCanonicalBlockWhenEnabled() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(7);
    when(recentChainData.getSlotForBlockRoot(block.getRoot())).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(historicalChainData.getNonCanonicalBlockByRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));

    // by default should skip nonCanonical
    final Optional<UInt64> result =
        SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(block.getRoot()));

    assertThat(result).isEmpty();
    verify(historicalChainData, never()).getNonCanonicalBlockByRoot(any());

    // when disabled, should skip nonCanonical
    final Optional<UInt64> result2 =
        SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(block.getRoot(), false));

    assertThat(result2).isEmpty();
    verify(historicalChainData, never()).getNonCanonicalBlockByRoot(any());

    // when enabled, should return nonCanonical
    final Optional<UInt64> result3 =
        SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(block.getRoot(), true));

    assertThat(result3).hasValue(block.getSlot());
    verify(historicalChainData).getNonCanonicalBlockByRoot(block.getRoot());
  }

  @Test
  void getSlotByBlockRoot_shouldReturnEmptyWhenNotFound() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(historicalChainData.getNonCanonicalBlockByRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    final Optional<UInt64> result = SafeFutureAssert.safeJoin(client.getSlotByBlockRoot(blockRoot));

    assertThat(result).isEmpty();
  }

  @Test
  void getSlotByBlockRoot_fallsBackToRecentlyValidatedSlotWhenNotInForkChoiceOrDb() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final UInt64 slot = UInt64.valueOf(99);
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(recentChainData.getRecentlyValidatedSlotByBlockRoot(blockRoot))
        .thenReturn(Optional.of(slot));

    assertThat(client.getSlotByBlockRoot(blockRoot)).isCompletedWithValue(Optional.of(slot));
  }

  @Test
  void getSlotByBlockRoot_prefersForkChoiceOverRecentlyValidated() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final UInt64 hotSlot = UInt64.valueOf(7);
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.of(hotSlot));

    assertThat(client.getSlotByBlockRoot(blockRoot)).isCompletedWithValue(Optional.of(hotSlot));
    verify(recentChainData, never()).getRecentlyValidatedSlotByBlockRoot(any());
  }

  @Test
  void getSlotByBlockRoot_withNonCanonical_fallsBackToRecentlyValidatedWhenNonCanonicalEmpty() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final UInt64 slot = UInt64.valueOf(123);
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.empty());
    when(historicalChainData.getFinalizedSlotByBlockRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(historicalChainData.getNonCanonicalBlockByRoot(blockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(recentChainData.getRecentlyValidatedSlotByBlockRoot(blockRoot))
        .thenReturn(Optional.of(slot));

    // includeFinalizedNonCanonical=true must remain monotonic with the default overload: when the
    // non-canonical lookup is empty it still falls back to the recently-validated index.
    assertThat(client.getSlotByBlockRoot(blockRoot, true)).isCompletedWithValue(Optional.of(slot));
  }

  private void setupGetBlobSidecar(
      final SlotAndBlockRootAndBlobIndex key, final BlobSidecar result) {
    when(historicalChainData.getBlobSidecar(any()))
        .thenAnswer(
            args -> {
              final SlotAndBlockRootAndBlobIndex argKey = args.getArgument(0);
              if (argKey.equals(key)) {
                return SafeFuture.completedFuture(Optional.of(result));
              } else {
                return SafeFuture.completedFuture(Optional.empty());
              }
            });
  }

  private void setupGetSlotForBlockRoot(final Bytes32 blockRoot, final UInt64 slot) {
    when(recentChainData.getSlotForBlockRoot(any()))
        .thenAnswer(
            args -> {
              final Bytes32 argRoot = args.getArgument(0);
              if (blockRoot.equals(argRoot)) {
                return Optional.of(slot);
              } else {
                return Optional.empty();
              }
            });
  }

  private void setupGetRecentlyValidatedBlobSidecar(
      final Bytes32 blockRoot, final UInt64 index, final BlobSidecar result) {
    when(recentChainData.getRecentlyValidatedBlobSidecar(any(), any()))
        .thenAnswer(
            args -> {
              final Bytes32 blockRootArg = args.getArgument(0);
              final UInt64 indexArg = args.getArgument(1);
              if (blockRootArg.equals(blockRoot) && indexArg.equals(index)) {
                return Optional.of(result);
              } else {
                return Optional.empty();
              }
            });
  }

  @Test
  void getExecutionPayloadsByBlockRoots_shouldServeHotPayloadsAndBatchTheRestThroughProvider() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final DataStructureUtil gloasDataStructureUtil = new DataStructureUtil(gloasSpec);
    final SignedExecutionPayloadEnvelope hotEnvelope =
        gloasDataStructureUtil.randomSignedExecutionPayloadEnvelope(1);
    final SignedExecutionPayloadEnvelope finalizedEnvelope =
        gloasDataStructureUtil.randomSignedExecutionPayloadEnvelope(2);
    final Bytes32 unknownRoot = gloasDataStructureUtil.randomBytes32();

    final List<Set<Bytes32>> providerRequests = new ArrayList<>();
    final ExecutionPayloadProvider executionPayloadProvider =
        roots -> {
          providerRequests.add(roots);
          return SafeFuture.completedFuture(
              Map.of(finalizedEnvelope.getBeaconBlockRoot(), finalizedEnvelope));
        };
    final CombinedChainDataClient clientWithProvider =
        new CombinedChainDataClient(
            recentChainData, historicalChainData, gloasSpec, executionPayloadProvider);
    when(recentChainData.getExecutionPayloadIfAvailable(hotEnvelope.getBeaconBlockRoot()))
        .thenReturn(Optional.of(hotEnvelope));

    final SafeFuture<Map<Bytes32, SignedExecutionPayloadEnvelope>> result =
        clientWithProvider.getExecutionPayloadsByBlockRoots(
            Set.of(
                hotEnvelope.getBeaconBlockRoot(),
                finalizedEnvelope.getBeaconBlockRoot(),
                unknownRoot));

    assertThat(result)
        .isCompletedWithValue(
            Map.of(
                hotEnvelope.getBeaconBlockRoot(),
                hotEnvelope,
                finalizedEnvelope.getBeaconBlockRoot(),
                finalizedEnvelope));
    // The roots not available in the hot store are resolved with a single provider call
    assertThat(providerRequests)
        .containsExactly(Set.of(finalizedEnvelope.getBeaconBlockRoot(), unknownRoot));
  }

  @Test
  void getExecutionPayloadsByBlockRoots_shouldNotQueryProviderWhenAllPayloadsAreHot() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final DataStructureUtil gloasDataStructureUtil = new DataStructureUtil(gloasSpec);
    final SignedExecutionPayloadEnvelope hotEnvelope =
        gloasDataStructureUtil.randomSignedExecutionPayloadEnvelope(1);

    final ExecutionPayloadProvider executionPayloadProvider =
        roots -> {
          throw new AssertionError("Provider should not be queried");
        };
    final CombinedChainDataClient clientWithProvider =
        new CombinedChainDataClient(
            recentChainData, historicalChainData, gloasSpec, executionPayloadProvider);
    when(recentChainData.getExecutionPayloadIfAvailable(hotEnvelope.getBeaconBlockRoot()))
        .thenReturn(Optional.of(hotEnvelope));

    assertThat(
            clientWithProvider.getExecutionPayloadsByBlockRoots(
                Set.of(hotEnvelope.getBeaconBlockRoot())))
        .isCompletedWithValue(Map.of(hotEnvelope.getBeaconBlockRoot(), hotEnvelope));
  }

  @Test
  void getExecutionPayloadsByBlockRoots_shouldReturnEmptyMapForNoRoots() {
    final ExecutionPayloadProvider executionPayloadProvider =
        roots -> {
          throw new AssertionError("Provider should not be queried");
        };
    final CombinedChainDataClient clientWithProvider =
        new CombinedChainDataClient(
            recentChainData, historicalChainData, spec, executionPayloadProvider);

    assertThat(clientWithProvider.getExecutionPayloadsByBlockRoots(Set.of()))
        .isCompletedWithValue(Map.of());
  }

  @Test
  public void getLightClientBootstrap_shouldCreateBootstrapFromStateInMemory() {
    final SignedBlockAndState blockAndState = blockAndPostState();
    final SignedBeaconBlock block = blockAndState.getBlock();
    final BeaconState state = blockAndState.getState();
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getBlockStateIfAvailable(block.getRoot())).thenReturn(Optional.of(state));
    when(recentChainData.retrieveSignedBlockByRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));

    final LightClientBootstrap bootstrap =
        SafeFutureAssert.safeJoin(client.getLightClientBootstrap(block.getRoot())).orElseThrow();

    assertThat(bootstrap.getLightClientHeader().getBeacon())
        .isEqualTo(BeaconBlockHeader.fromState(state));
    assertThat(bootstrap.getCurrentSyncCommittee())
        .isEqualTo(BeaconStateAltair.required(state).getCurrentSyncCommittee());
    verify(historicalChainData, never()).getLightClientBootstrap(any());
  }

  @Test
  public void getLightClientBootstrap_shouldReturnStoredBootstrapWithoutRegeneratingState() {
    final LightClientBootstrap bootstrap =
        dataStructureUtil.randomLightClientBoostrapWithHeaderSlot(UInt64.valueOf(8));
    final Bytes32 blockRoot = bootstrap.getLightClientHeader().getBeacon().getRoot();
    givenStoredBootstrap(blockRoot, bootstrap);

    assertThat(client.getLightClientBootstrap(blockRoot))
        .isCompletedWithValue(Optional.of(bootstrap));
    verify(store, never()).retrieveBlockState(any(Bytes32.class));
  }

  @Test
  public void getLightClientBootstrap_shouldIgnoreStoredBootstrapForDifferentBlock() {
    final LightClientBootstrap bootstrap =
        dataStructureUtil.randomLightClientBoostrapWithHeaderSlot(UInt64.valueOf(8));
    final Bytes32 otherRoot = dataStructureUtil.randomBytes32();
    givenStoredBootstrap(otherRoot, bootstrap);

    when(store.retrieveBlockState(otherRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(historicalChainData.getFinalizedStateByBlockRoot(otherRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(client.getLightClientBootstrap(otherRoot)).isCompletedWithValue(Optional.empty());
  }

  @Test
  public void getLightClientBootstrap_shouldFallBackToFinalizedStateWhenNotStored() {
    final SignedBlockAndState blockAndState = blockAndPostState();
    final SignedBeaconBlock block = blockAndState.getBlock();
    final BeaconState state = blockAndState.getState();
    final AnchorPoint finalized = mock(AnchorPoint.class);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getBlockStateIfAvailable(block.getRoot())).thenReturn(Optional.empty());
    when(store.getLatestFinalized()).thenReturn(finalized);
    when(recentChainData.getSlotForBlockRoot(block.getRoot()))
        .thenReturn(Optional.of(block.getSlot()));
    when(historicalChainData.getLightClientBootstrap(block.getSlot()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(store.retrieveBlockState(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(historicalChainData.getFinalizedStateByBlockRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(state)));
    when(recentChainData.retrieveSignedBlockByRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));

    final LightClientBootstrap bootstrap =
        SafeFutureAssert.safeJoin(client.getLightClientBootstrap(block.getRoot())).orElseThrow();

    assertThat(bootstrap.getLightClientHeader().getBeacon())
        .isEqualTo(BeaconBlockHeader.fromState(state));
  }

  @Test
  public void getLightClientBootstrap_shouldIgnoreInMemoryStateAdvancedPastBlock() {
    final LightClientBootstrap bootstrap =
        dataStructureUtil.randomLightClientBoostrapWithHeaderSlot(UInt64.valueOf(8));
    final Bytes32 blockRoot = bootstrap.getLightClientHeader().getBeacon().getRoot();
    givenStoredBootstrap(blockRoot, bootstrap);
    final BeaconState advancedState =
        dataStructureUtil
            .randomBeaconState(UInt64.valueOf(9))
            .updated(
                mutableState ->
                    mutableState.setLatestBlockHeader(
                        bootstrap.getLightClientHeader().getBeacon()));
    when(store.getBlockStateIfAvailable(blockRoot)).thenReturn(Optional.of(advancedState));

    assertThat(client.getLightClientBootstrap(blockRoot))
        .isCompletedWithValue(Optional.of(bootstrap));
  }

  private SignedBlockAndState blockAndPostState() {
    final SignedBeaconBlock candidate = dataStructureUtil.randomSignedBeaconBlock(1);
    final BeaconState state =
        dataStructureUtil
            .randomBeaconState(UInt64.ONE)
            .updated(
                mutableState ->
                    mutableState.setLatestBlockHeader(
                        new BeaconBlockHeader(
                            candidate.getSlot(),
                            candidate.getMessage().getProposerIndex(),
                            candidate.getParentRoot(),
                            Bytes32.ZERO,
                            candidate.getMessage().getBodyRoot())));
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            candidate.getMessage().withStateRoot(state.hashTreeRoot()),
            candidate.getSignature());
    return new SignedBlockAndState(block, state);
  }

  private void givenStoredBootstrap(final Bytes32 blockRoot, final LightClientBootstrap bootstrap) {
    final UInt64 slot = bootstrap.getLightClientHeader().getBeacon().getSlot();
    final AnchorPoint finalized = mock(AnchorPoint.class);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getBlockStateIfAvailable(blockRoot)).thenReturn(Optional.empty());
    when(store.getLatestFinalized()).thenReturn(finalized);
    when(recentChainData.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.of(slot));
    when(historicalChainData.getLightClientBootstrap(slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(bootstrap)));
  }
}
