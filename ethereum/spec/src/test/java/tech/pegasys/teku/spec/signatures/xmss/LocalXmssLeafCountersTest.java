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
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A key's leaves are handed out once each, and each is recorded before it is handed out (PQ
 * validator.md, Protection best practices).
 */
class LocalXmssLeafCountersTest {
  private static final UInt64 FULL_KEY_FIRST = UInt64.ZERO;
  private static final UInt64 FULL_KEY_LAST = XmssLeafCounter.XMSS_KEY_LEAVES.minus(1);

  private final XmssPublicKey key = publicKey(1);
  private final XmssPublicKey otherKey = publicKey(2);

  @TempDir Path dir;

  @Test
  void newKeyStartsAtLeafOneAndTakesLeavesInOrder() {
    final LocalXmssLeafCounters counters = counters();

    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(1));
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(2));
    assertThat(take(counters, otherKey)).isEqualTo(UInt64.valueOf(1));
    assertThat(take(counters, key)).isEqualTo(UInt64.valueOf(3));
  }

  @Test
  void recordsTheCounterPastEachLeafBeforeHandingItOut() throws IOException {
    final LocalXmssLeafCounters counters = counters();

    take(counters, key);
    take(counters, key);

    assertThat(Files.readString(counterFile(key), UTF_8)).isEqualTo("next_leaf_index: 3\n");
  }

  @Test
  void neverReusesALeafAfterARestart() {
    take(counters(), key);
    take(counters(), key);

    assertThat(take(counters(), key)).isEqualTo(UInt64.valueOf(3));
  }

  @Test
  void prunedKeyStartsPastTheProofOfPossessionAtTheFirstLeafOfItsRange() {
    final UInt64 first = UInt64.valueOf((1 << 15) - (1 << 9));
    final UInt64 last = UInt64.valueOf((1 << 15) + (1 << 9) - 1);
    final LocalXmssLeafCounters counters = counters();

    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(first.plus(1));
    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(first.plus(2));
  }

  @Test
  void refusesOnceTheKeysRangeIsUsedUpAndRecordsNothing() throws IOException {
    final UInt64 first = UInt64.valueOf(10);
    final UInt64 last = UInt64.valueOf(11);
    final LocalXmssLeafCounters counters = counters();
    assertThat(safeJoin(counters.takeNextLeaf(key, first, last))).isEqualTo(last);

    assertThatSafeFuture(counters.takeNextLeaf(key, first, last))
        .isCompletedExceptionallyWith(XmssLeavesUsedUpException.class);
    assertThat(Files.readString(counterFile(key), UTF_8)).isEqualTo("next_leaf_index: 12\n");
  }

  @Test
  void refusesAfterTheLastLeafOfAFullKey() throws IOException {
    Files.writeString(
        counterFile(key), "next_leaf_index: " + XmssLeafCounter.XMSS_KEY_LEAVES + "\n", UTF_8);

    assertThatSafeFuture(counters().takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(XmssLeavesUsedUpException.class);
  }

  @Test
  void handsOutNoLeafWhenTheCounterCannotBeWritten() throws IOException {
    final SyncDataAccessor failingAccessor = mock(SyncDataAccessor.class);
    when(failingAccessor.read(any())).thenReturn(Optional.empty());
    doThrow(new IOException("disk full")).when(failingAccessor).syncedWrite(any(), any());
    final LocalXmssLeafCounters counters = new LocalXmssLeafCounters(failingAccessor, dir);

    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IOException.class);
  }

  @Test
  void handsOutNoLeafWhenTheCounterCannotBeRead() throws IOException {
    final SyncDataAccessor accessor = mock(SyncDataAccessor.class);
    when(accessor.read(any())).thenReturn(Optional.of(Bytes.wrap("lost\n".getBytes(UTF_8))));
    final LocalXmssLeafCounters counters = new LocalXmssLeafCounters(accessor, dir);

    assertThatSafeFuture(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST))
        .isCompletedExceptionallyWith(IllegalArgumentException.class);
    verify(accessor, never()).syncedWrite(any(), any());
  }

  @Test
  void handsOutEachLeafOnceUnderConcurrentRequests() throws Exception {
    final LocalXmssLeafCounters counters = counters();
    final ExecutorService executor = Executors.newFixedThreadPool(8);
    try {
      final List<Future<UInt64>> leaves = new ArrayList<>();
      IntStream.range(0, 200).forEach(i -> leaves.add(executor.submit(() -> take(counters, key))));
      final Set<UInt64> distinct = new HashSet<>();
      for (final Future<UInt64> leaf : leaves) {
        distinct.add(leaf.get());
      }
      assertThat(distinct).hasSize(200);
      assertThat(take(counters(), key)).isEqualTo(UInt64.valueOf(201));
    } finally {
      executor.shutdownNow();
    }
  }

  private LocalXmssLeafCounters counters() {
    return new LocalXmssLeafCounters(SyncDataAccessor.create(dir), dir);
  }

  private static UInt64 take(final LocalXmssLeafCounters counters, final XmssPublicKey key) {
    return safeJoin(counters.takeNextLeaf(key, FULL_KEY_FIRST, FULL_KEY_LAST));
  }

  private Path counterFile(final XmssPublicKey key) {
    return dir.resolve(key.toBytes().toUnprefixedHexString() + LocalXmssLeafCounters.FILE_SUFFIX);
  }

  private static XmssPublicKey publicKey(final int seed) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) seed, 40));
  }
}
