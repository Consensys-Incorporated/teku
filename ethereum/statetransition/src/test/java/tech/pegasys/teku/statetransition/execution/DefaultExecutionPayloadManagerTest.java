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

package tech.pegasys.teku.statetransition.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;
import static tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY;
import static tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL;
import static tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus.PAYLOAD_STATUS_PENDING;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.SAVE_FOR_FUTURE;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.reject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadManager.ValidateAndImportResult;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadGossipValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.store.UpdatableStore;

class DefaultExecutionPayloadManagerTest {

  private static final int MAX_PENDING_EXECUTION_PAYLOADS = 4;

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(timeProvider);

  private final ExecutionPayloadGossipValidator executionPayloadGossipValidator =
      mock(ExecutionPayloadGossipValidator.class);
  private final ForkChoice forkChoice = mock(ForkChoice.class);
  private final ExecutionLayerChannel executionLayer = mock(ExecutionLayerChannel.class);
  private final ReceivedExecutionPayloadEventsChannel
      receivedExecutionPayloadEventsChannelPublisher =
          mock(ReceivedExecutionPayloadEventsChannel.class);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final Set<Bytes32> blockRootsWithInvalidExecutionPayload = new HashSet<>();
  private final UpdatableStore store = mock(UpdatableStore.class);

  private final DefaultExecutionPayloadManager executionPayloadManager =
      new DefaultExecutionPayloadManager(
          spec,
          timeProvider,
          asyncRunner,
          executionPayloadGossipValidator,
          forkChoice,
          executionLayer,
          receivedExecutionPayloadEventsChannelPublisher,
          recentChainData,
          new PoolFactory(new StubMetricsSystem())
              .createPendingPoolForExecutionPayloads(spec, MAX_PENDING_EXECUTION_PAYLOADS),
          blockRootsWithInvalidExecutionPayload);

  private final SignedExecutionPayloadEnvelope signedExecutionPayload =
      dataStructureUtil.randomSignedExecutionPayloadEnvelope(42);

  @BeforeEach
  void setUp() {
    when(recentChainData.getGenesisTimeMillis()).thenReturn(UInt64.ZERO);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getTimeInMillis()).thenReturn(UInt64.ZERO);
    executionPayloadManager.onSlot(UInt64.valueOf(42));
  }

  @Test
  public void isExecutionPayloadImportedOrImporting_shouldBeTrueWhenForkChoiceHasFullNode() {
    final Bytes32 beaconBlockRoot = dataStructureUtil.randomBytes32();
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy = mock(ReadOnlyForkChoiceStrategy.class);
    when(forkChoiceStrategy.contains(ForkChoiceNode.createFull(beaconBlockRoot))).thenReturn(true);
    when(recentChainData.getForkChoiceStrategy()).thenReturn(Optional.of(forkChoiceStrategy));

    assertThat(executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot))
        .isTrue();
  }

  @Test
  public void getParentExecutionRequests_shouldReturnImportedRequestsForFullParent() {
    final UInt64 slot = UInt64.valueOf(42);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final SignedBlindedExecutionPayloadEnvelope parentExecutionPayload =
        dataStructureUtil.randomSignedBlindedExecutionPayloadEnvelope(slot.longValue());
    when(recentChainData.retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot))
        .thenReturn(completedFuture(Optional.of(parentExecutionPayload)));

    final SafeFuture<ExecutionRequests> result =
        executionPayloadManager.getParentExecutionRequestsForBlock(
            slot, parentRoot, PAYLOAD_STATUS_FULL);

    assertThat(result).isCompletedWithValue(parentExecutionPayload.getExecutionRequests());
    verify(recentChainData).retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot);
  }

  @Test
  public void getParentExecutionRequestsForBlock_shouldReturnDefaultRequestsForNonFullParent() {
    final UInt64 slot = UInt64.valueOf(42);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final ExecutionRequests defaultExecutionRequests = defaultExecutionRequests(slot);

    assertThat(
            executionPayloadManager.getParentExecutionRequestsForBlock(
                slot, parentRoot, PAYLOAD_STATUS_EMPTY))
        .isCompletedWithValue(defaultExecutionRequests);
    assertThat(
            executionPayloadManager.getParentExecutionRequestsForBlock(
                slot, parentRoot, PAYLOAD_STATUS_PENDING))
        .isCompletedWithValue(defaultExecutionRequests);
    verify(recentChainData, never()).retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot);
  }

  @Test
  public void getParentExecutionRequestsForBlock_shouldThrowForFullParentWhenPayloadIsMissing() {
    final UInt64 slot = UInt64.valueOf(42);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot))
        .thenReturn(completedFuture(Optional.empty()));

    final SafeFuture<ExecutionRequests> result =
        executionPayloadManager.getParentExecutionRequestsForBlock(
            slot, parentRoot, PAYLOAD_STATUS_FULL);

    SafeFutureAssert.assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(IllegalStateException.class)
        .hasMessageContaining(parentRoot.toString())
        .hasMessageContaining(slot.toString());
    verify(recentChainData).retrieveSignedBlindedExecutionPayloadByBlockRoot(parentRoot);
  }

  @Test
  public void shouldValidateAndImport() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(signedExecutionPayload);

    try (final LogCaptor logCaptor = LogCaptor.forClass(DefaultExecutionPayloadManager.class)) {
      asyncRunner.executeDueActions();
      logCaptor.assertDebugLog("Successfully imported execution payload");
    }

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldUseLiveClockForGossipPayloadDeadlineWhenStoreClockIsStale() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).plus(1));

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(signedExecutionPayload);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadNotSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldUseLiveClockForBroadcastPayloadDeadlineWhenStoreClockIsStale() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).plus(1));

    final SafeFuture<ValidateAndImportResult> resultFuture =
        executionPayloadManager.validateAndImportExecutionPayloadForBroadcast(
            signedExecutionPayload, Optional.empty());
    asyncRunner.executeDueActions();

    assertThat(resultFuture)
        .isCompletedWithValueMatching(result -> result.validationResult().isAccept());
    assertExecutionPayloadNotSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldCaptureGossipReceiptTimeBeforeAsyncValidation() {
    final SafeFuture<InternalValidationResult> validationResult = new SafeFuture<>();
    when(executionPayloadGossipValidator.validate(signedExecutionPayload, Optional.empty()))
        .thenReturn(validationResult);
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).minus(1));

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(2);
    validationResult.complete(ACCEPT);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldCaptureBroadcastReceiptTimeBeforeAsyncValidation() {
    final SafeFuture<InternalValidationResult> validationResult = new SafeFuture<>();
    when(executionPayloadGossipValidator.validate(signedExecutionPayload, Optional.empty()))
        .thenReturn(validationResult);
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).minus(1));

    final SafeFuture<ValidateAndImportResult> resultFuture =
        executionPayloadManager.validateAndImportExecutionPayloadForBroadcast(
            signedExecutionPayload, Optional.empty());
    timeProvider.advanceTimeByMillis(2);
    validationResult.complete(ACCEPT);
    asyncRunner.executeDueActions();

    assertThat(resultFuture)
        .isCompletedWithValueMatching(result -> result.validationResult().isAccept());
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldPreserveSuppliedArrivalTimestampWhenLiveClockHasPassedDeadline() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).plus(1));

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(
            signedExecutionPayload, payloadDueDeadlineMillis(signedExecutionPayload).minus(1));
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldNotMarkExecutionPayloadSeenBeforeDeadlineWhenReceivedAfterTheDeadline() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(
            signedExecutionPayload, payloadDueDeadlineMillis(signedExecutionPayload).plus(1));

    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadNotSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldNotImportIfValidationFails() {
    final InternalValidationResult rejectedResult = reject("oopsy");
    givenValidationResult(signedExecutionPayload, rejectedResult);

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(signedExecutionPayload);

    asyncRunner.executeDueActions();

    verifyNoInteractions(forkChoice);
    assertThat(resultFuture).isCompletedWithValue(rejectedResult);
  }

  @Test
  public void shouldHandleInternalErrorsWhileImporting() {
    givenValidationResult(signedExecutionPayload, ACCEPT);
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenThrow(new IllegalStateException("oopsy"));

    final SafeFuture<InternalValidationResult> resultFuture =
        validateAndImport(signedExecutionPayload);

    try (final LogCaptor logCaptor = LogCaptor.forClass(DefaultExecutionPayloadManager.class)) {
      asyncRunner.executeDueActions();
      logCaptor.assertErrorLog("Internal error while importing execution payload");
    }

    assertThat(resultFuture).isCompletedWithValue(ACCEPT);
  }

  @Test
  public void shouldPreferPendingExecutionPayloadReceivedBeforeDeadlineOverEarlierLatePayload() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope lateExecutionPayload =
        signedExecutionPayloadForBlock(block);
    final SignedExecutionPayloadEnvelope earlyExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(lateExecutionPayload, SAVE_FOR_FUTURE);
    givenValidationResult(earlyExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> lateResult =
        validateAndImport(
            lateExecutionPayload, payloadDueDeadlineMillis(lateExecutionPayload).plus(1));
    final SafeFuture<InternalValidationResult> earlyResult =
        validateAndImport(earlyExecutionPayload, UInt64.ZERO);

    // the late payload is no longer kept, so gossip can ignore it
    assertThat(lateResult).isCompletedWithValue(SAVE_FOR_FUTURE);
    assertThat(earlyResult).isNotDone();

    givenValidationResult(earlyExecutionPayload, ACCEPT);
    givenSuccessfulImport(earlyExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(earlyExecutionPayload, false);
    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(earlyExecutionPayload), eq(executionLayer), any());
    verify(forkChoice, never())
        .onExecutionPayloadEnvelope(eq(lateExecutionPayload), eq(executionLayer), any());
    // gossip forwards it, as its held result is accepted
    assertThat(earlyResult).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(earlyExecutionPayload);
  }

  @Test
  public void shouldNotReplacePendingExecutionPayloadReceivedBeforeDeadlineWithLatePayload() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope earlyExecutionPayload =
        signedExecutionPayloadForBlock(block);
    final SignedExecutionPayloadEnvelope lateExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(earlyExecutionPayload, SAVE_FOR_FUTURE);
    givenValidationResult(lateExecutionPayload, SAVE_FOR_FUTURE);

    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(earlyExecutionPayload).minus(1));
    final SafeFuture<InternalValidationResult> earlyResult =
        validateAndImport(earlyExecutionPayload);
    assertThat(earlyResult).isNotDone();
    timeProvider.advanceTimeByMillis(2);
    assertThat(validateAndImport(lateExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);

    givenValidationResult(earlyExecutionPayload, ACCEPT);
    givenSuccessfulImport(earlyExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(earlyExecutionPayload, false);
    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(earlyExecutionPayload), eq(executionLayer), any());
    verify(forkChoice, never())
        .onExecutionPayloadEnvelope(eq(lateExecutionPayload), eq(executionLayer), any());
    // gossip forwards it, as its held result is accepted
    assertThat(earlyResult).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(earlyExecutionPayload);
  }

  @Test
  public void shouldReplacePendingExecutionPayloadReceivedBeforeDeadlineWithLaterBeforeDeadline() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope firstExecutionPayload =
        signedExecutionPayloadForBlock(block);
    final SignedExecutionPayloadEnvelope secondExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(firstExecutionPayload, SAVE_FOR_FUTURE);
    givenValidationResult(secondExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> firstResult =
        validateAndImport(firstExecutionPayload, UInt64.ZERO);
    final SafeFuture<InternalValidationResult> secondResult =
        validateAndImport(secondExecutionPayload, UInt64.ONE);

    assertThat(firstResult).isCompletedWithValue(SAVE_FOR_FUTURE);
    assertThat(secondResult).isNotDone();

    givenValidationResult(firstExecutionPayload, reject("unexpected"));
    givenValidationResult(secondExecutionPayload, ACCEPT);
    givenSuccessfulImport(secondExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(secondExecutionPayload, false);
    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(secondExecutionPayload), eq(executionLayer), any());
    verify(forkChoice, never())
        .onExecutionPayloadEnvelope(eq(firstExecutionPayload), eq(executionLayer), any());
    // gossip forwards it, as its held result is accepted
    assertThat(secondResult).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(secondExecutionPayload);
  }

  @Test
  public void shouldProcessExecutionPayloadWhichHasBeenReceivedBeforeTheBlock() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).minus(1));
    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    assertThat(result).isNotDone();

    asyncRunner.executeDueActions();
    verifyNoInteractions(receivedExecutionPayloadEventsChannelPublisher);

    timeProvider.advanceTimeByMillis(2);
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    // gossip forwards it, as its held result is accepted
    assertThat(result).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldGiveHeldGossipResultTheRejectionOnceTheBlockIsImported() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    assertThat(result).isNotDone();

    final InternalValidationResult rejection = reject("Invalid envelope");
    givenValidationResult(signedExecutionPayload, rejection);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();

    assertThat(result).isCompletedWithValue(rejection);
    verify(forkChoice, never()).onExecutionPayloadEnvelope(any(), any(), any());
  }

  @Test
  public void shouldStopHoldingGossipResultAfterTheNextSlotButImportPayloadOnceItsBlockArrives() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    // held through the next slot
    executionPayloadManager.onSlot(UInt64.valueOf(43));
    assertThat(result).isNotDone();

    executionPayloadManager.onSlot(UInt64.valueOf(44));
    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);

    // still kept, so it is imported once its block arrives, without gossip forwarding it
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();
    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);
  }

  @Test
  public void shouldImportPayloadFromBeforeThePreviousSlotWithoutHoldingItsGossipResult() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(40);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    assertThat(validateAndImport(signedExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);

    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();
    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
  }

  @Test
  public void shouldIgnoreGossipPayloadFromASlotWhichIsNotKept() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);
    // further back than the pool keeps
    executionPayloadManager.onSlot(UInt64.valueOf(1000));

    assertThat(validateAndImport(signedExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);

    executionPayloadManager.onBlockImported(block, false);
    verify(executionPayloadGossipValidator, times(1))
        .validate(signedExecutionPayload, Optional.empty());
  }

  @Test
  public void shouldValidateAgainPayloadKeptJustAfterItsBlockWasImported() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    // the block is imported after it is checked for and before the envelope is kept, so
    // onBlockImported runs before there is anything to take
    when(recentChainData.containsBlock(block.getRoot())).thenReturn(false).thenReturn(true);
    when(executionPayloadGossipValidator.validate(signedExecutionPayload, Optional.empty()))
        .thenReturn(completedFuture(SAVE_FOR_FUTURE))
        .thenReturn(completedFuture(ACCEPT));
    givenSuccessfulImport(signedExecutionPayload);

    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    // gossip forwards it, as its held result is accepted
    assertThat(result).isCompletedWithValue(ACCEPT);
  }

  @Test
  public void shouldIgnoreHeldGossipPayloadEvictedToMakeRoomForAnother() {
    final SignedExecutionPayloadEnvelope oldestExecutionPayload =
        signedExecutionPayloadForBlock(dataStructureUtil.randomSignedBeaconBlock(41));
    givenValidationResult(oldestExecutionPayload, SAVE_FOR_FUTURE);
    final SafeFuture<InternalValidationResult> oldestResult =
        validateAndImport(oldestExecutionPayload);
    final List<SafeFuture<InternalValidationResult>> heldResults = new ArrayList<>();
    for (int i = 1; i < MAX_PENDING_EXECUTION_PAYLOADS; i++) {
      final SignedExecutionPayloadEnvelope executionPayload =
          signedExecutionPayloadForBlock(dataStructureUtil.randomSignedBeaconBlock(42));
      givenValidationResult(executionPayload, SAVE_FOR_FUTURE);
      heldResults.add(validateAndImport(executionPayload));
    }
    assertThat(oldestResult).isNotDone();

    final SignedExecutionPayloadEnvelope executionPayload =
        signedExecutionPayloadForBlock(dataStructureUtil.randomSignedBeaconBlock(42));
    givenValidationResult(executionPayload, SAVE_FOR_FUTURE);
    final SafeFuture<InternalValidationResult> result = validateAndImport(executionPayload);

    // the oldest envelope makes room, the others are still held
    assertThat(oldestResult).isCompletedWithValue(SAVE_FOR_FUTURE);
    assertThat(result).isNotDone();
    assertThat(heldResults).allSatisfy(heldResult -> assertThat(heldResult).isNotDone());
  }

  @Test
  public void shouldKeepPendingPayloadWhenItIsReceivedAgain() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> firstResult =
        validateAndImport(signedExecutionPayload);
    final SafeFuture<InternalValidationResult> secondResult =
        validateAndImport(signedExecutionPayload);

    // the same envelope is kept once, so gossip can ignore the second copy
    assertThat(firstResult).isNotDone();
    assertThat(secondResult).isCompletedWithValue(SAVE_FOR_FUTURE);

    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    assertThat(firstResult).isCompletedWithValue(ACCEPT);
  }

  @Test
  public void shouldNotKeepPayloadSubmittedForBroadcastBeforeItsBlock() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<ValidateAndImportResult> resultFuture =
        executionPayloadManager.validateAndImportExecutionPayloadForBroadcast(
            signedExecutionPayload, Optional.empty());
    assertThat(resultFuture)
        .isCompletedWithValueMatching(
            result ->
                result.validationResult().equals(SAVE_FOR_FUTURE)
                    && result.importResult().isEmpty());

    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();

    // its data column sidecars weren't published, so it is neither validated again nor imported
    verify(executionPayloadGossipValidator).validate(signedExecutionPayload, Optional.empty());
    verify(forkChoice, never()).onExecutionPayloadEnvelope(any(), any(), any());
  }

  @Test
  public void shouldPreserveReceiptTimeWhenBlockArrivesDuringValidation() {
    when(recentChainData.containsBlock(signedExecutionPayload.getBeaconBlockRoot()))
        .thenReturn(true);
    when(executionPayloadGossipValidator.validate(signedExecutionPayload, Optional.empty()))
        .thenReturn(completedFuture(SAVE_FOR_FUTURE))
        .thenReturn(completedFuture(ACCEPT));
    givenSuccessfulImport(signedExecutionPayload);
    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).minus(1));

    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    assertThat(result).isNotDone();
    timeProvider.advanceTimeByMillis(101);
    asyncRunner.executeDueActions();
    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    // gossip forwards it, as its held result is accepted
    assertThat(result).isCompletedWithValue(ACCEPT);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldIgnoreGossipPayloadWithoutRetryingWhenValidatingItAgainStillDefersIt() {
    when(recentChainData.containsBlock(signedExecutionPayload.getBeaconBlockRoot()))
        .thenReturn(true);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    assertThat(result).isNotDone();

    timeProvider.advanceTimeByMillis(100);
    asyncRunner.executeDueActions();

    // the block is imported, so a second deferral is final and it isn't validated again
    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);
    timeProvider.advanceTimeByMillis(1000);
    asyncRunner.executeDueActions();
    verify(executionPayloadGossipValidator, times(2))
        .validate(signedExecutionPayload, Optional.empty());
    verify(forkChoice, never()).onExecutionPayloadEnvelope(any(), any(), any());
  }

  @Test
  public void shouldLetGossipIgnoreHeldPayloadWhenValidatingItAgainFails() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);
    final SafeFuture<InternalValidationResult> result = validateAndImport(signedExecutionPayload);
    assertThat(result).isNotDone();

    when(executionPayloadGossipValidator.validate(signedExecutionPayload, Optional.empty()))
        .thenReturn(SafeFuture.failedFuture(new IllegalStateException("Validation failed")));
    executionPayloadManager.onBlockImported(block, false);

    // right away, as it is no longer kept
    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);
    verify(forkChoice, never()).onExecutionPayloadEnvelope(any(), any(), any());
  }

  @Test
  public void shouldCacheInvalidExecutionPayloadWhenImportFailsVerification() {
    final ExecutionPayloadImportResult failedImportResult =
        ExecutionPayloadImportResult.failedVerification(new RuntimeException("invalid"));
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(completedFuture(failedImportResult));

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, true);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(failedImportResult);
    assertThat(blockRootsWithInvalidExecutionPayload)
        .contains(signedExecutionPayload.getBeaconBlockRoot());
  }

  @Test
  public void shouldCacheInvalidExecutionPayloadWhenDataAvailabilityCheckIsInvalid() {
    final ExecutionPayloadImportResult failedImportResult =
        ExecutionPayloadImportResult.failedDataAvailabilityCheckInvalid(
            Optional.of(new RuntimeException("invalid")));
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(completedFuture(failedImportResult));

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, true);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(failedImportResult);
    assertThat(blockRootsWithInvalidExecutionPayload)
        .contains(signedExecutionPayload.getBeaconBlockRoot());
  }

  @Test
  public void shouldRecordPayloadReportedAvailableBeforeDeadlineAsSeen() {
    // a payload which did not arrive over gossip, for example one fetched by root, is recorded
    // when fork choice reports it available, which it only does once it verified the envelope
    final UInt64 beforeDeadline = payloadDueDeadlineMillis(signedExecutionPayload).minus(1);
    timeProvider.advanceTimeByMillis(beforeDeadline);
    when(store.getTimeInMillis()).thenReturn(beforeDeadline.plus(2));

    reportAvailableToForkChoicePublisher(signedExecutionPayload);

    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadAvailable(signedExecutionPayload);
  }

  @Test
  public void shouldNotRecordPayloadReportedAvailableAfterDeadlineAsSeen() {
    final UInt64 afterDeadline = payloadDueDeadlineMillis(signedExecutionPayload).plus(1);
    timeProvider.advanceTimeByMillis(afterDeadline);

    reportAvailableToForkChoicePublisher(signedExecutionPayload);

    assertExecutionPayloadNotSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldRecordPayloadSeenBeforeDeadlineEvenWhenCheckingItTookPastTheDeadline() {
    // the data availability check can take long enough to put an on time payload past its
    // deadline, so the time it arrived is what counts
    final UInt64 beforeDeadline = payloadDueDeadlineMillis(signedExecutionPayload).minus(1);
    final UInt64 afterDeadline = payloadDueDeadlineMillis(signedExecutionPayload).plus(1000);
    timeProvider.advanceTimeByMillis(beforeDeadline);

    reportAvailableToForkChoicePublisher(signedExecutionPayload, Optional.of(afterDeadline));

    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldNotRecordPayloadAsSeenBeforeForkChoiceReportsItAvailable() {
    // the envelope has not been verified at this point, so a forged one must not be recorded
    final UInt64 beforeDeadline = payloadDueDeadlineMillis(signedExecutionPayload).minus(1);
    timeProvider.advanceTimeByMillis(beforeDeadline);
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(new SafeFuture<>());

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isNotCompleted();
    assertExecutionPayloadNotSeenBeforeDeadline(signedExecutionPayload);
  }

  @Test
  public void shouldNotCacheInvalidExecutionPayloadWhenCommitmentNotVerified() {
    final ExecutionPayloadImportResult failedImportResult =
        ExecutionPayloadImportResult.failedVerification(new RuntimeException("invalid"));
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(completedFuture(failedImportResult));

    // Imports that did not verify the payload commitment (e.g. sync or RPC-by-root) must not poison
    // the invalid-payload cache, even when the import fails verification.
    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompletedWithValue(failedImportResult);
    assertThat(blockRootsWithInvalidExecutionPayload)
        .doesNotContain(signedExecutionPayload.getBeaconBlockRoot());
  }

  @Test
  public void shouldNotCacheInvalidExecutionPayloadWhenBroadcastValidationWasNotRequired() {
    // NOT_REQUIRED skips validation, so the envelope is not proven to be the committed payload
    final Optional<BroadcastValidationLevel> notRequired =
        Optional.of(BroadcastValidationLevel.NOT_REQUIRED);
    when(executionPayloadGossipValidator.validate(signedExecutionPayload, notRequired))
        .thenReturn(completedFuture(ACCEPT));
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(
            completedFuture(
                ExecutionPayloadImportResult.failedVerification(new RuntimeException("invalid"))));

    final SafeFuture<ValidateAndImportResult> resultFuture =
        executionPayloadManager.validateAndImportExecutionPayloadForBroadcast(
            signedExecutionPayload, notRequired);
    asyncRunner.executeDueActions();

    assertThat(resultFuture).isCompleted();
    assertThat(blockRootsWithInvalidExecutionPayload)
        .doesNotContain(signedExecutionPayload.getBeaconBlockRoot());
  }

  @Test
  public void shouldRemoveInvalidExecutionPayloadCacheEntryWhenPayloadIsImported() {
    blockRootsWithInvalidExecutionPayload.add(signedExecutionPayload.getBeaconBlockRoot());
    givenSuccessfulImport(signedExecutionPayload);

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    assertThat(resultFuture)
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);
    assertThat(blockRootsWithInvalidExecutionPayload)
        .doesNotContain(signedExecutionPayload.getBeaconBlockRoot());
  }

  @Test
  public void isExecutionPayloadImportedOrImporting_shouldBeTrueOnlyWhileImportIsInFlight() {
    final Bytes32 beaconBlockRoot = signedExecutionPayload.getBeaconBlockRoot();
    final SafeFuture<ExecutionPayloadImportResult> importResultFuture = new SafeFuture<>();
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(importResultFuture);

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    // no RPC fetch should be queued while the gossip import is still running
    assertThat(executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot))
        .isTrue();

    // a failed import releases the root so it can be fetched again
    importResultFuture.complete(
        ExecutionPayloadImportResult.failedVerification(new RuntimeException("invalid")));
    assertThat(resultFuture).isCompleted();
    assertThat(executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot))
        .isFalse();
  }

  @Test
  public void isExecutionPayloadImportedOrImporting_shouldStayTrueUntilEveryImportOfRootEnds() {
    final Bytes32 beaconBlockRoot = signedExecutionPayload.getBeaconBlockRoot();
    final SafeFuture<ExecutionPayloadImportResult> firstImport = new SafeFuture<>();
    final SafeFuture<ExecutionPayloadImportResult> secondImport = new SafeFuture<>();
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(firstImport)
        .thenReturn(secondImport);

    final SafeFuture<ExecutionPayloadImportResult> firstResult =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    final SafeFuture<ExecutionPayloadImportResult> secondResult =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    // both imports fail, so no FULL fork choice node can stand in for the in-flight tracking
    final ExecutionPayloadImportResult failure =
        ExecutionPayloadImportResult.failedVerification(new RuntimeException("invalid"));
    firstImport.complete(failure);
    assertThat(firstResult).isCompleted();
    assertThat(executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot))
        .isTrue();

    secondImport.complete(failure);
    assertThat(secondResult).isCompleted();
    assertThat(executionPayloadManager.isExecutionPayloadImportedOrImporting(beaconBlockRoot))
        .isFalse();
  }

  @Test
  public void shouldNotifyFailedImportOnceNoImportOfTheRootIsInFlight() {
    final Bytes32 beaconBlockRoot = signedExecutionPayload.getBeaconBlockRoot();
    final List<Bytes32> failedImports = new ArrayList<>();
    executionPayloadManager.subscribeFailedPayloadImport(failedImports::add);
    final SafeFuture<ExecutionPayloadImportResult> firstImport = new SafeFuture<>();
    final SafeFuture<ExecutionPayloadImportResult> secondImport = new SafeFuture<>();
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(firstImport)
        .thenReturn(secondImport);

    executionPayloadManager
        .importExecutionPayload(signedExecutionPayload, false)
        .finishStackTrace();
    executionPayloadManager
        .importExecutionPayload(signedExecutionPayload, false)
        .finishStackTrace();
    asyncRunner.executeDueActions();

    // a data availability timeout is only logged, so nothing else would retry this payload
    final ExecutionPayloadImportResult failure =
        ExecutionPayloadImportResult.failedDataAvailabilityCheckNotAvailable(Optional.empty());
    firstImport.complete(failure);
    // the fetch gate is still closed by the second import
    assertThat(failedImports).isEmpty();

    secondImport.complete(failure);
    assertThat(failedImports).containsExactly(beaconBlockRoot);
  }

  @Test
  public void shouldNotNotifyFailedImportWhenPayloadIsImported() {
    final List<Bytes32> failedImports = new ArrayList<>();
    executionPayloadManager.subscribeFailedPayloadImport(failedImports::add);
    givenSuccessfulImport(signedExecutionPayload);

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(signedExecutionPayload, false);
    asyncRunner.executeDueActions();

    assertThat(resultFuture)
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);
    assertThat(failedImports).isEmpty();
  }

  private void givenValidationResult(
      final SignedExecutionPayloadEnvelope executionPayload,
      final InternalValidationResult validationResult) {
    when(executionPayloadGossipValidator.validate(executionPayload, Optional.empty()))
        .thenReturn(completedFuture(validationResult));
  }

  private void givenSuccessfulImport(final SignedExecutionPayloadEnvelope executionPayload) {
    when(forkChoice.onExecutionPayloadEnvelope(eq(executionPayload), eq(executionLayer), any()))
        .thenReturn(completedFuture(ExecutionPayloadImportResult.successful(executionPayload)));
  }

  private SafeFuture<InternalValidationResult> validateAndImport(
      final SignedExecutionPayloadEnvelope executionPayload) {
    return executionPayloadManager.validateAndImportExecutionPayload(executionPayload);
  }

  private SafeFuture<InternalValidationResult> validateAndImport(
      final SignedExecutionPayloadEnvelope executionPayload, final UInt64 arrivalTimestamp) {
    return executionPayloadManager.validateAndImportExecutionPayload(
        executionPayload, Optional.of(arrivalTimestamp));
  }

  /** Runs the import and hands the publisher fork choice was given the availability report. */
  private void reportAvailableToForkChoicePublisher(
      final SignedExecutionPayloadEnvelope executionPayload) {
    reportAvailableToForkChoicePublisher(executionPayload, Optional.empty());
  }

  /**
   * Runs the import and hands the publisher fork choice was given the availability report, moving
   * the live clock on before async processing when a time is supplied.
   */
  private void reportAvailableToForkChoicePublisher(
      final SignedExecutionPayloadEnvelope executionPayload,
      final Optional<UInt64> timeWhenAvailable) {
    final ArgumentCaptor<Optional<ReceivedExecutionPayloadEventsChannel>> publisherCaptor =
        ArgumentCaptor.captor();
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(executionPayload), eq(executionLayer), publisherCaptor.capture()))
        .thenReturn(completedFuture(ExecutionPayloadImportResult.successful(executionPayload)));

    final SafeFuture<ExecutionPayloadImportResult> resultFuture =
        executionPayloadManager.importExecutionPayload(executionPayload, false);
    timeWhenAvailable.ifPresent(
        time -> timeProvider.advanceTimeByMillis(time.minus(timeProvider.getTimeInMillis())));
    asyncRunner.executeDueActions();
    assertThat(resultFuture).isCompleted();

    publisherCaptor.getValue().orElseThrow().onExecutionPayloadAvailable(executionPayload);
  }

  private UInt64 payloadDueDeadlineMillis(final SignedExecutionPayloadEnvelope executionPayload) {
    final UInt64 slot = executionPayload.getSlot();
    return spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis())
        .plus(spec.getPayloadDueMillis(slot).orElseThrow());
  }

  private SignedExecutionPayloadEnvelope signedExecutionPayloadForBlock(
      final SignedBeaconBlock block) {
    return dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(block);
  }

  private ExecutionRequests defaultExecutionRequests(final UInt64 slot) {
    return SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions())
        .getExecutionRequestsSchema()
        .getDefault();
  }

  private void assertExecutionPayloadSeenBeforeDeadline(
      final SignedExecutionPayloadEnvelope executionPayload) {
    assertThat(
            executionPayloadManager.isExecutionPayloadSeenBeforeDeadline(
                executionPayload.getBeaconBlockRoot()))
        .isTrue();
  }

  private void assertExecutionPayloadNotSeenBeforeDeadline(
      final SignedExecutionPayloadEnvelope executionPayload) {
    assertThat(
            executionPayloadManager.isExecutionPayloadSeenBeforeDeadline(
                executionPayload.getBeaconBlockRoot()))
        .isFalse();
  }
}
