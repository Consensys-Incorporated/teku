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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.retriever.DataColumnSidecarRetriever;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/**
 * Checks which columns are backfilled from Gloas on, when the payload of a block with blob
 * commitments may never be delivered. Uses real storage and fork choice.
 */
@TestSpecContext(
    signatureVerifierNoop = true,
    milestone = {SpecMilestone.GLOAS})
class DasCustodyBackfillerWithheldPayloadTest {

  private static final Set<UInt64> CUSTODY_INDICES = Set.of(UInt64.ZERO, UInt64.ONE);

  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();
  private final CustodyGroupCountManager custodyGroupCountManager =
      mock(CustodyGroupCountManager.class);
  private final MinCustodyPeriodSlotCalculator minCustodyPeriodSlotCalculator =
      mock(MinCustodyPeriodSlotCalculator.class);
  private final DataColumnSidecarRetriever retriever = mock(DataColumnSidecarRetriever.class);
  private final DataColumnSidecarCustody custody = mock(DataColumnSidecarCustody.class);
  private final Set<DataColumnSlotAndIdentifier> requestedColumns = new HashSet<>();
  private final Map<DataColumnSlotAndIdentifier, DataColumnSidecar> columnsServedByPeers =
      new HashMap<>();
  private final AtomicReference<Optional<UInt64>> earliestAvailableSlot = new AtomicReference<>();

  private Spec spec;
  private DataStructureUtil dataStructureUtil;
  private StorageSystem storageSystem;

  @BeforeEach
  void setUp(final SpecContext specContext) {
    spec = specContext.getSpec();
    dataStructureUtil = specContext.getDataStructureUtil();
    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem.chainUpdater().initializeGenesis(false);

    // No columns are stored, so any higher count would restart the backfill from the current slot
    when(custodyGroupCountManager.getCustodyGroupCount()).thenReturn(0);
    when(custodyGroupCountManager.getCustodyColumnIndices()).thenReturn(CUSTODY_INDICES);
    when(minCustodyPeriodSlotCalculator.getMinCustodyPeriodSlot(any()))
        .thenReturn(Optional.of(UInt64.ONE));
    when(retriever.retrieve(any()))
        .thenAnswer(
            invocation -> {
              final DataColumnSlotAndIdentifier columnId = invocation.getArgument(0);
              requestedColumns.add(columnId);
              return Optional.ofNullable(columnsServedByPeers.get(columnId))
                  .map(SafeFuture::completedFuture)
                  .orElseGet(SafeFuture::new);
            });
    when(custody.onNewValidatedDataColumnSidecar(any(), any()))
        .thenAnswer(
            invocation -> storageSystem.chainStorage().onNewSidecar(invocation.getArgument(0)));
  }

  @TestTemplate
  void shouldOnlyRequestColumnsOfDeliveredPayloads() {
    addBlock(1, Payload.DELIVERED);
    addBlock(2, Payload.WITHHELD);
    addBlock(3, Payload.DELIVERED);
    addBlock(4, Payload.DELIVERED_BUT_NOT_BUILT_ON);
    addBlock(5, Payload.DELIVERED);
    // slot 6 is empty
    addBlock(7, Payload.WITHHELD);
    addBlock(8, Payload.DELIVERED);
    addBlock(9, Payload.DELIVERED);
    addBlock(10, Payload.WITHHELD);
    addBlock(11, Payload.DELIVERED);
    storageSystem.chainUpdater().finalizeEpoch(1);

    runBackfill(12, 11);

    assertColumnsRequestedForSlots(1, 3, 5, 8, 9, 11);
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(12));
  }

  @TestTemplate
  void shouldCompleteBatchContainingBlockWithWithheldPayload() {
    final SignedBeaconBlock deliveredBlock = addBlock(4, Payload.DELIVERED);
    addBlock(5, Payload.WITHHELD);
    addBlock(8, Payload.DELIVERED);
    addBlock(9, Payload.DELIVERED);
    storageSystem.chainUpdater().finalizeEpoch(1);
    serveColumns(deliveredBlock);

    runBackfill(6, 5);

    assertColumnsRequestedForSlots(4);
    assertThat(
            storageSystem
                .combinedChainDataClient()
                .getCustodyDataColumnIdentifiers(UInt64.valueOf(4)))
        .isCompletedWithValueMatching(
            storedColumns -> Set.copyOf(storedColumns).equals(columnsServedByPeers.keySet()));
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(4));
  }

  @TestTemplate
  void shouldMovePastFinalizedBlockWithWithheldPayload() {
    addBlock(4, Payload.DELIVERED);
    addBlock(5, Payload.WITHHELD);
    addBlock(8, Payload.DELIVERED);
    addBlock(9, Payload.DELIVERED);
    storageSystem.chainUpdater().finalizeEpoch(1);

    runBackfill(6, 1);

    assertColumnsRequestedForSlots();
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(5));
  }

  @TestTemplate
  void shouldMovePastLatestFinalizedBlockWithWithheldPayload() {
    addBlock(8, Payload.WITHHELD);
    addBlock(9, Payload.DELIVERED);
    storageSystem.chainUpdater().finalizeEpoch(1);

    runBackfill(9, 1);

    assertColumnsRequestedForSlots();
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(8));
  }

  @TestTemplate
  void shouldMovePastRecentBlockWithWithheldPayload() {
    addBlock(4, Payload.DELIVERED);
    addBlock(5, Payload.WITHHELD);
    addBlock(6, Payload.DELIVERED);

    runBackfill(6, 1);

    assertColumnsRequestedForSlots();
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(5));
  }

  @TestTemplate
  void shouldRequestColumnsOncePayloadOfLatestBlockIsImported() {
    addBlock(4, Payload.DELIVERED);
    final SignedBeaconBlock latestBlock = addBlock(5, Payload.WITHHELD);

    runBackfill(6, 1);

    assertColumnsRequestedForSlots();
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(6));

    serveColumns(latestBlock);
    storageSystem
        .chainUpdater()
        .saveExecutionPayload(
            dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(latestBlock));
    asyncRunner.executeQueuedActions();

    assertColumnsRequestedForSlots(5);
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(5));
  }

  @TestTemplate
  void shouldMovePastLatestBlockOnceNextBlockBuildsOnItWithoutPayload() {
    addBlock(4, Payload.DELIVERED);
    addBlock(5, Payload.WITHHELD);

    runBackfill(6, 1);

    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(6));

    addBlock(6, Payload.DELIVERED);
    asyncRunner.executeQueuedActions();

    assertColumnsRequestedForSlots();
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(5));
  }

  @TestTemplate
  void shouldRepeatFirstBatchAfterStartupUntilPayloadOfLatestBlockIsImported() {
    final SignedBeaconBlock latestBlock = addBlock(5, Payload.WITHHELD);

    // everything was backfilled before the restart, so only the latest blocks are checked
    runBackfill(1, 1, true);

    assertColumnsRequestedForSlots();

    storageSystem
        .chainUpdater()
        .saveExecutionPayload(
            dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(latestBlock));
    asyncRunner.executeQueuedActions();

    assertColumnsRequestedForSlots(5);
  }

  @TestTemplate
  void shouldRequestColumnsOfOtherBlocksWhileLatestBlockAwaitsPayload() {
    final SignedBeaconBlock deliveredBlock = addBlock(4, Payload.DELIVERED);
    addBlock(5, Payload.WITHHELD);
    serveColumns(deliveredBlock);

    runBackfill(6, 2);

    assertColumnsRequestedForSlots(4);
    assertThat(earliestAvailableSlot.get()).contains(UInt64.valueOf(6));
  }

  private enum Payload {
    DELIVERED,
    // e.g. delivered too late
    DELIVERED_BUT_NOT_BUILT_ON,
    WITHHELD
  }

  private Payload latestPayload = Payload.DELIVERED;

  private SignedBeaconBlock addBlock(final int slot, final Payload payload) {
    final SignedBlockAndState block =
        storageSystem
            .chainUpdater()
            .advanceChain(
                UInt64.valueOf(slot),
                BlockOptions.create()
                    .setKzgCommitments(dataStructureUtil.randomBlobKzgCommitments(1))
                    .setBuildOnEmptyParent(latestPayload != Payload.DELIVERED)
                    .setWithholdExecutionPayload(payload == Payload.WITHHELD));
    latestPayload = payload;
    return block.getBlock();
  }

  private void serveColumns(final SignedBeaconBlock block) {
    CUSTODY_INDICES.forEach(
        index ->
            columnsServedByPeers.put(
                new DataColumnSlotAndIdentifier(block.getSlot(), block.getRoot(), index),
                dataStructureUtil.randomDataColumnSidecar(block, index)));
  }

  /** Runs one batch only: it covers the {@code batchSizeInSlots} slots before the start slot. */
  private void runBackfill(final int startSlot, final int batchSizeInSlots) {
    runBackfill(startSlot, batchSizeInSlots, false);
  }

  private void runBackfill(
      final int startSlot, final int batchSizeInSlots, final boolean firstRoundAfterStartup) {
    earliestAvailableSlot.set(Optional.of(UInt64.valueOf(startSlot)));
    final DasCustodyBackfiller backfiller =
        new DasCustodyBackfiller(
            storageSystem.combinedChainDataClient(),
            Duration.ofSeconds(1),
            custody,
            custodyGroupCountManager,
            retriever,
            minCustodyPeriodSlotCalculator,
            asyncRunner,
            () -> completedFuture(earliestAvailableSlot.get()),
            slot -> {
              earliestAvailableSlot.set(Optional.of(slot));
              return SafeFuture.COMPLETE;
            },
            batchSizeInSlots,
            spec);
    backfiller.setFirstRoundAfterStartup(firstRoundAfterStartup);
    backfiller.onNodeSyncStateChanged(true);
    assertThat(backfiller.start()).isCompleted();
    asyncRunner.executeQueuedActions();
  }

  private void assertColumnsRequestedForSlots(final int... slots) {
    final Set<DataColumnSlotAndIdentifier> expectedColumns = new HashSet<>();
    for (final int slot : slots) {
      CUSTODY_INDICES.forEach(
          index ->
              expectedColumns.add(
                  new DataColumnSlotAndIdentifier(
                      UInt64.valueOf(slot),
                      storageSystem.chainBuilder().getBlockAtSlot(slot).getRoot(),
                      index)));
    }
    assertThat(requestedColumns).isEqualTo(expectedColumns);
  }
}
