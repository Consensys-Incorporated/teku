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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.dataproviders.lookup.BlindedExecutionPayloadProvider;
import tech.pegasys.teku.dataproviders.lookup.BlockProvider;
import tech.pegasys.teku.dataproviders.lookup.ExecutionPayloadProvider;
import tech.pegasys.teku.dataproviders.lookup.RecentlyValidatedDataColumnSlotProvider;
import tech.pegasys.teku.dataproviders.lookup.SingleBlobSidecarProvider;
import tech.pegasys.teku.dataproviders.lookup.SingleBlockProvider;
import tech.pegasys.teku.dataproviders.lookup.StateAndBlockSummaryProvider;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.api.ChainHeadChannel;
import tech.pegasys.teku.storage.api.FinalizedCheckpointChannel;
import tech.pegasys.teku.storage.api.OnDiskStoreData;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.StoredBlockMetadata;
import tech.pegasys.teku.storage.api.StubChainHeadChannel;
import tech.pegasys.teku.storage.api.StubFinalizedCheckpointChannel;
import tech.pegasys.teku.storage.api.UpdateResult;
import tech.pegasys.teku.storage.api.VoteUpdateChannel;
import tech.pegasys.teku.storage.store.StoreAssertions;
import tech.pegasys.teku.storage.store.StoreBuilder;
import tech.pegasys.teku.storage.store.StoreConfig;
import tech.pegasys.teku.storage.store.UpdatableStore;

@TestSpecContext(milestone = {SpecMilestone.DENEB, SpecMilestone.GLOAS})
public class StorageBackedRecentChainDataTest {
  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final BeaconState initialState =
      new DataStructureUtil(3, spec).randomBeaconState(UInt64.ZERO);

  private final StorageQueryChannel storageQueryChannel = mock(StorageQueryChannel.class);
  private final StorageUpdateChannel storageUpdateChannel = mock(StorageUpdateChannel.class);
  private final VoteUpdateChannel voteUpdateChannel = mock(VoteUpdateChannel.class);
  private final FinalizedCheckpointChannel finalizedCheckpointChannel =
      new StubFinalizedCheckpointChannel();
  private final ChainHeadChannel chainHeadChannel = new StubChainHeadChannel();
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();

  private final ValidatorIsConnectedProvider validatorIsConnectedProvider =
      ValidatorIsConnectedProvider.ALWAYS;

  @Test
  public void storageBackedClient_storeInitializeViaGetStoreRequest()
      throws ExecutionException, InterruptedException {
    SafeFuture<Optional<OnDiskStoreData>> storeRequestFuture = new SafeFuture<>();
    when(storageQueryChannel.onStoreRequest()).thenReturn(storeRequestFuture);

    final StoreConfig storeConfig =
        StoreConfig.builder().hotStatePersistenceFrequencyInEpochs(5).build();
    final SafeFuture<RecentChainData> client = createWithStoreConfig(storeConfig);

    // We should have posted a request to get the store from storage
    verify(storageQueryChannel).onStoreRequest();

    // Client shouldn't be initialized yet
    assertThat(client).isNotDone();

    // Post a store response to complete initialization
    final OnDiskStoreData storeData =
        StoreBuilder.forkChoiceStoreBuilder(
            spec, AnchorPoint.fromGenesisState(spec, initialState), UInt64.ZERO);
    storeRequestFuture.complete(Optional.of(storeData));
    assertThat(client).isCompleted();
    assertStoreInitialized(client.get());
    assertStoreIsSet(client.get());
    final UpdatableStore expectedStore =
        StoreBuilder.create()
            .onDiskStoreData(storeData)
            .asyncRunner(asyncRunner)
            .metricsSystem(new StubMetricsSystem())
            .specProvider(spec)
            .blockProvider(BlockProvider.NOOP)
            .stateProvider(StateAndBlockSummaryProvider.NOOP)
            .storeConfig(storeConfig)
            .build();
    StoreAssertions.assertStoresMatch(client.get().getStore(), expectedStore);
  }

  @Test
  public void storageBackedClient_storeInitializeWithTransitionedAnchor() throws Exception {
    SafeFuture<Optional<OnDiskStoreData>> storeRequestFuture = new SafeFuture<>();
    when(storageQueryChannel.onStoreRequest()).thenReturn(storeRequestFuture);

    final SafeFuture<RecentChainData> client = createWithStoreConfig(StoreConfig.createDefault());

    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();
    final UInt64 checkpointStartSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final SignedBlockAndState anchorBlock =
        chainBuilder.generateBlockAtSlot(checkpointStartSlot.minus(2));
    final BeaconState anchorState = spec.processSlots(anchorBlock.getState(), checkpointStartSlot);
    final Checkpoint checkpoint =
        new Checkpoint(spec.computeNextEpochBoundary(anchorState.getSlot()), anchorBlock.getRoot());
    final AnchorPoint anchorPoint =
        AnchorPoint.create(spec, checkpoint, anchorState, Optional.of(anchorBlock.getBlock()));

    storeRequestFuture.complete(
        Optional.of(StoreBuilder.forkChoiceStoreBuilder(spec, anchorPoint, UInt64.ZERO)));

    assertThat(client).isCompleted();
    final RecentChainData initializedClient = client.get();
    assertThat(initializedClient.getSlotForBlockRoot(anchorBlock.getRoot()))
        .contains(anchorBlock.getSlot());
    assertThat(
            initializedClient.getBlockRootInEffectBySlot(
                anchorBlock.getSlot(), anchorBlock.getRoot()))
        .contains(anchorBlock.getRoot());
    assertThat(
            initializedClient.getBlockRootInEffectBySlot(
                anchorState.getSlot(), anchorBlock.getRoot()))
        .contains(anchorBlock.getRoot());
  }

  @Test
  public void storageBackedClient_storeInitializeViaNewGenesisState()
      throws ExecutionException, InterruptedException {
    SafeFuture<Optional<OnDiskStoreData>> storeRequestFuture = new SafeFuture<>();
    when(storageQueryChannel.onStoreRequest()).thenReturn(storeRequestFuture);

    final StoreConfig storeConfig =
        StoreConfig.builder().hotStatePersistenceFrequencyInEpochs(5).build();
    final SafeFuture<RecentChainData> client = createWithStoreConfig(storeConfig);

    // We should have posted a request to get the store from storage
    verify(storageQueryChannel).onStoreRequest();
    // Client shouldn't be initialized yet
    assertThat(client).isNotDone();

    // Post a store event to complete initialization
    storeRequestFuture.complete(Optional.empty());
    assertThat(client).isCompleted();
    assertStoreNotInitialized(client.get());
    assertThat(client.get().getStore()).isNull();

    // Now set the genesis state
    final UpdatableStore genesisStore =
        StoreBuilder.create()
            .onDiskStoreData(
                StoreBuilder.forkChoiceStoreBuilder(
                    spec, AnchorPoint.fromGenesisState(spec, initialState), UInt64.ZERO))
            .asyncRunner(SYNC_RUNNER)
            .metricsSystem(new StubMetricsSystem())
            .specProvider(spec)
            .blockProvider(BlockProvider.NOOP)
            .stateProvider(StateAndBlockSummaryProvider.NOOP)
            .storeConfig(storeConfig)
            .build();
    client.get().initializeFromGenesis(initialState, UInt64.ZERO);
    assertStoreInitialized(client.get());
    assertStoreIsSet(client.get());
    StoreAssertions.assertStoresMatch(client.get().getStore(), genesisStore);
  }

  @Test
  public void storageBackedClient_storeInitializeViaGetStoreRequestAfterTimeout()
      throws ExecutionException, InterruptedException {
    SafeFuture<Optional<OnDiskStoreData>> storeRequestFuture = new SafeFuture<>();
    when(storageQueryChannel.onStoreRequest())
        .thenReturn(SafeFuture.failedFuture(new TimeoutException()))
        .thenReturn(storeRequestFuture);

    final SafeFuture<RecentChainData> client = createWithStoreConfig(StoreConfig.createDefault());

    // We should have posted a request to get the store from storage
    verify(storageQueryChannel).onStoreRequest();

    // Client shouldn't be initialized yet
    assertThat(client).isNotDone();
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
    asyncRunner.executeQueuedActions();

    // Now set the genesis state
    final OnDiskStoreData storeData =
        StoreBuilder.forkChoiceStoreBuilder(
            spec, AnchorPoint.fromGenesisState(spec, initialState), UInt64.ZERO);
    final StoreBuilder genesisStoreBuilder =
        StoreBuilder.create()
            .onDiskStoreData(storeData)
            .asyncRunner(SYNC_RUNNER)
            .metricsSystem(new StubMetricsSystem())
            .specProvider(spec)
            .blockProvider(BlockProvider.NOOP)
            .stateProvider(StateAndBlockSummaryProvider.NOOP);
    storeRequestFuture.complete(Optional.of(storeData));
    assertThat(client).isCompleted();
    assertStoreInitialized(client.get());
    assertStoreIsSet(client.get());
    StoreAssertions.assertStoresMatch(client.get().getStore(), genesisStoreBuilder.build());
  }

  @Test
  public void storageBackedClient_storeInitializeViaGetStoreRequestAfterIOException() {
    SafeFuture<Optional<OnDiskStoreData>> storeRequestFuture = new SafeFuture<>();
    when(storageQueryChannel.onStoreRequest())
        .thenReturn(SafeFuture.failedFuture(new IOException()))
        .thenReturn(storeRequestFuture);

    final SafeFuture<RecentChainData> client = createWithStoreConfig(StoreConfig.createDefault());

    // We should have posted a request to get the store from storage
    verify(storageQueryChannel).onStoreRequest();

    assertThat(client).isCompletedExceptionally();
  }

  @Test
  public void storageBackedClient_shouldFailWhenDenylistedBlockIsFinalized() {
    final SafeFuture<RecentChainData> client =
        restoreWithDenylistedRoot(Optional.of(UInt64.valueOf(5)));

    assertThatSafeFuture(client)
        .isCompletedExceptionallyWith(InvalidConfigurationException.class)
        .hasMessageContaining("already finalized");
  }

  @Test
  public void storageBackedClient_shouldInitializeWhenDenylistedBlockIsNotFinalized() {
    final SafeFuture<RecentChainData> client = restoreWithDenylistedRoot(Optional.empty());
    assertStoreInitialized(assertThatSafeFuture(client).joinsImmediately());
  }

  @TestTemplate
  public void storageBackedClient_shouldRemoveDenylistedBlockAndDescendants(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final ChainBuilder canonicalBuilder = ChainBuilder.create(spec);
    final SignedBlockAndState genesis = canonicalBuilder.generateGenesis();
    final ChainBuilder forkBuilder = canonicalBuilder.fork();
    final SignedBlockAndState block1 = canonicalBuilder.generateBlockAtSlot(1);
    final SignedBlockAndState block2 = canonicalBuilder.generateBlockAtSlot(2);
    final SignedBlockAndState forkBlock2 = forkBuilder.generateBlockAtSlot(2);
    final SignedBlockAndState forkBlock3 = forkBuilder.generateBlockAtSlot(3);
    final Checkpoint genesisCheckpoint = new Checkpoint(UInt64.ZERO, genesis.getRoot());

    final SafeFuture<RecentChainData> client =
        restoreWithDenylist(
            spec,
            storeData(
                spec, genesis, genesisCheckpoint, List.of(block1, block2, forkBlock2, forkBlock3)),
            Set.of(forkBlock2.getRoot()));

    final UpdatableStore store = assertThatSafeFuture(client).joinsImmediately().getStore();
    assertThat(store.containsBlock(genesis.getRoot())).isTrue();
    assertThat(store.containsBlock(block1.getRoot())).isTrue();
    assertThat(store.containsBlock(block2.getRoot())).isTrue();
    assertThat(store.containsBlock(forkBlock2.getRoot())).isFalse();
    assertThat(store.containsBlock(forkBlock3.getRoot())).isFalse();

    final ArgumentCaptor<StorageUpdate> update = ArgumentCaptor.forClass(StorageUpdate.class);
    verify(storageUpdateChannel).onStorageUpdate(update.capture());
    assertThat(update.getValue().getDeletedHotBlocks())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                forkBlock2.getRoot(), forkBlock2.getSlot(),
                forkBlock3.getRoot(), forkBlock3.getSlot()));
    assertThat(update.getValue().getHotBlocks()).isEmpty();
    assertThat(update.getValue().getFinalizedCheckpoint()).isEmpty();
  }

  @TestTemplate
  public void storageBackedClient_shouldFailWhenDenylistedBlockIsFinalizedAnchor(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    final SignedBlockAndState block1 = chainBuilder.generateBlockAtSlot(1);
    final Checkpoint genesisCheckpoint = new Checkpoint(UInt64.ZERO, genesis.getRoot());

    final SafeFuture<RecentChainData> client =
        restoreWithDenylist(
            spec,
            storeData(spec, genesis, genesisCheckpoint, List.of(block1)),
            Set.of(genesis.getRoot()));

    assertThatSafeFuture(client).isCompletedExceptionallyWith(InvalidConfigurationException.class);
    verify(storageUpdateChannel, never()).onStorageUpdate(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldFailWhenCheckpointAnchorParentIsDenylisted(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final SignedBlockAndState anchorBlock = checkpointAnchorWithParentBlock(spec);
    final Checkpoint anchorCheckpoint = new Checkpoint(UInt64.ONE, anchorBlock.getRoot());

    // Only the anchor is restored: its parent is neither replayed nor finalized-indexed
    final SafeFuture<RecentChainData> client =
        restoreWithDenylist(
            spec,
            storeData(spec, anchorBlock, anchorCheckpoint, List.of()),
            Set.of(anchorBlock.getParentRoot()));

    assertThatSafeFuture(client)
        .isCompletedExceptionallyWith(InvalidConfigurationException.class)
        .hasMessageContaining(anchorBlock.getRoot().toHexString())
        .hasMessageContaining(anchorBlock.getParentRoot().toHexString());
    verify(storageUpdateChannel, never()).onStorageUpdate(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldNotRejectGenesisWhenZeroRootIsDenylisted(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    final SignedBlockAndState block1 = chainBuilder.generateBlockAtSlot(1);
    final Checkpoint genesisCheckpoint = new Checkpoint(UInt64.ZERO, genesis.getRoot());
    assertThat(genesis.getParentRoot()).isEqualTo(Bytes32.ZERO);

    final SafeFuture<RecentChainData> client =
        restoreWithDenylist(
            spec,
            storeData(spec, genesis, genesisCheckpoint, List.of(block1)),
            Set.of(Bytes32.ZERO));

    final UpdatableStore store = assertThatSafeFuture(client).joinsImmediately().getStore();
    assertThat(store.containsBlock(genesis.getRoot())).isTrue();
    assertThat(store.containsBlock(block1.getRoot())).isTrue();
    verify(storageUpdateChannel, never()).onStorageUpdate(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldFailWhenDenylistedBlockIsAncestorOfJustified(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    final SignedBlockAndState block1 = chainBuilder.generateBlockAtSlot(1);
    final SignedBlockAndState block2 = chainBuilder.generateBlockAtSlot(2);
    final Checkpoint justifiedCheckpoint = new Checkpoint(UInt64.ZERO, block2.getRoot());

    final SafeFuture<RecentChainData> client =
        restoreWithDenylist(
            spec,
            storeData(spec, genesis, justifiedCheckpoint, List.of(block1, block2)),
            Set.of(block1.getRoot()));

    assertThatSafeFuture(client).isCompletedExceptionallyWith(InvalidConfigurationException.class);
    verify(storageUpdateChannel, never()).onStorageUpdate(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldRejectFreshStartFromDenylistedAnchor(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();
    final SignedBlockAndState anchorBlock =
        chainBuilder.generateBlockAtSlot(spec.computeStartSlotAtEpoch(UInt64.ONE));
    final AnchorPoint anchor = AnchorPoint.fromInitialBlockAndState(spec, anchorBlock);
    final RecentChainData client = freshStartWithDenylist(spec, Set.of(anchorBlock.getRoot()));

    assertThatThrownBy(() -> client.initializeFromAnchorPoint(anchor, UInt64.ZERO))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(anchorBlock.getRoot().toHexString());
    assertStoreNotInitialized(client);
    verify(storageUpdateChannel, never()).onChainInitialized(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldRejectFreshStartFromChildOfDenylistedBlock(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final SignedBlockAndState anchorBlock = checkpointAnchorWithParentBlock(spec);
    final AnchorPoint anchor = AnchorPoint.fromInitialBlockAndState(spec, anchorBlock);
    final RecentChainData client =
        freshStartWithDenylist(spec, Set.of(anchorBlock.getParentRoot()));

    assertThatThrownBy(() -> client.initializeFromAnchorPoint(anchor, UInt64.ZERO))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(anchorBlock.getRoot().toHexString())
        .hasMessageContaining(anchorBlock.getParentRoot().toHexString());
    assertStoreNotInitialized(client);
    verify(storageUpdateChannel, never()).onChainInitialized(any());
  }

  @TestTemplate
  public void storageBackedClient_shouldAcceptFreshStartFromGenesisWhenZeroRootIsDenylisted(
      final SpecContext context) {
    final Spec spec = context.getSpec();
    final SignedBlockAndState genesis = ChainBuilder.create(spec).generateGenesis();
    final RecentChainData client = freshStartWithDenylist(spec, Set.of(Bytes32.ZERO));

    client.initializeFromGenesis(genesis.getState(), UInt64.ZERO);

    assertStoreInitialized(client);
    assertThat(client.getStore().containsBlock(genesis.getRoot())).isTrue();
  }

  /**
   * A checkpoint anchor at the start of epoch 1 whose parent is a block in the slot before it, so
   * the parent is a block other than genesis that is not part of the anchor data.
   */
  private SignedBlockAndState checkpointAnchorWithParentBlock(final Spec spec) {
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();
    final UInt64 anchorSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    chainBuilder.generateBlockAtSlot(anchorSlot.minus(1));
    return chainBuilder.generateBlockAtSlot(anchorSlot);
  }

  private RecentChainData freshStartWithDenylist(
      final Spec spec, final Set<Bytes32> blockRootDenylist) {
    when(storageQueryChannel.onStoreRequest())
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    return assertThatSafeFuture(
            createWithStoreConfig(
                spec, StoreConfig.builder().blockRootDenylist(blockRootDenylist).build()))
        .joinsImmediately();
  }

  private SafeFuture<RecentChainData> restoreWithDenylist(
      final Spec spec, final OnDiskStoreData storeData, final Set<Bytes32> blockRootDenylist) {
    when(storageQueryChannel.onStoreRequest())
        .thenReturn(SafeFuture.completedFuture(Optional.of(storeData)));
    when(storageQueryChannel.getFinalizedSlotByBlockRoot(any()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(storageUpdateChannel.onStorageUpdate(any()))
        .thenReturn(SafeFuture.completedFuture(UpdateResult.EMPTY));
    return createWithStoreConfig(
        spec, StoreConfig.builder().blockRootDenylist(blockRootDenylist).build());
  }

  private OnDiskStoreData storeData(
      final Spec spec,
      final SignedBlockAndState anchorBlock,
      final Checkpoint justifiedCheckpoint,
      final List<SignedBlockAndState> blocks) {
    final AnchorPoint anchor = AnchorPoint.fromInitialBlockAndState(spec, anchorBlock);
    final Map<Bytes32, StoredBlockMetadata> blockInformation = new HashMap<>();
    blockInformation.put(
        anchorBlock.getRoot(), StoredBlockMetadata.fromBlockAndState(spec, anchorBlock));
    blocks.forEach(
        block ->
            blockInformation.put(
                block.getRoot(), StoredBlockMetadata.fromBlockAndState(spec, block)));
    final UInt64 latestSlot = blocks.isEmpty() ? anchorBlock.getSlot() : blocks.getLast().getSlot();
    final UInt64 genesisTime = anchorBlock.getState().getGenesisTime();
    return new OnDiskStoreData(
        spec.computeTimeAtSlot(latestSlot, genesisTime),
        anchor.isGenesis() ? Optional.empty() : Optional.of(anchor.getCheckpoint()),
        genesisTime,
        anchor,
        Optional.empty(),
        justifiedCheckpoint,
        justifiedCheckpoint,
        blockInformation,
        new HashMap<>(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  private SafeFuture<RecentChainData> restoreWithDenylistedRoot(
      final Optional<UInt64> finalizedSlot) {
    final Bytes32 denylistedRoot = Bytes32.fromHexString("0x01");
    when(storageQueryChannel.onStoreRequest())
        .thenReturn(
            SafeFuture.completedFuture(
                Optional.of(
                    StoreBuilder.forkChoiceStoreBuilder(
                        spec, AnchorPoint.fromGenesisState(spec, initialState), UInt64.ZERO))));
    when(storageQueryChannel.getFinalizedSlotByBlockRoot(denylistedRoot))
        .thenReturn(SafeFuture.completedFuture(finalizedSlot));

    return createWithStoreConfig(
        StoreConfig.builder().blockRootDenylist(Set.of(denylistedRoot)).build());
  }

  private SafeFuture<RecentChainData> createWithStoreConfig(final StoreConfig storeConfig) {
    return createWithStoreConfig(spec, storeConfig);
  }

  private SafeFuture<RecentChainData> createWithStoreConfig(
      final Spec spec, final StoreConfig storeConfig) {
    return StorageBackedRecentChainData.create(
        new StubMetricsSystem(),
        storeConfig,
        asyncRunner,
        SingleBlockProvider.NOOP,
        SingleBlobSidecarProvider.NOOP,
        RecentlyValidatedDataColumnSlotProvider.NOOP,
        ExecutionPayloadProvider.NOOP,
        BlindedExecutionPayloadProvider.NOOP,
        storageQueryChannel,
        storageUpdateChannel,
        voteUpdateChannel,
        finalizedCheckpointChannel,
        chainHeadChannel,
        validatorIsConnectedProvider,
        spec);
  }

  private void assertStoreInitialized(final RecentChainData client) {
    final AtomicBoolean initialized = new AtomicBoolean(false);
    client.subscribeStoreInitialized(() -> initialized.set(true));
    assertThat(initialized).isTrue();
  }

  private void assertStoreNotInitialized(final RecentChainData client) {
    final AtomicBoolean initialized = new AtomicBoolean(false);
    client.subscribeStoreInitialized(() -> initialized.set(true));
    assertThat(initialized).isFalse();
  }

  private void assertStoreIsSet(final RecentChainData client) {
    assertThat(client.getStore()).isNotNull();

    // With a store set, we shouldn't be allowed to overwrite the store by setting the genesis state
    assertThatThrownBy(() -> client.initializeFromGenesis(initialState, UInt64.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(
            "Failed to initialize from state: store has already been initialized");
  }
}
