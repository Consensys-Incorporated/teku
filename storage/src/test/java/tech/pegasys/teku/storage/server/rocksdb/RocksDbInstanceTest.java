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

package tech.pegasys.teku.storage.server.rocksdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory.STORAGE;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.BYTES32_SERIALIZER;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.BYTES_SERIALIZER;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.UINT64_SERIALIZER;

import com.google.common.collect.ImmutableMap;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.rocksdb.AbstractNativeReference;
import org.rocksdb.ColumnFamilyDescriptor;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.ColumnFamilyOptions;
import org.rocksdb.DBOptions;
import org.rocksdb.EnvOptions;
import org.rocksdb.FlushOptions;
import org.rocksdb.IngestExternalFileOptions;
import org.rocksdb.Options;
import org.rocksdb.PerfLevel;
import org.rocksdb.ReadOptions;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.rocksdb.SstFileMetaData;
import org.rocksdb.SstFileWriter;
import org.rocksdb.TransactionDB;
import org.rocksdb.TransactionDBOptions;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.ShuttingDownException;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.DataFile;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.KvStoreConfiguration;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.Schema;
import tech.pegasys.teku.storage.server.rocksdb.RocksDbInstance.IteratorWithResources;

class RocksDbInstanceTest {

  private static final int KEY_COUNT = 10_000;
  // Keys below this are deleted, leaving one tombstone each, as data column sidecar pruning does
  private static final int FIRST_LIVE_KEY = 9_900;

  private final KvStoreColumn<UInt64, UInt64> column =
      KvStoreColumn.create(1, UINT64_SERIALIZER, UINT64_SERIALIZER);

  @TempDir Path databaseDir;
  @TempDir Path blobDatabaseDir;
  private final KvStoreColumn<UInt64, UInt64> unwrittenColumn =
      KvStoreColumn.create(2, UINT64_SERIALIZER, UINT64_SERIALIZER);

  private final AtomicReference<ReadOptions> readOptions = new AtomicReference<>();

  private TransactionDB db;
  private ColumnFamilyHandle columnHandle;
  private RocksDbInstance instance;

  @BeforeEach
  void setUp() throws Exception {
    RocksDB.loadLibrary();
    final DBOptions dbOptions =
        new DBOptions().setCreateIfMissing(true).setCreateMissingColumnFamilies(true);
    final TransactionDBOptions txOptions = new TransactionDBOptions();
    final ColumnFamilyOptions columnFamilyOptions = new ColumnFamilyOptions();
    final ColumnFamilyDescriptor columnDescriptor =
        new ColumnFamilyDescriptor(column.getId().toArrayUnsafe(), columnFamilyOptions);
    final List<ColumnFamilyHandle> handles = new ArrayList<>();
    db =
        TransactionDB.open(
            dbOptions,
            txOptions,
            databaseDir.toString(),
            List.of(
                new ColumnFamilyDescriptor(
                    Schema.DEFAULT_COLUMN_ID.toArrayUnsafe(), columnFamilyOptions),
                columnDescriptor),
            handles);
    columnHandle = handles.get(1);
    final List<AutoCloseable> resources = new ArrayList<>(handles);
    resources.addAll(List.of(db, dbOptions, txOptions, columnFamilyOptions));
    instance =
        new RocksDbInstance(
            db,
            handles.get(0),
            ImmutableMap.of(column, columnHandle),
            Map.of(
                column,
                columnDescriptor,
                unwrittenColumn,
                new ColumnFamilyDescriptor(
                    unwrittenColumn.getId().toArrayUnsafe(), columnFamilyOptions)),
            resources);

    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      for (int i = 0; i < KEY_COUNT; i++) {
        transaction.put(column, UInt64.valueOf(i), UInt64.valueOf(i * 2L));
      }
      transaction.commit();
    }
    flush();
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      for (int i = 0; i < FIRST_LIVE_KEY; i++) {
        transaction.delete(column, UInt64.valueOf(i));
      }
      transaction.commit();
    }
    // Keep the live keys and the tombstones in separate files on disk, as after pruning
    flush();
  }

  @AfterEach
  void tearDown() throws Exception {
    // The perf level is per thread, so don't leave counting on for other tests on this thread
    db.setPerfLevel(PerfLevel.DISABLE);
    instance.close();
  }

  @Test
  void getAll_shouldReturnOnlyRequestedLiveKeys() {
    final UInt64 first = UInt64.valueOf(FIRST_LIVE_KEY);
    final UInt64 last = UInt64.valueOf(KEY_COUNT - 1);
    assertThat(instance.getAll(column, List.of(last, UInt64.ZERO, first)))
        .isEqualTo(Map.of(first, first.times(2), last, last.times(2)));
    assertThat(instance.getAll(column, List.of())).isEmpty();
  }

  @Test
  void getAll_shouldRetryNullBatchResultsAndPropagateReadErrors() throws Exception {
    final TransactionDB database = mock(TransactionDB.class);
    final RocksDBException failure = new RocksDBException("Corruption");
    when(database.multiGetAsList(anyList(), anyList()))
        .thenReturn(Arrays.asList(UINT64_SERIALIZER.serialize(UInt64.ONE), null));
    when(database.get(columnHandle, UINT64_SERIALIZER.serialize(UInt64.ONE)))
        .thenReturn(UINT64_SERIALIZER.serialize(UInt64.ZERO))
        .thenThrow(failure);
    final List<UInt64> keys = List.of(UInt64.ZERO, UInt64.ONE);
    try (final RocksDbInstance store =
        new RocksDbInstance(
            database, columnHandle, ImmutableMap.of(column, columnHandle), Map.of(), List.of())) {
      assertThat(store.getAll(column, keys))
          .isEqualTo(Map.of(UInt64.ZERO, UInt64.ONE, UInt64.ONE, UInt64.ZERO));
      assertThatThrownBy(() -> store.getAll(column, keys))
          .isInstanceOf(DatabaseStorageException.class)
          .hasCause(failure);
    }
  }

  @Test
  void transaction_shouldApplyAPutAndADeleteOfOneKeyInOrder() {
    final UInt64 putThenDeleted = UInt64.valueOf(KEY_COUNT);
    final UInt64 deletedThenPut = UInt64.valueOf(KEY_COUNT - 1);
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      transaction.put(column, putThenDeleted, UInt64.ONE);
      transaction.delete(column, putThenDeleted);
      transaction.delete(column, deletedThenPut);
      transaction.put(column, deletedThenPut, UInt64.ONE);
      transaction.commit();
    }

    assertThat(instance.get(column, putThenDeleted)).isEmpty();
    assertThat(instance.get(column, deletedThenPut)).contains(UInt64.ONE);
  }

  @Test
  void emptyValueIsReadBackAsPresent() throws Exception {
    // The factory enables blob files for a column holding static data when BlobDB is enabled
    final KvStoreColumn<Bytes32, Bytes> blobColumn =
        KvStoreColumn.create(3, BYTES32_SERIALIZER, BYTES_SERIALIZER, true);
    final KvStoreColumn<Bytes32, Bytes> plainColumn =
        KvStoreColumn.create(4, BYTES32_SERIALIZER, BYTES_SERIALIZER, false);
    final Bytes32 key = Bytes32.fromHexStringLenient("0x01");
    try (final KvStoreAccessor blobInstance = createBlobDbInstance(blobColumn, plainColumn)) {
      try (final KvStoreTransaction transaction = blobInstance.startTransaction()) {
        transaction.put(blobColumn, key, Bytes.EMPTY);
        transaction.put(plainColumn, key, Bytes.EMPTY);
        transaction.commit();
      }

      assertThat(blobInstance.get(blobColumn, key)).contains(Bytes.EMPTY);
      assertThat(blobInstance.get(plainColumn, key)).contains(Bytes.EMPTY);

      // Again once the values are in data files rather than in memory
      blobInstance.compact();
      assertThat(blobInstance.get(blobColumn, key)).contains(Bytes.EMPTY);
      assertThat(blobInstance.get(plainColumn, key)).contains(Bytes.EMPTY);
    }
  }

  @Test
  void getAll_shouldNotCreateAnUnwrittenColumnFamily() throws Exception {
    assertThat(instance.getAll(unwrittenColumn, List.of(UInt64.ONE))).isEmpty();
    try (final Options options = new Options()) {
      assertThat(RocksDB.listColumnFamilies(options, databaseDir.toString()))
          .noneMatch(id -> Arrays.equals(id, unwrittenColumn.getId().toArrayUnsafe()));
    }
  }

  @Test
  void rangedStreams_shouldNotStepOverTombstonesBeyondTheRange() {
    db.setPerfLevel(PerfLevel.ENABLE_COUNT);

    db.getPerfContext().reset();
    try (final Stream<UInt64> keys = instance.streamKeys(column)) {
      // Control: an unbounded seek into the deleted block walks every tombstone
      assertThat(keys.findFirst()).contains(UInt64.valueOf(FIRST_LIVE_KEY));
    }
    assertThat(db.getPerfContext().getInternalDeleteSkippedCount())
        .isGreaterThanOrEqualTo(FIRST_LIVE_KEY);

    // Only the tombstones of the requested range are visited
    db.getPerfContext().reset();
    try (final Stream<UInt64> keys =
        instance.streamKeys(column, UInt64.valueOf(100), UInt64.valueOf(109))) {
      assertThat(keys).isEmpty();
    }
    assertThat(db.getPerfContext().getInternalDeleteSkippedCount()).isLessThanOrEqualTo(10);

    db.getPerfContext().reset();
    try (final Stream<ColumnEntry<UInt64, UInt64>> entries =
        instance.stream(column, UInt64.valueOf(100), UInt64.valueOf(109))) {
      assertThat(entries).isEmpty();
    }
    assertThat(db.getPerfContext().getInternalDeleteSkippedCount()).isLessThanOrEqualTo(10);
  }

  @Test
  void rangedStreams_shouldIncludeLastKeyOfRange() {
    try (final Stream<UInt64> keys =
        instance.streamKeys(column, UInt64.valueOf(9_950), UInt64.valueOf(9_955))) {
      assertThat(keys).containsExactlyElementsOf(range(9_950, 9_955));
    }
    try (final Stream<ColumnEntry<UInt64, UInt64>> entries =
        instance.stream(column, UInt64.valueOf(9_950), UInt64.valueOf(9_955))) {
      assertThat(entries)
          .containsExactlyElementsOf(
              range(9_950, 9_955).stream()
                  .map(key -> ColumnEntry.create(key, key.times(2)))
                  .toList());
    }
  }

  @Test
  void streamKeys_shouldReturnOnlyLiveKeysWhenRangeStraddlesDeletedBlock() {
    try (final Stream<UInt64> keys =
        instance.streamKeys(
            column, UInt64.valueOf(FIRST_LIVE_KEY - 50), UInt64.valueOf(FIRST_LIVE_KEY + 5))) {
      assertThat(keys).containsExactlyElementsOf(range(FIRST_LIVE_KEY, FIRST_LIVE_KEY + 5));
    }
  }

  @Test
  void streamKeys_shouldReturnLiveKeysUpToLastKeyInColumn() {
    try (final Stream<UInt64> keys =
        instance.streamKeys(column, UInt64.valueOf(KEY_COUNT - 3), UInt64.MAX_VALUE)) {
      assertThat(keys).containsExactlyElementsOf(range(KEY_COUNT - 3, KEY_COUNT - 1));
    }
  }

  @Test
  void compactRange_shouldDropTombstonesAndKeepLiveKeys() {
    // The range straddles the deleted block and the first live keys
    instance.compactRange(column, UInt64.ZERO, UInt64.valueOf(FIRST_LIVE_KEY + 49));

    db.setPerfLevel(PerfLevel.ENABLE_COUNT);
    db.getPerfContext().reset();
    try (final Stream<UInt64> keys = instance.streamKeys(column)) {
      assertThat(keys.findFirst()).contains(UInt64.valueOf(FIRST_LIVE_KEY));
    }
    assertThat(db.getPerfContext().getInternalDeleteSkippedCount()).isZero();

    try (final Stream<ColumnEntry<UInt64, UInt64>> entries = instance.stream(column)) {
      assertThat(entries)
          .containsExactlyElementsOf(
              range(FIRST_LIVE_KEY, KEY_COUNT - 1).stream()
                  .map(key -> ColumnEntry.create(key, key.times(2)))
                  .toList());
    }
  }

  @Test
  void compactRange_shouldFailWhenClosed() throws Exception {
    instance.close();

    assertThatThrownBy(() -> instance.compactRange(column, UInt64.ZERO, UInt64.MAX_VALUE))
        .isInstanceOf(ShuttingDownException.class);
  }

  @Test
  void compactRange_shouldDropTombstonesAlreadyOnTheBottomLevel() throws Exception {
    // Deletes of keys that were never written, as pruning does for slots without proofs
    final UInt64 first = UInt64.valueOf(KEY_COUNT + 10_000);
    final UInt64 last = UInt64.valueOf(KEY_COUNT + 10_999);
    // Ingest them as a file of their own: it overlaps nothing, so it goes straight to the bottom
    // level, as tombstone-only files do when compaction moves them down without rewriting them
    final Path sstFile = databaseDir.resolveSibling(databaseDir.getFileName() + "-tombstones.sst");
    try (final EnvOptions envOptions = new EnvOptions();
        final Options options = new Options();
        final SstFileWriter writer = new SstFileWriter(envOptions, options)) {
      writer.open(sstFile.toString());
      for (long key = first.longValue(); key <= last.longValue(); key++) {
        writer.delete(UINT64_SERIALIZER.serialize(UInt64.valueOf(key)));
      }
      writer.finish();
    }
    try (final IngestExternalFileOptions ingestOptions = new IngestExternalFileOptions()) {
      db.ingestExternalFile(columnHandle, List.of(sstFile.toString()), ingestOptions);
    }
    assertThat(tombstonesOnTheBottomLevel()).isEqualTo(1_000);
    assertThat(instance.countTombstones(column, first, last)).hasValue(1_000);

    instance.compactRange(column, first, last);

    assertThat(instance.countTombstones(column, first, last)).hasValue(0);
  }

  @Test
  void compactRange_shouldDropTombstonesStillInMemory() throws Exception {
    // Deletes of keys no data file holds, which no listing of the data files can see yet
    final UInt64 first = UInt64.valueOf(KEY_COUNT + 100);
    final UInt64 last = UInt64.valueOf(KEY_COUNT + 200);
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      for (long key = first.longValue(); key <= last.longValue(); key++) {
        transaction.delete(column, UInt64.valueOf(key));
      }
      transaction.commit();
    }

    // Compacting the range flushes the memory overlapping it first
    instance.compactRange(column, UInt64.ZERO, last);
    flush();

    assertThat(instance.countTombstones(column, first, last)).hasValue(0);
  }

  private long tombstonesOnTheBottomLevel() {
    return db.getColumnFamilyMetaData(columnHandle).levels().getLast().files().stream()
        .mapToLong(SstFileMetaData::numDeletions)
        .sum();
  }

  @Test
  void countTombstones_shouldCountTheDeletesInFilesHoldingTheRange() {
    // Every delete is in the file flushed after them, which holds keys 0 to FIRST_LIVE_KEY - 1
    assertThat(instance.countTombstones(column, UInt64.ZERO, UInt64.valueOf(100)))
        .hasValue(FIRST_LIVE_KEY);
    // Only the file with the original puts holds these keys
    assertThat(
            instance.countTombstones(
                column, UInt64.valueOf(FIRST_LIVE_KEY + 10), UInt64.valueOf(KEY_COUNT - 1)))
        .hasValue(0);
  }

  @Test
  void countTombstones_shouldBeZeroOnceTheRangeIsCompacted() {
    instance.compactRange(column, UInt64.ZERO, UInt64.valueOf(FIRST_LIVE_KEY + 49));

    assertThat(instance.countTombstones(column, UInt64.ZERO, UInt64.valueOf(KEY_COUNT - 1)))
        .hasValue(0);
  }

  @Test
  void countTombstones_shouldFailWhenClosed() throws Exception {
    instance.close();

    assertThatThrownBy(() -> instance.countTombstones(column, UInt64.ZERO, UInt64.MAX_VALUE))
        .isInstanceOf(ShuttingDownException.class);
  }

  @Test
  void getDataFiles_shouldListTheFilesHoldingTheRange() {
    // The deletes are in a file of their own, below the file with the original puts
    assertThat(instance.getDataFiles(column, UInt64.ZERO, UInt64.valueOf(100)))
        .hasValueSatisfying(
            files -> {
              assertThat(files)
                  .extracting(DataFile::smallestKey, DataFile::largestKey)
                  .containsExactlyInAnyOrder(
                      tuple(UInt64.ZERO, UInt64.valueOf(KEY_COUNT - 1)),
                      tuple(UInt64.ZERO, UInt64.valueOf(FIRST_LIVE_KEY - 1)));
              assertThat(files).allSatisfy(file -> assertThat(file.sizeBytes()).isPositive());
            });
    assertThat(
            instance.getDataFiles(
                column, UInt64.valueOf(FIRST_LIVE_KEY + 10), UInt64.valueOf(KEY_COUNT - 1)))
        .hasValueSatisfying(
            files ->
                assertThat(files)
                    .extracting(DataFile::smallestKey, DataFile::largestKey)
                    .containsExactly(tuple(UInt64.ZERO, UInt64.valueOf(KEY_COUNT - 1))));
  }

  @Test
  void getDataFiles_shouldBeEmptyWhenNoFileHoldsTheRange() {
    assertThat(
            instance.getDataFiles(
                column, UInt64.valueOf(KEY_COUNT + 100), UInt64.valueOf(KEY_COUNT + 200)))
        .contains(List.of());
  }

  @Test
  void getDataFiles_shouldFlushDeletesStillInMemoryBeforeReportingTheRangeEmpty() {
    // Deletes of keys that were never written, as pruning does for slots without proofs
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      for (int i = KEY_COUNT + 100; i <= KEY_COUNT + 200; i++) {
        transaction.delete(column, UInt64.valueOf(i));
      }
      transaction.commit();
    }

    assertThat(
            instance.getDataFiles(
                column, UInt64.valueOf(KEY_COUNT + 150), UInt64.valueOf(KEY_COUNT + 300)))
        .hasValueSatisfying(
            files ->
                assertThat(files)
                    .extracting(DataFile::smallestKey, DataFile::largestKey)
                    .containsExactly(
                        tuple(UInt64.valueOf(KEY_COUNT + 100), UInt64.valueOf(KEY_COUNT + 200))));
  }

  @Test
  void getDataFiles_shouldFailWhenClosed() throws Exception {
    instance.close();

    assertThatThrownBy(() -> instance.getDataFiles(column, UInt64.ZERO, UInt64.MAX_VALUE))
        .isInstanceOf(ShuttingDownException.class);
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void iterator_shouldCloseIteratorBeforeItsResourcesWhenClosedEarly() {
    final RocksIterator rocksIterator = mock(RocksIterator.class);
    final AbstractNativeReference readOptions = mock(AbstractNativeReference.class);
    final AbstractNativeReference upperBound = mock(AbstractNativeReference.class);
    when(rocksIterator.isValid()).thenReturn(true);
    when(rocksIterator.key()).thenReturn(UINT64_SERIALIZER.serialize(UInt64.ONE));

    try (final Stream<byte[]> keys =
        RocksDbIterator.create(
                rocksIterator, RocksIterator::key, () -> false, List.of(readOptions, upperBound))
            .toStream()) {
      assertThat(keys.findFirst()).isPresent();
    }

    final InOrder inOrder = inOrder(rocksIterator, readOptions, upperBound);
    inOrder.verify(rocksIterator).close();
    inOrder.verify(readOptions).close();
    inOrder.verify(upperBound).close();
  }

  @Test
  void createIterator_shouldSetExclusiveUpperBoundAndHandBackResources() {
    final RocksIterator rocksIterator = mock(RocksIterator.class);

    final IteratorWithResources iterator =
        RocksDbInstance.createIterator(
            Optional.of(new byte[] {1, (byte) 0xff}),
            capturingReadOptions(() -> rocksIterator),
            it -> it.seek(new byte[] {1}));

    verify(rocksIterator).seek(new byte[] {1});
    assertThat(iterator.rocksIterator()).isSameAs(rocksIterator);
    // The smallest key above the last key of the range
    assertThat(readOptions.get().iterateUpperBound().data()).containsExactly(1, 0xff, 0);
    assertThat(iterator.resources()).hasSize(2).first().isSameAs(readOptions.get());
    iterator.resources().forEach(AbstractNativeReference::close);
  }

  @Test
  void createIterator_shouldNotSetUpperBoundWithoutLastKey() {
    final IteratorWithResources iterator =
        RocksDbInstance.createIterator(
            Optional.empty(), capturingReadOptions(() -> mock(RocksIterator.class)), it -> {});

    assertThat(readOptions.get().iterateUpperBound()).isNull();
    assertThat(iterator.resources()).containsExactly(readOptions.get());
    iterator.resources().forEach(AbstractNativeReference::close);
  }

  @Test
  void createIterator_shouldCloseEverythingWhenSetupFails() {
    final RocksIterator rocksIterator = mock(RocksIterator.class);
    final RuntimeException error = new RuntimeException("seek failed");

    assertThatThrownBy(
            () ->
                RocksDbInstance.createIterator(
                    Optional.of(new byte[] {1}),
                    capturingReadOptions(() -> rocksIterator),
                    it -> {
                      throw error;
                    }))
        .isSameAs(error);

    verify(rocksIterator).close();
    assertThat(readOptions.get().isOwningHandle()).isFalse();
  }

  @Test
  void createIterator_shouldCloseReadOptionsWhenIteratorCannotBeCreated() {
    final RuntimeException error = new RuntimeException("newIterator failed");

    assertThatThrownBy(
            () ->
                RocksDbInstance.createIterator(
                    Optional.of(new byte[] {1}),
                    capturingReadOptions(
                        () -> {
                          throw error;
                        }),
                    it -> {}))
        .isSameAs(error);

    assertThat(readOptions.get().isOwningHandle()).isFalse();
  }

  /** Records the ReadOptions the iterator is created with, so the test can inspect them. */
  private Function<ReadOptions, RocksIterator> capturingReadOptions(
      final Supplier<RocksIterator> newIterator) {
    return options -> {
      readOptions.set(options);
      return newIterator.get();
    };
  }

  /**
   * Opens, through the factory and with BlobDB enabled, a database of {@code columns} of its own in
   * {@link #blobDatabaseDir}, apart from the one {@link #setUp()} opens.
   */
  private KvStoreAccessor createBlobDbInstance(final KvStoreColumn<?, ?>... columns) {
    return RocksDbInstanceFactory.create(
        new StubMetricsSystem(),
        STORAGE,
        KvStoreConfiguration.v6SingleDefaults()
            .withDatabaseDir(blobDatabaseDir)
            .withBlobDbEnabled(true),
        List.of(columns),
        List.of(),
        List.of(),
        List.of());
  }

  @Test
  void floorEntryStaysInsideItsColumn() throws Exception {
    // Each column is its own column family here, so this pins the floor semantics: empty below
    // the first key, the last key above the range, empty on an empty column
    final KvStoreColumn<UInt64, UInt64> lowerColumn =
        KvStoreColumn.create(3, UINT64_SERIALIZER, UINT64_SERIALIZER);
    final KvStoreColumn<UInt64, Bytes32> floorColumn =
        KvStoreColumn.create(4, UINT64_SERIALIZER, BYTES32_SERIALIZER);
    final KvStoreColumn<UInt64, Bytes> upperColumn =
        KvStoreColumn.create(5, UINT64_SERIALIZER, BYTES_SERIALIZER);
    final Bytes32 rootAt64 = Bytes32.fromHexStringLenient("0x40");
    final Bytes32 rootAt96 = Bytes32.fromHexStringLenient("0x60");
    try (final KvStoreAccessor floorInstance =
        RocksDbInstanceFactory.create(
            new StubMetricsSystem(),
            STORAGE,
            KvStoreConfiguration.v6SingleDefaults().withDatabaseDir(databaseDir.resolve("floor")),
            List.of(lowerColumn, floorColumn, upperColumn),
            List.of(),
            List.of(),
            List.of())) {
      try (final KvStoreTransaction transaction = floorInstance.startTransaction()) {
        transaction.put(lowerColumn, UInt64.valueOf(10), UInt64.ONE);
        transaction.put(lowerColumn, UInt64.valueOf(1_000), UInt64.ONE);
        transaction.put(upperColumn, UInt64.ZERO, Bytes.of(1));
        transaction.put(upperColumn, UInt64.valueOf(1_000), Bytes.of(1));
        transaction.commit();
      }

      // An empty column between two populated ones
      assertThat(floorInstance.getFirstEntry(floorColumn)).isEmpty();
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.ZERO)).isEmpty();
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(63))).isEmpty();
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(200))).isEmpty();

      try (final KvStoreTransaction transaction = floorInstance.startTransaction()) {
        transaction.put(floorColumn, UInt64.valueOf(64), rootAt64);
        transaction.put(floorColumn, UInt64.valueOf(96), rootAt96);
        transaction.commit();
      }

      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(63))).isEmpty();
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(64)))
          .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(95)))
          .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
      assertThat(floorInstance.getFloorEntry(floorColumn, UInt64.valueOf(200)))
          .contains(ColumnEntry.create(UInt64.valueOf(96), rootAt96));
      assertThat(floorInstance.getFirstEntry(floorColumn))
          .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
    }
  }

  private void flush() throws Exception {
    try (final FlushOptions flushOptions = new FlushOptions().setWaitForFlush(true)) {
      db.flush(flushOptions, columnHandle);
    }
  }

  private static List<UInt64> range(final long firstInclusive, final long lastInclusive) {
    return LongStream.rangeClosed(firstInclusive, lastInclusive).mapToObj(UInt64::valueOf).toList();
  }
}
