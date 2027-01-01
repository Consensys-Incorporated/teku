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

package tech.pegasys.teku.statetransition.datacolumns;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.BLOCK_IMPORTED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.BLOCK_VALIDATED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.EVICTED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.EXPIRED;

import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome;
import tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.PendingSidecar;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.util.PoolFactory;

class PendingDataColumnSidecarPoolTest {

  private static final UInt64 SLOT = UInt64.valueOf(10);
  private static final int CAPACITY = 3;

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
  private final long sidecarBytes = sszSize(sidecar(blockRoot, 1));

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final PendingDataColumnSidecarPool pendingSidecars =
      new PoolFactory(metricsSystem)
          .createPendingDataColumnSidecarPool(spec, CAPACITY * sidecarBytes);

  @BeforeEach
  void setUp() {
    pendingSidecars.onSlot(SLOT);
  }

  @Test
  void shouldReleaseOnlySidecarsOfImportedBlock() {
    final SafeFuture<Outcome> unverified = pendingSidecars.addUnverified(sidecar(blockRoot, 1));
    final SafeFuture<Outcome> verified = pendingSidecars.addVerified(sidecar(blockRoot, 1));
    final SafeFuture<Outcome> otherBlockSidecar = addWithRandomRoot();

    pendingSidecars.releaseForImportedBlock(blockRoot);

    assertThat(unverified).isCompletedWithValue(BLOCK_IMPORTED);
    assertThat(verified).isCompletedWithValue(BLOCK_IMPORTED);
    assertThat(otherBlockSidecar).isNotDone();
  }

  @Test
  void shouldReleaseOnlyUnverifiedSidecarsOfValidatedBlock() {
    final SafeFuture<Outcome> unverified = pendingSidecars.addUnverified(sidecar(blockRoot, 1));
    final SafeFuture<Outcome> verified = pendingSidecars.addVerified(sidecar(blockRoot, 1));
    final SafeFuture<Outcome> otherBlockSidecar = addWithRandomRoot();

    pendingSidecars.releaseForValidatedBlock(blockRoot);

    assertThat(unverified).isCompletedWithValue(BLOCK_VALIDATED);
    assertThat(verified).isNotDone();
    assertThat(otherBlockSidecar).isNotDone();
  }

  @Test
  void shouldKeepDifferentUnverifiedSidecarsForSameColumn() {
    final List<SafeFuture<Outcome>> futures =
        List.of(
            pendingSidecars.addUnverified(sidecar(blockRoot, 1)),
            pendingSidecars.addUnverified(sidecar(blockRoot, 1)));

    pendingSidecars.releaseForValidatedBlock(blockRoot);

    assertThat(futures).allSatisfy(f -> assertThat(f).isCompletedWithValue(BLOCK_VALIDATED));
  }

  @Test
  void shouldDropDuplicateAndKeepOriginal() {
    final DataColumnSidecar sidecar = sidecar(blockRoot, 1);
    final SafeFuture<Outcome> original = pendingSidecars.addUnverified(sidecar);

    assertThat(pendingSidecars.addUnverified(sidecar)).isCompletedWithValue(EVICTED);
    assertThat(original).isNotDone();
  }

  @Test
  void shouldDropSidecarLargerThanLimit() {
    final SafeFuture<Outcome> existing = addWithRandomRoot();

    assertThat(pendingSidecars.addUnverified(sidecar(blockRoot, CAPACITY * 2)))
        .isCompletedWithValue(EVICTED);
    assertThat(existing).isNotDone();
  }

  @Test
  void shouldAcceptSidecarForNextSlotBeforePoolSlotChanges() {
    // Gossip's current slot can already be SLOT + 1, because of the allowed clock disparity
    assertThat(addAtSlot(SLOT.plus(2))).isNotDone();
  }

  @Test
  void shouldExpireRatherThanEvictWhenPoolIsPruned() {
    final UInt64 pruneSlot = UInt64.valueOf(spec.getGenesisSpec().getSlotsPerEpoch() * 2L + 1);
    pendingSidecars.onSlot(pruneSlot.minus(1));
    final SafeFuture<Outcome> sidecar = addAtSlot(pruneSlot.minus(2));

    pendingSidecars.onSlot(pruneSlot);

    assertThat(sidecar).isCompletedWithValue(EXPIRED);
  }

  @Test
  void shouldExpireAfterEndOfNextSlot() {
    final SafeFuture<Outcome> unverified = pendingSidecars.addUnverified(sidecar(blockRoot, 1));
    final SafeFuture<Outcome> verified = pendingSidecars.addVerified(sidecar(blockRoot, 1));

    pendingSidecars.onSlot(SLOT.plus(1));
    assertThat(unverified).isNotDone();
    assertThat(verified).isNotDone();

    pendingSidecars.onSlot(SLOT.plus(2));
    assertThat(unverified).isCompletedWithValue(EXPIRED);
    assertThat(verified).isCompletedWithValue(EXPIRED);
  }

  @Test
  void shouldEvictLowestSlotWhenFull() {
    final SafeFuture<Outcome> nextSlot = addAtSlot(SLOT.plus(1));
    final SafeFuture<Outcome> previousSlot = addAtSlot(SLOT.minus(1));
    final SafeFuture<Outcome> currentSlot = addAtSlot(SLOT);

    final SafeFuture<Outcome> added = addAtSlot(SLOT);

    assertThat(previousSlot).isCompletedWithValue(EVICTED);
    assertThat(List.of(nextSlot, currentSlot, added)).allSatisfy(f -> assertThat(f).isNotDone());
  }

  @Test
  void shouldCompleteEvictedSidecarsWithoutHoldingPoolLock() {
    final PendingPool<PendingSidecar> unverified =
        new PoolFactory(new StubMetricsSystem())
            .createPendingPoolForDataColumnSidecars(spec, "unverified", sidecarBytes);
    final PendingDataColumnSidecarPool pool =
        new PendingDataColumnSidecarPool(
            unverified,
            new PoolFactory(new StubMetricsSystem())
                .createPendingPoolForDataColumnSidecars(spec, "verified", sidecarBytes),
            PendingDataColumnSidecarPool.createResultCounter(new StubMetricsSystem()));
    pool.onSlot(SLOT);
    final SafeFuture<Boolean> lockedOnCompletion =
        pool.addUnverified(sidecar(blockRoot, 1, 0, SLOT.minus(1)))
            .thenApply(__ -> Thread.holdsLock(unverified));

    assertThat(pool.addUnverified(sidecar(blockRoot, 1))).isNotDone();

    assertThat(lockedOnCompletion).isCompletedWithValue(false);
  }

  @Test
  void shouldNotEvictVerifiedSidecarsDuringFloodOfUnverifiedSidecars() {
    final SafeFuture<Outcome> verified = pendingSidecars.addVerified(sidecar(blockRoot, 1));

    final List<SafeFuture<Outcome>> flood = addWithRandomRoots(CAPACITY * 10);

    assertThat(flood).filteredOn(SafeFuture::isDone).hasSize(CAPACITY * 9);
    assertThat(verified).isNotDone();
  }

  @Test
  void shouldLimitVerifiedSidecarsSeparately() {
    final List<SafeFuture<Outcome>> unverified = addWithRandomRoots(CAPACITY);
    final List<SafeFuture<Outcome>> verified =
        IntStream.rangeClosed(0, CAPACITY)
            .mapToObj(index -> pendingSidecars.addVerified(sidecar(blockRoot, 1, index)))
            .toList();

    assertThat(unverified).allSatisfy(f -> assertThat(f).isNotDone());
    assertThat(verified).filteredOn(SafeFuture::isDone).hasSize(1);
  }

  @Test
  void shouldLimitBytes() {
    final SafeFuture<Outcome> first = addAtSlot(SLOT.minus(1));
    final SafeFuture<Outcome> second = addAtSlot(SLOT);

    final SafeFuture<Outcome> large = pendingSidecars.addUnverified(sidecar(blockRoot, 2));
    assertThat(first).isCompletedWithValue(EVICTED);
    assertThat(second).isNotDone();
    assertThat(large).isNotDone();
  }

  @Test
  void shouldFreeSpaceWhenSidecarsLeave() {
    final SafeFuture<Outcome> validated = pendingSidecars.addUnverified(sidecar(blockRoot, 3));
    pendingSidecars.releaseForValidatedBlock(blockRoot);
    assertThat(validated).isCompletedWithValue(BLOCK_VALIDATED);

    final SafeFuture<Outcome> imported = pendingSidecars.addVerified(sidecar(blockRoot, 3));
    pendingSidecars.releaseForImportedBlock(blockRoot);
    assertThat(imported).isCompletedWithValue(BLOCK_IMPORTED);

    final List<SafeFuture<Outcome>> expired = addWithRandomRoots(CAPACITY);
    pendingSidecars.onSlot(SLOT.plus(2));
    assertThat(expired).allSatisfy(f -> assertThat(f).isCompletedWithValue(EXPIRED));

    final List<SafeFuture<Outcome>> added =
        IntStream.range(0, CAPACITY).mapToObj(__ -> addAtSlot(SLOT.plus(2))).toList();
    assertThat(added).allSatisfy(f -> assertThat(f).isNotDone());
  }

  @Test
  void shouldReportSizeAndResults() {
    assertGauges(0, 0);
    addWithRandomRoots(CAPACITY + 1);
    assertGauges(CAPACITY, 0);

    assertThat(pendingSidecars.addVerified(sidecar(blockRoot, 1))).isNotDone();
    assertGauges(CAPACITY, 1);
    pendingSidecars.releaseForImportedBlock(blockRoot);
    assertGauges(CAPACITY, 0);
    assertThat(pendingSidecars.addUnverified(sidecar(blockRoot, 1, 0, SLOT.plus(1)))).isNotDone();
    pendingSidecars.releaseForValidatedBlock(blockRoot);
    assertGauges(CAPACITY - 1, 0);
    pendingSidecars.onSlot(SLOT.plus(2));
    assertGauges(0, 0);

    assertResultCount("added_unverified", CAPACITY + 2);
    assertResultCount("added_verified", 1);
    assertResultCount("evicted", 2);
    assertResultCount("block_imported", 1);
    assertResultCount("block_validated", 1);
    assertResultCount("expired", CAPACITY - 1);
  }

  private void assertGauges(final int unverified, final int verified) {
    assertGauge("pending_pool_size", "unverified_data_column_sidecars", unverified);
    assertGauge("pending_pool_size", "verified_data_column_sidecars", verified);
    assertGauge("pending_pool_bytes", "unverified_data_column_sidecars", unverified * sidecarBytes);
    assertGauge("pending_pool_bytes", "verified_data_column_sidecars", verified * sidecarBytes);
  }

  private void assertGauge(final String name, final String type, final long value) {
    assertThat(metricsSystem.getLabelledGauge(TekuMetricCategory.BEACON, name).getValue(type))
        .hasValue(value);
  }

  private void assertResultCount(final String result, final long count) {
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.BEACON, "pending_data_column_sidecars_total", result))
        .isEqualTo(count);
  }

  private List<SafeFuture<Outcome>> addWithRandomRoots(final int count) {
    return IntStream.range(0, count).mapToObj(__ -> addWithRandomRoot()).toList();
  }

  private SafeFuture<Outcome> addWithRandomRoot() {
    return pendingSidecars.addUnverified(sidecar(dataStructureUtil.randomBytes32(), 1));
  }

  private DataColumnSidecar sidecar(final Bytes32 blockRoot, final int blobs) {
    return sidecar(blockRoot, blobs, 0);
  }

  private SafeFuture<Outcome> addAtSlot(final UInt64 slot) {
    return pendingSidecars.addUnverified(sidecar(dataStructureUtil.randomBytes32(), 1, 0, slot));
  }

  private DataColumnSidecar sidecar(final Bytes32 blockRoot, final int blobs, final int index) {
    return sidecar(blockRoot, blobs, index, SLOT);
  }

  private DataColumnSidecar sidecar(
      final Bytes32 blockRoot, final int blobs, final int index, final UInt64 slot) {
    return dataStructureUtil.new RandomDataColumnSidecarBuilder()
        .slot(slot)
        .beaconBlockRoot(blockRoot)
        .index(UInt64.valueOf(index))
        .kzgProofs(
            IntStream.range(0, blobs).mapToObj(__ -> dataStructureUtil.randomKZGProof()).toList())
        .build();
  }

  private static long sszSize(final DataColumnSidecar sidecar) {
    return sidecar.getSchema().getSszSize(sidecar.getBackingNode());
  }
}
