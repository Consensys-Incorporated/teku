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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.DataColumnSidecarArchiveReconstructor;
import tech.pegasys.teku.statetransition.lightclient.LightClientServerService;
import tech.pegasys.teku.storage.api.StoredLightClientUpdate;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.client.RecentChainData;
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
  void loadLightClientUpdates_shouldSkipStorageWhenServerDisabled() {
    final BeaconChainController controller =
        createController(TestSpecFactory.createMinimalAltair());
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    final Eth2NetworkConfiguration networkConfig = mock(Eth2NetworkConfiguration.class);
    when(beaconConfig.eth2NetworkConfig()).thenReturn(networkConfig);
    when(networkConfig.isLightClientServerEnabled()).thenReturn(false);
    controller.beaconConfig = beaconConfig;
    controller.combinedChainDataClient = mock(CombinedChainDataClient.class);

    assertThat(controller.loadLightClientUpdates()).isCompleted();
    verifyNoInteractions(controller.combinedChainDataClient, recentChainData);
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
    final SafeFuture<Optional<SignedBeaconBlock>> pendingBlock = new SafeFuture<>();
    when(chainHead.getBlock()).thenReturn(pendingBlock);
    when(chainHead.isOptimistic()).thenReturn(true);
    when(recentChainData.getFinalizedCheckpoint()).thenReturn(Optional.of(finalizedCheckpoint));
    final CombinedChainDataClient combinedChainDataClient = mock(CombinedChainDataClient.class);
    final List<StoredLightClientUpdate> updates = List.of(mock(StoredLightClientUpdate.class));
    when(combinedChainDataClient.getBestLightClientUpdates())
        .thenReturn(SafeFuture.completedFuture(updates));
    when(combinedChainDataClient.getChainHead()).thenReturn(Optional.of(chainHead));
    final LightClientServerService lightClientServerService = mock(LightClientServerService.class);
    controller.beaconConfig = beaconConfig;
    controller.combinedChainDataClient = combinedChainDataClient;
    controller.lightClientServerService = lightClientServerService;

    assertThat(controller.loadLightClientUpdates()).isCompleted();
    final InOrder inOrder = inOrder(lightClientServerService);
    inOrder.verify(lightClientServerService).loadUpdates(updates);
    inOrder.verify(lightClientServerService).onNewFinalizedCheckpoint(finalizedCheckpoint, false);
    inOrder.verifyNoMoreInteractions();

    pendingBlock.complete(Optional.of(headBlock));
    inOrder.verify(lightClientServerService).onBlockImported(headBlock, true);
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
