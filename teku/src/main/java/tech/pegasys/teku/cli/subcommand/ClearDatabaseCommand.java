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

package tech.pegasys.teku.cli.subcommand;

import static tech.pegasys.teku.infrastructure.logging.SubCommandLogger.SUB_COMMAND_LOG;
import static tech.pegasys.teku.service.serviceutils.layout.DataConfig.DEFAULT_DATA_PATH;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Help.Visibility;
import tech.pegasys.teku.cli.converter.PicoCliVersionProvider;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.storage.server.BeaconDatabaseFiles;
import tech.pegasys.teku.storage.server.BeaconDatabaseFiles.DatabaseLock;
import tech.pegasys.teku.storage.server.DatabaseInUseException;

@CommandLine.Command(
    name = "clear-database",
    description =
        "Delete the beacon chain database and the files recording how it was created, so the next "
            + "start creates a new database. The node identity and validator data are kept. "
            + "Teku must not be running.",
    mixinStandardHelpOptions = true,
    showDefaultValues = true,
    abbreviateSynopsis = true,
    versionProvider = PicoCliVersionProvider.class,
    synopsisHeading = "%n",
    descriptionHeading = "%nDescription:%n%n",
    optionListHeading = "%nOptions:%n",
    footerHeading = "%n",
    footer = "Teku is licensed under the Apache License 2.0")
public class ClearDatabaseCommand implements Callable<Integer> {

  private static final int MAX_LISTED_FAILURES = 10;

  @CommandLine.Option(
      names = {"--data-base-path", "--data-path"},
      paramLabel = "<FILENAME>",
      description = "Path to the base directory for storage",
      arity = "1")
  private Path dataBasePath = DEFAULT_DATA_PATH;

  @CommandLine.Option(
      names = {"--data-beacon-path"},
      paramLabel = "<FILENAME>",
      description = "Path to beacon node data\n  Default: <data-base-path>/beacon",
      arity = "1")
  private Path dataBeaconPath;

  @CommandLine.Option(
      names = {"--yes"},
      paramLabel = "<BOOLEAN>",
      showDefaultValue = Visibility.ALWAYS,
      description = "Delete without asking for confirmation",
      fallbackValue = "true",
      arity = "0..1")
  private boolean yes = false;

  @Override
  public Integer call() {
    final Path beaconDataDirectory =
        DataDirLayout.createFrom(
                DataConfig.builder()
                    .dataBasePath(dataBasePath)
                    .beaconDataPath(dataBeaconPath)
                    .build())
            .getBeaconDataDirectory()
            .toAbsolutePath();
    final BeaconDatabaseFiles databaseFiles =
        BeaconDatabaseFiles.forBeaconDataDirectory(beaconDataDirectory);

    final List<Path> files;
    final DatabaseLock lock;
    try {
      files = databaseFiles.existingFiles();
      if (files.isEmpty()) {
        SUB_COMMAND_LOG.display("Nothing to clear: no database found in " + beaconDataDirectory);
        return 0;
      }
      // Held until the database is deleted, so a node that starts meanwhile cannot open it
      lock = databaseFiles.lock();
    } catch (final DatabaseInUseException e) {
      SUB_COMMAND_LOG.error(
          "The database is in use ("
              + e.getFile()
              + " is locked). Stop Teku before clearing the database.");
      return 1;
    } catch (final IOException e) {
      return failedBeforeDeleting(e);
    }

    try (lock) {
      try {
        displayFiles(files);
        if (!yes && !confirm()) {
          SUB_COMMAND_LOG.display("Operation cancelled. Nothing was deleted.");
          return 0;
        }
      } catch (final IOException e) {
        return failedBeforeDeleting(e);
      }

      try {
        databaseFiles.delete(lock);
      } catch (final IOException e) {
        SUB_COMMAND_LOG.error(describeFailure(e));
        SUB_COMMAND_LOG.error(
            "The database may be partially deleted and Teku will not start until it is cleared. "
                + "Fix the cause and run clear-database again.");
        return 1;
      }
    }

    SUB_COMMAND_LOG.display(
        "Database cleared. The next start creates a new database in " + beaconDataDirectory);
    return 0;
  }

  private static int failedBeforeDeleting(final IOException e) {
    SUB_COMMAND_LOG.error(describeFailure(e));
    SUB_COMMAND_LOG.error("Nothing was deleted.");
    return 1;
  }

  private void displayFiles(final List<Path> files) throws IOException {
    SUB_COMMAND_LOG.display("The following will be deleted:");
    for (final Path file : files) {
      SUB_COMMAND_LOG.display(" - " + file);
    }
    for (final Path file : files) {
      if (Files.isSymbolicLink(file)) {
        final Path target = file.resolveSibling(Files.readSymbolicLink(file));
        SUB_COMMAND_LOG.display(
            file
                + " is a link to "
                + target
                + ": only the link is deleted, "
                + target
                + " and its contents are not touched. The next database will be created in "
                + file
                + ", on the disk of the beacon data directory.");
      }
    }
    SUB_COMMAND_LOG.display(
        "Kept: the node identity (kvstore), a generated execution engine JWT secret, "
            + "validator data and slashing protection.");
    SUB_COMMAND_LOG.display("Teku must not be running while the database is cleared.");
  }

  private boolean confirm() throws IOException {
    SUB_COMMAND_LOG.display("Delete these files (yes/no)?");
    final BufferedReader reader =
        new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    final String answer = reader.readLine();
    return answer != null && answer.trim().equalsIgnoreCase("yes");
  }

  private static String describeFailure(final IOException e) {
    if (e instanceof AccessDeniedException accessDenied) {
      return "Permission denied: "
          + accessDenied.getFile()
          + ". Run clear-database as the user that runs Teku.";
    }
    // Deletion reports each file it could not delete as a suppressed exception
    final StringBuilder message =
        new StringBuilder("Failed to clear the database: ").append(e.getMessage());
    final Throwable[] suppressed = e.getSuppressed();
    for (int i = 0; i < Math.min(suppressed.length, MAX_LISTED_FAILURES); i++) {
      message.append(System.lineSeparator()).append("  ").append(suppressed[i]);
    }
    if (suppressed.length > MAX_LISTED_FAILURES) {
      message
          .append(System.lineSeparator())
          .append("  ... and ")
          .append(suppressed.length - MAX_LISTED_FAILURES)
          .append(" more");
    }
    return message.toString();
  }
}
