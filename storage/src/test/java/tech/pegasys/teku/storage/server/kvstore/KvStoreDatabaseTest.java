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

package tech.pegasys.teku.storage.server.kvstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.errorprone.annotations.MustBeClosed;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.invocation.InvocationOnMock;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.statediff.MissingSupernodeException;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdate;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.type.SszKZGProof;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.api.FinalizedChainData;
import tech.pegasys.teku.storage.api.HotState;
import tech.pegasys.teku.storage.api.HotStateNodeInfo;
import tech.pegasys.teku.storage.api.OnDiskStoreData;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.archive.BlobSidecarsArchiver;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.ShuttingDownException;
import tech.pegasys.teku.storage.server.StateDiffDagConfig;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.KvStoreDatabase.DataColumnSidecarType;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.CombinedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.FinalizedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.SlotKeyedColumn;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.SlotRangeDataFile;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedStateSnapshotStorageLogic;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDagTransaction;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffVerificationException;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;
import tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreDeserializationException;

class KvStoreDatabaseTest {

  @Test
  void archiveSidecarsProofs_skipsRootLookupWithoutExtensionColumns() {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final UInt64 slot = UInt64.valueOf(3);
    final int halfColumns = spec.getNumberOfDataColumns().orElseThrow() / 2;
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, spec, new StubMetricsSystem(), false);
    when(dao.streamDataColumnIdentifiers(slot, slot))
        .thenReturn(
            IntStream.range(0, halfColumns)
                .mapToObj(
                    index ->
                        new DataColumnSlotAndIdentifier(
                            slot, Bytes32.ZERO, UInt64.valueOf(index))));
    when(dao.finalizedUpdater()).thenReturn(updater);

    database.archiveSidecarsProofs(slot, slot);

    verify(dao, never()).getFinalizedBlockAtSlot(any());
    verify(dao, never()).getSlotForFinalizedBlockRoot(any());
    verify(dao, never()).getDataColumnSidecarsProofs(any());
    verify(dao, never()).getSidecar(any());
    verify(updater, never()).removeSidecar(any());
  }

  @Test
  void archiveSidecarsProofs_requiresExactFinalizedSlot() {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final UInt64 slot = UInt64.valueOf(3);
    final int columns = spec.getNumberOfDataColumns().orElseThrow();
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, spec, new StubMetricsSystem(), false);
    when(dao.streamDataColumnIdentifiers(slot, slot))
        .thenReturn(
            IntStream.range(0, columns)
                .mapToObj(
                    index ->
                        new DataColumnSlotAndIdentifier(
                            slot, Bytes32.ZERO, UInt64.valueOf(index))));
    when(dao.getSlotForFinalizedBlockRoot(Bytes32.ZERO)).thenReturn(Optional.of(slot.increment()));
    when(dao.finalizedUpdater()).thenReturn(updater);

    database.archiveSidecarsProofs(slot, slot);

    verify(dao).getSlotForFinalizedBlockRoot(Bytes32.ZERO);
    verify(dao, never()).getFinalizedBlockAtSlot(any());
    verify(dao, never()).getSidecar(any());
    verify(updater, never()).removeSidecar(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"index", "proofs", "sidecar", "commit"})
  void archiveSidecarsProofs_propagatesStorageFailures(final String failureLocation) {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 slot = UInt64.valueOf(3);
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(slot);
    final int columns = spec.getNumberOfDataColumns().orElseThrow();
    final List<DataColumnSidecar> sidecars =
        IntStream.range(0, columns)
            .mapToObj(
                index -> dataStructureUtil.randomDataColumnSidecar(block, UInt64.valueOf(index)))
            .toList();
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, spec, new StubMetricsSystem(), false);
    when(dao.streamDataColumnIdentifiers(slot, slot))
        .thenAnswer(__ -> sidecars.stream().map(DataColumnSlotAndIdentifier::fromDataColumn));
    when(dao.getSlotForFinalizedBlockRoot(block.getRoot())).thenReturn(Optional.of(slot));
    when(dao.finalizedUpdater()).thenReturn(updater);
    final IllegalStateException failure = new IllegalStateException("storage failure");
    switch (failureLocation) {
      case "index" -> when(dao.getSlotForFinalizedBlockRoot(any())).thenThrow(failure);
      case "proofs" -> when(dao.getDataColumnSidecarsProofs(any())).thenThrow(failure);
      case "sidecar" -> when(dao.getSidecar(any())).thenThrow(failure);
      case "commit" -> {
        sidecars.forEach(
            sidecar ->
                when(dao.getSidecar(DataColumnSlotAndIdentifier.fromDataColumn(sidecar)))
                    .thenReturn(Optional.of(sidecar.sszSerialize())));
        doThrow(failure).when(updater).commit();
      }
      default -> throw new IllegalArgumentException(failureLocation);
    }

    assertThatThrownBy(() -> database.archiveSidecarsProofs(slot, slot)).isSameAs(failure);

    verify(dao).getSlotForFinalizedBlockRoot(block.getRoot());
    verify(dao, never()).getFinalizedBlockAtSlot(any());
    verify(updater).close();
    if (failureLocation.equals("commit")) {
      verify(updater).commit();
    } else {
      verify(updater, never()).commit();
      verify(updater, never()).removeSidecar(any());
    }
  }

  @Test
  void archiveSidecarsProofs_isolatesMalformedIndex() {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final int columns = spec.getNumberOfDataColumns().orElseThrow();
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, spec, new StubMetricsSystem(), false);
    final List<DataColumnSlotAndIdentifier> identifiers = new ArrayList<>();
    final UInt64 corruptSlot = UInt64.valueOf(2);
    final KvStoreDeserializationException corruption =
        new KvStoreDeserializationException("malformed stored value");
    for (int slotNumber = 1; slotNumber <= 3; slotNumber++) {
      final UInt64 slot = UInt64.valueOf(slotNumber);
      final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(slot);
      when(dao.getSlotForFinalizedBlockRoot(block.getRoot())).thenReturn(Optional.of(slot));
      for (int index = 0; index < columns; index++) {
        final DataColumnSidecar sidecar =
            dataStructureUtil.randomDataColumnSidecar(block, UInt64.valueOf(index));
        final DataColumnSlotAndIdentifier key = DataColumnSlotAndIdentifier.fromDataColumn(sidecar);
        identifiers.add(key);
        when(dao.getSidecar(key)).thenReturn(Optional.of(sidecar.sszSerialize()));
      }
      if (slot.equals(corruptSlot)) {
        when(dao.getSlotForFinalizedBlockRoot(block.getRoot())).thenThrow(corruption);
      }
    }
    when(dao.streamDataColumnIdentifiers(UInt64.ONE, UInt64.valueOf(3)))
        .thenAnswer(__ -> identifiers.stream());
    when(dao.finalizedUpdater()).thenReturn(updater);

    database.archiveSidecarsProofs(UInt64.ONE, UInt64.valueOf(3));

    verify(updater).addDataColumnSidecarsProofs(eq(UInt64.ONE), any());
    verify(updater).addDataColumnSidecarsProofs(eq(UInt64.valueOf(3)), any());
    verify(updater, never()).addDataColumnSidecarsProofs(eq(corruptSlot), any());
    identifiers.stream()
        .filter(key -> key.slot().equals(corruptSlot))
        .forEach(key -> verify(updater, never()).removeSidecar(key));
    verify(updater, times(columns)).removeSidecar(any());
    verify(updater).commit();
    verify(updater).close();
  }

  @Test
  void archiveSidecarsProofs_rebuildsMalformedProofsFromCompleteColumns() {
    final ArchiveSlotFixture fixture = createSlotWithMalformedProofs(true);

    fixture.database().archiveSidecarsProofs(UInt64.ONE, UInt64.ONE);

    final int halfColumns = fixture.sidecars().size() / 2;
    verify(fixture.updater())
        .addDataColumnSidecarsProofs(
            UInt64.ONE,
            fixture.sidecars().stream()
                .skip(halfColumns)
                .map(
                    sidecar ->
                        sidecar.getKzgProofs().stream().map(SszKZGProof::getKZGProof).toList())
                .toList());
    fixture.sidecars().stream()
        .skip(halfColumns)
        .map(DataColumnSlotAndIdentifier::fromDataColumn)
        .forEach(key -> verify(fixture.updater()).removeSidecar(key));
    verify(fixture.updater(), times(halfColumns)).removeSidecar(any());
    verify(fixture.updater()).commit();
  }

  @Test
  void archiveSidecarsProofs_preservesIncompleteColumnsWhenProofsAreMalformed() {
    final ArchiveSlotFixture fixture = createSlotWithMalformedProofs(false);

    fixture.database().archiveSidecarsProofs(UInt64.ONE, UInt64.ONE);

    verify(fixture.updater(), never()).addDataColumnSidecarsProofs(any(), any());
    verify(fixture.updater(), never()).removeSidecar(any());
    verify(fixture.updater()).commit();
  }

  private ArchiveSlotFixture createSlotWithMalformedProofs(final boolean complete) {
    final Spec spec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(UInt64.ONE);
    final int columns = spec.getNumberOfDataColumns().orElseThrow();
    final List<DataColumnSidecar> sidecars =
        IntStream.range(0, columns)
            .mapToObj(
                index -> dataStructureUtil.randomDataColumnSidecar(block, UInt64.valueOf(index)))
            .toList();
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    when(dao.finalizedUpdater()).thenReturn(updater);
    when(dao.getSlotForFinalizedBlockRoot(block.getRoot())).thenReturn(Optional.of(UInt64.ONE));
    when(dao.getDataColumnSidecarsProofs(UInt64.ONE))
        .thenThrow(new KvStoreDeserializationException("malformed proofs"));
    when(dao.streamDataColumnIdentifiers(UInt64.ONE, UInt64.ONE))
        .thenAnswer(
            __ ->
                sidecars.stream()
                    .limit(complete ? columns : columns - 1)
                    .map(DataColumnSlotAndIdentifier::fromDataColumn));
    sidecars.forEach(
        sidecar ->
            when(dao.getSidecar(DataColumnSlotAndIdentifier.fromDataColumn(sidecar)))
                .thenReturn(Optional.of(sidecar.sszSerialize())));
    return new ArchiveSlotFixture(
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, spec, new StubMetricsSystem(), false),
        updater,
        sidecars);
  }

  private record ArchiveSlotFixture(
      KvStoreDatabase database, FinalizedUpdater updater, List<DataColumnSidecar> sidecars) {}

  // Data column sidecar pruning is forward (oldest-first): each run removes the oldest up-to-limit
  // distinct populated slots at or before the cutoff, so the earliest retained slot keeps advancing
  // and no gap can form when sidecars are stored faster than they can be pruned. For canonical
  // sidecars the scan resumes from the persisted prune watermark so consecutive runs - and runs
  // after a restart - continue from where the previous run stopped instead of re-scanning
  // already-pruned slots.

  private final NavigableSet<UInt64> populatedSlots = new TreeSet<>();
  private final List<SlotRange> streamedRanges = new ArrayList<>();
  private final List<UInt64> removedSlots = new ArrayList<>();
  private final AtomicInteger commits = new AtomicInteger();

  // Stands in for the persisted LAST_SLOT_DATA_COLUMN_PRUNED variable.
  private Optional<UInt64> prunedWatermark = Optional.empty();
  private boolean prunedSlotCompactionEnabled = true;

  // Orphaned execution payload detection runs on every finalization once Gloas is in the fork
  // schedule. Before the fork, and for pre-Gloas parents at the fork boundary, no block body may
  // be read from the database: nothing can have an execution payload envelope.

  private final UInt64 gloasForkEpoch = UInt64.valueOf(1000);
  private final Spec gloasScheduledSpec =
      TestSpecFactory.createMinimalWithGloasForkEpoch(gloasForkEpoch);
  private final DataStructureUtil gloasDataStructureUtil =
      new DataStructureUtil(gloasScheduledSpec);
  private final KvStoreCombinedDao gloasDao = mock(KvStoreCombinedDao.class);
  private final KvStoreDatabase gloasDatabase =
      new KvStoreDatabase(
          gloasDao,
          StateStorageMode.PRUNE,
          false,
          gloasScheduledSpec,
          new StubMetricsSystem(),
          false);

  @Test
  void findOrphanedExecutionPayloadRoots_shouldNotReadBlocksWhenFinalizedEpochIsBeforeGloas() {
    final Bytes32 childRoot = gloasDataStructureUtil.randomBytes32();
    final Bytes32 parentRoot = gloasDataStructureUtil.randomBytes32();

    final Set<Bytes32> orphanedRoots =
        gloasDatabase.findOrphanedExecutionPayloadRoots(
            Optional.of(new Checkpoint(gloasForkEpoch.minus(1), childRoot)),
            Map.of(childRoot, parentRoot),
            Map.of(),
            Map.of());

    assertThat(orphanedRoots).isEmpty();
    verify(gloasDao, never()).getHotBlock(any());
    verify(gloasDao, never()).getFinalizedBlock(any());
  }

  @Test
  void findOrphanedExecutionPayloadRoots_shouldNotReadPreGloasParentsAtForkBoundary() {
    final Bytes32 childRoot = gloasDataStructureUtil.randomBytes32();
    final Bytes32 parentRoot = gloasDataStructureUtil.randomBytes32();
    final UInt64 preGloasSlot = gloasScheduledSpec.computeStartSlotAtEpoch(gloasForkEpoch).minus(1);

    final Set<Bytes32> orphanedRoots =
        gloasDatabase.findOrphanedExecutionPayloadRoots(
            Optional.of(new Checkpoint(gloasForkEpoch, childRoot)),
            Map.of(childRoot, parentRoot),
            Map.of(),
            // the pruned hot blocks carry the parent slot, so no block has to be read
            Map.of(parentRoot, preGloasSlot));

    assertThat(orphanedRoots).isEmpty();
    verify(gloasDao, never()).getHotBlock(any());
    verify(gloasDao, never()).getFinalizedBlock(any());
  }

  @Test
  void findOrphanedExecutionPayloadRoots_shouldReadEachFinalizedBlockOnceWalkingTheChain() {
    // Gloas from genesis: every finalized block may have an envelope
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final ChainBuilder chainBuilder = ChainBuilder.create(gloasSpec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    chainBuilder.generateBlocksUpToSlot(2);
    // The block at slot 3 builds on the EMPTY variant of the block at slot 2
    chainBuilder.generateBlockAtSlot(
        3, chainBuilder.createBlockOptionsBuildingOnEmptyParent(UInt64.valueOf(3)));
    chainBuilder.generateBlockAtSlot(4);
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    when(dao.getHotBlock(any()))
        .thenAnswer(invocation -> chainBuilder.getBlock(invocation.getArgument(0)));
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao, StateStorageMode.PRUNE, false, gloasSpec, new StubMetricsSystem(), false);
    final Map<Bytes32, Bytes32> finalizedChildToParent = new HashMap<>();
    chainBuilder
        .streamBlocksAndStates(1, 4)
        .forEach(block -> finalizedChildToParent.put(block.getRoot(), block.getParentRoot()));

    final Set<Bytes32> orphanedRoots =
        database.findOrphanedExecutionPayloadRoots(
            Optional.of(new Checkpoint(UInt64.ZERO, chainBuilder.getBlockAtSlot(4).getRoot())),
            finalizedChildToParent,
            Map.of(),
            Map.of());

    // The genesis block is EMPTY too: the block at slot 1 builds on the EL genesis block
    assertThat(orphanedRoots)
        .containsExactlyInAnyOrder(genesis.getRoot(), chainBuilder.getBlockAtSlot(2).getRoot());
    // Each block of the chain, down to the parent of the oldest finalized block, is read once
    chainBuilder
        .streamBlocksAndStates(1, 4)
        .forEach(block -> verify(dao, times(1)).getHotBlock(block.getRoot()));
    verify(dao, times(1)).getHotBlock(genesis.getRoot());
    verify(dao, never()).getFinalizedBlock(any());
  }

  @Test
  void update_shouldWriteAndDeleteEnvelopesInTheSameTransactionAsTheFinalizedBlockInPruneMode() {
    assertEnvelopesAreUpdatedInTheSameTransactionAsTheFinalizedBlock(StateStorageMode.PRUNE);
  }

  @Test
  void update_shouldWriteAndDeleteEnvelopesInTheSameTransactionAsTheFinalizedBlockInArchiveMode() {
    assertEnvelopesAreUpdatedInTheSameTransactionAsTheFinalizedBlock(StateStorageMode.ARCHIVE);
  }

  private void assertEnvelopesAreUpdatedInTheSameTransactionAsTheFinalizedBlock(
      final StateStorageMode storageMode) {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final ChainBuilder chainBuilder = ChainBuilder.create(gloasSpec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    final SignedBlockAndState parent = chainBuilder.generateBlockAtSlot(1);
    // The child builds on the EMPTY variant of the parent, so the parent's envelope is orphaned
    final SignedBlockAndState child =
        chainBuilder.generateBlockAtSlot(
            2, chainBuilder.createBlockOptionsBuildingOnEmptyParent(UInt64.valueOf(2)));
    final SignedBlindedExecutionPayloadEnvelope parentEnvelope =
        chainBuilder.getExecutionPayloadAtSlot(parent.getSlot()).orElseThrow().blind(gloasSpec);
    final SignedBlindedExecutionPayloadEnvelope childEnvelope =
        chainBuilder.getExecutionPayloadAtSlot(child.getSlot()).orElseThrow().blind(gloasSpec);
    final Checkpoint anchor = new Checkpoint(UInt64.ZERO, genesis.getRoot());
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    when(dao.getAnchor()).thenReturn(Optional.of(anchor));
    when(dao.getFinalizedCheckpoint()).thenReturn(Optional.of(anchor));
    when(dao.getHotBlock(any())).thenReturn(Optional.empty());
    when(dao.getHotBlock(genesis.getRoot())).thenReturn(Optional.of(genesis.getBlock()));
    when(dao.getHotBlockAsSsz(any())).thenReturn(Optional.empty());
    when(dao.getHotState(any())).thenReturn(Optional.empty());
    when(dao.getFinalizedBlock(any())).thenReturn(Optional.empty());
    final FinalizedUpdater finalizedUpdater = mock(FinalizedUpdater.class);
    final HotUpdater hotUpdater = mock(HotUpdater.class);
    final KvStoreDatabase database =
        new KvStoreDatabase(dao, storageMode, false, gloasSpec, new StubMetricsSystem(), false) {
          @Override
          protected FinalizedUpdater finalizedUpdater() {
            return finalizedUpdater;
          }

          @Override
          protected HotUpdater hotUpdater() {
            return hotUpdater;
          }
        };
    final FinalizedChainData finalizedChainData =
        FinalizedChainData.builder()
            .latestFinalized(AnchorPoint.fromInitialBlockAndState(gloasSpec, child))
            .finalizedChildAndParent(parent.getRoot(), parent.getParentRoot())
            // The previously finalized block is part of every finalization, as the base of the
            // finalized chain
            .finalizedChildAndParent(genesis.getRoot(), genesis.getParentRoot())
            .finalizedBlock(parent.getBlock())
            .build();

    // Both envelopes arrive with the finalization of their blocks
    database.update(
        new StorageUpdate(
            Optional.empty(),
            Optional.of(finalizedChainData),
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Map.of(),
            Map.of(parent.getRoot(), parentEnvelope, child.getRoot(), childEnvelope),
            Map.of(),
            Optional.empty(),
            Map.of(),
            Map.of(),
            false,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            false,
            false,
            true));

    // The orphaned envelope is deleted, and the chain's envelope written, by the transaction that
    // writes the respective block, before it commits; no separate envelope transaction is needed
    final InOrder parentOrder = inOrder(finalizedUpdater);
    parentOrder.verify(finalizedUpdater).addFinalizedBlock(parent.getBlock());
    parentOrder.verify(finalizedUpdater).deleteBlindedExecutionPayloadEnvelope(parent.getRoot());
    parentOrder.verify(finalizedUpdater).commit();
    final InOrder childOrder = inOrder(finalizedUpdater);
    childOrder.verify(finalizedUpdater).addFinalizedBlock(child.getBlock());
    childOrder
        .verify(finalizedUpdater)
        .addBlindedExecutionPayloadEnvelope(child.getRoot(), childEnvelope);
    childOrder.verify(finalizedUpdater).commit();
    verify(finalizedUpdater, never())
        .addBlindedExecutionPayloadEnvelope(eq(parent.getRoot()), any());
    verify(finalizedUpdater, times(1)).commit();
  }

  @Test
  void findOrphanedExecutionPayloadRoots_shouldReadGloasParents() {
    final Bytes32 childRoot = gloasDataStructureUtil.randomBytes32();
    final Bytes32 parentRoot = gloasDataStructureUtil.randomBytes32();
    final UInt64 gloasSlot = gloasScheduledSpec.computeStartSlotAtEpoch(gloasForkEpoch);
    when(gloasDao.getHotBlock(any())).thenReturn(Optional.empty());
    when(gloasDao.getFinalizedBlock(any())).thenReturn(Optional.empty());

    gloasDatabase.findOrphanedExecutionPayloadRoots(
        Optional.of(new Checkpoint(gloasForkEpoch.plus(1), childRoot)),
        Map.of(childRoot, parentRoot),
        Map.of(),
        Map.of(parentRoot, gloasSlot));

    verify(gloasDao).getHotBlock(parentRoot);
  }

  @Test
  void prunesOldestDistinctSlotsInASingleCommit() {
    final KvStoreDatabase database = database(UInt64.valueOf(10), 28, 29, 30);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.CANONICAL);

    assertThat(removedSlots).containsExactly(UInt64.valueOf(28), UInt64.valueOf(29));
    assertThat(commits).hasValue(1);
    // The watermark records the newest pruned slot (29).
    assertThat(prunedWatermark).contains(UInt64.valueOf(29));
  }

  @Test
  void prunesOnlyUpToTheLimitDistinctSlots() {
    final KvStoreDatabase database = database(UInt64.ZERO, 10, 11, 12, 13, 14);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(14), DataColumnSidecarType.CANONICAL);

    // Only the oldest 2 slots (10 and 11) are pruned.
    assertThat(removedSlots).containsExactly(UInt64.valueOf(10), UInt64.valueOf(11));
    assertThat(commits).hasValue(1);
    assertThat(prunedWatermark).contains(UInt64.valueOf(11));
  }

  @Test
  void prunesDistinctSlotsAcrossGaps() {
    // Only slots 1 and 100 are populated; with a limit of 2 both must be pruned even though there
    // are no slots in between them.
    final KvStoreDatabase database = database(UInt64.ZERO, 1, 100);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(100), DataColumnSidecarType.CANONICAL);

    assertThat(removedSlots).containsExactly(UInt64.ONE, UInt64.valueOf(100));
    assertThat(commits).hasValue(1);
    assertThat(prunedWatermark).contains(UInt64.valueOf(100));
  }

  @Test
  void stopsWhenFewerThanLimitDistinctSlotsAreAvailable() {
    final KvStoreDatabase database = database(UInt64.valueOf(10), 10, 11, 12);

    database.pruneDataColumnSidecars(10, UInt64.valueOf(12), DataColumnSidecarType.CANONICAL);

    assertThat(removedSlots)
        .containsExactly(UInt64.valueOf(10), UInt64.valueOf(11), UInt64.valueOf(12));
    assertThat(commits).hasValue(1);
    assertThat(prunedWatermark).contains(UInt64.valueOf(12));
  }

  @Test
  void coldStartScanBeginsAtFirstSupportedSlot() {
    final KvStoreDatabase database = database(UInt64.valueOf(10), 28, 29, 30);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.CANONICAL);

    // With no persisted watermark, the forward scan starts at the first slot with data column
    // sidecar support.
    assertThat(streamedRanges)
        .containsExactly(new SlotRange(UInt64.valueOf(10), UInt64.valueOf(30)));
  }

  @Test
  void watermarkAdvancesSoConsecutiveRunsDoNotRescanPrunedSlots() {
    final KvStoreDatabase database = database(UInt64.ZERO, 10, 11, 12, 13, 14);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(14), DataColumnSidecarType.CANONICAL);
    database.pruneDataColumnSidecars(2, UInt64.valueOf(14), DataColumnSidecarType.CANONICAL);

    // Run 1 prunes 10,11 (watermark -> 11) then run 2 resumes from 12, never re-scanning from 0.
    assertThat(removedSlots)
        .containsExactly(
            UInt64.valueOf(10), UInt64.valueOf(11), UInt64.valueOf(12), UInt64.valueOf(13));
    assertThat(prunedWatermark).contains(UInt64.valueOf(13));
    assertThat(streamedRanges)
        .containsExactly(
            new SlotRange(UInt64.ZERO, UInt64.valueOf(14)),
            new SlotRange(UInt64.valueOf(12), UInt64.valueOf(14)));
    assertThat(commits).hasValue(2);
  }

  @Test
  void nonCanonicalScanIgnoresCanonicalWatermark() {
    final KvStoreDatabase database = database(UInt64.valueOf(10), 28, 29, 30);
    // A canonical watermark must not influence the non-canonical scan, which always starts at the
    // first supported slot.
    prunedWatermark = Optional.of(UInt64.valueOf(29));

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.NON_CANONICAL);

    assertThat(streamedRanges)
        .containsExactly(new SlotRange(UInt64.valueOf(10), UInt64.valueOf(30)));
    assertThat(removedSlots).containsExactly(UInt64.valueOf(28), UInt64.valueOf(29));
    // Non-canonical pruning leaves the canonical watermark untouched.
    assertThat(prunedWatermark).contains(UInt64.valueOf(29));
  }

  @Test
  void doesNothingWhenNoSidecarsAtOrBeforeCutoff() {
    final KvStoreDatabase database = database(UInt64.valueOf(10));

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.CANONICAL);

    assertThat(removedSlots).isEmpty();
    assertThat(commits).hasValue(0);
    assertThat(prunedWatermark).isEmpty();
  }

  @Test
  void doesNothingWhenFirstSupportedSlotIsAfterCutoff() {
    final KvStoreDatabase database = database(UInt64.valueOf(40), 50);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.CANONICAL);

    assertThat(streamedRanges).isEmpty();
    assertThat(removedSlots).isEmpty();
    assertThat(commits).hasValue(0);
    assertThat(prunedWatermark).isEmpty();
  }

  @Test
  void pruningDoesNotCompactWhenCompactionIsDisabled() {
    prunedSlotCompactionEnabled = false;
    final long lastPrunedSlot = KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = database(UInt64.ZERO, 10, lastPrunedSlot, lastPrunedSlot + 1);

    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot + 1), DataColumnSidecarType.CANONICAL);
    // Finds nothing left to prune, which would carry on with a backlog
    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot + 1), DataColumnSidecarType.CANONICAL);

    assertThat(removedSlots).contains(UInt64.valueOf(10), UInt64.valueOf(lastPrunedSlot));
    verify(database.dao, never()).getSlotRangeDataFiles(any(), any(), any());
    verify(database.dao, never()).compactSlotRange(any(), any(), any());
    verify(database.dao, never()).countSlotRangeTombstones(any(), any(), any());
  }

  @Test
  void canonicalPruningCompactsPrunedColumnAndProofSlots() {
    final long lastPrunedSlot = KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = database(UInt64.ZERO, 10, lastPrunedSlot, lastPrunedSlot + 1);

    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot + 1), DataColumnSidecarType.CANONICAL);

    // The first compaction also covers the slots pruned before this node started
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.DATA_COLUMN_SIDECARS, UInt64.ZERO, UInt64.valueOf(lastPrunedSlot));
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.DATA_COLUMN_SIDECARS_PROOFS,
            UInt64.ZERO,
            UInt64.valueOf(lastPrunedSlot));
    verify(database.dao, never())
        .compactSlotRange(eq(SlotKeyedColumn.NON_CANONICAL_DATA_COLUMN_SIDECARS), any(), any());
  }

  @Test
  void nonCanonicalPruningCompactsOnlyNonCanonicalSlots() {
    final long lastPrunedSlot = KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = database(UInt64.ZERO, 10, lastPrunedSlot);

    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot), DataColumnSidecarType.NON_CANONICAL);

    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.NON_CANONICAL_DATA_COLUMN_SIDECARS,
            UInt64.ZERO,
            UInt64.valueOf(lastPrunedSlot));
    verify(database.dao, never())
        .compactSlotRange(eq(SlotKeyedColumn.DATA_COLUMN_SIDECARS), any(), any());
    verify(database.dao, never())
        .compactSlotRange(eq(SlotKeyedColumn.DATA_COLUMN_SIDECARS_PROOFS), any(), any());
  }

  @Test
  void finalizedBlockPruningCompactsPrunedBlockSlots() {
    final long lastPrunedSlot = KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = finalizedBlocksDatabase(1, lastPrunedSlot, lastPrunedSlot + 1);

    database.pruneFinalizedBlocks(
        UInt64.valueOf(lastPrunedSlot), 10, UInt64.valueOf(lastPrunedSlot + 1));

    // The first compaction also covers the blocks pruned before this node started
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.FINALIZED_BLOCKS, UInt64.ZERO, UInt64.valueOf(lastPrunedSlot));
  }

  @Test
  void finalizedBlockPruningCompactsOnlyUpToTheLastPrunedBlock() {
    final long lastPrunedSlot = KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    // The prune limit stops at the block at lastPrunedSlot, before the requested slot
    final KvStoreDatabase database =
        finalizedBlocksDatabase(1, lastPrunedSlot, lastPrunedSlot + 1, lastPrunedSlot + 2);

    database.pruneFinalizedBlocks(
        UInt64.valueOf(lastPrunedSlot + 1), 2, UInt64.valueOf(lastPrunedSlot + 2));

    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.FINALIZED_BLOCKS, UInt64.ZERO, UInt64.valueOf(lastPrunedSlot));
  }

  @Test
  void finalizedBlockPruningDoesNotCompactUntilEnoughSlotsArePruned() {
    final KvStoreDatabase database = finalizedBlocksDatabase(1, 2, 3);

    database.pruneFinalizedBlocks(UInt64.valueOf(2), 10, UInt64.valueOf(3));

    verify(database.dao, never()).compactSlotRange(any(), any(), any());
  }

  @Test
  void canonicalPruningThatFindsNothingCarriesOnWithTheCompactionBacklog() {
    // Leaves enough slots after the first compaction for another one
    final long lastPrunedSlot = 3L * KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = database(UInt64.ZERO, 10, lastPrunedSlot);
    // The second file would take the first compaction over the budget, so it stops before it
    when(database.dao.getSlotRangeDataFiles(eq(SlotKeyedColumn.DATA_COLUMN_SIDECARS), any(), any()))
        .thenReturn(
            Optional.of(
                List.of(
                    dataFile(0, 9, KvStoreDatabase.MAX_BYTES_PER_COMPACTION),
                    dataFile(200, 300, KvStoreDatabase.MAX_BYTES_PER_COMPACTION))));

    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot), DataColumnSidecarType.CANONICAL);
    verify(database.dao)
        .compactSlotRange(SlotKeyedColumn.DATA_COLUMN_SIDECARS, UInt64.ZERO, UInt64.valueOf(199));

    // Everything up to the cutoff is already pruned
    database.pruneDataColumnSidecars(
        2, UInt64.valueOf(lastPrunedSlot), DataColumnSidecarType.CANONICAL);
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.DATA_COLUMN_SIDECARS,
            UInt64.valueOf(200),
            UInt64.valueOf(lastPrunedSlot));
  }

  @Test
  void finalizedBlockPruningThatFindsNothingCarriesOnWithTheCompactionBacklog() {
    // Leaves enough slots after the first compaction for another one
    final long lastPrunedSlot = 3L * KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = finalizedBlocksDatabase(1, lastPrunedSlot, lastPrunedSlot + 1);
    when(database.dao.getSlotRangeDataFiles(eq(SlotKeyedColumn.FINALIZED_BLOCKS), any(), any()))
        .thenReturn(
            Optional.of(
                List.of(
                    dataFile(0, 9, KvStoreDatabase.MAX_BYTES_PER_COMPACTION),
                    dataFile(200, 300, KvStoreDatabase.MAX_BYTES_PER_COMPACTION))));

    database.pruneFinalizedBlocks(
        UInt64.valueOf(lastPrunedSlot), 10, UInt64.valueOf(lastPrunedSlot + 1));
    verify(database.dao)
        .compactSlotRange(SlotKeyedColumn.FINALIZED_BLOCKS, UInt64.ZERO, UInt64.valueOf(199));

    // Nothing at or below slot 0 is left to prune
    database.pruneFinalizedBlocks(UInt64.ZERO, 10, UInt64.valueOf(lastPrunedSlot + 1));
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.FINALIZED_BLOCKS, UInt64.valueOf(200), UInt64.valueOf(lastPrunedSlot));
  }

  @Test
  void blobPruningThatFindsNothingCarriesOnWithTheCompactionBacklog() {
    // Leaves enough slots after the first compaction for another one
    final long lastPrunedSlot = 3L * KvStoreDatabase.MIN_PRUNED_SLOTS_PER_COMPACTION;
    final KvStoreDatabase database = database(UInt64.ZERO);
    // Pruning moves the earliest blob sidecar slot past the last pruned slot
    when(database.dao.getEarliestBlobSidecarSlot())
        .thenReturn(Optional.of(UInt64.ZERO))
        .thenReturn(Optional.of(UInt64.valueOf(lastPrunedSlot + 1)));
    when(database.dao.streamBlobSidecarKeys(any(), any()))
        .thenAnswer(__ -> Stream.of(blobSidecarKey(1), blobSidecarKey(lastPrunedSlot)));
    when(database.dao.getSlotRangeDataFiles(eq(SlotKeyedColumn.BLOB_SIDECARS), any(), any()))
        .thenReturn(
            Optional.of(
                List.of(
                    dataFile(0, 9, KvStoreDatabase.MAX_BYTES_PER_COMPACTION),
                    dataFile(200, 300, KvStoreDatabase.MAX_BYTES_PER_COMPACTION))));

    database.pruneOldestBlobSidecars(UInt64.valueOf(lastPrunedSlot), 10, BlobSidecarsArchiver.NOOP);
    verify(database.dao)
        .compactSlotRange(SlotKeyedColumn.BLOB_SIDECARS, UInt64.ZERO, UInt64.valueOf(199));

    // The earliest blob sidecar slot is now past the prune point, so nothing is left to prune
    database.pruneOldestBlobSidecars(UInt64.valueOf(lastPrunedSlot), 10, BlobSidecarsArchiver.NOOP);
    verify(database.dao)
        .compactSlotRange(
            SlotKeyedColumn.BLOB_SIDECARS, UInt64.valueOf(200), UInt64.valueOf(lastPrunedSlot));
  }

  private static SlotAndBlockRootAndBlobIndex blobSidecarKey(final long slot) {
    return new SlotAndBlockRootAndBlobIndex(UInt64.valueOf(slot), Bytes32.ZERO, UInt64.ZERO);
  }

  @Test
  void pruningThatFindsNothingDoesNotCompactWithoutABacklog() {
    final KvStoreDatabase database = database(UInt64.valueOf(10));

    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.CANONICAL);
    database.pruneDataColumnSidecars(2, UInt64.valueOf(30), DataColumnSidecarType.NON_CANONICAL);

    verify(database.dao, never()).getSlotRangeDataFiles(any(), any(), any());
    verify(database.dao, never()).compactSlotRange(any(), any(), any());
  }

  private static SlotRangeDataFile dataFile(
      final long firstSlot, final long lastSlot, final long sizeBytes) {
    return new SlotRangeDataFile(UInt64.valueOf(firstSlot), UInt64.valueOf(lastSlot), sizeBytes);
  }

  @Test
  void pruningDoesNotCompactUntilEnoughSlotsArePruned() {
    final KvStoreDatabase database = database(UInt64.ZERO, 10, 11, 12);

    database.pruneDataColumnSidecars(2, UInt64.valueOf(12), DataColumnSidecarType.CANONICAL);
    database.pruneDataColumnSidecars(2, UInt64.valueOf(12), DataColumnSidecarType.NON_CANONICAL);

    assertThat(removedSlots).isNotEmpty();
    verify(database.dao, never()).compactSlotRange(any(), any(), any());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("pruneWatermarkClampCases")
  void streamDataColumnIdentifiers_shouldStartAbovePruneWatermark(
      final String description,
      final Optional<UInt64> watermark,
      final long firstSlot,
      final long lastSlot,
      final List<SlotRange> expectedScans) {
    final KvStoreDatabase database = database(UInt64.ZERO);
    prunedWatermark = watermark;

    try (final Stream<DataColumnSlotAndIdentifier> identifiers =
        database.streamDataColumnIdentifiers(UInt64.valueOf(firstSlot), UInt64.valueOf(lastSlot))) {
      assertThat(identifiers).isEmpty();
    }

    assertThat(streamedRanges).isEqualTo(expectedScans);
  }

  static Stream<Arguments> pruneWatermarkClampCases() {
    final Optional<UInt64> watermark = Optional.of(UInt64.valueOf(100));
    return Stream.of(
        Arguments.of("fully pruned range skips the database", watermark, 10, 100, List.of()),
        Arguments.of(
            "straddling range starts above the watermark",
            watermark,
            10,
            200,
            List.of(new SlotRange(UInt64.valueOf(101), UInt64.valueOf(200)))),
        Arguments.of(
            "range just above the watermark is unchanged",
            watermark,
            101,
            101,
            List.of(new SlotRange(UInt64.valueOf(101), UInt64.valueOf(101)))),
        Arguments.of(
            "range well above the watermark is unchanged",
            watermark,
            150,
            200,
            List.of(new SlotRange(UInt64.valueOf(150), UInt64.valueOf(200)))),
        Arguments.of(
            "range without a watermark is unchanged",
            Optional.empty(),
            10,
            200,
            List.of(new SlotRange(UInt64.valueOf(10), UInt64.valueOf(200)))));
  }

  @Test
  void streamBestLightClientUpdatesSkipsUnreadableRows() {
    final Spec spec = TestSpecFactory.createMinimalAltair();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);
    final MockKvStoreInstance db =
        MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
    final Database database =
        KvStoreDatabase.createWithStateSnapshots(
            db,
            schema,
            StateStorageMode.PRUNE,
            1,
            false,
            spec,
            StateDiffDagConfig.disabled(),
            new StubMetricsSystem(),
            false);
    final LightClientUpdate update0 = dataStructureUtil.randomLightClientUpdate(UInt64.ZERO);
    final LightClientUpdate update2 = dataStructureUtil.randomLightClientUpdate(UInt64.valueOf(2));
    database.storeBestLightClientUpdate(UInt64.ZERO, update0, Bytes32.ZERO);
    database.storeBestLightClientUpdate(UInt64.valueOf(2), update2, Bytes32.ZERO);

    final KvStoreColumn<UInt64, LightClientUpdate> column =
        schema.getBestLightClientUpdatesByPeriod();
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.putRaw(
          column,
          Bytes.wrap(column.getKeySerializer().serialize(UInt64.ONE)),
          Bytes.fromHexString("0xdeadbeef"));
      transaction.commit();
    }

    try (final Stream<Map.Entry<UInt64, LightClientUpdate>> updates =
        database.streamBestLightClientUpdates()) {
      assertThat(updates.toList())
          .extracting(Map.Entry::getKey, Map.Entry::getValue)
          .containsExactly(tuple(UInt64.ZERO, update0), tuple(UInt64.valueOf(2), update2));
    }
  }

  /** State diff storage enabled, keeping all finalized history. */
  private static final StateDiffDagConfig STATE_DIFFS_ENABLED = new StateDiffDagConfig(true, 0);

  @Test
  void stateDiffs_bootstrapOfLegacyDatabaseIsOneTransaction() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final AnchorPoint genesis = fixture.genesis;
    fixture.open(StateDiffDagConfig.disabled()).storeInitialAnchor(genesis);

    final KvStoreCombinedDao dao = fixture.dao();
    // The last write of the bootstrap transaction fails
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao,
            StateStorageMode.PRUNE,
            false,
            fixture.spec,
            STATE_DIFFS_ENABLED,
            new StubMetricsSystem(),
            false) {
          @Override
          @MustBeClosed
          @SuppressWarnings("MustBeClosedChecker") // closing the mock closes the delegate
          protected HotUpdater hotUpdater() {
            final HotUpdater updater = mock(HotUpdater.class, delegatesTo(super.hotUpdater()));
            doThrow(new IllegalStateException("Write failed"))
                .when(updater)
                .deleteLatestFinalizedState();
            return updater;
          }
        };

    assertThatThrownBy(database::createMemoryStore).hasMessage("Write failed");

    assertThat(database.isStateDiffStorageActive()).isFalse();
    assertThat(dao.getStateDiffMode()).isEmpty();
    assertThat(dao.getStateDiffNodeMeta(genesis.getRoot())).isEmpty();
    assertThat(dao.getLatestFinalizedState()).contains(genesis.getState());
  }

  @Test
  void stateDiffs_corruptAnchorFailsStartupWithActionableError() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final AnchorPoint genesis = fixture.genesis;
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(genesis);
    final Bytes meta = fixture.dao().getStateDiffNodeMeta(genesis.getRoot()).orElseThrow();
    final Bytes refs = fixture.dao().getStateDiffNodeRefs(genesis.getRoot()).orElseThrow();
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.putStateDiffNode(genesis.getRoot(), meta, Bytes.of(2, 2, 3), refs);
      updater.commit();
    }

    final Database restarted = fixture.open(STATE_DIFFS_ENABLED);

    assertThatThrownBy(restarted::createMemoryStore)
        .isInstanceOfSatisfying(
            DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
        .hasMessageContaining("State diff storage cannot reconstruct the finalized state")
        .hasMessageContaining(genesis.getRoot().toHexString())
        .hasMessageContaining("teku debug-tools db verify-state-diffs")
        .hasMessageContaining("re-syncing from a checkpoint")
        .hasCauseInstanceOf(StateDiffVerificationException.class);
  }

  @Test
  void stateDiffs_databaseOfAnotherFormatFailsAtOpen() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    assertThat(fixture.dao().getStateDiffMode()).contains(Bytes.of(3));

    // Markers 1 and 2, as earlier experimental builds wrote them, and one no build wrote yet
    for (final Bytes marker : List.of(Bytes.of(1), Bytes.of(2), Bytes.of(4))) {
      try (final HotUpdater updater = fixture.dao().hotUpdater()) {
        updater.setStateDiffMode(marker);
        updater.commit();
      }
      // Opened by the node, and by verify-state-diffs, whatever the configuration
      for (final StateDiffDagConfig config :
          List.of(STATE_DIFFS_ENABLED, StateDiffDagConfig.disabled())) {
        assertThatThrownBy(() -> fixture.open(config))
            .isInstanceOfSatisfying(
                DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
            .hasMessageContaining("Unknown state diff storage format " + marker);
        fixture.assertClosedByRefusedOpen();
        fixture.reopenAfterRefusedOpen();
      }
    }
  }

  @Test
  void startWithoutAFormatMarkerUsesTheLegacyStorage() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(StateDiffDagConfig.disabled()).storeInitialAnchor(fixture.genesis);
    assertThat(fixture.dao().getStateDiffMode()).isEmpty();

    for (final StateStorageMode mode : StateStorageMode.values()) {
      final Database database = fixture.open(StateDiffDagConfig.disabled(), mode);
      assertThat(database.isStateDiffStorageActive()).isFalse();
      assertThat(database.createMemoryStore().orElseThrow().stateDiffStorageActive()).isFalse();
    }
    assertThat(fixture.dao().getStateDiffMode()).isEmpty();
    assertThat(fixture.dao().getLatestFinalizedState()).contains(fixture.genesis.getState());
  }

  @Test
  void startWithFormatMarkerThreeUsesStateDiffs() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    assertThat(fixture.dao().getStateDiffMode()).contains(Bytes.of(3));

    // Whatever the configuration: the marker selects the storage
    for (final StateDiffDagConfig config :
        List.of(STATE_DIFFS_ENABLED, StateDiffDagConfig.disabled())) {
      final Database database = fixture.open(config);
      assertThat(database.isStateDiffStorageActive()).isTrue();
      final OnDiskStoreData storeData = database.createMemoryStore().orElseThrow();
      assertThat(storeData.stateDiffStorageActive()).isTrue();
      assertThat(storeData.latestFinalized().getState()).isEqualTo(fixture.genesis.getState());
    }
  }

  @Test
  void startWithFormatMarkerTwoIsRefusedAsAnotherBuilds() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    // As the previous build left it: marker 2 and the anchor's whole record in column 14
    final Bytes record = Bytes.concatenate(Bytes.of(2), Bytes.random(90), Bytes.of(1, 2, 3));
    try (final KvStoreTransaction transaction = fixture.db.startTransaction()) {
      transaction.put(
          fixture.schema.getColumnStateDiffNodePayloads(), fixture.genesis.getRoot(), record);
      transaction.commit();
    }
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.setStateDiffMode(Bytes.of(2));
      updater.commit();
    }

    for (final StateStorageMode mode : StateStorageMode.values()) {
      for (final StateDiffDagConfig config :
          List.of(STATE_DIFFS_ENABLED, StateDiffDagConfig.disabled())) {
        final KvStoreCombinedDao dao = spy(fixture.dao());
        assertThatThrownBy(
                () ->
                    new KvStoreDatabase(
                        dao, mode, false, fixture.spec, config, new StubMetricsSystem(), false))
            .isInstanceOfSatisfying(
                DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
            .hasMessageContaining("Unknown state diff storage format " + Bytes.of(2))
            .hasMessageContaining("written by another build of Teku");
        // Nothing of it is read as a node
        verify(dao, never()).getStateDiffNodePayload(any());
        verify(dao, never()).getStateDiffNodeMeta(any());
        verify(dao, never()).streamStateDiffNodePayloads();
        verify(dao, never()).streamStateDiffNodeMeta();

        // Opened from the store, the refusal closes it
        assertThatThrownBy(() -> fixture.open(config, mode))
            .isInstanceOf(DatabaseStorageException.class)
            .hasMessageContaining("written by another build of Teku");
        fixture.assertClosedByRefusedOpen();
        fixture.reopenAfterRefusedOpen();
      }
    }
    assertThat(fixture.dao().getStateDiffNodePayload(fixture.genesis.getRoot())).contains(record);
  }

  @Test
  void nodeStartWithTheDrainingMarkerIsRefusedInEveryMode() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.setStateDiffDraining();
      updater.commit();
    }

    for (final StateStorageMode mode : StateStorageMode.values()) {
      final Database database = fixture.open(STATE_DIFFS_ENABLED, mode);
      assertThatThrownBy(database::createMemoryStore)
          .isInstanceOfSatisfying(
              DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
          .hasMessage(
              "State diff storage was left half pruned by an interrupted prune-state-diffs. Stop"
                  + " the node and run `teku debug-tools db prune-state-diffs --data-path=<data"
                  + " path> --network=<network>` until it completes, then start again. If the"
                  + " command stops at a node it cannot delete, running it again does not help:"
                  + " its message says what to do instead.");
      // Refused before anything is written: an archive start puts no index entry
      assertThat(fixture.dao().getEarliestStateDiffFinalizedNode()).isEmpty();
      assertThat(fixture.dao().isStateDiffDraining()).isTrue();
    }
  }

  @Test
  void offlineToolsOpenADatabaseWithTheDrainingMarker() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.setStateDiffDraining();
      updater.commit();
    }

    // verify-state-diffs reports the marker
    final StateDiffVerificationReport report =
        fixture.open(StateDiffDagConfig.disabled()).verifyStateDiffs();
    assertThat(report.draining()).isTrue();
    // prune-state-diffs runs to its end and removes it
    final Database database = fixture.open(StateDiffDagConfig.disabled());
    assertThat(database.pruneStateDiffs(__ -> {})).isEqualTo(new StateDiffPruneReport(1, 0, 0));
    assertThat(fixture.dao().isStateDiffDraining()).isFalse();
    assertThat(database.verifyStateDiffs().hasProblems()).isFalse();
    assertThat(fixture.open(STATE_DIFFS_ENABLED).createMemoryStore()).isPresent();
  }

  @Test
  void pruneStateDiffsStoppedPartWaySaysWhatThisRunDeleted() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE).storeInitialAnchor(fixture.genesis);
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.setStateDiffDraining();
      updater.commit();
    }
    final StateDiffDag dag = mock(StateDiffDag.class);
    final DatabaseInconsistencyException failure =
        new DatabaseInconsistencyException("Supernode 0x01 has a stored count of 0");
    when(dag.drain(any(), any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              final Consumer<StateDiffPruneReport> progress = invocation.getArgument(4);
              progress.accept(new StateDiffPruneReport(100, 64, 0));
              throw failure;
            });
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    assertThatThrownBy(
            () ->
                new StateDiffHotStateStorage(fixture.dao(), dag, true)
                    .pruneNodes(fixture.dao()::hotUpdater, progress::add))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasCause(failure)
        .hasMessageStartingWith(
            "Supernode 0x01 has a stored count of 0. prune-state-diffs stopped after deleting 64"
                + " nodes in this run. The draining marker stays set, so no node starts on this"
                + " database, and running the command again stops at the same place.")
        .hasMessageContaining("The archive may be partly drained")
        .hasMessageContaining("a backup restores its history");
    assertThat(progress).containsExactly(new StateDiffPruneReport(100, 64, 0));
  }

  @Test
  void pruneStartOnANonEmptySlotIndexIsRefusedNamingTheCommand() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE).storeInitialAnchor(fixture.genesis);
    assertThat(fixture.dao().getEarliestStateDiffFinalizedNode())
        .map(ColumnEntry::getKey)
        .contains(UInt64.ZERO);

    for (final StateStorageMode mode : List.of(StateStorageMode.PRUNE, StateStorageMode.MINIMAL)) {
      // Opened by the node, and by the debug tools, whatever the configuration
      for (final StateDiffDagConfig config :
          List.of(STATE_DIFFS_ENABLED, StateDiffDagConfig.disabled())) {
        assertThatThrownBy(() -> fixture.open(config, mode))
            .isInstanceOfSatisfying(
                DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
            .hasMessageContaining("(from slot 0)")
            .hasMessageContaining(mode + " mode")
            .hasMessageContaining("debug-tools db prune-state-diffs")
            .hasMessageEndingWith(
                "or keep running with --data-storage-mode=archive. If the command stops at a node"
                    + " it cannot delete, running it again does not help: its message says what to"
                    + " do instead.");
        fixture.assertClosedByRefusedOpen();
        fixture.reopenAfterRefusedOpen();
      }
    }
    final Database archive = fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE);

    // Pruned, the database has an empty slot index and opens in every mode
    assertThat(archive.pruneStateDiffs(__ -> {})).isEqualTo(new StateDiffPruneReport(1, 0, 1));
    assertThat(fixture.dao().getEarliestStateDiffFinalizedNode()).isEmpty();
    for (final StateStorageMode mode : StateStorageMode.values()) {
      assertThat(fixture.open(STATE_DIFFS_ENABLED, mode).isStateDiffStorageActive()).isTrue();
    }
  }

  @Test
  void archiveStartOnAnEmptySlotIndexPutsTheAnchorsEntryOnly() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final Database prune = fixture.open(STATE_DIFFS_ENABLED);
    prune.storeInitialAnchor(fixture.genesis);
    // A second node, above the anchor
    final Bytes32 childRoot = Bytes32.fromHexStringLenient("0x01");
    prune.update(
        hotStateNodeUpdate(
            childRoot,
            stateAtEpoch(fixture, fixture.genesis.getState(), UInt64.ONE),
            UInt64.ONE,
            List.of(fixture.genesis.getRoot())));
    assertThat(fixture.dao().getStateDiffNodeMeta(childRoot)).isPresent();

    final Database archive = fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE);
    // Opening writes nothing: the start does
    assertThat(indexEntries(fixture)).isEmpty();
    assertThat(archive.createMemoryStore()).isPresent();

    assertThat(indexEntries(fixture))
        .containsExactly(Map.entry(UInt64.ZERO, fixture.genesis.getRoot()));
    // A start on a non-empty index puts nothing
    assertThat(fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE).createMemoryStore())
        .isPresent();
    assertThat(indexEntries(fixture))
        .containsExactly(Map.entry(UInt64.ZERO, fixture.genesis.getRoot()));
    assertThat(
            fixture
                .open(STATE_DIFFS_ENABLED, StateStorageMode.ARCHIVE)
                .verifyStateDiffs()
                .hasProblems())
        .isFalse();
  }

  @Test
  void archiveWithStateDiffsAndRetainedSlotsIsRefused() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final StateDiffDagConfig retainedEnabled = new StateDiffDagConfig(true, 64);
    final StateDiffDagConfig retainedDisabled = new StateDiffDagConfig(false, 64);

    // State diffs by the configuration
    assertRetainedSlotsRefused(fixture, retainedEnabled);
    // Without state diffs the full state storage keeps its own retention
    fixture.open(retainedDisabled, StateStorageMode.ARCHIVE).storeInitialAnchor(fixture.genesis);
    // Prune and minimal mode store no finalized state
    fixture.open(retainedEnabled, StateStorageMode.PRUNE).createMemoryStore();
    assertThat(fixture.dao().getStateDiffMode()).isPresent();
    // State diffs by the marker
    assertRetainedSlotsRefused(fixture, retainedDisabled);
    assertThat(fixture.open(retainedEnabled, StateStorageMode.MINIMAL).isStateDiffStorageActive())
        .isTrue();
  }

  private static void assertRetainedSlotsRefused(
      final StateDiffFixture fixture, final StateDiffDagConfig config) {
    assertThatThrownBy(() -> fixture.open(config, StateStorageMode.ARCHIVE))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessage(
            "Cannot keep a limited number of finalized states with state diff storage: remove"
                + " --Xdata-storage-archive-finalized-states-retained");
    fixture.assertClosedByRefusedOpen();
    fixture.reopenAfterRefusedOpen();
  }

  @Test
  void stateDiffs_anchorWithUndecodableMetadataFailsStartupWithActionableError() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final AnchorPoint genesis = fixture.genesis;
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(genesis);
    final Bytes payload = fixture.dao().getStateDiffNodePayload(genesis.getRoot()).orElseThrow();
    final Bytes refs = fixture.dao().getStateDiffNodeRefs(genesis.getRoot()).orElseThrow();
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.putStateDiffNode(genesis.getRoot(), Bytes.of(3), payload, refs);
      updater.commit();
    }

    // An archive start on an empty index puts no entry for it, and the load reports it
    for (final StateStorageMode mode : StateStorageMode.values()) {
      assertThatThrownBy(fixture.open(STATE_DIFFS_ENABLED, mode)::createMemoryStore)
          .isInstanceOfSatisfying(
              DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
          .hasMessageContaining("State diff storage cannot reconstruct the finalized state")
          .hasMessageContaining(genesis.getRoot().toHexString())
          .hasMessageContaining("teku debug-tools db verify-state-diffs")
          .hasCauseInstanceOf(StateDiffVerificationException.class);
      assertThat(fixture.dao().getEarliestStateDiffFinalizedNode()).isEmpty();
    }
  }

  private static List<Map.Entry<UInt64, Bytes32>> indexEntries(final StateDiffFixture fixture) {
    try (final Stream<ColumnEntry<UInt64, Bytes32>> entries =
        fixture.dao().streamStateDiffFinalizedNodesBySlot()) {
      return entries.map(entry -> Map.entry(entry.getKey(), entry.getValue())).toList();
    }
  }

  @Test
  void stateDiffs_minimalModeOpensDatabaseCreatedInPruneMode() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);

    assertThat(
            fixture.open(STATE_DIFFS_ENABLED, StateStorageMode.MINIMAL).isStateDiffStorageActive())
        .isTrue();
  }

  @Test
  void stateDiffs_missingSupernodeOfTheAnchorSurfacesAsVerificationFailure() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    final Bytes32 anchorRoot = fixture.genesis.getRoot();
    final Bytes32 hash =
        TreeDiffCodec.deserialize(fixture.dao().getStateDiffNodePayload(anchorRoot).orElseThrow())
            .supernodes()
            .getFirst()
            .hash();
    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      updater.deleteStateSupernode(hash);
      updater.commit();
    }

    final Database database = fixture.open(STATE_DIFFS_ENABLED);

    // The anchor's node has no fallback: the failure surfaces as the DAG's one exception type
    assertThatThrownBy(() -> database.getHotState(anchorRoot))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(hash.toHexString())
        .hasMessageContaining(anchorRoot.toHexString())
        .hasCauseInstanceOf(MissingSupernodeException.class);
    assertThatThrownBy(database::createMemoryStore)
        .isInstanceOfSatisfying(
            DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
        .hasMessageContaining(hash.toHexString())
        .hasCauseInstanceOf(StateDiffVerificationException.class);
  }

  @Test
  void stateDiffs_finalizedBlockSummaryReusesAnchorStateReconstructedOnLoad() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final AnchorPoint genesis = fixture.genesis;
    final SignedBeaconBlock genesisBlock = genesis.getSignedBeaconBlock().orElseThrow();
    // A checkpoint-synced anchor: its block is not stored, so the summary comes from its state
    final AnchorPoint anchor =
        AnchorPoint.create(
            fixture.spec,
            new Checkpoint(UInt64.ZERO, genesis.getRoot()),
            genesis.getState(),
            Optional.empty());
    final KvStoreCombinedDao dao = spy(fixture.dao());
    final KvStoreDatabase database =
        new KvStoreDatabase(
            dao,
            StateStorageMode.PRUNE,
            false,
            fixture.spec,
            STATE_DIFFS_ENABLED,
            new StubMetricsSystem(),
            false);
    database.storeInitialAnchor(anchor);
    clearInvocations(dao);
    assertThat(database.createMemoryStore()).isPresent();
    verify(dao).getStateDiffNodePayload(genesis.getRoot());
    clearInvocations(dao);

    // Backfilling down from the anchor needs the finalized block summary
    database.storeFinalizedBlocks(List.of(genesisBlock), Map.of(), Map.of(), Optional.empty());

    verify(dao, never()).getStateDiffNodePayload(any());
    assertThat(database.getFinalizedBlockAtSlot(UInt64.ZERO)).contains(genesisBlock);
  }

  @Test
  void stateDiffs_anchorLoadedWithTheStoreIsTheDiffBaseOfTheNextNode() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    // As after a restart: nothing is cached until the store is loaded
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final StateDiffDag dag =
        new StateDiffDag(fixture.spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
    final StateDiffHotStateStorage storage =
        new StateDiffHotStateStorage(fixture.dao(), dag, false);
    final BeaconState anchorState = storage.loadLatestFinalizedState().orElseThrow();
    final BeaconState childState =
        anchorState.updated(
            state -> state.setSlot(fixture.spec.computeStartSlotAtEpoch(UInt64.ONE)));

    try (final HotUpdater updater = fixture.dao().hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(fixture.dao(), updater);
      transaction.writeNode(
          Bytes32.fromHexStringLenient("0x01"),
          childState,
          UInt64.ONE,
          UInt64.ONE,
          List.of(fixture.genesis.getRoot()),
          false);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }

    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.STORAGE, "state_diff_base_cache_total", "hit"))
        .isEqualTo(1);
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.STORAGE, "state_diff_base_cache_total", "miss"))
        .isZero();
  }

  @Test
  void stateDiffs_addFinalizedStateWritesNothingAndOnlyOnAnArchiveDatabase() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final StateDiffDag dag =
        new StateDiffDag(fixture.spec, StateDiffDag.DEFAULT_LEVELS, new StubMetricsSystem());
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);

    // The finalized states of an archive database are the DAG's nodes
    new StateDiffHotStateStorage(fixture.dao(), dag, true)
        .addFinalizedState(updater, fixture.genesis.getRoot(), fixture.genesis.getState());
    verifyNoInteractions(updater);

    // Only an archive database stores finalized states, so another mode never asks for it
    final StateDiffHotStateStorage pruneStorage =
        new StateDiffHotStateStorage(fixture.dao(), dag, false);
    assertThatThrownBy(
            () ->
                pruneStorage.addFinalizedState(
                    updater, fixture.genesis.getRoot(), fixture.genesis.getState()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void stateDiffs_fullStorageWithoutFlagOrMarker() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final Database database = fixture.open(StateDiffDagConfig.disabled());
    database.storeInitialAnchor(fixture.genesis);

    assertThat(database.isStateDiffStorageActive()).isFalse();
    assertThat(database.createMemoryStore().orElseThrow().stateDiffStorageActive()).isFalse();
    assertThat(fixture.dao().getStateDiffMode()).isEmpty();
    assertThat(fixture.dao().getLatestFinalizedState()).contains(fixture.genesis.getState());
    assertThatThrownBy(database::verifyStateDiffs)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("State diff storage is not active");
    assertThatThrownBy(() -> database.pruneStateDiffs(__ -> {}))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("State diff storage is not active");
  }

  @Test
  void stateDiffs_flagActivatesStateDiffStorageWithTheInitialAnchorOfANewDatabase() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final Database database = fixture.open(STATE_DIFFS_ENABLED);
    assertThat(database.isStateDiffStorageActive()).isFalse();

    database.storeInitialAnchor(fixture.genesis);

    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(fixture.dao().getStateDiffMode()).isPresent();
    assertThat(fixture.dao().getStateDiffNodeMeta(fixture.genesis.getRoot())).isPresent();
    assertThat(fixture.dao().getLatestFinalizedState()).isEmpty();
    assertThat(database.createMemoryStore().orElseThrow().stateDiffStorageActive()).isTrue();
  }

  @Test
  void stateDiffs_flagMigratesALegacyDatabaseWhenTheStoreIsLoaded() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(StateDiffDagConfig.disabled()).storeInitialAnchor(fixture.genesis);
    final Database database = fixture.open(STATE_DIFFS_ENABLED);
    assertThat(database.isStateDiffStorageActive()).isFalse();

    final OnDiskStoreData storeData = database.createMemoryStore().orElseThrow();

    assertThat(storeData.stateDiffStorageActive()).isTrue();
    assertThat(storeData.latestFinalized().getState()).isEqualTo(fixture.genesis.getState());
    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(fixture.dao().getStateDiffMode()).isPresent();
    assertThat(fixture.dao().getStateDiffNodeMeta(fixture.genesis.getRoot())).isPresent();
    assertThat(fixture.dao().getLatestFinalizedState()).isEmpty();
  }

  @Test
  void stateDiffs_markerKeepsStateDiffStorageWithoutTheFlag() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);

    final Database database = fixture.open(StateDiffDagConfig.disabled());

    assertThat(database.isStateDiffStorageActive()).isTrue();
    final OnDiskStoreData storeData = database.createMemoryStore().orElseThrow();
    assertThat(storeData.stateDiffStorageActive()).isTrue();
    assertThat(storeData.latestFinalized().getState()).isEqualTo(fixture.genesis.getState());
    assertThat(database.verifyStateDiffs().hasProblems()).isFalse();
  }

  @Test
  void stateDiffs_hotStateWithoutItsPlaceInTheDagFailsTheUpdate() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final Database database = fixture.open(STATE_DIFFS_ENABLED);
    database.storeInitialAnchor(fixture.genesis);
    final StorageUpdate update =
        new StorageUpdate(
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Map.of(fixture.genesis.getRoot(), HotState.withoutNodeInfo(fixture.genesis.getState())),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            Map.of(),
            false,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            false,
            false,
            false);

    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has no place in the state diff DAG");
  }

  @Test
  void stateDiffs_hotUpdateWhoseCommitFailsAfterStagingPublishesNothing() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(STATE_DIFFS_ENABLED).storeInitialAnchor(fixture.genesis);
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final AtomicBoolean failNextCommit = new AtomicBoolean();
    final AtomicReference<HotUpdater> uncommitted = new AtomicReference<>();
    final KvStoreDatabase database =
        new KvStoreDatabase(
            fixture.dao(),
            StateStorageMode.PRUNE,
            false,
            fixture.spec,
            STATE_DIFFS_ENABLED,
            metricsSystem,
            false) {
          @Override
          @MustBeClosed
          @SuppressWarnings("MustBeClosedChecker") // the test commits and closes the delegate
          protected HotUpdater hotUpdater() {
            final HotUpdater updater = super.hotUpdater();
            if (!failNextCommit.getAndSet(false)) {
              return updater;
            }
            // The commit fails once everything is staged; the staged changes are kept unclosed
            uncommitted.set(updater);
            final HotUpdater failing = mock(HotUpdater.class, delegatesTo(updater));
            doThrow(new IllegalStateException("Commit failed")).when(failing).commit();
            doNothing().when(failing).close();
            return failing;
          }
        };
    final Bytes32 childRoot = Bytes32.fromHexStringLenient("0x01");
    final BeaconState childState = stateAtEpoch(fixture, fixture.genesis.getState(), UInt64.ONE);

    failNextCommit.set(true);
    assertThatThrownBy(
            () ->
                database.update(
                    hotStateNodeUpdate(
                        childRoot, childState, UInt64.ONE, List.of(fixture.genesis.getRoot()))))
        .hasMessage("Commit failed");

    // The node was staged, then dropped with the failed commit: nothing written is counted
    assertThat(uncommitted.get()).isNotNull();
    assertThat(fixture.dao().getStateDiffNodeMeta(childRoot)).isEmpty();
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isZero();
    assertThat(supernodeCount(metricsSystem, "inserted")).isZero();
    assertThat(supernodeCount(metricsSystem, "incremented")).isZero();
    // Diffing against the anchor reconstructed it, which a failed commit does not undo
    assertThat(baseCacheCount(metricsSystem, "miss")).isEqualTo(1);

    // The staged changes are committed out of band, so that the next node, whose parent is the
    // node the failed update wrote, shows whether that node's state was put in the base cache
    try (final HotUpdater staged = uncommitted.get()) {
      staged.commit();
    }
    assertThat(fixture.dao().getStateDiffNodeMeta(childRoot)).isPresent();
    database.update(
        hotStateNodeUpdate(
            Bytes32.fromHexStringLenient("0x02"),
            stateAtEpoch(fixture, childState, UInt64.valueOf(2)),
            UInt64.valueOf(2),
            List.of(childRoot, fixture.genesis.getRoot())));

    assertThat(baseCacheCount(metricsSystem, "hit")).isZero();
    assertThat(baseCacheCount(metricsSystem, "miss")).isEqualTo(2);
    // Only the node of the update that committed is counted
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isEqualTo(1);
  }

  @Test
  void stateDiffs_initialAnchorIsPublishedOnlyOnceItsCommitSucceeds() {
    final StateDiffFixture fixture = new StateDiffFixture();
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final AtomicBoolean failNextCommit = new AtomicBoolean(true);
    final KvStoreDatabase database =
        new KvStoreDatabase(
            fixture.dao(),
            StateStorageMode.ARCHIVE,
            false,
            fixture.spec,
            STATE_DIFFS_ENABLED,
            metricsSystem,
            false) {
          @Override
          @MustBeClosed
          @SuppressWarnings("MustBeClosedChecker") // closing the mock closes the delegate
          protected CombinedUpdater combinedUpdater() {
            final CombinedUpdater updater =
                mock(CombinedUpdater.class, delegatesTo(super.combinedUpdater()));
            if (failNextCommit.getAndSet(false)) {
              doThrow(new IllegalStateException("Commit failed")).when(updater).commit();
            }
            return updater;
          }
        };

    assertThatThrownBy(() -> database.storeInitialAnchor(fixture.genesis))
        .hasMessage("Commit failed");

    assertThat(database.isStateDiffStorageActive()).isFalse();
    assertThat(fixture.dao().getStateDiffNodeMeta(fixture.genesis.getRoot())).isEmpty();
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isZero();

    database.storeInitialAnchor(fixture.genesis);

    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isEqualTo(1);
    // The anchor's state is cached: the next node diffs against it without reconstructing it
    database.update(
        hotStateNodeUpdate(
            Bytes32.fromHexStringLenient("0x01"),
            stateAtEpoch(fixture, fixture.genesis.getState(), UInt64.ONE),
            UInt64.ONE,
            List.of(fixture.genesis.getRoot())));
    assertThat(baseCacheCount(metricsSystem, "hit")).isEqualTo(1);
    assertThat(baseCacheCount(metricsSystem, "miss")).isZero();
  }

  @Test
  void stateDiffs_activationIsPublishedOnlyOnceItsCommitSucceeds() {
    final StateDiffFixture fixture = new StateDiffFixture();
    fixture.open(StateDiffDagConfig.disabled()).storeInitialAnchor(fixture.genesis);
    final KvStoreCombinedDao dao = fixture.dao();
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final StateDiffDag dag =
        new StateDiffDag(fixture.spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
    final StateDiffHotStateStorage stateDiffStorage = new StateDiffHotStateStorage(dao, dag, true);
    final FullHotStateStorage fullStorage =
        new FullHotStateStorage(dao, Optional.of(stateDiffStorage));

    assertThatThrownBy(
            () ->
                fullStorage.prepareForNodeStart(
                    () -> {
                      @SuppressWarnings("MustBeClosedChecker") // closing the mock closes it
                      final HotUpdater updater =
                          mock(HotUpdater.class, delegatesTo(dao.hotUpdater()));
                      doThrow(new IllegalStateException("Commit failed")).when(updater).commit();
                      return updater;
                    }))
        .hasMessage("Commit failed");

    assertThat(dao.getStateDiffMode()).isEmpty();
    assertThat(dao.getLatestFinalizedState()).contains(fixture.genesis.getState());
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isZero();

    assertThat(fullStorage.prepareForNodeStart(dao::hotUpdater)).contains(stateDiffStorage);

    assertThat(dao.getStateDiffMode()).isPresent();
    assertThat(dao.getLatestFinalizedState()).isEmpty();
    assertThat(stateDiffNodeCount(metricsSystem, "written")).isEqualTo(1);
    // The anchor's state is cached: the next node diffs against it without reconstructing it
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(
          Bytes32.fromHexStringLenient("0x01"),
          stateAtEpoch(fixture, fixture.genesis.getState(), UInt64.ONE),
          UInt64.ONE,
          UInt64.ONE,
          List.of(fixture.genesis.getRoot()),
          false);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
    assertThat(baseCacheCount(metricsSystem, "hit")).isEqualTo(1);
    assertThat(baseCacheCount(metricsSystem, "miss")).isZero();
  }

  /** {@code state} advanced to the start slot of {@code epoch}, without processing the slots. */
  private static BeaconState stateAtEpoch(
      final StateDiffFixture fixture, final BeaconState state, final UInt64 epoch) {
    return state.updated(
        mutableState -> mutableState.setSlot(fixture.spec.computeStartSlotAtEpoch(epoch)));
  }

  /**
   * An update storing only the hot state {@code state} of {@code blockRoot}, as the node serving
   * {@code epoch}.
   */
  private static StorageUpdate hotStateNodeUpdate(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    return new StorageUpdate(
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Map.of(),
        Map.of(
            blockRoot,
            HotState.withNodeInfo(
                state, new HotStateNodeInfo(epoch, epoch, ancestorCheckpointRoots))),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of(),
        Map.of(),
        false,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        false,
        false,
        false);
  }

  private static long stateDiffNodeCount(
      final StubMetricsSystem metricsSystem, final String state) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_nodes_total", state);
  }

  private static long supernodeCount(final StubMetricsSystem metricsSystem, final String op) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_supernodes_total", op);
  }

  private static long baseCacheCount(final StubMetricsSystem metricsSystem, final String result) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_base_cache_total", result);
  }

  /** An in-memory V6 database holding an Altair genesis, opened with a state diff configuration. */
  private static class StateDiffFixture {
    private final Spec spec = TestSpecFactory.createMinimalAltair();
    private final V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);
    private final AnchorPoint genesis =
        AnchorPoint.fromGenesisState(spec, ChainBuilder.create(spec).generateGenesis().getState());
    private MockKvStoreInstance db =
        MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
    private KvStoreCombinedDao dao = createDao();

    private KvStoreCombinedDao dao() {
      return dao;
    }

    /**
     * Reopens the store, keeping its data, after an open that was refused closed it, as a node
     * restarted with another configuration would.
     */
    private void reopenAfterRefusedOpen() {
      db = db.reopen();
      dao = createDao();
    }

    /** Checks that an open that was refused closed the store it was given. */
    private void assertClosedByRefusedOpen() {
      assertThatThrownBy(() -> db.getRaw(schema.getVariableStateDiffMode()))
          .isInstanceOf(ShuttingDownException.class);
    }

    private KvStoreCombinedDao createDao() {
      return new CombinedKvStoreDao<>(
          db, schema, new V4FinalizedStateSnapshotStorageLogic<>(1), new StubMetricsSystem());
    }

    private Database open(final StateDiffDagConfig stateDiffDagConfig) {
      return open(stateDiffDagConfig, StateStorageMode.PRUNE);
    }

    private Database open(
        final StateDiffDagConfig stateDiffDagConfig, final StateStorageMode storageMode) {
      return KvStoreDatabase.createWithStateSnapshots(
          db,
          schema,
          storageMode,
          1,
          false,
          spec,
          stateDiffDagConfig,
          new StubMetricsSystem(),
          false);
    }
  }

  private KvStoreDatabase database(final UInt64 firstFuluSlot, final long... slots) {
    for (final long slot : slots) {
      populatedSlots.add(UInt64.valueOf(slot));
    }
    final Spec spec = mock(Spec.class);
    when(spec.computeFirstSlotWithDataColumnSidecarSupport())
        .thenReturn(Optional.of(firstFuluSlot));
    final KvStoreCombinedDao dao = mock(KvStoreCombinedDao.class);
    when(dao.getLastDataColumnSidecarPrunedSlot()).thenAnswer(__ -> prunedWatermark);
    when(dao.streamDataColumnIdentifiers(any(), any()))
        .thenAnswer(
            invocation -> streamPopulated(invocation.getArgument(0), invocation.getArgument(1)));
    when(dao.streamNonCanonicalDataColumnIdentifiers(any(), any()))
        .thenAnswer(
            invocation -> streamPopulated(invocation.getArgument(0), invocation.getArgument(1)));
    return new KvStoreDatabase(
        dao,
        StateStorageMode.PRUNE,
        false,
        spec,
        new StubMetricsSystem(),
        prunedSlotCompactionEnabled) {

      @Override
      protected FinalizedUpdater finalizedUpdater() {
        return countingUpdater();
      }
    };
  }

  private KvStoreDatabase finalizedBlocksDatabase(final long... blockSlots) {
    final DataStructureUtil dataStructureUtil =
        new DataStructureUtil(TestSpecFactory.createMinimalPhase0());
    final List<SignedBeaconBlock> blocks =
        LongStream.of(blockSlots).mapToObj(dataStructureUtil::randomSignedBeaconBlock).toList();
    final KvStoreDatabase database = database(UInt64.ZERO);
    when(database.dao.getEarliestFinalizedBlockSlot())
        .thenReturn(Optional.of(blocks.getFirst().getSlot()));
    when(database.dao.streamFinalizedBlocks(any(), any()))
        .thenAnswer(
            invocation -> {
              final UInt64 startSlot = invocation.getArgument(0);
              final UInt64 endSlot = invocation.getArgument(1);
              return blocks.stream()
                  .filter(
                      block ->
                          block.getSlot().isGreaterThanOrEqualTo(startSlot)
                              && block.getSlot().isLessThanOrEqualTo(endSlot));
            });
    return database;
  }

  private Stream<DataColumnSlotAndIdentifier> streamPopulated(
      final UInt64 firstSlot, final UInt64 lastSlot) {
    streamedRanges.add(new SlotRange(firstSlot, lastSlot));
    return populatedSlots.subSet(firstSlot, true, lastSlot, true).stream()
        .map(slot -> identifier(slot.longValue(), 0));
  }

  private FinalizedUpdater countingUpdater() {
    final FinalizedUpdater updater = mock(FinalizedUpdater.class);
    doAnswer(this::recordRemovedSlot).when(updater).removeSidecar(any());
    doAnswer(this::recordRemovedSlot).when(updater).removeNonCanonicalSidecar(any());
    doAnswer(
            (final InvocationOnMock invocation) -> {
              prunedWatermark = Optional.of(invocation.getArgument(0));
              return null;
            })
        .when(updater)
        .setLastDataColumnSidecarPrunedSlot(any());
    doAnswer(
            (final InvocationOnMock __) -> {
              commits.incrementAndGet();
              return null;
            })
        .when(updater)
        .commit();
    return updater;
  }

  private Void recordRemovedSlot(final InvocationOnMock invocation) {
    final DataColumnSlotAndIdentifier key = invocation.getArgument(0);
    removedSlots.add(key.slot());
    populatedSlots.remove(key.slot());
    return null;
  }

  private static DataColumnSlotAndIdentifier identifier(final long slot, final long columnIndex) {
    return new DataColumnSlotAndIdentifier(
        UInt64.valueOf(slot), Bytes32.ZERO, UInt64.valueOf(columnIndex));
  }

  private record SlotRange(UInt64 firstSlot, UInt64 lastSlot) {}
}
