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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.condition.OS.WINDOWS;
import static org.mockito.Mockito.mock;
import static tech.pegasys.teku.storage.server.StateStorageMode.ARCHIVE;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.cli.BeaconNodeCommand;
import tech.pegasys.teku.cli.StartAction;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.storage.server.BeaconDatabaseFiles;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;

class ClearDatabaseCommandTest extends AbstractBeaconNodeCommandTest {

  private final InputStream originalIn = System.in;
  private final PrintStream originalOut = System.out;
  private final PrintStream originalErr = System.err;
  private final ByteArrayOutputStream stdOut = new ByteArrayOutputStream();
  private final ByteArrayOutputStream stdErr = new ByteArrayOutputStream();

  @TempDir Path tempDir;

  private Path beaconDir;
  private Path nodeKey;

  @BeforeEach
  void setUp() throws Exception {
    System.setOut(new PrintStream(stdOut, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(stdErr, true, StandardCharsets.UTF_8));
    beaconDir = tempDir.resolve("beacon");
    createArchiveDatabase(DataConfig.builder().dataBasePath(tempDir).build(), beaconDir);
    nodeKey = Files.createDirectories(beaconDir.resolve("kvstore")).resolve("key");
    Files.writeString(nodeKey, "identity");
  }

  @AfterEach
  void tearDown() {
    System.setIn(originalIn);
    System.setOut(originalOut);
    System.setErr(originalErr);
  }

  @Test
  void shouldClearDatabaseWithYes() {
    final int exitCode = run("--data-path=" + tempDir, "--yes");

    assertThat(exitCode).isZero();
    assertThat(databaseFiles(beaconDir)).isEmpty();
    assertThat(nodeKey).exists();
  }

  @Test
  void shouldClearDatabaseWhenConfirmed() {
    setStdIn(" YES \n");

    final int exitCode = run("--data-path=" + tempDir);

    assertThat(exitCode).isZero();
    assertThat(stdOut.toString(StandardCharsets.UTF_8)).contains("(yes/no)");
    assertThat(databaseFiles(beaconDir)).isEmpty();
    assertThat(nodeKey).exists();
  }

  @Test
  void shouldKeepDatabaseWhenNotConfirmed() {
    final List<Path> before = databaseFiles(beaconDir);
    setStdIn("no\n");

    final int exitCode = run("--data-path=" + tempDir);

    assertThat(exitCode).isZero();
    assertThat(stdOut.toString(StandardCharsets.UTF_8)).contains("Nothing was deleted");
    assertThat(databaseFiles(beaconDir)).isNotEmpty().isEqualTo(before);
  }

  @Test
  void shouldKeepDatabaseWhenStdinIsEmpty() {
    final List<Path> before = databaseFiles(beaconDir);
    setStdIn("");

    final int exitCode = run("--data-path=" + tempDir);

    assertThat(exitCode).isZero();
    assertThat(databaseFiles(beaconDir)).isNotEmpty().isEqualTo(before);
  }

  @Test
  void shouldReadDataPathFromEnvironment() {
    beaconNodeCommand =
        new BeaconNodeCommand(
            outputWriter,
            errorWriter,
            Map.of("TEKU_DATA_PATH", tempDir.toString()),
            mock(StartAction.class),
            loggingConfigurator);

    final int exitCode = run("--yes");

    assertThat(exitCode).isZero();
    assertThat(databaseFiles(beaconDir)).isEmpty();
  }

  @Test
  void shouldReadDataPathFromNodeConfigFile() throws Exception {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(configFile, "network: 'minimal'\ndata-path: '" + tempDir + "'\n");

    final int exitCode = run("--config-file=" + configFile, "--yes");

    assertThat(exitCode).isZero();
    assertThat(databaseFiles(beaconDir)).isEmpty();
  }

  @Test
  void shouldReportNothingToClearForMissingDirectory() {
    final Path missing = tempDir.resolve("missing");

    final int exitCode = run("--data-path=" + missing, "--yes");

    assertThat(exitCode).isZero();
    assertThat(stdOut.toString(StandardCharsets.UTF_8)).contains("Nothing to clear");
    assertThat(missing).doesNotExist();
  }

  @Test
  void shouldHonourBeaconDataPath() throws Exception {
    final Path customBeaconDir = tempDir.resolve("custom");
    createArchiveDatabase(
        DataConfig.builder().dataBasePath(tempDir).beaconDataPath(customBeaconDir).build(),
        customBeaconDir);

    final int exitCode =
        run("--data-path=" + tempDir, "--data-beacon-path=" + customBeaconDir, "--yes");

    assertThat(exitCode).isZero();
    assertThat(databaseFiles(customBeaconDir)).isEmpty();
    assertThat(databaseFiles(beaconDir)).isNotEmpty();
  }

  @Test
  void shouldRefuseWhenDatabaseInUse() throws Exception {
    final List<Path> before = databaseFiles(beaconDir);
    final Path lockFile = beaconDir.resolve("db").resolve("LOCK");

    final int exitCode;
    try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        FileLock ignored = channel.lock()) {
      exitCode = run("--data-path=" + tempDir, "--yes");
    }

    assertThat(exitCode).isEqualTo(1);
    assertThat(stdErr.toString(StandardCharsets.UTF_8)).contains("The database is in use");
    assertThat(databaseFiles(beaconDir)).isEqualTo(before);
  }

  @Test
  void shouldKeepNodesFromOpeningDatabaseWhileWaitingForConfirmation() {
    final NodeStartingInputStream stdin =
        new NodeStartingInputStream(beaconDir.resolve("db").resolve("LOCK"), "yes\n");
    System.setIn(stdin);

    final int exitCode = run("--data-path=" + tempDir);

    assertThat(stdin.wasLockRefused()).isTrue();
    assertThat(exitCode).isZero();
    assertThat(databaseFiles(beaconDir)).isEmpty();
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldFailWhenBeaconDirectoryCannotBeRead() throws Exception {
    final List<Path> before = databaseFiles(beaconDir);
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(beaconDir);
    Files.setPosixFilePermissions(beaconDir, Set.of());
    final int exitCode;
    try {
      assumeFalse(Files.exists(beaconDir.resolve("db")), "permissions are not enforced");
      exitCode = run("--data-path=" + tempDir, "--yes");
    } finally {
      Files.setPosixFilePermissions(beaconDir, permissions);
    }

    assertThat(exitCode).isEqualTo(1);
    assertThat(stdOut.toString(StandardCharsets.UTF_8)).doesNotContain("Nothing to clear");
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("Nothing was deleted")
        .doesNotContain("partially deleted");
    assertThat(databaseFiles(beaconDir)).isEqualTo(before);
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldDeleteNothingWhenDatabaseDirectoryCannotBeSearched() throws Exception {
    final List<Path> before = databaseFiles(beaconDir);
    final Path dbDir = beaconDir.resolve("db");
    final Path lockFile = dbDir.resolve("LOCK");
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dbDir);
    Files.setPosixFilePermissions(dbDir, Set.of());
    final int exitCode;
    try {
      assumeFalse(Files.exists(lockFile), "permissions are not enforced");
      exitCode = run("--data-path=" + tempDir, "--yes");
    } finally {
      Files.setPosixFilePermissions(dbDir, permissions);
    }

    assertThat(exitCode).isEqualTo(1);
    assertThat(databaseFiles(beaconDir)).isEqualTo(before);
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("Permission denied: " + lockFile)
        .contains("Nothing was deleted");
  }

  @Test
  void shouldDeleteNothingWhenLockCheckFails() throws Exception {
    final Path lockFile = beaconDir.resolve("db").resolve("LOCK");
    Files.delete(lockFile);
    Files.createDirectory(lockFile);
    final List<Path> before = databaseFiles(beaconDir);

    final int exitCode = run("--data-path=" + tempDir, "--yes");

    assertThat(exitCode).isEqualTo(1);
    assertThat(databaseFiles(beaconDir)).isEqualTo(before);
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("Nothing was deleted")
        .doesNotContain("partially deleted");
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldWarnOfPartialDeletionWhenDatabaseDirectoryCannotBeListed() throws Exception {
    final Path dbDir = beaconDir.resolve("db");
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dbDir);
    Files.setPosixFilePermissions(dbDir, PosixFilePermissions.fromString("-wx------"));
    final int exitCode;
    try {
      assumeFalse(Files.isReadable(dbDir), "permissions are not enforced");
      exitCode = run("--data-path=" + tempDir, "--yes");
    } finally {
      Files.setPosixFilePermissions(dbDir, permissions);
    }

    assertThat(exitCode).isEqualTo(1);
    // Deleted first, so the next start refuses what is left of the database
    assertThat(beaconDir.resolve("db.version")).doesNotExist();
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains("Permission denied: " + dbDir)
        .contains("partially deleted")
        .contains("run clear-database again before starting Teku");
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldNameFirstFilesThatCouldNotBeDeleted() throws Exception {
    final Path dbDir = beaconDir.resolve("db");
    for (int i = 0; i < 20; i++) {
      Files.writeString(dbDir.resolve(String.format("extra-%02d", i)), "x");
    }
    final List<String> undeletable;
    try (Stream<Path> files = Files.walk(dbDir)) {
      undeletable =
          files
              .filter(file -> !file.equals(dbDir))
              .sorted(Comparator.reverseOrder())
              .map(Path::toString)
              .toList();
    }
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dbDir);
    Files.setPosixFilePermissions(dbDir, PosixFilePermissions.fromString("r-x------"));
    final int exitCode;
    try {
      assumeFalse(Files.isWritable(dbDir), "permissions are not enforced");
      exitCode = run("--data-path=" + tempDir, "--yes");
    } finally {
      Files.setPosixFilePermissions(dbDir, permissions);
    }

    assertThat(exitCode).isEqualTo(1);
    assertThat(stdErr.toString(StandardCharsets.UTF_8))
        .contains(undeletable.get(0))
        .contains(undeletable.get(9))
        .doesNotContain(undeletable.get(10))
        .contains("and " + (undeletable.size() - 10) + " more")
        .doesNotContain("DirectoryNotEmptyException")
        .contains("partially deleted");
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldReportWhereNextDatabaseGoesWhenDatabaseDirectoryIsLink() throws Exception {
    final Path otherDisk = Files.createDirectory(tempDir.resolve("otherDisk"));
    final Path target = Files.move(beaconDir.resolve("db"), otherDisk.resolve("db"));
    final Path link = Files.createSymbolicLink(beaconDir.resolve("db"), target);

    final int exitCode = run("--data-path=" + tempDir, "--yes");

    assertThat(exitCode).isZero();
    assertThat(Files.exists(link, LinkOption.NOFOLLOW_LINKS)).isFalse();
    assertThat(target.resolve("CURRENT")).exists();
    assertThat(stdOut.toString(StandardCharsets.UTF_8))
        .contains(target.toString())
        .contains("will be created in " + link);
  }

  private int run(final String... args) {
    final String[] fullArgs = new String[args.length + 1];
    fullArgs[0] = "clear-database";
    System.arraycopy(args, 0, fullArgs, 1, args.length);
    return beaconNodeCommand.parse(fullArgs);
  }

  private void setStdIn(final String input) {
    System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
  }

  private static List<Path> databaseFiles(final Path beaconDataDirectory) {
    try {
      return BeaconDatabaseFiles.forBeaconDataDirectory(beaconDataDirectory).existingFiles();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void createArchiveDatabase(
      final DataConfig dataConfig, final Path beaconDataDirectory) throws Exception {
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
    try (Database database = databaseFactory.createDatabase()) {
      assertThat(database).isNotNull();
    }
    assertThat(BeaconDatabaseFiles.databaseExists(beaconDataDirectory)).isTrue();
  }

  /**
   * Answers the confirmation prompt, but first tries to take the database lock as a starting node
   * would.
   */
  private static class NodeStartingInputStream extends InputStream {
    private final Path lockFile;
    private final InputStream answer;
    private Boolean lockRefused;

    NodeStartingInputStream(final Path lockFile, final String answer) {
      this.lockFile = lockFile;
      this.answer = new ByteArrayInputStream(answer.getBytes(StandardCharsets.UTF_8));
    }

    boolean wasLockRefused() {
      return Boolean.TRUE.equals(lockRefused);
    }

    @Override
    public int read() throws IOException {
      tryLockOnce();
      return answer.read();
    }

    @Override
    public int read(final byte[] buffer, final int offset, final int length) throws IOException {
      tryLockOnce();
      return answer.read(buffer, offset, length);
    }

    private void tryLockOnce() throws IOException {
      if (lockRefused != null) {
        return;
      }
      try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
        final FileLock lock = channel.tryLock();
        lockRefused = lock == null;
        if (lock != null) {
          lock.release();
        }
      } catch (final OverlappingFileLockException e) {
        // Held by the command, which runs in this process
        lockRefused = true;
      }
    }
  }
}
