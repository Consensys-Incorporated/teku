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

package tech.pegasys.teku.services.beaconchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import io.libp2p.core.crypto.KeyKt;
import io.libp2p.core.crypto.KeyType;
import io.libp2p.core.crypto.PrivKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.events.ChannelExceptionHandler;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.metrics.MetricsConfig;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.P2PConfig;
import tech.pegasys.teku.networking.p2p.discovery.discv5.DiscV5Service;
import tech.pegasys.teku.networking.p2p.libp2p.LibP2PPrivateKeyLoader;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.block.BlockImporter;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.statetransition.datacolumns.BlobKzgCommitmentsProvider;
import tech.pegasys.teku.statetransition.datacolumns.DataAvailabilitySampler;
import tech.pegasys.teku.statetransition.datacolumns.DataColumnSidecarArchiveReconstructor;
import tech.pegasys.teku.statetransition.forkchoice.ProposersDataManager;
import tech.pegasys.teku.statetransition.lightclient.LightClientServerService;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.AttesterSlashingRejection;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.KeyValueStore;
import tech.pegasys.teku.storage.store.MemKeyValueStore;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.validator.coordinator.performance.PerformanceTracker;

class BeaconChainControllerTest {

  private final RecentChainData recentChainData = mock(RecentChainData.class);

  @Test
  void storeInitializationSignalsExistingFinalizedCheckpointForArchival() {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final BeaconChainController controller = createController(spec);
    final UpdatableStore store = mock(UpdatableStore.class);
    final Checkpoint checkpoint = new DataStructureUtil(spec).randomCheckpoint();
    final DataColumnSidecarArchiveReconstructor reconstructor =
        mock(DataColumnSidecarArchiveReconstructor.class);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getFinalizedCheckpoint()).thenReturn(checkpoint);
    when(recentChainData.getGenesisTime()).thenReturn(UInt64.ZERO);
    controller.timeProvider = mock(TimeProvider.class);
    when(controller.timeProvider.getTimeInSeconds()).thenReturn(UInt64.valueOf(100));
    controller.slotProcessor = mock(SlotProcessor.class);
    controller.performanceTracker = mock(PerformanceTracker.class);
    controller.dataColumnSidecarArchiveReconstructor = reconstructor;
    doNothing().when(controller).validateChain(any());

    controller.onStoreInitialized();

    verify(reconstructor).onNewFinalizedCheckpoint(checkpoint, false);
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsFalseWhenFuluNotSupported() {
    final Spec spec = TestSpecFactory.createMinimalDeneb();
    final BeaconChainController controller = createController(spec);

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isFalse();
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsFalseWhenCurrentEpochIsEmpty() {
    final Spec spec = createFuluSpecWithRetentionPeriod(UInt64.valueOf(2), 10);
    final BeaconChainController controller = createController(spec);

    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.empty());

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isFalse();
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsFalseWhenWithinRetentionPeriod() {
    final UInt64 fuluForkEpoch = UInt64.valueOf(10);
    final int retentionPeriod = 100;
    final Spec spec = createFuluSpecWithRetentionPeriod(fuluForkEpoch, retentionPeriod);
    final BeaconChainController controller = createController(spec);

    // current epoch is fuluForkEpoch + retentionPeriod (exactly at boundary, not past it)
    final UInt64 currentEpoch = fuluForkEpoch.plus(retentionPeriod);
    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.of(currentEpoch));

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isFalse();
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsFalseWhenBeforeFuluForkEpoch() {
    final UInt64 fuluForkEpoch = UInt64.valueOf(10);
    final int retentionPeriod = 100;
    final Spec spec = createFuluSpecWithRetentionPeriod(fuluForkEpoch, retentionPeriod);
    final BeaconChainController controller = createController(spec);

    // current epoch is before fulu fork
    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.of(UInt64.valueOf(5)));

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isFalse();
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsTrueWhenPastRetentionPeriod() {
    final UInt64 fuluForkEpoch = UInt64.valueOf(10);
    final int retentionPeriod = 100;
    final Spec spec = createFuluSpecWithRetentionPeriod(fuluForkEpoch, retentionPeriod);
    final BeaconChainController controller = createController(spec);

    // current epoch is fuluForkEpoch + retentionPeriod + 1 (past the boundary)
    final UInt64 currentEpoch = fuluForkEpoch.plus(retentionPeriod + 1);
    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.of(currentEpoch));

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isTrue();
  }

  @Test
  void isSafeToDeactivateDenebFeatures_returnsTrueWhenWellPastRetentionPeriod() {
    final UInt64 fuluForkEpoch = UInt64.valueOf(10);
    final int retentionPeriod = 100;
    final Spec spec = createFuluSpecWithRetentionPeriod(fuluForkEpoch, retentionPeriod);
    final BeaconChainController controller = createController(spec);

    // current epoch is far past the retention period
    final UInt64 currentEpoch = fuluForkEpoch.plus(retentionPeriod * 2);
    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.of(currentEpoch));

    assertThat(controller.isSafeToDeactivateDenebFeatures()).isTrue();
  }

  @Test
  void loadLightClientUpdates_shouldNotFailStartupWhenStorageReadFails() {
    final BeaconChainController controller =
        createController(TestSpecFactory.createMinimalAltair());
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    final Eth2NetworkConfiguration networkConfig = mock(Eth2NetworkConfiguration.class);
    when(beaconConfig.eth2NetworkConfig()).thenReturn(networkConfig);
    when(networkConfig.isLightClientServerEnabled()).thenReturn(true);
    final CombinedChainDataClient combinedChainDataClient = mock(CombinedChainDataClient.class);
    when(combinedChainDataClient.getBestLightClientUpdates())
        .thenReturn(SafeFuture.failedFuture(new IllegalStateException("corrupt row")));
    final LightClientServerService lightClientServerService = mock(LightClientServerService.class);
    controller.beaconConfig = beaconConfig;
    controller.combinedChainDataClient = combinedChainDataClient;
    controller.lightClientServerService = lightClientServerService;

    assertThat(controller.loadLightClientUpdates()).isCompleted();
    verifyNoInteractions(lightClientServerService);
  }

  @Test
  void loadLightClientUpdates_shouldProcessFinalizedCheckpointAndChainHead() {
    final Spec spec = TestSpecFactory.createMinimalAltair();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final BeaconChainController controller = createController(spec);
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    final Eth2NetworkConfiguration networkConfig = mock(Eth2NetworkConfiguration.class);
    when(beaconConfig.eth2NetworkConfig()).thenReturn(networkConfig);
    when(networkConfig.isLightClientServerEnabled()).thenReturn(true);
    final Checkpoint finalizedCheckpoint = dataStructureUtil.randomCheckpoint();
    final SignedBeaconBlock headBlock = dataStructureUtil.randomSignedBeaconBlock(9);
    final ChainHead chainHead = mock(ChainHead.class);
    when(chainHead.getBlock()).thenReturn(SafeFuture.completedFuture(Optional.of(headBlock)));
    when(chainHead.isOptimistic()).thenReturn(true);
    when(recentChainData.getFinalizedCheckpoint()).thenReturn(Optional.of(finalizedCheckpoint));
    final CombinedChainDataClient combinedChainDataClient = mock(CombinedChainDataClient.class);
    when(combinedChainDataClient.getBestLightClientUpdates())
        .thenReturn(SafeFuture.completedFuture(List.of()));
    when(combinedChainDataClient.getChainHead()).thenReturn(Optional.of(chainHead));
    final LightClientServerService lightClientServerService = mock(LightClientServerService.class);
    controller.beaconConfig = beaconConfig;
    controller.combinedChainDataClient = combinedChainDataClient;
    controller.lightClientServerService = lightClientServerService;

    assertThat(controller.loadLightClientUpdates()).isCompleted();
    verify(lightClientServerService).onNewFinalizedCheckpoint(finalizedCheckpoint, false);
    verify(lightClientServerService).onBlockImported(headBlock, true);
  }

  @Test
  void initCustodyWiring_shouldWorkWhenP2pIsDisabled() {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final BeaconChainController controller = createController(spec);
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    when(beaconConfig.p2pConfig())
        .thenReturn(
            P2PConfig.builder().specProvider(spec).network(b -> b.isEnabled(false)).build());
    final CombinedChainDataClient combinedChainDataClient = mock(CombinedChainDataClient.class);
    when(combinedChainDataClient.getCustodyGroupCount()).thenReturn(Optional.empty());
    controller.beaconConfig = beaconConfig;
    controller.combinedChainDataClient = combinedChainDataClient;
    final MemKeyValueStore<String, Bytes> keyValueStore = new MemKeyValueStore<>();
    controller.keyValueStore = keyValueStore;
    controller.metricsSystem = metricsSystem;
    controller.eventChannels =
        EventChannels.createSyncChannels(ChannelExceptionHandler.THROWING_HANDLER, metricsSystem);
    controller.proposersDataManager = mock(ProposersDataManager.class);

    controller.initP2PNetwork();
    controller.initCustodyGroupCountManager();
    controller.initDataColumnSidecarSubnetBackboneSubscriber();

    // The node id is the one discovery would use for the node's p2p private key
    final PrivKey privateKey = new LibP2PPrivateKeyLoader(keyValueStore, Optional.empty()).get();
    final UInt256 expectedNodeId =
        UInt256.fromBytes(DiscV5Service.computeNodeId(Bytes.wrap(privateKey.raw())));
    assertThat(controller.nodeId).isEqualTo(expectedNodeId);
    assertThat(controller.custodyGroupCountManager.getCustodyColumnIndices()).isNotEmpty();
  }

  @Test
  void initP2PNetwork_shouldNotLoadP2pPrivateKeyWhenP2pIsDisabledBeforeFulu() {
    final Spec spec = TestSpecFactory.createMinimalDeneb();
    final BeaconChainController controller = createController(spec);
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    when(beaconConfig.p2pConfig())
        .thenReturn(
            P2PConfig.builder().specProvider(spec).network(b -> b.isEnabled(false)).build());
    @SuppressWarnings("unchecked")
    final KeyValueStore<String, Bytes> keyValueStore = mock(KeyValueStore.class);
    controller.beaconConfig = beaconConfig;
    controller.keyValueStore = keyValueStore;

    controller.initP2PNetwork();

    verifyNoInteractions(keyValueStore);
  }

  @Test
  void initP2PNetwork_shouldRejectEcdsaP2pPrivateKeyWhenP2pIsDisabledOnFulu(
      @TempDir final Path tempDir) throws IOException {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final BeaconChainController controller = createController(spec);
    final PrivKey ecdsaKey = KeyKt.generateKeyPair(KeyType.ECDSA).component1();
    final Path keyFile = tempDir.resolve("ecdsa.key");
    Files.writeString(keyFile, Bytes.wrap(ecdsaKey.raw()).toHexString());
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    when(beaconConfig.p2pConfig())
        .thenReturn(
            P2PConfig.builder()
                .specProvider(spec)
                .network(b -> b.isEnabled(false).privateKeyFileEcdsa(keyFile.toString()))
                .build());
    controller.beaconConfig = beaconConfig;
    controller.keyValueStore = new MemKeyValueStore<>();

    assertThatThrownBy(controller::initP2PNetwork)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("secp256k1")
        .hasMessageContaining("ECDSA");
  }

  @ParameterizedTest(name = "{0}, parent block imported: {1}")
  @MethodSource("waitingBlocks")
  void initBlockManager_shouldProvideCommitmentsOfBlockWaitingForItsParent(
      final SpecMilestone milestone, final boolean isParentBlockImported) {
    final Spec spec = TestSpecFactory.createMinimal(milestone);
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem.chainUpdater().initializeGenesis();
    final SignedBlockAndState parent = storageSystem.chainBuilder().generateBlockAtSlot(1);
    if (isParentBlockImported) {
      // only the block, so its child still waits for the execution payload
      storageSystem.chainUpdater().saveBlock(parent);
    }
    final SignedBeaconBlock block =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                2,
                BlockOptions.create()
                    .setKzgCommitments(new DataStructureUtil(spec).randomBlobKzgCommitments(3)))
            .getBlock();
    final SszList<SszKZGCommitment> commitments =
        block.getMessage().getBody().getOptionalBlobKzgCommitments().orElseThrow();
    assertThat(commitments).hasSize(3);
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());

    final BeaconChainController controller = createController(spec);
    controller.recentChainData = storageSystem.recentChainData();
    controller.beaconConfig = mock(BeaconChainConfiguration.class);
    when(controller.beaconConfig.attesterSlashingRejection())
        .thenReturn(AttesterSlashingRejection.ENABLED);
    when(controller.beaconConfig.getMetricsConfig()).thenReturn(MetricsConfig.builder().build());
    controller.metricsSystem = metricsSystem;
    controller.timeProvider = storeTimeProvider(storageSystem.recentChainData());
    controller.poolFactory = new PoolFactory(metricsSystem);
    controller.eventChannels =
        EventChannels.createSyncChannels(ChannelExceptionHandler.THROWING_HANDLER, metricsSystem);
    controller.receivedBlockEventsChannelPublisher = mock(ReceivedBlockEventsChannel.class);
    controller.gossipValidationHelper =
        new GossipValidationHelper(
            spec, controller.timeProvider, storageSystem.recentChainData(), metricsSystem);
    controller.dataAvailabilitySampler = DataAvailabilitySampler.NOOP;
    controller.pendingBlockPool = controller.poolFactory.createPendingBlockPool(spec);
    controller.invalidBlockRoots = new HashMap<>();
    controller.blobKzgCommitmentsProvider =
        new BlobKzgCommitmentsProvider(spec, storageSystem.combinedChainDataClient(), 128);
    controller.blockImporter = mock(BlockImporter.class);
    when(controller.blockImporter.importBlock(eq(block), any(), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                isParentBlockImported
                    ? BlockImportResult.FAILED_UNKNOWN_PARENT_EXECUTION_PAYLOAD
                    : BlockImportResult.FAILED_UNKNOWN_PARENT));

    controller.initBlockManager();

    assertThatSafeFuture(controller.blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    assertThat(controller.pendingBlockPool.contains(block)).isTrue();
    assertThatSafeFuture(
            controller.blobKzgCommitmentsProvider.getBlobKzgCommitments(block.getRoot()))
        .isCompletedWithOptionalContaining(commitments);
  }

  static Stream<Arguments> waitingBlocks() {
    return Stream.of(SpecMilestone.GLOAS, SpecMilestone.IZAR)
        .flatMap(
            milestone -> Stream.of(Arguments.of(milestone, false), Arguments.of(milestone, true)));
  }

  private Spec createFuluSpecWithRetentionPeriod(
      final UInt64 fuluForkEpoch, final int minEpochsForBlobSidecarsRequests) {
    return TestSpecFactory.createMinimalFulu(
        builder ->
            builder
                .fuluForkEpoch(fuluForkEpoch)
                .denebBuilder(
                    deneb ->
                        deneb.minEpochsForBlobSidecarsRequests(minEpochsForBlobSidecarsRequests)));
  }

  private BeaconChainController createController(final Spec spec) {
    final BeaconChainController controller = mock(BeaconChainController.class, CALLS_REAL_METHODS);
    controller.spec = spec;
    controller.recentChainData = recentChainData;
    return controller;
  }
}
