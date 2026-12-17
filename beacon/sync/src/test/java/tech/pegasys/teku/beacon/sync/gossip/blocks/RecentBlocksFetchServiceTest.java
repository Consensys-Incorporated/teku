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

package tech.pegasys.teku.beacon.sync.gossip.blocks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.invocation.InvocationOnMock;
import tech.pegasys.teku.beacon.sync.fetch.FetchBlockTask;
import tech.pegasys.teku.beacon.sync.fetch.FetchResult;
import tech.pegasys.teku.beacon.sync.fetch.FetchResult.Status;
import tech.pegasys.teku.beacon.sync.fetch.FetchTaskFactory;
import tech.pegasys.teku.beacon.sync.forward.ForwardSync;
import tech.pegasys.teku.beacon.sync.forward.ForwardSync.SyncSubscriber;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.Eth2Peer;
import tech.pegasys.teku.networking.p2p.reputation.ReputationAdjustment;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.blobs.BlockBlobSidecarsTrackersPool;
import tech.pegasys.teku.statetransition.datacolumns.DasSamplerBasic;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.storage.client.RecentChainData;

public class RecentBlocksFetchServiceTest {

  private final Spec spec = TestSpecFactory.createDefault();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @SuppressWarnings("unchecked")
  private final PendingPool<SignedBeaconBlock> pendingBlockPool = mock(PendingPool.class);

  @SuppressWarnings("unchecked")
  private final PendingPool<ValidatableAttestation> pendingAttestationsPool =
      mock(PendingPool.class);

  @SuppressWarnings("unchecked")
  private final PendingPool<PayloadAttestationMessage> pendingPayloadAttestationsPool =
      mock(PendingPool.class);

  private final BlockBlobSidecarsTrackersPool blockBlobSidecarsTrackersPool =
      mock(BlockBlobSidecarsTrackersPool.class);

  private final DasSamplerBasic dasSamplerBasic = mock(DasSamplerBasic.class);

  private final FetchTaskFactory fetchTaskFactory = mock(FetchTaskFactory.class);

  private final ForwardSync forwardSync = mock(ForwardSync.class);

  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final SigningRootUtil signingRootUtil = new SigningRootUtil(spec);
  private final BLSSignatureVerifier blsSignatureVerifier = mock(BLSSignatureVerifier.class);
  private final Eth2Peer peer = mock(Eth2Peer.class);

  private final BeaconState headState = dataStructureUtil.randomBeaconState(8);
  private final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();

  private final int maxConcurrentRequests = 2;
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();

  private final List<FetchBlockTask> tasks = new ArrayList<>();
  private final List<SafeFuture<FetchResult<SignedBeaconBlock>>> taskFutures = new ArrayList<>();
  private final List<SignedBeaconBlock> importedBlocks = new ArrayList<>();

  private RecentBlocksFetchService recentBlocksFetcher;

  @BeforeEach
  public void setup() {
    recentBlocksFetcher =
        new RecentBlocksFetchService(
            asyncRunner,
            pendingBlockPool,
            pendingAttestationsPool,
            pendingPayloadAttestationsPool,
            blockBlobSidecarsTrackersPool,
            dasSamplerBasic,
            forwardSync,
            fetchTaskFactory,
            spec,
            recentChainData,
            signingRootUtil,
            blsSignatureVerifier,
            maxConcurrentRequests);

    // blobs pool doesn't contain blocks by default
    when(blockBlobSidecarsTrackersPool.containsBlock(any())).thenReturn(false);
    lenient().when(fetchTaskFactory.createFetchBlockTask(any())).thenAnswer(this::createMockTask);
    lenient()
        .when(recentChainData.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(headState)));
    lenient().when(recentChainData.getForkInfo(any())).thenReturn(Optional.of(forkInfo));
    // fetched block signatures are valid by default
    lenient()
        .when(
            blsSignatureVerifier.verify(
                any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class)))
        .thenReturn(true);
    recentBlocksFetcher.subscribeBlockFetched(importedBlocks::add);
  }

  @Test
  public void fetchSingleBlockSuccessfully() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(1, 1, 0);
    assertThat(importedBlocks).isEmpty();

    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    future.complete(FetchResult.createSuccessful(block));

    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  public void handleDuplicateRequiredBlocks() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(1, 1, 0);
    assertThat(importedBlocks).isEmpty();

    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    future.complete(FetchResult.createSuccessful(block));

    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  public void ignoreKnownBlock() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    when(pendingBlockPool.contains(root)).thenReturn(true);
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(0, 0, 0);
    assertThat(importedBlocks).isEmpty();
  }

  @Test
  public void cancelBlockRequest() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);
    recentBlocksFetcher.cancelRecentBlockRequest(root);

    verify(tasks.get(0)).cancel();
    // Manually cancel future
    taskFutures.get(0).complete(FetchResult.createFailed(Status.CANCELLED));

    // Task should be removed
    assertTaskCounts(0, 0, 0);
    assertThat(importedBlocks).isEmpty();
  }

  @Test
  public void fetchSingleBlockWithRetry() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(1, 1, 0);
    assertThat(importedBlocks).isEmpty();

    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    future.complete(FetchResult.createFailed(Status.FETCH_FAILED));

    // Task should be queued for a retry via the scheduled executor
    verify(tasks.get(0)).getNumberOfRetries();
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
    assertTaskCounts(1, 0, 0);

    // Executor should requeue task
    when(tasks.get(0).run()).thenReturn(new SafeFuture<>());
    asyncRunner.executeQueuedActions();
    assertTaskCounts(1, 1, 0);
  }

  @Test
  public void cancelTaskWhileWaitingToRetry() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(1, 1, 0);
    assertThat(importedBlocks).isEmpty();

    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    future.complete(FetchResult.createFailed(Status.FETCH_FAILED));

    // Task should be queued for a retry via the scheduled executor
    verify(tasks.get(0)).getNumberOfRetries();
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
    assertTaskCounts(1, 0, 0);

    // Cancel task
    recentBlocksFetcher.cancelRecentBlockRequest(root);
    verify(tasks.get(0)).cancel();
    when(tasks.get(0).run())
        .thenReturn(SafeFuture.completedFuture(FetchResult.createFailed(Status.CANCELLED)));

    // Executor should requeue task, it should complete immediately and be removed
    asyncRunner.executeQueuedActions();
    assertTaskCounts(0, 0, 0);
  }

  @Test
  public void handlesPeersUnavailable() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    assertTaskCounts(1, 1, 0);
    assertThat(importedBlocks).isEmpty();

    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    future.complete(FetchResult.createFailed(Status.NO_AVAILABLE_PEERS));

    // Task should be queued for a retry via the scheduled executor
    verify(tasks.get(0), never()).getNumberOfRetries();
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
    assertTaskCounts(1, 0, 0);

    // Executor should requeue task
    when(tasks.get(0).run()).thenReturn(new SafeFuture<>());
    asyncRunner.executeQueuedActions();
    assertTaskCounts(1, 1, 0);
  }

  @Test
  public void queueFetchTaskWhenConcurrencyLimitReached() {
    final int taskCount = maxConcurrentRequests + 1;
    for (int i = 0; i < taskCount; i++) {
      final Bytes32 root = dataStructureUtil.randomBytes32();
      recentBlocksFetcher.requestRecentBlock(root);
    }

    assertTaskCounts(taskCount, taskCount - 1, 1);

    // Complete first task
    final SafeFuture<FetchResult<SignedBeaconBlock>> future = taskFutures.get(0);
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(1);
    future.complete(FetchResult.createSuccessful(block));

    // After first task completes, remaining pending count should become active
    assertTaskCounts(taskCount - 1, taskCount - 1, 0);
  }

  @Test
  void shouldNotFetchBlocksWhileForwardSyncIsInProgress() {
    when(forwardSync.isSyncActive()).thenReturn(true);

    recentBlocksFetcher.requestRecentBlock(dataStructureUtil.randomBytes32());
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldNotFetchIfBlockIsWaitingForBlobs() {
    Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    when(blockBlobSidecarsTrackersPool.containsBlock(blockRoot)).thenReturn(true);

    recentBlocksFetcher.requestRecentBlock(blockRoot);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldRequestRemainingRequiredBlocksWhenForwardSyncCompletes() {
    final Set<Bytes32> requiredRoots =
        Set.of(dataStructureUtil.randomBytes32(), dataStructureUtil.randomBytes32());
    when(pendingBlockPool.getAllRequiredBlockRoots()).thenReturn(requiredRoots);

    final ArgumentCaptor<SyncSubscriber> syncListenerCaptor =
        ArgumentCaptor.forClass(SyncSubscriber.class);
    assertThat(recentBlocksFetcher.start()).isCompleted();
    verify(forwardSync).subscribeToSyncChanges(syncListenerCaptor.capture());
    final SyncSubscriber syncSubscriber = syncListenerCaptor.getValue();

    syncSubscriber.onSyncingChange(false);
    assertTaskCounts(2, 2, 0);
    final Set<Bytes32> requestingRoots =
        tasks.stream().map(FetchBlockTask::getKey).collect(Collectors.toSet());
    assertThat(requestingRoots).containsExactlyInAnyOrderElementsOf(requiredRoots);
  }

  @Test
  void shouldNotPenalizePeerWhenFetchedBlockHasValidSignature() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    final SignedBeaconBlock block = blockWithProposer(UInt64.valueOf(3));
    taskFutures.get(0).complete(FetchResult.createSuccessful(peer, block));

    asyncRunner.executeUntilDone();

    verify(blsSignatureVerifier)
        .verify(
            headState.getValidators().get(3).getPublicKey(),
            signingRootUtil.signingRootForSignBlock(block.getMessage(), forkInfo),
            block.getSignature());
    verify(peer, never()).adjustReputation(any());
    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldPenalizePeerWhenFetchedBlockHasInvalidSignature() {
    when(blsSignatureVerifier.verify(
            any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class)))
        .thenReturn(false);

    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    final SignedBeaconBlock block = blockWithProposer(UInt64.valueOf(3));
    taskFutures.get(0).complete(FetchResult.createSuccessful(peer, block));

    asyncRunner.executeUntilDone();

    verify(peer).adjustReputation(eq(ReputationAdjustment.LARGE_PENALTY));
    // the block is still handed to subscribers, which run full validation on import
    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldNotPenalizePeerWhenHeadStateIsUnavailable() {
    when(recentChainData.getBestState()).thenReturn(Optional.empty());
    // would be penalised if the signature were checked
    when(blsSignatureVerifier.verify(
            any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class)))
        .thenReturn(false);

    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    final SignedBeaconBlock block = blockWithProposer(UInt64.valueOf(3));
    taskFutures.get(0).complete(FetchResult.createSuccessful(peer, block));

    asyncRunner.executeUntilDone();

    verify(blsSignatureVerifier, never())
        .verify(any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class));
    verify(peer, never()).adjustReputation(any());
    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldNotPenalizePeerWhenProposerIsNotInHeadState() {
    // would be penalised if the signature were checked
    when(blsSignatureVerifier.verify(
            any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class)))
        .thenReturn(false);

    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    // head state only has 8 validators, e.g. our head is behind the proposer's activation
    final UInt64 unknownProposerIndex = UInt64.valueOf(headState.getValidators().size());
    final SignedBeaconBlock block = blockWithProposer(unknownProposerIndex);
    taskFutures.get(0).complete(FetchResult.createSuccessful(peer, block));

    asyncRunner.executeUntilDone();

    verify(blsSignatureVerifier, never())
        .verify(any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class));
    verify(peer, never()).adjustReputation(any());
    assertThat(importedBlocks).containsExactly(block);
    assertTaskCounts(0, 0, 0);
  }

  @Test
  void shouldNotVerifySignatureWhenFetchFails() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    recentBlocksFetcher.requestRecentBlock(root);

    taskFutures.get(0).complete(FetchResult.createFailed(peer, Status.FETCH_FAILED));

    verify(blsSignatureVerifier, never())
        .verify(any(BLSPublicKey.class), any(Bytes.class), any(BLSSignature.class));
    verify(peer, never()).adjustReputation(any());
    // task is retained and queued for retry
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
    assertTaskCounts(1, 0, 0);
  }

  private SignedBeaconBlock blockWithProposer(final UInt64 proposerIndex) {
    final UInt64 slot = UInt64.ONE;
    final BeaconBlock block =
        new BeaconBlock(
            spec.atSlot(slot).getSchemaDefinitions().getBeaconBlockSchema(),
            slot,
            proposerIndex,
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBeaconBlockBody(slot));
    return dataStructureUtil.signedBlock(block);
  }

  private FetchBlockTask createMockTask(final InvocationOnMock invocationOnMock) {
    final Bytes32 blockRoot = invocationOnMock.getArgument(0);
    final FetchBlockTask task = mock(FetchBlockTask.class);

    lenient().when(task.getKey()).thenReturn(blockRoot);
    lenient().when(task.getNumberOfRetries()).thenReturn(0);
    final SafeFuture<FetchResult<SignedBeaconBlock>> future = new SafeFuture<>();
    lenient().when(task.run()).thenReturn(future);
    taskFutures.add(future);
    tasks.add(task);

    return task;
  }

  private void assertTaskCounts(
      final int totalTasks, final int activeTasks, final int queuedTasks) {
    assertThat(recentBlocksFetcher.countTrackedTasks())
        .describedAs("Tracked tasks")
        .isEqualTo(totalTasks);
    assertThat(recentBlocksFetcher.countActiveTasks())
        .describedAs("Active tasks")
        .isEqualTo(activeTasks);
    assertThat(recentBlocksFetcher.countPendingTasks())
        .describedAs("Pending tasks")
        .isEqualTo(queuedTasks);
  }
}
