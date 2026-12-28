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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.ethereum.events.SlotEventsChannel;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.SettableLabelledGauge;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;

/** Holds gossiped data column sidecars whose block isn't imported yet. */
public class PendingDataColumnSidecarPool implements SlotEventsChannel {

  public enum Outcome {
    BLOCK_VALIDATED,
    BLOCK_IMPORTED,
    EXPIRED,
    EVICTED
  }

  private static final String METRICS_TYPE = "data_column_sidecars";

  private final SettableLabelledGauge sizeGauge;
  private final SettableLabelledGauge bytesGauge;
  private final LabelledMetric<Counter> resultCounter;
  private final long maxTotalBytes;
  private long totalBytes = 0;

  // Both in arrival order
  private final LinkedHashSet<PendingSidecar> unverified = new LinkedHashSet<>();
  private final LinkedHashSet<PendingSidecar> verified = new LinkedHashSet<>();

  public PendingDataColumnSidecarPool(
      final SettableLabelledGauge sizeGauge,
      final SettableLabelledGauge bytesGauge,
      final LabelledMetric<Counter> resultCounter,
      final long maxTotalBytes) {
    this.sizeGauge = sizeGauge;
    this.bytesGauge = bytesGauge;
    this.resultCounter = resultCounter;
    this.maxTotalBytes = maxTotalBytes;
    updateGauges();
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
    final List<PendingSidecar> removed;
    synchronized (this) {
      removed = removeIf(unverified, hasBlockRoot(blockRoot));
      updateGauges();
    }
    complete(removed, Outcome.BLOCK_VALIDATED);
  }

  public void releaseForImportedBlock(final Bytes32 blockRoot) {
    complete(removeFromBoth(hasBlockRoot(blockRoot)), Outcome.BLOCK_IMPORTED);
  }

  /** Sidecars are kept until the end of the slot after their own, as blocks can be late. */
  @Override
  public void onSlot(final UInt64 slot) {
    final UInt64 oldestSlot = slot.minusMinZero(1);
    complete(removeFromBoth(sidecar -> sidecar.getSlot().isLessThan(oldestSlot)), Outcome.EXPIRED);
  }

  private SafeFuture<Outcome> add(
      final Collection<PendingSidecar> pendingSidecars, final DataColumnSidecar sidecar) {
    final PendingSidecar pendingSidecar = new PendingSidecar(sidecar);
    final List<PendingSidecar> evicted;
    synchronized (this) {
      pendingSidecars.add(pendingSidecar);
      totalBytes += pendingSidecar.bytes;
      evicted = evict();
      updateGauges();
    }
    complete(evicted, Outcome.EVICTED);
    return pendingSidecar.outcome;
  }

  private List<PendingSidecar> evict() {
    final List<PendingSidecar> evicted = new ArrayList<>();
    while (totalBytes > maxTotalBytes) {
      final PendingSidecar oldest = (unverified.isEmpty() ? verified : unverified).removeFirst();
      totalBytes -= oldest.bytes;
      evicted.add(oldest);
    }
    return evicted;
  }

  private synchronized List<PendingSidecar> removeFromBoth(
      final Predicate<DataColumnSidecar> filter) {
    final List<PendingSidecar> removed = removeIf(verified, filter);
    removed.addAll(removeIf(unverified, filter));
    updateGauges();
    return removed;
  }

  private List<PendingSidecar> removeIf(
      final Collection<PendingSidecar> pendingSidecars, final Predicate<DataColumnSidecar> filter) {
    final List<PendingSidecar> removed = new ArrayList<>();
    pendingSidecars.removeIf(
        pendingSidecar -> {
          if (!filter.test(pendingSidecar.sidecar)) {
            return false;
          }
          totalBytes -= pendingSidecar.bytes;
          return removed.add(pendingSidecar);
        });
    return removed;
  }

  private static Predicate<DataColumnSidecar> hasBlockRoot(final Bytes32 blockRoot) {
    return sidecar -> sidecar.getBeaconBlockRoot().equals(blockRoot);
  }

  private void updateGauges() {
    sizeGauge.set(unverified.size() + verified.size(), METRICS_TYPE);
    bytesGauge.set(totalBytes, METRICS_TYPE);
  }

  private void complete(final List<PendingSidecar> removed, final Outcome outcome) {
    resultCounter.labels(outcome.name().toLowerCase(Locale.ROOT)).inc(removed.size());
    removed.forEach(pendingSidecar -> pendingSidecar.outcome.complete(outcome));
  }

  private static class PendingSidecar {
    private final DataColumnSidecar sidecar;
    private final long bytes;
    private final SafeFuture<Outcome> outcome = new SafeFuture<>();

    private PendingSidecar(final DataColumnSidecar sidecar) {
      this.sidecar = sidecar;
      this.bytes = sidecar.getSchema().getSszSize(sidecar.getBackingNode());
    }
  }
}
