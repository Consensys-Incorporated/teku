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

package tech.pegasys.teku.spec.signatures.xmss;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A key's leaves are handed out once each, and each is recorded before it is handed out (PQ
 * validator.md, Protection best practices).
 */
class LocalXmssLeafCountersTest {
  private static final Logger LOG = LogManager.getLogger();
  private static final UInt64 FULL_KEY_FIRST = UInt64.ZERO;
  private static final UInt64 FULL_KEY_LAST = XmssLeafCounter.XMSS_KEY_LEAVES.minus(1);

  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final long GENESIS_TIME = 1_000;
  private static final Supplier<SafeFuture<UInt64>> GENESIS_TIME_SUPPLIER =
      () -> SafeFuture.completedFuture(UInt64.valueOf(GENESIS_TIME));
  private static final int SECONDS_PER_SLOT = SPEC.getGenesisSpecConfig().getSecondsPerSlot();
  // A key without a counter that is loaded in slot 0 starts here
  private static final int LIMIT_IN_FIRST_SLOT = 1 + XmssLeafLimit.SPARE_LEAVES + 1;

  private final StubTimeProvider timeProvider =
      StubTimeProvider.withTimeInSeconds(GENESIS_TIME - 60);
  private final XmssPublicKey key = publicKey(1);
  private final XmssPublicKey otherKey = publicKey(2);
  private final List<LocalXmssLeafCounters> opened = new ArrayList<>();

  @TempDir Path dir;

  @AfterEach
  void stop() throws IOException {
    for (final LocalXmssLeafCounters counters : opened) {
      counters.close();
    }
    opened.clear();
  }

  @Test
  void newKeyStartsAtLeafOneAndTakesLeavesInOrder() throws IOException {
    final LocalXmssLeafCounters counters = startWithNewKeys(key, otherKey);

    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(1));
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(2));
    assertThat(take(counters, otherKey)).isEqualTo(UInt64.valueOf(1));
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(3));
  }

  @Test
  void recordsTheCounterPastEachLeafBeforeHandingItOut() throws IOException {
    final LocalXmssLeafCounters counters = startWithNewKeys(key);

    take(counters, key);
    take(counters, key);

    assertThat(Files.readString(counterFile(key), UTF_8)).isEqualTo("next_leaf_index: 3\n");
  }

  @Test
  void neverReusesALeafAfterARestart() throws IOException {
    take(startWithNewKeys(key), key);
    take(restart(), key);

    assertThat(take(restart(), key)).isEqualTo(UInt64.valueOf(3));
  }

  @Test
  void saysWhetherAKeyHasACounter() throws IOException {
    // Checks that it has none yet
    final LocalXmssLeafCounters counters = startWithNewKeys(key);

    take(counters, key);

    assertThat(counters.openCounter(key)).isTrue();
    assertThat(restart().openCounter(key)).isTrue();
  }

  @Test
  void goesOnPastEveryLeafAKeyCanHaveUsedOnceItsCounterIsLost() throws IOException {
    final LocalXmssLeafCounters first = startWithNewKeys(key, otherKey);
    take(first, key);
    take(first, otherKey);
    advanceSlots(10);
    Files.delete(counterFile(key));

    final LocalXmssLeafCounters counters = restart();
    assertThat(counters.openCounter(key)).isFalse();
    assertThat(counters.openCounter(otherKey)).isTrue();
    advanceSlots(3);

    final int limitWhenLoaded = LIMIT_IN_FIRST_SLOT + 10;
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(limitWhenLoaded));
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(limitWhenLoaded + 1));
    // A key that still has its counter skips nothing
    assertThat(take(counters, otherKey)).isEqualTo(UInt64.valueOf(2));
    // Nor does the first on the next start
    assertThat(take(restart(), key)).isEqualTo(UInt64.valueOf(limitWhenLoaded + 2));
  }

  @Test
  void waitsForTheNextSlotWhenTheCounterWasLostInThisOne() throws IOException {
    startWithNewKeys();
    final LocalXmssLeafCounters counters = restart();
    counters.openCounter(key);

    try (LogCaptor logCaptor = LogCaptor.forClass(LocalXmssLeafCounters.class)) {
      for (int i = 0; i < 2; i++) {
        assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
            .isCompletedExceptionallyWith(IllegalStateException.class)
            .hasMessageContaining("Not signing with XMSS key " + key + " yet");
      }
      assertThat(logCaptor.getWarnLogs()).hasSize(1);
    }
    assertThat(counterFile(key)).doesNotExist();

    advanceSlots(1);
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(LIMIT_IN_FIRST_SLOT));
  }

  @Test
  void startsAKeyThatWasNotOpenedFromItsFirstRequest() throws IOException {
    startWithNewKeys();
    final LocalXmssLeafCounters counters = restart();
    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IllegalStateException.class);

    advanceSlots(1);

    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(LIMIT_IN_FIRST_SLOT));
  }

  @Test
  void neverReusesALeafHoweverOftenTheCounterIsLost() throws IOException {
    final int losses = 100;
    // At most two slots before each start and two after it
    final int mostLeaves = LIMIT_IN_FIRST_SLOT + losses * 4;
    final Random random = new Random(42);
    final Set<UInt64> handedOut = new HashSet<>();
    LocalXmssLeafCounters counters = startWithNewKeys(key);
    // Most of the first slot's leaves are used already, as each one taken is a write to disk
    final int alreadyUsed = LIMIT_IN_FIRST_SLOT - 10;
    IntStream.range(0, alreadyUsed).mapToObj(UInt64::valueOf).forEach(handedOut::add);
    Files.writeString(counterFile(key), "next_leaf_index: " + alreadyUsed + "\n", UTF_8);
    for (int loss = 0; loss < losses; loss++) {
      // Far more than any validator signs: every leaf the key may take by now
      Optional<UInt64> leaf = tryTake(counters, key);
      while (leaf.isPresent()) {
        assertThat(handedOut.add(leaf.get())).describedAs("leaf %s is new", leaf.get()).isTrue();
        assertThat(handedOut).hasSizeLessThan(mostLeaves);
        leaf = tryTake(counters, key);
      }
      Files.deleteIfExists(counterFile(key));
      // Often within the same slot
      timeProvider.advanceTimeBySeconds(random.nextInt(2 * SECONDS_PER_SLOT));
      counters = restart();
      counters.openCounter(key);
      timeProvider.advanceTimeBySeconds(random.nextInt(2 * SECONDS_PER_SLOT));
    }
    assertThat(handedOut).hasSizeGreaterThan(LIMIT_IN_FIRST_SLOT);
  }

  @Test
  void handsOutNoLeafBeforeTheFirstPqSlot() throws IOException {
    final LocalXmssLeafCounters counters = start();
    counters.openCounter(key);

    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IllegalStateException.class);
    assertThat(counterFile(key)).doesNotExist();
  }

  @Test
  void asksForTheGenesisTimeOnlyOnceAKeySigns() throws IOException {
    // The beacon node may not answer while validators load, and then would never do
    final SafeFuture<UInt64> genesisTime = new SafeFuture<>();
    final AtomicInteger genesisTimeRequests = new AtomicInteger();
    final LocalXmssLeafCounters counters =
        start(
            SyncDataAccessor.create(dir),
            () -> {
              genesisTimeRequests.incrementAndGet();
              return genesisTime;
            });
    counters.openCounter(key);
    assertThat(genesisTimeRequests).hasValue(0);
    // The key was loaded before genesis, so it is new although it signs after
    advanceSlots(100);

    final SafeFuture<UInt64> leaf = counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST);
    assertThat(leaf).isNotDone();
    genesisTime.complete(UInt64.valueOf(GENESIS_TIME));

    assertThat(safeJoin(leaf)).isEqualTo(UInt64.ONE);
  }

  @Test
  void refusesAKeyWithoutACounterThatCanHaveUsedItsWholeRange() throws IOException {
    final UInt64 last = UInt64.valueOf(LIMIT_IN_FIRST_SLOT - 1);
    startWithNewKeys();
    final LocalXmssLeafCounters counters = restart();
    counters.openCounter(key);
    advanceSlots(1);

    try (LogCaptor logCaptor = LogCaptor.forClass(LocalXmssLeafCounters.class)) {
      for (int i = 0; i < 2; i++) {
        assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, last))
            .isCompletedExceptionallyWith(XmssLeavesUsedUpException.class);
      }
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains(key.toString(), "has no leaf counter", counterFile(key).toString());
    }
    assertThat(counterFile(key)).doesNotExist();

    // As the message says to
    Files.writeString(counterFile(key), "next_leaf_index: 20\n", UTF_8);
    assertThat(safeJoin(counters.takeNextLeaf(key, FULL_KEY_FIRST, last)))
        .isEqualTo(UInt64.valueOf(20));
  }

  @Test
  void prunedKeyStartsPastTheProofOfPossessionAtTheFirstLeafOfItsRange() throws IOException {
    final UInt64 first = UInt64.valueOf((1 << 15) - (1 << 9));
    final UInt64 last = UInt64.valueOf((1 << 15) + (1 << 9) - 1);
    final LocalXmssLeafCounters counters = startWithNewKeys(key);

    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(first.plus(1));
    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(first.plus(2));
  }

  @Test
  void refusesOnceTheKeysRangeIsUsedUpAndRecordsNothing() throws IOException {
    final UInt64 first = UInt64.valueOf(10);
    final UInt64 last = UInt64.valueOf(11);
    final LocalXmssLeafCounters counters = startWithNewKeys(key);
    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(last);

    assertRefusesAsUsedUp(counters, first, last);
    assertThat(Files.readString(counterFile(key), UTF_8)).isEqualTo("next_leaf_index: 12\n");
  }

  @Test
  void refusesAfterTheLastLeafOfAFullKey() throws IOException {
    Files.writeString(
        counterFile(key), "next_leaf_index: " + XmssLeafCounter.XMSS_KEY_LEAVES + "\n", UTF_8);

    assertRefusesAsUsedUp(start(), FULL_KEY_FIRST, FULL_KEY_LAST);
  }

  @Test
  void warnsOnceWhenLessThanATenthOfAKeysLeavesAreLeft() throws IOException {
    final UInt64 first = UInt64.valueOf(1000);
    final UInt64 last = UInt64.valueOf(1099);
    final LocalXmssLeafCounters counters = startWithNewKeys(key);
    advanceSlots(100);
    Files.writeString(counterFile(key), "next_leaf_index: 1089\n", UTF_8);

    try (LogCaptor logCaptor = LogCaptor.forClass(LocalXmssLeafCounters.class)) {
      assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(UInt64.valueOf(1089));
      assertThat(logCaptor.getWarnLogs()).isEmpty();

      while (safeJoin(counters.takeNextLeaf(key, first, last)).isLessThan(last)) {
        assertThat(logCaptor.getWarnLogs())
            .singleElement()
            .asString()
            .contains(
                "XMSS key " + key + " has 9 of its 100 leaves left",
                "exit it with a withdrawal request from its execution address",
                "or consolidate it into a new validator with a different key");
      }
      assertThat(logCaptor.getWarnLogs()).hasSize(1);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
  }

  @Test
  void handsOutNoLeafWhenTheCounterCannotBeWritten() throws IOException {
    final SyncDataAccessor failingAccessor = mock(SyncDataAccessor.class);
    when(failingAccessor.read(any())).thenReturn(Optional.empty());
    doThrow(new IOException("disk full")).when(failingAccessor).syncedWrite(any(), any());
    final LocalXmssLeafCounters counters = start(failingAccessor, GENESIS_TIME_SUPPLIER);
    counters.openCounter(key);
    advanceToGenesis();

    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IOException.class);
  }

  @Test
  void handsOutNoLeafWhenTheCounterCannotBeRead() throws IOException {
    final SyncDataAccessor accessor = mock(SyncDataAccessor.class);
    when(accessor.read(any())).thenReturn(Optional.of(Bytes.wrap("lost\n".getBytes(UTF_8))));
    final LocalXmssLeafCounters counters = start(accessor, GENESIS_TIME_SUPPLIER);

    assertThatThrownBy(() -> counters.openCounter(key))
        .isInstanceOf(IllegalArgumentException.class);
    advanceToGenesis();
    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IllegalArgumentException.class);
    verify(accessor, never()).syncedWrite(any(), any());
  }

  @Test
  void handsOutEachLeafOnceUnderConcurrentRequests() throws Exception {
    final LocalXmssLeafCounters counters = startWithNewKeys(key);
    advanceSlots(200);

    assertThat(takeConcurrently(counters, 200)).hasSize(200);
    assertThat(take(restart(), key)).isEqualTo(UInt64.valueOf(201));
  }

  @Test
  void twoNodesSharingADirectoryNeverHandOutTheSameLeaf() throws Exception {
    final int nodeCount = 2;
    final int leavesPerNode = 50;
    startWithNewKeys();
    stop();
    final XmssLeafLimit leafLimit = new XmssLeafLimit(SPEC, timeProvider, GENESIS_TIME_SUPPLIER);
    Files.writeString(counterFile(key), "next_leaf_index: 1\n", UTF_8);
    final SyncDataAccessor dataAccessor = SyncDataAccessor.create(dir);
    final CyclicBarrier startTogether = new CyclicBarrier(nodeCount);
    final Queue<UInt64> handedOut = new ConcurrentLinkedQueue<>();
    final Queue<LocalXmssLeafCounters> started = new ConcurrentLinkedQueue<>();
    final Queue<InvalidConfigurationException> refused = new ConcurrentLinkedQueue<>();
    final ExecutorService executor = Executors.newFixedThreadPool(nodeCount);
    try {
      final List<Future<?>> nodes = new ArrayList<>();
      for (int i = 0; i < nodeCount; i++) {
        nodes.add(
            executor.submit(
                () -> {
                  startTogether.await();
                  final LocalXmssLeafCounters counters;
                  try {
                    counters = new LocalXmssLeafCounters(dataAccessor, dir, leafLimit);
                  } catch (final InvalidConfigurationException e) {
                    refused.add(e);
                    return null;
                  }
                  started.add(counters);
                  for (int leaf = 0; leaf < leavesPerNode; leaf++) {
                    // A request that fails has no leaf to sign at
                    counters
                        .takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST)
                        .thenAccept(handedOut::add)
                        .finishError(LOG);
                  }
                  return null;
                }));
      }
      for (final Future<?> node : nodes) {
        node.get();
      }
    } finally {
      executor.shutdownNow();
      opened.addAll(started);
    }

    assertThat(handedOut).hasSize(leavesPerNode).doesNotHaveDuplicates();
    assertThat(refused)
        .singleElement()
        .satisfies(e -> assertThat(e).hasMessageContaining("are in use by another Teku"));
  }

  @Test
  void anotherNodeCanUseTheDirectoryOnceTheFirstHasStopped() throws IOException {
    take(startWithNewKeys(key), key);
    assertThatThrownBy(this::start).isInstanceOf(InvalidConfigurationException.class);

    stop();

    assertThat(take(start(), key)).isEqualTo(UInt64.valueOf(2));
  }

  @Test
  void handsOutNoLeafOnceClosed() throws IOException {
    final LocalXmssLeafCounters counters = startWithNewKeys(key);
    counters.close();

    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IllegalStateException.class)
        .hasMessageContaining("are closed");
  }

  @Test
  void handsOutEachLeafOnceUnderConcurrentRequestsForAKeyThatLostItsCounter() throws Exception {
    startWithNewKeys();
    final LocalXmssLeafCounters counters = restart();
    counters.openCounter(key);
    advanceSlots(200);
    final Set<UInt64> distinct = takeConcurrently(counters, 200);

    assertThat(distinct)
        .hasSize(200)
        .allMatch(leaf -> leaf.isGreaterThanOrEqualTo(LIMIT_IN_FIRST_SLOT));
  }

  // Opens keys that have never signed before genesis, then moves to genesis
  private LocalXmssLeafCounters startWithNewKeys(final XmssPublicKey... keys) throws IOException {
    final LocalXmssLeafCounters counters = start();
    for (final XmssPublicKey newKey : keys) {
      assertThat(counters.openCounter(newKey)).isFalse();
    }
    advanceToGenesis();
    return counters;
  }

  private void advanceToGenesis() {
    timeProvider.advanceTimeBySeconds(GENESIS_TIME - timeProvider.getTimeInSeconds().longValue());
  }

  private void advanceSlots(final int slots) {
    timeProvider.advanceTimeBySeconds((long) slots * SECONDS_PER_SLOT);
  }

  private LocalXmssLeafCounters restart() throws IOException {
    stop();
    return start();
  }

  private LocalXmssLeafCounters start() {
    return start(SyncDataAccessor.create(dir), GENESIS_TIME_SUPPLIER);
  }

  private LocalXmssLeafCounters start(
      final SyncDataAccessor dataAccessor, final Supplier<SafeFuture<UInt64>> genesisTimeSupplier) {
    final LocalXmssLeafCounters counters =
        new LocalXmssLeafCounters(
            dataAccessor, dir, new XmssLeafLimit(SPEC, timeProvider, genesisTimeSupplier));
    opened.add(counters);
    return counters;
  }

  private static UInt64 take(final LocalXmssLeafCounters counters, final XmssPublicKey key) {
    return safeJoin(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST));
  }

  private void assertRefusesAsUsedUp(
      final LocalXmssLeafCounters counters, final UInt64 firstLeaf, final UInt64 lastLeaf) {
    try (LogCaptor logCaptor = LogCaptor.forClass(LocalXmssLeafCounters.class)) {
      for (int i = 0; i < 2; i++) {
        assertThatSafeFuture(counters.takeNextLeaf(key, firstLeaf, lastLeaf))
            .isCompletedExceptionallyWith(XmssLeavesUsedUpException.class);
      }
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains(
              "XMSS key " + key + " has used every leaf up to " + lastLeaf,
              "exit it with a withdrawal request from its execution address");
    }
  }

  // Empty if the key may not sign yet
  private static Optional<UInt64> tryTake(
      final LocalXmssLeafCounters counters, final XmssPublicKey key) {
    return safeJoin(
        counters
            .takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST)
            .thenApply(Optional::of)
            .exceptionally(__ -> Optional.empty()));
  }

  private Set<UInt64> takeConcurrently(final LocalXmssLeafCounters counters, final int requests)
      throws Exception {
    final ExecutorService executor = Executors.newFixedThreadPool(8);
    try {
      final List<Future<UInt64>> leaves = new ArrayList<>();
      for (int i = 0; i < requests; i++) {
        leaves.add(executor.submit(() -> take(counters, key)));
      }
      final Set<UInt64> distinct = new HashSet<>();
      for (final Future<UInt64> leaf : leaves) {
        distinct.add(leaf.get());
      }
      return distinct;
    } finally {
      executor.shutdownNow();
    }
  }

  private Path counterFile(final XmssPublicKey key) {
    return dir.resolve(key.toBytes().toUnprefixedHexString() + LocalXmssLeafCounters.FILE_SUFFIX);
  }

  private static XmssPublicKey publicKey(final int seed) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) seed, 40));
  }
}
