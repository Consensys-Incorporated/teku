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
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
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
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadGossipValidator;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.store.UpdatableStore;

class DefaultExecutionPayloadManagerTest {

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

  private Optional<SignedExecutionPayloadEnvelope> publishedExecutionPayload = Optional.empty();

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
          blockRootsWithInvalidExecutionPayload,
          executionPayload -> {
            publishedExecutionPayload = Optional.of(executionPayload);
            return SafeFuture.COMPLETE;
          });

  private final SignedExecutionPayloadEnvelope signedExecutionPayload =
      dataStructureUtil.randomSignedExecutionPayloadEnvelope(42);

  @BeforeEach
  void setUp() {
    when(recentChainData.getGenesisTimeMillis()).thenReturn(UInt64.ZERO);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getTimeInMillis()).thenReturn(UInt64.ZERO);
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
  public void shouldNotReplacePendingExecutionPayloadReceivedBeforeDeadlineWithLatePayload() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope earlyExecutionPayload =
        signedExecutionPayloadForBlock(block);
    final SignedExecutionPayloadEnvelope lateExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(earlyExecutionPayload, SAVE_FOR_FUTURE);
    givenValidationResult(lateExecutionPayload, SAVE_FOR_FUTURE);

    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(earlyExecutionPayload).minus(1));
    assertThat(validateAndImport(earlyExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);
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
    assertThat(publishedExecutionPayload).hasValue(earlyExecutionPayload);
    assertExecutionPayloadSeenBeforeDeadline(earlyExecutionPayload);
  }

  @Test
  public void shouldKeepFirstPendingExecutionPayloadForBlockAndBuilder() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope firstExecutionPayload =
        signedExecutionPayloadForBlock(block);
    final SignedExecutionPayloadEnvelope secondExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(firstExecutionPayload, SAVE_FOR_FUTURE);
    givenValidationResult(secondExecutionPayload, SAVE_FOR_FUTURE);

    validateAndImportAndJoin(firstExecutionPayload, UInt64.ZERO);
    validateAndImportAndJoin(secondExecutionPayload, UInt64.ONE);

    givenValidationResult(firstExecutionPayload, ACCEPT);
    givenSuccessfulImport(firstExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(firstExecutionPayload), eq(executionLayer), any());
    verify(forkChoice, never())
        .onExecutionPayloadEnvelope(eq(secondExecutionPayload), eq(executionLayer), any());
    assertThat(publishedExecutionPayload).hasValue(firstExecutionPayload);
  }

  @Test
  public void shouldNotEvictPendingExecutionPayloadWhenQueueIsFull() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope executionPayload = signedExecutionPayloadForBlock(block);
    givenValidationResult(executionPayload, SAVE_FOR_FUTURE);
    validateAndImportAndJoin(executionPayload, UInt64.ZERO);

    // payloads for other blocks fill the queue and one more is ignored
    final List<SignedExecutionPayloadEnvelope> otherExecutionPayloads =
        IntStream.range(0, 64)
            .mapToObj(
                __ -> signedExecutionPayloadForBlock(dataStructureUtil.randomSignedBeaconBlock(42)))
            .toList();
    otherExecutionPayloads.forEach(
        otherExecutionPayload -> {
          givenValidationResult(otherExecutionPayload, SAVE_FOR_FUTURE);
          validateAndImportAndJoin(otherExecutionPayload, UInt64.ZERO);
        });

    givenValidationResult(executionPayload, ACCEPT);
    givenSuccessfulImport(executionPayload);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActions();

    verify(forkChoice).onExecutionPayloadEnvelope(eq(executionPayload), eq(executionLayer), any());
    assertThat(publishedExecutionPayload).hasValue(executionPayload);
  }

  @Test
  public void shouldDropPendingExecutionPayloadsMoreThanASlotOld() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope executionPayload = signedExecutionPayloadForBlock(block);
    givenValidationResult(executionPayload, SAVE_FOR_FUTURE);
    validateAndImportAndJoin(executionPayload, UInt64.ZERO);

    final SignedBeaconBlock nextSlotBlock = dataStructureUtil.randomSignedBeaconBlock(43);
    final SignedExecutionPayloadEnvelope nextSlotExecutionPayload =
        signedExecutionPayloadForBlock(nextSlotBlock);
    givenValidationResult(nextSlotExecutionPayload, SAVE_FOR_FUTURE);
    validateAndImportAndJoin(nextSlotExecutionPayload, UInt64.ZERO);

    final SignedBeaconBlock laterBlock = dataStructureUtil.randomSignedBeaconBlock(44);
    final SignedExecutionPayloadEnvelope laterExecutionPayload =
        signedExecutionPayloadForBlock(laterBlock);
    givenValidationResult(laterExecutionPayload, SAVE_FOR_FUTURE);
    validateAndImportAndJoin(laterExecutionPayload, UInt64.ZERO);

    givenValidationResult(executionPayload, ACCEPT);
    givenValidationResult(nextSlotExecutionPayload, ACCEPT);
    givenSuccessfulImport(nextSlotExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);
    executionPayloadManager.onBlockImported(nextSlotBlock, false);
    asyncRunner.executeDueActions();

    // the payload from slot 42 was dropped when one for slot 44 was queued, the one from 43 kept
    verify(forkChoice, never())
        .onExecutionPayloadEnvelope(eq(executionPayload), eq(executionLayer), any());
    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(nextSlotExecutionPayload), eq(executionLayer), any());
  }

  @Test
  public void shouldProcessExecutionPayloadWhichHasBeenReceivedBeforeTheBlock() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        signedExecutionPayloadForBlock(block);
    givenValidationResult(signedExecutionPayload, SAVE_FOR_FUTURE);

    timeProvider.advanceTimeByMillis(payloadDueDeadlineMillis(signedExecutionPayload).minus(1));
    assertThat(validateAndImport(signedExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);

    asyncRunner.executeDueActions();
    verifyNoInteractions(receivedExecutionPayloadEventsChannelPublisher);

    timeProvider.advanceTimeByMillis(2);
    givenValidationResult(signedExecutionPayload, ACCEPT);
    givenSuccessfulImport(signedExecutionPayload);
    executionPayloadManager.onBlockImported(block, false);

    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    assertThat(publishedExecutionPayload).hasValue(signedExecutionPayload);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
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

    assertThat(validateAndImport(signedExecutionPayload)).isCompletedWithValue(SAVE_FOR_FUTURE);
    timeProvider.advanceTimeByMillis(101);
    asyncRunner.executeDueActions();
    asyncRunner.executeDueActions();

    verify(receivedExecutionPayloadEventsChannelPublisher)
        .onExecutionPayloadImported(signedExecutionPayload, false);
    assertThat(publishedExecutionPayload).hasValue(signedExecutionPayload);
    assertExecutionPayloadSeenBeforeDeadline(signedExecutionPayload);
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

  private void validateAndImportAndJoin(
      final SignedExecutionPayloadEnvelope executionPayload, final UInt64 arrivalTimestamp) {
    SafeFutureAssert.safeJoin(validateAndImport(executionPayload, arrivalTimestamp));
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
