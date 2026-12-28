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
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.BLOCK_IMPORTED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.BLOCK_VALIDATED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.EVICTED;
import static tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome.EXPIRED;

import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.SettableLabelledGauge;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.PendingDataColumnSidecarPool.Outcome;

class PendingDataColumnSidecarPoolTest {

  private static final UInt64 SLOT = UInt64.valueOf(10);
  private static final int CAPACITY = 3;

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
  private final long sidecarBytes = sszSize(sidecar(blockRoot, 1));

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final SettableLabelledGauge sizeGauge = mock(SettableLabelledGauge.class);
  private final SettableLabelledGauge bytesGauge = mock(SettableLabelledGauge.class);
  private final PendingDataColumnSidecarPool pendingSidecars =
      new PendingDataColumnSidecarPool(
          sizeGauge,
          bytesGauge,
          PendingDataColumnSidecarPool.createResultCounter(metricsSystem),
          CAPACITY * sidecarBytes);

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
  void shouldKeepAllUnverifiedSidecarsForSameColumn() {
    final DataColumnSidecar sidecar = sidecar(blockRoot, 1);
    final List<SafeFuture<Outcome>> futures =
        List.of(
            pendingSidecars.addUnverified(sidecar),
            pendingSidecars.addUnverified(sidecar),
            pendingSidecars.addUnverified(sidecar(blockRoot, 1)));

    pendingSidecars.releaseForValidatedBlock(blockRoot);

    assertThat(futures).allSatisfy(f -> assertThat(f).isCompletedWithValue(BLOCK_VALIDATED));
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
  void shouldEvictOldestWhenFull() {
    final List<SafeFuture<Outcome>> futures = addWithRandomRoots(CAPACITY + 1);

    assertThat(futures.getFirst()).isCompletedWithValue(EVICTED);
    assertThat(futures.subList(1, futures.size())).allSatisfy(f -> assertThat(f).isNotDone());
  }

  @Test
  void shouldNotEvictVerifiedSidecarsDuringFloodOfUnverifiedSidecars() {
    final SafeFuture<Outcome> verified = pendingSidecars.addVerified(sidecar(blockRoot, 1));

    final List<SafeFuture<Outcome>> flood = addWithRandomRoots(CAPACITY * 10);

    assertThat(flood.getFirst()).isCompletedWithValue(EVICTED);
    assertThat(verified).isNotDone();
  }

  @Test
  void shouldEvictUnverifiedSidecarForNewVerifiedSidecar() {
    final List<SafeFuture<Outcome>> unverified = addWithRandomRoots(CAPACITY);

    assertThat(pendingSidecars.addVerified(sidecar(blockRoot, 1))).isNotDone();
    assertThat(unverified.getFirst()).isCompletedWithValue(EVICTED);
  }

  @Test
  void shouldEvictOldestVerifiedSidecarWhenFullOfVerifiedSidecars() {
    final List<SafeFuture<Outcome>> verified =
        IntStream.range(0, CAPACITY)
            .mapToObj(index -> pendingSidecars.addVerified(sidecar(blockRoot, 1, index)))
            .toList();

    assertThat(addWithRandomRoot()).isCompletedWithValue(EVICTED);
    assertThat(verified).allSatisfy(f -> assertThat(f).isNotDone());

    assertThat(pendingSidecars.addVerified(sidecar(blockRoot, 1, CAPACITY))).isNotDone();
    assertThat(verified.getFirst()).isCompletedWithValue(EVICTED);
  }

  @Test
  void shouldLimitBytes() {
    final SafeFuture<Outcome> first = addWithRandomRoot();
    final SafeFuture<Outcome> second = addWithRandomRoot();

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

    assertThat(addWithRandomRoots(CAPACITY)).allSatisfy(f -> assertThat(f).isNotDone());
  }

  @Test
  void shouldReportSizeAndResults() {
    addWithRandomRoots(CAPACITY);
    assertGauges(CAPACITY);

    assertThat(pendingSidecars.addVerified(sidecar(blockRoot, 1))).isNotDone();
    assertGauges(CAPACITY);
    pendingSidecars.releaseForImportedBlock(blockRoot);
    assertGauges(CAPACITY - 1);
    assertThat(pendingSidecars.addUnverified(sidecar(blockRoot, 1))).isNotDone();
    pendingSidecars.releaseForValidatedBlock(blockRoot);
    assertGauges(CAPACITY - 1);
    pendingSidecars.onSlot(SLOT.plus(2));
    assertGauges(0);

    assertResultCount("added_unverified", CAPACITY + 1);
    assertResultCount("added_verified", 1);
    assertResultCount("evicted", 1);
    assertResultCount("block_imported", 1);
    assertResultCount("block_validated", 1);
    assertResultCount("expired", CAPACITY - 1);
  }

  private void assertGauges(final int sidecars) {
    verify(sizeGauge, atLeastOnce()).set(sidecars, "data_column_sidecars");
    verify(bytesGauge, atLeastOnce()).set(sidecars * sidecarBytes, "data_column_sidecars");
    clearInvocations(sizeGauge, bytesGauge);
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

  private DataColumnSidecar sidecar(final Bytes32 blockRoot, final int blobs, final int index) {
    return dataStructureUtil.new RandomDataColumnSidecarBuilder()
        .slot(SLOT)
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
