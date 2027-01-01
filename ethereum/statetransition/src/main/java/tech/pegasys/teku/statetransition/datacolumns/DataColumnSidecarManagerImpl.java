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

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import io.libp2p.core.PeerId;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.MetricsHistogram;
import tech.pegasys.teku.infrastructure.metrics.MetricsHistogram.Timer;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.statetransition.datacolumns.log.gossip.DasGossipLogger;
import tech.pegasys.teku.statetransition.validation.DataColumnSidecarGossipValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

public class DataColumnSidecarManagerImpl
    implements DataColumnSidecarManager, ReceivedBlockEventsChannel {
  private static final Logger LOG = LogManager.getLogger();
  // A peer sends one sidecar per block for each column, and two blocks can be pending at once
  private static final int MAX_WAITING_SIDECARS_PER_PEER_AND_COLUMN = 2;

  private final Spec spec;
  private final DataColumnSidecarGossipValidator validator;
  private final GossipValidationHelper gossipValidationHelper;
  private final Supplier<BlobKzgCommitmentsProvider> blobKzgCommitmentsProviderSupplier;
  private final PendingDataColumnSidecarPool pendingSidecars;
  private final AsyncRunner asyncRunner;
  private final Subscribers<ValidDataColumnSidecarsListener> validDataColumnSidecarsSubscribers =
      Subscribers.create(true);
  private final DasGossipLogger dasGossipLogger;
  private final MetricsHistogram histogram;
  private final Counter peerLimitIgnoredCounter;
  private final Multiset<PeerAndColumn> waitingSidecars = HashMultiset.create();

  public DataColumnSidecarManagerImpl(
      final Spec spec,
      final DataColumnSidecarGossipValidator validator,
      final GossipValidationHelper gossipValidationHelper,
      final Supplier<BlobKzgCommitmentsProvider> blobKzgCommitmentsProviderSupplier,
      final PendingDataColumnSidecarPool pendingSidecars,
      final AsyncRunner asyncRunner,
      final DasGossipLogger dasGossipLogger,
      final MetricsSystem metricsSystem,
      final TimeProvider timeProvider) {
    this.spec = spec;
    this.validator = validator;
    this.gossipValidationHelper = gossipValidationHelper;
    this.blobKzgCommitmentsProviderSupplier = blobKzgCommitmentsProviderSupplier;
    this.pendingSidecars = pendingSidecars;
    this.asyncRunner = asyncRunner;
    this.dasGossipLogger = dasGossipLogger;
    this.histogram =
        new MetricsHistogram(
            metricsSystem,
            timeProvider,
            TekuMetricCategory.BEACON,
            "data_column_sidecar_gossip_verification_seconds",
            "Full runtime of data column sidecars gossip verification");
    this.peerLimitIgnoredCounter =
        metricsSystem.createCounter(
            TekuMetricCategory.BEACON,
            "data_column_sidecars_peer_limit_ignored_total",
            "Total number of data column sidecars ignored instead of waiting for their block,"
                + " because the peer already had too many waiting");
  }

  @Override
  public SafeFuture<InternalValidationResult> onDataColumnSidecarGossip(
      final DataColumnSidecar dataColumnSidecar,
      final Optional<UInt64> arrivalTimestamp,
      final Optional<PeerId> sender) {
    LOG.trace("Received data column sidecar from GOSSIP: {}", dataColumnSidecar);
    return validate(validator::validate, dataColumnSidecar)
        .thenCompose(
            result ->
                result.isSaveForFuture() && canWaitForBlock(dataColumnSidecar)
                    ? waitForBlockWithinPeerLimit(dataColumnSidecar, sender)
                    : SafeFuture.completedFuture(result))
        .thenPeek(
            res -> {
              dasGossipLogger.onReceive(dataColumnSidecar, res);
              if (res.isAccept()) {
                validDataColumnSidecarsSubscribers.forEach(
                    listener -> listener.onNewValidSidecar(dataColumnSidecar, RemoteOrigin.GOSSIP));
              }
            });
  }

  private SafeFuture<InternalValidationResult> validate(
      final Function<DataColumnSidecar, SafeFuture<InternalValidationResult>> validation,
      final DataColumnSidecar dataColumnSidecar) {
    try (Timer ignored = histogram.startTimer()) {
      return validation.apply(dataColumnSidecar);
    } catch (final Throwable t) {
      LOG.error(
          "Failed to validate data column sidecar {}", dataColumnSidecar::toLogString, () -> t);
      return SafeFuture.completedFuture(InternalValidationResult.reject("error"));
    }
  }

  private boolean canWaitForBlock(final DataColumnSidecar dataColumnSidecar) {
    final UInt64 slot = dataColumnSidecar.getSlot();
    final UInt64 currentSlot = gossipValidationHelper.getMaxCurrentSlot();
    // Before Gloas, sidecars have the block's header and don't need the block
    return dataColumnSidecar.getMaybeSignedBlockHeader().isEmpty()
        && slot.isGreaterThanOrEqualTo(currentSlot.minusMinZero(1))
        && slot.isLessThanOrEqualTo(currentSlot.plus(1));
  }

  private boolean exceedsMaxBlobsPerBlock(final DataColumnSidecar dataColumnSidecar) {
    return dataColumnSidecar.getColumn().size()
        > spec.getMaxBlobsPerBlockAtSlot(dataColumnSidecar.getSlot()).orElseThrow();
  }

  private SafeFuture<InternalValidationResult> waitForBlockWithinPeerLimit(
      final DataColumnSidecar dataColumnSidecar, final Optional<PeerId> sender) {
    if (sender.isEmpty()) {
      return waitForBlock(dataColumnSidecar);
    }
    final PeerAndColumn peerAndColumn =
        new PeerAndColumn(sender.get(), dataColumnSidecar.getIndex());
    synchronized (waitingSidecars) {
      if (waitingSidecars.count(peerAndColumn) >= MAX_WAITING_SIDECARS_PER_PEER_AND_COLUMN) {
        peerLimitIgnoredCounter.inc();
        return SafeFuture.completedFuture(
            InternalValidationResult.ignore(
                "Peer has too many data column sidecars waiting for their block"));
      }
      waitingSidecars.add(peerAndColumn);
    }
    return SafeFuture.of(() -> waitForBlock(dataColumnSidecar))
        .alwaysRun(
            () -> {
              synchronized (waitingSidecars) {
                waitingSidecars.remove(peerAndColumn);
              }
            });
  }

  private SafeFuture<InternalValidationResult> waitForBlock(
      final DataColumnSidecar dataColumnSidecar) {
    if (exceedsMaxBlobsPerBlock(dataColumnSidecar)) {
      return SafeFuture.completedFuture(
          InternalValidationResult.ignore("DataColumnSidecar has more blobs than the slot allows"));
    }
    return validator
        .validateBeforeBlockImport(dataColumnSidecar)
        .thenCompose(
            result ->
                switch (result.code()) {
                  case ACCEPT ->
                      onceReleased(
                          dataColumnSidecar, pendingSidecars.addVerified(dataColumnSidecar));
                  case SAVE_FOR_FUTURE ->
                      onceReleased(
                          dataColumnSidecar, pendingSidecars.addUnverified(dataColumnSidecar));
                  case IGNORE, REJECT -> SafeFuture.completedFuture(result);
                });
  }

  private SafeFuture<InternalValidationResult> onceReleased(
      final DataColumnSidecar dataColumnSidecar,
      final SafeFuture<PendingDataColumnSidecarPool.Outcome> released) {
    final Bytes32 blockRoot = dataColumnSidecar.getBeaconBlockRoot();
    if (gossipValidationHelper.isBlockAvailable(blockRoot)) {
      pendingSidecars.releaseForImportedBlock(blockRoot);
    } else if (blobKzgCommitmentsProviderSupplier.get().getBlockSlot(blockRoot).isPresent()) {
      pendingSidecars.releaseForValidatedBlock(blockRoot);
    }

    return released.thenCompose(
        outcome ->
            switch (outcome) {
              case BLOCK_VALIDATED -> asyncRunner.runAsync(() -> waitForBlock(dataColumnSidecar));
              case BLOCK_IMPORTED, EXPIRED ->
                  asyncRunner.runAsync(() -> validate(validator::revalidate, dataColumnSidecar));
              case EVICTED ->
                  SafeFuture.completedFuture(
                      InternalValidationResult.ignore(
                          "DataColumnSidecar was dropped while waiting for its block"));
            });
  }

  @Override
  public void onBlockValidated(final SignedBeaconBlock block) {
    blobKzgCommitmentsProviderSupplier.get().onNewBlock(block);
    pendingSidecars.releaseForValidatedBlock(block.getRoot());
  }

  @Override
  public void onBlockImported(final SignedBeaconBlock block, final boolean executionOptimistic) {
    pendingSidecars.releaseForImportedBlock(block.getRoot());
  }

  @Override
  public void subscribeToValidDataColumnSidecars(
      final ValidDataColumnSidecarsListener sidecarsListener) {
    validDataColumnSidecarsSubscribers.subscribe(sidecarsListener);
  }

  private record PeerAndColumn(PeerId peer, UInt64 column) {}
}
