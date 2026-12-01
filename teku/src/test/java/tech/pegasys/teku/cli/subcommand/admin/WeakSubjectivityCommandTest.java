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

package tech.pegasys.teku.cli.subcommand.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.storage.server.StateStorageMode.ARCHIVE;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.STORAGE_MODE_FILENAME;

import java.nio.file.Path;
import java.util.Optional;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseStorageModeFileHelper;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;

public class WeakSubjectivityCommandTest extends AbstractBeaconNodeCommandTest {

  @TempDir Path tempDir;

  @ParameterizedTest
  @ValueSource(strings = {"display-state", "clear-state"})
  void shouldKeepRecordedStorageModeOfExistingDatabase(final String subcommand) throws Exception {
    final DataConfig dataConfig = DataConfig.builder().dataBasePath(tempDir).build();
    final Path beaconDataDirectory = DataDirLayout.createFrom(dataConfig).getBeaconDataDirectory();
    final Path storageModeFile = beaconDataDirectory.resolve(STORAGE_MODE_FILENAME);
    createArchiveDatabase(dataConfig, beaconDataDirectory);
    assertThat(DatabaseStorageModeFileHelper.readStateStorageMode(storageModeFile))
        .contains(ARCHIVE);

    final int exitCode =
        beaconNodeCommand.parse(
            new String[] {
              "admin",
              "weak-subjectivity",
              subcommand,
              "--data-path=" + tempDir,
              "--network=minimal"
            });

    assertThat(exitCode).isZero();
    assertThat(DatabaseStorageModeFileHelper.readStateStorageMode(storageModeFile))
        .contains(ARCHIVE);
  }

  private void createArchiveDatabase(final DataConfig dataConfig, final Path beaconDataDirectory)
      throws Exception {
    final Eth2NetworkConfiguration networkConfiguration =
        Eth2NetworkConfiguration.builder(Eth2Network.MINIMAL).build();
    final VersionedDatabaseFactory databaseFactory =
        new VersionedDatabaseFactory(
            new NoOpMetricsSystem(),
            beaconDataDirectory,
            StorageConfiguration.builder()
                .eth1DepositContract(networkConfiguration.getEth1DepositContractAddress())
                .specProvider(networkConfiguration.getSpec())
                .dataStorageMode(ARCHIVE)
                .dataConfig(dataConfig)
                .build(),
            Optional.empty());
    try (final Database database = databaseFactory.createDatabase()) {
      assertThat(database).isNotNull();
    }
  }
}
