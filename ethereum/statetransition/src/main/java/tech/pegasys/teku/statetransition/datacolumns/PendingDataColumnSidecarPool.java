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

import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.statetransition.util.PendingPool;

/** Holds gossiped data column sidecars whose block isn't imported yet. */
public class PendingDataColumnSidecarPool implements SlotEventsChannel {

  public enum Outcome {
    BLOCK_VALIDATED,
    BLOCK_IMPORTED,
    EXPIRED,
    EVICTED
  }

  private final PendingPool<PendingSidecar> unverified;
  private final PendingPool<PendingSidecar> verified;
  private final LabelledMetric<Counter> resultCounter;
  // Dropped while a pool was locked, to be completed once it's unlocked
  private final Queue<PendingSidecar> dropped = new ConcurrentLinkedQueue<>();

  public PendingDataColumnSidecarPool(
      final PendingPool<PendingSidecar> unverified,
      final PendingPool<PendingSidecar> verified,
      final LabelledMetric<Counter> resultCounter) {
    this.unverified = unverified;
    this.verified = verified;
    this.resultCounter = resultCounter;
    unverified.subscribeItemDropped(dropped::add);
    verified.subscribeItemDropped(dropped::add);
  }

  public static LabelledMetric<Counter> createResultCounter(final MetricsSystem metricsSystem) {
    return metricsSystem.createLabelledCounter(
        TekuMetricCategory.BEACON,
        "pending_data_column_sidecars_total",
        "Total number of data column sidecars added to or removed from the pending pool, labelled by"
            + " result. A sidecar is added again as verified once it matches its block",
        "result");
  }

  public SafeFuture<Outcome> addUnverified(final DataColumnSidecar sidecar) {
    resultCounter.labels("added_unverified").inc();
    return add(unverified, sidecar);
  }

  public SafeFuture<Outcome> addVerified(final DataColumnSidecar sidecar) {
    resultCounter.labels("added_verified").inc();
    return add(verified, sidecar);
  }

  public void releaseForValidatedBlock(final Bytes32 blockRoot) {
    complete(unverified.removeItemsDependingOn(blockRoot), Outcome.BLOCK_VALIDATED);
  }

  public void releaseForImportedBlock(final Bytes32 blockRoot) {
    complete(verified.removeItemsDependingOn(blockRoot), Outcome.BLOCK_IMPORTED);
    complete(unverified.removeItemsDependingOn(blockRoot), Outcome.BLOCK_IMPORTED);
  }

  /** Sidecars are kept until the end of the slot after their own, as blocks can be late. */
  @Override
  public void onSlot(final UInt64 slot) {
    expire(verified, slot);
    expire(unverified, slot);
  }

  private void expire(final PendingPool<PendingSidecar> pool, final UInt64 slot) {
    final UInt64 oldestSlot = slot.minusMinZero(1);
    // Before the pool's own pruning, which only runs once per epoch and would count as eviction
    complete(
        pool.removeItemsMatching(pending -> pending.sidecar().getSlot().isLessThan(oldestSlot)),
        Outcome.EXPIRED);
    pool.onSlot(slot);
    completeDropped();
  }

  private SafeFuture<Outcome> add(
      final PendingPool<PendingSidecar> pool, final DataColumnSidecar sidecar) {
    final PendingSidecar pendingSidecar = new PendingSidecar(sidecar, new SafeFuture<>());
    pool.add(pendingSidecar);
    completeDropped();
    return pendingSidecar.outcome();
  }

  private void completeDropped() {
    PendingSidecar pendingSidecar;
    while ((pendingSidecar = dropped.poll()) != null) {
      complete(List.of(pendingSidecar), Outcome.EVICTED);
    }
  }

  private void complete(final List<PendingSidecar> removed, final Outcome outcome) {
    resultCounter.labels(outcome.name().toLowerCase(Locale.ROOT)).inc(removed.size());
    removed.forEach(pendingSidecar -> pendingSidecar.outcome().complete(outcome));
  }

  public record PendingSidecar(DataColumnSidecar sidecar, SafeFuture<Outcome> outcome) {}
}
