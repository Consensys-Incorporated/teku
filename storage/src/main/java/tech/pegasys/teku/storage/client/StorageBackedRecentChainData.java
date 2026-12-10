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

package tech.pegasys.teku.storage.client;

import static tech.pegasys.teku.infrastructure.logging.StatusLogger.STATUS_LOG;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Throwables;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.dataproviders.lookup.BlindedExecutionPayloadProvider;
import tech.pegasys.teku.dataproviders.lookup.BlockProvider;
import tech.pegasys.teku.dataproviders.lookup.ExecutionPayloadProvider;
import tech.pegasys.teku.dataproviders.lookup.RecentlyValidatedDataColumnSlotProvider;
import tech.pegasys.teku.dataproviders.lookup.SingleBlobSidecarProvider;
import tech.pegasys.teku.dataproviders.lookup.SingleBlockProvider;
import tech.pegasys.teku.dataproviders.lookup.StateAndBlockSummaryProvider;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.config.Constants;
import tech.pegasys.teku.storage.api.ChainHeadChannel;
import tech.pegasys.teku.storage.api.FinalizedCheckpointChannel;
import tech.pegasys.teku.storage.api.OnDiskStoreData;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.StoredBlockMetadata;
import tech.pegasys.teku.storage.api.VoteUpdateChannel;
import tech.pegasys.teku.storage.store.StoreBuilder;
import tech.pegasys.teku.storage.store.StoreConfig;
import tech.pegasys.teku.storage.store.UpdatableStore;

public class StorageBackedRecentChainData extends RecentChainData {
  private static final Logger LOG = LogManager.getLogger();
  private final BlockProvider blockProvider;
  private final ExecutionPayloadProvider executionPayloadProvider;
  private final BlindedExecutionPayloadProvider blindedExecutionPayloadProvider;
  private final StateAndBlockSummaryProvider stateProvider;
  private final StorageQueryChannel storageQueryChannel;
  private final StoreConfig storeConfig;

  public StorageBackedRecentChainData(
      final AsyncRunner asyncRunner,
      final MetricsSystem metricsSystem,
      final StoreConfig storeConfig,
      final SingleBlockProvider validatedBlockProvider,
      final SingleBlobSidecarProvider validatedBlobSidecarProvider,
      final RecentlyValidatedDataColumnSlotProvider validatedSlotProvider,
      final ExecutionPayloadProvider executionPayloadProvider,
      final BlindedExecutionPayloadProvider blindedExecutionPayloadProvider,
      final StorageQueryChannel storageQueryChannel,
      final StorageUpdateChannel storageUpdateChannel,
      final VoteUpdateChannel voteUpdateChannel,
      final FinalizedCheckpointChannel finalizedCheckpointChannel,
      final ChainHeadChannel chainHeadChannel,
      final ValidatorIsConnectedProvider validatorIsConnectedProvider,
      final Spec spec) {
    super(
        asyncRunner,
        metricsSystem,
        storeConfig,
        storageQueryChannel::getHotBlocksByRoot,
        executionPayloadProvider,
        blindedExecutionPayloadProvider,
        validatedBlockProvider,
        validatedBlobSidecarProvider,
        validatedSlotProvider,
        storageQueryChannel::getHotStateAndBlockSummaryByBlockRoot,
        storageQueryChannel::getEarliestAvailableBlobSidecarSlot,
        storageUpdateChannel,
        voteUpdateChannel,
        finalizedCheckpointChannel,
        chainHeadChannel,
        validatorIsConnectedProvider,
        spec);
    this.storeConfig = storeConfig;
    this.storageQueryChannel = storageQueryChannel;
    this.blockProvider = storageQueryChannel::getHotBlocksByRoot;
    this.executionPayloadProvider = executionPayloadProvider;
    this.blindedExecutionPayloadProvider = blindedExecutionPayloadProvider;
    this.stateProvider = storageQueryChannel::getHotStateAndBlockSummaryByBlockRoot;
  }

  public static SafeFuture<RecentChainData> create(
      final MetricsSystem metricsSystem,
      final StoreConfig storeConfig,
      final AsyncRunner asyncRunner,
      final SingleBlockProvider validatedBlockProvider,
      final SingleBlobSidecarProvider validatedBlobSidecarProvider,
      final RecentlyValidatedDataColumnSlotProvider validatedSlotProvider,
      final ExecutionPayloadProvider executionPayloadProvider,
      final BlindedExecutionPayloadProvider blindedExecutionPayloadProvider,
      final StorageQueryChannel storageQueryChannel,
      final StorageUpdateChannel storageUpdateChannel,
      final VoteUpdateChannel voteUpdateChannel,
      final FinalizedCheckpointChannel finalizedCheckpointChannel,
      final ChainHeadChannel chainHeadChannel,
      final ValidatorIsConnectedProvider validatorIsConnectedProvider,
      final Spec spec) {
    final StorageBackedRecentChainData client =
        new StorageBackedRecentChainData(
            asyncRunner,
            metricsSystem,
            storeConfig,
            validatedBlockProvider,
            validatedBlobSidecarProvider,
            validatedSlotProvider,
            executionPayloadProvider,
            blindedExecutionPayloadProvider,
            storageQueryChannel,
            storageUpdateChannel,
            voteUpdateChannel,
            finalizedCheckpointChannel,
            chainHeadChannel,
            validatorIsConnectedProvider,
            spec);

    return client.initializeFromStorageWithRetry(asyncRunner);
  }

  @VisibleForTesting
  public static RecentChainData createImmediately(
      final AsyncRunner asyncRunner,
      final MetricsSystem metricsSystem,
      final StoreConfig storeConfig,
      final SingleBlockProvider validatedBlockProvider,
      final SingleBlobSidecarProvider validatedBlobSidecarProvider,
      final RecentlyValidatedDataColumnSlotProvider validatedSlotProvider,
      final ExecutionPayloadProvider executionPayloadProvider,
      final BlindedExecutionPayloadProvider blindedExecutionPayloadProvider,
      final StorageQueryChannel storageQueryChannel,
      final StorageUpdateChannel storageUpdateChannel,
      final VoteUpdateChannel voteUpdateChannel,
      final FinalizedCheckpointChannel finalizedCheckpointChannel,
      final ChainHeadChannel chainHeadChannel,
      final ValidatorIsConnectedProvider validatorIsConnectedProvider,
      final Spec spec) {
    final StorageBackedRecentChainData client =
        new StorageBackedRecentChainData(
            asyncRunner,
            metricsSystem,
            storeConfig,
            validatedBlockProvider,
            validatedBlobSidecarProvider,
            validatedSlotProvider,
            executionPayloadProvider,
            blindedExecutionPayloadProvider,
            storageQueryChannel,
            storageUpdateChannel,
            voteUpdateChannel,
            finalizedCheckpointChannel,
            chainHeadChannel,
            validatorIsConnectedProvider,
            spec);

    return client.initializeFromStorage().join();
  }

  private SafeFuture<RecentChainData> initializeFromStorage() {
    STATUS_LOG.beginInitializingChainData();
    return processStoreFuture(requestInitialStore());
  }

  private SafeFuture<RecentChainData> initializeFromStorageWithRetry(
      final AsyncRunner asyncRunner) {
    STATUS_LOG.beginInitializingChainData();
    return processStoreFuture(requestInitialStoreWithRetry(asyncRunner));
  }

  private SafeFuture<RecentChainData> processStoreFuture(
      final SafeFuture<Optional<OnDiskStoreData>> storeFuture) {
    return storeFuture.thenCompose(
        maybeData -> {
          if (maybeData.isEmpty()) {
            STATUS_LOG.emptyChainData();
            return SafeFuture.completedFuture(this);
          }
          return applyBlockRootDenylist(maybeData.orElseThrow()).thenApply(this::restoreStore);
        });
  }

  /**
   * Removes denylisted blocks and everything built on them from the data the store is restored
   * from, and from hot storage, so a branch imported before it was denylisted doesn't come back.
   * Fails when a denylisted block is part of the finalized or justified chain, which can't be left
   * out.
   */
  private SafeFuture<OnDiskStoreData> applyBlockRootDenylist(final OnDiskStoreData data) {
    final Set<Bytes32> denylist = storeConfig.getBlockRootDenylist();
    if (denylist.isEmpty()) {
      return SafeFuture.completedFuture(data);
    }
    return SafeFuture.allOfFailFast(denylist.stream().map(this::checkBlockNotFinalized))
        .thenCompose(__ -> removeDeniedBranch(data, denylist));
  }

  private SafeFuture<OnDiskStoreData> removeDeniedBranch(
      final OnDiskStoreData data, final Set<Bytes32> denylist) {
    checkAnchorNotDenylisted(data.latestFinalized(), denylist);
    if (denylist.stream().noneMatch(data.blockInformation()::containsKey)) {
      return SafeFuture.completedFuture(data);
    }

    final Map<Bytes32, UInt64> deniedBranch = new HashMap<>();
    // Visit parents before their children so a single pass finds the entire branch.
    for (final StoredBlockMetadata block :
        data.blockInformation().values().stream()
            .sorted(Comparator.comparing(StoredBlockMetadata::getBlockSlot))
            .toList()) {
      if (denylist.contains(block.getBlockRoot())
          || deniedBranch.containsKey(block.getParentRoot())) {
        deniedBranch.put(block.getBlockRoot(), block.getBlockSlot());
      }
    }
    if (deniedBranch.containsKey(data.latestFinalized().getRoot())
        || deniedBranch.containsKey(data.justifiedCheckpoint().getRoot())) {
      throw new InvalidConfigurationException(
          "A denylisted block is the finalized or justified block, or one of their ancestors, so it"
              + " can't be left out. Resync from a checkpoint that does not include it.");
    }
    denylist.stream()
        .filter(deniedBranch::containsKey)
        .forEach(
            blockRoot ->
                LOG.warn(
                    "Removing denylisted block {} at slot {} and its descendants from fork choice"
                        + " and hot storage",
                    blockRoot,
                    deniedBranch.get(blockRoot)));
    final Map<Bytes32, StoredBlockMetadata> remainingBlocks =
        new HashMap<>(data.blockInformation());
    remainingBlocks.keySet().removeAll(deniedBranch.keySet());
    return storageUpdateChannel
        .onStorageUpdate(
            StorageUpdate.deleteHotBlocks(
                deniedBranch,
                spec.supportsBlobSidecars(),
                spec.supportsDataColumnSidecars(),
                spec.supportsExecutionPayloadEnvelopes()))
        .thenApply(__ -> data.withBlockInformation(remainingBlocks));
  }

  private RecentChainData restoreStore(final OnDiskStoreData data) {
    final UpdatableStore store =
        StoreBuilder.create()
            .metricsSystem(metricsSystem)
            .specProvider(spec)
            .onDiskStoreData(data)
            .asyncRunner(asyncRunner)
            .blockProvider(blockProvider)
            .executionPayloadProvider(executionPayloadProvider)
            .blindedExecutionPayloadProvider(blindedExecutionPayloadProvider)
            .stateProvider(stateProvider)
            .storeConfig(storeConfig)
            .build();
    setStore(store);
    STATUS_LOG.finishInitializingChainData();
    return this;
  }

  /**
   * A finalized block can't be left out of fork choice, so a denylisted one means the node is on
   * the wrong chain. Blocks the database no longer indexes (pruned, or before a checkpoint sync
   * anchor) can't be checked here.
   */
  private SafeFuture<Void> checkBlockNotFinalized(final Bytes32 blockRoot) {
    return storageQueryChannel
        .getFinalizedSlotByBlockRoot(blockRoot)
        .thenAccept(
            slot -> {
              if (slot.isPresent()) {
                throw new InvalidConfigurationException(
                    "Denylisted block %s at slot %s is already finalized. Resync from a checkpoint that does not include it."
                        .formatted(blockRoot, slot.orElseThrow()));
              }
            });
  }

  private SafeFuture<Optional<OnDiskStoreData>> requestInitialStore() {
    return storageQueryChannel.onStoreRequest().orTimeout(Constants.STORAGE_REQUEST_TIMEOUT);
  }

  private SafeFuture<Optional<OnDiskStoreData>> requestInitialStoreWithRetry(
      final AsyncRunner asyncRunner) {
    return requestInitialStore()
        .exceptionallyCompose(
            (err) -> {
              if (Throwables.getRootCause(err) instanceof TimeoutException) {
                LOG.trace("Storage initialization timed out, will retry.");
                return asyncRunner.runAfterDelay(
                    () -> requestInitialStoreWithRetry(asyncRunner),
                    Constants.STORAGE_REQUEST_TIMEOUT);
              } else {
                STATUS_LOG.fatalErrorInitialisingStorage(err);
                return SafeFuture.failedFuture(err);
              }
            });
  }
}
