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

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableMap;
import com.google.errorprone.annotations.MustBeClosed;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.rocksdb.AbstractNativeReference;
import org.rocksdb.AbstractRocksIterator;
import org.rocksdb.ColumnFamilyDescriptor;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.CompactRangeOptions;
import org.rocksdb.CompactRangeOptions.BottommostLevelCompaction;
import org.rocksdb.FlushOptions;
import org.rocksdb.LevelMetaData;
import org.rocksdb.ReadOptions;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.rocksdb.Slice;
import org.rocksdb.SstFileMetaData;
import org.rocksdb.TransactionDB;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.ShuttingDownException;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreVariable;

public class RocksDbInstance implements KvStoreAccessor {

  private static final Logger LOG = LogManager.getLogger();

  private final TransactionDB db;
  private final ColumnFamilyHandle defaultHandle;
  private volatile ImmutableMap<KvStoreColumn<?, ?>, ColumnFamilyHandle> columnHandles;
  private final Map<KvStoreColumn<?, ?>, ColumnFamilyDescriptor> columnDescriptors;
  private final List<AutoCloseable> resources;
  private final Set<RocksDbTransaction> openTransactions = new HashSet<>();

  // A range compaction runs inside a native call that must not outlive the database handle, so
  // closing cancels the running ones (guarded by the set's monitor), which stops them at the end
  // of their current compaction job, and then waits for them to release the read lock
  private final Set<CompactRangeOptions> runningCompactions = new HashSet<>();
  private final ReadWriteLock compactionLock = new ReentrantReadWriteLock();

  private final AtomicBoolean closed = new AtomicBoolean(false);

  RocksDbInstance(
      final TransactionDB db,
      final ColumnFamilyHandle defaultHandle,
      final ImmutableMap<KvStoreColumn<?, ?>, ColumnFamilyHandle> columnHandles,
      final Map<KvStoreColumn<?, ?>, ColumnFamilyDescriptor> columnDescriptors,
      final List<AutoCloseable> resources) {
    this.db = db;
    this.defaultHandle = defaultHandle;
    this.columnHandles = columnHandles;
    this.columnDescriptors = columnDescriptors;
    this.resources = resources;
  }

  @Override
  public <T> Optional<T> get(final KvStoreVariable<T> variable) {
    return getRaw(variable).map(data -> variable.getSerializer().deserialize(data.toArrayUnsafe()));
  }

  @Override
  public Optional<Bytes> getRaw(final KvStoreVariable<?> variable) {
    assertOpen();
    try {
      return Optional.ofNullable(db.get(defaultHandle, variable.getId().toArrayUnsafe()))
          .map(Bytes::wrap);
    } catch (RocksDBException e) {
      throw RocksDbExceptionUtil.wrapException("Failed to get value", e);
    }
  }

  @Override
  public <K, V> Optional<V> get(final KvStoreColumn<K, V> column, final K key) {
    assertOpen();
    final ColumnFamilyHandle handle = getColumnHandle(column);
    if (handle == null) {
      return Optional.empty();
    }
    final byte[] keyBytes = column.getKeySerializer().serialize(key);
    try {
      return Optional.ofNullable(db.get(handle, keyBytes))
          .map(data -> column.getValueSerializer().deserialize(data));
    } catch (RocksDBException e) {
      throw RocksDbExceptionUtil.wrapException("Failed to get value", e);
    }
  }

  @Override
  public long size(final KvStoreColumn<?, ?> column) {
    assertOpen();
    try (final Stream<?> rawStream = streamRaw(column)) {
      return rawStream.count();
    }
  }

  @Override
  public <K, V> Map<K, V> getAll(final KvStoreColumn<K, V> column, final Collection<K> keys) {
    assertOpen();
    final ColumnFamilyHandle handle = getColumnHandle(column);
    final Map<K, V> values = new HashMap<>();
    if (handle == null || keys.isEmpty()) {
      return values;
    }
    final List<K> keyList = new ArrayList<>(keys);
    final List<byte[]> keyBytes = new ArrayList<>(keyList.size());
    for (final K key : keyList) {
      keyBytes.add(column.getKeySerializer().serialize(key));
    }
    final List<byte[]> rawValues;
    try {
      rawValues = db.multiGetAsList(Collections.nCopies(keyBytes.size(), handle), keyBytes);
    } catch (RocksDBException e) {
      throw RocksDbExceptionUtil.wrapException("Failed to get values", e);
    }
    for (int i = 0; i < keyList.size(); i++) {
      final K key = keyList.get(i);
      final byte[] rawValue = rawValues.get(i);
      if (rawValue != null) {
        values.put(key, column.getValueSerializer().deserialize(rawValue));
      } else {
        // RocksJava returns null for per-key errors as well as NotFound. A point read distinguishes
        // them.
        get(column, key).ifPresent(value -> values.put(key, value));
      }
    }
    return values;
  }

  @Override
  public <K, V> Map<K, V> getAll(final KvStoreColumn<K, V> column) {
    assertOpen();
    try (final Stream<ColumnEntry<K, V>> stream = stream(column)) {
      return stream.collect(Collectors.toMap(ColumnEntry::getKey, ColumnEntry::getValue));
    }
  }

  @Override
  public <K, V> Optional<ColumnEntry<K, V>> getFloorEntry(
      final KvStoreColumn<K, V> column, final K key) {
    assertOpen();
    final byte[] keyBytes = column.getKeySerializer().serialize(key);
    try (final Stream<ColumnEntry<K, V>> stream =
        createStream(column, Optional.empty(), it -> it.seekForPrev(keyBytes), readEntry(column))) {
      return stream.findFirst();
    }
  }

  @Override
  public <K, V> Optional<ColumnEntry<K, V>> getFirstEntry(final KvStoreColumn<K, V> column) {
    assertOpen();
    try (final Stream<ColumnEntry<K, V>> stream =
        createStream(
            column, Optional.empty(), AbstractRocksIterator::seekToFirst, readEntry(column))) {
      return stream.findFirst();
    }
  }

  @Override
  public <K, V> Optional<K> getLastKey(final KvStoreColumn<K, V> column) {
    assertOpen();
    final ColumnFamilyHandle handle = getColumnHandle(column);
    if (handle == null) {
      return Optional.empty();
    }
    try (final RocksIterator rocksDbIterator = db.newIterator(handle)) {
      rocksDbIterator.seekToLast();
      if (!rocksDbIterator.isValid()) {
        RocksDbIterator.checkStatus(rocksDbIterator);
        return Optional.empty();
      }
      return Optional.of(column.getKeySerializer().deserialize(rocksDbIterator.key()));
    }
  }

  @Override
  @MustBeClosed
  public <K, V> Stream<ColumnEntry<K, V>> stream(final KvStoreColumn<K, V> column) {
    assertOpen();
    return createStream(column, Optional.empty(), RocksIterator::seekToFirst, readEntry(column));
  }

  @Override
  @MustBeClosed
  public <K, V> Stream<K> streamKeys(final KvStoreColumn<K, V> column) {
    assertOpen();
    return createStream(column, Optional.empty(), RocksIterator::seekToFirst, readKey(column));
  }

  @Override
  @MustBeClosed
  public Stream<ColumnEntry<Bytes, Bytes>> streamRaw(final KvStoreColumn<?, ?> column) {
    assertOpen();
    return createStream(
        column,
        Optional.empty(),
        RocksIterator::seekToFirst,
        it -> ColumnEntry.create(Bytes.wrap(it.key()), Bytes.wrap(it.value())));
  }

  @Override
  @MustBeClosed
  public Stream<Bytes> streamKeysRaw(final KvStoreColumn<?, ?> column) {
    return createStream(
        column, Optional.empty(), RocksIterator::seekToFirst, it -> Bytes.wrap(it.key()));
  }

  @Override
  public <K, V> Optional<Bytes> getRaw(final KvStoreColumn<K, V> column, final K key) {
    assertOpen();
    final ColumnFamilyHandle handle = getColumnHandle(column);
    if (handle == null) {
      return Optional.empty();
    }
    final byte[] keyBytes = column.getKeySerializer().serialize(key);
    try {
      return Optional.ofNullable(db.get(handle, keyBytes)).map(Bytes::wrap);
    } catch (RocksDBException e) {
      throw RocksDbExceptionUtil.wrapException("Failed to get value", e);
    }
  }

  @Override
  @MustBeClosed
  public <K extends Comparable<K>, V> Stream<ColumnEntry<K, V>> stream(
      final KvStoreColumn<K, V> column, final K from, final K to) {
    assertOpen();
    return createStream(
        column,
        Optional.of(column.getKeySerializer().serialize(to)),
        iter -> iter.seek(column.getKeySerializer().serialize(from)),
        readEntry(column));
  }

  @Override
  @MustBeClosed
  public <K extends Comparable<K>, V> Stream<K> streamKeys(
      final KvStoreColumn<K, V> column, final K from, final K to) {
    assertOpen();
    return createStream(
        column,
        Optional.of(column.getKeySerializer().serialize(to)),
        iter -> iter.seek(column.getKeySerializer().serialize(from)),
        readKey(column));
  }

  @Override
  @MustBeClosed
  public synchronized KvStoreTransaction startTransaction() {
    assertOpen();
    final RocksDbTransaction tx =
        new RocksDbTransaction(
            db,
            defaultHandle,
            this::getColumnHandleForWrite,
            this::getColumnHandle,
            openTransactions::remove);
    openTransactions.add(tx);
    return tx;
  }

  private static <K, V> Function<RocksIterator, ColumnEntry<K, V>> readEntry(
      final KvStoreColumn<K, V> column) {
    return it ->
        ColumnEntry.create(
            column.getKeySerializer().deserialize(it.key()),
            column.getValueSerializer().deserialize(it.value()));
  }

  private static <K, V> Function<RocksIterator, K> readKey(final KvStoreColumn<K, V> column) {
    return it -> column.getKeySerializer().deserialize(it.key());
  }

  /**
   * Streams the column from the position {@code setupIterator} seeks to, ending after {@code
   * maybeLastKey} when present.
   */
  @SuppressWarnings("MustBeClosedChecker")
  @MustBeClosed
  private <T> Stream<T> createStream(
      final KvStoreColumn<?, ?> column,
      final Optional<byte[]> maybeLastKey,
      final Consumer<RocksIterator> setupIterator,
      final Function<RocksIterator, T> readEntry) {
    assertOpen();
    final ColumnFamilyHandle handle = getColumnHandle(column);
    if (handle == null) {
      return Stream.empty();
    }
    final IteratorWithResources iterator =
        createIterator(
            maybeLastKey, readOptions -> db.newIterator(handle, readOptions), setupIterator);
    return RocksDbIterator.create(
            iterator.rocksIterator(), readEntry, closed::get, iterator.resources())
        .toStream();
  }

  /**
   * Creates an iterator and runs {@code setupIterator} on it. When {@code maybeLastKey} is present
   * RocksDB enforces it as an upper bound, so a seek stops at the end of the range instead of
   * stepping over every deletion tombstone up to the next live key. The {@link ReadOptions} and the
   * bound are native resources that must outlive the iterator, so they are handed back to be closed
   * after it, or closed here if the iterator cannot be set up.
   */
  @VisibleForTesting
  static IteratorWithResources createIterator(
      final Optional<byte[]> maybeLastKey,
      final Function<ReadOptions, RocksIterator> newIterator,
      final Consumer<RocksIterator> setupIterator) {
    // The bound is exclusive: with the default bytewise comparator the smallest key greater than
    // lastKey is lastKey followed by a zero byte
    final Optional<Slice> maybeUpperBound =
        maybeLastKey.map(lastKey -> new Slice(Arrays.copyOf(lastKey, lastKey.length + 1)));
    final ReadOptions readOptions = new ReadOptions();
    maybeUpperBound.ifPresent(readOptions::setIterateUpperBound);
    final List<AbstractNativeReference> resources =
        Stream.<AbstractNativeReference>concat(Stream.of(readOptions), maybeUpperBound.stream())
            .toList();
    RocksIterator rocksIterator = null;
    try {
      rocksIterator = newIterator.apply(readOptions);
      setupIterator.accept(rocksIterator);
      return new IteratorWithResources(rocksIterator, resources);
    } catch (final RuntimeException e) {
      if (rocksIterator != null) {
        rocksIterator.close();
      }
      resources.forEach(AbstractNativeReference::close);
      throw e;
    }
  }

  record IteratorWithResources(
      RocksIterator rocksIterator, List<AbstractNativeReference> resources) {}

  // Compaction is a costly operation, so we run it sequentially for each column family
  // to avoid impacting read performance by blocking all access to the database while compaction is
  // running. Compaction is handled by rocksdb in general this is a method used for debug tools ONLY
  @Override
  public void compact() {
    assertOpen();
    final List<ColumnFamilyHandle> handles = new ArrayList<>(columnHandles.values());
    handles.add(defaultHandle);
    LOG.info("Compacting {} RocksDB column families", handles.size());
    int compacted = 0;
    for (final ColumnFamilyHandle handle : handles) {
      try {
        final long startTime = System.currentTimeMillis();
        db.compactRange(handle);
        LOG.info(
            "Compacted column family {} of {} in {} ms",
            ++compacted,
            handles.size(),
            System.currentTimeMillis() - startTime);
      } catch (final RocksDBException e) {
        throw RocksDbExceptionUtil.wrapException("Failed to compact RocksDB column family", e);
      }
    }
  }

  @Override
  public <K, V> void compactRange(final KvStoreColumn<K, V> column, final K from, final K to) {
    compactionLock.readLock().lock();
    // Not exclusive, so automatic compactions keep running alongside it. By default a manual
    // compaction skips the bottom level, but tombstones can sit there unprocessed: compaction
    // moves a file that overlaps nothing below it down a level without rewriting it, so a file
    // of deletes for keys that were never written reaches the bottom level intact. Forcing the
    // bottom level drops them, and the optimized mode skips files this compaction just wrote.
    try (final CompactRangeOptions options =
        new CompactRangeOptions()
            .setExclusiveManualCompaction(false)
            .setBottommostLevelCompaction(BottommostLevelCompaction.kForceOptimized)
            // Use one background thread rather than all of them, so automatic compactions and
            // flushes are not held up behind it
            .setMaxSubcompactions(1)) {
      final ColumnFamilyHandle handle = getColumnHandle(column);
      if (handle == null) {
        return;
      }
      synchronized (runningCompactions) {
        assertOpen();
        runningCompactions.add(options);
      }
      try {
        db.compactRange(
            handle,
            column.getKeySerializer().serialize(from),
            column.getKeySerializer().serialize(to),
            options);
      } catch (final RocksDBException e) {
        if (closed.get()) {
          throw new ShuttingDownException();
        }
        throw RocksDbExceptionUtil.wrapException("Failed to compact RocksDB column range", e);
      } finally {
        synchronized (runningCompactions) {
          runningCompactions.remove(options);
        }
      }
    } finally {
      compactionLock.readLock().unlock();
    }
  }

  @Override
  public <K, V> OptionalLong countTombstones(
      final KvStoreColumn<K, V> column, final K from, final K to) {
    // Reads native file metadata, so it must not overlap close() either
    compactionLock.readLock().lock();
    try {
      assertOpen();
      final ColumnFamilyHandle handle = getColumnHandle(column);
      if (handle == null) {
        return OptionalLong.of(0);
      }
      final byte[] fromKey = column.getKeySerializer().serialize(from);
      final byte[] toKey = column.getKeySerializer().serialize(to);
      return OptionalLong.of(
          getOverlappingFiles(handle, fromKey, toKey).stream()
              .mapToLong(SstFileMetaData::numDeletions)
              .sum());
    } finally {
      compactionLock.readLock().unlock();
    }
  }

  @Override
  public <K, V> Optional<List<DataFile<K>>> getDataFiles(
      final KvStoreColumn<K, V> column, final K from, final K to) {
    // Reads native file metadata, so it must not overlap close() either
    compactionLock.readLock().lock();
    try {
      assertOpen();
      final ColumnFamilyHandle handle = getColumnHandle(column);
      if (handle == null) {
        return Optional.of(List.of());
      }
      final byte[] fromKey = column.getKeySerializer().serialize(from);
      final byte[] toKey = column.getKeySerializer().serialize(to);
      List<SstFileMetaData> files = getOverlappingFiles(handle, fromKey, toKey);
      if (files.isEmpty()) {
        // Deletes of keys that never reached a data file can still be in memory. Once flushed they
        // are tombstones in the range, so flush them before reporting the range as empty.
        try (final FlushOptions flushOptions = new FlushOptions().setWaitForFlush(true)) {
          db.flush(flushOptions, handle);
        } catch (final RocksDBException e) {
          throw RocksDbExceptionUtil.wrapException("Failed to flush RocksDB column", e);
        }
        files = getOverlappingFiles(handle, fromKey, toKey);
      }
      return Optional.of(
          files.stream()
              .map(
                  file ->
                      new DataFile<>(
                          column.getKeySerializer().deserialize(file.smallestKey()),
                          column.getKeySerializer().deserialize(file.largestKey()),
                          file.size()))
              .toList());
    } finally {
      compactionLock.readLock().unlock();
    }
  }

  private List<SstFileMetaData> getOverlappingFiles(
      final ColumnFamilyHandle handle, final byte[] fromKey, final byte[] toKey) {
    // The file metadata is held in memory, so this does no I/O, unlike reading the table
    // properties of every file
    final List<SstFileMetaData> files = new ArrayList<>();
    for (final LevelMetaData level : db.getColumnFamilyMetaData(handle).levels()) {
      for (final SstFileMetaData file : level.files()) {
        if (Arrays.compareUnsigned(file.largestKey(), fromKey) >= 0
            && Arrays.compareUnsigned(file.smallestKey(), toKey) <= 0) {
          files.add(file);
        }
      }
    }
    return files;
  }

  @Override
  public synchronized void close() throws Exception {
    if (closed.compareAndSet(false, true)) {
      synchronized (runningCompactions) {
        runningCompactions.forEach(options -> options.setCanceled(true));
      }
      compactionLock.writeLock().lock();
      try {
        for (RocksDbTransaction openTransaction : openTransactions) {
          openTransaction.closeViaDatabase();
        }
        db.syncWal();
        for (final AutoCloseable resource : resources) {
          resource.close();
        }
      } finally {
        compactionLock.writeLock().unlock();
      }
    }
  }

  private void assertOpen() {
    if (closed.get()) {
      throw new ShuttingDownException();
    }
  }

  private ColumnFamilyHandle getColumnHandle(final KvStoreColumn<?, ?> column) {
    return columnHandles.get(column);
  }

  private synchronized ColumnFamilyHandle getColumnHandleForWrite(
      final KvStoreColumn<?, ?> column) {
    assertOpen();
    final ColumnFamilyHandle existingHandle = columnHandles.get(column);
    if (existingHandle != null) {
      return existingHandle;
    }

    final ColumnFamilyDescriptor descriptor = columnDescriptors.get(column);
    if (descriptor == null) {
      throw DatabaseStorageException.unrecoverable("Column is not defined in the RocksDB schema");
    }

    try {
      final ColumnFamilyHandle columnHandle = db.createColumnFamily(descriptor);
      resources.add(Math.max(0, resources.size() - 1), columnHandle);
      columnHandles =
          ImmutableMap.<KvStoreColumn<?, ?>, ColumnFamilyHandle>builder()
              .putAll(columnHandles)
              .put(column, columnHandle)
              .build();
      return columnHandle;
    } catch (RocksDBException e) {
      throw RocksDbExceptionUtil.wrapException("Failed to create column family", e);
    }
  }
}
