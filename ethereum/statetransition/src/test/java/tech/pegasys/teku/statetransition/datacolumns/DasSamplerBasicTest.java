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

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigFulu;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.block.BlockImportChannel;
import tech.pegasys.teku.statetransition.block.BlockImportChannel.BlockImportAndBroadcastValidationResults;
import tech.pegasys.teku.statetransition.datacolumns.DataAvailabilitySampler.SamplingEligibilityStatus;
import tech.pegasys.teku.statetransition.datacolumns.retriever.DataColumnSidecarRetriever;
import tech.pegasys.teku.statetransition.util.RPCFetchDelayProvider;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.store.UpdatableStore;

public class DasSamplerBasicTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalFulu();
  private static final UInt64 SAMPLING_INDEX_0 = UInt64.ZERO;
  private static final UInt64 SAMPLING_INDEX_2 = UInt64.valueOf(2);
  private static final UInt64 SAMPLING_INDEX_5 = UInt64.valueOf(5);
  private static final Set<UInt64> SAMPLING_INDICES =
      Set.of(SAMPLING_INDEX_0, SAMPLING_INDEX_2, SAMPLING_INDEX_5);
  private static final int MAX_RECENTLY_SAMPLED_BLOCKS = 64;

  private final StubTimeProvider stubTimeProvider = StubTimeProvider.withTimeInMillis(0);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(stubTimeProvider);
  private final RPCFetchDelayProvider rpcFetchDelayProvider = mock(RPCFetchDelayProvider.class);

  private RecentChainData recentChainData;
  private DataColumnSidecarCustody custody;
  private DataColumnSidecarRetriever retriever;
  private CurrentSlotProvider currentSlotProvider;
  private BlockImportChannel blockImportChannel;
  private CustodyGroupCountManager custodyGroupCountManager;
  private StubMetricsSystem metricsSystem;
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(0, SPEC);
  private final DataStructureUtil gloasDataStructureUtil =
      new DataStructureUtil(0, TestSpecFactory.createMinimalGloas());

  private DasSamplerBasicImpl sampler;

  @BeforeEach
  public void setUp() {
    custodyGroupCountManager = mock(CustodyGroupCountManager.class);
    when(custodyGroupCountManager.getSamplingColumnIndices()).thenReturn(SAMPLING_INDICES);
    recentChainData = mock(RecentChainData.class);
    custody = mock(DataColumnSidecarCustody.class);
    retriever = mock(DataColumnSidecarRetriever.class);
    currentSlotProvider = mock(CurrentSlotProvider.class);
    blockImportChannel = mock(BlockImportChannel.class);
    metricsSystem = new StubMetricsSystem();

    when(retriever.retrieve(any()))
        .thenReturn(SafeFuture.completedFuture(mock(DataColumnSidecar.class)));

    when(currentSlotProvider.getCurrentSlot()).thenReturn(UInt64.ZERO);
    when(custody.onNewValidatedDataColumnSidecar(any(), any())).thenReturn(SafeFuture.COMPLETE);

    sampler = createSampler(MAX_RECENTLY_SAMPLED_BLOCKS, metricsSystem);
  }

  private DasSamplerBasicImpl createSampler(
      final int maxRecentlySampledBlocks, final StubMetricsSystem metricsSystem) {
    return createSampler(SPEC, maxRecentlySampledBlocks, metricsSystem);
  }

  private DasSamplerBasicImpl createSampler(
      final Spec spec, final int maxRecentlySampledBlocks, final StubMetricsSystem metricsSystem) {
    return new DasSamplerBasicImpl(
        spec,
        asyncRunner,
        currentSlotProvider,
        rpcFetchDelayProvider,
        custody,
        retriever,
        custodyGroupCountManager,
        recentChainData,
        true,
        metricsSystem,
        maxRecentlySampledBlocks,
        blockImportChannel);
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldAddToTracker() {
    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);

    final Set<UInt64> remainingColumns = Set.of(SAMPLING_INDEX_2, SAMPLING_INDEX_5);

    sampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.RPC);

    assertSamplerTracker(sidecar.getBeaconBlockRoot(), sidecar.getSlot(), remainingColumns);
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldScheduleRPCFetchWhenDelayIsNonZero() {
    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);

    final Set<UInt64> remainingColumns = Set.of(SAMPLING_INDEX_2, SAMPLING_INDEX_5);

    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ofSeconds(1));

    sampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.RPC);

    assertSamplerTrackerHasRPCFetchScheduled(sidecar.getBeaconBlockRoot(), true);

    assertRPCFetchInMillis(
        sidecar.getSlot(), sidecar.getBeaconBlockRoot(), remainingColumns, 1_000);
    assertSamplerTrackerHasRPCFetchScheduled(sidecar.getBeaconBlockRoot(), false);
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldScheduleRPCFetchWhenDelayIsZero() {
    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);

    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ZERO);

    sampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.RPC);

    assertThat(asyncRunner.countDelayedActions()).isZero();
    assertSamplerTrackerHasRPCFetchScheduled(sidecar.getBeaconBlockRoot(), false);
  }

  @Test
  void checkDataAvailability_shouldAddToTrackerAndReturnCompletionFuture() {
    final SlotAndBlockRoot slotAndBlockRoot =
        new SlotAndBlockRoot(dataStructureUtil.randomSlot(), dataStructureUtil.randomBytes32());

    when(retriever.retrieve(any())).thenReturn(new SafeFuture<>());

    final SafeFuture<List<UInt64>> completionFuture =
        sampler.checkDataAvailability(slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot());

    assertSamplerTracker(
        slotAndBlockRoot.getBlockRoot(), slotAndBlockRoot.getSlot(), SAMPLING_INDICES);

    assertThat(
            sampler
                .getRecentlySampledColumnsByRoot()
                .get(slotAndBlockRoot.getBlockRoot())
                .completionFuture())
        .isSameAs(completionFuture);
    assertSamplerTrackerHasRPCFetchScheduled(slotAndBlockRoot.getBlockRoot(), true);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void checkDataAvailability_shouldHandleRemovalDuringCreation(final boolean replaceTracker)
      throws ReflectiveOperationException {
    final SlotAndBlockRoot block =
        new SlotAndBlockRoot(UInt64.ONE, dataStructureUtil.randomBytes32());
    removeTrackerDuringCreation(block, replaceTracker);
    when(rpcFetchDelayProvider.calculate(block.getSlot())).thenReturn(Duration.ZERO);
    when(retriever.retrieve(any())).thenReturn(new SafeFuture<>());

    final SafeFuture<List<UInt64>> availability =
        sampler.checkDataAvailability(block.getSlot(), block.getBlockRoot());

    if (!replaceTracker) {
      assertThat(availability).isCancelled();
      assertThat(sampler.getRecentlySampledColumnsByRoot()).isEmpty();
      return;
    }
    assertThat(availability).isNotDone();
    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .hasEntrySatisfying(
            block.getBlockRoot(),
            tracker -> assertThat(tracker.completionFuture()).isSameAs(availability));
    SAMPLING_INDICES.forEach(
        index ->
            sampler.onNewValidatedDataColumnSidecar(
                new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), index),
                RemoteOrigin.GOSSIP));
    assertThat(availability).isCompletedWithValueMatching(columns -> columns.size() == 3);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void onNewValidatedDataColumnSidecar_shouldHandleRemovalDuringCreation(
      final boolean replaceTracker) throws ReflectiveOperationException {
    final SlotAndBlockRoot block =
        new SlotAndBlockRoot(UInt64.ONE, dataStructureUtil.randomBytes32());
    removeTrackerDuringCreation(block, replaceTracker);
    when(rpcFetchDelayProvider.calculate(block.getSlot())).thenReturn(Duration.ZERO);

    sampler.onNewValidatedDataColumnSidecar(
        new DataColumnSlotAndIdentifier(block.getSlot(), block.getBlockRoot(), SAMPLING_INDEX_0),
        RemoteOrigin.GOSSIP);

    if (!replaceTracker) {
      assertThat(sampler.getRecentlySampledColumnsByRoot()).isEmpty();
      return;
    }
    assertSamplerTracker(
        block.getBlockRoot(), block.getSlot(), Set.of(SAMPLING_INDEX_2, SAMPLING_INDEX_5));
  }

  private void removeTrackerDuringCreation(
      final SlotAndBlockRoot block, final boolean replaceTracker)
      throws ReflectiveOperationException {
    final Map<Bytes32, DataColumnSamplingTracker> trackers =
        spy(sampler.getRecentlySampledColumnsByRoot());
    final Field trackersField =
        DasSamplerBasicImpl.class.getDeclaredField("recentlySampledColumnsByRoot");
    trackersField.setAccessible(true);
    trackersField.set(sampler, trackers);
    final AtomicBoolean removed = new AtomicBoolean();
    doAnswer(
            invocation -> {
              final DataColumnSamplingTracker tracker =
                  (DataColumnSamplingTracker) invocation.callRealMethod();
              // Force eviction after insertion, before getOrCreateTracker checks its identity.
              if (removed.compareAndSet(false, true)) {
                sampler.removeAllForBlock(block);
                if (replaceTracker) {
                  trackers.put(
                      block.getBlockRoot(),
                      DataColumnSamplingTracker.create(
                          block.getSlot(),
                          block.getBlockRoot(),
                          custodyGroupCountManager,
                          Optional.empty()));
                }
              }
              return tracker;
            })
        .when(trackers)
        .computeIfAbsent(eq(block.getBlockRoot()), any());
  }

  @Test
  @SuppressWarnings("FutureReturnValueIgnored")
  void checkDataAvailability_shouldCallRetrieverForMissingColumnsAndCallCustodyOnRetrieval() {
    final SignedBeaconBlockHeader block = dataStructureUtil.randomSignedBeaconBlockHeader();
    final SlotAndBlockRoot slotAndBlockRoot =
        new SlotAndBlockRoot(block.getMessage().getSlot(), block.getMessage().getRoot());

    final Map<UInt64, DataColumnSidecar> missingColumnSidecars =
        SAMPLING_INDICES.stream()
            .map(index -> dataStructureUtil.randomDataColumnSidecar(block, index))
            .collect(
                Collectors.toUnmodifiableMap(DataColumnSidecar::getIndex, Function.identity()));
    final Map<UInt64, SafeFuture<DataColumnSidecar>> futureSidecarsByIndex =
        missingColumnSidecars.values().stream()
            .map(DataColumnSidecar::getIndex)
            .map(index -> entry(index, new SafeFuture<DataColumnSidecar>()))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    final DataColumnSidecar lateArrivedSidecar = missingColumnSidecars.get(SAMPLING_INDEX_0);
    final Set<UInt64> remainingColumnsIndices = Set.of(SAMPLING_INDEX_2, SAMPLING_INDEX_5);

    // prepare retriever mock to return futures when called
    doAnswer(
            invocation -> {
              final DataColumnSlotAndIdentifier id = invocation.getArgument(0);
              return futureSidecarsByIndex.get(id.columnIndex());
            })
        .when(retriever)
        .retrieve(any());

    when(rpcFetchDelayProvider.calculate(slotAndBlockRoot.getSlot()))
        .thenReturn(Duration.ofSeconds(1));

    // da check is requested
    sampler.checkDataAvailability(slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot());

    assertSamplerTrackerHasRPCFetchScheduled(slotAndBlockRoot.getBlockRoot(), true);

    assertRPCFetchInMillis(
        slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot(), SAMPLING_INDICES, 1_000);

    // we receive one sidecar late, while retriever is still working
    sampler.onNewValidatedDataColumnSidecar(lateArrivedSidecar, RemoteOrigin.GOSSIP);

    // let the retriever complete all the futures
    futureSidecarsByIndex.forEach(
        (index, future) -> future.complete(missingColumnSidecars.get(index)));

    // verify RPC fetch schedule is reset
    assertSamplerTrackerHasRPCFetchScheduled(slotAndBlockRoot.getBlockRoot(), false);

    // verify we never called custody for the late sidecar arrival
    verify(custody, never()).onNewValidatedDataColumnSidecar(eq(lateArrivedSidecar), any());

    // verify we call custody for all the retrieved sidecars
    for (final UInt64 missingColumn : remainingColumnsIndices) {
      verify(custody)
          .onNewValidatedDataColumnSidecar(
              missingColumnSidecars.get(missingColumn), RemoteOrigin.RPC);
    }

    verifyNoMoreInteractions(retriever);
    verifyNoMoreInteractions(custody);
  }

  @Test
  @SuppressWarnings("FutureReturnValueIgnored")
  void checkDataAvailability_shouldSetRPCFetchedToFalseOnFailureAndRPCFetchesAgain() {
    final SlotAndBlockRoot slotAndBlockRoot =
        new SlotAndBlockRoot(dataStructureUtil.randomSlot(), dataStructureUtil.randomBytes32());

    when(retriever.retrieve(any()))
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("error")));

    final SafeFuture<List<UInt64>> completionFuture =
        sampler.checkDataAvailability(slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot());

    assertSamplerTracker(
        slotAndBlockRoot.getBlockRoot(), slotAndBlockRoot.getSlot(), SAMPLING_INDICES);

    assertThat(
            sampler
                .getRecentlySampledColumnsByRoot()
                .get(slotAndBlockRoot.getBlockRoot())
                .completionFuture())
        .isSameAs(completionFuture);
    assertSamplerTrackerHasRPCFetchScheduled(slotAndBlockRoot.getBlockRoot(), false);

    verify(retriever, times(SAMPLING_INDICES.size())).retrieve(any());

    when(retriever.retrieve(any())).thenReturn(new SafeFuture<>());

    final SafeFuture<List<UInt64>> secondCompletionFuture =
        sampler.checkDataAvailability(slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot());

    assertSamplerTracker(
        slotAndBlockRoot.getBlockRoot(), slotAndBlockRoot.getSlot(), SAMPLING_INDICES);

    verify(retriever, times(SAMPLING_INDICES.size() * 2)).retrieve(any());

    assertThat(secondCompletionFuture).isSameAs(completionFuture);
    assertSamplerTrackerHasRPCFetchScheduled(slotAndBlockRoot.getBlockRoot(), true);
  }

  @Test
  @SuppressWarnings("FutureReturnValueIgnored")
  void checkDataAvailability_shouldRPCFetchImmediatelyIfNotPreviouslyScheduled() {
    final SlotAndBlockRoot slotAndBlockRoot =
        new SlotAndBlockRoot(dataStructureUtil.randomSlot(), dataStructureUtil.randomBytes32());

    when(retriever.retrieve(any())).thenReturn(new SafeFuture<>());

    when(rpcFetchDelayProvider.calculate(slotAndBlockRoot.getSlot())).thenReturn(Duration.ZERO);

    sampler.checkDataAvailability(slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot());

    assertRPCFetchInMillis(
        slotAndBlockRoot.getSlot(), slotAndBlockRoot.getBlockRoot(), SAMPLING_INDICES, 0);
  }

  @Test
  @SuppressWarnings("FutureReturnValueIgnored")
  void shouldHandleMultipleTrackersFromMultipleEntryPoints() {
    final DataColumnSlotAndIdentifier source1 =
        new DataColumnSlotAndIdentifier(
            dataStructureUtil.randomSlot(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomUInt64());
    final DataColumnSidecar source2 =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), dataStructureUtil.randomUInt64());
    final SlotAndBlockRoot source3 =
        new SlotAndBlockRoot(dataStructureUtil.randomSlot(), dataStructureUtil.randomBytes32());

    sampler.onNewValidatedDataColumnSidecar(source1, RemoteOrigin.CUSTODY);
    sampler.onNewValidatedDataColumnSidecar(source2, RemoteOrigin.RPC);
    sampler.checkDataAvailability(source3.getSlot(), source3.getBlockRoot());

    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .containsKey(source1.blockRoot())
        .containsKey(source2.getBeaconBlockRoot())
        .containsKey(source3.getBlockRoot());
  }

  @Test
  void flush_shouldForwardToRetriever() {
    sampler.flush();
    verify(retriever).flush();
  }

  @Test
  void checkSamplingEligibility_shouldReturnBeforeFulu() {
    final DasSamplerBasicImpl preFuluSampler =
        createSampler(
            TestSpecFactory.createMinimalDeneb(),
            MAX_RECENTLY_SAMPLED_BLOCKS,
            new StubMetricsSystem());

    assertThat(preFuluSampler.checkSamplingEligibility(UInt64.ZERO, true))
        .isEqualTo(SamplingEligibilityStatus.NOT_REQUIRED_BEFORE_FULU);
  }

  @Test
  void checkSamplingEligibility_shouldIncludeCustodyBoundary() {
    final UInt64 retentionEpochs =
        UInt64.valueOf(
            SpecConfigFulu.required(SPEC.getGenesisSpecConfig())
                .getMinEpochsForDataColumnSidecarsRequests());
    when(currentSlotProvider.getCurrentSlot())
        .thenReturn(SPEC.computeStartSlotAtEpoch(retentionEpochs));

    assertThat(sampler.checkSamplingEligibility(UInt64.ZERO, true))
        .isEqualTo(SamplingEligibilityStatus.REQUIRED);
    assertThat(sampler.checkSamplingEligibility(UInt64.ZERO, false))
        .isEqualTo(SamplingEligibilityStatus.NOT_REQUIRED_NO_BLOBS);

    when(currentSlotProvider.getCurrentSlot())
        .thenReturn(SPEC.computeStartSlotAtEpoch(retentionEpochs.plus(1)));

    assertThat(sampler.checkSamplingEligibility(UInt64.ZERO, true))
        .isEqualTo(SamplingEligibilityStatus.NOT_REQUIRED_OLD_EPOCH);
    assertThat(sampler.checkSamplingEligibility(UInt64.ZERO, false))
        .isEqualTo(SamplingEligibilityStatus.NOT_REQUIRED_OLD_EPOCH);
  }

  @Test
  void checkSamplingEligibility_shouldReturnRequired() {

    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ZERO, 1);

    final SamplingEligibilityStatus result =
        sampler.checkSamplingEligibility(block.getBeaconBlock().orElseThrow());

    assertEquals(SamplingEligibilityStatus.REQUIRED, result);
  }

  @Test
  void checkSamplingEligibility_shouldReturnNoBlobs() {

    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ZERO, 0);

    final SamplingEligibilityStatus result =
        sampler.checkSamplingEligibility(block.getBeaconBlock().orElseThrow());

    assertEquals(SamplingEligibilityStatus.NOT_REQUIRED_NO_BLOBS, result);
  }

  @Test
  void checkSamplingEligibility_shouldReturnOldEpoch() {

    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ZERO, 0);

    when(currentSlotProvider.getCurrentSlot()).thenReturn(UInt64.MAX_VALUE);

    final SamplingEligibilityStatus result =
        sampler.checkSamplingEligibility(block.getBeaconBlock().orElseThrow());

    assertEquals(SamplingEligibilityStatus.NOT_REQUIRED_OLD_EPOCH, result);
  }

  @Test
  void onRemoveAllForBlock_shouldPruneTrackers() {
    final SlotAndBlockRoot slotAndBlockRoot = dataStructureUtil.randomSlotAndBlockRoot();
    final SlotAndBlockRoot slotAndBlockRootAdded = dataStructureUtil.randomSlotAndBlockRoot();
    final SlotAndBlockRoot slotAndBlockRootRemaining = dataStructureUtil.randomSlotAndBlockRoot();

    final DataColumnSamplingTracker completedTracker = mock(DataColumnSamplingTracker.class);
    when(completedTracker.completionFuture()).thenReturn(SafeFuture.completedFuture(null));
    when(completedTracker.blockRoot()).thenReturn(slotAndBlockRootRemaining.getBlockRoot());
    when(completedTracker.slot()).thenReturn(slotAndBlockRootRemaining.getSlot());

    final SafeFuture<List<UInt64>> completionFuture = new SafeFuture<>();
    final DataColumnSamplingTracker nonCompletedTracker = mock(DataColumnSamplingTracker.class);
    when(nonCompletedTracker.completionFuture()).thenReturn(completionFuture);
    when(nonCompletedTracker.blockRoot()).thenReturn(slotAndBlockRootAdded.getBlockRoot());
    when(nonCompletedTracker.slot()).thenReturn(slotAndBlockRootAdded.getSlot());

    sampler
        .getRecentlySampledColumnsByRoot()
        .put(slotAndBlockRootRemaining.getBlockRoot(), completedTracker);
    sampler
        .getRecentlySampledColumnsByRoot()
        .put(slotAndBlockRootAdded.getBlockRoot(), nonCompletedTracker);

    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .containsValues(completedTracker, nonCompletedTracker);

    sampler.removeAllForBlock(slotAndBlockRootAdded);

    assertThat(sampler.getRecentlySampledColumnsByRoot()).containsValues(completedTracker);
    assertThat(nonCompletedTracker.completionFuture()).isCancelled();

    // Non-existing - doesn't throw
    sampler.removeAllForBlock(slotAndBlockRoot);
  }

  @Test
  void onSlot_shouldPruneTrackers() {
    final UInt64 finalizedEpoch = UInt64.valueOf(1);
    final Bytes32 importedBlockRoot = dataStructureUtil.randomBytes32();
    final UInt64 lastFinalizedSlot = UInt64.valueOf(8);
    final UInt64 firstNonFinalizedSlot = UInt64.valueOf(9);

    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);
    when(recentChainData.containsBlock(importedBlockRoot)).thenReturn(true);

    final DataColumnSamplingTracker partiallyCompletedTrackerBeforeFinalized =
        mock(DataColumnSamplingTracker.class);
    when(partiallyCompletedTrackerBeforeFinalized.completionFuture())
        .thenReturn(SafeFuture.completedFuture(null));
    when(partiallyCompletedTrackerBeforeFinalized.fullySampled())
        .thenReturn(new AtomicBoolean(false));
    when(partiallyCompletedTrackerBeforeFinalized.blockRoot())
        .thenReturn(dataStructureUtil.randomBytes32());
    when(partiallyCompletedTrackerBeforeFinalized.slot()).thenReturn(lastFinalizedSlot.decrement());

    final DataColumnSamplingTracker fullyCompletedTrackerBeforeFinalized =
        mock(DataColumnSamplingTracker.class);
    when(fullyCompletedTrackerBeforeFinalized.completionFuture())
        .thenReturn(SafeFuture.completedFuture(null));
    when(fullyCompletedTrackerBeforeFinalized.fullySampled()).thenReturn(new AtomicBoolean(true));
    when(fullyCompletedTrackerBeforeFinalized.blockRoot())
        .thenReturn(dataStructureUtil.randomBytes32());
    when(fullyCompletedTrackerBeforeFinalized.slot()).thenReturn(lastFinalizedSlot.decrement());

    // But not imported yet!
    final DataColumnSamplingTracker fullyCompletedTrackerAfterFinalized =
        mock(DataColumnSamplingTracker.class);
    when(fullyCompletedTrackerAfterFinalized.completionFuture())
        .thenReturn(SafeFuture.completedFuture(null));
    when(fullyCompletedTrackerAfterFinalized.fullySampled()).thenReturn(new AtomicBoolean(true));
    when(fullyCompletedTrackerAfterFinalized.blockRoot())
        .thenReturn(dataStructureUtil.randomBytes32());
    when(fullyCompletedTrackerAfterFinalized.slot()).thenReturn(lastFinalizedSlot.increment());

    final DataColumnSamplingTracker incompleteTrackerBeforeFinalized =
        mock(DataColumnSamplingTracker.class);
    final SafeFuture<List<UInt64>> incompleteTrackerFuture = new SafeFuture<>();
    when(incompleteTrackerBeforeFinalized.completionFuture()).thenReturn(incompleteTrackerFuture);
    when(incompleteTrackerBeforeFinalized.fullySampled()).thenReturn(new AtomicBoolean(false));
    when(incompleteTrackerBeforeFinalized.blockRoot())
        .thenReturn(dataStructureUtil.randomBytes32());
    when(incompleteTrackerBeforeFinalized.slot()).thenReturn(lastFinalizedSlot);

    final SafeFuture<List<UInt64>> incompleteTrackerForImportedBlockFuture = new SafeFuture<>();
    final DataColumnSamplingTracker incompleteTrackerForImportedBlock =
        mock(DataColumnSamplingTracker.class);
    when(incompleteTrackerForImportedBlock.completionFuture())
        .thenReturn(incompleteTrackerForImportedBlockFuture);
    when(incompleteTrackerForImportedBlock.fullySampled()).thenReturn(new AtomicBoolean(false));
    when(incompleteTrackerForImportedBlock.slot()).thenReturn(firstNonFinalizedSlot);
    when(incompleteTrackerForImportedBlock.blockRoot()).thenReturn(importedBlockRoot);

    sampler
        .getRecentlySampledColumnsByRoot()
        .put(
            partiallyCompletedTrackerBeforeFinalized.blockRoot(),
            partiallyCompletedTrackerBeforeFinalized);
    sampler
        .getRecentlySampledColumnsByRoot()
        .put(
            fullyCompletedTrackerBeforeFinalized.blockRoot(), fullyCompletedTrackerBeforeFinalized);
    sampler
        .getRecentlySampledColumnsByRoot()
        .put(fullyCompletedTrackerAfterFinalized.blockRoot(), fullyCompletedTrackerAfterFinalized);
    sampler
        .getRecentlySampledColumnsByRoot()
        .put(incompleteTrackerBeforeFinalized.blockRoot(), incompleteTrackerBeforeFinalized);
    sampler
        .getRecentlySampledColumnsByRoot()
        .put(incompleteTrackerForImportedBlock.blockRoot(), incompleteTrackerForImportedBlock);

    sampler.onSlot(UInt64.valueOf(20));

    // DA check is completed but fetch is not yet completed for this one
    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .containsExactly(
            entry(
                partiallyCompletedTrackerBeforeFinalized.blockRoot(),
                partiallyCompletedTrackerBeforeFinalized),
            entry(
                fullyCompletedTrackerAfterFinalized.blockRoot(),
                fullyCompletedTrackerAfterFinalized));
    assertThat(incompleteTrackerBeforeFinalized.completionFuture()).isCompletedExceptionally();
    assertThat(incompleteTrackerForImportedBlock.completionFuture()).isCompletedExceptionally();
    assertThat(partiallyCompletedTrackerBeforeFinalized.completionFuture()).isCompleted();
    assertThat(fullyCompletedTrackerBeforeFinalized.completionFuture()).isCompleted();
  }

  @Test
  void onNewBlock_shouldNotCreateTrackerOrScheduleFetchWhenBlockHasNoBlobs() {
    final SignedBeaconBlock blockWithoutBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 0);

    when(rpcFetchDelayProvider.calculate(any())).thenReturn(Duration.ofSeconds(1));

    sampler.onNewBlock(blockWithoutBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(blockWithoutBlobs.getRoot());
    assertThat(asyncRunner.countDelayedActions()).isZero();
    verify(retriever, never()).retrieve(any());
  }

  @Test
  void onNewBlock_shouldCreateTrackerWhenBlockHasBlobs() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);

    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(sampler.getRecentlySampledColumnsByRoot()).containsKey(blockWithBlobs.getRoot());
    assertSamplerTracker(blockWithBlobs.getRoot(), blockWithBlobs.getSlot(), SAMPLING_INDICES);
  }

  @Test
  void onBlockImported_shouldRemoveTrackerWhenDataAvailabilityCheckedOnBlock() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    when(rpcFetchDelayProvider.calculate(blockWithBlobs.getSlot())).thenReturn(Duration.ZERO);

    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(sampler.getRecentlySampledColumnsByRoot()).containsKey(blockWithBlobs.getRoot());

    sampler.onBlockImported(blockWithBlobs);

    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(blockWithBlobs.getRoot());
  }

  @Test
  void onBlockImported_shouldReleaseBlockButRetainTrackerForExecutionPayload() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final SignedBeaconBlock blockWithBlobs =
        gloasDataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final Bytes32 blockRoot = blockWithBlobs.getRoot();
    when(rpcFetchDelayProvider.calculate(blockWithBlobs.getSlot())).thenReturn(Duration.ZERO);
    when(retriever.retrieve(any())).thenAnswer(__ -> new SafeFuture<DataColumnSidecar>());
    final UpdatableStore store = mock(UpdatableStore.class);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getExecutionPayloadIfAvailable(blockRoot)).thenReturn(Optional.empty());

    gloasSampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));
    final DataColumnSamplingTracker tracker =
        gloasSampler.getRecentlySampledColumnsByRoot().get(blockRoot);
    assertThat(tracker.getBlock()).contains(blockWithBlobs);

    when(recentChainData.containsBlock(blockRoot)).thenReturn(true);
    gloasSampler.onBlockImported(blockWithBlobs);

    assertThat(gloasSampler.getBlock(blockRoot)).isEmpty();
    final SafeFuture<List<UInt64>> payloadAvailability =
        gloasSampler.checkDataAvailability(blockWithBlobs.getSlot(), blockRoot);
    assertThat(payloadAvailability).isSameAs(tracker.completionFuture()).isNotDone();
    SAMPLING_INDICES.forEach(
        index ->
            gloasSampler.onNewValidatedDataColumnSidecar(
                new DataColumnSlotAndIdentifier(blockWithBlobs.getSlot(), blockRoot, index),
                RemoteOrigin.GOSSIP));
    assertThat(payloadAvailability.getImmediately())
        .containsExactlyInAnyOrderElementsOf(SAMPLING_INDICES);

    gloasSampler.onExecutionPayloadImported(blockWithBlobs.getSlotAndBlockRoot());

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).doesNotContainKey(blockRoot);
  }

  @Test
  void onSlot_shouldRetainGloasImportedBlockTrackerUntilExecutionPayloadImported() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    when(rpcFetchDelayProvider.calculate(blockWithBlobs.getSlot())).thenReturn(Duration.ZERO);
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ZERO);
    when(recentChainData.containsBlock(blockWithBlobs.getRoot())).thenReturn(true);

    gloasSampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));
    final SafeFuture<List<UInt64>> completionFuture =
        gloasSampler
            .getRecentlySampledColumnsByRoot()
            .get(blockWithBlobs.getRoot())
            .completionFuture();

    gloasSampler.onSlot(UInt64.valueOf(2));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot())
        .containsKey(blockWithBlobs.getRoot());
    assertThat(completionFuture).isNotDone();

    // Data availability is deferred to the payload, so the tracker is pruned now.
    gloasSampler.onExecutionPayloadImported(blockWithBlobs.getSlotAndBlockRoot());

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(blockWithBlobs.getRoot());
    assertThat(completionFuture).isCancelled();
  }

  @Test
  void onSlot_shouldRetainLatestFinalizedAnchorTrackerUntilExecutionPayloadImported() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final UInt64 finalizedEpoch = UInt64.ONE;
    // state-only checkpoint anchor: its block slot is at or below the finalized epoch start
    final UInt64 anchorBlockSlot = SPEC.computeStartSlotAtEpoch(finalizedEpoch).decrement();
    final Bytes32 anchorRoot = dataStructureUtil.randomBytes32();
    mockLatestFinalizedAnchor(anchorRoot, Optional.empty());
    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);

    final SafeFuture<List<UInt64>> anchorTrackerFuture = new SafeFuture<>();
    final DataColumnSamplingTracker anchorTracker =
        incompleteMockTracker(anchorRoot, anchorBlockSlot, anchorTrackerFuture);
    // another incomplete tracker at the same finalized slot is still pruned
    final SafeFuture<List<UInt64>> otherTrackerFuture = new SafeFuture<>();
    final DataColumnSamplingTracker otherTracker =
        incompleteMockTracker(
            dataStructureUtil.randomBytes32(), anchorBlockSlot, otherTrackerFuture);
    gloasSampler.getRecentlySampledColumnsByRoot().put(anchorRoot, anchorTracker);
    gloasSampler.getRecentlySampledColumnsByRoot().put(otherTracker.blockRoot(), otherTracker);

    gloasSampler.onSlot(SPEC.computeStartSlotAtEpoch(finalizedEpoch.plus(2)));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot())
        .containsExactly(entry(anchorRoot, anchorTracker));
    assertThat(anchorTrackerFuture).isNotDone();
    verify(anchorTracker, never()).releaseBlock();
    assertThat(otherTrackerFuture).isCompletedExceptionally();

    // the anchor envelope import removes the tracker, as for any other imported payload
    gloasSampler.onExecutionPayloadImported(new SlotAndBlockRoot(anchorBlockSlot, anchorRoot));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).isEmpty();
    assertThat(anchorTrackerFuture).isCancelled();
  }

  @Test
  void onSlot_shouldPruneLatestFinalizedAnchorTrackerOnceExecutionPayloadIsInStore() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final UInt64 finalizedEpoch = UInt64.ONE;
    final UInt64 anchorBlockSlot = SPEC.computeStartSlotAtEpoch(finalizedEpoch).decrement();
    final Bytes32 anchorRoot = dataStructureUtil.randomBytes32();
    mockLatestFinalizedAnchor(anchorRoot, Optional.of(mock(SignedExecutionPayloadEnvelope.class)));
    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);

    final SafeFuture<List<UInt64>> anchorTrackerFuture = new SafeFuture<>();
    final DataColumnSamplingTracker anchorTracker =
        incompleteMockTracker(anchorRoot, anchorBlockSlot, anchorTrackerFuture);
    gloasSampler.getRecentlySampledColumnsByRoot().put(anchorRoot, anchorTracker);

    gloasSampler.onSlot(SPEC.computeStartSlotAtEpoch(finalizedEpoch.plus(2)));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).isEmpty();
    assertThat(anchorTrackerFuture).isCompletedExceptionally();
  }

  @Test
  void onSlot_shouldPruneLatestFinalizedAnchorTrackerWhenAnchorHasBlock() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final UInt64 finalizedEpoch = UInt64.ONE;
    final UInt64 anchorBlockSlot = SPEC.computeStartSlotAtEpoch(finalizedEpoch).decrement();
    final Bytes32 anchorRoot = dataStructureUtil.randomBytes32();
    // a regularly finalized anchor (block present) whose payload never arrived is not recovered
    mockLatestFinalizedAnchor(
        anchorRoot, Optional.of(mock(SignedBeaconBlock.class)), Optional.empty());
    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);

    final SafeFuture<List<UInt64>> anchorTrackerFuture = new SafeFuture<>();
    final DataColumnSamplingTracker anchorTracker =
        incompleteMockTracker(anchorRoot, anchorBlockSlot, anchorTrackerFuture);
    gloasSampler.getRecentlySampledColumnsByRoot().put(anchorRoot, anchorTracker);

    gloasSampler.onSlot(SPEC.computeStartSlotAtEpoch(finalizedEpoch.plus(2)));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).isEmpty();
    assertThat(anchorTrackerFuture).isCompletedExceptionally();
    verify(recentChainData, never()).getStore();
  }

  @Test
  void onSlot_shouldPruneLatestFinalizedAnchorTrackerWhenDataAvailabilityNotDeferred() {
    final UInt64 finalizedEpoch = UInt64.ONE;
    final UInt64 anchorBlockSlot = SPEC.computeStartSlotAtEpoch(finalizedEpoch);
    final Bytes32 anchorRoot = dataStructureUtil.randomBytes32();
    mockLatestFinalizedAnchor(anchorRoot, Optional.empty());
    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);

    final SafeFuture<List<UInt64>> anchorTrackerFuture = new SafeFuture<>();
    final DataColumnSamplingTracker anchorTracker =
        incompleteMockTracker(anchorRoot, anchorBlockSlot, anchorTrackerFuture);
    sampler.getRecentlySampledColumnsByRoot().put(anchorRoot, anchorTracker);

    // pre-Gloas the block import already required data availability, nothing to wait for
    sampler.onSlot(SPEC.computeStartSlotAtEpoch(finalizedEpoch.plus(2)));

    assertThat(sampler.getRecentlySampledColumnsByRoot()).isEmpty();
    assertThat(anchorTrackerFuture).isCompletedExceptionally();
    verify(recentChainData, never()).getStore();
  }

  @Test
  void checkDataAvailability_shouldSurviveSlotTickForLatestFinalizedAnchorEnvelope() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final UInt64 finalizedEpoch = UInt64.ONE;
    final UInt64 anchorBlockSlot = SPEC.computeStartSlotAtEpoch(finalizedEpoch).decrement();
    final Bytes32 anchorRoot = dataStructureUtil.randomBytes32();
    mockLatestFinalizedAnchor(anchorRoot, Optional.empty());
    when(recentChainData.getFinalizedEpoch()).thenReturn(finalizedEpoch);
    when(recentChainData.containsBlock(any())).thenReturn(false);
    when(rpcFetchDelayProvider.calculate(anchorBlockSlot)).thenReturn(Duration.ZERO);
    final Map<DataColumnSlotAndIdentifier, SafeFuture<DataColumnSidecar>> pendingRetrievals =
        new HashMap<>();
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation ->
                pendingRetrievals.computeIfAbsent(
                    invocation.getArgument(0), __ -> new SafeFuture<>()));

    // the anchor envelope DA check starts the column fetch at the anchor block slot
    final SafeFuture<List<UInt64>> completionFuture =
        gloasSampler.checkDataAvailability(anchorBlockSlot, anchorRoot);
    assertThat(pendingRetrievals).hasSize(SAMPLING_INDICES.size());
    assertThat(completionFuture).isNotDone();

    // a slot tick while the columns are still being fetched must not expire the check
    gloasSampler.onSlot(SPEC.computeStartSlotAtEpoch(finalizedEpoch.plus(2)));

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).containsKey(anchorRoot);
    assertThat(completionFuture).isNotDone();

    pendingRetrievals.forEach((id, future) -> future.complete(mock(DataColumnSidecar.class)));

    assertThat(completionFuture)
        .isCompletedWithValueMatching(sampled -> Set.copyOf(sampled).equals(SAMPLING_INDICES));
  }

  private void mockLatestFinalizedAnchor(
      final Bytes32 anchorRoot, final Optional<SignedExecutionPayloadEnvelope> executionPayload) {
    mockLatestFinalizedAnchor(anchorRoot, Optional.empty(), executionPayload);
  }

  private void mockLatestFinalizedAnchor(
      final Bytes32 anchorRoot,
      final Optional<SignedBeaconBlock> anchorBlock,
      final Optional<SignedExecutionPayloadEnvelope> executionPayload) {
    final AnchorPoint anchor = mock(AnchorPoint.class);
    when(anchor.getRoot()).thenReturn(anchorRoot);
    when(anchor.getSignedBeaconBlock()).thenReturn(anchorBlock);
    when(anchor.getState()).thenReturn(gloasDataStructureUtil.randomBeaconState());
    when(recentChainData.getLatestFinalized()).thenReturn(Optional.of(anchor));
    final UpdatableStore store = mock(UpdatableStore.class);
    when(store.getExecutionPayloadIfAvailable(anchorRoot)).thenReturn(executionPayload);
    when(recentChainData.getStore()).thenReturn(store);
  }

  private DataColumnSamplingTracker incompleteMockTracker(
      final Bytes32 blockRoot, final UInt64 slot, final SafeFuture<List<UInt64>> completionFuture) {
    final DataColumnSamplingTracker tracker = mock(DataColumnSamplingTracker.class);
    when(tracker.blockRoot()).thenReturn(blockRoot);
    when(tracker.slot()).thenReturn(slot);
    when(tracker.completionFuture()).thenReturn(completionFuture);
    when(tracker.fullySampled()).thenReturn(new AtomicBoolean(false));
    return tracker;
  }

  @Test
  void enableBlockImportOnCompletion_shouldImportOnlyOnceWhenCalledMultipleTimes() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    when(rpcFetchDelayProvider.calculate(blockWithBlobs.getSlot())).thenReturn(Duration.ZERO);
    when(blockImportChannel.importBlock(blockWithBlobs))
        .thenReturn(
            SafeFuture.completedFuture(
                new BlockImportAndBroadcastValidationResults(
                    SafeFuture.completedFuture(BlockImportResult.successful(blockWithBlobs)))));

    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));

    sampler.enableBlockImportOnCompletion(blockWithBlobs);
    sampler.enableBlockImportOnCompletion(blockWithBlobs);

    verifyNoInteractions(blockImportChannel);

    SAMPLING_INDICES.forEach(
        columnIndex ->
            sampler.onNewValidatedDataColumnSidecar(
                new DataColumnSlotAndIdentifier(
                    blockWithBlobs.getSlot(), blockWithBlobs.getRoot(), columnIndex),
                RemoteOrigin.GOSSIP));

    verify(blockImportChannel, times(1)).importBlock(blockWithBlobs);
  }

  @Test
  void enableBlockImportOnCompletion_shouldNotImportReleasedBlock() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    sampler.enableBlockImportOnCompletion(block);
    final DataColumnSamplingTracker tracker =
        sampler.getRecentlySampledColumnsByRoot().get(block.getRoot());

    tracker.releaseBlock();
    tracker.completionFuture().complete(List.of());

    verify(blockImportChannel, never()).importBlock(any());
  }

  @Test
  void enableBlockImportOnCompletion_shouldRetainBlockOnRecreatedTracker() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    when(retriever.retrieve(any())).thenAnswer(__ -> new SafeFuture<DataColumnSidecar>());
    when(blockImportChannel.importBlock(block))
        .thenReturn(
            SafeFuture.completedFuture(
                new BlockImportAndBroadcastValidationResults(
                    SafeFuture.completedFuture(BlockImportResult.successful(block)))));
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    sampler.removeAllForBlock(block.getSlotAndBlockRoot());
    assertThat(sampler.checkDataAvailability(block.getSlot(), block.getRoot())).isNotDone();

    sampler.enableBlockImportOnCompletion(block);
    SAMPLING_INDICES.forEach(
        columnIndex ->
            sampler.onNewValidatedDataColumnSidecar(
                new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), columnIndex),
                RemoteOrigin.GOSSIP));

    verify(blockImportChannel).importBlock(block);
  }

  @Test
  void onBlockImported_shouldReleaseBlockButFinishRemainingSamplingAfterEarlyCompletion() {
    assertImportFinishesRemainingSampling(false);
  }

  @Test
  void onExecutionPayloadImported_shouldFinishRemainingSamplingAfterEarlyCompletion() {
    assertImportFinishesRemainingSampling(true);
  }

  private void assertImportFinishesRemainingSampling(final boolean payloadImport) {
    final DasSamplerBasicImpl samplerToUse = payloadImport ? createGloasSampler() : sampler;
    final Set<UInt64> allColumns =
        IntStream.range(0, 128).mapToObj(UInt64::valueOf).collect(Collectors.toUnmodifiableSet());
    when(custodyGroupCountManager.getSamplingColumnIndices()).thenReturn(allColumns);
    final Map<DataColumnSlotAndIdentifier, SafeFuture<DataColumnSidecar>> retrievals =
        new HashMap<>();
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation ->
                retrievals.computeIfAbsent(invocation.getArgument(0), __ -> new SafeFuture<>()));
    final SignedBeaconBlock block =
        (payloadImport ? gloasDataStructureUtil : dataStructureUtil)
            .randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    samplerToUse.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        samplerToUse.getRecentlySampledColumnsByRoot().get(block.getRoot());
    final SafeFuture<List<UInt64>> availability =
        samplerToUse.checkDataAvailability(block.getSlot(), block.getRoot());
    retrievals.forEach(
        (id, future) -> {
          if (id.columnIndex().isLessThan(UInt64.valueOf(64))) {
            future.complete(mock(DataColumnSidecar.class));
          }
        });
    assertThat(availability.isCompletedNormally()).isTrue();
    assertThat(tracker.fullySampled()).isFalse();

    if (payloadImport) {
      samplerToUse.onExecutionPayloadImported(block.getSlotAndBlockRoot());
    } else {
      samplerToUse.onBlockImported(block);
    }

    assertThat(samplerToUse.getRecentlySampledColumnsByRoot()).doesNotContainKey(block.getRoot());
    assertThat(tracker.getBlock()).isEmpty();
    retrievals.forEach(
        (id, future) -> {
          if (id.columnIndex().isGreaterThanOrEqualTo(UInt64.valueOf(64))) {
            assertThat(future).isNotDone();
            future.complete(mock(DataColumnSidecar.class));
          }
        });
    assertThat(tracker.fullySampled()).isTrue();
    verify(custody, times(128)).onNewValidatedDataColumnSidecar(any(), eq(RemoteOrigin.RPC));
  }

  @Test
  void getBlock_shouldReturnEmptyWhenNoTrackerExists() {
    assertThat(sampler.getBlock(dataStructureUtil.randomBytes32())).isEmpty();
    assertThat(sampler.containsBlock(dataStructureUtil.randomBytes32())).isFalse();
  }

  @Test
  void getBlock_shouldReturnEmptyWhenTrackerHasNoBlockYet() {
    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);

    sampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.GOSSIP);

    assertThat(sampler.getRecentlySampledColumnsByRoot()).containsKey(sidecar.getBeaconBlockRoot());
    assertThat(sampler.getBlock(sidecar.getBeaconBlockRoot())).isEmpty();
    assertThat(sampler.containsBlock(sidecar.getBeaconBlockRoot())).isFalse();
  }

  @Test
  void onNewBlock_shouldStoreBlockOnTrackerWhenBlockHasBlobs() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);

    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(sampler.containsBlock(blockWithBlobs.getRoot())).isTrue();
    assertThat(sampler.getBlock(blockWithBlobs.getRoot())).contains(blockWithBlobs);
  }

  @Test
  void onNewBlock_shouldNotStoreBlockWhenBlockHasNoBlobs() {
    final SignedBeaconBlock blockWithoutBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 0);

    sampler.onNewBlock(blockWithoutBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(sampler.containsBlock(blockWithoutBlobs.getRoot())).isFalse();
    assertThat(sampler.getBlock(blockWithoutBlobs.getRoot())).isEmpty();
  }

  @Test
  void onNewBlock_shouldBoundRetainedBlockBytesForManyDistinctBlocks() {
    final int maxPayloadSize = 10_000;
    final Spec smallBudgetSpec =
        TestSpecFactory.createMinimalFulu(builder -> builder.maxPayloadSize(maxPayloadSize));
    final DasSamplerBasicImpl smallSampler =
        createSampler(smallBudgetSpec, MAX_RECENTLY_SAMPLED_BLOCKS, new StubMetricsSystem());

    for (int i = 0; i < 1_000; i++) {
      final SignedBeaconBlock block =
          dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
      smallSampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
      assertThat(smallSampler.getBlock(block.getRoot()).isPresent()).isTrue();
      final long retainedBytes =
          smallSampler.getRecentlySampledColumnsByRoot().values().stream()
              .flatMap(tracker -> tracker.getBlock().stream())
              .mapToLong(value -> value.getSchema().getSszSize(value.getBackingNode()))
              .sum();
      assertThat(retainedBytes).isLessThanOrEqualTo(4L * maxPayloadSize);
    }
  }

  @Test
  void onNewBlock_shouldRetainBlockWhenItsTrackerPredatesOtherRetainedBlocks() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final SignedBeaconBlock firstRetainedBlock =
        dataStructureUtil.signedBlock(
            dataStructureUtil.randomBeaconBlock(UInt64.ONE, block.getMessage().getBody()));
    final SignedBeaconBlock secondRetainedBlock =
        dataStructureUtil.signedBlock(
            dataStructureUtil.randomBeaconBlock(UInt64.ONE, block.getMessage().getBody()));
    final int blockBytes = block.getSchema().getSszSize(block.getBackingNode());
    // Allow two equal-sized blocks within the 4 * maxPayloadSize budget, but not three.
    final int maxPayloadSize = (blockBytes + 1) / 2;
    final Spec smallBudgetSpec =
        TestSpecFactory.createMinimalFulu(builder -> builder.maxPayloadSize(maxPayloadSize));
    final DasSamplerBasicImpl smallSampler =
        createSampler(smallBudgetSpec, MAX_RECENTLY_SAMPLED_BLOCKS, new StubMetricsSystem());
    when(rpcFetchDelayProvider.calculate(block.getSlot())).thenReturn(Duration.ZERO);
    smallSampler.onNewValidatedDataColumnSidecar(
        new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), SAMPLING_INDEX_0),
        RemoteOrigin.GOSSIP);
    final DataColumnSamplingTracker tracker =
        smallSampler.getRecentlySampledColumnsByRoot().get(block.getRoot());
    smallSampler.onNewBlock(firstRetainedBlock, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker firstRetainedTracker =
        smallSampler.getRecentlySampledColumnsByRoot().get(firstRetainedBlock.getRoot());
    smallSampler.onNewBlock(secondRetainedBlock, Optional.of(RemoteOrigin.RPC));

    smallSampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));

    assertThat(smallSampler.getBlock(block.getRoot())).contains(block);
    assertThat(smallSampler.getRecentlySampledColumnsByRoot().get(block.getRoot()))
        .isSameAs(tracker);
    assertThat(tracker.completionFuture()).isNotDone();
    assertThat(tracker.missingColumns())
        .containsExactlyInAnyOrder(SAMPLING_INDEX_2, SAMPLING_INDEX_5);
    assertThat(smallSampler.getBlock(firstRetainedBlock.getRoot())).isEmpty();
    assertThat(firstRetainedTracker.getBlock()).isEmpty();
    assertThat(smallSampler.getRecentlySampledColumnsByRoot().get(firstRetainedBlock.getRoot()))
        .isSameAs(firstRetainedTracker);
    assertThat(firstRetainedTracker.completionFuture()).isNotDone();
    assertThat(smallSampler.getBlock(secondRetainedBlock.getRoot())).contains(secondRetainedBlock);
    final long retainedBytes =
        smallSampler.getRecentlySampledColumnsByRoot().values().stream()
            .flatMap(value -> value.getBlock().stream())
            .mapToLong(value -> value.getSchema().getSszSize(value.getBackingNode()))
            .sum();
    assertThat(retainedBytes).isLessThanOrEqualTo(4L * maxPayloadSize);
    for (final UInt64 index : Set.of(SAMPLING_INDEX_2, SAMPLING_INDEX_5)) {
      smallSampler.onNewValidatedDataColumnSidecar(
          new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), index),
          RemoteOrigin.GOSSIP);
    }
    assertThat(tracker.completionFuture().isCompletedNormally()).isTrue();
  }

  @Test
  void onNewBlock_shouldNotCreateTrackerForBlockLargerThanByteBudget() {
    final Spec smallBudgetSpec =
        TestSpecFactory.createMinimalFulu(builder -> builder.maxPayloadSize(1));
    final DasSamplerBasicImpl smallSampler =
        createSampler(smallBudgetSpec, MAX_RECENTLY_SAMPLED_BLOCKS, new StubMetricsSystem());
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);

    smallSampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));

    assertThat(smallSampler.getRecentlySampledColumnsByRoot()).isEmpty();
    verifyNoInteractions(retriever);
  }

  @Test
  void onNewBlock_shouldCountDuplicateBlockOnlyOnceAndReleaseBytesOnRemoval() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final long blockBytes = block.getSchema().getSszSize(block.getBackingNode());

    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));

    assertThat(sampler.getRecentlySampledColumnsByRoot()).hasSize(1);
    assertThat(
            metricsSystem
                .getGauge(TekuMetricCategory.BEACON, "das_recently_sampled_blocks_bytes")
                .getValue())
        .isEqualTo((double) blockBytes);

    sampler.removeAllForBlock(block.getSlotAndBlockRoot());

    assertThat(
            metricsSystem
                .getGauge(TekuMetricCategory.BEACON, "das_recently_sampled_blocks_bytes")
                .getValue())
        .isZero();
  }

  @Test
  void removeAllForBlock_shouldReleaseBlockWithoutCancellingColumnRetrievals() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final Map<DataColumnSlotAndIdentifier, SafeFuture<DataColumnSidecar>> retrievals =
        new HashMap<>();
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation ->
                retrievals.computeIfAbsent(invocation.getArgument(0), __ -> new SafeFuture<>()));
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        sampler.getRecentlySampledColumnsByRoot().get(block.getRoot());
    assertThat(sampler.checkDataAvailability(block.getSlot(), block.getRoot())).isNotDone();
    assertThat(retrievals).hasSize(SAMPLING_INDICES.size());

    sampler.removeAllForBlock(block.getSlotAndBlockRoot());

    assertThat(tracker.getBlock()).isEmpty();
    assertThat(tracker.completionFuture()).isCancelled();
    retrievals.values().forEach(future -> assertThat(future).isNotDone());
    assertThat(tracker.setBlock(block)).isFalse();
    assertThat(tracker.getBlock()).isEmpty();
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    assertThat(tracker.getBlock()).isEmpty();
    assertThat(sampler.getBlock(block.getRoot())).contains(block);
  }

  @Test
  void hardCapEviction_shouldReleaseBlockWithoutCancellingColumnRetrievals() {
    final DasSamplerBasicImpl smallSampler = createSampler(1, new StubMetricsSystem());
    final SignedBeaconBlock first =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final Map<DataColumnSlotAndIdentifier, SafeFuture<DataColumnSidecar>> retrievals =
        new HashMap<>();
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation ->
                retrievals.computeIfAbsent(invocation.getArgument(0), __ -> new SafeFuture<>()));
    smallSampler.onNewBlock(first, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker firstTracker =
        smallSampler.getRecentlySampledColumnsByRoot().get(first.getRoot());
    assertThat(smallSampler.checkDataAvailability(first.getSlot(), first.getRoot())).isNotDone();

    for (int i = 0; i < 4; i++) {
      smallSampler.onNewBlock(
          dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1),
          Optional.of(RemoteOrigin.RPC));
    }

    assertThat(smallSampler.getRecentlySampledColumnsByRoot()).doesNotContainKey(first.getRoot());
    assertThat(firstTracker.getBlock()).isEmpty();
    assertThat(firstTracker.completionFuture()).isCompletedExceptionally();
    retrievals.values().forEach(future -> assertThat(future).isNotDone());
  }

  @Test
  void byteBudgetEviction_shouldClearBlockWithoutInterruptingPendingRetrievals() {
    final Spec smallBudgetSpec =
        TestSpecFactory.createMinimalFulu(builder -> builder.maxPayloadSize(10_000));
    final DasSamplerBasicImpl smallSampler =
        createSampler(smallBudgetSpec, MAX_RECENTLY_SAMPLED_BLOCKS, new StubMetricsSystem());
    final SignedBeaconBlock first =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final Map<DataColumnSlotAndIdentifier, SafeFuture<DataColumnSidecar>> retrievals =
        new HashMap<>();
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation ->
                retrievals.computeIfAbsent(invocation.getArgument(0), __ -> new SafeFuture<>()));
    smallSampler.onNewBlock(first, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        smallSampler.getRecentlySampledColumnsByRoot().get(first.getRoot());
    final SafeFuture<List<UInt64>> availability =
        smallSampler.checkDataAvailability(first.getSlot(), first.getRoot());
    assertThat(retrievals).hasSize(SAMPLING_INDICES.size());

    for (int i = 0; i < 20; i++) {
      smallSampler.onNewBlock(
          dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1),
          Optional.of(RemoteOrigin.RPC));
    }

    assertThat(smallSampler.getRecentlySampledColumnsByRoot().get(first.getRoot()))
        .isSameAs(tracker);
    assertThat(tracker.getBlock()).isEmpty();
    assertThat(availability).isNotDone();
    retrievals.values().forEach(future -> future.complete(mock(DataColumnSidecar.class)));
    assertThat(availability.getImmediately()).containsExactlyInAnyOrderElementsOf(SAMPLING_INDICES);
  }

  @Test
  void enableBlockImportOnCompletion_shouldReattachBlockClearedByByteBudget() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    final SignedBeaconBlock otherBlock =
        dataStructureUtil.signedBlock(
            dataStructureUtil.randomBeaconBlock(block.getSlot(), block.getMessage().getBody()));
    final int blockBytes = block.getSchema().getSszSize(block.getBackingNode());
    final Spec smallBudgetSpec =
        TestSpecFactory.createMinimalFulu(builder -> builder.maxPayloadSize((blockBytes + 3) / 4));
    final DasSamplerBasicImpl smallSampler =
        createSampler(smallBudgetSpec, MAX_RECENTLY_SAMPLED_BLOCKS, new StubMetricsSystem());
    when(blockImportChannel.importBlock(block))
        .thenReturn(
            SafeFuture.completedFuture(
                new BlockImportAndBroadcastValidationResults(
                    SafeFuture.completedFuture(BlockImportResult.successful(block)))));
    smallSampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        smallSampler.getRecentlySampledColumnsByRoot().get(block.getRoot());
    smallSampler.onNewBlock(otherBlock, Optional.of(RemoteOrigin.RPC));
    assertThat(tracker.getBlock()).isEmpty();

    smallSampler.enableBlockImportOnCompletion(block);

    assertThat(smallSampler.getRecentlySampledColumnsByRoot().get(block.getRoot()))
        .isSameAs(tracker);
    assertThat(tracker.getBlock()).contains(block);
    assertThat(smallSampler.getBlock(otherBlock.getRoot())).isEmpty();
    verifyNoInteractions(blockImportChannel);
    SAMPLING_INDICES.forEach(
        index ->
            smallSampler.onNewValidatedDataColumnSidecar(
                new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), index),
                RemoteOrigin.GOSSIP));
    verify(blockImportChannel).importBlock(block);
  }

  @Test
  void onSlot_shouldReleaseBlockHeldByExpiredTracker() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        sampler.getRecentlySampledColumnsByRoot().get(block.getRoot());
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);

    sampler.onSlot(UInt64.valueOf(9));

    assertThat(sampler.getRecentlySampledColumnsByRoot()).doesNotContainKey(block.getRoot());
    assertThat(tracker.getBlock()).isEmpty();
  }

  @Test
  void onSlot_shouldReleaseFinalizedBlockButKeepSamplingAfterEarlyCompletion() {
    final int earlyCompletionCount =
        SpecConfigFulu.required(SPEC.getGenesisSpecConfig()).getNumberOfColumns() / 2;
    final Set<UInt64> samplingIndices =
        IntStream.rangeClosed(0, earlyCompletionCount)
            .mapToObj(UInt64::valueOf)
            .collect(Collectors.toUnmodifiableSet());
    when(custodyGroupCountManager.getSamplingColumnIndices()).thenReturn(samplingIndices);
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    sampler.onNewBlock(block, Optional.of(RemoteOrigin.RPC));
    final DataColumnSamplingTracker tracker =
        sampler.getRecentlySampledColumnsByRoot().get(block.getRoot());
    final UInt64 lastColumn = UInt64.valueOf(earlyCompletionCount);
    for (int i = 0; i < earlyCompletionCount; i++) {
      sampler.onNewValidatedDataColumnSidecar(
          new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), UInt64.valueOf(i)),
          RemoteOrigin.GOSSIP);
    }
    assertThat(tracker.completionFuture()).isCompleted();
    assertThat(tracker.missingColumns()).containsExactly(lastColumn);
    assertThat(tracker.getBlock()).contains(block);
    when(recentChainData.getFinalizedEpoch()).thenReturn(UInt64.ONE);
    final UInt64 currentSlot = SPEC.computeStartSlotAtEpoch(UInt64.valueOf(2));

    sampler.onSlot(currentSlot);

    assertThat(tracker.getBlock()).isEmpty();
    assertThat(sampler.getRecentlySampledColumnsByRoot().get(block.getRoot())).isSameAs(tracker);
    assertThat(tracker.setBlock(block)).isFalse();
    sampler.onNewValidatedDataColumnSidecar(
        new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), lastColumn),
        RemoteOrigin.GOSSIP);
    assertThat(tracker.fullySampled()).isTrue();
    sampler.onSlot(currentSlot.increment());
    assertThat(sampler.getRecentlySampledColumnsByRoot()).doesNotContainKey(block.getRoot());
  }

  @Test
  void getOrCreateTracker_shouldEvictOldestCompletedTrackerAtSoftLimit() {
    final DasSamplerBasicImpl smallSampler = createSampler(3, new StubMetricsSystem());

    final DataColumnSamplingTracker oldestCompleted =
        completedMockTracker(dataStructureUtil.randomBytes32(), 100L);
    final DataColumnSamplingTracker newerCompleted =
        completedMockTracker(dataStructureUtil.randomBytes32(), 200L);
    final DataColumnSamplingTracker incomplete =
        incompleteMockTracker(dataStructureUtil.randomBytes32(), 150L);

    smallSampler
        .getRecentlySampledColumnsByRoot()
        .put(oldestCompleted.blockRoot(), oldestCompleted);
    smallSampler.getRecentlySampledColumnsByRoot().put(newerCompleted.blockRoot(), newerCompleted);
    smallSampler.getRecentlySampledColumnsByRoot().put(incomplete.blockRoot(), incomplete);
    when(recentChainData.containsBlock(oldestCompleted.blockRoot())).thenReturn(true);
    when(recentChainData.containsBlock(newerCompleted.blockRoot())).thenReturn(true);

    // Trigger insertion of a new tracker, which calls makeRoomForNewTracker
    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);
    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ofSeconds(1));

    smallSampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.GOSSIP);

    // softExcess = 4 - 3 + 1 = 2 → both completed evicted, incomplete and new remain
    assertThat(smallSampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(oldestCompleted.blockRoot())
        .doesNotContainKey(newerCompleted.blockRoot())
        .containsKey(incomplete.blockRoot())
        .containsKey(sidecar.getBeaconBlockRoot());
  }

  @Test
  void getOrCreateTracker_shouldPreferOldestCompletedWhenSoftEvicting() {
    final DasSamplerBasicImpl smallSampler = createSampler(3, new StubMetricsSystem());

    final DataColumnSamplingTracker oldestCompleted =
        completedMockTracker(dataStructureUtil.randomBytes32(), 100L);
    final DataColumnSamplingTracker newerCompleted =
        completedMockTracker(dataStructureUtil.randomBytes32(), 200L);

    smallSampler
        .getRecentlySampledColumnsByRoot()
        .put(oldestCompleted.blockRoot(), oldestCompleted);
    smallSampler.getRecentlySampledColumnsByRoot().put(newerCompleted.blockRoot(), newerCompleted);
    when(recentChainData.containsBlock(oldestCompleted.blockRoot())).thenReturn(true);
    when(recentChainData.containsBlock(newerCompleted.blockRoot())).thenReturn(true);

    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);
    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ofSeconds(1));

    smallSampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.GOSSIP);

    // size after insertion = 3 → softExcess = 1 → only the oldest completed is evicted
    assertThat(smallSampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(oldestCompleted.blockRoot())
        .containsKey(newerCompleted.blockRoot())
        .containsKey(sidecar.getBeaconBlockRoot());
  }

  @Test
  void getOrCreateTracker_shouldRetainCompletedTrackerAwaitingImportAtSoftLimit() {
    final DasSamplerBasicImpl smallSampler = createSampler(2, new StubMetricsSystem());
    final DataColumnSamplingTracker completedPendingImport =
        completedMockTracker(dataStructureUtil.randomBytes32(), 100L);
    smallSampler
        .getRecentlySampledColumnsByRoot()
        .put(completedPendingImport.blockRoot(), completedPendingImport);

    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);
    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ofSeconds(1));

    smallSampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.GOSSIP);

    assertThat(smallSampler.getRecentlySampledColumnsByRoot())
        .containsKey(completedPendingImport.blockRoot())
        .containsKey(sidecar.getBeaconBlockRoot());
  }

  @Test
  void getOrCreateTracker_shouldForceEvictOldestIncompleteAtHardLimit() {
    // hardLimit = maxRecentlySampledBlocks * 4 = 8
    final DasSamplerBasicImpl smallSampler = createSampler(2, new StubMetricsSystem());

    final List<DataColumnSamplingTracker> incompleteTrackers =
        IntStream.range(0, 8)
            .mapToObj(i -> incompleteMockTracker(dataStructureUtil.randomBytes32(), 1_000L + i))
            .toList();
    incompleteTrackers.forEach(
        t -> smallSampler.getRecentlySampledColumnsByRoot().put(t.blockRoot(), t));

    final DataColumnSidecar sidecar =
        dataStructureUtil.randomDataColumnSidecar(
            dataStructureUtil.randomSignedBeaconBlockHeader(), SAMPLING_INDEX_0);
    when(rpcFetchDelayProvider.calculate(sidecar.getSlot())).thenReturn(Duration.ofSeconds(1));

    smallSampler.onNewValidatedDataColumnSidecar(sidecar, RemoteOrigin.GOSSIP);

    // After insertion: size = 9, hardLimit = 8 → 1 oldest incomplete force-evicted
    final DataColumnSamplingTracker oldestIncomplete = incompleteTrackers.getFirst();
    assertThat(smallSampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(oldestIncomplete.blockRoot())
        .containsKey(sidecar.getBeaconBlockRoot());
    assertThat(oldestIncomplete.completionFuture()).isCompletedExceptionally();
    // Newer incomplete trackers are preserved
    for (int i = 1; i < incompleteTrackers.size(); i++) {
      assertThat(smallSampler.getRecentlySampledColumnsByRoot())
          .containsKey(incompleteTrackers.get(i).blockRoot());
      assertThat(incompleteTrackers.get(i).completionFuture()).isNotDone();
    }
  }

  @Test
  void metrics_shouldExposeRecentlySampledBlocksGauge() {
    assertThat(
            metricsSystem
                .getGauge(TekuMetricCategory.BEACON, "das_recently_sampled_blocks_size")
                .getValue())
        .isZero();

    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));

    assertThat(
            metricsSystem
                .getGauge(TekuMetricCategory.BEACON, "das_recently_sampled_blocks_size")
                .getValue())
        .isEqualTo(1.0);
  }

  private DataColumnSamplingTracker completedMockTracker(
      final Bytes32 blockRoot, final long createdAtNanos) {
    final DataColumnSamplingTracker tracker = mock(DataColumnSamplingTracker.class);
    when(tracker.blockRoot()).thenReturn(blockRoot);
    when(tracker.slot()).thenReturn(UInt64.ONE);
    when(tracker.completionFuture()).thenReturn(SafeFuture.completedFuture(List.of()));
    when(tracker.createdAtNanos()).thenReturn(createdAtNanos);
    when(tracker.fullySampled()).thenReturn(new AtomicBoolean(true));
    return tracker;
  }

  private DataColumnSamplingTracker incompleteMockTracker(
      final Bytes32 blockRoot, final long createdAtNanos) {
    final DataColumnSamplingTracker tracker = mock(DataColumnSamplingTracker.class);
    when(tracker.blockRoot()).thenReturn(blockRoot);
    when(tracker.slot()).thenReturn(UInt64.ONE);
    when(tracker.completionFuture()).thenReturn(new SafeFuture<>());
    when(tracker.createdAtNanos()).thenReturn(createdAtNanos);
    when(tracker.fullySampled()).thenReturn(new AtomicBoolean(false));
    return tracker;
  }

  @Test
  void delayedRpcFetch_shouldSkipRemovedTracker() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(UInt64.ONE, 1);
    when(rpcFetchDelayProvider.calculate(blockWithBlobs.getSlot()))
        .thenReturn(Duration.ofMillis(10));

    sampler.onNewBlock(blockWithBlobs, Optional.of(RemoteOrigin.GOSSIP));
    sampler.removeAllForBlock(blockWithBlobs.getSlotAndBlockRoot());

    stubTimeProvider.advanceTimeByMillis(10);
    asyncRunner.executeDueActions();

    assertThat(asyncRunner.countDelayedActions()).isZero();
    verify(retriever, never()).retrieve(any());
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldIgnoreWhenPreGloasBlockAlreadyImported() {
    final DataColumnSlotAndIdentifier columnId =
        new DataColumnSlotAndIdentifier(
            UInt64.ONE, dataStructureUtil.randomBytes32(), SAMPLING_INDEX_0);
    when(recentChainData.containsBlock(columnId.blockRoot())).thenReturn(true);

    sampler.onNewValidatedDataColumnSidecar(columnId, RemoteOrigin.GOSSIP);

    assertThat(sampler.getRecentlySampledColumnsByRoot()).doesNotContainKey(columnId.blockRoot());
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldTrackGloasBlockUntilPayloadImported() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final DataColumnSlotAndIdentifier columnId =
        new DataColumnSlotAndIdentifier(
            UInt64.ONE, dataStructureUtil.randomBytes32(), SAMPLING_INDEX_0);
    final UpdatableStore store = mock(UpdatableStore.class);
    when(recentChainData.containsBlock(columnId.blockRoot())).thenReturn(true);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getExecutionPayloadIfAvailable(columnId.blockRoot())).thenReturn(Optional.empty());
    when(rpcFetchDelayProvider.calculate(columnId.slot())).thenReturn(Duration.ZERO);

    gloasSampler.onNewValidatedDataColumnSidecar(columnId, RemoteOrigin.GOSSIP);

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot()).containsKey(columnId.blockRoot());
  }

  @Test
  void onNewValidatedDataColumnSidecar_shouldIgnoreGloasBlockAfterPayloadImported() {
    final DasSamplerBasicImpl gloasSampler = createGloasSampler();
    final DataColumnSlotAndIdentifier columnId =
        new DataColumnSlotAndIdentifier(
            UInt64.ONE, dataStructureUtil.randomBytes32(), SAMPLING_INDEX_0);
    final UpdatableStore store = mock(UpdatableStore.class);
    when(recentChainData.containsBlock(columnId.blockRoot())).thenReturn(true);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getExecutionPayloadIfAvailable(columnId.blockRoot()))
        .thenReturn(Optional.of(mock(SignedExecutionPayloadEnvelope.class)));

    gloasSampler.onNewValidatedDataColumnSidecar(columnId, RemoteOrigin.GOSSIP);

    assertThat(gloasSampler.getRecentlySampledColumnsByRoot())
        .doesNotContainKey(columnId.blockRoot());
  }

  private void assertSamplerTracker(
      final Bytes32 blockRoot, final UInt64 slot, final Set<UInt64> missingColumns) {
    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .hasEntrySatisfying(
            blockRoot,
            tracker -> {
              assertThat(tracker.missingColumns())
                  .containsExactlyInAnyOrderElementsOf(missingColumns);

              assertThat(tracker.getMissingColumnIdentifiers())
                  .containsExactlyInAnyOrderElementsOf(
                      missingColumns.stream()
                          .map(
                              columnIndex ->
                                  new DataColumnSlotAndIdentifier(slot, blockRoot, columnIndex))
                          .toList());
            });
  }

  private void assertSamplerTrackerHasRPCFetchScheduled(
      final Bytes32 blockRoot, final boolean expected) {
    assertThat(sampler.getRecentlySampledColumnsByRoot())
        .hasEntrySatisfying(
            blockRoot,
            tracker -> assertThat(tracker.rpcFetchInProgress().get()).isEqualTo(expected));
  }

  private void assertRPCFetchInMillis(
      final UInt64 slot,
      final Bytes32 blockRoot,
      final Set<UInt64> missingColumns,
      final int millisFromNow) {

    if (millisFromNow > 0) {
      // advance up to one millis from the due
      stubTimeProvider.advanceTimeByMillis(millisFromNow - 1);
      // verify scheduled but not due for execution
      assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
      asyncRunner.executeDueActions();
      assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);

      // then advance to the due
      stubTimeProvider.advanceTimeByMillis(1);

      // due time arrived
      assertThat(asyncRunner.countDelayedActions()).isEqualTo(1);
      asyncRunner.executeDueActions();
    }

    // no delayed actions, we expect fetch already triggered
    assertThat(asyncRunner.countDelayedActions()).isEqualTo(0);

    // verify we call retrieve for all missing columns
    for (final UInt64 missingColumn : missingColumns) {
      verify(retriever).retrieve(new DataColumnSlotAndIdentifier(slot, blockRoot, missingColumn));
    }
  }

  @Test
  void getSlotForBlockRoot_returnsTrackerSlotForObservedColumn() {
    // Non-zero delay so onFirstSeen schedules (StubAsyncRunner won't auto-run) instead of fetching
    // now.
    when(rpcFetchDelayProvider.calculate(any())).thenReturn(Duration.ofSeconds(1));
    final UInt64 slot = UInt64.valueOf(123);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    when(recentChainData.containsBlock(blockRoot)).thenReturn(false);

    sampler.onNewValidatedDataColumnSidecar(
        new DataColumnSlotAndIdentifier(slot, blockRoot, SAMPLING_INDEX_0), RemoteOrigin.GOSSIP);

    assertThat(sampler.getSlotForBlockRoot(blockRoot)).contains(slot);
  }

  @Test
  void getSlotForBlockRoot_returnsEmptyForUnknownRoot() {
    assertThat(sampler.getSlotForBlockRoot(dataStructureUtil.randomBytes32())).isEmpty();
  }

  private DasSamplerBasicImpl createGloasSampler() {
    return new DasSamplerBasicImpl(
        TestSpecFactory.createMinimalGloas(),
        asyncRunner,
        currentSlotProvider,
        rpcFetchDelayProvider,
        custody,
        retriever,
        custodyGroupCountManager,
        recentChainData,
        true,
        new StubMetricsSystem(),
        MAX_RECENTLY_SAMPLED_BLOCKS,
        blockImportChannel);
  }
}
