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

package tech.pegasys.teku.storage.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.storage.server.BeaconDatabaseFiles.DatabaseLock;

class BeaconDatabaseFilesTest {

  private static final List<String> SIDE_FILES =
      List.of(
          "db.version", "data-storage-mode.txt", "blob-db-mode.txt", "metadata.yml", "network.yml");

  @TempDir Path beaconDir;

  @Test
  void existingFiles_shouldListOnlyPresentMembersInDeletionOrder() throws IOException {
    Files.createDirectory(beaconDir.resolve("db"));
    Files.createFile(beaconDir.resolve("db.version"));
    Files.createFile(beaconDir.resolve("blob-db-mode.txt"));
    Files.createDirectory(beaconDir.resolve("kvstore"));
    Files.createFile(beaconDir.resolve("ee-jwt-secret.hex"));

    assertThat(BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir).existingFiles())
        .containsExactly(
            beaconDir.resolve("db"),
            beaconDir.resolve("db.version"),
            beaconDir.resolve("blob-db-mode.txt"));
  }

  @Test
  void existingFiles_shouldListDatabaseDirectoriesFirstAndNetworkAndStorageModeLast()
      throws IOException {
    for (final String file : SIDE_FILES) {
      Files.createFile(beaconDir.resolve(file));
    }
    Files.createDirectory(beaconDir.resolve("db"));
    Files.createDirectory(beaconDir.resolve("archive"));

    // A deletion that stops part way keeps what the next start needs to repeat it: the database
    // version, the network that triggers an Ephemery reset and the storage mode
    assertThat(BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir).existingFiles())
        .containsExactly(
            beaconDir.resolve("db"),
            beaconDir.resolve("archive"),
            beaconDir.resolve("db.version"),
            beaconDir.resolve("blob-db-mode.txt"),
            beaconDir.resolve("metadata.yml"),
            beaconDir.resolve("network.yml"),
            beaconDir.resolve("data-storage-mode.txt"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"db", "archive"})
  @DisabledOnOs(WINDOWS)
  void delete_shouldKeepSideFilesWhenDatabaseDirectoryCannotBeDeleted(
      final String undeletableDirectory) throws IOException {
    for (final String file : SIDE_FILES) {
      Files.createFile(beaconDir.resolve(file));
    }
    for (final String directory : List.of("db", "archive")) {
      Files.createDirectory(beaconDir.resolve(directory));
      Files.writeString(beaconDir.resolve(directory).resolve("CURRENT"), "x");
    }
    final Path directory = beaconDir.resolve(undeletableDirectory);
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);
    Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-x------"));
    try {
      assumeFalse(Files.isWritable(directory), "permissions are not enforced");
      final BeaconDatabaseFiles databaseFiles =
          BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

      assertThatThrownBy(databaseFiles::delete).isInstanceOf(FileSystemException.class);
    } finally {
      Files.setPosixFilePermissions(directory, permissions);
    }

    assertThat(directory.resolve("CURRENT")).exists();
    for (final String file : SIDE_FILES) {
      assertThat(beaconDir.resolve(file)).exists();
    }
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void existingFiles_shouldFailWhenBeaconDirectoryCannotBeRead() throws IOException {
    Files.createDirectory(beaconDir.resolve("db"));
    Files.createFile(beaconDir.resolve("db.version"));
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(beaconDir);
    Files.setPosixFilePermissions(beaconDir, Set.of());
    try {
      assumeFalse(Files.exists(beaconDir.resolve("db")), "permissions are not enforced");
      final BeaconDatabaseFiles databaseFiles =
          BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

      assertThatThrownBy(databaseFiles::existingFiles)
          .isInstanceOf(AccessDeniedException.class)
          .hasMessageStartingWith(beaconDir.resolve("db") + ": ");
    } finally {
      Files.setPosixFilePermissions(beaconDir, permissions);
    }
  }

  @Test
  void delete_shouldRemoveAllMembersAndKeepOtherFiles() throws IOException {
    final List<String> members =
        List.of(
            "db.version",
            "data-storage-mode.txt",
            "blob-db-mode.txt",
            "metadata.yml",
            "network.yml");
    for (final String member : members) {
      Files.writeString(beaconDir.resolve(member), "x");
    }
    Files.createDirectories(beaconDir.resolve("db").resolve("sub"));
    Files.writeString(beaconDir.resolve("db").resolve("sub").resolve("000001.sst"), "x");
    Files.createDirectory(beaconDir.resolve("archive"));
    Files.writeString(beaconDir.resolve("archive").resolve("000002.sst"), "x");
    Files.createDirectory(beaconDir.resolve("kvstore"));
    Files.writeString(beaconDir.resolve("kvstore").resolve("key"), "x");
    Files.writeString(beaconDir.resolve("ee-jwt-secret.hex"), "x");

    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);
    databaseFiles.delete();

    for (final String member : members) {
      assertThat(beaconDir.resolve(member)).doesNotExist();
    }
    assertThat(beaconDir.resolve("db")).doesNotExist();
    assertThat(beaconDir.resolve("archive")).doesNotExist();
    assertThat(beaconDir.resolve("kvstore").resolve("key")).exists();
    assertThat(beaconDir.resolve("ee-jwt-secret.hex")).exists();
    assertThat(databaseFiles.existingFiles()).isEmpty();
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void delete_shouldRemoveSymlinkedDatabaseDirectoryButNotItsTarget(@TempDir final Path otherDisk)
      throws IOException {
    final Path target = Files.createDirectory(otherDisk.resolve("db"));
    Files.writeString(target.resolve("CURRENT"), "x");
    final Path link = Files.createSymbolicLink(beaconDir.resolve("db"), target);

    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);
    databaseFiles.delete();

    assertThat(Files.exists(link, LinkOption.NOFOLLOW_LINKS)).isFalse();
    assertThat(target.resolve("CURRENT")).exists();
    assertThat(databaseFiles.existingFiles()).isEmpty();
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void delete_shouldRemoveDanglingSymlinkedDatabaseDirectory(@TempDir final Path otherDisk)
      throws IOException {
    final Path link =
        Files.createSymbolicLink(beaconDir.resolve("db"), otherDisk.resolve("missing"));

    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);
    assertThat(databaseFiles.existingFiles()).containsExactly(link);
    databaseFiles.delete();

    assertThat(Files.exists(link, LinkOption.NOFOLLOW_LINKS)).isFalse();
  }

  @Test
  void delete_shouldSucceedWhenNothingExists() throws IOException {
    BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir).delete();

    assertThat(beaconDir).isEmptyDirectory();
  }

  @Test
  void lock_shouldHoldStaleLockFileUntilClosed() throws IOException {
    final Path lockFile = createLockFile("db");

    try (DatabaseLock ignored = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir).lock()) {
      assertThat(isLockedByThisProcess(lockFile)).isTrue();
    }
    assertThat(isLockedByThisProcess(lockFile)).isFalse();
  }

  @Test
  void lock_shouldFailWhenHotDatabaseInUse() throws IOException {
    final Path lockFile = createLockFile("db");
    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

    try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        FileLock ignored = channel.lock()) {
      assertThatThrownBy(databaseFiles::lock)
          .isInstanceOf(DatabaseInUseException.class)
          .hasMessageContaining(lockFile.toString());
    }
  }

  @Test
  void lock_shouldReleaseHotDatabaseWhenArchiveDatabaseInUse() throws IOException {
    final Path hotLockFile = createLockFile("db");
    final Path archiveLockFile = createLockFile("archive");
    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

    try (FileChannel channel = FileChannel.open(archiveLockFile, StandardOpenOption.WRITE);
        FileLock ignored = channel.lock()) {
      assertThatThrownBy(databaseFiles::lock)
          .isInstanceOf(DatabaseInUseException.class)
          .hasMessageContaining(archiveLockFile.toString());
    }
    assertThat(isLockedByThisProcess(hotLockFile)).isFalse();
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void lock_shouldFailWhenDatabaseDirectoryCannotBeSearched() throws IOException {
    final Path lockFile = createLockFile("db");
    final Path dbDir = beaconDir.resolve("db");
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dbDir);
    Files.setPosixFilePermissions(dbDir, Set.of());
    try {
      assumeFalse(Files.exists(lockFile), "permissions are not enforced");
      final BeaconDatabaseFiles databaseFiles =
          BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

      assertThatThrownBy(databaseFiles::lock)
          .isInstanceOf(AccessDeniedException.class)
          .hasMessageContaining(lockFile.toString());
    } finally {
      Files.setPosixFilePermissions(dbDir, permissions);
    }
  }

  @Test
  void lock_shouldNotCreateLockFile() throws IOException {
    Files.createDirectory(beaconDir.resolve("db"));

    try (DatabaseLock ignored = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir).lock()) {
      assertThat(beaconDir.resolve("db").resolve("LOCK")).doesNotExist();
    }
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void delete_shouldKeepDatabaseLockedUntilLockIsClosed(@TempDir final Path otherDisk)
      throws IOException {
    // A database directory that is a link keeps its LOCK file reachable after the deletion
    final Path target = Files.createDirectory(otherDisk.resolve("db"));
    final Path lockFile = Files.createFile(target.resolve("LOCK"));
    Files.createSymbolicLink(beaconDir.resolve("db"), target);
    final BeaconDatabaseFiles databaseFiles = BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

    try (DatabaseLock lock = databaseFiles.lock()) {
      databaseFiles.delete(lock);

      assertThat(databaseFiles.existingFiles()).isEmpty();
      assertThat(isLockedByThisProcess(lockFile)).isTrue();
    }
    assertThat(isLockedByThisProcess(lockFile)).isFalse();
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void delete_shouldReportFailedFilesButNotTheDirectoriesHoldingThem() throws IOException {
    final Path subDir = Files.createDirectories(beaconDir.resolve("db").resolve("sub"));
    Files.createFile(subDir.resolve("a"));
    final Path firstFailure = Files.createFile(subDir.resolve("b"));
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(subDir);
    Files.setPosixFilePermissions(subDir, PosixFilePermissions.fromString("r-x------"));
    try {
      assumeFalse(Files.isWritable(subDir), "permissions are not enforced");
      final BeaconDatabaseFiles databaseFiles =
          BeaconDatabaseFiles.forBeaconDataDirectory(beaconDir);

      assertThatThrownBy(databaseFiles::delete)
          .isInstanceOf(FileSystemException.class)
          .hasMessageContaining("failed to delete 2 files")
          .hasMessageContaining(firstFailure.toString())
          .satisfies(e -> assertThat(e.getSuppressed()).hasSize(2));
    } finally {
      Files.setPosixFilePermissions(subDir, permissions);
    }
  }

  @Test
  void databaseExists_shouldFollowDbDirectory() throws IOException {
    Files.createDirectory(beaconDir.resolve("kvstore"));
    assertThat(BeaconDatabaseFiles.databaseExists(beaconDir)).isFalse();

    Files.createDirectory(beaconDir.resolve("db"));
    assertThat(BeaconDatabaseFiles.databaseExists(beaconDir)).isTrue();
  }

  /** Whether this JVM holds a lock on the file: any other lock this JVM takes on it overlaps. */
  private static boolean isLockedByThisProcess(final Path lockFile) throws IOException {
    try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
      final FileLock lock = channel.tryLock();
      if (lock != null) {
        lock.release();
      }
      return false;
    } catch (final OverlappingFileLockException e) {
      return true;
    }
  }

  private Path createLockFile(final String databaseDirectory) throws IOException {
    final Path directory = Files.createDirectories(beaconDir.resolve(databaseDirectory));
    return Files.createFile(directory.resolve("LOCK"));
  }
}
