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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;

/** The offline state diff commands, run through the command line as an operator runs them. */
class StateDiffCommandsCliTest extends AbstractBeaconNodeCommandTest {
  private final PrintStream originalStdErr = System.err;
  private final ByteArrayOutputStream stdErr = new ByteArrayOutputStream();

  @TempDir private Path dataPath;

  @BeforeEach
  void setUp() {
    System.setErr(new PrintStream(stdErr, true, StandardCharsets.UTF_8));
  }

  @AfterEach
  void tearDown() {
    System.setErr(originalStdErr);
  }

  @Test
  void verifyStateDiffsShouldLeaveADataPathWithoutADatabaseUntouched() {
    assertThat(verifyStateDiffs()).isEqualTo(1);

    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("No database found in " + dataPath.resolve("beacon"));
    assertThat(dataPath).isEmptyDirectory();
  }

  @Test
  void verifyStateDiffsShouldRefuseADatabaseWithoutStateDiffStorage() throws Exception {
    createDatabase();

    assertThat(verifyStateDiffs()).isEqualTo(2);

    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("The database does not use state diff storage.");
  }

  @Test
  void verifyStateDiffsShouldReportADatabaseThatCannotBeOpened() throws Exception {
    final Path beaconDataDirectory = dataPath.resolve("beacon");
    Files.createDirectories(beaconDataDirectory.resolve(VersionedDatabaseFactory.DB_PATH));
    Files.writeString(
        beaconDataDirectory.resolve(VersionedDatabaseFactory.DB_VERSION_FILENAME), "99");

    assertThat(verifyStateDiffs()).isEqualTo(1);

    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("Cannot open the database: Unrecognized database version: 99");
  }

  @Test
  void verifyStateDiffsShouldListTheDataPathAndNetworkInTheHelp() {
    assertThat(
            beaconNodeCommand.parse(
                new String[] {"debug-tools", "db", "verify-state-diffs", "--help"}))
        .isZero();

    assertThat(getCommandLineOutput()).contains("--data-path").contains("--network");
  }

  private int verifyStateDiffs() {
    return beaconNodeCommand.parse(
        new String[] {
          "debug-tools", "db", "verify-state-diffs", "--data-path=" + dataPath, "--network=minimal"
        });
  }

  /** Creates a database as a node without state diff storage does. */
  private void createDatabase() throws Exception {
    final Eth2NetworkConfiguration networkConfiguration =
        Eth2NetworkConfiguration.builder(Eth2Network.MINIMAL).build();
    final VersionedDatabaseFactory databaseFactory =
        new VersionedDatabaseFactory(
            new NoOpMetricsSystem(),
            dataPath.resolve("beacon"),
            StorageConfiguration.builder()
                .eth1DepositContract(networkConfiguration.getEth1DepositContractAddress())
                .specProvider(networkConfiguration.getSpec())
                .dataConfig(DataConfig.builder().dataBasePath(dataPath).build())
                .build(),
            Optional.empty());
    try (Database database = databaseFactory.createDatabase()) {
      assertThat(database.isStateDiffStorageActive()).isFalse();
    }
  }
}
