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
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;

/** The two offline state diff commands, run through the command line as an operator runs them. */
class StateDiffCommandsCliTest extends AbstractBeaconNodeCommandTest {
  private final PrintStream originalStdErr = System.err;

  @TempDir private Path emptyDataPath;

  @AfterEach
  void tearDown() {
    System.setErr(originalStdErr);
  }

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldRefuseADatabaseWithoutStateDiffStorage(final String command) {
    final ByteArrayOutputStream stdErr = new ByteArrayOutputStream();
    System.setErr(new PrintStream(stdErr, true, StandardCharsets.UTF_8));

    final int exitCode =
        beaconNodeCommand.parse(
            new String[] {
              "debug-tools", "db", command, "--data-path=" + emptyDataPath, "--network=minimal"
            });

    assertThat(exitCode).isEqualTo(2);
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("The database does not use state diff storage.");
  }

  @ParameterizedTest
  @ValueSource(strings = {"prune-state-diffs", "verify-state-diffs"})
  void shouldListTheDataPathAndNetworkInTheHelp(final String command) {
    assertThat(beaconNodeCommand.parse(new String[] {"debug-tools", "db", command, "--help"}))
        .isZero();

    assertThat(getCommandLineOutput()).contains("--data-path").contains("--network");
  }
}
