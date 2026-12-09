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

import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.ARCHIVE_PATH;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.BLOB_DB_MODE_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.DB_PATH;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.DB_VERSION_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.METADATA_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.NETWORK_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.STORAGE_MODE_FILENAME;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The files that make up a beacon chain database inside the beacon data directory: the database
 * directories and the side files recording how the database was created.
 *
 * <p>Everything else in the beacon data directory, such as the node identity in {@code kvstore} and
 * a generated execution engine JWT secret, is not part of the database and is never touched.
 */
public class BeaconDatabaseFiles {

  private static final String LOCK_FILENAME = "LOCK";

  /**
   * Database members in deletion order. Side files go before the database directories, so a
   * deletion that stops part way leaves the database directory without {@code db.version} and the
   * node refuses to start, rather than opening a partially deleted database.
   */
  private static final List<String> MEMBERS =
      List.of(
          DB_VERSION_FILENAME,
          STORAGE_MODE_FILENAME,
          BLOB_DB_MODE_FILENAME,
          METADATA_FILENAME,
          NETWORK_FILENAME,
          ARCHIVE_PATH,
          DB_PATH);

  private static final List<String> DATABASE_DIRECTORIES = List.of(DB_PATH, ARCHIVE_PATH);

  private final Path beaconDataDirectory;

  private BeaconDatabaseFiles(final Path beaconDataDirectory) {
    this.beaconDataDirectory = beaconDataDirectory;
  }

  public static BeaconDatabaseFiles forBeaconDataDirectory(final Path beaconDataDirectory) {
    return new BeaconDatabaseFiles(beaconDataDirectory);
  }

  /**
   * @return whether a database has been created in the beacon data directory. Only the database
   *     directory counts: the beacon data directory itself also holds files that outlive the
   *     database, such as the node identity.
   */
  public static boolean databaseExists(final Path beaconDataDirectory) {
    return Files.exists(beaconDataDirectory.resolve(DB_PATH));
  }

  public Path getBeaconDataDirectory() {
    return beaconDataDirectory;
  }

  /**
   * @return the database members present on disk, in deletion order. A member that is a symbolic
   *     link is listed even when its target is missing.
   * @throws AccessDeniedException if it cannot be determined whether a member exists, typically
   *     because the beacon data directory belongs to another user
   */
  public List<Path> existingFiles() throws IOException {
    final List<Path> existingFiles = new ArrayList<>();
    for (final String member : MEMBERS) {
      final Path path = beaconDataDirectory.resolve(member);
      if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        existingFiles.add(path);
      } else if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
        throw new AccessDeniedException(
            path.toString(), null, "cannot determine whether it exists");
      }
    }
    return existingFiles;
  }

  /**
   * Checks whether a running node has the database open. RocksDB and LevelDB hold an exclusive lock
   * on the {@code LOCK} file of every open database directory for as long as it is open, and leave
   * the file behind when they close it.
   *
   * @return the {@code LOCK} file of the first database directory that is in use
   * @throws AccessDeniedException if a {@code LOCK} file cannot be reached or opened, so it cannot
   *     be determined whether its database is in use
   */
  public Optional<Path> findLockedDatabase() throws IOException {
    for (final String databaseDirectory : DATABASE_DIRECTORIES) {
      final Path lockFile = beaconDataDirectory.resolve(databaseDirectory).resolve(LOCK_FILENAME);
      if (isLocked(lockFile)) {
        return Optional.of(lockFile);
      }
    }
    return Optional.empty();
  }

  /**
   * Deletes every database member. Nothing outside the beacon data directory is deleted: a member
   * that is a symbolic link, for example a database directory moved to another disk, is removed as
   * a link and its target is left untouched.
   */
  public void delete() throws IOException {
    for (final Path member : existingFiles()) {
      deleteRecursively(member);
    }
  }

  /**
   * Deletes a file or directory tree without following symbolic links.
   *
   * @throws FileSystemException naming {@code path}, with every file that could not be deleted
   *     attached as a suppressed exception
   */
  private static void deleteRecursively(final Path path) throws IOException {
    final List<Path> paths;
    try (Stream<Path> walk = Files.walk(path)) {
      paths = walk.sorted(Comparator.reverseOrder()).toList();
    } catch (final UncheckedIOException e) {
      throw e.getCause();
    }
    FileSystemException failure = null;
    for (final Path file : paths) {
      try {
        Files.delete(file);
      } catch (final IOException e) {
        if (failure == null) {
          failure =
              new FileSystemException(path.toString(), null, "failed to delete one or more files");
        }
        failure.addSuppressed(e);
      }
    }
    if (failure != null) {
      throw failure;
    }
  }

  private static boolean isLocked(final Path lockFile) throws IOException {
    // Opened without checking first that it exists: an existence check reports false when the
    // database directory cannot be searched, which would let a database in use be deleted.
    // The lock is released before returning: an open file cannot be deleted on Windows.
    try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
      final FileLock lock = channel.tryLock();
      if (lock == null) {
        return true;
      }
      lock.release();
      return false;
    } catch (final NoSuchFileException e) {
      // No database directory, or a database that has never been opened
      return false;
    } catch (final OverlappingFileLockException e) {
      // Held by this process
      return true;
    }
  }
}
