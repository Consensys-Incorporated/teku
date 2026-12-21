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

package tech.pegasys.teku.statetransition.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.FutureUtil.ignoreFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.spec.config.SpecConfig.GENESIS_SLOT;
import static tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel.GOSSIP;
import static tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityCheckerFactory.NOOP_DATACOLUMN_SIDECAR;
import static tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult.FailureReason.FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.ARRIVAL_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.BEGIN_IMPORTING_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.COMPLETED_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.DATA_AVAILABILITY_CHECKED_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.EXECUTION_PAYLOAD_RESULT_RECEIVED_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.GOSSIP_VALIDATION_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.PRESTATE_RETRIEVED_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.PROCESSED_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.TRANSACTION_COMMITTED_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.block.BlockImportPerformance.TRANSACTION_PREPARED_EVENT_LABEL;
import static tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator.BroadcastValidationResult.SUCCESS;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.ValidationResultSubCode.IGNORE_ALREADY_SEEN;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.bls.impl.BlsException;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingFutureSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.async.Waiter;
import tech.pegasys.teku.infrastructure.async.eventthread.InlineEventThread;
import tech.pegasys.teku.infrastructure.collections.LimitedMap;
import tech.pegasys.teku.infrastructure.logging.EventLogger;
import tech.pegasys.teku.infrastructure.metrics.SettableLabelledGauge;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.ssz.InvalidValueSchemaException;
import tech.pegasys.teku.infrastructure.ssz.sos.SszDeserializeException;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.NoOpKZG;
import tech.pegasys.teku.service.serviceutils.ServiceCapacityExceededException;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannelStub;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityChecker;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.DataAndValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult.FailureReason;
import tech.pegasys.teku.spec.logic.common.util.ForkChoiceUtil.BlockTimeliness;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.blobs.BlobSidecarManager;
import tech.pegasys.teku.statetransition.blobs.BlockEventsListenerRouter;
import tech.pegasys.teku.statetransition.block.BlockImportChannel.BlockImportAndBroadcastValidationResults;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadEventsListener;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoiceNotifier;
import tech.pegasys.teku.statetransition.forkchoice.MergeTransitionBlockValidator;
import tech.pegasys.teku.statetransition.forkchoice.NoopForkChoiceNotifier;
import tech.pegasys.teku.statetransition.util.PendingBlockPool;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator.BroadcastValidationResult;
import tech.pegasys.teku.statetransition.validation.BlockGossipValidator;
import tech.pegasys.teku.statetransition.validation.BlockValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.weaksubjectivity.WeakSubjectivityFactory;

@SuppressWarnings("FutureReturnValueIgnored")
public class BlockManagerTest {
  private final AsyncRunner asyncRunner = mock(AsyncRunner.class);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(0);
  private final EventLogger eventLogger = mock(EventLogger.class);
  private Spec spec;
  private DataStructureUtil dataStructureUtil;
  private final ReceivedBlockEventsChannel receivedBlockEventsChannelPublisher =
      mock(ReceivedBlockEventsChannel.class);
  private final UInt64 historicalBlockTolerance = UInt64.valueOf(5);
  private final UInt64 futureBlockTolerance = UInt64.valueOf(2);
  private final int maxPendingBlocks = 10;
  private final BlockEventsListenerRouter blockEventsListenerRouter =
      mock(BlockEventsListenerRouter.class);
  private final ExecutionPayloadEventsListener executionPayloadEventsListener =
      mock(ExecutionPayloadEventsListener.class);
  private PendingPool<SignedBeaconBlock> pendingBlocks;
  private PendingBlockPool pendingBlockPool;
  private final StubMetricsSystem futureBlocksMetricsSystem = new StubMetricsSystem();
  private final FutureBlockPool futureBlocks =
      new FutureBlockPool(
          4,
          Long.MAX_VALUE,
          block -> 0L,
          mock(SettableLabelledGauge.class),
          FutureBlockPool.createResultCounter(futureBlocksMetricsSystem));
  private final Map<Bytes32, BlockImportResult> invalidBlockRoots =
      LimitedMap.createSynchronizedLRU(500);

  private StorageSystem localChain;
  private RecentChainData localRecentChainData = mock(RecentChainData.class);

  private final ForkChoiceNotifier forkChoiceNotifier = new NoopForkChoiceNotifier();
  private MergeTransitionBlockValidator transitionBlockValidator;
  private final BlobSidecarManager blobSidecarManager = mock(BlobSidecarManager.class);
  private ForkChoice forkChoice;

  private ExecutionLayerChannelStub executionLayer;
  private final BlockValidator blockValidator = mock(BlockValidator.class);
  private final BlockBroadcastValidator blockBroadcastValidator =
      mock(BlockBroadcastValidator.class);

  private BlockImporter blockImporter;
  private BlockManager blockManager;

  private UInt64 currentSlot = GENESIS_SLOT;

  @BeforeEach
  public void setup() {
    // prepare an async runner
    doAnswer(
            invocation -> {
              final ExceptionThrowingFutureSupplier<?> task = invocation.getArgument(0);
              return SafeFuture.of(task.get());
            })
        .when(asyncRunner)
        .runAsync((ExceptionThrowingFutureSupplier<?>) any());

    setupWithSpec(
        TestSpecFactory.createMinimalDeneb(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
  }

  private void setupWithSpec(final Spec spec) {
    spec.reinitializeForTesting(blobSidecarManager, NOOP_DATACOLUMN_SIDECAR, NoOpKZG.INSTANCE);
    this.spec = spec;
    this.dataStructureUtil = new DataStructureUtil(spec);
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final PoolFactory poolFactory = new PoolFactory(metricsSystem);
    this.pendingBlockPool =
        poolFactory.createPendingBlockPool(
            spec, historicalBlockTolerance, futureBlockTolerance, maxPendingBlocks);
    this.pendingBlocks = pendingBlockPool.getBlocksWaitingForParent();
    this.localChain = InMemoryStorageSystemBuilder.buildDefault(spec);
    this.localRecentChainData = localChain.recentChainData();
    this.transitionBlockValidator = new MergeTransitionBlockValidator(spec, localRecentChainData);
    this.forkChoice =
        new ForkChoice(
            spec,
            storeTimeProvider(localRecentChainData),
            new InlineEventThread(),
            localRecentChainData,
            forkChoiceNotifier,
            transitionBlockValidator,
            metricsSystem);
    this.executionLayer = spy(new ExecutionLayerChannelStub(spec, false));
    this.blockImporter =
        new BlockImporter(
            asyncRunner,
            spec,
            receivedBlockEventsChannelPublisher,
            localRecentChainData,
            forkChoice,
            WeakSubjectivityFactory.lenientValidator(),
            executionLayer);
    this.blockManager =
        new BlockManager(
            localRecentChainData,
            blockImporter,
            blockEventsListenerRouter,
            () -> executionPayloadEventsListener,
            pendingBlockPool,
            futureBlocks,
            invalidBlockRoots,
            blockValidator,
            timeProvider,
            eventLogger,
            Optional.of(mock(BlockImportMetrics.class)));
    forwardBlockImportedNotificationsTo(blockManager);
    localChain
        .chainUpdater()
        .initializeGenesisWithPayload(false, dataStructureUtil.randomExecutionPayloadHeader());
    assertThat(blockManager.start()).isCompleted();
    when(blobSidecarManager.createAvailabilityChecker(any()))
        .thenReturn(AvailabilityChecker.NOOP_BLOB_SIDECAR);
    when(blockValidator.initiateBroadcastValidation(any(), any()))
        .thenReturn(blockBroadcastValidator);
    when(blockValidator.validateProposerSignature(any()))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    when(blockValidator.validateGossipBeforeComputingBlockRoot(any()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(blockBroadcastValidator.getResult()).thenReturn(SafeFuture.completedFuture(SUCCESS));
  }

  private void forwardBlockImportedNotificationsTo(final BlockManager blockManager) {
    doAnswer(
            invocation -> {
              blockManager.onBlockImported(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(receivedBlockEventsChannelPublisher)
        .onBlockImported(any(), anyBoolean());
  }

  @AfterEach
  public void cleanup() {
    assertThat(blockManager.stop()).isCompleted();
    reset(blobSidecarManager);
  }

  @Test
  public void shouldImport() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    safeJoinBlockImport(nextBlock);
    assertThat(pendingBlocks.size()).isEqualTo(0);
  }

  @Test
  public void shouldBeNotifiedOnImport() {
    final RecentChainData localRecentChainData = mock(RecentChainData.class);
    blockManager = setupBlockManagerWithMockRecentChainData(localRecentChainData, false);

    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    safeJoinBlockImport(nextBlock);
    verify(receivedBlockEventsChannelPublisher).onBlockImported(nextBlock, false);
    verify(blockEventsListenerRouter).onBlockImported(nextBlock);
  }

  @Test
  public void
      shouldNotifyBlockEventsListenerOnBlockImportAndExecutionPayloadListenerOnPayloadImport() {
    final UInt64 slot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock block = localChain.chainBuilder().generateBlockAtSlot(slot).getBlock();
    final SignedExecutionPayloadEnvelope executionPayload =
        mock(SignedExecutionPayloadEnvelope.class, Answers.RETURNS_DEEP_STUBS);
    when(executionPayload.getSlotAndBlockRoot()).thenReturn(block.getSlotAndBlockRoot());
    when(executionPayload.getBeaconBlockRoot()).thenReturn(block.getRoot());
    when(executionPayload.getMessage().getPayload().getBlockHash())
        .thenReturn(dataStructureUtil.randomBytes32());

    reset(blockEventsListenerRouter);

    blockManager.onBlockImported(block, false);
    verify(blockEventsListenerRouter).onBlockImported(block);

    blockManager.onExecutionPayloadImported(executionPayload, false);
    verify(executionPayloadEventsListener).onExecutionPayloadImported(block.getSlotAndBlockRoot());
  }

  @Test
  public void shouldBeNotNotifiedOnKnownBlock() {
    final RecentChainData localRecentChainData = mock(RecentChainData.class);
    blockManager = setupBlockManagerWithMockRecentChainData(localRecentChainData, false);

    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    safeJoinBlockImport(nextBlock);
    verify(receivedBlockEventsChannelPublisher).onBlockImported(nextBlock, false);

    // should not be notified
    assertThatBlockImport(nextBlock)
        .isCompletedWithValue(BlockImportResult.knownBlock(nextBlock, false));
    verifyNoMoreInteractions(receivedBlockEventsChannelPublisher);
  }

  @Test
  public void shouldBeNotNotifiedOnKnownOptimisticBlock() {
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);
    final RecentChainData localRecentChainData = mock(RecentChainData.class);
    blockManager = setupBlockManagerWithMockRecentChainData(localRecentChainData, true);
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    safeJoinBlockImport(nextBlock);
    verify(receivedBlockEventsChannelPublisher).onBlockImported(nextBlock, true);

    // should not be notified
    assertThatBlockImport(nextBlock)
        .isCompletedWithValue(BlockImportResult.knownBlock(nextBlock, true));
    verifyNoMoreInteractions(receivedBlockEventsChannelPublisher);
  }

  @Test
  public void shouldBeNotNotifiedOnInvalidBlock() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock validBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock invalidBlock =
        validBlock.getSchema().create(validBlock.getMessage(), dataStructureUtil.randomSignature());
    incrementSlot();
    invalidBlockRoots.put(
        invalidBlock.getRoot(), BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);

    assertThatBlockImport(invalidBlock)
        .isCompletedWithValueMatching(result -> !result.isSuccessful());
    verifyNoInteractions(receivedBlockEventsChannelPublisher);
  }

  @Test
  public void shouldPutUnattachedBlockToPending() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final UInt64 nextNextSlot = nextSlot.plus(UInt64.ONE);
    // Create 2 blocks
    localChain.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock nextNextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextNextSlot).getBlock();

    incrementSlot();
    incrementSlot();
    safeJoinBlockImport(nextNextBlock);
    assertThat(pendingBlocks.size()).isEqualTo(1);
    assertThat(futureBlocks.size()).isEqualTo(0);
    assertThat(pendingBlocks.contains(nextNextBlock)).isTrue();
  }

  @Test
  void importBlock_shouldRejectFarFutureBlockBeforeDispatchingListeners() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(currentSlot.plus(3));
    final BlockManager.PreImportBlockListener preImportListener =
        mock(BlockManager.PreImportBlockListener.class);
    blockManager.subscribePreImportBlocks(preImportListener);

    assertImportBlockWithResult(block, BlockImportResult.FAILED_BLOCK_IS_FROM_FUTURE);

    verifyNoInteractions(blockEventsListenerRouter, preImportListener);
    assertThat(pendingBlocks.size()).isZero();
    assertThat(futureBlocks.size()).isZero();
    assertThat(invalidBlockRoots).isEmpty();
  }

  @Nested
  @TestSpecContext(
      milestone = {SpecMilestone.ELECTRA, SpecMilestone.GLOAS},
      signatureVerifierNoop = true)
  class BlockTimelinessTests {

    @BeforeEach
    void setup(final SpecContext specContext) {
      setupWithSpec(specContext.getSpec());
    }

    @TestTemplate
    void onGossipedBlock_futureBlockShouldBeTimelyWhenImportedInItsSlot(
        final SpecContext specContext) {
      final UInt64 blockSlot = UInt64.ONE;
      final SignedBeaconBlock block =
          localChain.chainBuilder().generateBlockAtSlot(blockSlot).getBlock();
      final UInt64 arrivalTime =
          spec.computeTimeMillisAtSlot(blockSlot, localRecentChainData.getGenesisTimeMillis())
              .minus(300);
      localChain.chainUpdater().setTimeMillis(arrivalTime);
      when(blockValidator.validateGossip(block))
          .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE));

      assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.of(arrivalTime)))
          .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
      assertThat(futureBlocks.contains(block)).isTrue();

      incrementSlot();

      assertThat(localRecentChainData.containsBlock(block.getRoot())).isTrue();
      assertThat(localRecentChainData.getBlockTimeliness(block.getRoot()))
          .contains(
              new BlockTimeliness(true, specContext.getSpecMilestone() == SpecMilestone.GLOAS));
      assertThat(localRecentChainData.getStore().getProposerBoostRoot()).contains(block.getRoot());
    }

    @TestTemplate
    void onGossipedBlock_pendingChildImportedInLaterSlotShouldNotTakeProposerBoost() {
      localChain.chainUpdater().advanceChain(incrementSlot());
      final ChainBuilder honestChain = localChain.chainBuilder().fork();
      final SignedBlockAndState parent =
          localChain.chainBuilder().generateBlockAtSlot(incrementSlot());
      final SignedBeaconBlock child =
          localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
      final UInt64 arrivalTime = setTimeIntoSlot(child.getSlot(), 500);
      when(blockValidator.validateGossip(child))
          .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE));

      assertThatSafeFuture(blockManager.validateAndImportBlock(child, Optional.of(arrivalTime)))
          .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
      assertThat(pendingBlocks.contains(child)).isTrue();

      final UInt64 importSlot = incrementSlot();
      setTimeIntoSlot(importSlot, 100);
      assertImportBlockSuccessfully(parent.getBlock());
      if (spec.atSlot(parent.getSlot())
          .getMilestone()
          .isGreaterThanOrEqualTo(SpecMilestone.GLOAS)) {
        final SignedExecutionPayloadEnvelope parentPayload =
            localChain.chainBuilder().getExecutionPayload(parent.getRoot()).orElseThrow();
        localChain.chainUpdater().saveExecutionPayload(parentPayload);
        blockManager.onExecutionPayloadImported(parentPayload, false);
      }

      assertThat(localRecentChainData.containsBlock(child.getRoot())).isTrue();
      assertThat(localRecentChainData.getBlockTimeliness(child.getRoot()))
          .contains(new BlockTimeliness(false, false));
      assertThat(localRecentChainData.getStore().getProposerBoostRoot()).isEmpty();

      final SignedBeaconBlock honestBlock = honestChain.generateBlockAtSlot(importSlot).getBlock();
      setTimeIntoSlot(importSlot, 500);
      assertImportBlockSuccessfully(honestBlock);
      assertThat(localRecentChainData.getStore().getProposerBoostRoot())
          .contains(honestBlock.getRoot());
      assertThatSafeFuture(forkChoice.processHead()).isCompleted();
      assertThat(localRecentChainData.getBestBlockRoot()).contains(honestBlock.getRoot());
    }

    @TestTemplate
    void onGossipedBlock_rejectedBlockShouldNotRecordTimeliness() {
      final SignedBeaconBlock block =
          localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
      final UInt64 arrivalTime = setTimeIntoSlot(block.getSlot(), 100);
      when(blockValidator.validateGossip(block))
          .thenReturn(SafeFuture.completedFuture(InternalValidationResult.reject("Invalid block")));

      assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.of(arrivalTime)))
          .isCompletedWithValueMatching(InternalValidationResult::isReject);

      assertThat(localRecentChainData.getBlockTimeliness(block.getRoot())).isEmpty();
    }
  }

  @Test
  void onGloasBlock_pendingParentPayloadImportedInLaterSlotShouldNotTakeProposerBoost() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final SignedBlockAndState parent =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot());
    localChain.chainUpdater().saveBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload =
        localChain.chainBuilder().getExecutionPayload(parent.getRoot()).orElseThrow();
    final SignedBeaconBlock child =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    final UInt64 arrivalTime = setTimeIntoSlot(child.getSlot(), 500);
    when(blockValidator.validateGossip(child))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE));

    assertThatSafeFuture(blockManager.validateAndImportBlock(child, Optional.of(arrivalTime)))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    assertThat(pendingBlockPool.contains(child)).isTrue();
    assertThat(pendingBlocks.contains(child)).isFalse();

    incrementSlot();
    localChain.chainUpdater().saveExecutionPayload(parentPayload);
    blockManager.onExecutionPayloadImported(parentPayload, false);

    assertThat(localRecentChainData.containsBlock(child.getRoot())).isTrue();
    assertThat(localRecentChainData.getBlockTimeliness(child.getRoot()))
        .contains(new BlockTimeliness(false, false));
    assertThat(localRecentChainData.getStore().getProposerBoostRoot()).isEmpty();
  }

  @Test
  public void onGossipedBlock_retryIfParentWasUnknownButIsNowAvailable() {
    final BlockImporter blockImporter = mock(BlockImporter.class);
    final RecentChainData localRecentChainData = mock(RecentChainData.class);
    blockManager =
        new BlockManager(
            localRecentChainData,
            blockImporter,
            blockEventsListenerRouter,
            () -> executionPayloadEventsListener,
            pendingBlockPool,
            futureBlocks,
            invalidBlockRoots,
            blockValidator,
            timeProvider,
            eventLogger,
            Optional.empty());
    forwardBlockImportedNotificationsTo(blockManager);
    assertThat(blockManager.start()).isCompleted();

    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final UInt64 nextNextSlot = nextSlot.plus(UInt64.ONE);
    // Create 2 blocks
    localChain.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock nextNextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextNextSlot).getBlock();

    final SafeFuture<BlockImportResult> blockImportResult = new SafeFuture<>();
    when(blockImporter.importBlock(eq(nextNextBlock), eq(Optional.empty()), any()))
        .thenReturn(blockImportResult)
        .thenReturn(new SafeFuture<>());

    incrementSlot();
    incrementSlot();
    assertThatBlockImport(nextNextBlock).isNotCompleted();
    ignoreFuture(verify(blockImporter).importBlock(eq(nextNextBlock), eq(Optional.empty()), any()));

    // Before nextNextBlock imports, it's parent becomes available
    when(localRecentChainData.containsBlock(nextNextBlock.getParentRoot())).thenReturn(true);

    // So when the block import completes, it should be retried
    blockImportResult.complete(BlockImportResult.FAILED_UNKNOWN_PARENT);
    ignoreFuture(
        verify(blockImporter, times(2))
            .importBlock(eq(nextNextBlock), eq(Optional.empty()), any()));

    assertThat(pendingBlocks.contains(nextNextBlock)).isFalse();
  }

  @Test
  public void onGloasBlock_retryWhenRequiredParentExecutionPayloadIsImported() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final List<ParentExecutionPayloadDependency> requiredParentExecutionPayloads =
        new ArrayList<>();
    blockManager.subscribeRequiredParentExecutionPayload(requiredParentExecutionPayloads::add);

    final UInt64 parentSlot = incrementSlot();
    final SignedBlockAndState parentBlockAndState =
        localChain.chainBuilder().generateBlockAtSlot(parentSlot);
    localChain.chainUpdater().saveBlock(parentBlockAndState);
    final SignedExecutionPayloadEnvelope parentExecutionPayload =
        localChain.chainBuilder().getExecutionPayloadAtSlot(parentSlot).orElseThrow();

    final UInt64 childSlot = incrementSlot();
    final SignedBeaconBlock childBlock =
        localChain.chainBuilder().generateBlockAtSlot(childSlot).getBlock();

    assertThatBlockImport(childBlock)
        .isCompletedWithValue(BlockImportResult.FAILED_UNKNOWN_PARENT_EXECUTION_PAYLOAD);
    assertThat(localRecentChainData.containsBlock(childBlock.getRoot())).isFalse();
    assertThat(pendingBlocks.size()).isZero();
    assertThat(pendingBlockPool.contains(childBlock)).isTrue();
    assertThat(requiredParentExecutionPayloads)
        .containsExactly(
            new ParentExecutionPayloadDependency(
                parentBlockAndState.getRoot(),
                parentExecutionPayload.getMessage().getPayload().getBlockHash()));

    blockManager.onBlockImported(parentBlockAndState.getBlock(), false);
    assertThat(localRecentChainData.containsBlock(childBlock.getRoot())).isFalse();
    assertThat(pendingBlockPool.contains(childBlock)).isTrue();

    localChain.chainUpdater().saveExecutionPayload(parentExecutionPayload);
    blockManager.onExecutionPayloadImported(parentExecutionPayload, false);

    assertThat(localRecentChainData.containsBlock(childBlock.getRoot())).isTrue();
  }

  @Test
  public void onGossipedBlock_futureBlock() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    safeJoinBlockImport(nextBlock);
    assertThat(pendingBlocks.size()).isEqualTo(0);
    assertThat(futureBlocks.size()).isEqualTo(1);
    assertThat(futureBlocks.contains(nextBlock)).isTrue();
  }

  @Test
  public void onGossipedBlock_rejectedFutureBlockShouldNotBeQueued() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    when(blockValidator.validateGossip(eq(nextBlock)))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.reject("Block signature is invalid")));

    assertThat(blockManager.validateAndImportBlock(nextBlock, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    assertThat(futureBlocks.size()).isZero();
    assertThat(pendingBlocks.size()).isZero();
    verify(blockEventsListenerRouter).removeAllForBlock(nextBlock.getSlotAndBlockRoot());
    verify(blockEventsListenerRouter, never()).onNewBlock(eq(nextBlock), any());
  }

  @Test
  public void onGossipedBlock_unattachedFutureBlock() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final UInt64 nextNextSlot = nextSlot.plus(UInt64.ONE);
    // Create 2 blocks
    localChain.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock nextNextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextNextSlot).getBlock();

    incrementSlot();
    safeJoinBlockImport(nextNextBlock);
    assertThat(pendingBlocks.size()).isEqualTo(1);
    assertThat(futureBlocks.size()).isEqualTo(0);
    assertThat(pendingBlocks.contains(nextNextBlock)).isTrue();
  }

  static Stream<Arguments> internalErrorsNotProvingBlockIsInvalid() {
    return Stream.of(
        Arguments.of(new RejectedExecutionException("full")),
        Arguments.of(new RuntimeException("wrapped", new RejectedExecutionException("full"))),
        Arguments.of(new OutOfMemoryError("Java heap space")),
        Arguments.of(new ServiceCapacityExceededException("queue is full")),
        Arguments.of(new IllegalStateException("unexpected")),
        Arguments.of(new RuntimeException("unknown")));
  }

  static Stream<Arguments> internalErrorsProvingBlockIsInvalid() {
    return Stream.of(
        Arguments.of(new StateTransitionException("state transition failed")),
        Arguments.of(new BlockProcessingException("block processing failed")),
        Arguments.of(new SszDeserializeException("malformed ssz")),
        Arguments.of(new InvalidValueSchemaException("value doesn't match the schema")),
        Arguments.of(new BlsException("invalid public key")),
        Arguments.of(new ArithmeticException("uint64 overflow")),
        Arguments.of(new RuntimeException("wrapped", new BlockProcessingException("invalid"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("internalErrorsNotProvingBlockIsInvalid")
  public void onGossipedBlock_onInternalErrorShouldNotMarkAsInvalid(final Throwable internalError) {
    final SignedBeaconBlock nextBlock = setupBlockFailingImportWith(internalError);

    assertThatBlockImport(nextBlock).isCompletedWithValueMatching(result -> !result.isSuccessful());
    assertThat(invalidBlockRoots).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("internalErrorsProvingBlockIsInvalid")
  public void onGossipedBlock_onInternalErrorShouldMarkAsInvalid(final Throwable internalError) {
    final SignedBeaconBlock nextBlock = setupBlockFailingImportWith(internalError);

    assertThatBlockImport(nextBlock).isCompletedWithValueMatching(result -> !result.isSuccessful());
    assertThat(invalidBlockRoots).containsOnlyKeys(nextBlock.getRoot());
  }

  private SignedBeaconBlock setupBlockFailingImportWith(final Throwable internalError) {
    final RecentChainData localRecentChainData = mock(RecentChainData.class);
    blockManager = setupBlockManagerWithMockRecentChainData(localRecentChainData, false);

    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    doAnswer(invocation -> SafeFuture.failedFuture(internalError))
        .when(asyncRunner)
        .runAsync((ExceptionThrowingFutureSupplier<?>) any());

    return nextBlock;
  }

  @Test
  public void onProposedBlock_shouldImport() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    assertThatBlockImport(nextBlock).isCompleted();
    assertThat(pendingBlocks.size()).isEqualTo(0);

    // pool should get notified for new block and then should be notified to drop content due to
    // block import completion
    verify(blockEventsListenerRouter).onNewBlock(nextBlock, Optional.empty());
    verify(blockEventsListenerRouter).onBlockImported(nextBlock);
  }

  @Test
  public void onProposedBlock_futureBlock() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    assertThatBlockImport(nextBlock).isCompleted();
    assertThat(pendingBlocks.size()).isEqualTo(0);
    assertThat(futureBlocks.size()).isEqualTo(1);
    assertThat(futureBlocks.contains(nextBlock)).isTrue();

    // blob pool should be notified about new block only
    verify(blockEventsListenerRouter).onNewBlock(nextBlock, Optional.empty());
    verifyNoInteractions(blobSidecarManager);
  }

  @Test
  public void onProposedBlock_futureBlock_shouldRerunGossipValidationAndImportOnRetry() {
    incrementSlot();
    final UInt64 nextSlot = currentSlot.plus(UInt64.ONE);
    final SignedBeaconBlock futureBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    when(blockValidator.validateGossip(eq(futureBlock)))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.ignore(
                    IGNORE_ALREADY_SEEN, "retry validation found already seen")));

    assertThatSafeFuture(blockManager.validateAndImportBlock(futureBlock, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    Waiter.waitFor(() -> assertThat(futureBlocks.size()).isEqualTo(1));
    assertThat(futureBlocks.contains(futureBlock)).isTrue();
    assertThat(invalidBlockRoots).isEmpty();

    incrementSlot();

    Waiter.waitFor(() -> verify(blockValidator, times(2)).validateGossip(eq(futureBlock)));
    Waiter.waitFor(
        () ->
            verify(receivedBlockEventsChannelPublisher, times(1))
                .onBlockImported(futureBlock, false));
    Waiter.waitFor(() -> assertThat(invalidBlockRoots).isEmpty());
    Waiter.waitFor(() -> assertThat(futureBlocks.size()).isEqualTo(0));
    verify(blockEventsListenerRouter).onBlockImported(futureBlock);
  }

  @Test
  public void onProposedBlock_tooFarInFuture_shouldNotQueueOrRetryGossipValidation() {
    incrementSlot();
    final UInt64 tooFarSlot = currentSlot.plus(FutureBlockPool.FUTURE_SLOT_TOLERANCE).plus(1);
    final SignedBeaconBlock futureBlock =
        localChain.chainBuilder().generateBlockAtSlot(tooFarSlot).getBlock();

    when(blockValidator.validateGossip(eq(futureBlock)))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE));

    assertThatSafeFuture(blockManager.validateAndImportBlock(futureBlock, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    verify(blockEventsListenerRouter, never()).onNewBlock(eq(futureBlock), any());
    assertThat(futureBlocksResultCount("dropped")).isZero();
    assertThat(futureBlocks.size()).isZero();
    assertThat(futureBlocks.contains(futureBlock)).isFalse();

    incrementSlotTo(tooFarSlot);

    // the dropped block is neither dequeued nor re-validated once its slot arrives
    assertThat(futureBlocksResultCount("dequeued")).isZero();
    verify(blockValidator, times(1)).validateGossip(eq(futureBlock));
  }

  @Test
  public void onProposedBlock_futureBlock_shouldCleanupEquivocationOnRetry() {
    incrementSlot();
    final UInt64 nextSlot = currentSlot.plus(UInt64.ONE);
    final SignedBeaconBlock futureBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    when(blockValidator.validateGossip(eq(futureBlock)))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.ignore(
                    IGNORE_EQUIVOCATION_DETECTED, "retry validation found equivocation")));

    assertThatSafeFuture(blockManager.validateAndImportBlock(futureBlock, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    Waiter.waitFor(() -> assertThat(futureBlocks.size()).isEqualTo(1));
    assertThat(futureBlocks.contains(futureBlock)).isTrue();
    assertThat(invalidBlockRoots).isEmpty();

    incrementSlot();

    Waiter.waitFor(() -> verify(blockValidator, times(2)).validateGossip(eq(futureBlock)));
    Waiter.waitFor(() -> assertThat(invalidBlockRoots).isEmpty());
    Waiter.waitFor(() -> assertThat(futureBlocks.size()).isEqualTo(0));
    verify(blockEventsListenerRouter).removeAllForBlock(futureBlock.getSlotAndBlockRoot());
  }

  @Test
  public void onBlockImported_withPendingBlocks() {
    final int blockCount = 3;
    final List<SignedBeaconBlock> blocks = new ArrayList<>(blockCount);

    for (int i = 0; i < blockCount; i++) {
      final UInt64 nextSlot = incrementSlot();
      blocks.add(localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock());
    }

    // Gossip all blocks except the first
    blocks.subList(1, blockCount).forEach(block -> blockManager.importBlock(block));
    assertThat(pendingBlocks.size()).isEqualTo(blockCount - 1);

    // Import next block, causing remaining blocks to be imported
    assertImportBlockSuccessfully(blocks.get(0));
    assertThat(pendingBlocks.size()).isEqualTo(0);
  }

  @Test
  public void importBlock_withInvalidProposerSignature_shouldDropBlockWithoutMarkingItInvalid() {
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    final SignedBeaconBlock child =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    final SignedBeaconBlock wronglySignedBlock =
        SignedBeaconBlock.create(spec, block.getMessage(), dataStructureUtil.randomSignature());
    when(blockValidator.validateProposerSignature(wronglySignedBlock))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.reject("Block signature is invalid")));

    assertImportBlockWithResult(child, BlockImportResult.FAILED_UNKNOWN_PARENT);
    assertImportBlockWithResult(wronglySignedBlock, FailureReason.FAILED_STATE_TRANSITION);

    // the wrongly signed copy isn't tracked and its root isn't marked as invalid
    verify(blockEventsListenerRouter, never()).onNewBlock(eq(wronglySignedBlock), any());
    assertThat(invalidBlockRoots).isEmpty();
    assertThat(pendingBlocks.contains(child)).isTrue();

    // so the correctly signed copy is imported, along with its child
    assertThatBlockImport(block).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blockValidator).validateProposerSignature(block);
    assertThat(localRecentChainData.containsBlock(block.getRoot())).isTrue();
    assertThat(localRecentChainData.containsBlock(child.getRoot())).isTrue();
    assertThat(pendingBlocks.size()).isZero();
  }

  @Test
  public void importBlock_withUnknownProposer_shouldDropBlockWithoutMarkingItInvalid() {
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    when(blockValidator.validateProposerSignature(block))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.ignore(
                    "Block proposer index %s is not a known validator", block.getProposerIndex())));

    assertImportBlockWithResult(block, FailureReason.FAILED_STATE_TRANSITION);

    verify(blockEventsListenerRouter, never()).onNewBlock(eq(block), any());
    assertThat(invalidBlockRoots).isEmpty();
    assertThat(localRecentChainData.containsBlock(block.getRoot())).isFalse();
  }

  @Test
  public void validateAndImportBlock_shouldNotCheckProposerSignatureOfAcceptedBlockAgain() {
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    when(blockValidator.validateGossip(block))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);

    assertThat(localRecentChainData.containsBlock(block.getRoot())).isTrue();
    verify(blockValidator, never()).validateProposerSignature(any());
  }

  @Test
  void validateAndImportBlock_shouldNotValidateOrImportBlockIgnoredBeforeComputingItsRoot() {
    final SignedBeaconBlock block =
        trackingBlockRoot(
            localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock());
    final InternalValidationResult ignoreResult = InternalValidationResult.ignore("ignored");
    when(blockValidator.validateGossipBeforeComputingBlockRoot(block))
        .thenReturn(SafeFuture.completedFuture(Optional.of(ignoreResult)));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValue(ignoreResult);

    assertBlockRootWasNotComputed(block);
    verify(blockValidator, never()).validateGossip(any());
    verifyNoInteractions(blockEventsListenerRouter);
    assertThat(invalidBlockRoots).isEmpty();
  }

  @Test
  void validateAndImportBlock_shouldRejectDescendantOfInvalidBlockBeforeAnyOtherCheck() {
    final SignedBeaconBlock invalidBlock =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(incrementSlot(), BlockOptions.create().setWrongProposer(true))
            .getBlock();
    assertImportBlockWithResult(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);
    final SignedBeaconBlock descendant =
        dataStructureUtil.randomSignedBeaconBlock(
            incrementSlot().longValue(), invalidBlock.getRoot());
    when(blockValidator.validateGossipBeforeComputingBlockRoot(any()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(InternalValidationResult.IGNORE)));

    assertThatSafeFuture(blockManager.validateAndImportBlock(descendant, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    verify(blockValidator, never()).validateGossipBeforeComputingBlockRoot(any());
    assertThat(invalidBlockRoots).containsKey(descendant.getRoot());
  }

  @Test
  void onGossipedBlock_futureBlock_shouldRetryWithoutTheChecksThatDoNotNeedTheBlockRoot() {
    incrementSlot();
    final SignedBeaconBlock futureBlock =
        localChain.chainBuilder().generateBlockAtSlot(currentSlot.plus(1)).getBlock();
    when(blockValidator.validateGossip(futureBlock))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.SAVE_FOR_FUTURE))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.ignore(
                    IGNORE_ALREADY_SEEN, "retry validation found already seen")));

    assertThatSafeFuture(blockManager.validateAndImportBlock(futureBlock, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    Waiter.waitFor(() -> assertThat(futureBlocks.contains(futureBlock)).isTrue());

    // the block was received again in the meantime, so the checks without its root, which can't
    // tell it from an equivocation, would ignore it and the queued block would be lost
    when(blockValidator.validateGossipBeforeComputingBlockRoot(futureBlock))
        .thenReturn(SafeFuture.completedFuture(Optional.of(InternalValidationResult.IGNORE)));
    incrementSlot();

    Waiter.waitFor(
        () -> verify(receivedBlockEventsChannelPublisher).onBlockImported(futureBlock, false));
    verify(blockValidator, times(1)).validateGossipBeforeComputingBlockRoot(futureBlock);
  }

  @Test
  void validateAndImportBlock_shouldIgnoreBlockAtFinalizedSlotWithoutComputingItsRoot() {
    blockManager = createBlockManagerWithRealGossipValidation();
    final SignedBeaconBlock block =
        trackingBlockRoot(dataStructureUtil.randomSignedBeaconBlock(GENESIS_SLOT));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    assertBlockRootWasNotComputed(block);
  }

  @Test
  void validateAndImportBlock_shouldIgnoreBlockForSlotAndProposerOfReceivedBlockWithoutItsRoot() {
    blockManager = createBlockManagerWithRealGossipValidation();
    forwardBlockImportedNotificationsTo(blockManager);
    final UInt64 slot = incrementSlot();
    final SignedBeaconBlock receivedBlock =
        localChain.chainBuilder().generateBlockAtSlot(slot).getBlock();
    assertThatSafeFuture(blockManager.validateAndImportBlock(receivedBlock, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);

    // any other block for the same slot and proposer, whoever signed it
    final SignedBeaconBlock block =
        trackingBlockRoot(
            unsignedBlock(slot, receivedBlock.getProposerIndex(), receivedBlock.getParentRoot()));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    assertBlockRootWasNotComputed(block);
  }

  @Test
  void validateAndImportBlock_shouldRejectUnsignedBlockWhenBlockOfItsSlotArrivesWhileItIsHashed() {
    blockManager = createBlockManagerWithRealGossipValidation();
    forwardBlockImportedNotificationsTo(blockManager);
    final UInt64 slot = incrementSlot();
    final SignedBeaconBlock receivedBlock =
        localChain.chainBuilder().generateBlockAtSlot(slot).getBlock();
    // no block was received for its slot and proposer when its root starts being computed
    final SignedBeaconBlock block =
        spy(unsignedBlock(slot, receivedBlock.getProposerIndex(), receivedBlock.getParentRoot()));
    final AtomicBoolean receivedBlockArrived = new AtomicBoolean();
    doAnswer(
            invocation -> {
              if (receivedBlockArrived.compareAndSet(false, true)) {
                assertThatSafeFuture(
                        blockManager.validateAndImportBlock(receivedBlock, Optional.empty()))
                    .isCompletedWithValueMatching(InternalValidationResult::isAccept);
              }
              return invocation.callRealMethod();
            })
        .when(block)
        .getRoot();

    final SafeFuture<InternalValidationResult> result =
        blockManager.validateAndImportBlock(block, Optional.empty());

    assertThat(receivedBlockArrived).isTrue();
    // an ignored block would cost nothing to the peer that made this node compute its root
    assertThatSafeFuture(result)
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
    assertThat(result.join().isRejectInvalidSignature()).isTrue();
  }

  @Test
  void validateAndImportBlock_shouldIgnoreUnknownProposerOfUnknownParentBlockWithoutItsRoot() {
    blockManager = createBlockManagerWithRealGossipValidation();
    final SignedBeaconBlock block =
        trackingBlockRoot(
            unsignedBlock(
                incrementSlot(), UInt64.valueOf(1_000_000), dataStructureUtil.randomBytes32()));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    assertBlockRootWasNotComputed(block);
  }

  @Test
  void validateAndImportBlock_shouldIgnoreUnknownProposerOfFutureBlockWithoutItsRoot() {
    blockManager = createBlockManagerWithRealGossipValidation();
    final SignedBeaconBlock block =
        trackingBlockRoot(
            unsignedBlock(
                currentSlot.plus(1),
                UInt64.valueOf(1_000_000),
                localRecentChainData.getBestBlockRoot().orElseThrow()));

    assertThatSafeFuture(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    assertBlockRootWasNotComputed(block);
  }

  @Test
  void validateAndImportBlock_shouldKeepSidecarsOfBlockWhenBadlySignedCopyIsRejected() {
    blockManager = createBlockManagerWithRealGossipValidation();
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    // the block root doesn't commit to the signature, so this copy has the root of the real block
    final SignedBeaconBlock badlySignedCopy =
        SignedBeaconBlock.create(spec, block.getMessage(), BLSSignature.empty());
    assertThat(badlySignedCopy.getRoot()).isEqualTo(block.getRoot());

    assertThatSafeFuture(blockManager.validateAndImportBlock(badlySignedCopy, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));

    verify(blockEventsListenerRouter, never()).removeAllForBlock(any());
    assertThat(invalidBlockRoots).isEmpty();
  }

  @Test
  void validateAndImportBlock_shouldKeepSidecarsOfBlockWhenBadlySignedCopyIsRejectedUnqueued() {
    blockManager = createBlockManagerWithRealGossipValidation();
    // only the proposer signature of a block with an unknown parent is checked before it is queued
    final SignedBeaconBlock badlySignedBlock =
        unsignedBlock(
            incrementSlot(),
            localChain
                .chainBuilder()
                .generateBlockAtSlot(currentSlot)
                .getBlock()
                .getProposerIndex(),
            dataStructureUtil.randomBytes32());

    assertThatSafeFuture(blockManager.validateAndImportBlock(badlySignedBlock, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));

    verify(blockEventsListenerRouter, never()).removeAllForBlock(any());
    assertThat(pendingBlocks.size()).isZero();
  }

  @Test
  void validateAndImportBlock_shouldDropSidecarsOfBlockRejectedForItsContent() {
    blockManager = createBlockManagerWithRealGossipValidation();
    final UInt64 slot = incrementSlot();
    final SignedBeaconBlock validBlock =
        localChain.chainBuilder().generateBlockAtSlot(slot).getBlock();
    // no block with this root can be valid, whoever signs it
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            new BeaconBlock(
                spec.atSlot(slot).getSchemaDefinitions().getBeaconBlockSchema(),
                slot,
                validBlock.getProposerIndex().plus(1),
                validBlock.getParentRoot(),
                validBlock.getStateRoot(),
                validBlock.getMessage().getBody()),
            BLSSignature.empty());

    final SafeFuture<InternalValidationResult> result =
        blockManager.validateAndImportBlock(block, Optional.empty());

    assertThatSafeFuture(result)
        .isCompletedWithValue(
            InternalValidationResult.reject(
                "Block proposed by incorrect proposer (%s)", block.getProposerIndex()));
    assertThat(result.join().isRejectInvalidSignature()).isFalse();
    verify(blockEventsListenerRouter).removeAllForBlock(block.getSlotAndBlockRoot());
  }

  @Test
  void validateAndImportBlock_shouldNotMarkBadlySignedDescendantOfInvalidBlockAsInvalid() {
    final SignedBeaconBlock descendant = badlySignedDescendantOfInvalidBlock();

    assertThatSafeFuture(blockManager.validateAndImportBlock(descendant, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    assertThat(invalidBlockRoots).doesNotContainKey(descendant.getRoot());
    verify(blockValidator, never()).validateGossip(any());
    verify(blockEventsListenerRouter, never()).removeAllForBlock(descendant.getSlotAndBlockRoot());
  }

  @Test
  void importBlock_shouldNotMarkBadlySignedDescendantOfInvalidBlockAsInvalid() {
    final SignedBeaconBlock descendant = badlySignedDescendantOfInvalidBlock();

    assertImportBlockWithResult(descendant, BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);

    assertThat(invalidBlockRoots).doesNotContainKey(descendant.getRoot());
    verify(blockEventsListenerRouter, never()).removeAllForBlock(descendant.getSlotAndBlockRoot());
  }

  @Test
  void validateAndImportBlock_shouldNotMarkDescendantOfInvalidBlockWithUnknownProposerAsInvalid() {
    final SignedBeaconBlock descendant = badlySignedDescendantOfInvalidBlock();
    when(blockValidator.validateProposerSignature(descendant))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ignore("unknown")));

    assertThatSafeFuture(blockManager.validateAndImportBlock(descendant, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    assertThat(invalidBlockRoots).doesNotContainKey(descendant.getRoot());
  }

  /** Imports an invalid block and returns a child of it that its proposer didn't sign. */
  private SignedBeaconBlock badlySignedDescendantOfInvalidBlock() {
    final SignedBeaconBlock invalidBlock =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(incrementSlot(), BlockOptions.create().setWrongProposer(true))
            .getBlock();
    assertImportBlockWithResult(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);
    assertThat(invalidBlockRoots).containsOnlyKeys(invalidBlock.getRoot());
    final SignedBeaconBlock descendant =
        dataStructureUtil.randomSignedBeaconBlock(
            incrementSlot().longValue(), invalidBlock.getRoot());
    when(blockValidator.validateProposerSignature(descendant))
        .thenReturn(
            SafeFuture.completedFuture(
                InternalValidationResult.reject("Block signature is invalid")));
    reset(blockEventsListenerRouter);
    return descendant;
  }

  @Test
  public void onBlockImportFailure_withPendingDependantBlocks() {
    final int invalidChainDepth = 3;
    final List<SignedBeaconBlock> invalidBlockDescendants = new ArrayList<>(invalidChainDepth);

    final SignedBeaconBlock invalidBlock =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(incrementSlot(), BlockOptions.create().setWrongProposer(true))
            .getBlock();
    Bytes32 parentBlockRoot = invalidBlock.getMessage().hashTreeRoot();
    for (int i = 0; i < invalidChainDepth; i++) {
      final UInt64 nextSlot = incrementSlot();
      final SignedBeaconBlock block =
          dataStructureUtil.randomSignedBeaconBlock(nextSlot.longValue(), parentBlockRoot);
      invalidBlockDescendants.add(block);
      parentBlockRoot = block.getMessage().hashTreeRoot();
    }

    // Gossip all blocks except the first
    invalidBlockDescendants.forEach(
        invalidBlockDescendant ->
            assertImportBlockWithResult(
                invalidBlockDescendant, BlockImportResult.FAILED_UNKNOWN_PARENT));
    assertThat(pendingBlocks.size()).isEqualTo(invalidChainDepth);

    // Gossip next block, causing dependent blocks to be dropped when the import fails
    assertImportBlockWithResult(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);
    assertThat(pendingBlocks.size()).isEqualTo(0);

    // verify blob sidecars pool get notified to drop content
    invalidBlockDescendants.forEach(
        invalidBlockDescendant ->
            verify(blockEventsListenerRouter)
                .removeAllForBlock(invalidBlockDescendant.getSlotAndBlockRoot()));

    // If any invalid block is again gossiped, it should be ignored
    invalidBlockDescendants.forEach(
        invalidBlockDescendant ->
            assertImportBlockWithResult(
                invalidBlockDescendant, BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK));
    assertThat(pendingBlocks.size()).isEqualTo(0);
  }

  @Test
  public void onBlockImportFailure_withUnconnectedPendingDependantBlocks() {
    final int invalidChainDepth = 3;
    final List<SignedBeaconBlock> invalidBlockDescendants = new ArrayList<>(invalidChainDepth);

    final SignedBeaconBlock invalidBlock =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(incrementSlot(), BlockOptions.create().setWrongProposer(true))
            .getBlock();
    Bytes32 parentBlockRoot = invalidBlock.getMessage().hashTreeRoot();
    for (int i = 0; i < invalidChainDepth; i++) {
      final UInt64 nextSlot = incrementSlot();
      final SignedBeaconBlock block =
          dataStructureUtil.randomSignedBeaconBlock(nextSlot.longValue(), parentBlockRoot);
      invalidBlockDescendants.add(block);
      parentBlockRoot = block.getMessage().hashTreeRoot();
    }

    // Gossip all blocks except the first two
    invalidBlockDescendants
        .subList(1, invalidChainDepth)
        .forEach(
            invalidBlockDescendant ->
                assertImportBlockWithResult(
                    invalidBlockDescendant, BlockImportResult.FAILED_UNKNOWN_PARENT));
    assertThat(pendingBlocks.size()).isEqualTo(invalidChainDepth - 1);

    // Gossip invalid block, which should fail to import and be marked invalid
    assertImportBlockWithResult(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);
    assertThat(pendingBlocks.size()).isEqualTo(invalidChainDepth - 1);

    // Gossip the child of the invalid block, which should also be marked invalid causing
    // the rest of the chain to be marked invalid and dropped
    assertImportBlockWithResult(
        invalidBlockDescendants.get(0), BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
    assertThat(pendingBlocks.size()).isEqualTo(0);

    // If the last block is imported, it should be rejected
    assertImportBlockWithResult(
        invalidBlockDescendants.get(invalidChainDepth - 1),
        BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
    assertThat(pendingBlocks.size()).isEqualTo(0);
  }

  @Test
  public void onBlockImported_withPendingFutureBlocks() {
    final int blockCount = 3;
    final List<SignedBeaconBlock> blocks = new ArrayList<>(blockCount);

    // Update local slot to match the first new block
    incrementSlot();
    for (int i = 0; i < blockCount; i++) {
      final UInt64 nextSlot = GENESIS_SLOT.plus(i + 1);
      blocks.add(localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock());
    }

    // Gossip all blocks except the first
    blocks.subList(1, blockCount).forEach(block -> blockManager.importBlock(block));
    assertThat(pendingBlocks.size()).isEqualTo(blockCount - 1);

    // Import next block, causing next block to be queued for import
    final SignedBeaconBlock firstBlock = blocks.get(0);
    assertImportBlockSuccessfully(firstBlock);
    assertThat(pendingBlocks.size()).isEqualTo(1);
    assertThat(futureBlocks.size()).isEqualTo(1);

    // Increment slot so that we can import the next block
    incrementSlot();
    assertThat(pendingBlocks.size()).isEqualTo(0);
    assertThat(futureBlocks.size()).isEqualTo(1);

    // Increment slot so that we can import the next block
    incrementSlot();
    assertThat(pendingBlocks.size()).isEqualTo(0);
    assertThat(futureBlocks.size()).isEqualTo(0);
  }

  @Test
  public void onBlockImported_withPendingDescendantsOfFailedExecutionPayloadExecutionBlock() {
    final int blockCount = 3;
    final List<SignedBeaconBlock> blocks = new ArrayList<>(blockCount);

    for (int i = 0; i < blockCount; i++) {
      final UInt64 nextSlot = incrementSlot();
      blocks.add(localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock());
    }

    // gossip the first block with execution payload failure
    executionLayer.setPayloadStatus(PayloadStatus.failedExecution(new Error("error")));
    assertImportBlockWithResult(blocks.get(0), FailureReason.FAILED_EXECUTION_PAYLOAD_EXECUTION);

    // EL is now alive
    executionLayer.setPayloadStatus(PayloadStatus.VALID);

    // Gossip all remaining blocks
    blocks
        .subList(1, blockCount)
        .forEach(
            block -> assertImportBlockWithResult(block, BlockImportResult.FAILED_UNKNOWN_PARENT));
    assertThat(pendingBlocks.size()).isEqualTo(blockCount - 1);

    // Import first block again (from gossip or ReexecutingExecutionPayloadBlockManagerTest)
    // expecting all to be imported
    assertImportBlockSuccessfully(blocks.get(0));
    assertThat(pendingBlocks.size()).isEqualTo(0);
    assertThat(futureBlocks.size()).isEqualTo(0);
  }

  @Test
  public void onValidateAndImportBlock_shouldEarlyRejectInvalidBlocks() {
    final int invalidChainDepth = 3;
    final List<SignedBeaconBlock> invalidBlockDescendants = new ArrayList<>(invalidChainDepth);

    final SignedBeaconBlock invalidBlock =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(incrementSlot(), BlockOptions.create().setWrongProposer(true))
            .getBlock();
    Bytes32 parentBlockRoot = invalidBlock.getMessage().hashTreeRoot();
    for (int i = 0; i < invalidChainDepth; i++) {
      final UInt64 nextSlot = incrementSlot();
      final SignedBeaconBlock block =
          dataStructureUtil.randomSignedBeaconBlock(nextSlot.longValue(), parentBlockRoot);
      invalidBlockDescendants.add(block);
      parentBlockRoot = block.getMessage().hashTreeRoot();
    }

    // import invalid block, which should fail to import and be marked invalid
    assertImportBlockWithResult(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);

    reset(blockEventsListenerRouter);

    // Gossip same invalid block, must reject with no actual validation
    assertValidateAndImportBlockRejectWithoutValidation(invalidBlock);

    // Gossip invalid block descendants, must reject with no actual validation
    invalidBlockDescendants.forEach(this::assertValidateAndImportBlockRejectWithoutValidation);

    // If any invalid block is again imported, it should be ignored
    invalidBlockDescendants.forEach(
        invalidBlockDescendant ->
            assertImportBlockWithResult(
                invalidBlockDescendant, BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK));

    assertThat(pendingBlocks.size()).isEqualTo(0);
  }

  @Test
  void onImportBlock_shouldImportWithBroadcastValidationCompletedWhileStillImporting() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    when(blockValidator.initiateBroadcastValidation(eq(nextBlock), eq(GOSSIP)))
        .thenReturn(BlockBroadcastValidator.NOOP);

    // let's delay EL so importResult SafeFuture doesn't complete
    final SafeFuture<PayloadStatus> payloadStatusSafeFuture = new SafeFuture<>();
    doReturn(payloadStatusSafeFuture).when(executionLayer).engineNewPayload(any(), any());

    final Optional<ChainHead> preImportHead = localRecentChainData.getChainHead();

    // gossip validation passes so we expect a success immediate result
    assertThatBlockImportAndBroadcastValidationResults(nextBlock, GOSSIP)
        .isCompletedWithValueMatching(
            blockImportAndBroadcastValidationResults -> {
              assertThatSafeFuture(blockImportAndBroadcastValidationResults.blockImportResult())
                  .isNotCompleted();
              assertThatSafeFuture(
                      blockImportAndBroadcastValidationResults.broadcastValidationResult())
                  .isCompletedWithValue(SUCCESS);
              return true;
            });

    final Optional<ChainHead> postImportHead = localRecentChainData.getChainHead();

    // chain head has not changed so far
    assertThat(preImportHead).isEqualTo(postImportHead);

    // let's EL return VALID
    payloadStatusSafeFuture.complete(PayloadStatus.VALID);

    final Bytes32 importActuallyDoneHeadRoot =
        localRecentChainData.getChainHead().orElseThrow().getRoot();

    // the block has actually imported and the head root corresponds to nextBlock root
    assertThat(importActuallyDoneHeadRoot).isEqualTo(nextBlock.getRoot());
  }

  @Test
  void onImportBlock_shouldNotImportWithBroadcastValidationWhenImportFails() {
    final UInt64 nextSlot = GENESIS_SLOT.plus(UInt64.ONE);
    final SignedBeaconBlock nextBlock =
        localChain.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    incrementSlot();

    final BlockBroadcastValidator blockBroadcastValidator = mock(BlockBroadcastValidator.class);
    when(blockValidator.initiateBroadcastValidation(eq(nextBlock), eq(GOSSIP)))
        .thenReturn(blockBroadcastValidator);

    when(blockBroadcastValidator.getResult())
        .thenReturn(SafeFuture.completedFuture(BroadcastValidationResult.GOSSIP_FAILURE));

    assertThatBlockImportAndBroadcastValidationResults(nextBlock, GOSSIP)
        .isCompletedWithValueMatching(
            blockImportAndBroadcastValidationResults -> {
              assertThatSafeFuture(blockImportAndBroadcastValidationResults.blockImportResult())
                  .isCompletedWithValueMatching(
                      result ->
                          result
                              .getFailureReason()
                              .equals(FailureReason.FAILED_BROADCAST_VALIDATION));
              assertThatSafeFuture(
                      blockImportAndBroadcastValidationResults.broadcastValidationResult())
                  .isCompletedWithValue(BroadcastValidationResult.GOSSIP_FAILURE);
              return true;
            });
    assertThat(invalidBlockRoots).doesNotContainKeys(nextBlock.getRoot());
  }

  @Test
  void onValidateAndImportBlock_shouldLogSlowImport() {
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    // slot 1 - secondPerSlot 6

    // 1 second late
    final Optional<UInt64> arrivalTime = Optional.of(UInt64.valueOf(7000));
    // gossip validation time
    timeProvider.advanceTimeByMillis(7_500);

    when(blockValidator.validateGossip(any()))
        .thenAnswer(
            invocation -> {
              // advance to simulate processing time of 3000ms
              // we are now 4s into the slot (threshold for warning is 2)
              timeProvider.advanceTimeByMillis(3_000);
              return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
            });

    assertThat(blockManager.validateAndImportBlock(block, arrivalTime))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
    verify(eventLogger)
        .lateBlockImport(
            block.getRoot(),
            block.getSlot(),
            block.getProposerIndex(),
            ARRIVAL_EVENT_LABEL
                + " 1000ms, "
                + GOSSIP_VALIDATION_EVENT_LABEL
                + " +500ms, "
                + PRESTATE_RETRIEVED_EVENT_LABEL
                + " +3000ms, "
                + PROCESSED_EVENT_LABEL
                + " +0ms, "
                + DATA_AVAILABILITY_CHECKED_LABEL
                + " +0ms, "
                + EXECUTION_PAYLOAD_RESULT_RECEIVED_LABEL
                + " +0ms, "
                + BEGIN_IMPORTING_LABEL
                + " +0ms, "
                + TRANSACTION_PREPARED_EVENT_LABEL
                + " +0ms, "
                + TRANSACTION_COMMITTED_EVENT_LABEL
                + " +0ms, "
                + COMPLETED_EVENT_LABEL
                + " +0ms",
            "success");
  }

  @Test
  void onValidateAndImportBlock_shouldNotLogSlowImport() {
    final SignedBeaconBlock block =
        localChain.chainBuilder().generateBlockAtSlot(incrementSlot()).getBlock();
    // slot 1 - secondPerSlot 6

    // arrival time
    timeProvider.advanceTimeByMillis(7_000); // 1 second late

    when(blockValidator.validateGossip(any()))
        .thenAnswer(
            invocation -> {
              // advance to simulate processing time of 500ms
              // we are now 1.5s into the slot (threshold for warning is 2)
              timeProvider.advanceTimeByMillis(500);
              return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
            });

    assertThat(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
    verifyNoInteractions(eventLogger);
  }

  @Test
  void onDeneb_shouldStoreBlobSidecarsAlongWithBlock() {
    // If we start genesis with Deneb, 0 will be earliestBlobSidecarSlot, so started on epoch 1
    setupWithSpec(
        TestSpecFactory.createMinimalWithDenebForkEpoch(
            UInt64.valueOf(1), builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final UInt64 slotsPerEpoch = UInt64.valueOf(spec.slotsPerEpoch(UInt64.ZERO));
    incrementSlotTo(slotsPerEpoch);

    // Import block 1 with blobSidecars
    final SignedBlockAndState signedBlockAndState1 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(currentSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars1 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState1.getRoot());
    assertThatNothingStoredForSlotRoot(signedBlockAndState1.getSlotAndBlockRoot());
    assertThat(blobSidecars1).isNotEmpty();
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValueMatching(Optional::isEmpty);

    final SignedBeaconBlock block1 = signedBlockAndState1.getBlock();
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker1 =
        createAvailabilityCheckerWithValidBlobSidecars(block1, blobSidecars1);

    assertThatBlockImport(block1).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker1).getAndLogAvailabilityCheckResult(any());
    assertThatStored(block1.getMessage(), blobSidecars1);
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValue(Optional.of(signedBlockAndState1.getSlot()));

    // Import block 2 with blobSidecars
    final SignedBlockAndState signedBlockAndState2 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(
                incrementSlot(), BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars2 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState2.getRoot());
    assertThat(signedBlockAndState2.getSlot()).isEqualTo(signedBlockAndState1.getSlot().plus(1));
    assertThat(blobSidecars2).isNotEmpty();
    assertThatNothingStoredForSlotRoot(signedBlockAndState2.getSlotAndBlockRoot());

    final SignedBeaconBlock block2 = signedBlockAndState2.getBlock();
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker2 =
        createAvailabilityCheckerWithValidBlobSidecars(block2, blobSidecars2);

    assertThatBlockImport(block2).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker2).getAndLogAvailabilityCheckResult(any());
    assertThatStored(block2.getMessage(), blobSidecars2);
    // Have not changed
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValue(Optional.of(signedBlockAndState1.getSlot()));

    // Import block 3 with empty blobSidecars
    final SignedBlockAndState signedBlockAndState3 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(
                incrementSlot(), BlockOptions.create().setBlobSidecars(Collections.emptyList()));
    final List<BlobSidecar> blobSidecars3 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState3.getRoot());
    assertThat(signedBlockAndState3.getSlot()).isEqualTo(signedBlockAndState2.getSlot().plus(1));
    assertThat(blobSidecars3).isEmpty();
    assertThatNothingStoredForSlotRoot(signedBlockAndState3.getSlotAndBlockRoot());

    final SignedBeaconBlock block3 = signedBlockAndState3.getBlock();
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker3 =
        createAvailabilityCheckerWithValidBlobSidecars(block3, blobSidecars3);

    assertThatBlockImport(block3).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker3).getAndLogAvailabilityCheckResult(any());
    // Have not changed
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValue(Optional.of(signedBlockAndState1.getSlot()));
  }

  @Test
  void onDeneb_shouldStoreEarliestBlobSidecarSlotCorrectlyWhenItsDenebGenesis() {
    currentSlot = currentSlot.plus(10);
    localChain.chainUpdater().setCurrentSlot(currentSlot);
    pendingBlockPool.onSlot(currentSlot);
    blockManager.onSlot(currentSlot);
    final SignedBlockAndState signedBlockAndState1 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(currentSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars1 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState1.getRoot());
    assertThat(blobSidecars1).isNotEmpty();

    final SignedBeaconBlock block1 = signedBlockAndState1.getBlock();
    assertThat(block1.getSlot()).isEqualTo(UInt64.valueOf(10));
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker1 =
        createAvailabilityCheckerWithValidBlobSidecars(block1, blobSidecars1);

    assertThatBlockImport(block1).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker1).getAndLogAvailabilityCheckResult(any());
    assertThatStored(block1.getMessage(), blobSidecars1);
    // Should be 0, if Genesis is Deneb
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValue(Optional.of(UInt64.valueOf(0)));
  }

  @Test
  void onDeneb_shouldStoreEarliestBlobSidecarSlotCorrectlyWhenThereIsGap() {
    setupWithSpec(
        TestSpecFactory.createMinimalWithDenebForkEpoch(
            UInt64.valueOf(1), builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final UInt64 slotsPerEpoch = UInt64.valueOf(spec.slotsPerEpoch(UInt64.ZERO));

    currentSlot = currentSlot.plus(slotsPerEpoch.plus(2));
    localChain.chainUpdater().setCurrentSlot(currentSlot);
    pendingBlockPool.onSlot(currentSlot);
    blockManager.onSlot(currentSlot);
    final SignedBlockAndState signedBlockAndState1 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(currentSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars1 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState1.getRoot());
    assertThat(blobSidecars1).isNotEmpty();

    final SignedBeaconBlock block1 = signedBlockAndState1.getBlock();
    assertThat(block1.getSlot()).isEqualTo(UInt64.valueOf(10));
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker1 =
        createAvailabilityCheckerWithValidBlobSidecars(block1, blobSidecars1);

    assertThatBlockImport(block1).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker1).getAndLogAvailabilityCheckResult(any());
    assertThatStored(block1.getMessage(), blobSidecars1);
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValue(Optional.of(slotsPerEpoch));
  }

  @Test
  void onDeneb_shouldStoreBlockWhenBlobSidecarsNotRequired() {
    // If we start genesis with Deneb, 0 will be earliestBlobSidecarSlot, so started on epoch 1
    setupWithSpec(
        TestSpecFactory.createMinimalWithDenebForkEpoch(
            UInt64.valueOf(1), builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final UInt64 slotsPerEpoch = UInt64.valueOf(spec.slotsPerEpoch(UInt64.ZERO));
    incrementSlotTo(slotsPerEpoch);

    final SignedBlockAndState signedBlockAndState1 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(currentSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars1 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState1.getRoot());
    assertThatNothingStoredForSlotRoot(signedBlockAndState1.getSlotAndBlockRoot());
    assertThat(blobSidecars1).isNotEmpty();
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValueMatching(Optional::isEmpty);

    final SignedBeaconBlock block1 = signedBlockAndState1.getBlock();
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker1 =
        createAvailabilityCheckerWithNotRequiredBlobSidecars(block1);

    assertThatBlockImport(block1).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
    verify(blobSidecarsAvailabilityChecker1).getAndLogAvailabilityCheckResult(any());
    assertThat(localRecentChainData.retrieveBlockByRoot(block1.getRoot()))
        .isCompletedWithValue(Optional.of(block1.getMessage()));
    assertThat(localRecentChainData.getBlobSidecars(block1.getSlotAndBlockRoot())).isEmpty();
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValueMatching(Optional::isEmpty);
  }

  @Test
  void onDeneb_shouldNotStoreBlockWhenBlobSidecarsIsNotAvailable() {
    // If we start genesis with Deneb, 0 will be earliestBlobSidecarSlot, so started on epoch 1
    setupWithSpec(
        TestSpecFactory.createMinimalWithDenebForkEpoch(
            UInt64.valueOf(1), builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final UInt64 slotsPerEpoch = UInt64.valueOf(spec.slotsPerEpoch(UInt64.ZERO));
    incrementSlotTo(slotsPerEpoch);

    final SignedBlockAndState signedBlockAndState1 =
        localChain
            .chainBuilder()
            .generateBlockAtSlot(currentSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    final List<BlobSidecar> blobSidecars1 =
        localChain.chainBuilder().getBlobSidecars(signedBlockAndState1.getRoot());
    assertThatNothingStoredForSlotRoot(signedBlockAndState1.getSlotAndBlockRoot());
    assertThat(blobSidecars1).isNotEmpty();
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValueMatching(Optional::isEmpty);

    final SignedBeaconBlock block1 = signedBlockAndState1.getBlock();
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker1 =
        createAvailabilityCheckerWithNotAvailableBlobSidecars(block1);

    assertThatBlockImport(block1)
        .isCompletedWithValueMatching(
            cause -> cause.getFailureReason().equals(FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE));
    verify(blobSidecarsAvailabilityChecker1).getAndLogAvailabilityCheckResult(any());
    assertThat(localRecentChainData.retrieveBlockByRoot(block1.getRoot()))
        .isCompletedWithValue(Optional.empty());
    assertThat(localRecentChainData.getBlobSidecars(block1.getSlotAndBlockRoot())).isEmpty();
    assertThat(localRecentChainData.retrieveEarliestBlobSidecarSlot())
        .isCompletedWithValueMatching(Optional::isEmpty);
    assertThat(invalidBlockRoots).doesNotContainKeys(block1.getRoot());
  }

  private AvailabilityChecker<BlobSidecar> createAvailabilityCheckerWithValidBlobSidecars(
      final SignedBeaconBlock block, final List<BlobSidecar> blobSidecars) {
    reset(blobSidecarManager);
    @SuppressWarnings("unchecked")
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker =
        mock(AvailabilityChecker.class);
    when(blobSidecarManager.createAvailabilityChecker(eq(block)))
        .thenReturn(blobSidecarsAvailabilityChecker);
    final SafeFuture<DataAndValidationResult<BlobSidecar>> result =
        SafeFuture.completedFuture(DataAndValidationResult.validResult(blobSidecars));
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAvailabilityCheckResult();
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
    return blobSidecarsAvailabilityChecker;
  }

  private AvailabilityChecker<BlobSidecar> createAvailabilityCheckerWithNotRequiredBlobSidecars(
      final SignedBeaconBlock block) {
    reset(blobSidecarManager);
    @SuppressWarnings("unchecked")
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker =
        mock(AvailabilityChecker.class);
    when(blobSidecarManager.createAvailabilityChecker(eq(block)))
        .thenReturn(blobSidecarsAvailabilityChecker);
    final SafeFuture<DataAndValidationResult<BlobSidecar>> result =
        DataAndValidationResult.notRequiredResultFuture();
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAvailabilityCheckResult();
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
    return blobSidecarsAvailabilityChecker;
  }

  private AvailabilityChecker<BlobSidecar> createAvailabilityCheckerWithNotAvailableBlobSidecars(
      final SignedBeaconBlock block) {
    reset(blobSidecarManager);
    @SuppressWarnings("unchecked")
    final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker =
        mock(AvailabilityChecker.class);
    when(blobSidecarManager.createAvailabilityChecker(eq(block)))
        .thenReturn(blobSidecarsAvailabilityChecker);
    final SafeFuture<DataAndValidationResult<BlobSidecar>> result =
        SafeFuture.completedFuture(DataAndValidationResult.notAvailable());
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAvailabilityCheckResult();
    doReturn(result).when(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
    return blobSidecarsAvailabilityChecker;
  }

  private void assertThatStored(
      final BeaconBlock beaconBlock, final List<BlobSidecar> blobSidecars) {
    assertThat(localRecentChainData.retrieveBlockByRoot(beaconBlock.getRoot()))
        .isCompletedWithValue(Optional.of(beaconBlock));
    assertThat(localRecentChainData.getBlobSidecars(beaconBlock.getSlotAndBlockRoot()))
        .contains(blobSidecars);
  }

  private void assertThatNothingStoredForSlotRoot(final SlotAndBlockRoot slotAndBlockRoot) {
    assertThat(localRecentChainData.retrieveBlockByRoot(slotAndBlockRoot.getBlockRoot()))
        .isCompletedWithValueMatching(Optional::isEmpty);
    assertThat(localRecentChainData.getBlobSidecars(slotAndBlockRoot)).isEmpty();
  }

  private void assertImportBlockWithResult(
      final SignedBeaconBlock block, final FailureReason failureReason) {
    assertThatBlockImport(block)
        .isCompletedWithValueMatching(result -> result.getFailureReason().equals(failureReason));
  }

  private void assertImportBlockWithResult(
      final SignedBeaconBlock block, final BlockImportResult importResult) {
    assertThatBlockImport(block)
        .isCompletedWithValueMatching(result -> result.equals(importResult));
  }

  private void assertValidateAndImportBlockRejectWithoutValidation(final SignedBeaconBlock block) {
    assertThat(blockManager.validateAndImportBlock(block, Optional.empty()))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
    verify(blockValidator, never()).validateGossip(eq(block));
    verify(blockEventsListenerRouter).removeAllForBlock(block.getSlotAndBlockRoot());
  }

  /** A block manager with real gossip validation, where {@link #blockManager}'s is a mock. */
  private BlockManager createBlockManagerWithRealGossipValidation() {
    final BlockGossipValidator blockGossipValidator =
        new BlockGossipValidator(
            spec,
            new GossipValidationHelper(
                spec,
                storeTimeProvider(localRecentChainData),
                localRecentChainData,
                new StubMetricsSystem()),
            receivedBlockEventsChannelPublisher);
    return new BlockManager(
        localRecentChainData,
        blockImporter,
        blockEventsListenerRouter,
        () -> executionPayloadEventsListener,
        pendingBlockPool,
        futureBlocks,
        invalidBlockRoots,
        new BlockValidator(blockGossipValidator),
        timeProvider,
        eventLogger,
        Optional.empty());
  }

  private SignedBeaconBlock unsignedBlock(
      final UInt64 slot, final UInt64 proposerIndex, final Bytes32 parentRoot) {
    return SignedBeaconBlock.create(
        spec,
        new BeaconBlock(
            spec.atSlot(slot).getSchemaDefinitions().getBeaconBlockSchema(),
            slot,
            proposerIndex,
            parentRoot,
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBeaconBlockBody(slot)),
        BLSSignature.empty());
  }

  /**
   * Returns the block as a spy, so that {@link #assertBlockRootWasNotComputed} can tell whether its
   * root was computed.
   */
  private static SignedBeaconBlock trackingBlockRoot(final SignedBeaconBlock block) {
    final BeaconBlock message = spy(block.getMessage());
    final SignedBeaconBlock trackedBlock = spy(block);
    doReturn(message).when(trackedBlock).getMessage();
    return trackedBlock;
  }

  private static void assertBlockRootWasNotComputed(final SignedBeaconBlock trackedBlock) {
    final BeaconBlock message = trackedBlock.getMessage();
    verify(trackedBlock, never()).getRoot();
    verify(message, never()).getRoot();
    verify(message, never()).hashTreeRoot();
  }

  private void assertImportBlockSuccessfully(final SignedBeaconBlock block) {
    assertThatBlockImport(block).isCompletedWithValueMatching(BlockImportResult::isSuccessful);
  }

  private long futureBlocksResultCount(final String result) {
    return futureBlocksMetricsSystem.getLabelledCounterValue(
        TekuMetricCategory.BEACON, "future_blocks_total", result);
  }

  private void incrementSlotTo(final UInt64 toSlotInclusive) {
    assertThat(toSlotInclusive.isGreaterThanOrEqualTo(currentSlot)).isTrue();
    while (toSlotInclusive.isGreaterThan(currentSlot)) {
      incrementSlot();
    }
  }

  private UInt64 incrementSlot() {
    currentSlot = currentSlot.plus(UInt64.ONE);
    localChain.chainUpdater().setCurrentSlot(currentSlot);
    pendingBlockPool.onSlot(currentSlot);
    blockManager.onSlot(currentSlot);
    return currentSlot;
  }

  private UInt64 setTimeIntoSlot(final UInt64 slot, final long millisIntoSlot) {
    final UInt64 timeMillis =
        spec.computeTimeMillisAtSlot(slot, localRecentChainData.getGenesisTimeMillis())
            .plus(millisIntoSlot);
    localChain.chainUpdater().setTimeMillis(timeMillis);
    return timeMillis;
  }

  private BlockManager setupBlockManagerWithMockRecentChainData(
      final RecentChainData localRecentChainData, final boolean isChainHeadOptimistic) {
    when(localRecentChainData.isChainHeadOptimistic()).thenReturn(isChainHeadOptimistic);
    return new BlockManager(
        localRecentChainData,
        blockImporter,
        blockEventsListenerRouter,
        () -> executionPayloadEventsListener,
        pendingBlockPool,
        futureBlocks,
        invalidBlockRoots,
        blockValidator,
        timeProvider,
        eventLogger,
        Optional.empty());
  }

  private SafeFutureAssert<BlockImportResult> assertThatBlockImport(final SignedBeaconBlock block) {
    return assertThatSafeFuture(
        blockManager
            .importBlock(block)
            .thenCompose(BlockImportAndBroadcastValidationResults::blockImportResult));
  }

  private SafeFutureAssert<BlockImportAndBroadcastValidationResults>
      assertThatBlockImportAndBroadcastValidationResults(
          final SignedBeaconBlock block, final BroadcastValidationLevel broadcastValidationLevel) {
    return assertThatSafeFuture(blockManager.importBlock(block, broadcastValidationLevel));
  }

  private void safeJoinBlockImport(final SignedBeaconBlock block) {
    try {
      blockManager
          .importBlock(block)
          .thenCompose(BlockImportAndBroadcastValidationResults::blockImportResult)
          .get(5, TimeUnit.SECONDS);
    } catch (final InterruptedException | ExecutionException | TimeoutException e) {
      throw new RuntimeException(e);
    }
  }
}
