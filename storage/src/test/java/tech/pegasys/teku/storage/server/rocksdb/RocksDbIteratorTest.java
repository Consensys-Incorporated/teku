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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.UINT64_SERIALIZER;

import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.ReadOptions;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.rocksdb.Status;
import org.rocksdb.Status.Code;
import org.rocksdb.Status.SubCode;
import org.rocksdb.TransactionDB;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.ShuttingDownException;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;

class RocksDbIteratorTest {

  private static final RocksDBException IO_ERROR =
      new RocksDBException("read failed", new Status(Code.IOError, SubCode.None, "read failed"));

  private final RocksIterator rocksIterator = mock(RocksIterator.class);
  private final AtomicBoolean databaseClosed = new AtomicBoolean(false);

  @BeforeAll
  static void loadLibrary() {
    RocksDB.loadLibrary();
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void hasNext_shouldThrowWhenIteratorEndedOnAnError() throws Exception {
    when(rocksIterator.isValid()).thenReturn(false);
    doThrow(IO_ERROR).when(rocksIterator).status();

    try (final RocksDbIterator<byte[]> iterator = createIterator()) {
      assertThatThrownBy(iterator::hasNext)
          .isInstanceOf(DatabaseStorageException.class)
          .hasCause(IO_ERROR)
          .satisfies(
              error -> assertThat(((DatabaseStorageException) error).isUnrecoverable()).isTrue());
      assertThatThrownBy(iterator::next)
          .isInstanceOf(DatabaseStorageException.class)
          .hasCause(IO_ERROR);
    }
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void hasNext_shouldReturnFalseAtTheEndOfTheData() throws Exception {
    when(rocksIterator.isValid()).thenReturn(false);
    doNothing().when(rocksIterator).status();

    try (final RocksDbIterator<byte[]> iterator = createIterator()) {
      assertThat(iterator.hasNext()).isFalse();
      assertThatThrownBy(iterator::next).isInstanceOf(NoSuchElementException.class);
    }
    verify(rocksIterator, atLeastOnce()).status();
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void toStream_shouldThrowInsteadOfEndingShortWhenIterationFails() throws Exception {
    // Two entries, then the read of the third fails
    final AtomicInteger position = new AtomicInteger();
    when(rocksIterator.isValid()).thenAnswer(invocation -> position.get() < 2);
    when(rocksIterator.key()).thenAnswer(invocation -> key(position.get() + 1));
    doAnswer(invocation -> position.incrementAndGet()).when(rocksIterator).next();
    doThrow(IO_ERROR).when(rocksIterator).status();
    final List<UInt64> read = new ArrayList<>();

    try (final Stream<byte[]> keys = createIterator().toStream()) {
      assertThatThrownBy(() -> keys.forEach(key -> read.add(UINT64_SERIALIZER.deserialize(key))))
          .isInstanceOf(DatabaseStorageException.class)
          .hasCause(IO_ERROR);
    }
    assertThat(read).containsExactly(UInt64.ONE, UInt64.valueOf(2));
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void shouldThrowShuttingDownWhenDatabaseIsClosed() throws Exception {
    when(rocksIterator.isValid()).thenReturn(true);
    try (final RocksDbIterator<byte[]> iterator = createIterator()) {
      databaseClosed.set(true);
      assertThatThrownBy(iterator::hasNext).isInstanceOf(ShuttingDownException.class);
      assertThatThrownBy(iterator::next).isInstanceOf(ShuttingDownException.class);
      assertThatThrownBy(iterator::toStream).isInstanceOf(ShuttingDownException.class);
    }
  }

  @Test
  @SuppressWarnings("MustBeClosedChecker")
  void shouldThrowIllegalStateWhenIteratorIsClosed() {
    when(rocksIterator.isValid()).thenReturn(true);
    final RocksDbIterator<byte[]> iterator = createIterator();
    iterator.close();

    assertThatThrownBy(iterator::hasNext).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(iterator::next).isInstanceOf(IllegalStateException.class);
    verify(rocksIterator).close();
  }

  @Test
  void getLastKey_shouldThrowWhenSeekEndedOnAnError() throws Exception {
    final TransactionDB db = mock(TransactionDB.class);
    final ColumnFamilyHandle handle = mock(ColumnFamilyHandle.class);
    final KvStoreColumn<UInt64, UInt64> column =
        KvStoreColumn.create(1, UINT64_SERIALIZER, UINT64_SERIALIZER);
    when(db.newIterator(handle)).thenReturn(rocksIterator);
    when(db.newIterator(any(ColumnFamilyHandle.class), any(ReadOptions.class)))
        .thenReturn(rocksIterator);
    when(rocksIterator.isValid()).thenReturn(false);
    doThrow(IO_ERROR).when(rocksIterator).status();
    final RocksDbInstance instance =
        new RocksDbInstance(
            db,
            mock(ColumnFamilyHandle.class),
            ImmutableMap.of(column, handle),
            Map.of(),
            new ArrayList<>());

    assertThatThrownBy(() -> instance.getLastKey(column))
        .isInstanceOf(DatabaseStorageException.class)
        .hasCause(IO_ERROR);
    assertThatThrownBy(() -> instance.getFloorEntry(column, UInt64.ONE))
        .isInstanceOf(DatabaseStorageException.class)
        .hasCause(IO_ERROR);
    assertThatThrownBy(() -> instance.getFirstEntry(column))
        .isInstanceOf(DatabaseStorageException.class)
        .hasCause(IO_ERROR);
  }

  @Test
  void getLastKey_shouldReturnEmptyForAnEmptyColumn() throws Exception {
    final TransactionDB db = mock(TransactionDB.class);
    final ColumnFamilyHandle handle = mock(ColumnFamilyHandle.class);
    final KvStoreColumn<UInt64, UInt64> column =
        KvStoreColumn.create(1, UINT64_SERIALIZER, UINT64_SERIALIZER);
    when(db.newIterator(handle)).thenReturn(rocksIterator);
    when(rocksIterator.isValid()).thenReturn(false);
    doNothing().when(rocksIterator).status();
    final RocksDbInstance instance =
        new RocksDbInstance(
            db,
            mock(ColumnFamilyHandle.class),
            ImmutableMap.of(column, handle),
            Map.of(),
            new ArrayList<>());

    assertThat(instance.getLastKey(column)).isEmpty();
  }

  @SuppressWarnings("MustBeClosedChecker")
  private RocksDbIterator<byte[]> createIterator() {
    return RocksDbIterator.create(
        rocksIterator, RocksIterator::key, databaseClosed::get, List.of());
  }

  private static byte[] key(final long value) {
    return UINT64_SERIALIZER.serialize(UInt64.valueOf(value));
  }
}
