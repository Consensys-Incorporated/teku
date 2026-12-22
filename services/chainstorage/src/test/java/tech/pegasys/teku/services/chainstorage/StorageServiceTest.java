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

package tech.pegasys.teku.services.chainstorage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunnerFactory;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.service.serviceutils.ServiceConfig;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.storage.api.SidecarArchivePrunableChannel;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseVersion;
import tech.pegasys.teku.storage.server.StateDiffDagConfig;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;
import tech.pegasys.teku.storage.server.pruner.DataColumnSidecarPruner;
import tech.pegasys.teku.storage.server.pruner.StatePruner;

class StorageServiceTest {

  private final ServiceConfig serviceConfig = mock(ServiceConfig.class);
  private final StorageConfiguration storageConfiguration = mock(StorageConfiguration.class);
  private final MetricsSystem metricsSystem = new NoOpMetricsSystem();
  private final DataDirLayout dataDirLayout = mock(DataDirLayout.class);
  private final Eth1Address eth1DepositContract = mock(Eth1Address.class);
  private final Spec spec = mock(Spec.class);
  private final EventChannels eventChannels = mock(EventChannels.class);
  private StorageService storageService;

  @BeforeEach
  void setUp(@TempDir final Path tempDir) {
    when(serviceConfig.getMetricsSystem()).thenReturn(metricsSystem);
    when(dataDirLayout.getBeaconDataDirectory()).thenReturn(tempDir);
    when(serviceConfig.getDataDirLayout()).thenReturn(dataDirLayout);
    when(storageConfiguration.getDataStorageCreateDbVersion()).thenReturn(DatabaseVersion.NOOP);
    when(storageConfiguration.getMaxKnownNodeCacheSize())
        .thenReturn(StorageConfiguration.DEFAULT_MAX_KNOWN_NODE_CACHE_SIZE);
    when(storageConfiguration.getDataStorageFrequency())
        .thenReturn(StorageConfiguration.DEFAULT_STORAGE_FREQUENCY);
    when(storageConfiguration.getStatePruningLimit())
        .thenReturn(StorageConfiguration.DEFAULT_STATE_PRUNING_LIMIT);
    when(storageConfiguration.getStatePruningInterval())
        .thenReturn(StorageConfiguration.DEFAULT_STATE_PRUNING_INTERVAL);
    when(storageConfiguration.getEth1DepositContract()).thenReturn(eth1DepositContract);
    when(storageConfiguration.isStoreNonCanonicalBlocksEnabled()).thenReturn(false);
    when(storageConfiguration.getSpec()).thenReturn(spec);
    when(storageConfiguration.getStateDiffDagConfig()).thenReturn(StateDiffDagConfig.disabled());

    when(eventChannels.subscribe(any(), any())).thenReturn(eventChannels);
    when(serviceConfig.getEventChannels()).thenReturn(eventChannels);

    final StubAsyncRunnerFactory asyncRunnerFactory = new StubAsyncRunnerFactory();
    when(serviceConfig.getAsyncRunnerFactory()).thenReturn(asyncRunnerFactory);

    final StubAsyncRunner stubAsyncRunner = new StubAsyncRunner();
    when(serviceConfig.createAsyncRunner(any(), anyInt(), anyInt(), anyInt()))
        .thenReturn(stubAsyncRunner);

    storageService =
        new StorageService(
            serviceConfig, storageConfiguration, false, false, Optional.empty(), false);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void shouldOpenTheDatabaseWithTheHistoricStateReconstructionSetting(final boolean reconstruct) {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    final Database database = mock(Database.class);
    final List<Object> settings = new ArrayList<>();
    try (final MockedConstruction<VersionedDatabaseFactory> construction =
        mockConstruction(
            VersionedDatabaseFactory.class,
            (factory, context) -> {
              settings.add(context.arguments().getLast());
              when(factory.createDatabase()).thenReturn(database);
            })) {
      final StorageService service =
          reconstruct ? storageServiceReconstructingHistoricStates() : storageService;
      assertThat(service.doStart()).isCompleted();
      assertThat(construction.constructed()).hasSize(1);
    }
    // The database refuses the reconstruction with state diff storage when it is opened
    assertThat(settings).containsExactly(reconstruct);
  }

  @Test
  void shouldFailToStartWhenTheDatabaseRefusesTheHistoricStateReconstruction() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    when(storageConfiguration.getStateDiffDagConfig()).thenReturn(new StateDiffDagConfig(true, 0));

    assertThat(storageServiceReconstructingHistoricStates().doStart())
        .failsWithin(Duration.ZERO)
        .withThrowableOfType(ExecutionException.class)
        .havingCause()
        .isInstanceOf(InvalidConfigurationException.class)
        .withMessage(StateDiffDagConfig.RECONSTRUCT_HISTORIC_STATES_MESSAGE);
  }

  @Test
  void shouldReconstructHistoricStatesOnALegacyDatabase() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);

    assertThat(storageServiceReconstructingHistoricStates().doStart()).isCompleted();
  }

  private StorageService storageServiceReconstructingHistoricStates() {
    return new StorageService(
        serviceConfig, storageConfiguration, false, false, Optional.empty(), true);
  }

  @Test
  void shouldNotSetupStatePrunerWhenArchiveMode() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    final SafeFuture<?> future = storageService.doStart();
    final Optional<StatePruner> maybeStatePruner = storageService.getStatePruner();
    assertThat(future).isCompleted();
    assertThat(maybeStatePruner).isEmpty();
  }

  @Test
  void shouldSetupStatePrunerWhenArchiveModeAndRetentionSlotsEnabled() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    when(storageConfiguration.getRetainedSlots()).thenReturn(5L);
    final SafeFuture<?> future = storageService.doStart();
    final Optional<StatePruner> maybeStatePruner = storageService.getStatePruner();
    assertThat(future).isCompleted();
    assertThat(maybeStatePruner).isPresent();
    final StatePruner statePruner = maybeStatePruner.get();
    assertThat(statePruner.isRunning()).isTrue();
    assertThat(statePruner.getPruneInterval())
        .isEqualTo(StorageConfiguration.DEFAULT_STATE_PRUNING_INTERVAL);
  }

  @Test
  void shouldNotSetupStatePrunerWithStateDiffStorageInArchiveMode() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    when(storageConfiguration.getRetainedSlots()).thenReturn(5L);
    when(storageConfiguration.getStateDiffDagConfig()).thenReturn(new StateDiffDagConfig(true, 5));
    final SafeFuture<?> future = storageService.doStart();
    assertThat(future).isCompleted();
    assertThat(storageService.getStatePruner()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = StateStorageMode.class,
      names = {"PRUNE", "MINIMAL"})
  void shouldSetupStatePrunerWhenPruneMode(final StateStorageMode stateStorageMode) {
    when(storageConfiguration.getDataStorageMode()).thenReturn(stateStorageMode);
    final SafeFuture<?> future = storageService.doStart();
    final Optional<StatePruner> maybeStatePruner = storageService.getStatePruner();
    assertThat(future).isCompleted();
    assertThat(maybeStatePruner).isPresent();
    final StatePruner statePruner = maybeStatePruner.get();
    assertThat(statePruner.isRunning()).isTrue();
    assertThat(statePruner.getPruneInterval()).isEqualTo(StorageService.STATE_PRUNING_INTERVAL);
  }

  @ParameterizedTest
  @EnumSource(
      value = StateStorageMode.class,
      names = {"PRUNE", "MINIMAL"})
  void shouldSetupStatePrunerWithCustomInterval(final StateStorageMode stateStorageMode) {
    when(storageConfiguration.getDataStorageMode()).thenReturn(stateStorageMode);
    final Duration customPruningInterval = Duration.ofSeconds(8);
    when(storageConfiguration.getStatePruningInterval()).thenReturn(customPruningInterval);
    final SafeFuture<?> future = storageService.doStart();
    final Optional<StatePruner> maybeStatePruner = storageService.getStatePruner();
    assertThat(future).isCompleted();
    assertThat(maybeStatePruner).isPresent();
    final StatePruner statePruner = maybeStatePruner.get();
    assertThat(statePruner.isRunning()).isTrue();
    assertThat(statePruner.getPruneInterval()).isEqualTo(customPruningInterval);
  }

  @Test
  void shouldNotSetupDataColumnSidecarPrunerWhenFuluNotSupported() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.PRUNE);
    when(spec.isMilestoneSupported(SpecMilestone.FULU)).thenReturn(false);

    final SafeFuture<?> future = storageService.doStart();

    assertThat(future).isCompleted();
    // without Fulu there is no data column sidecar pruner, so archiveSidecarsProofs can never run
    assertThat(storageService.getDataColumnSidecarPruner()).isEmpty();
    verify(eventChannels, never()).subscribe(eq(SidecarArchivePrunableChannel.class), any());
  }

  @Test
  void shouldSetupDataColumnSidecarPrunerWhenFuluSupported() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.PRUNE);
    when(spec.isMilestoneSupported(SpecMilestone.FULU)).thenReturn(true);
    when(storageConfiguration.getDataColumnPruningInterval()).thenReturn(Duration.ofSeconds(60));
    when(storageConfiguration.getDataColumnPruningLimit()).thenReturn(10);

    final SafeFuture<?> future = storageService.doStart();

    assertThat(future).isCompleted();
    assertThat(storageService.getDataColumnSidecarPruner()).isPresent();
    // the pruner is wired to receive archive-prunable slot signals
    verify(eventChannels)
        .subscribe(
            eq(SidecarArchivePrunableChannel.class),
            eq(storageService.getDataColumnSidecarPruner().get()));
  }

  @Test
  void shouldStartSuccessfullyWhenForceClearDbEnabled() {
    // Set forceClearDb to true
    when(storageConfiguration.isForceClearDb()).thenReturn(true);
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.PRUNE);

    // Service should start successfully even with forceClearDb enabled
    final SafeFuture<?> future = storageService.doStart();
    assertThat(future).isCompleted();
  }

  @Test
  void shouldNotifyPrunerAfterSidecarWrite() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    when(spec.isMilestoneSupported(SpecMilestone.FULU)).thenReturn(true);
    try (final MockedConstruction<DataColumnSidecarPruner> construction =
        mockConstruction(
            DataColumnSidecarPruner.class,
            (pruner, context) -> when(pruner.start()).thenAnswer(__ -> SafeFuture.COMPLETE))) {
      assertThat(storageService.start()).isCompleted();
      assertThat(construction.constructed()).hasSize(1);
      final DataColumnSidecarPruner pruner = construction.constructed().getFirst();
      final DataColumnSidecar sidecar = mock(DataColumnSidecar.class);
      final UInt64 slot = UInt64.valueOf(12);
      when(sidecar.getSlot()).thenReturn(slot);

      assertThat(storageService.getChainStorage().onNewSidecar(sidecar)).isCompleted();

      verify(pruner).onSidecarStored(slot);
    }
  }

  @Test
  void shouldAcceptSidecarWriteWithoutPruner() {
    when(storageConfiguration.getDataStorageMode()).thenReturn(StateStorageMode.ARCHIVE);
    assertThat(storageService.start()).isCompleted();
    final DataColumnSidecar sidecar = mock(DataColumnSidecar.class);
    when(sidecar.getSlot()).thenReturn(UInt64.ONE);

    assertThat(storageService.getChainStorage().onNewSidecar(sidecar)).isCompleted();

    assertThat(storageService.getDataColumnSidecarPruner()).isEmpty();
  }
}
