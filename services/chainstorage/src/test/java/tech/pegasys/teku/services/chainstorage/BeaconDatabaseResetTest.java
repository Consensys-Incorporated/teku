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

import static java.nio.file.Files.createTempDirectory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.condition.OS.WINDOWS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.storage.server.StateStorageMode.ARCHIVE;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.ARCHIVE_PATH;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.BLOB_DB_MODE_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.DB_PATH;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.DB_VERSION_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.METADATA_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.NETWORK_FILENAME;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.SLASHING_PROTECTION_PATH;
import static tech.pegasys.teku.storage.server.VersionedDatabaseFactory.STORAGE_MODE_FILENAME;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.service.serviceutils.ServiceConfig;
import tech.pegasys.teku.service.serviceutils.layout.DataConfig;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseVersion;
import tech.pegasys.teku.storage.server.StorageConfiguration;
import tech.pegasys.teku.storage.server.VersionedDatabaseFactory;
import tech.pegasys.teku.storage.server.network.EphemeryException;

class BeaconDatabaseResetTest {

  @Mock private ServiceConfig serviceConfig;

  @Mock private VersionedDatabaseFactory dbFactory;

  @Mock private DataDirLayout dataDirLayout;
  private Path beaconDataDir;
  private Path dbDataDir;
  private Path resolvedSlashProtectionDir;
  private Path networkFilePath;
  @Mock private Database database;

  private BeaconDatabaseReset beaconDatabaseReset;

  @BeforeEach
  void setUp() throws IOException {
    MockitoAnnotations.openMocks(this);
    beaconDatabaseReset = spy(new BeaconDatabaseReset());
    beaconDataDir = createTempDirectory("beacon");
    dbDataDir = beaconDataDir.resolve(DB_PATH);
    Files.createDirectory(dbDataDir);
    Path networkFile = beaconDataDir.resolve(NETWORK_FILENAME);
    Files.createFile(networkFile);
    networkFilePath = networkFile;

    final Path validatorDataDir = createTempDirectory("validator");
    resolvedSlashProtectionDir = validatorDataDir.resolve(SLASHING_PROTECTION_PATH);

    when(serviceConfig.getDataDirLayout()).thenReturn(dataDirLayout);
    when(dataDirLayout.getBeaconDataDirectory()).thenReturn(beaconDataDir);
    when(dataDirLayout.getValidatorDataDirectory()).thenReturn(validatorDataDir);
    when(dataDirLayout.getValidatorDataDirectory().resolve(SLASHING_PROTECTION_PATH))
        .thenReturn(resolvedSlashProtectionDir);
  }

  @Test
  void shouldResetDatabaseFilesAndSlashingProtectionAndCreateDatabase() throws IOException {
    final Path archiveDir = Files.createDirectory(beaconDataDir.resolve(ARCHIVE_PATH));
    Files.createFile(archiveDir.resolve("CURRENT"));
    final List<Path> databaseFiles =
        List.of(
            dbDataDir,
            archiveDir,
            networkFilePath,
            Files.createFile(beaconDataDir.resolve(DB_VERSION_FILENAME)),
            Files.createFile(beaconDataDir.resolve(STORAGE_MODE_FILENAME)),
            Files.createFile(beaconDataDir.resolve(BLOB_DB_MODE_FILENAME)),
            Files.createFile(beaconDataDir.resolve(METADATA_FILENAME)));
    final Path kvStoreDir = Files.createDirectory(beaconDataDir.resolve("kvstore"));
    final Path jwtSecret = Files.createFile(beaconDataDir.resolve("ee-jwt-secret.hex"));
    Files.createDirectories(resolvedSlashProtectionDir);
    Files.createFile(resolvedSlashProtectionDir.resolve("slashing-protection.yml"));

    when(dbFactory.createDatabase()).thenReturn(database);

    final Database result =
        beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, dbFactory);

    for (final Path databaseFile : databaseFiles) {
      assertFalse(Files.exists(databaseFile), databaseFile + " should be deleted");
    }
    assertFalse(Files.exists(resolvedSlashProtectionDir));
    assertTrue(Files.exists(kvStoreDir));
    assertTrue(Files.exists(jwtSecret));
    verify(dbFactory).createDatabase();
    verifyNoMoreInteractions(dbFactory);
    assertEquals(database, result);
  }

  @Test
  void shouldRecreateDatabaseWithStoredStorageModeAndConfiguredVersion(@TempDir final Path dataDir)
      throws Exception {
    final Path beaconDir = dataDir.resolve("beacon");
    when(dataDirLayout.getBeaconDataDirectory()).thenReturn(beaconDir);
    // The previous period's database: V5 keeps its finalized data in a separate archive database
    try (Database ignored =
        databaseFactory(
                beaconDir,
                storageConfigBuilder(beaconDir)
                    .dataStorageMode(ARCHIVE)
                    .dataStorageCreateDbVersion(DatabaseVersion.V5))
            .createDatabase()) {
      assertTrue(Files.exists(beaconDir.resolve(ARCHIVE_PATH).resolve("CURRENT")));
    }
    final Path previousPeriodData =
        Files.writeString(beaconDir.resolve(ARCHIVE_PATH).resolve("previous-period"), "x");
    // As on a restart: the storage mode is not configured, so it is read from the database
    final VersionedDatabaseFactory restartFactory =
        databaseFactory(beaconDir, storageConfigBuilder(beaconDir));

    try (Database database =
        beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, restartFactory)) {
      assertEquals(ARCHIVE, restartFactory.getStateStorageMode());
      assertTrue(Files.exists(beaconDir.resolve(DB_PATH).resolve("CURRENT")));
      assertNotNull(database);
    }

    assertFalse(Files.exists(previousPeriodData));
    assertFalse(Files.exists(beaconDir.resolve(ARCHIVE_PATH)));
    assertEquals(
        DatabaseVersion.DEFAULT_VERSION.getValue(),
        Files.readString(beaconDir.resolve(DB_VERSION_FILENAME)).trim());
    assertEquals(ARCHIVE.name(), Files.readString(beaconDir.resolve(STORAGE_MODE_FILENAME)).trim());
  }

  @Test
  void shouldThrowInvalidConfigurationExceptionWhenDirectoryDeletionFails() throws IOException {
    doThrow(new IOException("Failed to delete directory"))
        .when(beaconDatabaseReset)
        .deleteDatabaseFiles(beaconDataDir);
    final InvalidConfigurationException exception =
        assertThrows(
            InvalidConfigurationException.class,
            () -> {
              beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, dbFactory);
            });
    assertEquals(
        "The existing ephemery database was old, and was unable to reset it.",
        exception.getMessage());
    verify(dbFactory, never()).createDatabase();
    // The database goes last: until it is deleted, the next start detects the reset again
    final InOrder inOrder = inOrder(beaconDatabaseReset);
    inOrder.verify(beaconDatabaseReset).deleteDirectoryRecursively(resolvedSlashProtectionDir);
    inOrder.verify(beaconDatabaseReset).deleteDatabaseFiles(beaconDataDir);
  }

  @ParameterizedTest
  @ValueSource(strings = {DB_PATH, ARCHIVE_PATH})
  @DisabledOnOs(WINDOWS)
  void shouldResetAgainOnNextStartWhenDeletingDatabaseFails(
      final String undeletableDirectory, @TempDir final Path dataDir) throws Exception {
    final Path beaconDir = dataDir.resolve("beacon");
    when(dataDirLayout.getBeaconDataDirectory()).thenReturn(beaconDir);
    createPreviousPeriodDatabase(beaconDir, DatabaseVersion.V5);
    final Path directory = beaconDir.resolve(undeletableDirectory);
    final VersionedDatabaseFactory firstStart = ephemeryDatabaseFactory(beaconDir);

    assertResetFailsWhileUndeletable(directory, firstStart);

    final VersionedDatabaseFactory nextStart = ephemeryDatabaseFactory(beaconDir);
    assertThrows(EphemeryException.class, nextStart::createDatabase);
    assertResetCompletes(beaconDir, nextStart);
  }

  @Test
  @DisabledOnOs(WINDOWS)
  void shouldResetAgainOnNextStartWhenDeletingSlashingProtectionFails(@TempDir final Path dataDir)
      throws Exception {
    final Path beaconDir = dataDir.resolve("beacon");
    when(dataDirLayout.getBeaconDataDirectory()).thenReturn(beaconDir);
    createPreviousPeriodDatabase(beaconDir, DatabaseVersion.V6);
    Files.createDirectories(resolvedSlashProtectionDir);
    Files.writeString(resolvedSlashProtectionDir.resolve("validator.yml"), "x");
    final VersionedDatabaseFactory firstStart = ephemeryDatabaseFactory(beaconDir);

    assertResetFailsWhileUndeletable(resolvedSlashProtectionDir, firstStart);

    final VersionedDatabaseFactory nextStart = ephemeryDatabaseFactory(beaconDir);
    assertThrows(EphemeryException.class, nextStart::createDatabase);
    assertResetCompletes(beaconDir, nextStart);
    assertFalse(Files.exists(resolvedSlashProtectionDir));
  }

  @Test
  void shouldThrowInvalidConfigurationExceptionWhenDatabaseCreationFails() throws IOException {
    doNothing().when(beaconDatabaseReset).deleteDatabaseFiles(beaconDataDir);
    doNothing().when(beaconDatabaseReset).deleteDirectoryRecursively(resolvedSlashProtectionDir);
    when(dbFactory.createDatabase()).thenThrow(new RuntimeException("Database creation failed"));
    final InvalidConfigurationException exception =
        assertThrows(
            InvalidConfigurationException.class,
            () -> {
              beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, dbFactory);
            });
    assertEquals(
        "The existing ephemery database was old, and was unable to reset it.",
        exception.getMessage());
    verify(beaconDatabaseReset).deleteDatabaseFiles(beaconDataDir);
    verify(beaconDatabaseReset).deleteDirectoryRecursively(resolvedSlashProtectionDir);
    verify(dbFactory).createDatabase();
  }

  @Test
  void clearBeaconDatabase_shouldDeleteBeaconFilesOnly() throws IOException {
    // Create beacon chain files
    final Path archiveDir = beaconDataDir.resolve(ARCHIVE_PATH);
    Files.createDirectory(archiveDir);
    final Path metadataFile = beaconDataDir.resolve(METADATA_FILENAME);
    Files.createFile(metadataFile);
    final Path dbVersionFile = beaconDataDir.resolve(DB_VERSION_FILENAME);
    Files.createFile(dbVersionFile);
    final Path storageModeFile = beaconDataDir.resolve(STORAGE_MODE_FILENAME);
    Files.createFile(storageModeFile);
    final Path blobDbModeFile = beaconDataDir.resolve(BLOB_DB_MODE_FILENAME);
    Files.createFile(blobDbModeFile);
    final Path kvStoreDir = beaconDataDir.resolve("kvstore");
    Files.createDirectory(kvStoreDir);

    // Create slashing protection directory (should not be deleted)
    Files.createDirectory(resolvedSlashProtectionDir);
    final Path slashingProtectionFile =
        resolvedSlashProtectionDir.resolve(SLASHING_PROTECTION_PATH);
    Files.createFile(slashingProtectionFile);

    beaconDatabaseReset.clearBeaconDatabase(serviceConfig);

    // Verify beacon database files are deleted
    assertFalse(Files.exists(dbDataDir));
    assertFalse(Files.exists(archiveDir));
    assertFalse(Files.exists(networkFilePath));
    assertFalse(Files.exists(metadataFile));
    assertFalse(Files.exists(dbVersionFile));
    assertFalse(Files.exists(storageModeFile));
    assertFalse(Files.exists(blobDbModeFile));

    // Verify node identity and slashing protection NOT deleted
    assertTrue(Files.exists(kvStoreDir));
    assertTrue(Files.exists(resolvedSlashProtectionDir));
    assertTrue(Files.exists(slashingProtectionFile));
  }

  @Test
  void clearBeaconDatabase_shouldThrowExceptionOnError() throws IOException {
    doThrow(new IOException("Failed to delete directory"))
        .when(beaconDatabaseReset)
        .deleteDatabaseFiles(beaconDataDir);

    final InvalidConfigurationException exception =
        assertThrows(
            InvalidConfigurationException.class,
            () -> beaconDatabaseReset.clearBeaconDatabase(serviceConfig));

    assertEquals(
        "Failed to clear beacon database with --force-clear-db flag.", exception.getMessage());
  }

  /**
   * Creates a database as the previous Ephemery period left it: its network file records another
   * deposit chain id, so opening it on Ephemery calls for a reset.
   */
  private static void createPreviousPeriodDatabase(
      final Path beaconDir, final DatabaseVersion version) throws Exception {
    try (Database ignored =
        new VersionedDatabaseFactory(
                new NoOpMetricsSystem(),
                beaconDir,
                storageConfigBuilder(beaconDir)
                    .dataStorageMode(ARCHIVE)
                    .dataStorageCreateDbVersion(version)
                    .build(),
                Optional.of(Eth2Network.EPHEMERY))
            .createDatabase()) {
      assertTrue(Files.exists(beaconDir.resolve(DB_PATH).resolve("CURRENT")));
    }
    final Path networkFile = beaconDir.resolve(NETWORK_FILENAME);
    final String network = Files.readString(networkFile);
    final String previousPeriod =
        network.replaceFirst("deposit_chain_id: .*", "deposit_chain_id: 39438000");
    assertNotEquals(network, previousPeriod, "deposit_chain_id not found");
    Files.writeString(networkFile, previousPeriod);
    assertThrows(
        EphemeryException.class, () -> ephemeryDatabaseFactory(beaconDir).createDatabase());
  }

  /** Runs the reset while nothing in {@code directory} can be deleted. */
  private void assertResetFailsWhileUndeletable(
      final Path directory, final VersionedDatabaseFactory dbFactory) throws IOException {
    final Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);
    Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-x------"));
    try {
      assumeFalse(Files.isWritable(directory), "permissions are not enforced");
      assertThrows(
          InvalidConfigurationException.class,
          () -> beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, dbFactory));
    } finally {
      Files.setPosixFilePermissions(directory, permissions);
    }
  }

  private void assertResetCompletes(final Path beaconDir, final VersionedDatabaseFactory dbFactory)
      throws Exception {
    try (Database database =
        beaconDatabaseReset.resetStorageForEphemeryAndCreate(serviceConfig, dbFactory)) {
      assertNotNull(database);
    }
    assertEquals(ARCHIVE, dbFactory.getStateStorageMode());
    assertFalse(Files.exists(beaconDir.resolve(ARCHIVE_PATH)));
    assertEquals(
        DatabaseVersion.DEFAULT_VERSION.getValue(),
        Files.readString(beaconDir.resolve(DB_VERSION_FILENAME)).trim());
  }

  private static VersionedDatabaseFactory ephemeryDatabaseFactory(final Path beaconDir) {
    // As on a restart: the storage mode is not configured, so it is read from the database
    return new VersionedDatabaseFactory(
        new NoOpMetricsSystem(),
        beaconDir,
        storageConfigBuilder(beaconDir).build(),
        Optional.of(Eth2Network.EPHEMERY));
  }

  private static StorageConfiguration.Builder storageConfigBuilder(final Path beaconDir) {
    final Eth2NetworkConfiguration networkConfiguration =
        Eth2NetworkConfiguration.builder(Eth2Network.MINIMAL).build();
    return StorageConfiguration.builder()
        .eth1DepositContract(networkConfiguration.getEth1DepositContractAddress())
        .specProvider(networkConfiguration.getSpec())
        .dataConfig(DataConfig.builder().beaconDataPath(beaconDir).build());
  }

  private static VersionedDatabaseFactory databaseFactory(
      final Path beaconDir, final StorageConfiguration.Builder storageConfig) {
    return new VersionedDatabaseFactory(
        new NoOpMetricsSystem(), beaconDir, storageConfig.build(), Optional.empty());
  }
}
