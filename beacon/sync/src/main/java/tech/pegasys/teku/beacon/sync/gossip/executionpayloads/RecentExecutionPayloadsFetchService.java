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

package tech.pegasys.teku.beacon.sync.gossip.executionpayloads;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.beacon.sync.fetch.FetchExecutionPayloadTask;
import tech.pegasys.teku.beacon.sync.fetch.FetchTaskFactory;
import tech.pegasys.teku.beacon.sync.forward.ForwardSync;
import tech.pegasys.teku.beacon.sync.gossip.AbstractFetchService;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedSet;
import tech.pegasys.teku.infrastructure.subscribers.Subscribers;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadManager;
import tech.pegasys.teku.statetransition.payloadattestation.PayloadAttestationPool;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;

public class RecentExecutionPayloadsFetchService
    extends AbstractFetchService<Bytes32, FetchExecutionPayloadTask, SignedExecutionPayloadEnvelope>
    implements RecentExecutionPayloadsFetcher {

  private static final Logger LOG = LogManager.getLogger();

  private static final int MAX_DEFERRED_REPLAY_REQUESTS = 1024;

  // The next proposer builds on the payload of the current slot when the slot ends, so a failed
  // fetch for it is retried with another peer within the slot rather than after the backoff
  private static final Duration CURRENT_SLOT_RETRY_DELAY = Duration.ofSeconds(1);

  private final Subscribers<ExecutionPayloadSubscriber> executionPayloadSubscribers =
      Subscribers.create(true);

  private final ForwardSync forwardSync;
  private final FetchTaskFactory fetchTaskFactory;
  private final ExecutionPayloadManager executionPayloadManager;
  private final PayloadAttestationPool payloadAttestationPool;
  private final PendingPool<PayloadAttestationMessage> pendingPayloadAttestationsPool;
  private final Set<Bytes32> executionPayloadsRequestedDuringSync =
      LimitedSet.createSynchronizedIterable(MAX_DEFERRED_REPLAY_REQUESTS);
  // Requests skipped because the payload was imported or being imported, replayed if an import of
  // that payload fails. The ones for an imported payload are never replayed and age out.
  private final Set<Bytes32> skippedExecutionPayloadRequests =
      LimitedSet.createSynchronizedLRU(MAX_DEFERRED_REPLAY_REQUESTS);
  // Tasks started only because the head had no payload at payload due. Nothing showed the payload
  // was revealed, and a builder can withhold it, so these are dropped once their slot is over.
  private final Set<FetchExecutionPayloadTask> payloadDueOnlyTasks = ConcurrentHashMap.newKeySet();
  // Retries made within the slot of the block, which don't count towards the backoff after it
  private final Map<FetchExecutionPayloadTask, Integer> currentSlotRetries =
      new ConcurrentHashMap<>();
  private final RecentChainData recentChainData;

  RecentExecutionPayloadsFetchService(
      final AsyncRunner asyncRunner,
      final int maxConcurrentRequests,
      final ForwardSync forwardSync,
      final FetchTaskFactory fetchTaskFactory,
      final ExecutionPayloadManager executionPayloadManager,
      final PayloadAttestationPool payloadAttestationPool,
      final PendingPool<PayloadAttestationMessage> pendingPayloadAttestationsPool,
      final RecentChainData recentChainData) {
    super(asyncRunner, maxConcurrentRequests);
    this.forwardSync = forwardSync;
    this.fetchTaskFactory = fetchTaskFactory;
    this.executionPayloadManager = executionPayloadManager;
    this.payloadAttestationPool = payloadAttestationPool;
    this.pendingPayloadAttestationsPool = pendingPayloadAttestationsPool;
    this.recentChainData = recentChainData;
  }

  public static RecentExecutionPayloadsFetchService create(
      final AsyncRunner asyncRunner,
      final ForwardSync forwardSync,
      final FetchTaskFactory fetchTaskFactory,
      final ExecutionPayloadManager executionPayloadManager,
      final PayloadAttestationPool payloadAttestationPool,
      final PendingPool<PayloadAttestationMessage> pendingPayloadAttestationsPool,
      final RecentChainData recentChainData) {
    return new RecentExecutionPayloadsFetchService(
        asyncRunner,
        DEFAULT_MAX_CONCURRENT_BLOCKS_REQUESTS,
        forwardSync,
        fetchTaskFactory,
        executionPayloadManager,
        payloadAttestationPool,
        pendingPayloadAttestationsPool,
        recentChainData);
  }

  @Override
  protected SafeFuture<?> doStart() {
    setupSubscribers();
    return SafeFuture.COMPLETE;
  }

  @Override
  protected SafeFuture<?> doStop() {
    return SafeFuture.COMPLETE;
  }

  @Override
  public FetchExecutionPayloadTask createTask(final Bytes32 key) {
    return fetchTaskFactory.createFetchExecutionPayloadTask(key);
  }

  @Override
  public void processFetchedResult(
      final FetchExecutionPayloadTask task, final SignedExecutionPayloadEnvelope executionPayload) {
    LOG.trace("Successfully fetched execution payload: {}", executionPayload);
    executionPayloadSubscribers.forEach(s -> s.onExecutionPayload(executionPayload));
    // After retrieved execution payload has been processed, stop tracking it
    removeTask(task);
  }

  @Override
  public void subscribeExecutionPayloadFetched(final ExecutionPayloadSubscriber subscriber) {
    executionPayloadSubscribers.subscribe(subscriber);
  }

  @Override
  public void requestRecentExecutionPayload(final Bytes32 beaconBlockRoot) {
    if (forwardSync.isSyncActive()) {
      // Forward sync is in progress, remember the request so we can replay it once sync stops
      executionPayloadsRequestedDuringSync.add(beaconBlockRoot);
      return;
    }
    // Recorded before the check, so an import failing right after it was seen in flight still
    // finds the request to replay
    skippedExecutionPayloadRequests.add(beaconBlockRoot);
    if (executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot)) {
      // We've already got this execution payload, or we are importing it
      return;
    }
    skippedExecutionPayloadRequests.remove(beaconBlockRoot);
    final AtomicReference<FetchExecutionPayloadTask> newTask = new AtomicReference<>();
    allTasks.compute(
        beaconBlockRoot,
        (root, existingTask) -> {
          if (existingTask != null && !payloadDueOnlyTasks.contains(existingTask)) {
            // We're already tracking this task
            return existingTask;
          }
          if (existingTask != null) {
            // Started at payload due, and now known to be needed. Start again so peers asked
            // before are asked again, without waiting for a request which may never be answered,
            // and without the retries made so far.
            existingTask.cancel();
          }
          final FetchExecutionPayloadTask task = createTask(root);
          newTask.set(task);
          return task;
        });
    if (newTask.get() != null) {
      LOG.trace("Queue execution payload to be fetched: {}", beaconBlockRoot);
      queueTask(newTask.get());
    }
  }

  @Override
  public void onPayloadDue(final UInt64 slot) {
    if (forwardSync.isSyncActive()) {
      return;
    }
    recentChainData
        .getChainHead()
        .filter(head -> head.getSlot().equals(slot))
        .map(ChainHead::getRoot)
        .filter(root -> !executionPayloadManager.isExecutionPayloadImportedOrImporting(root))
        .ifPresent(
            root -> {
              final AtomicReference<FetchExecutionPayloadTask> newTask = new AtomicReference<>();
              allTasks.computeIfAbsent(
                  root,
                  __ -> {
                    final FetchExecutionPayloadTask task = createTask(root);
                    payloadDueOnlyTasks.add(task);
                    newTask.set(task);
                    return task;
                  });
              if (newTask.get() != null) {
                LOG.debug(
                    "Execution payload for head block {} missing at payload due, fetching it",
                    root);
                queueTask(newTask.get());
              }
            });
  }

  @Override
  public void cancelRecentExecutionPayloadRequest(final Bytes32 beaconBlockRoot) {
    executionPayloadsRequestedDuringSync.remove(beaconBlockRoot);
    skippedExecutionPayloadRequests.remove(beaconBlockRoot);
    cancelRequest(beaconBlockRoot);
  }

  @Override
  public void onExecutionPayloadValidated(final SignedExecutionPayloadEnvelope executionPayload) {}

  @Override
  public void onExecutionPayloadAvailable(final SignedExecutionPayloadEnvelope executionPayload) {}

  @Override
  public void onExecutionPayloadImported(
      final SignedExecutionPayloadEnvelope executionPayload, final boolean executionOptimistic) {
    cancelRecentExecutionPayloadRequest(executionPayload.getBeaconBlockRoot());
  }

  @Override
  protected void requeueTask(final FetchExecutionPayloadTask task) {
    final Bytes32 beaconBlockRoot = task.getKey();
    if (!task.equals(allTasks.get(beaconBlockRoot))) {
      // replaced by a new task, or no longer requested
      removeTask(task);
      return;
    }
    if (isPayloadDueOnlyTaskForEndedSlot(task)) {
      giveUp(task);
      return;
    }
    if (executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot)) {
      // arrived another way while waiting to retry, fetched again if its import fails
      final boolean payloadDueOnly = payloadDueOnlyTasks.contains(task);
      removeTask(task);
      if (!payloadDueOnly) {
        requestRecentExecutionPayload(beaconBlockRoot);
      }
      return;
    }
    super.requeueTask(task);
  }

  @Override
  protected void queueTaskWithRetryDelay(final FetchExecutionPayloadTask task) {
    if (isBlockFromCurrentSlot(task.getKey())) {
      currentSlotRetries.merge(task, 1, Integer::sum);
      queueTaskWithDelay(task, CURRENT_SLOT_RETRY_DELAY);
      return;
    }
    if (isPayloadDueOnlyTaskForEndedSlot(task)) {
      giveUp(task);
      return;
    }
    queueTaskWithRetryDelay(
        task, Math.max(0, task.getNumberOfRetries() - currentSlotRetries.getOrDefault(task, 0)));
  }

  private boolean isPayloadDueOnlyTaskForEndedSlot(final FetchExecutionPayloadTask task) {
    return payloadDueOnlyTasks.contains(task) && !isBlockFromCurrentSlot(task.getKey());
  }

  private void giveUp(final FetchExecutionPayloadTask task) {
    LOG.debug(
        "Execution payload for block {} not fetched before the end of its slot, giving up",
        task.getKey());
    removeTask(task);
  }

  @Override
  protected void removeTask(final FetchExecutionPayloadTask task) {
    super.removeTask(task);
    payloadDueOnlyTasks.remove(task);
    currentSlotRetries.remove(task);
  }

  private boolean isBlockFromCurrentSlot(final Bytes32 beaconBlockRoot) {
    final Optional<UInt64> blockSlot = recentChainData.getSlotForBlockRoot(beaconBlockRoot);
    return blockSlot.isPresent() && blockSlot.equals(recentChainData.getCurrentSlot());
  }

  private void setupSubscribers() {
    payloadAttestationPool.subscribeOperationAdded(this::onPayloadAttestationAdded);
    pendingPayloadAttestationsPool.subscribeRequiredBlockRootDropped(
        this::cancelRecentExecutionPayloadRequest);
    forwardSync.subscribeToSyncChanges(this::onSyncStatusChanged);
    executionPayloadManager.subscribeFailedPayloadImport(this::onExecutionPayloadImportFailed);
  }

  private void onExecutionPayloadImportFailed(final Bytes32 beaconBlockRoot) {
    if (skippedExecutionPayloadRequests.remove(beaconBlockRoot)) {
      LOG.debug(
          "Import of execution payload {} failed while it was requested, fetching it again",
          beaconBlockRoot);
      requestRecentExecutionPayload(beaconBlockRoot);
    }
  }

  private void onSyncStatusChanged(final boolean syncActive) {
    if (syncActive) {
      return;
    }
    final Set<Bytes32> executionPayloadRequestsToReplay =
        Set.copyOf(executionPayloadsRequestedDuringSync);
    executionPayloadsRequestedDuringSync.clear();
    executionPayloadRequestsToReplay.forEach(this::requestRecentExecutionPayload);
  }

  private void onPayloadAttestationAdded(
      final PayloadAttestationMessage payloadAttestationMessage,
      final InternalValidationResult validationStatus,
      final boolean fromNetwork) {
    if (!payloadAttestationMessage.getData().isPayloadPresent()) {
      return;
    }
    requestRecentExecutionPayload(payloadAttestationMessage.getData().getBeaconBlockRoot());
  }
}
