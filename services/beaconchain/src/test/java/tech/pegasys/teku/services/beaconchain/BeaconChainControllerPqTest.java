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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.DisabledOperationPool;
import tech.pegasys.teku.statetransition.attestation.MilestoneAttestationPool;
import tech.pegasys.teku.statetransition.block.BlockImporter;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.statetransition.validation.ValidationResultCode;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.validator.coordinator.Eth1DataCache;

/** A PQ node does not start the services of section 5.14 of the PQ fast plan. */
class BeaconChainControllerPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final EventChannels eventChannels = mock(EventChannels.class);
  private final BeaconChainController controller =
      mock(BeaconChainController.class, CALLS_REAL_METHODS);

  @BeforeEach
  void setUp() {
    final BeaconChainConfiguration beaconConfig = mock(BeaconChainConfiguration.class);
    final Eth2NetworkConfiguration networkConfig = mock(Eth2NetworkConfiguration.class);
    when(beaconConfig.eth2NetworkConfig()).thenReturn(networkConfig);
    when(networkConfig.isLightClientServerEnabled()).thenReturn(true);
    controller.spec = spec;
    controller.beaconConfig = beaconConfig;
    controller.eventChannels = eventChannels;
    controller.recentChainData = mock(RecentChainData.class);
    controller.metricsSystem = new StubMetricsSystem();
  }

  @Test
  void isAPqNetwork() {
    assertThat(controller.isPqNetwork()).isTrue();
  }

  @Test
  void doesNotServeLightClientsEvenWhenTheServerIsEnabled() {
    final CombinedChainDataClient combinedChainDataClient = mock(CombinedChainDataClient.class);
    controller.combinedChainDataClient = combinedChainDataClient;

    assertThat(controller.isLightClientServerEnabled()).isFalse();
    controller.initLightClientServerService();
    assertThat(controller.lightClientServerService).isNull();
    assertThat(controller.loadLightClientUpdates()).isCompleted();
    verifyNoInteractions(combinedChainDataClient, eventChannels);
  }

  @Test
  void servesLightClientsBeforePq() {
    controller.spec = TestSpecFactory.createMinimalHeze();

    assertThat(controller.isPqNetwork()).isFalse();
    assertThat(controller.isLightClientServerEnabled()).isTrue();
  }

  @Test
  void refusesVoluntaryExits() {
    controller.initVoluntaryExitPool();

    assertThat(controller.voluntaryExitPool).isInstanceOf(DisabledOperationPool.class);
    assertRejected(
        controller.voluntaryExitPool.addLocal(dataStructureUtil.randomSignedVoluntaryExit()));
    assertRejected(
        controller.voluntaryExitPool.addRemote(
            dataStructureUtil.randomSignedVoluntaryExit(), Optional.empty()));
    assertThat(controller.voluntaryExitPool.getAll()).isEmpty();
  }

  @Test
  void refusesBlsToExecutionChanges() {
    controller.initSignedBlsToExecutionChangePool();

    assertThat(controller.blsToExecutionChangePool).isInstanceOf(DisabledOperationPool.class);
    assertRejected(
        controller.blsToExecutionChangePool.addLocal(
            dataStructureUtil.randomSignedBlsToExecutionChange()));
    assertThat(controller.blsToExecutionChangePool.getAll()).isEmpty();
  }

  @Test
  void doesNotRunTheSyncCommitteePools() {
    controller.initSyncCommitteePools();

    verify(eventChannels, never()).subscribe(any(), any());
  }

  @Test
  void doesNotFollowEth1Deposits() {
    controller.eth1DataCache = mock(Eth1DataCache.class);
    controller.storageUpdateChannel = mock(StorageUpdateChannel.class);

    controller.initDepositProvider();

    assertThat(controller.depositProvider).isNotNull();
    verify(eventChannels, never()).subscribe(any(), any());
  }

  @Test
  void switchesTheAttestationPoolAtAnUpgradeToIzar() {
    controller.spec =
        TestSpecFactory.create(
            SpecMilestone.IZAR, Eth2Network.MINIMAL, builder -> builder.izarForkEpoch(UInt64.ONE));
    controller.blockImporter = mock(BlockImporter.class);

    controller.initAggregatingAttestationPool();

    assertThat(controller.aggregatingAttestationPool).isInstanceOf(MilestoneAttestationPool.class);
  }

  private static void assertRejected(final SafeFuture<InternalValidationResult> result) {
    assertThat(result)
        .isCompletedWithValueMatching(
            validationResult -> validationResult.code() == ValidationResultCode.REJECT);
  }
}
