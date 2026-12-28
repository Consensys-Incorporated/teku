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

package tech.pegasys.teku.storage.server.leveldb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.BYTES32_SERIALIZER;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.BYTES_SERIALIZER;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.UINT64_SERIALIZER;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.iq80.leveldb.DB;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.DatabaseVersion;
import tech.pegasys.teku.storage.server.ShuttingDownException;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.KvStoreConfiguration;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;

class LevelDbInstanceTest {

  private static final KvStoreColumn<UInt64, UInt64> COLUMN =
      KvStoreColumn.create(1, UINT64_SERIALIZER, UINT64_SERIALIZER);
  private static final int KEY_COUNT = 100;
  // Sized so that registering iterators without the lock fails in nearly every run, on two cores
  // too, while the test stays at about a second
  private static final int ROUNDS = 10;
  private static final int STREAM_THREADS = 2;
  private static final int STREAM_PAIRS_PER_THREAD = 5_000;
  private static final int TIMEOUT_SECONDS = 60;

  private final ExecutorService executor = Executors.newFixedThreadPool(STREAM_THREADS + 1);

  @TempDir Path tempDir;

  private StubMetricsSystem metricsSystem;
  private KvStoreAccessor instance;

  @AfterEach
  void tearDown() throws Exception {
    executor.shutdownNow();
    if (instance != null) {
      instance.close();
    }
  }

  @Test
  void shouldCloseEveryIteratorWhenStreamsAndLookupsRunConcurrently() throws Exception {
    // Whether the threads interleave badly is down to timing, so try on several fresh databases
    for (int round = 0; round < ROUNDS; round++) {
      openDatabase(tempDir.resolve("round" + round));

      final long iteratorsUsed = streamAndLookUpEntriesConcurrently();

      // Every stream has been closed and every lookup has returned, so no iterator is still open
      assertThat(closedIterators())
          .describedAs("Iterators closed in round %s", round)
          .isEqualTo(iteratorsUsed);
      assertThatCode(instance::close)
          .describedAs("Closing the database in round %s", round)
          .doesNotThrowAnyException();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("streamOpeners")
  void shouldNotOpenIteratorWhenClosedWhileStreamWaitsForTheLock(
      final String name, final Function<KvStoreAccessor, Stream<?>> openStream) throws Exception {
    final DB db = mock(DB.class);
    when(db.iterator(any())).thenReturn(mock(CustomDBIterator.class));
    final LevelDbInstance levelDb =
        new LevelDbInstance(db, new StubMetricsSystem(), TekuMetricCategory.STORAGE);
    final AtomicReference<Throwable> streamFailure = new AtomicReference<>();
    final Thread streamThread =
        new Thread(
            () -> {
              try (final Stream<?> stream = openStream.apply(levelDb)) {
                assertThat(stream).isNotNull();
              } catch (final Throwable t) {
                streamFailure.set(t);
              }
            });

    // The instance guards its iterators with its own monitor, so holding it makes the stream wait
    synchronized (levelDb) {
      streamThread.start();
      waitFor(() -> assertThat(streamThread.getState()).isEqualTo(Thread.State.BLOCKED));
      levelDb.close();
    }
    streamThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

    assertThat(streamFailure.get()).isInstanceOf(ShuttingDownException.class);
    verify(db, never()).iterator(any());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("streamOpeners")
  void shouldNotCloseIteratorWhileStreamIsSeeking(
      final String name, final Function<KvStoreAccessor, Stream<?>> openStream) throws Exception {
    final DB db = mock(DB.class);
    final CustomDBIterator iterator = mock(CustomDBIterator.class);
    when(db.iterator(any())).thenReturn(iterator);
    final LevelDbInstance levelDb =
        new LevelDbInstance(db, new StubMetricsSystem(), TekuMetricCategory.STORAGE);
    final Thread closeThread =
        new Thread(() -> assertThatCode(levelDb::close).doesNotThrowAnyException());
    final AtomicBoolean iteratorClosed = new AtomicBoolean(false);
    final AtomicBoolean closedDuringSeek = new AtomicBoolean(false);
    doAnswer(
            invocation -> {
              iteratorClosed.set(true);
              return null;
            })
        .when(iterator)
        .close();
    doAnswer(
            invocation -> {
              // Let close() get as far as it can before the seek returns
              closeThread.start();
              waitFor(
                  () ->
                      assertThat(closeThread.getState())
                          .isIn(Thread.State.BLOCKED, Thread.State.TERMINATED));
              closedDuringSeek.set(iteratorClosed.get());
              return null;
            })
        .when(iterator)
        .seek(any());

    try (final Stream<?> stream = openStream.apply(levelDb)) {
      closeThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

      assertThat(closedDuringSeek).isFalse();
      assertThat(iteratorClosed).isTrue();
      assertThatThrownBy(stream::findFirst).isInstanceOf(ShuttingDownException.class);
    }
  }

  @Test
  void emptyValueIsReadBackAsPresent() throws Exception {
    final KvStoreColumn<Bytes32, Bytes> firstColumn =
        KvStoreColumn.create(2, BYTES32_SERIALIZER, BYTES_SERIALIZER);
    final KvStoreColumn<Bytes32, Bytes> secondColumn =
        KvStoreColumn.create(3, BYTES32_SERIALIZER, BYTES_SERIALIZER);
    final List<KvStoreColumn<?, ?>> columns = List.of(firstColumn, secondColumn);
    final Path databaseDir = tempDir.resolve("empty");
    final Bytes32 key = Bytes32.fromHexStringLenient("0x01");
    openDatabase(databaseDir, columns);
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      transaction.put(firstColumn, key, Bytes.EMPTY);
      transaction.put(secondColumn, key, Bytes.EMPTY);
      transaction.commit();
    }

    assertThat(instance.get(firstColumn, key)).contains(Bytes.EMPTY);
    assertThat(instance.get(secondColumn, key)).contains(Bytes.EMPTY);

    // Again once the values are read from disk rather than from this instance
    instance.close();
    openDatabase(databaseDir, columns);
    assertThat(instance.get(firstColumn, key)).contains(Bytes.EMPTY);
    assertThat(instance.get(secondColumn, key)).contains(Bytes.EMPTY);
  }

  @Test
  void floorEntryStaysInsideItsColumn() {
    // LevelDB keeps every column in one key space: the lower column's keys sort just before these
    // and the upper column's just after
    final KvStoreColumn<UInt64, UInt64> lowerColumn =
        KvStoreColumn.create(2, UINT64_SERIALIZER, UINT64_SERIALIZER);
    final KvStoreColumn<UInt64, Bytes32> column =
        KvStoreColumn.create(3, UINT64_SERIALIZER, BYTES32_SERIALIZER);
    final KvStoreColumn<UInt64, Bytes> upperColumn =
        KvStoreColumn.create(4, UINT64_SERIALIZER, BYTES_SERIALIZER);
    final Bytes32 rootAt64 = Bytes32.fromHexStringLenient("0x40");
    final Bytes32 rootAt96 = Bytes32.fromHexStringLenient("0x60");
    openDatabase(tempDir.resolve("floor"), List.of(lowerColumn, column, upperColumn));
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      transaction.put(lowerColumn, UInt64.valueOf(10), UInt64.ONE);
      transaction.put(lowerColumn, UInt64.valueOf(1_000), UInt64.ONE);
      transaction.put(upperColumn, UInt64.ZERO, Bytes.of(1));
      transaction.put(upperColumn, UInt64.valueOf(1_000), Bytes.of(1));
      transaction.commit();
    }

    // An empty column between two populated ones
    assertThat(instance.getFirstEntry(column)).isEmpty();
    assertThat(instance.getFloorEntry(column, UInt64.ZERO)).isEmpty();
    assertThat(instance.getFloorEntry(column, UInt64.valueOf(63))).isEmpty();
    assertThat(instance.getFloorEntry(column, UInt64.valueOf(200))).isEmpty();

    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      transaction.put(column, UInt64.valueOf(64), rootAt64);
      transaction.put(column, UInt64.valueOf(96), rootAt96);
      transaction.commit();
    }

    assertThat(instance.getFloorEntry(column, UInt64.valueOf(63))).isEmpty();
    assertThat(instance.getFloorEntry(column, UInt64.valueOf(64)))
        .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
    assertThat(instance.getFloorEntry(column, UInt64.valueOf(95)))
        .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
    assertThat(instance.getFloorEntry(column, UInt64.valueOf(200)))
        .contains(ColumnEntry.create(UInt64.valueOf(96), rootAt96));
    assertThat(instance.getFirstEntry(column))
        .contains(ColumnEntry.create(UInt64.valueOf(64), rootAt64));
  }

  // The tests close the streams these open
  @SuppressWarnings("MustBeClosedChecker")
  static Stream<Arguments> streamOpeners() {
    final Function<KvStoreAccessor, Stream<?>> entries = accessor -> accessor.stream(COLUMN);
    final Function<KvStoreAccessor, Stream<?>> keys = accessor -> accessor.streamKeys(COLUMN);
    return Stream.of(Arguments.of("stream", entries), Arguments.of("streamKeys", keys));
  }

  private void openDatabase(final Path databaseDir) {
    openDatabase(databaseDir, List.of(COLUMN));
    try (final KvStoreTransaction transaction = instance.startTransaction()) {
      for (int i = 0; i < KEY_COUNT; i++) {
        transaction.put(COLUMN, UInt64.valueOf(i), valueFor(UInt64.valueOf(i)));
      }
      transaction.commit();
    }
  }

  private void openDatabase(final Path databaseDir, final List<KvStoreColumn<?, ?>> columns) {
    assumeThat(DatabaseVersion.tryLoadLeveldbNativeLibrary())
        .describedAs("LevelDB is supported on this platform")
        .isTrue();
    metricsSystem = new StubMetricsSystem();
    instance =
        LevelDbInstanceFactory.create(
            metricsSystem,
            TekuMetricCategory.STORAGE,
            KvStoreConfiguration.v6SingleDefaults().withDatabaseDir(databaseDir),
            columns,
            List.of(),
            List.of(),
            List.of());
  }

  /**
   * Opens and closes streams on some threads while another looks up floor entries, as the query
   * threads of a running node do.
   *
   * @return the number of iterators the database opened for it: one per stream and one per lookup
   */
  private long streamAndLookUpEntriesConcurrently() throws Exception {
    final CyclicBarrier start = new CyclicBarrier(STREAM_THREADS + 1);
    final AtomicBoolean streamsDone = new AtomicBoolean(false);
    final List<Future<Long>> streamThreads = new ArrayList<>();
    for (int i = 0; i < STREAM_THREADS; i++) {
      streamThreads.add(
          executor.submit(
              () -> {
                start.await();
                return openAndCloseStreams();
              }));
    }
    final Future<Long> lookupThread =
        executor.submit(
            () -> {
              start.await();
              return lookUpFloorEntriesUntil(streamsDone);
            });

    long iteratorsUsed = 0;
    try {
      for (final Future<Long> streamThread : streamThreads) {
        iteratorsUsed += streamThread.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      }
    } finally {
      streamsDone.set(true);
    }
    return iteratorsUsed + lookupThread.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  private long openAndCloseStreams() {
    final ColumnEntry<UInt64, UInt64> firstEntry =
        ColumnEntry.create(UInt64.ZERO, valueFor(UInt64.ZERO));
    for (int i = 0; i < STREAM_PAIRS_PER_THREAD; i++) {
      try (final Stream<ColumnEntry<UInt64, UInt64>> entries = instance.stream(COLUMN)) {
        assertThat(entries.findFirst()).contains(firstEntry);
      }
      try (final Stream<UInt64> keys = instance.streamKeys(COLUMN)) {
        assertThat(keys.findFirst()).contains(UInt64.ZERO);
      }
    }
    return 2L * STREAM_PAIRS_PER_THREAD;
  }

  private long lookUpFloorEntriesUntil(final AtomicBoolean done) {
    long lookups = 0;
    while (!done.get()) {
      final UInt64 key = UInt64.valueOf(lookups % KEY_COUNT);
      assertThat(instance.getFloorEntry(COLUMN, key))
          .contains(ColumnEntry.create(key, valueFor(key)));
      lookups++;
    }
    return lookups;
  }

  private static UInt64 valueFor(final UInt64 key) {
    return key.times(2);
  }

  private long closedIterators() {
    return metricsSystem.getCounterValue(TekuMetricCategory.STORAGE, "closed_iterators_total");
  }
}
