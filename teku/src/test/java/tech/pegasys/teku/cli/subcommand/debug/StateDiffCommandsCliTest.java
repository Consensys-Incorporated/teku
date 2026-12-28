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

package tech.pegasys.teku.cli.subcommand.debug;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;
import tech.pegasys.teku.storage.server.kvstore.StateDiffStorageFaults;

/** The offline state diff commands, run through the command line as an operator runs them. */
class StateDiffCommandsCliTest extends AbstractBeaconNodeCommandTest {
  private final Eth2NetworkConfiguration networkConfiguration =
      Eth2NetworkConfiguration.builder(Eth2Network.MINIMAL).build();

  @TempDir private Path dataPath;

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldLeaveADataPathWithoutADatabaseUntouched(final String command) {
    assertThat(run(command)).isEqualTo(1);

    assertThat(getCommandLineOutput())
        .contains("No database found in " + dataPath.resolve("beacon"));
    assertThat(dataPath).isEmptyDirectory();
  }

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldRefuseADatabaseWithoutStateDiffStorage(final String command) throws Exception {
    createDatabase(false);

    assertThat(run(command)).isEqualTo(2);

    assertThat(getCommandLineOutput()).contains("The database does not use state diff storage.");
  }

  @Test
  void verifyStateDiffsShouldReconstructTheStoredAnchor() throws Exception {
    createDatabase(true);

    assertThat(run("verify-state-diffs")).isZero();
    assertThat(getCommandLineOutput())
        .contains("Anchor reconstruction:       OK", "No problems found.");
  }

  @Test
  void getLatestFinalizedStateShouldReportAStoreThatIsRefused() throws Exception {
    createDatabase(true);
    try (final Database database = databaseFactory(false).createDatabase()) {
      StateDiffStorageFaults.setDraining(database);
    }
    final Path stateFile = dataPath.resolve("state.ssz");

    assertThat(run("get-latest-finalized-state", "--output=" + stateFile)).isEqualTo(1);

    assertThat(getCommandLineOutput())
        .contains("Cannot load the store: State diff pruning was interrupted.")
        .doesNotContain("\tat ");
    assertThat(stateFile).doesNotExist();
  }

  @Test
  void getLatestFinalizedStateShouldWriteTheStateOfAStateDiffDatabase() throws Exception {
    createDatabase(true);
    final Path stateFile = dataPath.resolve("state.ssz");

    assertThat(run("get-latest-finalized-state", "--output=" + stateFile)).isZero();

    assertThat(stateFile).isNotEmptyFile();
  }

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldReportADatabaseThatCannotBeOpened(final String command) throws Exception {
    final Path beaconDataDirectory = dataPath.resolve("beacon");
    Files.createDirectories(beaconDataDirectory.resolve(VersionedDatabaseFactory.DB_PATH));
    Files.writeString(
        beaconDataDirectory.resolve(VersionedDatabaseFactory.DB_VERSION_FILENAME), "99");

    assertThat(run(command)).isEqualTo(1);

    assertThat(getCommandLineOutput())
        .contains("Cannot open the database: Unrecognized database version: 99");
  }

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldListTheDataPathAndNetworkInTheHelp(final String command) {
    assertThat(beaconNodeCommand.parse(new String[] {"debug-tools", "db", command, "--help"}))
        .isZero();

    assertThat(getCommandLineOutput()).contains("--data-path").contains("--network");
  }

  private int run(final String command, final String... options) {
    return beaconNodeCommand.parse(
        Stream.concat(
                Stream.of(
                    "debug-tools", "db", command, "--data-path=" + dataPath, "--network=minimal"),
                Stream.of(options))
            .toArray(String[]::new));
  }

  private VersionedDatabaseFactory databaseFactory(final boolean stateDiffsEnabled) {
    return new VersionedDatabaseFactory(
        new NoOpMetricsSystem(),
        dataPath.resolve("beacon"),
        StorageConfiguration.builder()
            .eth1DepositContract(networkConfiguration.getEth1DepositContractAddress())
            .specProvider(networkConfiguration.getSpec())
            .stateDiffsEnabled(stateDiffsEnabled)
            .dataConfig(DataConfig.builder().dataBasePath(dataPath).build())
            .build(),
        Optional.empty());
  }

  private void createDatabase(final boolean stateDiffsEnabled) throws Exception {
    try (final Database database = databaseFactory(stateDiffsEnabled).createDatabase()) {
      database.storeInitialAnchor(
          new DataStructureUtil(networkConfiguration.getSpec()).randomAnchorPoint(UInt64.ONE));
      assertThat(database.isStateDiffStorageActive()).isEqualTo(stateDiffsEnabled);
    }
  }
}
