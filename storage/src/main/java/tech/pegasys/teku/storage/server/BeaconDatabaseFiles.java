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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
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
   * Database members in deletion order, chosen so that a deletion that stops part way neither lets
   * the next start run on what is left nor keeps an Ephemery reset from being done again:
   *
   * <ul>
   *   <li>{@code db.version} goes first: from then on the next start refuses the database directory
   *       left without it.
   *   <li>{@code db} is the last database directory, so it is there for as long as any data is.
   *   <li>{@code network.yml}, which is how an Ephemery reset is detected, outlives the data; an
   *       earlier Ephemery period is detected before the database version is checked.
   *   <li>The storage mode goes last, so a repeated Ephemery reset keeps the node's mode.
   * </ul>
   */
  private static final List<String> MEMBERS =
      List.of(
          DB_VERSION_FILENAME,
          BLOB_DB_MODE_FILENAME,
          METADATA_FILENAME,
          ARCHIVE_PATH,
          DB_PATH,
          NETWORK_FILENAME,
          STORAGE_MODE_FILENAME);

  private static final List<String> DATABASE_DIRECTORIES = List.of(DB_PATH, ARCHIVE_PATH);

  private static final boolean IS_WINDOWS =
      System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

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
   * Takes the lock that RocksDB and LevelDB hold on the {@code LOCK} file of a database directory
   * for as long as they have the database open, on every database directory that has one. While the
   * returned lock is held, a node cannot open the database. A database leaves its {@code LOCK} file
   * behind when it is closed; none is created here.
   *
   * @throws DatabaseInUseException if a node has the database open
   * @throws AccessDeniedException if a {@code LOCK} file cannot be reached or opened, so it cannot
   *     be determined whether its database is in use
   */
  public DatabaseLock lock() throws IOException {
    final List<FileChannel> channels = new ArrayList<>();
    try {
      for (final String databaseDirectory : DATABASE_DIRECTORIES) {
        final Path lockFile = beaconDataDirectory.resolve(databaseDirectory).resolve(LOCK_FILENAME);
        lockIfPresent(lockFile).ifPresent(channels::add);
      }
    } catch (final IOException | RuntimeException e) {
      closeAll(channels).ifPresent(e::addSuppressed);
      throw e;
    }
    return new DatabaseLock(channels);
  }

  /**
   * Deletes every database member, in order, stopping at the first that cannot be deleted. Nothing
   * outside the beacon data directory is deleted: a member that is a symbolic link, for example a
   * database directory moved to another disk, is removed as a link and its target is left
   * untouched.
   */
  public void delete() throws IOException {
    for (final Path member : existingFiles()) {
      deleteRecursively(member);
    }
  }

  /**
   * Deletes every database member, as {@link #delete()} does, while {@code lock} keeps nodes from
   * opening the database: a node that starts meanwhile fails to open it instead of running on files
   * that are being deleted. On Windows, where a file held open cannot be deleted, the lock is
   * released first.
   */
  public void delete(final DatabaseLock lock) throws IOException {
    if (IS_WINDOWS) {
      lock.close();
    }
    delete();
  }

  /**
   * Deletes a file or directory tree without following symbolic links. A directory holding a file
   * that could not be deleted is not empty, so it is not tried.
   *
   * @throws FileSystemException naming {@code path}, the number of files that could not be deleted
   *     and the first of them, with every failure attached as a suppressed exception
   */
  private static void deleteRecursively(final Path path) throws IOException {
    final List<Path> paths;
    try (Stream<Path> walk = Files.walk(path)) {
      paths = walk.sorted(Comparator.reverseOrder()).toList();
    } catch (final UncheckedIOException e) {
      throw e.getCause();
    }
    final List<IOException> failures = new ArrayList<>();
    final Set<Path> keptDirectories = new HashSet<>();
    for (final Path file : paths) {
      if (keptDirectories.contains(file)) {
        continue;
      }
      try {
        Files.delete(file);
      } catch (final IOException e) {
        failures.add(e);
        for (Path directory = file.getParent();
            directory != null && directory.startsWith(path);
            directory = directory.getParent()) {
          keptDirectories.add(directory);
        }
      }
    }
    if (!failures.isEmpty()) {
      final FileSystemException failure =
          new FileSystemException(
              path.toString(),
              null,
              "failed to delete "
                  + failures.size()
                  + (failures.size() == 1 ? " file" : " files")
                  + ", first "
                  + failures.getFirst());
      failures.forEach(failure::addSuppressed);
      throw failure;
    }
  }

  /**
   * @return the channel holding the lock, or empty if there is no {@code LOCK} file
   */
  private static Optional<FileChannel> lockIfPresent(final Path lockFile) throws IOException {
    // Opened without checking first that it exists: an existence check reports false when the
    // database directory cannot be searched, which would let a database in use be deleted.
    final FileChannel channel;
    try {
      channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
    } catch (final NoSuchFileException e) {
      // No database directory, or a database that has never been opened
      return Optional.empty();
    }
    try {
      if (channel.tryLock() != null) {
        return Optional.of(channel);
      }
    } catch (final OverlappingFileLockException e) {
      // Held by this process
    } catch (final IOException | RuntimeException e) {
      closeAll(List.of(channel)).ifPresent(e::addSuppressed);
      throw e;
    }
    channel.close();
    throw new DatabaseInUseException(lockFile);
  }

  /**
   * Closes every channel, which releases the locks taken through them.
   *
   * @return the first failure, with any later ones suppressed
   */
  private static Optional<IOException> closeAll(final List<FileChannel> channels) {
    IOException failure = null;
    for (final FileChannel channel : channels) {
      try {
        channel.close();
      } catch (final IOException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    return Optional.ofNullable(failure);
  }

  /** The locks on the {@code LOCK} files of a database, as a node holds them while it is open. */
  public static final class DatabaseLock implements AutoCloseable {
    private final List<FileChannel> channels;

    private DatabaseLock(final List<FileChannel> channels) {
      this.channels = channels;
    }

    /** Releases the locks. Closing again has no effect. */
    @Override
    public void close() {
      closeAll(channels)
          .ifPresent(
              e -> {
                throw new UncheckedIOException("Failed to release the database lock", e);
              });
    }
  }
}
