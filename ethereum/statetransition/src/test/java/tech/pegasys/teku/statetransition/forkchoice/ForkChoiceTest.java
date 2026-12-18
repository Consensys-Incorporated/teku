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

package tech.pegasys.teku.statetransition.forkchoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;
import static tech.pegasys.teku.networks.Eth2NetworkConfiguration.DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED;
import static tech.pegasys.teku.statetransition.forkchoice.ForkChoice.BLOCK_CREATION_TOLERANCE_MS;

import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;
import org.mockito.stubbing.Stubber;
import org.mockito.verification.VerificationMode;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.async.eventthread.InlineEventThread;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.KZG;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.config.SpecConfigGloas;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.blocks.MinimalBeaconBlockSummary;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodySchemaGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.PowBlock;
import tech.pegasys.teku.spec.datastructures.forkchoice.FastConfirmationStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.forkchoice.InvalidCheckpointException;
import tech.pegasys.teku.spec.datastructures.forkchoice.ProtoNodeData;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.forkchoice.SlotAndForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.VoteUpdater;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult.Status;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannelStub;
import tech.pegasys.teku.spec.executionlayer.ExecutionPayloadStatus;
import tech.pegasys.teku.spec.executionlayer.ForkChoiceState;
import tech.pegasys.teku.spec.executionlayer.ForkChoiceUpdatedResult;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityChecker;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.AvailabilityCheckerFactory;
import tech.pegasys.teku.spec.logic.common.statetransition.availability.DataAndValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult.FailureReason;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.common.util.ForkChoiceUtil.BlockTimeliness;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.DataAvailabilitySampler;
import tech.pegasys.teku.statetransition.execution.ReceivedExecutionPayloadEventsChannel;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice.OptimisticHeadSubscriber;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoiceUpdatedResultSubscriber.ForkChoiceUpdatedResultNotification;
import tech.pegasys.teku.statetransition.forkchoice.fastconfirmation.FastConfirmationEventChannel;
import tech.pegasys.teku.statetransition.forkchoice.fastconfirmation.FastConfirmationTracker;
import tech.pegasys.teku.statetransition.payloadattestation.AggregatingPayloadAttestationPool;
import tech.pegasys.teku.statetransition.payloadattestation.PayloadAttestationMessageGossipValidator;
import tech.pegasys.teku.statetransition.payloadattestation.ValidatablePayloadAttestationMessage;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator.BroadcastValidationResult;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.api.LateBlockReorgPreparationHandler;
import tech.pegasys.teku.storage.api.TrackingChainHeadChannel.ReorgEvent;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData.BlockProposerSigningContext;
import tech.pegasys.teku.storage.protoarray.ForkChoiceStrategy;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.StoreConfig;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

class ForkChoiceTest {

  private final MetricsSystem metricsSystem = new StubMetricsSystem();
  private Spec spec;
  private DataStructureUtil dataStructureUtil;

  @SuppressWarnings("unchecked")
  private final AvailabilityChecker<BlobSidecar> blobSidecarsAvailabilityChecker =
      mock(AvailabilityChecker.class);

  private AttestationSchema<?> attestationSchema;
  private StorageSystem storageSystem;
  private ChainBuilder chainBuilder;
  private SignedBlockAndState genesis;
  private RecentChainData recentChainData;

  private final ForkChoiceNotifier forkChoiceNotifier = mock(ForkChoiceNotifier.class);
  private final OptimisticHeadSubscriber optimisticSyncStateTracker =
      mock(OptimisticHeadSubscriber.class);
  private ExecutionLayerChannelStub executionLayer;
  private final BlockBroadcastValidator blockBroadcastValidator =
      mock(BlockBroadcastValidator.class);
  private final MergeTransitionBlockValidator transitionBlockValidator =
      mock(MergeTransitionBlockValidator.class);
  private final DebugDataDumper debugDataDumper = mock(DebugDataDumper.class);

  private final InlineEventThread eventThread = new InlineEventThread();
  private final TimeProvider timeProvider = mock(TimeProvider.class);

  private ForkChoice forkChoice;

  @BeforeEach
  public void setup() {
    setupWithSpec(TestSpecFactory.createMinimalBellatrix());
  }

  private void setupWithSpec(final Spec unmockedSpec) {
    setupWithSpec(unmockedSpec, StoreConfig.createDefault());
  }

  private void setupWithSpec(final Spec unmockedSpec, final StoreConfig storeConfig) {
    setupWithSpec(unmockedSpec, storeConfig, true);
  }

  private void setupWithSpec(final Spec unmockedSpec, final boolean initializeGenesis) {
    setupWithSpec(unmockedSpec, StoreConfig.createDefault(), initializeGenesis);
  }

  private void setupWithSpec(
      final Spec unmockedSpec, final StoreConfig storeConfig, final boolean initializeGenesis) {
    unmockedSpec.reinitializeForTesting(
        block -> blobSidecarsAvailabilityChecker,
        AvailabilityCheckerFactory.NOOP_DATACOLUMN_SIDECAR,
        KZG.DISABLED);
    // Setting up spec and all dependants
    this.spec = spy(unmockedSpec);
    this.dataStructureUtil = new DataStructureUtil(spec);
    this.attestationSchema = spec.getGenesisSchemaDefinitions().getAttestationSchema();
    this.storageSystem =
        InMemoryStorageSystemBuilder.create()
            .storageMode(StateStorageMode.PRUNE)
            .specProvider(spec)
            .storeConfig(storeConfig)
            .numberOfValidators(16)
            .build();
    this.chainBuilder = storageSystem.chainBuilder();
    this.genesis = chainBuilder.generateGenesis();
    this.recentChainData = storageSystem.recentChainData();
    doAnswer(__ -> recentChainData.getStore().getTimeInMillis())
        .when(timeProvider)
        .getTimeInMillis();
    this.executionLayer = new ExecutionLayerChannelStub(spec, false);
    this.forkChoice =
        new ForkChoice(
            spec,
            timeProvider,
            eventThread,
            recentChainData,
            forkChoiceNotifier,
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            FastConfirmationTracker.NOOP,
            DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
            LateBlockReorgPreparationHandler.NOOP,
            debugDataDumper,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));

    // Starting and mocks
    when(transitionBlockValidator.verifyAncestorTransitionBlock(any()))
        .thenReturn(SafeFuture.completedFuture(PayloadValidationResult.VALID));
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.VALID);
    if (initializeGenesis) {
      recentChainData.initializeFromGenesis(genesis.getState(), UInt64.ZERO);
    }
    reset(
        forkChoiceNotifier,
        transitionBlockValidator); // Clear any notifications from setting genesis

    // by default everything is valid
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.VALID);
    when(transitionBlockValidator.verifyAncestorTransitionBlock(any()))
        .thenReturn(SafeFuture.completedFuture(PayloadValidationResult.VALID));
    when(blockBroadcastValidator.getResult())
        .thenReturn(SafeFuture.completedFuture(BroadcastValidationResult.SUCCESS));

    forkChoice.subscribeToOptimisticHeadChangesAndUpdate(optimisticSyncStateTracker);

    // blobs always available
    if (spec.isMilestoneSupported(SpecMilestone.DENEB)) {
      final List<BlobSidecar> blobSidecars = dataStructureUtil.randomBlobSidecars(2);
      setBlobSidecarsAvailabilityResult(DataAndValidationResult.validResult(blobSidecars));
    }
  }

  @Test
  void shouldNotInitializeFastConfirmationStoreWhenDisabled() {
    assertThat(forkChoice.isFastConfirmationEnabled()).isFalse();
    assertThat(forkChoice.getFastConfirmationStore()).isEmpty();
  }

  @Test
  void shouldInitializeFastConfirmationStoreWhenEnabled() {
    recreateForkChoice(true, LateBlockReorgPreparationHandler.NOOP);

    final Checkpoint finalizedCheckpoint = recentChainData.getStore().getFinalizedCheckpoint();
    final FastConfirmationStore fastConfirmationStore =
        forkChoice.getFastConfirmationStore().orElseThrow();
    assertThat(forkChoice.isFastConfirmationEnabled()).isTrue();
    assertThat(fastConfirmationStore.store()).isSameAs(recentChainData.getStore());
    assertThat(fastConfirmationStore.confirmedRoot()).isEqualTo(finalizedCheckpoint.getRoot());
    assertThat(fastConfirmationStore.previousEpochObservedJustifiedCheckpoint())
        .isEqualTo(finalizedCheckpoint);
    assertThat(fastConfirmationStore.currentEpochObservedJustifiedCheckpoint())
        .isEqualTo(finalizedCheckpoint);
    assertThat(fastConfirmationStore.previousEpochGreatestUnrealizedCheckpoint())
        .isEqualTo(finalizedCheckpoint);
    assertThat(fastConfirmationStore.previousSlotHead()).isEqualTo(finalizedCheckpoint.getRoot());
    assertThat(fastConfirmationStore.currentSlotHead()).isEqualTo(finalizedCheckpoint.getRoot());
  }

  @Test
  void shouldScheduleFastConfirmationUpdateOnSlotTickWhenEnabled() {
    final StubAsyncRunner fastConfirmationAsyncRunner = new StubAsyncRunner();
    recreateForkChoice(
        FastConfirmationTracker.create(
            spec,
            Optional.of(fastConfirmationAsyncRunner),
            FastConfirmationEventChannel.NOOP,
            metricsSystem,
            StubTimeProvider.withTimeInMillis(0)),
        LateBlockReorgPreparationHandler.NOOP);
    final UInt64 nextSlot = recentChainData.getCurrentSlot().orElseThrow().plus(ONE);

    forkChoice.onTick(
        spec.computeTimeMillisAtSlot(nextSlot, recentChainData.getGenesisTimeMillis()),
        Optional.empty());

    assertThat(fastConfirmationAsyncRunner.countDelayedActions()).isOne();
  }

  @Test
  void onTick_shouldStillRunForkChoiceAtAttestationDueWhenFastConfirmationEnabled() {
    final StubAsyncRunner fastConfirmationAsyncRunner = new StubAsyncRunner();
    recreateForkChoice(
        FastConfirmationTracker.create(
            spec,
            Optional.of(fastConfirmationAsyncRunner),
            FastConfirmationEventChannel.NOOP,
            metricsSystem,
            StubTimeProvider.withTimeInMillis(0)),
        LateBlockReorgPreparationHandler.NOOP);
    // Two competing blocks for slot 1, neither with any votes yet.
    final ChainBuilder forkChain = chainBuilder.fork();
    final SignedBlockAndState block = chainBuilder.generateBlockAtSlot(ONE);
    final SignedBlockAndState forkBlock =
        forkChain.generateBlockAtSlot(
            ONE,
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));
    importBlock(block);
    importBlock(forkBlock);
    clearInvocations(forkChoiceNotifier);
    final UInt64 lastProcessHeadSlot = forkChoice.getLastProcessHeadSlot();
    final UInt64 slot = UInt64.valueOf(2);

    tickToSlot(slot);
    fastConfirmationAsyncRunner.executeQueuedActions();

    // The slot-start fast confirmation work updated the head and sent its fcU...
    final Bytes32 slotStartHead = recentChainData.getBestBlockRoot().orElseThrow();
    assertThat(forkChoice.getFastConfirmationStore().orElseThrow().currentSlotHead())
        .isEqualTo(slotStartHead);
    verify(forkChoiceNotifier).onForkChoiceUpdated(any(), eq(Optional.empty()));
    // ...without marking the slot's fork choice as done, so attestation due runs it again.
    assertThat(forkChoice.getLastProcessHeadSlot()).isEqualTo(lastProcessHeadSlot);

    // A vote for the other block arrives after the slot-start work. It applies immediately, but
    // the head only moves when fork choice next runs.
    final boolean blockIsHead = slotStartHead.equals(block.getRoot());
    final ChainBuilder votedChain = blockIsHead ? forkChain : chainBuilder;
    final SignedBlockAndState votedBlock = blockIsHead ? forkBlock : block;
    final Attestation attestation =
        votedChain.streamValidAttestationsWithTargetBlock(votedBlock).findFirst().orElseThrow();
    assertThat(forkChoice.onAttestation(ValidatableAttestation.from(spec, attestation)))
        .isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
    assertThat(recentChainData.getBestBlockRoot()).contains(slotStartHead);

    assertThat(new ForkChoiceRatchet(forkChoice).ensureForkChoiceCompleteForSlot(slot))
        .isCompleted();

    // Fork choice at attestation due picks up the vote and switches the head.
    assertThat(recentChainData.getBestBlockRoot()).contains(votedBlock.getRoot());
    assertThat(forkChoice.getLastProcessHeadSlot()).isEqualTo(slot);
    verify(forkChoiceNotifier, times(2)).onForkChoiceUpdated(any(), eq(Optional.empty()));
  }

  @Test
  void processHead_shouldSendForkChoiceUpdatedWhenFastConfirmationDisabled() {
    // Default forkChoice uses FastConfirmationTracker.NOOP (FCR disabled). processHead must still
    // send the fcU itself, exactly as before the FCR fcU-ordering change.
    processHead(ONE);

    verify(forkChoiceNotifier).onForkChoiceUpdated(any(), eq(Optional.empty()));
  }

  @Test
  void prepareForBlockProduction_shouldRunFastConfirmationForProposalSlotWhenEnabled() {
    final StubAsyncRunner fastConfirmationAsyncRunner = new StubAsyncRunner();
    recreateForkChoice(
        FastConfirmationTracker.create(
            spec,
            Optional.of(fastConfirmationAsyncRunner),
            FastConfirmationEventChannel.NOOP,
            metricsSystem,
            StubTimeProvider.withTimeInMillis(0)),
        LateBlockReorgPreparationHandler.NOOP);
    // Move within tolerance of slot 1 so prepareForBlockProduction advances the store into it (as
    // when proposing), stealing the slot boundary from ForkChoice.onTick.
    storageSystem
        .chainUpdater()
        .setTimeMillis(
            spec.computeTimeMillisAtSlot(ONE, recentChainData.getGenesisTimeMillis())
                .minusMinZero(BLOCK_CREATION_TOLERANCE_MS - 100));

    assertThat(forkChoice.prepareForBlockProduction(ONE, BlockProductionPerformance.NOOP))
        .isCompleted();
    assertThat(recentChainData.getCurrentSlot()).isEqualTo(Optional.of(ONE));

    // The fast confirmation update for the proposal slot was scheduled despite onTick not seeing a
    // boundary; run it and confirm the once-per-slot rotation happened for the proposal slot.
    fastConfirmationAsyncRunner.executeQueuedActions();

    final FastConfirmationStore fastConfirmationStore =
        forkChoice.getFastConfirmationStore().orElseThrow();
    assertThat(fastConfirmationStore.currentSlotHead()).isEqualTo(genesis.getRoot());
  }

  @Test
  void onTick_shouldNotNotifyAtSlotStartWhenHeadUnchanged() {
    clearInvocations(forkChoiceNotifier);
    final UInt64 lastProcessHeadSlot = forkChoice.getLastProcessHeadSlot();
    final UInt64 nextSlot = recentChainData.getCurrentSlot().orElseThrow().plus(ONE);

    tickToSlot(nextSlot);

    // The head is still genesis, so the slot-start run sends no fcU: that would make the notifier
    // prepare payload attributes for the next slot on an unchanged head.
    verifyNoInteractions(forkChoiceNotifier);
    // The slot-start run must not count as the slot's fork choice, so it still runs again when
    // attestations are due.
    assertThat(forkChoice.getLastProcessHeadSlot()).isEqualTo(lastProcessHeadSlot);
  }

  @Test
  void onTick_shouldNotProcessHeadWithinSlot() {
    final UInt64 currentSlot = recentChainData.getCurrentSlot().orElseThrow();

    forkChoice.onTick(
        spec.computeTimeMillisAtSlot(currentSlot, recentChainData.getGenesisTimeMillis())
            .plus(1000),
        Optional.empty());

    verify(forkChoiceNotifier, never()).onForkChoiceUpdated(any(), any());
  }

  @Test
  void onTick_shouldSwitchHeadAtSlotStartWhenBoostedBlockLosesOnVotes() {
    // Two blocks for slot 1: the first one imported is timely and gets the proposer boost, while
    // the other gets a vote during slot 1 that is deferred until the start of slot 2.
    final ChainBuilder forkChain = chainBuilder.fork();
    final SignedBlockAndState boostedBlock = chainBuilder.generateBlockAtSlot(ONE);
    final SignedBlockAndState votedBlock =
        forkChain.generateBlockAtSlot(
            ONE,
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));

    importBlock(boostedBlock);
    importBlock(votedBlock);
    assertThat(recentChainData.getStore().getProposerBoostRoot()).contains(boostedBlock.getRoot());

    // Fork choice when attestations are due in slot 1 follows the proposer boost
    processHead(ONE);
    assertThat(recentChainData.getBestBlockRoot()).contains(boostedBlock.getRoot());

    final Attestation attestation =
        forkChain.streamValidAttestationsWithTargetBlock(votedBlock).findFirst().orElseThrow();
    assertThat(forkChoice.onAttestation(ValidatableAttestation.from(spec, attestation)))
        .isCompletedWithValue(AttestationProcessingResult.DEFER_FOR_FORK_CHOICE);
    assertThat(recentChainData.getBestBlockRoot()).contains(boostedBlock.getRoot());

    // At the start of slot 2 the boost expires and the deferred vote applies, so the head switches
    // without waiting for attestation due or for the next block.
    clearInvocations(forkChoiceNotifier);
    tickToSlot(UInt64.valueOf(2));

    assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
    assertThat(recentChainData.getBestBlockRoot()).contains(votedBlock.getRoot());
    assertThat(forkChoice.getLastProcessHeadSlot()).isEqualTo(ONE);
    // The head changed, so exactly one fcU is sent for it.
    verify(forkChoiceNotifier).onForkChoiceUpdated(any(), eq(Optional.empty()));
    verifyNoMoreInteractions(forkChoiceNotifier);
  }

  @Test
  void shouldNotTriggerReorgWhenEmptyHeadSlotFilled() {
    // Run fork choice with an empty slot 1
    processHead(ONE);
    assertThat(recentChainData.getBestBlockRoot()).contains(genesis.getRoot());

    // Then rerun with a filled slot 1
    final SignedBlockAndState slot1Block = storageSystem.chainUpdater().advanceChain(ONE);
    processHead(ONE);
    assertThat(recentChainData.getBestBlockRoot()).contains(slot1Block.getRoot());

    final List<ReorgEvent> reorgEvents = storageSystem.chainHeadChannel().getReorgEvents();
    assertThat(reorgEvents).isEmpty();
  }

  @Test
  void onBlock_shouldCheckBlobsAvailability() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    importBlock(blockAndState);

    verify(blobSidecarsAvailabilityChecker).initiateDataAvailabilityCheck();
    verify(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
  }

  @Test
  void onBlock_shouldFailIfBlobsAreNotAvailable() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    setBlobSidecarsAvailabilityResult(DataAndValidationResult.notAvailable());

    importBlockAndAssertFailure(
        blockAndState, FailureReason.FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE);

    verify(blobSidecarsAvailabilityChecker).initiateDataAvailabilityCheck();
    verify(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
  }

  @Test
  void onBlock_shouldProvideBranchProposerKeyBeforeCheckingDataAvailability() {
    setupWithSpec(TestSpecFactory.createMinimalFulu());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    final SignedBeaconBlock block = blockAndState.getBlock();
    final UInt64 proposerIndex = block.getProposerIndex();
    final BeaconState finalizedState =
        recentChainData.getLatestFinalized().orElseThrow().getState();
    final BlockProposerSigningContext expectedContext =
        new BlockProposerSigningContext(
            spec.getValidatorPubKey(blockAndState.getState(), proposerIndex).orElseThrow(),
            blockAndState.getState().getGenesisValidatorsRoot());
    doReturn(Optional.empty()).when(spec).getValidatorPubKey(finalizedState, proposerIndex);
    assertThat(recentChainData.getBlockProposerSigningContext(block.getRoot(), proposerIndex))
        .isEmpty();

    final DataAvailabilitySampler dataAvailabilitySampler = mock(DataAvailabilitySampler.class);
    when(dataAvailabilitySampler.checkSamplingEligibility(any(), anyBoolean()))
        .thenReturn(DataAvailabilitySampler.SamplingEligibilityStatus.REQUIRED);
    when(dataAvailabilitySampler.checkDataAvailability(block.getSlot(), block.getRoot()))
        .thenAnswer(
            __ -> {
              assertThat(
                      recentChainData.getBlockProposerSigningContext(
                          block.getRoot(), proposerIndex))
                  .contains(expectedContext);
              return SafeFuture.completedFuture(List.of());
            });
    spec.reinitializeForTesting(
        ignored -> blobSidecarsAvailabilityChecker,
        candidate ->
            new DataColumnSidecarAvailabilityChecker(
                dataAvailabilitySampler, spec, recentChainData, candidate),
        KZG.DISABLED);

    importBlock(blockAndState);

    verify(dataAvailabilitySampler).checkDataAvailability(block.getSlot(), block.getRoot());
  }

  @Test
  void onBlock_shouldFailWhenDataColumnAvailabilityNeverCompletes() throws Exception {
    setupWithSpec(TestSpecFactory.createMinimalFulu());
    final DataAvailabilitySampler dataAvailabilitySampler = mock(DataAvailabilitySampler.class);
    when(dataAvailabilitySampler.checkSamplingEligibility(any()))
        .thenReturn(DataAvailabilitySampler.SamplingEligibilityStatus.REQUIRED);
    when(dataAvailabilitySampler.checkSamplingEligibility(any(), anyBoolean()))
        .thenReturn(DataAvailabilitySampler.SamplingEligibilityStatus.REQUIRED);
    when(dataAvailabilitySampler.checkDataAvailability(any(), any()))
        .thenReturn(new SafeFuture<>());
    doReturn(true).when(spec).isAvailabilityOfDataColumnSidecarsRequiredAtSlot(any(), any());
    doReturn(1).when(spec).getSlotDurationMillis(any());
    spec.reinitializeForTesting(
        block -> blobSidecarsAvailabilityChecker,
        block ->
            new DataColumnSidecarAvailabilityChecker(
                dataAvailabilitySampler, spec, recentChainData, block),
        KZG.DISABLED);
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);

    final SafeFuture<BlockImportResult> importResult = importBlockNoResultCheck(blockAndState);

    final BlockImportResult result = importResult.get(5, TimeUnit.SECONDS);
    assertThat(result.getFailureReason())
        .isEqualTo(FailureReason.FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE);
    assertThat(recentChainData.getHeadBlock().map(MinimalBeaconBlockSummary::getRoot))
        .isNotEqualTo(Optional.of(blockAndState.getRoot()));
    verify(dataAvailabilitySampler)
        .checkDataAvailability(blockAndState.getSlot(), blockAndState.getRoot());
    verify(dataAvailabilitySampler).flush();
    verify(blockBroadcastValidator, never()).onConsensusValidationSucceeded();
  }

  @Test
  void onBlock_consensusValidationShouldNotResolveWhenDataAvailabilityFails() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    setBlobSidecarsAvailabilityResult(DataAndValidationResult.notAvailable());

    importBlockAndAssertFailure(
        blockAndState, FailureReason.FAILED_DATA_AVAILABILITY_CHECK_NOT_AVAILABLE);

    verify(blockBroadcastValidator, never()).onConsensusValidationSucceeded();

    verify(blobSidecarsAvailabilityChecker).initiateDataAvailabilityCheck();
    verify(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
  }

  @Test
  void onBlock_shouldFailWhenBroadcastValidationFails() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    when(blockBroadcastValidator.getResult())
        .thenReturn(SafeFuture.completedFuture(BroadcastValidationResult.GOSSIP_FAILURE));

    importBlockAndAssertFailure(blockAndState, FailureReason.FAILED_BROADCAST_VALIDATION);

    verify(blockBroadcastValidator).onConsensusValidationSucceeded();

    verify(blobSidecarsAvailabilityChecker).initiateDataAvailabilityCheck();
    verify(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
  }

  @Test
  void onBlock_consensusValidationShouldNotResolveWhenEarlyFails() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final List<SignedBlockAndState> signedBlockAndStates = chainBuilder.generateBlocksUpToSlot(2);
    final SignedBlockAndState wrongBlockAndState = signedBlockAndStates.getLast();

    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(wrongBlockAndState.getSlot());

    importBlockAndAssertFailure(wrongBlockAndState, FailureReason.UNKNOWN_PARENT);

    verify(blockBroadcastValidator, never()).onConsensusValidationSucceeded();
  }

  @Test
  void onBlock_consensusValidationShouldNotResolveWhenStateTransitionFails()
      throws StateTransitionException {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    final BlockProcessor blockProcessor = mock(BlockProcessor.class);
    when(spec.getBlockProcessor(blockAndState.getSlot())).thenReturn(blockProcessor);
    final Exception blockException = new StateTransitionException("error!");
    when(blockProcessor.processAndValidateBlock(any(), any(), any(), any()))
        .thenThrow(blockException);

    importBlockAndAssertFailure(blockAndState, FailureReason.FAILED_STATE_TRANSITION);

    verify(debugDataDumper)
        .saveInvalidBlock(
            eq(blockAndState.getBlock()),
            eq(FailureReason.FAILED_STATE_TRANSITION.toString()),
            eq(Optional.of(blockException)));
    verify(blockBroadcastValidator, never()).onConsensusValidationSucceeded();
  }

  @Test
  void onBlock_consensusValidationShouldReturnRegardlessExecutionPayloadValidation() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(blockAndState);
    reset(blockBroadcastValidator);

    when(blockBroadcastValidator.getResult())
        .thenReturn(SafeFuture.completedFuture(BroadcastValidationResult.SUCCESS));

    // let's prepare a mocked EL with lazy newPayload
    executionLayer = mock(ExecutionLayerChannelStub.class);
    final SafeFuture<PayloadStatus> payloadStatusSafeFuture = new SafeFuture<>();
    when(executionLayer.engineNewPayload(any(), any())).thenReturn(payloadStatusSafeFuture);

    // let's import a valid consensus block
    final SafeFuture<BlockImportResult> importResult =
        importBlockNoResultCheck(chainBuilder.generateNextBlock());

    // successful consensus check prior to EL validation
    verify(blockBroadcastValidator).onConsensusValidationSucceeded();

    assertThatSafeFuture(importResult).isNotDone();

    // resolve with a failure
    payloadStatusSafeFuture.complete(PayloadStatus.invalid(Optional.empty(), Optional.empty()));
    assertBlockImportFailure(importResult, FailureReason.FAILED_STATE_TRANSITION);
    verify(debugDataDumper)
        .saveInvalidBlock(any(), eq(FailureReason.FAILED_STATE_TRANSITION.toString()), any());
  }

  @Test
  void onBlock_shouldImportIfBlobsAreNotRequired() {
    setupWithSpec(TestSpecFactory.createMinimalDeneb());
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());

    setBlobSidecarsAvailabilityResult(DataAndValidationResult.notRequired());

    importBlock(blockAndState);

    verify(blobSidecarsAvailabilityChecker).initiateDataAvailabilityCheck();
    verify(blobSidecarsAvailabilityChecker).getAndLogAvailabilityCheckResult(any());
  }

  @Test
  void onBlock_shouldImmediatelyMakeChildOfCurrentHeadTheNewHead() {
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());
    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            blockAndState.getBlock(),
            Optional.empty(),
            BlockBroadcastValidator.NOOP,
            executionLayer);
    assertBlockImportedSuccessfully(importResult, false);

    assertThat(recentChainData.getHeadBlock().map(MinimalBeaconBlockSummary::getRoot))
        .contains(blockAndState.getRoot());
    assertThat(recentChainData.getHeadSlot()).isEqualTo(blockAndState.getSlot());
  }

  @Test
  void onBlock_shouldNotTriggerReorgWhenSelectingChildOfChainHeadWhenForkChoiceSlotHasAdvanced() {
    // Advance the current head
    final UInt64 nodeSlot = UInt64.valueOf(5);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    processHead(nodeSlot);

    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            blockAndState.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertBlockImportedSuccessfully(importResult, false);

    assertThat(recentChainData.getHeadBlock().map(MinimalBeaconBlockSummary::getRoot))
        .contains(blockAndState.getRoot());
    assertThat(recentChainData.getHeadSlot()).isEqualTo(blockAndState.getSlot());
    assertThat(storageSystem.chainHeadChannel().getReorgEvents()).isEmpty();
  }

  private static Stream<Arguments> provideArgumentsForShouldReorg() {
    return Stream.of(
        Arguments.of(0, true),
        Arguments.of(500, true),
        Arguments.of(1700, true),
        Arguments.of(2300, false));
  }

  @ParameterizedTest
  @MethodSource("provideArgumentsForShouldReorg")
  void onBlock_shouldReorgWhenProposerWeightingMakesForkBestChain(
      final long advanceTimeSlotMillis, final boolean shouldReorg) {
    storageSystem.chainUpdater().setCurrentSlot(UInt64.valueOf(2));
    final Spec spec = TestSpecFactory.createMinimalBellatrix();
    forkChoice =
        new ForkChoice(
            spec,
            timeProvider,
            eventThread,
            recentChainData,
            forkChoiceNotifier,
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            FastConfirmationTracker.NOOP,
            DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
            LateBlockReorgPreparationHandler.NOOP,
            DebugDataDumper.NOOP,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));

    final UInt64 currentSlot = recentChainData.getCurrentSlot().orElseThrow();
    final UInt64 lateBlockSlot = currentSlot.minus(1);
    final ChainBuilder chainB = chainBuilder.fork();
    final SignedBlockAndState chainBBlock1 =
        chainB.generateBlockAtSlot(
            lateBlockSlot,
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));
    final SignedBlockAndState chainABlock1 = chainBuilder.generateBlockAtSlot(lateBlockSlot);

    // All blocks received late for slot 1
    importBlock(chainABlock1);
    importBlock(chainBBlock1);

    // At this point fork choice is tied with no votes for either chain
    // The winner is the block with the greatest hash which is hard to control.
    // So just find which block won and check that we can switch forks based on proposer reward
    final SignedBlockAndState expectedChainHead;
    if (recentChainData.getChainHead().orElseThrow().getRoot().equals(chainABlock1.getRoot())) {
      // ChainA won, so try to switch to chain B
      expectedChainHead = chainB.generateBlockAtSlot(currentSlot);
    } else {
      // ChainB won so try to switch to chain A
      expectedChainHead = chainBuilder.generateBlockAtSlot(currentSlot);
    }

    // advance time into slot
    if (advanceTimeSlotMillis > 0) {
      StoreTransaction transaction = recentChainData.startStoreTransaction();
      UInt64 timeIntoSlotMillis =
          recentChainData.getStore().getTimeInMillis().plus(advanceTimeSlotMillis);
      transaction.setTimeMillis(timeIntoSlotMillis);
      safeJoin(transaction.commit());
    }

    importBlock(expectedChainHead);

    if (shouldReorg) {
      assertThat(recentChainData.getStore().getProposerBoostRoot())
          .contains(expectedChainHead.getRoot());
      // for reorging blocks with proposer boost processHead is executed by forkChoice.onBlock
      // Check we switched chains, if proposer reward wasn't considered we'd stay on the other fork
      assertThat(recentChainData.getBestBlockRoot()).hasValue(expectedChainHead.getRoot());
    } else {
      assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
      assertThat(forkChoice.processHead()).isCompleted();
      // no reorg
      assertThat(recentChainData.getBestBlockRoot())
          .hasValueSatisfying(
              bestBlockRoot -> assertThat(bestBlockRoot).isNotEqualTo(expectedChainHead.getRoot()));
    }
  }

  @Test
  void onBlock_shouldUpdateVotesBasedOnAttestationsInBlocks() {
    final ChainBuilder forkChain = chainBuilder.fork();
    final SignedBlockAndState forkBlock =
        forkChain.generateBlockAtSlot(
            ONE,
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));
    // eventually better chain with an empty block
    final SignedBlockAndState betterBlock = chainBuilder.generateNextBlock(1);

    importBlock(forkBlock);
    // Should automatically follow the fork as it is the only one imported
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock.getRoot());

    // Add an attestation for the fork so that it initially has higher weight
    // Otherwise ties are split based on the hash which is too hard to control in the test
    final BlockOptions forkBlockOptions = BlockOptions.create();
    forkChain
        .streamValidAttestationsWithTargetBlock(forkBlock)
        .limit(1)
        .forEach(forkBlockOptions::addAttestation);
    final SignedBlockAndState forkBlock1 = forkChain.generateNextBlock(forkBlockOptions);
    importBlock(forkBlock1);

    // The fork is still the only option so gets selected
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Now import what will become the canonical chain
    importBlock(betterBlock);
    // Process head to ensure we clear any additional proposer weighting for this first block.
    // Should still pick forkBlock as it's the best option even though we have a competing chain
    processHead(ONE);
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Import a block with two attestations which makes this chain better than the fork
    final BlockOptions options = BlockOptions.create();
    chainBuilder
        .streamValidAttestationsWithTargetBlock(betterBlock)
        .limit(2)
        .forEach(options::addAttestation);
    final SignedBlockAndState blockWithAttestations = chainBuilder.generateNextBlock(options);
    importBlock(blockWithAttestations);

    // Haven't run fork choice so won't have re-orged yet - fork still has more applied votes
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // When attestations are applied we should switch away from the fork to our better chain
    processHead(blockWithAttestations.getSlot());
    assertThat(recentChainData.getBestBlockRoot()).contains(blockWithAttestations.getRoot());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onPayloadAttestationMessage_shouldCountCurrentSlotVotes(final boolean fromNetwork) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, fromNetwork);

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(
            UInt64.valueOf(message.getPayloadTimelinessCommitteePositions().orElseThrow().size()));
  }

  @ParameterizedTest
  @CsvSource({"true, 500", "true, 1", "false, 500", "false, 1"})
  void onPayloadAttestationMessage_shouldCountCurrentSlotVotesAfterEarlyProductionTick(
      final boolean fromNetwork, final int millisBeforeNextSlot) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);
    final UInt64 proposalSlot = block.getSlot().plus(ONE);
    final UInt64 liveTimeMillis =
        spec.computeTimeMillisAtSlot(proposalSlot, recentChainData.getGenesisTimeMillis())
            .minus(millisBeforeNextSlot);
    when(timeProvider.getTimeInMillis()).thenReturn(liveTimeMillis);

    assertThat(forkChoice.prepareForBlockProduction(proposalSlot, BlockProductionPerformance.NOOP))
        .isCompleted();
    assertThat(recentChainData.getCurrentSlot()).contains(proposalSlot);

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, fromNetwork);

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(
            UInt64.valueOf(message.getPayloadTimelinessCommitteePositions().orElseThrow().size()));
  }

  @ParameterizedTest
  @CsvSource({"true, 0", "true, 120", "true, 500", "false, 0", "false, 120", "false, 500"})
  void onPayloadAttestationMessage_shouldNotCountPreviousSlotVotes(
      final boolean fromNetwork, final int millisIntoNextSlot) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(2));
    storageSystem
        .chainUpdater()
        .setTimeMillis(recentChainData.getStore().getTimeInMillis().plus(millisIntoNextSlot));

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, fromNetwork);

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  @ParameterizedTest
  @CsvSource({"true, 0", "true, 120", "true, 500", "false, 0", "false, 120", "false, 500"})
  void onPayloadAttestationMessage_shouldNotCountPreviousSlotVotesWhenStoreHasNotTicked(
      final boolean fromNetwork, final int millisIntoNextSlot) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);
    final UInt64 nextSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(
            block.getSlot().plus(ONE), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis())
        .thenReturn(nextSlotStartTimeMillis.plus(millisIntoNextSlot));
    assertThat(recentChainData.getCurrentSlot()).contains(block.getSlot());

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, fromNetwork);

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onPayloadAttestationMessage_shouldNotCountFutureSlotVotes(final boolean fromNetwork) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);
    final UInt64 blockStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(blockStartTimeMillis.minus(1));

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, fromNetwork);

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  @ParameterizedTest
  @CsvSource({
    "true, false, 500",
    "true, false, 1",
    "false, false, 500",
    "false, false, 1",
    "true, true, 500",
    "true, true, 1",
    "false, true, 500",
    "false, true, 1"
  })
  void onPayloadAttestationMessage_shouldDeferEarlyVotesUntilLiveSlotStarts(
      final boolean fromNetwork, final boolean earlyProductionTick, final int millisBeforeSlot) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = chainBuilder.generateBlockAtSlot(ONE);
    final StoreTransaction transaction = recentChainData.startStoreTransaction();
    transaction.putBlockAndState(
        block.getBlock(),
        block.getState(),
        spec.calculateBlockCheckpoints(block.getState()),
        Optional.empty(),
        Optional.empty());
    assertThat(transaction.commit()).isCompleted();
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork);
    final AggregatingPayloadAttestationPool pool = createPayloadAttestationPool();
    final List<PayloadAttestationMessage> relayedMessages = new ArrayList<>();
    pool.subscribeOperationAdded(
        (addedMessage, result, remote) -> relayedMessages.add(addedMessage));
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    final UInt64 earlyTimeMillis = slotStartTimeMillis.minus(millisBeforeSlot);
    storageSystem.chainUpdater().setTimeMillis(earlyTimeMillis);
    when(timeProvider.getTimeInMillis()).thenReturn(earlyTimeMillis);
    if (earlyProductionTick) {
      assertThat(
              forkChoice.prepareForBlockProduction(
                  block.getSlot(), BlockProductionPerformance.NOOP))
          .isCompleted();
      assertThat(recentChainData.getCurrentSlot()).contains(block.getSlot());
    }

    assertThat(
            safeJoin(
                fromNetwork
                    ? pool.addRemote(message.getMessage(), Optional.empty())
                    : pool.addLocal(message.getMessage())))
        .isEqualTo(InternalValidationResult.ACCEPT);
    assertThat(safeJoin(pool.addRemote(message.getMessage(), Optional.empty())).isIgnore())
        .isTrue();
    assertThat(relayedMessages).containsExactly(message.getMessage());
    assertThat(pool.getPayloadAttestations(block.getState())).isNotEmpty();

    forkChoice.onTick(earlyTimeMillis, Optional.empty());

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);

    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis);
    forkChoice.onTick(slotStartTimeMillis, Optional.empty());

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(
            UInt64.valueOf(message.getPayloadTimelinessCommitteePositions().orElseThrow().size()));
    assertThat(relayedMessages).containsExactly(message.getMessage());
  }

  @Test
  void onTick_shouldNotScanFutureDeferredPayloadAttestations() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final UInt64 earlyTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis())
            .minus(500);
    when(timeProvider.getTimeInMillis()).thenReturn(earlyTimeMillis);
    final AtomicInteger inspectedMessages = new AtomicInteger();
    for (int i = 0; i < 32; i++) {
      final ValidatablePayloadAttestationMessage message =
          spy(createPayloadAttestationMessage(block, true));
      doAnswer(
              invocation -> {
                inspectedMessages.incrementAndGet();
                return invocation.callRealMethod();
              })
          .when(message)
          .getData();
      forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, true);
    }
    inspectedMessages.set(0);

    for (int i = 0; i < 3; i++) {
      forkChoice.onTick(earlyTimeMillis, Optional.empty());
    }

    assertThat(inspectedMessages.get()).isZero();
  }

  @Test
  void onTick_shouldReplayPayloadAttestationsEnqueuedDuringSlotTransition() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis.minus(1));
    forkChoice.onPayloadAttestationMessage(
        createPayloadAttestationMessage(block, true), InternalValidationResult.ACCEPT, true);
    final ValidatablePayloadAttestationMessage message =
        spy(createPayloadAttestationMessage(block, true));
    doAnswer(
            invocation -> {
              when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis);
              forkChoice.onTick(slotStartTimeMillis, Optional.empty());
              return invocation.callRealMethod();
            })
        .doCallRealMethod()
        .when(message)
        .getData();

    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, true);
    verify(message, never()).getPayloadTimelinessCommitteePositions();

    forkChoice.onTick(slotStartTimeMillis, Optional.empty());

    verify(message).getPayloadTimelinessCommitteePositions();
  }

  @Test
  void onTick_shouldKeepFuturePayloadAttestationsAfterReplayingDueMessages() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState firstBlock = storageSystem.chainUpdater().advanceChain(ONE);
    final UInt64 firstSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(firstBlock.getSlot(), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(firstSlotStartTimeMillis.minus(1));
    forkChoice.onPayloadAttestationMessage(
        createPayloadAttestationMessage(firstBlock, true), InternalValidationResult.ACCEPT, true);
    final SignedBlockAndState secondBlock =
        storageSystem.chainUpdater().advanceChain(UInt64.valueOf(2));
    final ValidatablePayloadAttestationMessage futureMessage =
        spy(createPayloadAttestationMessage(secondBlock, true));
    final UInt64 secondSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(secondBlock.getSlot(), recentChainData.getGenesisTimeMillis());
    final UInt64 earlyTimeMillis = secondSlotStartTimeMillis.minus(1);
    when(timeProvider.getTimeInMillis()).thenReturn(earlyTimeMillis);
    forkChoice.onPayloadAttestationMessage(futureMessage, InternalValidationResult.ACCEPT, true);
    forkChoice.onTick(earlyTimeMillis, Optional.empty());
    clearInvocations(futureMessage);

    forkChoice.onTick(earlyTimeMillis, Optional.empty());
    forkChoice.onTick(earlyTimeMillis, Optional.empty());

    verifyNoInteractions(futureMessage);
    when(timeProvider.getTimeInMillis()).thenReturn(secondSlotStartTimeMillis);
    forkChoice.onTick(secondSlotStartTimeMillis, Optional.empty());

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(secondBlock.getRoot()))
        .isEqualTo(
            UInt64.valueOf(
                futureMessage.getPayloadTimelinessCommitteePositions().orElseThrow().size()));
  }

  @Test
  void onTick_shouldNotReplayDeferredPayloadAttestationsMoreThanOnce() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, true);
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis.minus(1));
    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, true);
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis);
    forkChoice.onTick(slotStartTimeMillis, Optional.empty());
    final ForkChoiceStrategy strategy = recentChainData.getStore().getForkChoiceStrategy();
    assertThat(strategy.getPayloadAvailabilityYesCount(block.getRoot())).isGreaterThan(ZERO);
    assertThat(strategy.getPayloadDataAvailabilityYesCount(block.getRoot())).isGreaterThan(ZERO);

    strategy.onPayloadTimelinessCommitteeVote(
        block.getRoot(),
        message.getPayloadTimelinessCommitteePositions().orElseThrow(),
        false,
        false);
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis.plus(1));
    forkChoice.onTick(slotStartTimeMillis.plus(1), Optional.empty());

    assertThat(strategy.getPayloadAvailabilityYesCount(block.getRoot())).isEqualTo(ZERO);
    assertThat(strategy.getPayloadDataAvailabilityYesCount(block.getRoot())).isEqualTo(ZERO);
  }

  @Test
  void onTick_shouldDiscardDeferredPayloadAttestationsWhenTheirSlotWasSkipped() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, true);
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis.minus(1));
    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, true);
    final UInt64 nextSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(
            block.getSlot().increment(), recentChainData.getGenesisTimeMillis());

    when(timeProvider.getTimeInMillis()).thenReturn(nextSlotStartTimeMillis);
    forkChoice.onTick(nextSlotStartTimeMillis, Optional.empty());

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  @Test
  void onPayloadAttestationMessage_shouldNotDeferVotesBeyondNextSlot() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(UInt64.valueOf(2));
    final ValidatablePayloadAttestationMessage message =
        createPayloadAttestationMessage(block, true);
    when(timeProvider.getTimeInMillis()).thenReturn(recentChainData.getGenesisTimeMillis());
    forkChoice.onPayloadAttestationMessage(message, InternalValidationResult.ACCEPT, true);
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());

    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTimeMillis);
    forkChoice.onTick(slotStartTimeMillis, Optional.empty());

    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onPayloadAttestationMessage_shouldKeepLateVotesForGossipAndBlockInclusion(
      final boolean fromNetwork) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = storageSystem.chainUpdater().advanceChain(ONE);
    final PayloadAttestationMessage message =
        createPayloadAttestationMessage(block, fromNetwork).getMessage();
    final AggregatingPayloadAttestationPool pool = createPayloadAttestationPool();
    final List<PayloadAttestationMessage> relayedMessages = new ArrayList<>();
    pool.subscribeOperationAdded(
        (addedMessage, result, remote) -> relayedMessages.add(addedMessage));
    final BeaconState nextSlotState = chainBuilder.generateNextBlock().getState();
    storageSystem.chainUpdater().setCurrentSlot(nextSlotState.getSlot());
    storageSystem
        .chainUpdater()
        .setTimeMillis(recentChainData.getStore().getTimeInMillis().plus(120));

    final InternalValidationResult result =
        safeJoin(fromNetwork ? pool.addRemote(message, Optional.empty()) : pool.addLocal(message));

    assertThat(result).isEqualTo(InternalValidationResult.ACCEPT);
    assertThat(relayedMessages).containsExactly(message);
    assertThat(pool.getPayloadAttestationsForBlock(nextSlotState, block.getRoot()))
        .singleElement()
        .satisfies(attestation -> assertThat(attestation.getData()).isEqualTo(message.getData()));
    assertThat(
            recentChainData
                .getStore()
                .getForkChoiceStrategy()
                .getPayloadAttesterCount(block.getRoot()))
        .isEqualTo(ZERO);
  }

  private AggregatingPayloadAttestationPool createPayloadAttestationPool() {
    final AggregatingPayloadAttestationPool pool =
        new AggregatingPayloadAttestationPool(
            spec,
            new PayloadAttestationMessageGossipValidator(
                spec,
                new GossipValidationHelper(spec, timeProvider, recentChainData, metricsSystem),
                AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.NOOP),
                Map.of()),
            new PoolFactory(metricsSystem).createPendingPoolForPayloadAttestations(spec, 10_000),
            metricsSystem);
    pool.subscribeValidatedOperationAdded(forkChoice::onPayloadAttestationMessage);
    return pool;
  }

  private ValidatablePayloadAttestationMessage createPayloadAttestationMessage(
      final SignedBlockAndState block, final boolean fromNetwork) {
    final SchemaDefinitionsGloas schemas =
        SchemaDefinitionsGloas.required(spec.atSlot(block.getSlot()).getSchemaDefinitions());
    final PayloadAttestationMessage message =
        schemas
            .getPayloadAttestationMessageSchema()
            .create(
                UInt64.valueOf(spec.getPtc(block.getState(), block.getSlot()).getInt(0)),
                schemas
                    .getPayloadAttestationDataSchema()
                    .create(block.getRoot(), block.getSlot(), true, true),
                dataStructureUtil.randomSignature());
    final ValidatablePayloadAttestationMessage validatableMessage =
        fromNetwork
            ? ValidatablePayloadAttestationMessage.fromNetwork(message)
            : ValidatablePayloadAttestationMessage.fromValidator(message);
    validatableMessage.calculatePayloadTimelinessCommitteePositions(spec, block.getState());
    return validatableMessage;
  }

  @Test
  void payloadAttestationsFromBlock_shouldExpandVotesForDuplicatedPtcValidators() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());

    final UInt64 slot = UInt64.ONE;
    final BeaconState attestedBlockState = mock(BeaconState.class);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
    final PayloadAttestationData data =
        schemaDefinitions
            .getPayloadAttestationDataSchema()
            .create(dataStructureUtil.randomBytes32(), slot, true, true);
    final PayloadAttestation payloadAttestation =
        schemaDefinitions
            .getPayloadAttestationSchema()
            .create(
                schemaDefinitions
                    .getPayloadAttestationSchema()
                    .getAggregationBitsSchema()
                    .ofBits(0),
                data,
                dataStructureUtil.randomSignature());

    doReturn(IntList.of(42, 1, 42, 2, 42)).when(spec).getPtc(attestedBlockState, slot);

    final List<ValidatablePayloadAttestationMessage> messages =
        forkChoice.getPayloadAttestationMessagesFromBlock(attestedBlockState, payloadAttestation);

    assertThat(messages).hasSize(1);
    assertThat(messages.get(0).getValidatorIndex()).isEqualTo(UInt64.valueOf(42));
    assertThat(
            messages.get(0).calculatePayloadTimelinessCommitteePositions(spec, attestedBlockState))
        .isEqualTo(IntSet.of(0, 2, 4));
  }

  @ParameterizedTest
  @ValueSource(ints = {2, 3})
  void payloadAttestationsFromBlock_shouldOnlyCountVotesForParentSlotWhenStateIsEvicted(
      final int childSlot) {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)),
        StoreConfig.builder().stateCacheSize(1).build());

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    importPayload(parent);

    final SchemaDefinitionsGloas schemas =
        SchemaDefinitionsGloas.required(spec.atSlot(ONE).getSchemaDefinitions());
    final UInt64 attestationSlot = UInt64.valueOf(childSlot - 1);
    final PayloadAttestation payloadAttestation =
        schemas
            .getPayloadAttestationSchema()
            .create(
                schemas.getPayloadAttestationSchema().getAggregationBitsSchema().ofBits(0),
                schemas
                    .getPayloadAttestationDataSchema()
                    .create(parent.getRoot(), attestationSlot, true, true),
                BLSSignature.empty());
    final SignedBlockAndState child =
        chainBuilder.generateBlockAtSlot(
            UInt64.valueOf(childSlot),
            BlockOptions.create()
                .setPayloadAttestations(
                    BeaconBlockBodySchemaGloas.required(
                            spec.atSlot(UInt64.valueOf(childSlot))
                                .getSchemaDefinitions()
                                .getBeaconBlockBodySchema())
                        .getPayloadAttestationsSchema()
                        .of(payloadAttestation)));

    importBlock(child);

    assertThat(recentChainData.getStore().getBlockStateIfAvailable(parent.getRoot())).isEmpty();
    final IntList ptc = spec.getPtc(child.getState(), attestationSlot);
    final long matchingPositions = ptc.intStream().filter(index -> index == ptc.getInt(0)).count();
    assertThat(matchingPositions).isPositive();
    assertThat(
            recentChainData
                .getUpdatableForkChoiceStrategy()
                .orElseThrow()
                .getPayloadAttesterCount(parent.getRoot()))
        .isEqualTo(UInt64.valueOf(childSlot == 2 ? matchingPositions : 0));
  }

  @Test
  void prepareForBlockProduction_shouldUseEmptyParentWhenPtcVotesDataUnavailable() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());

    final UInt64 parentSlot = UInt64.ONE;
    final UInt64 proposalSlot = parentSlot.plus(ONE);
    final SignedBlockAndState parentBlock = storageSystem.chainUpdater().advanceChain(parentSlot);
    final ForkChoiceStrategy strategy = recentChainData.getStore().getForkChoiceStrategy();
    final int threshold =
        SpecConfigGloas.required(spec.atSlot(parentSlot).getConfig())
            .getDataAvailabilityTimelyThreshold();
    strategy.onPayloadTimelinessCommitteeVote(
        parentBlock.getRoot(), ptcPositions(threshold + 1), true, false);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(proposalSlot);

    final ChainHead blockProductionHead =
        safeJoin(
            forkChoice.prepareForBlockProduction(proposalSlot, BlockProductionPerformance.NOOP));

    assertThat(blockProductionHead.getRoot()).isEqualTo(parentBlock.getRoot());
    assertThat(blockProductionHead.getPayloadStatus())
        .isEqualTo(ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY);
  }

  @Test
  void prepareForBlockProduction_shouldUseEmptyParentWhenPtcVotesPayloadUntimely() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());

    final UInt64 parentSlot = UInt64.ONE;
    final UInt64 proposalSlot = parentSlot.plus(ONE);
    final SignedBlockAndState parentBlock = storageSystem.chainUpdater().advanceChain(parentSlot);
    final ForkChoiceStrategy strategy = recentChainData.getStore().getForkChoiceStrategy();
    final int threshold =
        SpecConfigGloas.required(spec.atSlot(parentSlot).getConfig()).getPayloadTimelyThreshold();
    strategy.onPayloadTimelinessCommitteeVote(
        parentBlock.getRoot(), ptcPositions(threshold + 1), false, true);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(proposalSlot);

    final ChainHead blockProductionHead =
        safeJoin(
            forkChoice.prepareForBlockProduction(proposalSlot, BlockProductionPerformance.NOOP));

    assertThat(blockProductionHead.getRoot()).isEqualTo(parentBlock.getRoot());
    assertThat(blockProductionHead.getPayloadStatus())
        .isEqualTo(ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY);
  }

  @Test
  void onBlock_shouldUpdateVotesBasedOnAttesterSlashingEquivocationsInBlocks() {
    final ChainBuilder forkChain = chainBuilder.fork();
    final SignedBlockAndState forkBlock =
        forkChain.generateNextBlock(
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));
    // eventually better chain with an empty block
    final SignedBlockAndState betterBlock = chainBuilder.generateNextBlock(1);

    importBlock(forkBlock);

    // Should automatically follow the fork as it is the only one imported
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock.getRoot());

    // Add an attestation for the fork so that it initially has higher weight
    // Otherwise ties are split based on the hash which is too hard to control in the test
    final BlockOptions forkBlockOptions = BlockOptions.create();
    final List<Attestation> forkAttestations =
        forkChain.streamValidAttestationsWithTargetBlock(forkBlock).limit(2).toList();
    forkAttestations.forEach(forkBlockOptions::addAttestation);
    final SignedBlockAndState forkBlock1 = forkChain.generateNextBlock(forkBlockOptions);
    importBlock(forkBlock1);

    // The fork is still the only option so gets selected
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Now import what will become the canonical chain
    importBlock(betterBlock);
    // Process head to ensure we clear any additional proposer weighting for this first block.
    // Should still pick forkBlock as it's the best option even though we have a competing chain
    processHead(ONE);
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Import a block with one attestation on what will be better chain
    final BlockOptions options = BlockOptions.create();
    chainBuilder
        .streamValidAttestationsWithTargetBlock(betterBlock)
        .limit(1)
        .forEach(options::addAttestation);
    final SignedBlockAndState blockWithAttestations = chainBuilder.generateNextBlock(options);
    importBlock(blockWithAttestations);

    // Haven't run fork choice so won't have re-orged yet - fork still has more applied votes
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Verify that fork is still better
    processHead(blockWithAttestations.getSlot());
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // Add 2 AttesterSlashing on betterBlock chain, so it will become finally better
    final BlockOptions options2 = BlockOptions.create();
    forkAttestations.forEach(
        attestation ->
            options2.addAttesterSlashing(
                chainBuilder.createAttesterSlashingForAttestation(attestation, forkBlock)));
    final SignedBlockAndState blockWithAttesterSlashings = chainBuilder.generateNextBlock(options2);
    importBlock(blockWithAttesterSlashings);

    // Haven't run fork choice so won't have re-orged yet - fork still has more applied votes
    assertThat(recentChainData.getBestBlockRoot()).contains(forkBlock1.getRoot());

    // When attester slashings are applied we should switch away from the fork to our better chain
    processHead(blockWithAttesterSlashings.getSlot());

    assertThat(recentChainData.getBestBlockRoot()).contains(blockWithAttesterSlashings.getRoot());
  }

  @Test
  void onBlock_shouldNotProcessAttestationsForBlocksThatDoNotYetExist() {
    final ChainBuilder forkChain = chainBuilder.fork();
    // Create a fork block, but don't import it.
    final SignedBlockAndState forkBlock =
        forkChain.generateBlockAtSlot(
            UInt64.valueOf(2),
            BlockOptions.create()
                .setEth1Data(new Eth1Data(Bytes32.ZERO, UInt64.valueOf(6), Bytes32.ZERO)));

    // Now create the canonical chain and import.
    final List<SignedBlockAndState> betterChain = chainBuilder.generateBlocksUpToSlot(3);
    betterChain.forEach(this::importBlock);

    // And create a block containing an attestation for forkBlock
    final BlockOptions options = BlockOptions.create();
    final Attestation attestation =
        chainBuilder
            .streamValidAttestationsWithTargetBlock(forkBlock)
            .findFirst()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Failed to create attestation for block "
                            + forkBlock.getRoot()
                            + " genesis root: "
                            + genesis.getRoot()
                            + " chain head: "
                            + chainBuilder.getLatestBlockAndState().getRoot()
                            + " fork block: "
                            + forkBlock.getRoot()
                            + " validators: "
                            + chainBuilder.getValidatorKeys().stream()
                                .map(BLSKeyPair::getPublicKey)
                                .map(BLSPublicKey::toString)
                                .collect(Collectors.joining(", "))));
    options.addAttestation(attestation);
    final SignedBlockAndState blockWithAttestations =
        chainBuilder.generateBlockAtSlot(UInt64.valueOf(4), options);
    importBlock(blockWithAttestations);

    // Apply these votes
    processHead(blockWithAttestations.getSlot());
    assertThat(recentChainData.getBestBlockRoot()).contains(blockWithAttestations.getRoot());

    // Now we import the fork block
    importBlock(forkBlock);

    // Then we get a later attestation from the same validator pointing to a different chain
    final UInt64 updatedAttestationSlot =
        applyAttestationFromValidator(UInt64.ZERO, blockWithAttestations);

    // And we should be able to apply the new weightings without making the fork block's weight
    // negative
    assertDoesNotThrow(() -> forkChoice.processHead(updatedAttestationSlot));
  }

  @Test
  void onBlock_shouldHandleNonCanonicalBlockThatUpdatesJustifiedCheckpoint() {
    // If the new block is not the child of the current head block we use `ProtoArray.findHead`
    // to check if it should become the new head.  If importing that block caused the justified
    // checkpoint to be updated, then the justified epoch in ProtoArray won't match the justified
    // epoch of the new head so it considers the head invalid.  Normally that update is done when
    // applying pending votes.

    final ChainUpdater chainUpdater = storageSystem.chainUpdater();
    final UInt64 epoch4StartSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(4));

    justifyEpoch(chainUpdater, 2);

    // Update ProtoArray to avoid the special case of considering the anchor
    // epoch as allowing all nodes to be a valid head.
    processHead(epoch4StartSlot);

    prepEpochForJustification(chainUpdater, epoch4StartSlot);

    // Switch head to a different fork so the next block has to use findHead
    chainUpdater.updateBestBlock(chainBuilder.fork().generateNextBlock());

    final SignedBlockAndState epoch4Block = chainBuilder.generateBlockAtSlot(epoch4StartSlot);
    importBlock(epoch4Block);

    // Should now have justified epoch 3
    assertThat(recentChainData.getJustifiedCheckpoint())
        .map(Checkpoint::getEpoch)
        .contains(UInt64.valueOf(3));

    // The only block with the newly justified checkpoint is epoch4Block so it should become head
    assertThat(recentChainData.getBestBlockRoot()).contains(epoch4Block.getRoot());
  }

  @Test
  void onBlock_shouldSendForkChoiceUpdatedNotification() {
    final SignedBlockAndState blockAndState = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(blockAndState.getSlot());
    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            blockAndState.getBlock(),
            Optional.empty(),
            BlockBroadcastValidator.NOOP,
            executionLayer);
    assertBlockImportedSuccessfully(importResult, false);

    assertForkChoiceUpdateNotification(blockAndState, false);
  }

  @Test
  void onBlock_shouldNotOptimisticallyImportRecentMergeBlock() {
    final SignedBlockAndState epoch4Block = generateMergeBlock();
    // make EL returning SYNCING
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);

    importBlockAndAssertFailure(
        epoch4Block, FailureReason.FAILED_EXECUTION_PAYLOAD_EXECUTION_SYNCING);
  }

  @Test
  void onBlock_shouldNotOptimisticallyImportOnELFailure() {
    doMerge();
    UInt64 slotToImport = recentChainData.getHeadSlot().plus(1);

    // make EL returning low level error
    executionLayer.setPayloadStatus(
        PayloadStatus.failedExecution(new RuntimeException("net error")));

    // generate block which finalize epoch 2
    final SignedBlockAndState epoch4Block = chainBuilder.generateBlockAtSlot(slotToImport);
    importBlockAndAssertFailure(epoch4Block, FailureReason.FAILED_EXECUTION_PAYLOAD_EXECUTION);
  }

  @Test
  void onBlock_shouldNotOptimisticallyImportInvalidExecutionPayload() {
    doMerge();
    UInt64 slotToImport = prepFinalizeEpoch(2);

    final SignedBlockAndState epoch4Block = chainBuilder.generateBlockAtSlot(slotToImport);
    importBlock(epoch4Block);

    // make EL returning INVALID
    executionLayer.setPayloadStatus(PayloadStatus.invalid(Optional.empty(), Optional.empty()));

    storageSystem.chainUpdater().setCurrentSlot(slotToImport.increment());
    importBlockAndAssertFailure(
        chainBuilder.generateNextBlock(), FailureReason.FAILED_STATE_TRANSITION);
    verify(debugDataDumper)
        .saveInvalidBlock(
            eq(chainBuilder.getLatestBlockAndState().getBlock()),
            eq(FailureReason.FAILED_STATE_TRANSITION.toString()),
            any());
  }

  @Test
  void onBlock_shouldChangeForkChoiceForLatestValidHashOnInvalidExecutionPayload() {
    doMerge();
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.ACCEPTED);
    final UInt64 slotToImport = prepFinalizeEpoch(2);
    final SignedBlockAndState epoch4Block = chainBuilder.generateBlockAtSlot(slotToImport);
    importBlock(epoch4Block);

    // Make an optimistic chain
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);
    final SignedBlockAndState maybeValidBlock = chainBuilder.generateNextBlock();
    storageSystem.chainUpdater().setCurrentSlot(maybeValidBlock.getSlot());
    importBlockOptimistically(maybeValidBlock);

    storageSystem.chainUpdater().setCurrentSlot(maybeValidBlock.getSlot().increment());
    importBlockOptimistically(chainBuilder.generateNextBlock());

    final SignedBlockAndState latestOptimisticBlock = chainBuilder.generateNextBlock();
    storageSystem.chainUpdater().setCurrentSlot(latestOptimisticBlock.getSlot());
    importBlockOptimistically(latestOptimisticBlock);
    assertHeadIsOptimistic(latestOptimisticBlock);
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getChainHeads().get(0).getRoot())
        .isEqualTo(latestOptimisticBlock.getRoot());

    // make EL returning INVALID with latestValidHash in the past (maybeValidBlock)
    executionLayer.setPayloadStatus(
        PayloadStatus.invalid(
            Optional.of(maybeValidBlock.getExecutionBlockHash().get()), Optional.empty()));
    storageSystem.chainUpdater().setCurrentSlot(latestOptimisticBlock.getSlot().increment());
    SignedBlockAndState invalidBlock = chainBuilder.generateNextBlock();
    importBlockAndAssertFailure(invalidBlock, FailureReason.FAILED_STATE_TRANSITION);
    assertThat(forkChoice.processHead(invalidBlock.getSlot())).isCompleted();
    verify(debugDataDumper)
        .saveInvalidBlock(
            eq(invalidBlock.getBlock()),
            eq(FailureReason.FAILED_STATE_TRANSITION.toString()),
            any());
    assertHeadIsOptimistic(maybeValidBlock);
    assertThat(forkChoiceStrategy.getChainHeads().get(0).getRoot())
        .isEqualTo(maybeValidBlock.getRoot());
  }

  @Test
  void onBlock_shouldNotifyOptimisticSyncChangeOnlyWhenImportingOnCanonicalHead() {
    doMerge();
    UInt64 slotToImport = prepFinalizeEpoch(2);

    // since protoArray initializes with optimistic nodes,
    // we expect a first notification to be optimistic false
    verify(optimisticSyncStateTracker).onOptimisticHeadChanged(false);

    final SignedBlockAndState epoch4Block = chainBuilder.generateBlockAtSlot(slotToImport);
    importBlock(epoch4Block);

    slotToImport = prepFinalizeEpoch(4);

    // make EL returning SYNCING
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);

    // generate block which finalize epoch 4
    final SignedBlockAndState epoch6Block = chainBuilder.generateBlockAtSlot(slotToImport);
    importBlockOptimistically(epoch6Block);

    verify(optimisticSyncStateTracker).onOptimisticHeadChanged(true);

    UInt64 forkSlot = slotToImport.increment();

    storageSystem.chainUpdater().setCurrentSlot(forkSlot);

    ChainBuilder alternativeChain = chainBuilder.fork();

    // make EL returning SYNCING
    executionLayer.setPayloadStatus(PayloadStatus.VALID);

    importBlock(chainBuilder.generateBlockAtSlot(forkSlot));

    verify(optimisticSyncStateTracker, times(2)).onOptimisticHeadChanged(false);

    // builds atop the canonical chain
    storageSystem.chainUpdater().setCurrentSlot(forkSlot.plus(1));
    importBlock(chainBuilder.generateBlockAtSlot(forkSlot.plus(1)));

    processHead(forkSlot.plus(1));

    // make EL returning SYNCING
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);

    // import a fork which won't be canonical
    importBlockOptimistically(alternativeChain.generateBlockAtSlot(forkSlot));

    // no notification is expected
    verifyNoMoreInteractions(optimisticSyncStateTracker);
  }

  @Test
  void onBlock_shouldUpdateProposerBoostRootToFirstBlock() {
    final ChainBuilder forkChain = chainBuilder.fork();

    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    final SignedBlockAndState forkBlock = forkChain.generateNextBlock();

    final BlockOptions forkBlockOptions = BlockOptions.create();
    final List<Attestation> forkAttestations =
        forkChain.streamValidAttestationsWithTargetBlock(forkBlock).limit(2).toList();
    forkAttestations.forEach(forkBlockOptions::addAttestation);
    final SignedBlockAndState forkBlock1 = forkChain.generateNextBlock(forkBlockOptions);

    importBlock(block);
    importBlock(forkBlock);
    importBlock(forkBlock1);

    // proposer boost is given to the first block despite the fork chain having bigger weight
    assertThat(recentChainData.getStore().getProposerBoostRoot()).hasValue(block.getRoot());
  }

  @Nested
  @TestSpecContext(milestone = {SpecMilestone.ELECTRA, SpecMilestone.FULU, SpecMilestone.GLOAS})
  class BlockTimelinessTests {

    @BeforeEach
    void setup(final SpecContext specContext) {
      setupWithSpec(specContext.getSpec());
    }

    @TestTemplate
    void onBlock_shouldBeTimelyJustBeforeLiveDeadlineWithoutTick() {
      assertTimelinessAtLiveDeadline(-1, true);
    }

    @TestTemplate
    void onBlock_shouldBeLateAtLiveDeadlineWithoutTick() {
      assertTimelinessAtLiveDeadline(0, false);
    }

    @TestTemplate
    void onBlock_shouldBeLateAfterLiveDeadlineWithoutTick() {
      assertTimelinessAtLiveDeadline(1, false);
    }

    private void assertTimelinessAtLiveDeadline(
        final int offsetMillis, final boolean expectedTimely) {
      final SignedBlockAndState block = chainBuilder.generateNextBlock();
      final UInt64 slotStartTime =
          spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
      final int deadline =
          spec.atSlot(block.getSlot()).getForkChoiceUtil().getAttestationDueMillis();
      final UInt64 storeTime = slotStartTime.plus(deadline - 250);
      storageSystem.chainUpdater().setTimeMillis(storeTime);
      final StubTimeProvider liveClock =
          StubTimeProvider.withTimeInMillis(slotStartTime.plus(deadline + offsetMillis));
      when(timeProvider.getTimeInMillis()).thenAnswer(__ -> liveClock.getTimeInMillis());

      assertBlockImportedSuccessfully(
          forkChoice.onBlock(
              block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer),
          false);

      assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
          .contains(
              new BlockTimeliness(
                  expectedTimely,
                  spec.atSlot(block.getSlot()).getMilestone() == SpecMilestone.GLOAS));
      assertThat(recentChainData.getStore().getProposerBoostRoot())
          .isEqualTo(expectedTimely ? Optional.of(block.getRoot()) : Optional.empty());
      assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
    }

    @TestTemplate
    void onBlock_shouldNotBoostWhenLiveClockAdvancesToNextSlotWithoutTick() {
      final SignedBlockAndState block = chainBuilder.generateNextBlock();
      storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
      final UInt64 storeTime = recentChainData.getStore().getTimeInMillis();
      final StubTimeProvider liveClock = StubTimeProvider.withTimeInMillis(storeTime);
      when(timeProvider.getTimeInMillis()).thenAnswer(__ -> liveClock.getTimeInMillis());
      final SafeFuture<BroadcastValidationResult> validationResult = new SafeFuture<>();
      when(blockBroadcastValidator.getResult()).thenReturn(validationResult);

      final SafeFuture<BlockImportResult> importResult =
          forkChoice.onBlock(
              block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
      assertThatSafeFuture(importResult).isNotDone();

      liveClock.advanceTimeByMillis(spec.getSlotDurationMillis(block.getSlot()));
      validationResult.complete(BroadcastValidationResult.SUCCESS);

      assertBlockImportedSuccessfully(importResult, false);
      assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
          .contains(
              new BlockTimeliness(
                  spec.atSlot(block.getSlot()).getMilestone() == SpecMilestone.FULU, false));
      assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
      assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
    }

    @TestTemplate
    void onBlock_shouldBoostEarlyBlockWhenStoreAlreadyAdvanced() {
      final SignedBlockAndState block = chainBuilder.generateNextBlock();
      storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
      final UInt64 storeTime = recentChainData.getStore().getTimeInMillis();
      when(timeProvider.getTimeInMillis()).thenReturn(storeTime.minus(1));

      assertBlockImportedSuccessfully(
          forkChoice.onBlock(
              block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer),
          false);

      assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
          .contains(
              new BlockTimeliness(
                  true, spec.atSlot(block.getSlot()).getMilestone() == SpecMilestone.GLOAS));
      assertThat(recentChainData.getStore().getProposerBoostRoot()).contains(block.getRoot());
      assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
    }

    @TestTemplate
    void onBlock_shouldNotBoostBlockWhenValidationCompletesInLaterSlot() {
      final SignedBlockAndState block = chainBuilder.generateNextBlock();
      storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
      final SafeFuture<BroadcastValidationResult> validationResult = new SafeFuture<>();
      when(blockBroadcastValidator.getResult()).thenReturn(validationResult);

      final SafeFuture<BlockImportResult> importResult =
          forkChoice.onBlock(
              block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
      assertThatSafeFuture(importResult).isNotDone();

      tickToSlot(block.getSlot().increment());
      validationResult.complete(BroadcastValidationResult.SUCCESS);

      assertBlockImportedSuccessfully(importResult, false);
      assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
      if (spec.atSlot(block.getSlot()).getMilestone() == SpecMilestone.FULU) {
        // DA completed in the block's slot, but that must not grant the next slot's boost.
        assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
            .contains(new BlockTimeliness(true, false));
      } else {
        assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
            .contains(new BlockTimeliness(false, false));
      }
    }
  }

  @Test
  void onBlock_shouldRecordTimelinessWhenValidationCompletes() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
    final UInt64 storeTime = recentChainData.getStore().getTimeInMillis();
    final StubTimeProvider liveClock = StubTimeProvider.withTimeInMillis(storeTime);
    when(timeProvider.getTimeInMillis()).thenAnswer(__ -> liveClock.getTimeInMillis());
    final SafeFuture<BroadcastValidationResult> validationResult = new SafeFuture<>();
    when(blockBroadcastValidator.getResult()).thenReturn(validationResult);

    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertThatSafeFuture(importResult).isNotDone();

    liveClock.advanceTimeByMillis(
        spec.atSlot(block.getSlot()).getForkChoiceUtil().getAttestationDueMillis());
    validationResult.complete(BroadcastValidationResult.SUCCESS);

    assertBlockImportedSuccessfully(importResult, false);
    assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
        .contains(new BlockTimeliness(false, true));
    assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 1})
  void onBlock_shouldUseLiveClockForPtcTimelinessWithoutTick(final int offsetMillis) {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    final UInt64 slotStartTime =
        spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis());
    final int deadline =
        spec.atSlot(block.getSlot())
            .getForkChoiceUtil()
            .getPayloadAttestationDueMillis()
            .orElseThrow();
    final UInt64 storeTime = slotStartTime.plus(deadline - 250);
    storageSystem.chainUpdater().setTimeMillis(storeTime);
    when(timeProvider.getTimeInMillis()).thenReturn(slotStartTime.plus(deadline + offsetMillis));

    assertBlockImportedSuccessfully(
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer),
        false);

    assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
        .contains(new BlockTimeliness(false, offsetMillis < 0));
    assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
  }

  @Test
  void onBlock_shouldRecordFuluTimelinessWhenDataAvailabilityCompletesWithoutTick() {
    setupWithSpec(TestSpecFactory.createMinimalFulu());
    final SafeFuture<DataAndValidationResult<UInt64>> availabilityResult = new SafeFuture<>();
    spec.reinitializeForTesting(
        block -> blobSidecarsAvailabilityChecker,
        block ->
            new AvailabilityChecker<>() {
              @Override
              public boolean initiateDataAvailabilityCheck() {
                return true;
              }

              @Override
              public SafeFuture<DataAndValidationResult<UInt64>> getAvailabilityCheckResult() {
                return availabilityResult;
              }
            },
        KZG.DISABLED);
    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
    final UInt64 storeTime = recentChainData.getStore().getTimeInMillis();
    final StubTimeProvider liveClock = StubTimeProvider.withTimeInMillis(storeTime);
    when(timeProvider.getTimeInMillis()).thenAnswer(__ -> liveClock.getTimeInMillis());

    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertThatSafeFuture(importResult).isNotDone();
    assertThat(recentChainData.getBlockTimeliness(block.getRoot())).isEmpty();

    liveClock.advanceTimeByMillis(
        spec.atSlot(block.getSlot()).getForkChoiceUtil().getAttestationDueMillis());
    availabilityResult.complete(DataAndValidationResult.validResult(List.of()));

    assertBlockImportedSuccessfully(importResult, false);
    assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
        .contains(new BlockTimeliness(false, false));
    assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
  }

  @Test
  void onBlock_shouldKeepEarlyFuluDataAvailabilityTimelyWhenImportCompletesAfterDeadline() {
    assertEarlyFuluDataAvailabilityTimeliness(false);
  }

  @Test
  void onBlock_shouldNotBoostEarlyFuluDataAvailabilityWhenImportCompletesInNextLiveSlot() {
    assertEarlyFuluDataAvailabilityTimeliness(true);
  }

  private void assertEarlyFuluDataAvailabilityTimeliness(final boolean importInNextSlot) {
    setupWithSpec(TestSpecFactory.createMinimalFulu());
    final SignedBlockAndState block = chainBuilder.generateNextBlock();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
    final UInt64 storeTime = recentChainData.getStore().getTimeInMillis();
    final StubTimeProvider liveClock = StubTimeProvider.withTimeInMillis(storeTime.minus(1));
    when(timeProvider.getTimeInMillis()).thenAnswer(__ -> liveClock.getTimeInMillis());
    final SafeFuture<BroadcastValidationResult> validationResult = new SafeFuture<>();
    when(blockBroadcastValidator.getResult()).thenReturn(validationResult);

    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertThatSafeFuture(importResult).isNotDone();

    final int importOffset =
        importInNextSlot
            ? spec.getSlotDurationMillis(block.getSlot())
            : spec.atSlot(block.getSlot()).getForkChoiceUtil().getAttestationDueMillis() + 1;
    liveClock.advanceTimeByMillis(importOffset + 1);
    validationResult.complete(BroadcastValidationResult.SUCCESS);

    assertBlockImportedSuccessfully(importResult, false);
    assertThat(recentChainData.getBlockTimeliness(block.getRoot()))
        .contains(new BlockTimeliness(true, false));
    assertThat(recentChainData.getStore().getProposerBoostRoot())
        .isEqualTo(importInNextSlot ? Optional.empty() : Optional.of(block.getRoot()));
    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTime);
  }

  @Test
  void onBlock_shouldUpdateProposerBoostRootWhenDependentRootsMatch() {
    final UInt64 currentEpoch = getEpochAfterMinSeedLookahead();
    final UInt64 dependentSlot = getDependentSlotForEpoch(currentEpoch);
    final UInt64 importSlot = spec.computeStartSlotAtEpoch(currentEpoch);
    final UInt64 parentSlot = importSlot.minus(1);

    final SignedBlockAndState dependentBlock =
        storageSystem.chainUpdater().advanceChainUntil(dependentSlot);
    final ChainBuilder forkChain = chainBuilder.fork();

    final SignedBlockAndState canonicalHead =
        storageSystem.chainUpdater().advanceChainUntil(parentSlot);
    saveDivergentNextBlock(forkChain);
    final SignedBlockAndState forkParent = saveChainUntil(forkChain, parentSlot);

    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getAncestor(canonicalHead.getRoot(), dependentSlot))
        .contains(dependentBlock.getRoot());
    assertThat(forkChoiceStrategy.getAncestor(forkParent.getRoot(), dependentSlot))
        .contains(dependentBlock.getRoot());

    applyVotesToTargetBlock(canonicalHead);
    processHead(parentSlot);
    assertThat(recentChainData.getBestBlockRoot()).contains(canonicalHead.getRoot());

    tickToSlot(importSlot);
    final SignedBlockAndState forkBlock = forkChain.generateBlockAtSlot(importSlot);
    importBlock(forkBlock);

    assertThat(recentChainData.getStore().getProposerBoostRoot()).hasValue(forkBlock.getRoot());
  }

  @Test
  void onBlock_shouldNotUpdateProposerBoostRootWhenDependentRootsDiffer() {
    final ChainBuilder forkChain = chainBuilder.fork();
    final UInt64 currentEpoch = getEpochAfterMinSeedLookahead();
    final UInt64 dependentSlot = getDependentSlotForEpoch(currentEpoch);
    final UInt64 importSlot = spec.computeStartSlotAtEpoch(currentEpoch);
    final UInt64 parentSlot = importSlot.minus(1);

    saveDivergentNextBlock(forkChain);
    final SignedBlockAndState canonicalHead =
        storageSystem.chainUpdater().advanceChainUntil(parentSlot);
    final SignedBlockAndState forkParent = saveChainUntil(forkChain, parentSlot);

    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getAncestor(canonicalHead.getRoot(), dependentSlot))
        .isNotEqualTo(forkChoiceStrategy.getAncestor(forkParent.getRoot(), dependentSlot));

    applyVotesToTargetBlock(canonicalHead);
    processHead(parentSlot);
    assertThat(recentChainData.getBestBlockRoot()).contains(canonicalHead.getRoot());

    tickToSlot(importSlot);
    final SignedBlockAndState forkBlock = forkChain.generateBlockAtSlot(importSlot);
    importBlock(forkBlock);

    assertThat(recentChainData.getStore().getProposerBoostRoot()).isEmpty();
  }

  @Test
  void applyHead_shouldSendForkChoiceUpdatedNotification() {
    final SignedBlockAndState blockAndState = storageSystem.chainUpdater().advanceChainUntil(1);

    processHead(ONE);

    assertForkChoiceUpdateNotification(blockAndState, false);
  }

  @Test
  void applyHead_shouldSendForkChoiceUpdatedNotificationWhenOptimistic() {
    doMerge();
    finalizeEpoch(2);
    assertThat(recentChainData.isChainHeadOptimistic()).isFalse();

    final UInt64 nextBlockSlot = storageSystem.chainBuilder().getLatestSlot().plus(1);
    storageSystem.chainUpdater().setCurrentSlot(nextBlockSlot);
    final SignedBlockAndState blockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextBlockSlot);

    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);
    importBlockOptimistically(blockAndState);
    assertForkChoiceUpdateNotification(blockAndState, true);

    // Optimistic head should be tracked
    assertHeadIsOptimistic(blockAndState);

    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);
    processHead(recentChainData.getHeadSlot());

    assertForkChoiceUpdateNotification(blockAndState, true, times(2));
  }

  @Test
  void processHead_shouldValidateAncestorTransitionBlockWhenHeadNowValid() {
    doMerge();

    assertThat(forkChoice.processHead(recentChainData.getHeadSlot())).isCompleted();

    verify(transitionBlockValidator)
        .verifyAncestorTransitionBlock(recentChainData.getBestBlockRoot().orElseThrow());
  }

  @Test
  void onForkChoiceUpdatedResult_validGloasNode_shouldForwardExactHeadNode() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final RecentChainData recentChainData = mock(RecentChainData.class);
    final ForkChoiceStrategy forkChoiceStrategy = mock(ForkChoiceStrategy.class);
    final ForkChoice forkChoice =
        new ForkChoice(
            spec,
            timeProvider,
            eventThread,
            recentChainData,
            forkChoiceNotifier,
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            FastConfirmationTracker.NOOP,
            DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
            LateBlockReorgPreparationHandler.NOOP,
            debugDataDumper,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final Bytes32 blockRoot = Bytes32.random();
    final ForkChoiceNode emptyNode = ForkChoiceNode.createEmpty(blockRoot);

    when(recentChainData.getUpdatableForkChoiceStrategy())
        .thenReturn(Optional.of(forkChoiceStrategy));
    when(transitionBlockValidator.verifyAncestorTransitionBlock(blockRoot))
        .thenReturn(SafeFuture.completedFuture(PayloadValidationResult.VALID));

    forkChoice.onForkChoiceUpdatedResult(
        new ForkChoiceUpdatedResultNotification(
            new ForkChoiceState(
                emptyNode, ONE, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, Bytes32.ZERO, false),
            Optional.empty(),
            false,
            SafeFuture.completedFuture(
                new ForkChoiceUpdatedResult(PayloadStatus.VALID, Optional.empty()))));

    verify(forkChoiceStrategy)
        .onForkChoiceUpdatedResult(
            new SlotAndForkChoiceNode(ONE, emptyNode), PayloadStatus.VALID, false);
    verify(transitionBlockValidator).verifyAncestorTransitionBlock(blockRoot);
    verify(forkChoiceStrategy, never())
        .onExecutionPayloadResult(eq(blockRoot), eq(PayloadStatus.VALID), anyBoolean());
  }

  @Test
  void onForkChoiceUpdatedResult_invalidGloasNode_shouldForwardExactHeadNode() {
    setupWithSpec(TestSpecFactory.createMinimalGloas());
    final RecentChainData recentChainData = mock(RecentChainData.class);
    final ForkChoiceStrategy forkChoiceStrategy = mock(ForkChoiceStrategy.class);
    final ForkChoice forkChoice =
        new ForkChoice(
            spec,
            timeProvider,
            eventThread,
            recentChainData,
            forkChoiceNotifier,
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            FastConfirmationTracker.NOOP,
            DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
            LateBlockReorgPreparationHandler.NOOP,
            debugDataDumper,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    final Bytes32 blockRoot = Bytes32.random();
    final ForkChoiceNode emptyNode = ForkChoiceNode.createEmpty(blockRoot);
    final PayloadStatus invalidPayloadStatus =
        PayloadStatus.invalid(Optional.empty(), Optional.of("invalid payload"));

    when(recentChainData.getUpdatableForkChoiceStrategy())
        .thenReturn(Optional.of(forkChoiceStrategy));

    forkChoice.onForkChoiceUpdatedResult(
        new ForkChoiceUpdatedResultNotification(
            new ForkChoiceState(
                emptyNode, ONE, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, Bytes32.ZERO, false),
            Optional.empty(),
            false,
            SafeFuture.completedFuture(
                new ForkChoiceUpdatedResult(invalidPayloadStatus, Optional.empty()))));

    verify(forkChoiceStrategy)
        .onForkChoiceUpdatedResult(
            new SlotAndForkChoiceNode(ONE, emptyNode), invalidPayloadStatus, true);
    verify(forkChoiceStrategy, never())
        .onExecutionPayloadResult(eq(blockRoot), eq(invalidPayloadStatus), anyBoolean());
  }

  @Test
  void processHead_shouldMarkHeadInvalidAndRunForkChoiceWhenTransitionBlockFoundToBeInvalid() {
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);

    Bytes32 initialHeadRoot = recentChainData.getChainHead().orElseThrow().getRoot();

    doMerge(true);

    assertThat(recentChainData.isChainHeadOptimistic()).isTrue();

    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.VALID);
    final Bytes32 chainHeadRoot = recentChainData.getChainHead().orElseThrow().getRoot();
    when(transitionBlockValidator.verifyAncestorTransitionBlock(chainHeadRoot))
        .thenReturn(
            SafeFuture.completedFuture(
                new PayloadValidationResult(
                    PayloadStatus.invalid(Optional.empty(), Optional.empty()))));

    assertThat(recentChainData.getStore().containsBlock(chainHeadRoot)).isTrue();

    UInt64 headSlot = recentChainData.getHeadSlot();
    assertThat(forkChoice.processHead(headSlot)).isCompleted();

    // Chain head was marked invalid so removed from the store
    assertThat(recentChainData.getStore().containsBlock(chainHeadRoot)).isFalse();
    // Chain head reverted to the previous valid head
    assertThat(recentChainData.getChainHead().map(ChainHead::getRoot)).hasValue(initialHeadRoot);

    ArgumentCaptor<ForkChoiceState> forkChoiceStateCaptor =
        ArgumentCaptor.forClass(ForkChoiceState.class);

    verify(forkChoiceNotifier, times(2))
        .onForkChoiceUpdated(forkChoiceStateCaptor.capture(), eq(Optional.empty()));

    // EL should have been notified of the invalid head first and after that the valid
    // head
    List<ForkChoiceState> notifiedStates = forkChoiceStateCaptor.getAllValues();
    assertThat(notifiedStates.get(0).headBlock().blockRoot()).isEqualTo(chainHeadRoot);
    assertThat(notifiedStates.get(1).headBlock().blockRoot()).isEqualTo(initialHeadRoot);
  }

  @Test
  void processHead_shouldNotValidateAncestorTransitionBlockWhenHeadNotValid() {
    doMerge();
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);

    assertThat(forkChoice.processHead(recentChainData.getHeadSlot())).isCompleted();

    verifyNoInteractions(transitionBlockValidator);
  }

  @Test
  void onBlock_shouldUseLatestValidHashFromForkChoiceUpdated() {
    doMerge();
    finalizeEpoch(2);
    assertThat(recentChainData.isChainHeadOptimistic()).isFalse();

    final UInt64 nextBlockSlot = storageSystem.chainBuilder().getLatestSlot().plus(1);
    storageSystem.chainUpdater().setCurrentSlot(nextBlockSlot);
    final SignedBlockAndState blockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextBlockSlot);

    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);
    final SafeFuture<BlockImportResult> result =
        forkChoice.onBlock(
            blockAndState.getBlock(),
            Optional.empty(),
            BlockBroadcastValidator.NOOP,
            executionLayer);
    assertBlockImportedSuccessfully(result, true);

    assertForkChoiceUpdateNotification(blockAndState, true);

    // let's import a new block on top the optimistic head
    // let's make the EL return ACCEPTED on newPayload call but return INVALID on forkChoiceUpdated
    // call
    // INVALID will give us a lastValidHash corresponding to the previous block payload (imported
    // optimistically)

    executionLayer.setPayloadStatus(PayloadStatus.ACCEPTED);

    PayloadStatus invalidWithLastValidBlockHash =
        PayloadStatus.create(
            ExecutionPayloadStatus.INVALID,
            blockAndState
                .getBlock()
                .getMessage()
                .getBody()
                .getOptionalExecutionPayload()
                .map(ExecutionPayload::getBlockHash),
            Optional.empty());

    // first time, fork choice update block will be invalid and after that it will be valid
    setForkChoiceNotifierConsecutiveForkChoiceUpdatedResults(
        List.of(invalidWithLastValidBlockHash, PayloadStatus.VALID));

    storageSystem.chainUpdater().setCurrentSlot(nextBlockSlot.increment());
    final SignedBlockAndState blockAndStatePlus1 =
        storageSystem.chainBuilder().generateBlockAtSlot(nextBlockSlot.increment());

    // before importing, previous block is optimistic
    assertThat(isFullyValidated(blockAndState.getRoot())).isFalse();

    importBlockOptimistically(blockAndStatePlus1);

    // after importing, previous block is fully valid
    assertThat(isFullyValidated(blockAndState.getRoot())).isTrue();

    // running fork choice will be automatic because of the invalid head block, no need of manual
    // head processing in the test

    ArgumentCaptor<ForkChoiceState> forkChoiceStateCaptor =
        ArgumentCaptor.forClass(ForkChoiceState.class);
    verify(forkChoiceNotifier, atLeastOnce())
        .onForkChoiceUpdated(forkChoiceStateCaptor.capture(), eq(Optional.empty()));

    // last notification to EL should be a valid block
    ForkChoiceState lastNotifiedState = forkChoiceStateCaptor.getValue();
    assertThat(lastNotifiedState.headBlock().blockRoot()).isEqualTo(blockAndState.getRoot());

    // New head is optimistic because latestValidHash might still point to an optimistic block
    assertHeadIsOptimistic(blockAndState);
  }

  @ParameterizedTest(name = "onForkChoiceUpdatedResult_{0}")
  @MethodSource("getForkChoiceUpdatedResults")
  void onForkChoiceUpdatedResult_shouldLogWhenInvalidTerminalBlock(
      final ForkChoiceUpdatedResult result) {
    final ForkChoiceState state = mock(ForkChoiceState.class);
    when(state.headExecutionBlockHash()).thenReturn(Bytes32.random());
    when(state.headBlock()).thenReturn(ForkChoiceNode.createBase(Bytes32.random()));
    when(state.headBlockSlot()).thenReturn(ZERO);
    try (LogCaptor logCaptor = LogCaptor.forClass(ForkChoice.class)) {
      forkChoice.onForkChoiceUpdatedResult(
          new ForkChoiceUpdatedResultNotification(
              state, Optional.empty(), true, SafeFuture.completedFuture(result)));
      if (result.getPayloadStatus().hasInvalidStatus()) {
        final List<String> errorLogs = logCaptor.getErrorLogs();
        assertThat(errorLogs).singleElement().asString().contains("INVALID", "terminal");
      } else {
        assertThat(logCaptor.getErrorLogs()).isEmpty();
      }
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void prepareForBlockProduction_shouldRejectPastSlot(final int liveSlot) {
    final UInt64 currentSlot = UInt64.valueOf(2);
    storageSystem.chainUpdater().setCurrentSlot(currentSlot);
    final UInt64 liveTimeMillis =
        spec.computeTimeMillisAtSlot(
            UInt64.valueOf(liveSlot), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(liveTimeMillis);
    final ChainHead originalHead = recentChainData.getChainHead().orElseThrow();
    final BlockProductionPerformance performance = mock(BlockProductionPerformance.class);
    clearInvocations(spec);

    assertThatSafeFuture(forkChoice.prepareForBlockProduction(ONE, performance))
        .isCompletedExceptionallyWith(IllegalArgumentException.class)
        .hasMessageContaining("Cannot prepare block production for past slot 1");

    assertThat(recentChainData.getCurrentSlot()).contains(currentSlot);
    assertThat(recentChainData.getChainHead()).contains(originalHead);
    verifyNoInteractions(forkChoiceNotifier, performance);
    verify(spec, never()).onTick(any(), any());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void prepareForBlockProduction_shouldRejectPastSlotWhenStoreHasNotTicked(final int offsetMillis) {
    storageSystem.chainUpdater().setCurrentSlot(ONE);
    final UInt64 originalStoreTime = recentChainData.getStore().getTimeInMillis();
    final UInt64 nextSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(UInt64.valueOf(2), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(nextSlotStartTimeMillis.plus(offsetMillis));
    final ChainHead originalHead = recentChainData.getChainHead().orElseThrow();
    final BlockProductionPerformance performance = mock(BlockProductionPerformance.class);
    clearInvocations(spec);

    assertThatSafeFuture(forkChoice.prepareForBlockProduction(ONE, performance))
        .isCompletedExceptionallyWith(IllegalArgumentException.class)
        .hasMessageContaining("Cannot prepare block production for past slot 1");

    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(originalStoreTime);
    assertThat(recentChainData.getChainHead()).contains(originalHead);
    verifyNoInteractions(forkChoiceNotifier, performance);
    verify(spec, never()).onTick(any(), any());
  }

  @Test
  void prepareForBlockProduction_shouldAllowCurrentSlotUntilNextSlotStarts() {
    storageSystem.chainUpdater().setCurrentSlot(ONE);
    final UInt64 nextSlotStartTimeMillis =
        spec.computeTimeMillisAtSlot(UInt64.valueOf(2), recentChainData.getGenesisTimeMillis());
    when(timeProvider.getTimeInMillis()).thenReturn(nextSlotStartTimeMillis.minus(1));

    assertThat(forkChoice.prepareForBlockProduction(ONE, BlockProductionPerformance.NOOP))
        .isCompleted();

    assertThat(recentChainData.getCurrentSlot()).contains(ONE);
    verify(forkChoiceNotifier).onForkChoiceUpdated(any(), eq(Optional.of(ONE)));
  }

  @Test
  void prepareForBlockProduction_shouldUseLiveTimeWhenStoreIsOutsideTolerance() {
    final UInt64 slotStartTimeMillis =
        spec.computeTimeMillisAtSlot(ONE, recentChainData.getGenesisTimeMillis());
    storageSystem
        .chainUpdater()
        .setTimeMillis(slotStartTimeMillis.minus(BLOCK_CREATION_TOLERANCE_MS + 100));
    when(timeProvider.getTimeInMillis())
        .thenReturn(slotStartTimeMillis.minus(BLOCK_CREATION_TOLERANCE_MS));

    assertThat(forkChoice.prepareForBlockProduction(ONE, BlockProductionPerformance.NOOP))
        .isCompleted();
    assertThat(recentChainData.getCurrentSlot()).contains(ONE);
    verify(forkChoiceNotifier).onForkChoiceUpdated(any(), eq(Optional.of(ONE)));
  }

  @Test
  void prepareForBlockProduction_NotYetInProposalSlotShouldRunOnTickWhenWithinTolerance() {
    final UInt64 newTime =
        spec.computeTimeMillisAtSlot(ONE, recentChainData.getGenesisTimeMillis())
            .minusMinZero(BLOCK_CREATION_TOLERANCE_MS - 100);
    storageSystem.chainUpdater().setTimeMillis(newTime);

    assertThat(recentChainData.getCurrentSlot()).isEqualTo(Optional.of(ZERO));
    assertThat(forkChoice.prepareForBlockProduction(ONE, BlockProductionPerformance.NOOP))
        .isCompleted();
    assertThat(recentChainData.getCurrentSlot()).isEqualTo(Optional.of(ONE));

    verify(forkChoiceNotifier, times(1)).onForkChoiceUpdated(any(), eq(Optional.of(ONE)));
  }

  @Test
  void prepareForBlockProduction_NotYetInProposalSlotShouldNotRunOnTickWhenOutOfTolerance() {
    final UInt64 newTime =
        spec.computeTimeMillisAtSlot(ONE, recentChainData.getGenesisTimeMillis())
            .minusMinZero(BLOCK_CREATION_TOLERANCE_MS + 100);
    storageSystem.chainUpdater().setTimeMillis(newTime);

    assertThat(recentChainData.getCurrentSlot()).isEqualTo(Optional.of(ZERO));
    assertThat(forkChoice.prepareForBlockProduction(ONE, BlockProductionPerformance.NOOP))
        .isCompleted();
    assertThat(recentChainData.getCurrentSlot()).isEqualTo(Optional.of(ZERO));

    verifyNoInteractions(forkChoiceNotifier);
  }

  @Test
  void prepareForBlockProduction_shouldNotifyForkChoiceUpdatedWhenProposerHeadUnchanged() {
    final UInt64 proposalSlot = UInt64.valueOf(2);
    final SignedBlockAndState canonicalHead = storageSystem.chainUpdater().advanceChain(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(proposalSlot);

    final ChainHead blockProductionHead =
        safeJoin(
            forkChoice.prepareForBlockProduction(proposalSlot, BlockProductionPerformance.NOOP));

    assertThat(blockProductionHead.getRoot()).isEqualTo(canonicalHead.getRoot());

    final ArgumentCaptor<ForkChoiceState> forkChoiceStateCaptor =
        ArgumentCaptor.forClass(ForkChoiceState.class);
    verify(forkChoiceNotifier)
        .onForkChoiceUpdated(forkChoiceStateCaptor.capture(), eq(Optional.of(proposalSlot)));
    assertThat(forkChoiceStateCaptor.getValue().headBlock().blockRoot())
        .isEqualTo(canonicalHead.getRoot());
    assertThat(forkChoiceStateCaptor.getValue().headBlockSlot()).isEqualTo(canonicalHead.getSlot());
  }

  @Test
  void prepareForBlockProduction_shouldUseProposerHeadAndWaitForLateBlockReorgPreparation() {
    final SignedBlockAndState proposerHead = storageSystem.chainUpdater().advanceChain(ONE);
    final SignedBlockAndState canonicalHead = storageSystem.chainUpdater().advanceChain(2);
    final UInt64 proposalSlot = UInt64.valueOf(3);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(proposalSlot);
    final ForkChoiceNode proposerHeadNode =
        recentChainData
            .getStore()
            .getForkChoiceStrategy()
            .getParentBeaconBlockNode(ForkChoiceNode.createBase(canonicalHead.getRoot()))
            .orElseThrow();
    assertThat(proposerHeadNode.blockRoot()).isEqualTo(proposerHead.getRoot());

    final RecentChainData recentChainDataSpy = spy(recentChainData);
    doReturn(proposerHeadNode)
        .when(recentChainDataSpy)
        .getProposerHead(any(), eq(proposalSlot), any());
    recentChainData = recentChainDataSpy;

    final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler =
        mock(LateBlockReorgPreparationHandler.class);
    final SafeFuture<Void> preparationFuture = new SafeFuture<>();
    when(lateBlockReorgPreparationHandler.onLateBlockReorgPreparation(
            proposerHead.getSlot(), canonicalHead.getRoot()))
        .thenReturn(preparationFuture);
    recreateForkChoice(lateBlockReorgPreparationHandler);

    final SafeFuture<ChainHead> result =
        forkChoice.prepareForBlockProduction(proposalSlot, BlockProductionPerformance.NOOP);

    assertThatSafeFuture(result).isNotCompleted();
    verify(lateBlockReorgPreparationHandler)
        .onLateBlockReorgPreparation(proposerHead.getSlot(), canonicalHead.getRoot());

    final ArgumentCaptor<ForkChoiceState> forkChoiceStateCaptor =
        ArgumentCaptor.forClass(ForkChoiceState.class);
    verify(forkChoiceNotifier)
        .onForkChoiceUpdated(forkChoiceStateCaptor.capture(), eq(Optional.of(proposalSlot)));
    assertThat(forkChoiceStateCaptor.getValue().headBlock()).isEqualTo(proposerHeadNode);
    assertThat(forkChoiceStateCaptor.getValue().headBlockSlot()).isEqualTo(proposerHead.getSlot());

    preparationFuture.complete(null);

    final ChainHead blockProductionHead = safeJoin(result);
    assertThat(blockProductionHead.getRoot()).isEqualTo(proposerHead.getRoot());
    assertThat(blockProductionHead.getForkChoiceNode()).isEqualTo(proposerHeadNode);
  }

  private static Stream<ForkChoiceUpdatedResult> getForkChoiceUpdatedResults() {
    Set<PayloadStatus> statuses =
        Set.of(
            PayloadStatus.invalid(Optional.empty(), Optional.empty()),
            PayloadStatus.invalid(Optional.empty(), Optional.of("error")),
            PayloadStatus.invalid(Optional.of(Bytes32.random()), Optional.empty()),
            PayloadStatus.failedExecution(new RuntimeException("error")),
            PayloadStatus.ACCEPTED,
            PayloadStatus.SYNCING,
            PayloadStatus.VALID);
    return statuses.stream().map(status -> new ForkChoiceUpdatedResult(status, Optional.empty()));
  }

  private void assertHeadIsOptimistic(final SignedBlockAndState blockAndState) {
    final ChainHead optimisticHead = recentChainData.getChainHead().orElseThrow();
    assertThat(optimisticHead.getSlot()).isEqualTo(blockAndState.getSlot());
    assertThat(optimisticHead.getRoot()).isEqualTo(blockAndState.getRoot());
    assertThat(optimisticHead.isOptimistic()).isTrue();
    assertThat(recentChainData.isChainHeadOptimistic()).isTrue();
  }

  private boolean isFullyValidated(final Bytes32 root) {
    return recentChainData.getForkChoiceStrategy().orElseThrow().isFullyValidated(root);
  }

  private void assertForkChoiceUpdateNotification(
      final SignedBlockAndState blockAndState,
      final boolean optimisticHead,
      final VerificationMode mode) {
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    final UInt64 headExecutionBlockNumber =
        forkChoiceStrategy.executionBlockNumber(blockAndState.getRoot()).orElseThrow();
    final Bytes32 headExecutionHash =
        forkChoiceStrategy.executionBlockHash(blockAndState.getRoot()).orElseThrow();
    final Bytes32 justifiedExecutionHash =
        forkChoiceStrategy
            .executionBlockHash(recentChainData.getJustifiedCheckpoint().orElseThrow().getRoot())
            .orElseThrow();
    final Bytes32 finalizedExecutionHash =
        forkChoiceStrategy
            .executionBlockHash(recentChainData.getFinalizedCheckpoint().orElseThrow().getRoot())
            .orElseThrow();
    verify(forkChoiceNotifier, mode)
        .onForkChoiceUpdated(
            new ForkChoiceState(
                ForkChoiceNode.createBase(blockAndState.getRoot()),
                blockAndState.getSlot(),
                headExecutionBlockNumber,
                headExecutionHash,
                justifiedExecutionHash,
                finalizedExecutionHash,
                optimisticHead),
            Optional.empty());
  }

  private void assertForkChoiceUpdateNotification(
      final SignedBlockAndState blockAndState, final boolean optimisticHead) {
    assertForkChoiceUpdateNotification(blockAndState, optimisticHead, times(1));
  }

  private void justifyEpoch(final ChainUpdater chainUpdater, final long epoch) {
    final UInt64 nextEpochStartSlot =
        spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch + 1))
            .max(chainUpdater.getHeadSlot().plus(1));
    // Advance chain to an epoch we can actually justify
    prepEpochForJustification(chainUpdater, nextEpochStartSlot);

    // Trigger epoch transition into next epoch.
    importBlock(chainBuilder.generateBlockAtSlot(nextEpochStartSlot));

    // Should now have justified epoch
    assertThat(recentChainData.getJustifiedCheckpoint())
        .map(Checkpoint::getEpoch)
        .contains(UInt64.valueOf(epoch));
  }

  private void prepEpochForJustification(
      final ChainUpdater chainUpdater, final UInt64 nextEpochStartSlot) {
    UInt64 headSlot = chainUpdater.getHeadSlot();
    final UInt64 targetHeadSlot = nextEpochStartSlot.minus(2);
    while (headSlot.isLessThan(targetHeadSlot)) {
      SignedBlockAndState headBlock = chainBuilder.generateBlockAtSlot(headSlot.plus(1));
      importBlock(headBlock);
      assertThat(recentChainData.getBestBlockRoot()).contains(headBlock.getRoot());
      headSlot = headBlock.getSlot();
    }

    // Add a block with enough attestations to justify the epoch.
    final BlockOptions epoch2BlockOptions = BlockOptions.create();
    final UInt64 newBlockSlot = headSlot.increment();
    chainBuilder
        .streamValidAttestationsForBlockAtSlot(newBlockSlot)
        .forEach(epoch2BlockOptions::addAttestation);
    final SignedBlockAndState epoch2Block =
        chainBuilder.generateBlockAtSlot(newBlockSlot, epoch2BlockOptions);

    importBlock(epoch2Block);
  }

  private UInt64 prepFinalizeEpoch(final long epoch) {
    final ChainUpdater chainUpdater = storageSystem.chainUpdater();
    final UInt64 epochPlus2StartSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch).plus(2));

    justifyEpoch(chainUpdater, epoch);

    prepEpochForJustification(chainUpdater, epochPlus2StartSlot);

    return epochPlus2StartSlot;
  }

  private void finalizeEpoch(final long epoch) {
    final UInt64 nextBlockSlot = prepFinalizeEpoch(epoch);
    importBlock(chainBuilder.generateBlockAtSlot(nextBlockSlot));
  }

  private void doMerge() {
    doMerge(false);
  }

  private void doMerge(final boolean optimistic) {
    final SignedBlockAndState epoch4Block = generateMergeBlock();

    if (optimistic) {
      storageSystem.chainUpdater().saveOptimisticBlock(epoch4Block);
    } else {
      storageSystem.chainUpdater().saveBlock(epoch4Block);
    }
    storageSystem.chainUpdater().updateBestBlock(epoch4Block);
  }

  private SignedBlockAndState generateMergeBlock() {
    final Bytes32 terminalBlockHash = dataStructureUtil.randomBytes32();
    final Bytes32 terminalBlockParentHash = dataStructureUtil.randomBytes32();
    final PowBlock terminalBlock = new PowBlock(terminalBlockHash, terminalBlockParentHash, ZERO);
    final PowBlock terminalParentBlock =
        new PowBlock(terminalBlockParentHash, dataStructureUtil.randomBytes32(), ZERO);
    executionLayer.addPowBlock(terminalBlock);
    executionLayer.addPowBlock(terminalParentBlock);
    return chainBuilder.generateBlockAtSlot(
        storageSystem.chainUpdater().getHeadSlot().plus(1),
        BlockOptions.create().setTerminalBlockHash(terminalBlockHash));
  }

  @Test
  void onAttestation_shouldBeInvalidWhenTargetRefersToBlockAfterTargetEpochStart() {
    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(5);
    importBlock(targetBlock);

    // Attestation where the target checkpoint has a slot prior to the block it references
    final Checkpoint targetCheckpoint = new Checkpoint(ZERO, targetBlock.getRoot());
    final Attestation attestation =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(5),
            new AttestationData(
                targetBlock.getSlot(),
                spec.computeEpochAtSlot(targetBlock.getSlot()),
                targetBlock.getRoot(),
                targetBlock.getState().getCurrentJustifiedCheckpoint(),
                targetCheckpoint),
            BLSSignature.empty());
    final SafeFuture<AttestationProcessingResult> result =
        forkChoice.onAttestation(ValidatableAttestation.from(spec, attestation));
    assertThat(result)
        .isCompletedWithValue(
            AttestationProcessingResult.invalid(
                "LMD vote must be consistent with FFG vote target"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void onAttestations_shouldApplyAllVotesInOneForkChoiceTask() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(3);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final List<ValidatableAttestation> attestations =
        Stream.concat(
                targetBlocks.stream().map(this::validAttestationForBlock),
                Stream.of(attestationWithTargetAfterEpochStart(targetBlocks.getLast())))
            .toList();
    final InlineEventThread forkChoiceThread = spy(new InlineEventThread());
    final ForkChoice batchForkChoice = createForkChoice(recentChainData, forkChoiceThread);
    // Ignore tasks run when the fork choice is created
    clearInvocations(forkChoiceThread);

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(attestations);

    assertThat(results).hasSize(4);
    for (int i = 0; i < 3; i++) {
      assertThat(results.get(i)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
    }
    assertThat(results.get(3))
        .isCompletedWithValueMatching(result -> result.getStatus() == Status.INVALID);
    verify(forkChoiceThread, times(1)).execute(any(ExceptionThrowingSupplier.class));

    processHead(UInt64.valueOf(5));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getWeight(targetBlocks.getLast().getRoot()).orElseThrow())
        .isGreaterThan(ZERO);
  }

  @Test
  @SuppressWarnings("unchecked")
  void onAttestations_shouldSplitLargeBatchesIntoSeveralForkChoiceTasks() {
    final SignedBlockAndState targetBlock = importChainOfBlocks(1).getFirst();
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final ValidatableAttestation attestation = validAttestationForBlock(targetBlock);
    final List<ValidatableAttestation> attestations =
        Collections.nCopies(ForkChoice.MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK + 1, attestation);
    final InlineEventThread forkChoiceThread = spy(new InlineEventThread());
    final ForkChoice batchForkChoice = createForkChoice(recentChainData, forkChoiceThread);
    // Ignore tasks run when the fork choice is created
    clearInvocations(forkChoiceThread);

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(attestations);

    assertThat(results).hasSize(attestations.size());
    assertThat(results)
        .allSatisfy(
            result ->
                assertThat(result).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL));
    verify(forkChoiceThread, times(2)).execute(any(ExceptionThrowingSupplier.class));
  }

  @Test
  @SuppressWarnings("unchecked")
  void onAttestations_shouldOnlyFailAttestationsOfRejectedForkChoiceTask() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(2);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final List<ValidatableAttestation> attestations =
        Collections.nCopies(
            ForkChoice.MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK + 1,
            validAttestationForBlock(targetBlocks.getFirst()));
    final InlineEventThread forkChoiceThread = spy(new InlineEventThread());
    final ForkChoice batchForkChoice = createForkChoice(recentChainData, forkChoiceThread);
    doCallRealMethod()
        .doReturn(SafeFuture.failedFuture(new RejectedExecutionException("Queue is full")))
        .doReturn(SafeFuture.failedFuture(new RejectedExecutionException("Queue is full")))
        .doCallRealMethod()
        .when(forkChoiceThread)
        .execute(any(ExceptionThrowingSupplier.class));

    final List<SafeFuture<AttestationProcessingResult>> results;
    try (LogCaptor logCaptor = LogCaptor.forClass(ForkChoice.class)) {
      results = batchForkChoice.onAttestations(attestations);
      // A single attestation rejected outside a batch fails without being logged here
      assertThatSafeFuture(
              batchForkChoice.onAttestation(validAttestationForBlock(targetBlocks.getLast())))
          .isCompletedExceptionallyWith(RejectedExecutionException.class);
      // The rejected batch is logged once, rather than once per attestation
      assertThat(logCaptor.getDebugLogs())
          .containsExactly(
              "Failed to apply a batch of 1 attestations to fork choice: Queue is full");
    }

    assertThat(results.subList(0, ForkChoice.MAX_ATTESTATIONS_PER_FORK_CHOICE_TASK))
        .allSatisfy(
            result ->
                assertThat(result).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL));
    assertThatSafeFuture(results.getLast())
        .isCompletedExceptionallyWith(RejectedExecutionException.class);
    // A later attestation still gets applied
    assertThat(batchForkChoice.onAttestation(validAttestationForBlock(targetBlocks.getLast())))
        .isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
  }

  @Test
  @SuppressWarnings("unchecked")
  void onAttestations_shouldFailAttestationsWaitingForRejectedForkChoiceTask() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(2);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final List<ValidatableAttestation> attestations =
        List.of(
            validAttestationForBlock(targetBlocks.getFirst()),
            attestationWithTargetAfterEpochStart(targetBlocks.getLast()),
            validAttestationForBlock(targetBlocks.getLast()));
    final InlineEventThread forkChoiceThread = spy(new InlineEventThread());
    final ForkChoice batchForkChoice = createForkChoice(recentChainData, forkChoiceThread);
    // Ignore tasks run when the fork choice is created
    clearInvocations(forkChoiceThread);
    doReturn(SafeFuture.failedFuture(new RejectedExecutionException("Queue is full")))
        .when(forkChoiceThread)
        .execute(any(ExceptionThrowingSupplier.class));

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(attestations);

    assertThatSafeFuture(results.get(0))
        .isCompletedExceptionallyWith(RejectedExecutionException.class);
    // Only the attestations that needed the fork choice thread fail
    assertThat(results.get(1))
        .isCompletedWithValueMatching(result -> result.getStatus() == Status.INVALID);
    assertThatSafeFuture(results.get(2))
        .isCompletedExceptionallyWith(RejectedExecutionException.class);
  }

  @Test
  void onAttestations_shouldOnlyAffectOwnResultWhenValidationFails() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(3);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final ValidatableAttestation valid = validAttestationForBlock(targetBlocks.get(0));
    final ValidatableAttestation invalidCheckpoint = validAttestationForBlock(targetBlocks.get(1));
    final ValidatableAttestation failing = validAttestationForBlock(targetBlocks.get(2));
    doReturn(SafeFuture.failedFuture(new InvalidCheckpointException("Bad checkpoint")))
        .when(spec)
        .validateAttestationAsync(any(), eq(invalidCheckpoint), any(), any());
    doReturn(SafeFuture.failedFuture(new IllegalStateException("Boom")))
        .when(spec)
        .validateAttestationAsync(any(), eq(failing), any(), any());

    final List<SafeFuture<AttestationProcessingResult>> results =
        forkChoice.onAttestations(List.of(valid, invalidCheckpoint, failing));

    assertThat(results.get(0)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
    assertThat(results.get(1))
        .isCompletedWithValue(AttestationProcessingResult.invalid("Bad checkpoint"));
    assertThatSafeFuture(results.get(2)).isCompletedExceptionallyWith(IllegalStateException.class);
  }

  @Test
  @SuppressWarnings("unchecked")
  void onAttestations_shouldApplyVotesInOneTaskOnceAllAttestationsAreValidated() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(3);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final List<ValidatableAttestation> attestations =
        targetBlocks.stream().map(this::validAttestationForBlock).toList();
    // Validate two of the attestations once so they have their indexed attestation, then make their
    // next validation wait, as if their signatures were still being verified
    final List<SafeFuture<AttestationProcessingResult>> slowValidations = new ArrayList<>();
    for (final ValidatableAttestation slow : attestations.subList(1, 3)) {
      assertThat(forkChoice.onAttestation(slow))
          .isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
      final SafeFuture<AttestationProcessingResult> slowValidation = new SafeFuture<>();
      doReturn(slowValidation).when(spec).validateAttestationAsync(any(), eq(slow), any(), any());
      slowValidations.add(slowValidation);
    }
    final InlineEventThread forkChoiceThread = spy(new InlineEventThread());
    final ForkChoice batchForkChoice = createForkChoice(recentChainData, forkChoiceThread);
    // Ignore tasks run when the fork choice is created
    clearInvocations(forkChoiceThread);

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(attestations);
    slowValidations.getFirst().complete(AttestationProcessingResult.SUCCESSFUL);

    // Validations finishing one by one don't get a fork choice task each
    assertThat(results).allSatisfy(result -> assertThat(result).isNotDone());
    verify(forkChoiceThread, never()).execute(any(ExceptionThrowingSupplier.class));

    slowValidations.getLast().complete(AttestationProcessingResult.SUCCESSFUL);

    assertThat(results)
        .allSatisfy(
            result ->
                assertThat(result).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL));
    verify(forkChoiceThread, times(1)).execute(any(ExceptionThrowingSupplier.class));
  }

  @Test
  void onAttestations_shouldFailOnlyOwnAttestationWhenLateValidationFails() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(2);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final ValidatableAttestation slow = validAttestationForBlock(targetBlocks.getFirst());
    final ValidatableAttestation valid = validAttestationForBlock(targetBlocks.getLast());
    final SafeFuture<AttestationProcessingResult> slowValidation = new SafeFuture<>();
    doReturn(slowValidation).when(spec).validateAttestationAsync(any(), eq(slow), any(), any());

    final List<SafeFuture<AttestationProcessingResult>> results =
        forkChoice.onAttestations(List.of(slow, valid));
    slowValidation.completeExceptionally(new IllegalStateException("Boom"));

    assertThatSafeFuture(results.get(0)).isCompletedExceptionallyWith(IllegalStateException.class);
    assertThat(results.get(1)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
  }

  @Test
  void onAttestations_shouldFailBatchWhenForkChoiceIsUnavailable() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(2);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final RecentChainData chainData = spy(recentChainData);
    final ForkChoice batchForkChoice = createForkChoice(chainData);
    doReturn(Optional.empty()).when(chainData).getUpdatableForkChoiceStrategy();

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(
            targetBlocks.stream().map(this::validAttestationForBlock).toList());

    assertThat(results)
        .allSatisfy(
            result ->
                assertThatSafeFuture(result)
                    .isCompletedExceptionallyWith(IllegalStateException.class));
  }

  @Test
  void onAttestations_shouldOnlyFailOwnAttestationWhenApplyingItFails() {
    final List<SignedBlockAndState> targetBlocks = importChainOfBlocks(3);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final ValidatableAttestation valid1 = validAttestationForBlock(targetBlocks.get(0));
    final ValidatableAttestation failing = validAttestationForBlock(targetBlocks.get(1));
    final ValidatableAttestation valid2 = validAttestationForBlock(targetBlocks.get(2));
    // Give the failing attestation an indexed attestation from a slot that fork choice can't
    // process, so that only applying its vote throws
    final UInt64 unprocessableSlot = UInt64.valueOf(999);
    final AttestationData data = failing.getData();
    failing.setIndexedAttestation(
        new IndexedAttestationLight(
            List.of(ZERO),
            new AttestationData(
                unprocessableSlot,
                data.getIndex(),
                data.getBeaconBlockRoot(),
                data.getSource(),
                data.getTarget()),
            BLSSignature.empty()));
    failing.setValidIndexedAttestation();
    doThrow(new IllegalStateException("Boom")).when(spec).atSlot(unprocessableSlot);

    final List<SafeFuture<AttestationProcessingResult>> results =
        forkChoice.onAttestations(List.of(valid1, failing, valid2));

    assertThat(results.get(0)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
    assertThatSafeFuture(results.get(1)).isCompletedExceptionallyWith(IllegalStateException.class);
    assertThat(results.get(2)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);

    // The votes of the other attestations were still committed
    processHead(UInt64.valueOf(5));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getWeight(targetBlocks.getLast().getRoot()).orElseThrow())
        .isGreaterThan(ZERO);
  }

  @Test
  void onAttestations_shouldFailOnlyOwnAttestationWhenStartingValidationThrows() {
    final SignedBlockAndState targetBlock = importChainOfBlocks(1).getFirst();
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(5));
    final ValidatableAttestation valid = validAttestationForBlock(targetBlock);
    final ValidatableAttestation throwing = mock(ValidatableAttestation.class);
    when(throwing.getData()).thenThrow(new IllegalStateException("Boom"));

    final List<SafeFuture<AttestationProcessingResult>> results =
        forkChoice.onAttestations(List.of(throwing, valid));

    assertThatSafeFuture(results.get(0)).isCompletedExceptionallyWith(IllegalStateException.class);
    assertThat(results.get(1)).isCompletedWithValue(AttestationProcessingResult.SUCCESSFUL);
  }

  @Test
  void onAttestations_shouldOnlyFailVotesWhenCommitFails() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(targetBlock);

    final UInt64 attestationSlot = targetBlock.getSlot().plus(1);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(attestationSlot.plus(1));
    // One vote that is applied in the batch's vote transaction, and one that isn't because it
    // has to wait for the payload
    final ValidatableAttestation vote =
        createPrevalidatedAttestation(targetBlock, attestationSlot, ZERO);
    final ValidatableAttestation fullPayloadVote =
        createPrevalidatedFullPayloadAttestation(targetBlock, attestationSlot);
    final RecentChainData chainData = spy(recentChainData);
    final ForkChoice batchForkChoice = createForkChoice(chainData);
    doAnswer(
            invocation -> {
              final VoteUpdater transaction = spy((VoteUpdater) invocation.callRealMethod());
              doThrow(new IllegalStateException("Boom")).when(transaction).commit();
              return transaction;
            })
        .when(chainData)
        .startVoteUpdate();

    final List<SafeFuture<AttestationProcessingResult>> results =
        batchForkChoice.onAttestations(List.of(vote, fullPayloadVote));

    assertThatSafeFuture(results.get(0)).isCompletedExceptionallyWith(IllegalStateException.class);
    assertThat(results.get(1))
        .isCompletedWithValue(AttestationProcessingResult.UNKNOWN_EXECUTION_PAYLOAD);
  }

  private List<SignedBlockAndState> importChainOfBlocks(final int count) {
    final List<SignedBlockAndState> blocks = new ArrayList<>();
    for (int slot = 1; slot <= count; slot++) {
      final SignedBlockAndState block = chainBuilder.generateBlockAtSlot(slot);
      importBlock(block);
      blocks.add(block);
    }
    return blocks;
  }

  private ValidatableAttestation validAttestationForBlock(final SignedBlockAndState block) {
    return ValidatableAttestation.from(
        spec, chainBuilder.streamValidAttestationsWithTargetBlock(block).findFirst().orElseThrow());
  }

  private ValidatableAttestation attestationWithTargetAfterEpochStart(
      final SignedBlockAndState block) {
    final Attestation attestation =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(5),
            new AttestationData(
                block.getSlot(),
                spec.computeEpochAtSlot(block.getSlot()),
                block.getRoot(),
                block.getState().getCurrentJustifiedCheckpoint(),
                new Checkpoint(ZERO, block.getRoot())),
            BLSSignature.empty());
    return ValidatableAttestation.from(spec, attestation);
  }

  @Test
  void onAttestation_shouldDeferAttestationsFromCurrentSlot() {
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(UInt64.valueOf(10));
    final UInt64 currentSlot = recentChainData.getCurrentSlot().orElseThrow();
    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(currentSlot);
    importBlock(targetBlock);

    final Attestation attestation =
        chainBuilder.streamValidAttestationsWithTargetBlock(targetBlock).findFirst().orElseThrow();
    final SafeFuture<AttestationProcessingResult> result =
        forkChoice.onAttestation(ValidatableAttestation.from(spec, attestation));
    assertThat(result).isCompletedWithValue(AttestationProcessingResult.DEFER_FOR_FORK_CHOICE);

    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(forkChoiceStrategy.getWeight(targetBlock.getRoot())).contains(ZERO);

    // Should apply at start of next slot.
    forkChoice.onTick(
        spec.computeTimeMillisAtSlot(currentSlot.plus(1), recentChainData.getGenesisTimeMillis()),
        Optional.empty());
    processHead(currentSlot.plus(1));

    assertThat(forkChoiceStrategy.getWeight(targetBlock.getRoot()).orElseThrow())
        .isGreaterThan(ZERO);
  }

  @Test
  void onExecutionPayloadEnvelope_shouldReturnUnknownRootBeforeStoreInitialization() {
    setupWithSpec(TestSpecFactory.createMinimalGloas(), false);
    final SignedExecutionPayloadEnvelope envelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(1);

    assertThat(forkChoice.onExecutionPayloadEnvelope(envelope, executionLayer))
        .isCompletedWithValue(ExecutionPayloadImportResult.FAILED_UNKNOWN_BEACON_BLOCK_ROOT);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void onBlock_shouldRecoverFullParentFromStateOnlyCheckpoint(final boolean skippedSlot)
      throws Exception {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)),
        false);
    final UInt64 checkpointSlot = spec.computeStartSlotAtEpoch(ONE);
    chainBuilder.generateBlocksUpToSlot(skippedSlot ? checkpointSlot.minus(1) : checkpointSlot);
    final SignedBlockAndState anchorBlock = chainBuilder.getLatestBlockAndState();
    final BeaconState checkpointState =
        skippedSlot
            ? spec.processSlots(anchorBlock.getState(), checkpointSlot)
            : anchorBlock.getState();
    final AnchorPoint anchor = AnchorPoint.fromInitialState(spec, checkpointState);
    recentChainData.initializeFromAnchorPoint(anchor, ZERO);
    final UInt64 childSlot = checkpointSlot.plus(1);
    final SignedExecutionPayloadEnvelope envelope =
        chainBuilder.getExecutionPayloadAtSlot(anchorBlock.getSlot()).orElseThrow();
    final SignedBlockAndState child =
        chainBuilder.generateBlockAtSlot(
            childSlot,
            BlockOptions.create()
                .setExecutionPayload(
                    dataStructureUtil.randomExecutionPayload(
                        childSlot,
                        builder ->
                            builder
                                .parentHash(envelope.getMessage().getPayload().getBlockHash())
                                .prevRandao(
                                    spec.atSlot(childSlot)
                                        .beaconStateAccessors()
                                        .getRandaoMix(
                                            checkpointState,
                                            spec.computeEpochAtSlot(checkpointSlot))))));
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(childSlot);

    assertThat(recentChainData.getStore().getBlockIfAvailable(anchor.getRoot())).isEmpty();
    assertThat(
            forkChoice.onBlock(
                child.getBlock(), Optional.empty(), BlockBroadcastValidator.NOOP, executionLayer))
        .isCompletedWithValue(BlockImportResult.FAILED_UNKNOWN_PARENT_EXECUTION_PAYLOAD);
    assertThat(recentChainData.getStore().containsBlock(child.getRoot())).isFalse();

    final SignedExecutionPayloadEnvelope invalidEnvelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(anchorBlock.getBlock());
    assertThat(forkChoice.onExecutionPayloadEnvelope(invalidEnvelope, executionLayer))
        .isCompletedWithValueMatching(result -> !result.isSuccessful());
    assertThat(recentChainData.getStore().getExecutionPayloadIfAvailable(anchor.getRoot()))
        .isEmpty();

    assertThat(forkChoice.onExecutionPayloadEnvelope(envelope, executionLayer))
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);
    assertThat(recentChainData.getStore().getBlockIfAvailable(anchor.getRoot())).isEmpty();
    assertThat(recentChainData.retrieveSignedExecutionPayloadByBlockRoot(anchor.getRoot()))
        .isCompletedWithValue(Optional.of(envelope));
    importBlock(child);
    final ReadOnlyForkChoiceStrategy strategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(strategy.getBlockData(anchor.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isPresent();
    assertThat(strategy.getBlockData(child.getRoot()).orElseThrow().getExecutionBlockHash())
        .isEqualTo(envelope.getMessage().getPayload().getBlockHash());
    assertThat(strategy.getParentBeaconBlockNode(ForkChoiceNode.createBase(child.getRoot())))
        .contains(ForkChoiceNode.createFull(anchor.getRoot()));
  }

  @Test
  void onBlock_gloasGenesisChildShouldBuildOnEmptyGenesisWithoutGenesisPayload() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final BeaconStateGloas genesisState = BeaconStateGloas.required(genesis.getState());
    final Bytes32 genesisExecutionBlockHash = genesisState.getLatestBlockHash();
    // The genesis bid names the EL genesis block as its parent and commits to no payload, so the
    // genesis block is EMPTY and no payload is ever known for it
    assertThat(genesisState.getLatestExecutionPayloadBid().getParentBlockHash())
        .isEqualTo(genesisExecutionBlockHash);
    assertThat(genesisState.getLatestExecutionPayloadBid().getBlockHash()).isEqualTo(Bytes32.ZERO);
    assertThat(recentChainData.getStore().getExecutionPayloadIfAvailable(genesis.getRoot()))
        .isEmpty();
    final ReadOnlyForkChoiceStrategy strategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(
            strategy.getBlockData(genesis.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(
            strategy
                .getBlockData(genesis.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY)
                .map(ProtoNodeData::getExecutionBlockHash))
        .contains(genesisExecutionBlockHash);

    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(ONE);
    // The first block builds on EMPTY(genesis), whose execution head is the EL genesis block
    assertThat(getExecutionPayloadBidParentBlockHash(child)).isEqualTo(genesisExecutionBlockHash);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(child.getSlot());

    final SafeFuture<BlockImportResult> result =
        forkChoice.onBlock(
            child.getBlock(), Optional.empty(), BlockBroadcastValidator.NOOP, executionLayer);

    assertBlockImportedSuccessfully(result, false);
    assertThat(strategy.getParentBeaconBlockNode(ForkChoiceNode.createBase(child.getRoot())))
        .contains(ForkChoiceNode.createEmpty(genesis.getRoot()));
    assertThat(strategy.getBlockData(child.getRoot()).orElseThrow().getExecutionBlockHash())
        .isEqualTo(genesisExecutionBlockHash);
  }

  @Test
  void gloasAttestationTargetingGenesisShouldReportNoPayload() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    // Fork choice selects the head before attestations are produced for a slot
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(ONE);
    processHead(ONE);
    final ChainHead head = recentChainData.getChainHead().orElseThrow();
    assertThat(head.getForkChoiceNode()).isEqualTo(ForkChoiceNode.createEmpty(genesis.getRoot()));

    // An attestation produced after slot 0 while genesis is still the head votes for the EMPTY
    // variant: index 0 (payload absent), where the former FULL genesis gave 1
    assertThat(
            spec.atSlot(ONE)
                .getForkChoiceUtil()
                .computeCommitteeIndexForAttestation(
                    ONE, genesis.getBlock().getMessage(), 0, Optional.of(head.getForkChoiceNode())))
        .isZero();
  }

  @Test
  void onBlock_gloasShouldImportOnEmptyGenesisAfterRestartWhileGenesisIsHot() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final Bytes32 genesisExecutionBlockHash =
        BeaconStateGloas.required(genesis.getState()).getLatestBlockHash();
    final SignedBlockAndState block1 = chainBuilder.generateBlockAtSlot(ONE);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block1.getSlot());
    assertBlockImportedSuccessfully(
        forkChoice.onBlock(
            block1.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer),
        false);
    importPayload(block1);

    // The genesis block is still hot: the store is rebuilt from the database, with no envelope for
    // genesis
    final StorageSystem restartedStorageSystem = storageSystem.restarted();
    final RecentChainData restartedRecentChainData = restartedStorageSystem.recentChainData();
    final ForkChoice restartedForkChoice = createForkChoice(restartedRecentChainData);
    assertThat(restartedRecentChainData.getStore().getLatestFinalized().getRoot())
        .isEqualTo(genesis.getRoot());
    assertThat(
            restartedStorageSystem.database().getBlindedExecutionPayloadEnvelope(genesis.getRoot()))
        .isEmpty();
    final ReadOnlyForkChoiceStrategy strategy =
        restartedRecentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(
            strategy.getBlockData(genesis.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(strategy.getParentBeaconBlockNode(ForkChoiceNode.createBase(block1.getRoot())))
        .contains(ForkChoiceNode.createEmpty(genesis.getRoot()));
    assertThat(strategy.getBlockData(block1.getRoot()).orElseThrow().getExecutionBlockHash())
        .isEqualTo(genesisExecutionBlockHash);

    final SignedBlockAndState block2 = chainBuilder.generateBlockAtSlot(UInt64.valueOf(2));
    restartedStorageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block2.getSlot());
    assertBlockImportedSuccessfully(
        restartedForkChoice.onBlock(
            block2.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer),
        false);
    assertThatCode(restartedStorageSystem::restarted).doesNotThrowAnyException();
  }

  @Test
  void onBlock_shouldNotRequireEnvelopeForPreGloasCheckpoint() throws Exception {
    setupWithSpec(TestSpecFactory.createMinimalWithGloasForkEpoch(ONE), false);
    final UInt64 forkSlot = spec.computeStartSlotAtEpoch(ONE);
    chainBuilder.generateBlocksUpToSlot(forkSlot.minus(1));
    final SignedBlockAndState anchorBlock = chainBuilder.getLatestBlockAndState();
    final BeaconState checkpointState = spec.processSlots(anchorBlock.getState(), forkSlot);
    recentChainData.initializeFromAnchorPoint(
        AnchorPoint.fromInitialState(spec, checkpointState), ZERO);
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(forkSlot.plus(1));
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(child.getSlot());

    assertThat(
            spec.atSlot(child.getSlot())
                .getForkChoiceUtil()
                .checkOnBlockConditions(
                    child.getBlock(),
                    spec.processSlots(checkpointState, child.getSlot()),
                    recentChainData.getStore()))
        .matches(BlockImportResult::isSuccessful);
  }

  @Test
  void onBlock_gloasShouldReportUnknownParentPayloadBeforeCheckingAncestry() {
    // A block building on a parent payload that has not arrived yet is queued for that payload,
    // not rejected: the finalized ancestry walk starts from FULL(parent), which does not exist yet.
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(2);
    assertThat(getExecutionPayloadBidParentBlockHash(child))
        .isEqualTo(
            chainBuilder
                .getExecutionPayloadAtSlot(ONE)
                .orElseThrow()
                .getMessage()
                .getPayload()
                .getBlockHash());

    importBlockAndAssertFailure(child, FailureReason.UNKNOWN_PARENT_EXECUTION_PAYLOAD);
    assertThat(recentChainData.containsBlock(child.getRoot())).isFalse();
  }

  @Test
  void onBlock_gloasShouldRejectBlockBuildingOnInvalidatedParentPayload() {
    // The child names the parent's payload, which is invalidated before the child arrives through
    // the sync/RPC path (ForkChoice.onBlock, no gossip validation)
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    // The child builds on FULL(parent)
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(2);
    assertThat(getExecutionPayloadBidParentBlockHash(child))
        .isEqualTo(parentPayload.getMessage().getPayload().getBlockHash());

    invalidateExecutionPayload(parent, parentPayload);
    assertThat(
            forkChoiceStrategy.getBlockData(
                parent.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(
            forkChoiceStrategy
                .getBlockData(parent.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY)
                .map(ProtoNodeData::isOptimistic))
        .contains(false);

    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    importBlockAndAssertFailure(child, FailureReason.DOES_NOT_DESCEND_FROM_LATEST_FINALIZED);

    assertThat(recentChainData.containsBlock(child.getRoot())).isFalse();
    assertThat(forkChoiceStrategy.getBlockData(child.getRoot())).isEmpty();
    assertThat(forkChoice.processHead()).isCompleted();
    assertThat(recentChainData.getChainHead().map(ChainHead::getForkChoiceNode))
        .contains(ForkChoiceNode.createEmpty(parent.getRoot()));
  }

  @Test
  void onBlock_gloasShouldRejectBlockBuildingOnInvalidatedParentPayloadWhenParentNotCached() {
    // The parent block has been evicted from the store's bounded block cache, so the variant the
    // block builds on has to come from the pre-state: otherwise the finality checks pass through
    // the parent's base node and the block only fails inside the store commit
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)),
        StoreConfig.builder().blockCacheSize(1).build());

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    final ChainBuilder siblingChain = chainBuilder.fork();
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(3);
    // importing another child of the parent evicts the parent from the single-entry block cache
    importBlock(siblingChain.generateBlockAtSlot(2));
    assertThat(recentChainData.getStore().getBlockIfAvailable(parent.getRoot())).isEmpty();

    invalidateExecutionPayload(parent, parentPayload);
    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    importBlockAndAssertFailure(child, FailureReason.DOES_NOT_DESCEND_FROM_LATEST_FINALIZED);
    assertThat(recentChainData.containsBlock(child.getRoot())).isFalse();
  }

  @Test
  void onBlock_gloasShouldImportBlockBuildingOnEmptyParentAfterParentPayloadInvalidated() {
    // A block that builds on EMPTY(parent) is unaffected by the invalidation of the parent's
    // payload
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    final SignedBlockAndState child =
        chainBuilder.generateBlockAtSlot(
            UInt64.valueOf(2), BlockOptions.create().setBuildOnEmptyParent(true));
    assertThat(getExecutionPayloadBidParentBlockHash(child))
        .isNotEqualTo(parentPayload.getMessage().getPayload().getBlockHash());

    invalidateExecutionPayload(parent, parentPayload);
    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    importBlock(child);

    assertThat(
            forkChoiceStrategy.getParentBeaconBlockNode(ForkChoiceNode.createBase(child.getRoot())))
        .contains(ForkChoiceNode.createEmpty(parent.getRoot()));
    assertThat(forkChoice.processHead()).isCompleted();
    assertThat(recentChainData.getChainHead().map(ChainHead::getForkChoiceNode))
        .contains(ForkChoiceNode.createEmpty(child.getRoot()));
  }

  @Test
  void onBlock_gloasShouldImportBlockBuildingOnParentPayloadEvictedFromStoreCache() {
    // The store keeps execution payloads in a bounded cache. A parent payload that fork choice
    // still tracks as FULL(parent) must count as verified after eviction, otherwise the child is
    // reported as waiting for a payload the block manager can see and gets re-imported in a loop
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)),
        StoreConfig.builder().blockCacheSize(1).build());
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    importPayload(parent);
    final ChainBuilder siblingChain = chainBuilder.fork();
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(3);
    // importing another child of the parent and its payload evicts the parent's payload
    final SignedBlockAndState sibling = siblingChain.generateBlockAtSlot(2);
    importBlock(sibling);
    assertThat(
            forkChoice.onExecutionPayloadEnvelope(
                siblingChain.getExecutionPayloadAtSlot(sibling.getSlot()).orElseThrow(),
                executionLayer,
                Optional.of(mock(ReceivedExecutionPayloadEventsChannel.class))))
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);
    assertThat(recentChainData.getStore().getExecutionPayloadIfAvailable(parent.getRoot()))
        .isEmpty();
    assertThat(
            forkChoiceStrategy.getBlockData(
                parent.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isPresent();

    importBlock(child);

    assertThat(
            forkChoiceStrategy.getParentBeaconBlockNode(ForkChoiceNode.createBase(child.getRoot())))
        .contains(ForkChoiceNode.createFull(parent.getRoot()));
  }

  @Test
  void onBlock_gloasShouldRejectBlockBuildingOnInvalidatedParentPayloadEvictedFromStoreCache() {
    // Once the parent payload has been invalidated and its envelope evicted from the store's
    // bounded cache, a block building on it must still be rejected, not queued as waiting for a
    // payload that fork choice has already seen
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)),
        StoreConfig.builder().blockCacheSize(1).build());

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    final ChainBuilder emptySiblingChain = chainBuilder.fork();
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(3);
    invalidateExecutionPayload(parent, parentPayload);
    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.VALID);
    // a sibling on EMPTY(parent) and its payload evict the parent's envelope from the cache
    final SignedBlockAndState sibling =
        emptySiblingChain.generateBlockAtSlot(
            UInt64.valueOf(2), BlockOptions.create().setBuildOnEmptyParent(true));
    importBlock(sibling);
    assertThat(
            forkChoice.onExecutionPayloadEnvelope(
                emptySiblingChain.getExecutionPayloadAtSlot(sibling.getSlot()).orElseThrow(),
                executionLayer,
                Optional.of(mock(ReceivedExecutionPayloadEventsChannel.class))))
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);
    assertThat(recentChainData.getStore().getExecutionPayloadIfAvailable(parent.getRoot()))
        .isEmpty();

    importBlockAndAssertFailure(child, FailureReason.DOES_NOT_DESCEND_FROM_LATEST_FINALIZED);
    assertThat(recentChainData.containsBlock(child.getRoot())).isFalse();
  }

  @Test
  void onBlock_gloasShouldRejectBlockWhoseParentWasInvalidatedThroughAncestorPayload() {
    // Invalidating FULL(grandparent) takes the parent out of fork choice entirely, index entry
    // included, while its state is still cached: the block is rejected by the finality walk, not
    // queued as waiting for the parent's payload
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState grandparent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(grandparent);
    final SignedExecutionPayloadEnvelope grandparentPayload =
        importPayloadOptimistically(grandparent);
    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(2);
    importBlock(parent);
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(3);

    invalidateExecutionPayload(grandparent, grandparentPayload);
    assertThat(recentChainData.containsBlock(parent.getRoot())).isFalse();
    assertThat(recentChainData.getStore().getBlockStateIfAvailable(parent.getRoot())).isPresent();

    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    importBlockAndAssertFailure(child, FailureReason.DOES_NOT_DESCEND_FROM_LATEST_FINALIZED);
  }

  @Test
  void onBlock_gloasShouldImportFirstGloasBlockAfterSkippedSlotsAcrossTheFork() {
    // The first Gloas block names the pre-fork execution head, which the fork upgrade also seeds
    // as latest_execution_payload_bid: its pre-Gloas parent has no payload variants to require
    setupWithSpec(TestSpecFactory.createMinimalWithGloasForkEpoch(ONE));
    final UInt64 firstGloasSlot = spec.computeStartSlotAtEpoch(ONE);

    final SignedBlockAndState preGloasParent =
        chainBuilder.generateBlockAtSlot(firstGloasSlot.minus(2));
    importBlock(preGloasParent);
    final SignedBlockAndState firstGloasBlock =
        chainBuilder.generateBlockAtSlot(firstGloasSlot.plus(1));

    importBlock(firstGloasBlock);

    assertThat(recentChainData.containsBlock(firstGloasBlock.getRoot())).isTrue();
    assertThat(
            recentChainData
                .getForkChoiceStrategy()
                .orElseThrow()
                .getParentBeaconBlockNode(ForkChoiceNode.createBase(firstGloasBlock.getRoot())))
        .contains(ForkChoiceNode.createBase(preGloasParent.getRoot()));
  }

  @Test
  void onBlock_gloasShouldRejectBlockWhoseParentPayloadIsInvalidatedWhileImporting() {
    // The parent payload can be invalidated between the on_block preconditions and the store
    // update, so the check must be repeated on the fork choice thread right before importing.
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(2);

    // Hold the child import after its preconditions have passed
    final SafeFuture<BroadcastValidationResult> broadcastValidationResult = new SafeFuture<>();
    when(blockBroadcastValidator.getResult()).thenReturn(broadcastValidationResult);
    executionLayer.setPayloadStatus(PayloadStatus.VALID);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(child.getSlot());
    final SafeFuture<BlockImportResult> importResult =
        forkChoice.onBlock(
            child.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertThat(importResult).isNotDone();

    invalidateExecutionPayload(parent, parentPayload);
    broadcastValidationResult.complete(BroadcastValidationResult.SUCCESS);

    assertBlockImportFailure(importResult, FailureReason.DOES_NOT_DESCEND_FROM_LATEST_FINALIZED);
    assertThat(recentChainData.containsBlock(child.getRoot())).isFalse();
    assertThat(forkChoiceStrategy.getBlockData(child.getRoot())).isEmpty();
  }

  @Test
  void onAttestation_gloasFullVoteShouldWaitForExecutionPayload() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(targetBlock);

    final UInt64 attestationSlot = targetBlock.getSlot().plus(1);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(attestationSlot.plus(1));
    final ValidatableAttestation attestation =
        createPrevalidatedFullPayloadAttestation(targetBlock, attestationSlot);

    assertThat(forkChoice.onAttestation(attestation))
        .isCompletedWithValue(AttestationProcessingResult.UNKNOWN_EXECUTION_PAYLOAD);

    assertFullPayloadVoteIsPending(targetBlock);
  }

  @Test
  void onAttestation_gloasFullVoteShouldRequireReprocessingWhenPayloadArrives() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(targetBlock);

    final UInt64 attestationSlot = targetBlock.getSlot().plus(1);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(attestationSlot);
    final ValidatableAttestation attestation =
        createPrevalidatedFullPayloadAttestation(targetBlock, attestationSlot);

    assertThat(forkChoice.onAttestation(attestation))
        .isCompletedWithValue(AttestationProcessingResult.UNKNOWN_EXECUTION_PAYLOAD);

    importPayload(targetBlock);

    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(
            forkChoiceStrategy
                .getBlockData(targetBlock.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL)
                .orElseThrow()
                .getWeight())
        .isEqualTo(ZERO);
  }

  @Test
  void onAttestation_gloasFullVoteFromCurrentSlotShouldBeDeferredWhenPayloadIsPresent() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(targetBlock);
    importPayload(targetBlock);

    final UInt64 attestationSlot = targetBlock.getSlot().plus(1);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(attestationSlot);
    final ValidatableAttestation attestation =
        createPrevalidatedFullPayloadAttestation(targetBlock, attestationSlot);

    assertThat(forkChoice.onAttestation(attestation))
        .isCompletedWithValue(AttestationProcessingResult.DEFER_FOR_FORK_CHOICE);

    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(fullPayloadWeight(forkChoiceStrategy, targetBlock)).isEqualTo(ZERO);

    // The deferred vote is applied at the start of the next slot
    forkChoice.onTick(
        spec.computeTimeMillisAtSlot(
            attestationSlot.plus(1), recentChainData.getGenesisTimeMillis()),
        Optional.empty());
    processHead(attestationSlot.plus(1));

    assertThat(fullPayloadWeight(forkChoiceStrategy, targetBlock)).isGreaterThan(ZERO);
  }

  private UInt64 fullPayloadWeight(
      final ReadOnlyForkChoiceStrategy forkChoiceStrategy, final SignedBlockAndState block) {
    return forkChoiceStrategy
        .getBlockData(block.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL)
        .orElseThrow()
        .getWeight();
  }

  @Test
  void applyIndexedAttestations_gloasFullVoteShouldNotApplyWhenExecutionPayloadMissing() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState targetBlock = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(targetBlock);

    final UInt64 attestationSlot = targetBlock.getSlot().plus(1);
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(attestationSlot.plus(1));
    final ValidatableAttestation attestation =
        createPrevalidatedFullPayloadAttestation(targetBlock, attestationSlot);

    assertThat(forkChoice.applyIndexedAttestations(List.of(attestation)))
        .isCompletedWithValue(List.of(attestation));

    assertFullPayloadVoteIsPending(targetBlock);
  }

  private void assertFullPayloadVoteIsPending(final SignedBlockAndState targetBlock) {
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();
    assertThat(
            forkChoiceStrategy.getBlockData(
                targetBlock.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(
            forkChoiceStrategy
                .getBlockData(targetBlock.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY)
                .orElseThrow()
                .getWeight())
        .isEqualTo(ZERO);
  }

  @Test
  void onExecutionPayloadEnvelope_invalidChildPayloadShouldInvalidateOptimisticParentPayload() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        recentChainData.getForkChoiceStrategy().orElseThrow();

    final SignedBlockAndState grandparent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(grandparent);
    importPayload(grandparent);
    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(2);
    importBlock(parent);
    importPayloadOptimistically(parent);
    // The child builds on FULL(parent)
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(3);
    importBlock(child);

    // The execution layer finds the parent payload invalid while validating the child's payload
    importPayloadWithStatus(child, invalidWithLatestValidPayloadOf(grandparent));

    assertThat(
            forkChoiceStrategy.getBlockData(
                parent.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(forkChoiceStrategy.getBlockData(child.getRoot())).isEmpty();
    assertThat(
            forkChoiceStrategy
                .getBlockData(parent.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY)
                .map(ProtoNodeData::isOptimistic))
        .contains(false);
  }

  /**
   * Blocks dropped from fork choice because the execution layer invalidated the payload they build
   * on must still lose their hot rows at finalization, or the restart has rows without a parent.
   */
  @Test
  void onForkChoiceUpdatedResult_gloasShouldPruneBlocksBuiltOnInvalidatedPayloadAtFinalization() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState grandparent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(grandparent);
    importPayload(grandparent);
    final ChainBuilder canonicalChain = chainBuilder.fork();

    // The execution layer is syncing: the parent's payload is imported optimistically and blocks
    // building on FULL(parent) are imported before the verdict. The last one sits above the slot
    // finalized below, so it is only pruned because its parent is.
    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(2);
    importBlock(parent);
    final SignedExecutionPayloadEnvelope parentPayload = importPayloadOptimistically(parent);
    final SignedBlockAndState child1 = chainBuilder.fork().generateBlockAtSlot(3);
    final SignedBlockAndState child2 = chainBuilder.fork().generateBlockAtSlot(4);
    final SignedBlockAndState child3 = chainBuilder.fork().generateBlockAtSlot(20);
    for (final SignedBlockAndState child : List.of(child1, child2, child3)) {
      assertThat(getExecutionPayloadBidParentBlockHash(child))
          .isEqualTo(parentPayload.getMessage().getPayload().getBlockHash());
      importBlock(child);
    }

    // The execution layer catches up and answers INVALID for the parent's payload
    invalidateExecutionPayload(parent, parentPayload);
    assertThat(recentChainData.containsBlock(parent.getRoot())).isTrue();
    assertThat(recentChainData.containsBlock(child1.getRoot())).isFalse();
    assertThat(recentChainData.containsBlock(child2.getRoot())).isFalse();
    assertThat(recentChainData.containsBlock(child3.getRoot())).isFalse();

    // The canonical chain never included the parent, and finality moves past it
    saveCanonicalBlocks(storageSystem, canonicalChain, 5, 25);
    finalizeCheckpoint(storageSystem, canonicalChain.getCurrentCheckpointForEpoch(2));
    assertThat(recentChainData.getFinalizedEpoch()).isEqualTo(UInt64.valueOf(2));
    assertThat(canonicalChain.getCurrentCheckpointForEpoch(2).getEpochStartSlot(spec))
        .isLessThan(child3.getSlot());

    assertThat(storageSystem.database().getHotBlock(parent.getRoot())).isEmpty();
    assertThat(storageSystem.database().getHotBlock(child1.getRoot())).isEmpty();
    assertThat(storageSystem.database().getHotBlock(child2.getRoot())).isEmpty();
    assertThat(storageSystem.database().getHotBlock(child3.getRoot())).isEmpty();

    storageSystem.restarted();
  }

  /**
   * Blocks pruned at one finalization stay in the protoarray until it is compacted. The next
   * finalization must not prune them again: they are no longer finalized in that update, so their
   * finalized payload envelope would be deleted as non-canonical.
   */
  @Test
  void finalization_shouldKeepFinalizedPayloadEnvelopeWhenFinalizingAgainBeforeCompaction() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    recentChainData.getUpdatableForkChoiceStrategy().orElseThrow().setPruneThreshold(10_000);

    saveCanonicalBlocks(storageSystem, chainBuilder, 1, 33);
    final SignedBlockAndState finalizedFirst = chainBuilder.getBlockAndStateAtSlot(10);
    finalizeCheckpoint(storageSystem, chainBuilder.getCurrentCheckpointForEpoch(2));
    assertThat(storageSystem.database().getHotBlock(finalizedFirst.getRoot())).isEmpty();
    assertThat(
            storageSystem.database().getBlindedExecutionPayloadEnvelope(finalizedFirst.getRoot()))
        .isPresent();

    finalizeCheckpoint(storageSystem, chainBuilder.getCurrentCheckpointForEpoch(3));
    assertThat(recentChainData.getFinalizedEpoch()).isEqualTo(UInt64.valueOf(3));

    assertThat(
            storageSystem.database().getBlindedExecutionPayloadEnvelope(finalizedFirst.getRoot()))
        .isPresent();
  }

  /**
   * A database written before finalization pruned such blocks can already hold hot rows whose
   * parent row is gone. The node must still start, and finalization must prune them afterwards.
   */
  @Test
  void restart_gloasShouldRebuildAndPruneHotBlocksWhoseParentIsNotInTheDatabase() {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));

    final SignedBlockAndState grandparent = chainBuilder.generateBlockAtSlot(ONE);
    importBlock(grandparent);
    importPayload(grandparent);
    final ChainBuilder canonicalChain = chainBuilder.fork();

    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(2);
    importBlock(parent);
    importPayload(parent);
    final SignedBlockAndState child1 = chainBuilder.fork().generateBlockAtSlot(3);
    final SignedBlockAndState child2 = chainBuilder.fork().generateBlockAtSlot(4);
    importBlock(child1);
    importBlock(child2);
    saveCanonicalBlocks(storageSystem, canonicalChain, 5, 10);

    // As left behind by finalization before it pruned these blocks: the parent's row is gone, its
    // children's rows are not
    storageSystem.database().deleteHotBlocks(Set.of(parent.getRoot()));

    final StorageSystem restarted = storageSystem.restarted();
    assertThat(restarted.recentChainData().containsBlock(child1.getRoot())).isTrue();
    assertThat(restarted.recentChainData().containsBlock(child2.getRoot())).isTrue();

    saveCanonicalBlocks(restarted, canonicalChain, 11, 25);
    finalizeCheckpoint(restarted, canonicalChain.getCurrentCheckpointForEpoch(2));

    assertThat(restarted.database().getHotBlock(child1.getRoot())).isEmpty();
    assertThat(restarted.database().getHotBlock(child2.getRoot())).isEmpty();
    restarted.restarted();
  }

  private void finalizeCheckpoint(final StorageSystem storage, final Checkpoint checkpoint) {
    final StoreTransaction tx = storage.recentChainData().startStoreTransaction();
    tx.setFinalizedCheckpoint(checkpoint, false);
    assertThat(tx.commit()).isCompleted();
  }

  private void saveCanonicalBlocks(
      final StorageSystem storage,
      final ChainBuilder canonicalChain,
      final long fromSlot,
      final long toSlot) {
    for (long slot = fromSlot; slot <= toSlot; slot++) {
      final SignedBlockAndState block = canonicalChain.generateBlockAtSlot(slot);
      storage.chainUpdater().saveBlock(block);
      storage
          .chainUpdater()
          .saveExecutionPayload(canonicalChain.getExecutionPayload(block.getRoot()).orElseThrow());
    }
  }

  private PayloadStatus invalidWithLatestValidPayloadOf(final SignedBlockAndState block) {
    final Bytes32 latestValidHash =
        chainBuilder
            .getExecutionPayloadAtSlot(block.getSlot())
            .orElseThrow()
            .getMessage()
            .getPayload()
            .getBlockHash();
    return PayloadStatus.invalid(Optional.of(latestValidHash), Optional.of("bad payload"));
  }

  private void importPayloadWithStatus(
      final SignedBlockAndState block, final PayloadStatus payloadStatus) {
    executionLayer.setPayloadStatus(payloadStatus);
    assertThat(
            forkChoice.onExecutionPayloadEnvelope(
                chainBuilder.getExecutionPayloadAtSlot(block.getSlot()).orElseThrow(),
                executionLayer,
                Optional.of(mock(ReceivedExecutionPayloadEventsChannel.class))))
        .isCompletedWithValueMatching(result -> !result.isSuccessful());
  }

  /** Imports the block's execution payload while the execution layer is still syncing. */
  private SignedExecutionPayloadEnvelope importPayloadOptimistically(
      final SignedBlockAndState block) {
    final SignedExecutionPayloadEnvelope payload =
        chainBuilder.getExecutionPayloadAtSlot(block.getSlot()).orElseThrow();
    executionLayer.setPayloadStatus(PayloadStatus.SYNCING);
    // the execution layer also answers SYNCING to the following forkchoiceUpdated
    setForkChoiceNotifierForkChoiceUpdatedResult(PayloadStatus.SYNCING);
    final SafeFuture<ExecutionPayloadImportResult> payloadImportResult =
        forkChoice.onExecutionPayloadEnvelope(
            payload,
            executionLayer,
            Optional.of(mock(ReceivedExecutionPayloadEventsChannel.class)));
    assertThat(payloadImportResult)
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isImportedOptimistically);
    assertThat(
            recentChainData
                .getForkChoiceStrategy()
                .orElseThrow()
                .getBlockData(block.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL)
                .map(ProtoNodeData::isOptimistic))
        .contains(true);
    return payload;
  }

  /** Delivers an INVALID forkchoiceUpdated verdict for FULL(block). */
  private void invalidateExecutionPayload(
      final SignedBlockAndState block, final SignedExecutionPayloadEnvelope payload) {
    final ExecutionPayload executionPayload = payload.getMessage().getPayload();
    forkChoice.onForkChoiceUpdatedResult(
        new ForkChoiceUpdatedResultNotification(
            new ForkChoiceState(
                ForkChoiceNode.createFull(block.getRoot()),
                block.getSlot(),
                executionPayload.getBlockNumber(),
                executionPayload.getBlockHash(),
                Bytes32.ZERO,
                Bytes32.ZERO,
                true),
            Optional.empty(),
            false,
            SafeFuture.completedFuture(
                new ForkChoiceUpdatedResult(
                    PayloadStatus.invalid(Optional.empty(), Optional.of("bad payload")),
                    Optional.empty()))));
  }

  private Bytes32 getExecutionPayloadBidParentBlockHash(final SignedBlockAndState block) {
    return BeaconBlockBodyGloas.required(block.getBlock().getMessage().getBody())
        .getSignedExecutionPayloadBid()
        .getMessage()
        .getParentBlockHash();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void initializeFromAnchorPoint_gloasShouldNotMarkCheckpointAnchorAsFull(
      final boolean stateOnlyAnchor) {
    setupWithSpec(
        TestSpecFactory.createMinimalGloas(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP)));
    storageSystem.chainUpdater().advanceChainUntil(spec.computeStartSlotAtEpoch(UInt64.valueOf(3)));
    final SignedBlockAndState anchorBlockAndState =
        chainBuilder.getLatestBlockAndStateAtEpochBoundary(UInt64.valueOf(2));
    final AnchorPoint anchor =
        stateOnlyAnchor
            ? AnchorPoint.fromInitialState(spec, anchorBlockAndState.getState())
            : AnchorPoint.fromInitialBlockAndState(spec, anchorBlockAndState);

    final StorageSystem checkpointStorageSystem =
        InMemoryStorageSystemBuilder.create()
            .storageMode(StateStorageMode.PRUNE)
            .specProvider(spec)
            .numberOfValidators(16)
            .build();
    final RecentChainData checkpointRecentChainData = checkpointStorageSystem.recentChainData();
    checkpointRecentChainData.initializeFromAnchorPoint(
        anchor, spec.computeTimeAtSlot(anchor.getBlockSlot(), genesis.getState().getGenesisTime()));
    // As in BeaconChainController, the head is selected while fork choice is constructed
    createForkChoice(checkpointRecentChainData);
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
        checkpointRecentChainData.getForkChoiceStrategy().orElseThrow();
    final ChainHead head = checkpointRecentChainData.getChainHead().orElseThrow();
    assertThat(head.getRoot()).isEqualTo(anchor.getRoot());

    // The anchor payload is only known once its real envelope is received, so fork choice does not
    // treat the anchor as FULL
    assertThat(head.getPayloadStatus()).isNotEqualTo(ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL);
    assertThat(
            forkChoiceStrategy.getBlockData(
                anchor.getRoot(), ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL))
        .isEmpty();
    assertThat(
            checkpointRecentChainData.getStore().getExecutionPayloadIfAvailable(anchor.getRoot()))
        .isEmpty();
    assertThat(
            checkpointStorageSystem.database().getBlindedExecutionPayloadEnvelope(anchor.getRoot()))
        .isEmpty();
  }

  private ForkChoice createForkChoice(final RecentChainData recentChainData) {
    return createForkChoice(recentChainData, eventThread);
  }

  private ForkChoice createForkChoice(
      final RecentChainData recentChainData, final InlineEventThread forkChoiceThread) {
    return new ForkChoice(
        spec,
        timeProvider,
        forkChoiceThread,
        recentChainData,
        forkChoiceNotifier,
        new ForkChoiceStateProvider(forkChoiceThread, recentChainData),
        new TickProcessor(spec, recentChainData),
        transitionBlockValidator,
        FastConfirmationTracker.NOOP,
        DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
        LateBlockReorgPreparationHandler.NOOP,
        debugDataDumper,
        metricsSystem,
        AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
  }

  private void importPayload(final SignedBlockAndState targetBlock) {
    final ReceivedExecutionPayloadEventsChannel receivedExecutionPayloadEventsChannelPublisher =
        mock(ReceivedExecutionPayloadEventsChannel.class);
    final SignedExecutionPayloadEnvelope payload =
        chainBuilder.getExecutionPayloadAtSlot(targetBlock.getSlot()).orElseThrow();
    final SafeFuture<ExecutionPayloadImportResult> payloadImportResult =
        forkChoice.onExecutionPayloadEnvelope(
            payload, executionLayer, Optional.of(receivedExecutionPayloadEventsChannelPublisher));

    assertThat(payloadImportResult)
        .isCompletedWithValueMatching(ExecutionPayloadImportResult::isSuccessful);

    verify(receivedExecutionPayloadEventsChannelPublisher).onExecutionPayloadAvailable(payload);
  }

  private ValidatableAttestation createPrevalidatedFullPayloadAttestation(
      final SignedBlockAndState targetBlock, final UInt64 attestationSlot) {
    return createPrevalidatedAttestation(targetBlock, attestationSlot, UInt64.ONE);
  }

  private ValidatableAttestation createPrevalidatedAttestation(
      final SignedBlockAndState targetBlock, final UInt64 attestationSlot, final UInt64 index) {
    final UInt64 targetEpoch = spec.computeEpochAtSlot(attestationSlot);
    final Bytes32 targetRoot =
        recentChainData
            .getForkChoiceStrategy()
            .orElseThrow()
            .getAncestor(targetBlock.getRoot(), spec.computeStartSlotAtEpoch(targetEpoch))
            .orElse(targetBlock.getRoot());
    final AttestationData data =
        new AttestationData(
            attestationSlot,
            index,
            targetBlock.getRoot(),
            recentChainData.getStore().getJustifiedCheckpoint(),
            new Checkpoint(targetEpoch, targetRoot));
    final ValidatableAttestation validatableAttestation =
        ValidatableAttestation.from(
            spec,
            attestationSchema.create(
                attestationSchema.getAggregationBitsSchema().ofBits(16),
                data,
                BLSSignature.empty(),
                () -> attestationSchema.createEmptyCommitteeBits().orElseThrow()));
    validatableAttestation.setIndexedAttestation(
        new IndexedAttestationLight(List.of(UInt64.ZERO), data, BLSSignature.empty()));
    validatableAttestation.setValidIndexedAttestation();
    return validatableAttestation;
  }

  private UInt64 applyAttestationFromValidator(
      final UInt64 validatorIndex, final SignedBlockAndState targetBlock) {
    // Note this attestation is wildly invalid but we're going to shove it straight into fork choice
    // as pre-validated.
    final UInt64 updatedAttestationSlot = UInt64.valueOf(20);
    final ValidatableAttestation updatedVote =
        ValidatableAttestation.from(
            spec,
            attestationSchema.create(
                attestationSchema.getAggregationBitsSchema().ofBits(16),
                new AttestationData(
                    updatedAttestationSlot,
                    UInt64.ONE,
                    targetBlock.getRoot(),
                    recentChainData.getStore().getJustifiedCheckpoint(),
                    new Checkpoint(
                        spec.computeEpochAtSlot(updatedAttestationSlot), targetBlock.getRoot())),
                dataStructureUtil.randomSignature()));
    updatedVote.setIndexedAttestation(
        new IndexedAttestationLight(
            List.of(validatorIndex),
            updatedVote.getData(),
            updatedVote.getAttestation().getAggregateSignature()));

    assertThat(forkChoice.applyIndexedAttestations(List.of(updatedVote)))
        .isCompletedWithValue(List.of());
    return updatedAttestationSlot;
  }

  private void assertBlockImportedSuccessfully(
      final SafeFuture<BlockImportResult> importResult, final boolean optimistically) {
    assertThat(importResult).isCompleted();
    final BlockImportResult result = safeJoin(importResult);
    assertThat(result.isSuccessful()).describedAs(result.toString()).isTrue();
    assertThat(result.isImportedOptimistically())
        .describedAs(result.toString())
        .isEqualTo(optimistically);
  }

  private void setBlobSidecarsAvailabilityResult(
      final DataAndValidationResult<BlobSidecar> result) {
    final SafeFuture<DataAndValidationResult<BlobSidecar>> resultFuture =
        SafeFuture.completedFuture(result);
    doReturn(resultFuture).when(blobSidecarsAvailabilityChecker).getAvailabilityCheckResult();
    doReturn(resultFuture)
        .when(blobSidecarsAvailabilityChecker)
        .getAndLogAvailabilityCheckResult(any());
  }

  private SafeFuture<BlockImportResult> importBlockNoResultCheck(final SignedBlockAndState block) {
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block.getSlot());
    return forkChoice.onBlock(
        block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
  }

  private void importBlock(final SignedBlockAndState block) {
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block.getSlot());
    final SafeFuture<BlockImportResult> result =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertBlockImportedSuccessfully(result, false);
  }

  private void importBlockOptimistically(final SignedBlockAndState block) {
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block.getSlot());
    final SafeFuture<BlockImportResult> result =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertBlockImportedSuccessfully(result, true);
  }

  private UInt64 getEpochAfterMinSeedLookahead() {
    return UInt64.valueOf(spec.getGenesisSpecConfig().getMinSeedLookahead() + 2L);
  }

  private UInt64 getDependentSlotForEpoch(final UInt64 currentEpoch) {
    final int minSeedLookahead = spec.getSpecConfig(currentEpoch).getMinSeedLookahead();
    return spec.computeStartSlotAtEpoch(currentEpoch.minus(minSeedLookahead)).minus(1);
  }

  private SignedBlockAndState saveChainUntil(final ChainBuilder chain, final UInt64 slot) {
    SignedBlockAndState latestBlock = chain.getLatestBlockAndState();
    while (chain.getLatestSlot().isLessThan(slot)) {
      latestBlock = chain.generateNextBlock();
      storageSystem.chainUpdater().saveBlock(latestBlock);
    }
    return latestBlock;
  }

  private SignedBlockAndState saveDivergentNextBlock(final ChainBuilder chain) {
    final SignedBlockAndState block =
        chain.generateNextBlock(
            BlockOptions.create().setEth1Data(dataStructureUtil.randomEth1Data()));
    storageSystem.chainUpdater().saveBlock(block);
    return block;
  }

  private void applyVotesToTargetBlock(final SignedBlockAndState targetBlock) {
    for (int validatorIndex = 0; validatorIndex < 4; validatorIndex++) {
      applyAttestationFromValidator(UInt64.valueOf(validatorIndex), targetBlock);
    }
  }

  private void tickToSlot(final UInt64 slot) {
    forkChoice.onTick(
        spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis()),
        Optional.empty());
  }

  private void assertBlockImportFailure(
      final SafeFuture<BlockImportResult> importResult, final FailureReason failureReason) {
    assertThat(importResult).isCompleted();
    final BlockImportResult result = safeJoin(importResult);
    assertThat(result.getFailureReason()).isEqualTo(failureReason);
  }

  private void importBlockAndAssertFailure(
      final SignedBlockAndState block, final FailureReason failureReason) {
    storageSystem.chainUpdater().advanceCurrentSlotToAtLeast(block.getSlot());
    final SafeFuture<BlockImportResult> result =
        forkChoice.onBlock(
            block.getBlock(), Optional.empty(), blockBroadcastValidator, executionLayer);
    assertBlockImportFailure(result, failureReason);
  }

  private void processHead(final UInt64 slot) {
    assertThat(forkChoice.processHead(slot)).isCompleted();
  }

  private void recreateForkChoice(
      final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler) {
    recreateForkChoice(false, lateBlockReorgPreparationHandler);
  }

  private void recreateForkChoice(
      final boolean fastConfirmationEnabled,
      final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler) {
    final FastConfirmationTracker fastConfirmationTracker =
        fastConfirmationEnabled
            ? FastConfirmationTracker.create(
                spec,
                Optional.empty(),
                FastConfirmationEventChannel.NOOP,
                metricsSystem,
                StubTimeProvider.withTimeInMillis(0))
            : FastConfirmationTracker.NOOP;
    recreateForkChoice(fastConfirmationTracker, lateBlockReorgPreparationHandler);
  }

  private void recreateForkChoice(
      final FastConfirmationTracker fastConfirmationTracker,
      final LateBlockReorgPreparationHandler lateBlockReorgPreparationHandler) {
    forkChoice =
        new ForkChoice(
            spec,
            timeProvider,
            eventThread,
            recentChainData,
            forkChoiceNotifier,
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            fastConfirmationTracker,
            DEFAULT_FORK_CHOICE_LATE_BLOCK_REORG_ENABLED,
            lateBlockReorgPreparationHandler,
            debugDataDumper,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.SIMPLE));
    // Started as BeaconChainController does, so the per-slot fast confirmation pipeline runs.
    assertThat(forkChoice.getFastConfirmationService().start()).isCompleted();
  }

  private IntSet ptcPositions(final int count) {
    final IntSet positions = new IntOpenHashSet();
    for (int i = 0; i < count; i++) {
      positions.add(i);
    }
    return positions;
  }

  private void setForkChoiceNotifierForkChoiceUpdatedResult(final PayloadStatus status) {
    setForkChoiceNotifierConsecutiveForkChoiceUpdatedResults(List.of(status));
  }

  private void setForkChoiceNotifierConsecutiveForkChoiceUpdatedResults(
      final List<PayloadStatus> statuses) {
    if (statuses.isEmpty()) {
      return;
    }
    Stubber stubber = null;
    for (PayloadStatus status : statuses) {
      Optional<ForkChoiceUpdatedResult> result =
          Optional.ofNullable(status)
              .map(payloadStatus -> new ForkChoiceUpdatedResult(payloadStatus, Optional.empty()));
      Answer<Void> onForkChoiceUpdatedResultAnswer = getOnForkChoiceUpdatedResultAnswer(result);
      if (stubber == null) {
        stubber = doAnswer(onForkChoiceUpdatedResultAnswer);
      } else {
        stubber.doAnswer(onForkChoiceUpdatedResultAnswer);
      }
    }
    stubber.when(forkChoiceNotifier).onForkChoiceUpdated(any(), any());
  }

  private Answer<Void> getOnForkChoiceUpdatedResultAnswer(
      final Optional<ForkChoiceUpdatedResult> result) {
    return invocation -> {
      result.ifPresent(
          forkChoiceUpdatedResult ->
              forkChoice.onForkChoiceUpdatedResult(
                  new ForkChoiceUpdatedResultNotification(
                      invocation.getArgument(0),
                      Optional.empty(),
                      false,
                      SafeFuture.completedFuture(forkChoiceUpdatedResult))));
      return null;
    };
  }
}
