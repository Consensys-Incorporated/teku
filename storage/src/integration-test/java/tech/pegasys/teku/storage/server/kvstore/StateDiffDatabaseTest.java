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
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.storage.api.HotState;
import tech.pegasys.teku.storage.api.HotStateNodeInfo;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.UpdateResult;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseContext;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.TestDatabaseContext;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffNodeMeta;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffNodeMetaCodec;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffVerificationException;
import tech.pegasys.teku.storage.server.kvstore.schema.SchemaCombined;
import tech.pegasys.teku.storage.store.StoreConfig;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

@TestDatabaseContext
@Execution(ExecutionMode.CONCURRENT)
public class StateDiffDatabaseTest extends AbstractDatabaseTest {

  private static final int MODE_SWITCH_HEAD_EPOCH = 40;

  /** The database opened as the offline debug tools open it, while one is open. */
  private Optional<Database> offlineDatabase = Optional.empty();

  /** Runs after {@link AbstractDatabaseTest#setup}: every test here needs state diff storage. */
  @BeforeEach
  public void assumeStateDiffsEnabled(final DatabaseContext context) {
    assumeTrue(context.isStateDiffsEnabled());
  }

  @TestTemplate
  public void stateDiffs_activatesOnExistingDatabaseAndStopsWritingLatestFinalizedState(
      final DatabaseContext context) throws IOException {
    // Build a legacy database first
    final DatabaseContext legacyContext =
        new DatabaseContext(context.getDatabaseVersion(), context.isInMemoryStorage(), false);
    initialize(legacyContext, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    justifyAndFinalizeEpoch(checkpoint1.getEpoch(), checkpoint1BlockAndState);
    assertThat(dao().getLatestFinalizedState()).contains(checkpoint1BlockAndState.getState());
    assertThat(dao().getStateDiffMode()).isEmpty();
    assertThat(database.isStateDiffStorageActive()).isFalse();

    setDefaultStorage(storageSystem.restartedWithStateDiffs(true));

    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(dao().getStateDiffMode()).isPresent();
    assertThat(dao().getLatestFinalizedState()).isEmpty();
    final StateDiffNodeMeta anchorNode = stateDiffNode(checkpoint1BlockAndState.getRoot());
    assertThat(anchorNode.snapshot()).isTrue();
    assertThat(anchorNode.stateSlot()).isEqualTo(checkpoint1BlockAndState.getState().getSlot());
    final UpdatableStore restartedStore = recentChainData.getStore();
    assertThat(restartedStore.getFinalizedCheckpoint()).isEqualTo(checkpoint1);
    assertThat(restartedStore.getLatestFinalized().getState())
        .isEqualTo(checkpoint1BlockAndState.getState());

    // Finalizing again keeps LATEST_FINALIZED_STATE absent and stores the anchor as a node
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
    assertThat(dao().getLatestFinalizedState()).isEmpty();
    assertThat(database.getHotState(checkpoint2BlockAndState.getRoot()))
        .contains(checkpoint2BlockAndState.getState());
    assertStateDiffsVerify();

    // From now on the marker, not the flag, selects the storage
    setDefaultStorage(storageSystem.restartedWithStateDiffs(false));
    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(recentChainData.getStore().getLatestFinalized().getState())
        .isEqualTo(checkpoint2BlockAndState.getState());
  }

  @TestTemplate
  public void stateDiffs_freshDatabaseWritesAnchorSnapshot(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);

    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(dao().getStateDiffMode()).isPresent();
    assertThat(dao().getLatestFinalizedState()).isEmpty();
    final StateDiffNodeMeta anchorNode = stateDiffNode(genesisBlockAndState.getRoot());
    assertThat(anchorNode.snapshot()).isTrue();
    assertThat(anchorNode.stateRoot()).isEqualTo(genesisBlockAndState.getState().hashTreeRoot());
    assertThat(database.createMemoryStore().orElseThrow().stateDiffStorageActive()).isTrue();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_hotStateIsReconstructedForCheckpointBlock(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());

    final List<SignedBlockAndState> checkpointBlocks =
        List.of(checkpoint1BlockAndState, checkpoint2BlockAndState, checkpoint3BlockAndState);
    storeStateDiffNodesOnChain(checkpointBlocks);

    for (final SignedBlockAndState checkpointBlock : checkpointBlocks) {
      assertThat(database.getHotState(checkpointBlock.getRoot()))
          .contains(checkpointBlock.getState());
    }
    // Nodes after the anchor snapshot are diffs
    assertThat(stateDiffNode(checkpoint3BlockAndState.getRoot()).snapshot()).isFalse();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_finalizationKeepsAnchorChainAndDropsOrphans(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    final ChainBuilder fork = chainBuilder.fork();
    generateCheckpoints();
    // A fork built on genesis crossing into epoch 1: the store writes a node for its block 6
    final SignedBlockAndState forkCheckpointBlock = fork.generateBlockAtSlot(6);
    final SignedBlockAndState forkBlock = fork.generateBlockAtSlot(9);
    assertThat(forkCheckpointBlock.getRoot())
        .isNotEqualTo(chainBuilder.getBlockAndStateAtSlot(6).getRoot());
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    addBlocks(forkCheckpointBlock, forkBlock);
    assertThat(dao().getStateDiffNodeMeta(forkCheckpointBlock.getRoot())).isPresent();

    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);

    assertThat(dao().getStateDiffNodeMeta(forkCheckpointBlock.getRoot())).isEmpty();
    // The new anchor's reconstruction chain is kept: the anchor, on the start slot of epoch 2, got
    // its node from the store as a diff against epoch 1's, down to genesis
    assertThat(stateDiffNodeCount("anchor_created_late")).isZero();
    assertThat(stateDiffNode(checkpoint2BlockAndState.getRoot()).parentNodeRoot())
        .isEqualTo(checkpoint1BlockAndState.getRoot());
    assertThat(stateDiffReconstructionChain(checkpoint2BlockAndState.getRoot()))
        .contains(checkpoint1BlockAndState.getRoot(), genesisBlockAndState.getRoot());
    assertThat(database.getHotState(checkpoint2BlockAndState.getRoot()))
        .contains(checkpoint2BlockAndState.getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_finalizingTwiceKeepsOnlyAnchorChainAndHotNodes(
      final DatabaseContext context) throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // Every slot has a block except the first slot of epoch 5: the checkpoint block of an epoch is
    // the block on its start slot, its own node, except for epoch 5, whose checkpoint block is the
    // block at slot 39
    chainBuilder.generateBlocksUpToSlot(39);
    chainBuilder.generateBlockAtSlot(41);
    chainBuilder.generateBlocksUpToSlot(48);
    final List<SignedBlockAndState> checkpointBlocks =
        IntStream.rangeClosed(0, 6)
            .mapToObj(chainBuilder::getLatestBlockAndStateAtEpochBoundary)
            .toList();
    final List<Bytes32> checkpointRoots =
        checkpointBlocks.stream().map(SignedBlockAndState::getRoot).toList();
    final Bytes32 epoch4NodeRoot = checkpointRoots.get(4);
    final Bytes32 anchor5 = checkpointRoots.get(5);
    assertThat(checkpointBlocks.get(5).getSlot()).isEqualTo(UInt64.valueOf(39));
    final SignedBlockAndState epoch6NodeBlock = checkpointBlocks.get(6);

    // Nodes for epochs 1 to 4
    addBlocks(chainBuilder.streamBlocksAndStates(1, 39).toList());
    justifyAndFinalizeEpoch(UInt64.valueOf(2), checkpointBlocks.get(2));
    // The node for epoch 5 is skipped: its checkpoint block's state is gone when the first block of
    // the epoch arrives. So the node for epoch 6 diffs against epoch 4 and finalizing epoch 5
    // creates its node late
    addBlocks(chainBuilder.streamBlocksAndStates(40, 48).toList());
    assertThat(dao().getStateDiffNodeMeta(anchor5)).isEmpty();
    assertThat(stateDiffNode(epoch6NodeBlock.getRoot()).parentNodeRoot()).isEqualTo(epoch4NodeRoot);
    assertThat(stateDiffNodeCount("anchor_created_late")).isZero();

    justifyAndFinalizeEpoch(UInt64.valueOf(5), checkpointBlocks.get(5));

    // The late anchor node chains through its finalized ancestors, keeping node 6's parent
    assertThat(stateDiffNodeCount("anchor_created_late")).isEqualTo(1);
    // Written late at the finest level, its parent is its previous node
    assertThat(stateDiffNode(anchor5).parentNodeRoot()).isEqualTo(epoch4NodeRoot);
    final Set<Bytes32> expected = new HashSet<>(stateDiffReconstructionChain(anchor5));
    expected.add(epoch6NodeBlock.getRoot());
    assertThat(storedStateDiffNodeRoots()).isEqualTo(expected);
    assertThat(database.getHotState(anchor5)).contains(checkpointBlocks.get(5).getState());
    assertThat(database.getHotState(epoch6NodeBlock.getRoot()))
        .contains(epoch6NodeBlock.getState());
    assertStateDiffsVerify();

    // Finalizing again drops the node of epoch 5's anchor, which no retained node needs
    justifyAndFinalizeEpoch(UInt64.valueOf(6), checkpointBlocks.get(6));
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(stateDiffReconstructionChain(checkpointRoots.get(6)))
        .contains(epoch6NodeBlock.getRoot())
        .doesNotContain(anchor5);
    assertThat(database.getHotState(checkpointRoots.get(6)))
        .contains(checkpointBlocks.get(6).getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_lateCoarseAnchorKeepsParentsOfLaterNodes(final DatabaseContext context)
      throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // Every slot has a block except the first slot of epoch 16, a level 16 epoch, whose checkpoint
    // block is the block at slot 127
    chainBuilder.generateBlocksUpToSlot(127);
    chainBuilder.generateBlockAtSlot(129);
    chainBuilder.generateBlocksUpToSlot(152);
    final List<SignedBlockAndState> checkpointBlocks =
        IntStream.rangeClosed(0, 19)
            .mapToObj(chainBuilder::getLatestBlockAndStateAtEpochBoundary)
            .toList();
    final List<Bytes32> checkpointRoots =
        checkpointBlocks.stream().map(SignedBlockAndState::getRoot).toList();
    final Bytes32 anchor16 = checkpointRoots.get(16);
    assertThat(checkpointBlocks.get(16).getSlot()).isEqualTo(UInt64.valueOf(127));

    // Nodes for epochs 1 to 15
    addBlocks(chainBuilder.streamBlocksAndStates(1, 127).toList());
    justifyAndFinalizeEpoch(UInt64.valueOf(2), checkpointBlocks.get(2));
    // The node for epoch 16 is skipped, so the node for epoch 17 diffs against epoch 15
    addBlocks(chainBuilder.streamBlocksAndStates(129, 152).toList());
    assertThat(dao().getStateDiffNodeMeta(anchor16)).isEmpty();
    assertThat(stateDiffNode(checkpointRoots.get(17)).parentNodeRoot())
        .isEqualTo(checkpointRoots.get(15));

    justifyAndFinalizeEpoch(UInt64.valueOf(16), checkpointBlocks.get(16));

    // The late anchor node is at the finest level whatever its epoch, so it keeps node 15
    assertThat(stateDiffNodeCount("anchor_created_late")).isEqualTo(1);
    final StateDiffNodeMeta lateNode = stateDiffNode(anchor16);
    assertThat(lateNode.snapshot()).isFalse();
    assertThat(lateNode.level()).isEqualTo(3);
    assertThat(lateNode.parentNodeRoot()).isEqualTo(checkpointRoots.get(15));
    assertThat(storedStateDiffNodeRoots()).contains(checkpointRoots.get(15));
    assertThat(database.getHotState(checkpointRoots.get(17)))
        .contains(checkpointBlocks.get(17).getState());
    assertStateDiffsVerify();

    // The next finalizations load every chain they need
    justifyAndFinalizeEpoch(UInt64.valueOf(17), checkpointBlocks.get(17));
    justifyAndFinalizeEpoch(UInt64.valueOf(18), checkpointBlocks.get(18));

    final Set<Bytes32> expected =
        new HashSet<>(stateDiffReconstructionChain(checkpointRoots.get(18)));
    expected.add(checkpointRoots.get(19));
    assertThat(storedStateDiffNodeRoots()).isEqualTo(expected).doesNotContain(anchor16);
    for (int epoch = 17; epoch <= 19; epoch++) {
      assertThat(database.getHotState(checkpointRoots.get(epoch)))
          .contains(checkpointBlocks.get(epoch).getState());
    }
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_pruneKeepsExactlyTheChainsOfTheAnchorAndTheHotNodes(
      final DatabaseContext context) throws IOException {
    keepsExactlyTheChainsOfTheAnchorAndTheHotNodes(context, StateStorageMode.PRUNE);
  }

  @TestTemplate
  public void stateDiffs_minimalKeepsExactlyTheChainsOfTheAnchorAndTheHotNodes(
      final DatabaseContext context) throws IOException {
    keepsExactlyTheChainsOfTheAnchorAndTheHotNodes(context, StateStorageMode.MINIMAL);
  }

  private void keepsExactlyTheChainsOfTheAnchorAndTheHotNodes(
      final DatabaseContext context, final StateStorageMode mode) throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        mode,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // Every slot has a block except the first slot of epoch 5, whose checkpoint block is the block
    // at slot 39. A fork leaves the chain after slot 43 with a block at slot 50, in epoch 6: the
    // store writes a node for the canonical block at slot 43 serving epoch 6
    chainBuilder.generateBlocksUpToSlot(39);
    chainBuilder.generateBlockAtSlot(41);
    chainBuilder.generateBlocksUpToSlot(43);
    final ChainBuilder fork = chainBuilder.fork();
    chainBuilder.generateBlocksUpToSlot(48);
    final SignedBlockAndState forkChild = fork.generateBlockAtSlot(50);
    final Bytes32 forkParent = chainBuilder.getBlockAndStateAtSlot(43).getRoot();
    final SignedBlockAndState anchor5 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(5);
    final SignedBlockAndState anchor6 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(6);
    assertThat(anchor5.getSlot()).isEqualTo(UInt64.valueOf(39));

    addBlocks(chainBuilder.streamBlocksAndStates(1, 39).toList());
    justifyAndFinalizeEpoch(
        UInt64.valueOf(2), chainBuilder.getLatestBlockAndStateAtEpochBoundary(2));
    assertThat(storedStateDiffNodeRoots()).isEqualTo(chainsOfTheAnchorAndTheHotBlocks());
    // The fork child is imported in the transaction of its parent
    final List<SignedBlockAndState> hotBlocks =
        new ArrayList<>(chainBuilder.streamBlocksAndStates(40, 48).toList());
    hotBlocks.add(forkChild);
    addBlocks(hotBlocks);
    assertThat(dao().getStateDiffNodeMeta(forkParent)).isPresent();
    assertThat(dao().getStateDiffNodeMeta(anchor5.getRoot())).isEmpty();
    // The hot nodes are read back from the database, not from what this process wrote
    restartStorage();
    assertThat(storedStateDiffNodeRoots()).isEqualTo(chainsOfTheAnchorAndTheHotBlocks());

    // Epoch 5's anchor node is created late; the hot nodes, the fork's included, keep their chains
    justifyAndFinalizeEpoch(UInt64.valueOf(5), anchor5);

    assertThat(stateDiffNodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(chainsOfTheAnchorAndTheHotBlocks())
        .contains(anchor5.getRoot(), anchor6.getRoot(), forkParent);
    assertThat(database.getHotState(anchor6.getRoot())).contains(anchor6.getState());
    assertThat(database.getHotState(forkParent))
        .contains(chainBuilder.getBlockAndStateAtSlot(43).getState());
    assertStateDiffsVerify();

    // The fork is pruned with this finalization, and epoch 5's anchor node is on no chain left
    justifyAndFinalizeEpoch(UInt64.valueOf(6), anchor6);

    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(chainsOfTheAnchorAndTheHotBlocks())
        .isEqualTo(stateDiffReconstructionChain(anchor6.getRoot()))
        .doesNotContain(anchor5.getRoot(), forkParent);
    assertThat(database.getHotState(anchor6.getRoot())).contains(anchor6.getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_hotBlocksOfTheFinalizingUpdateKeepTheirBases(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    chainBuilder.generateBlocksUpToSlot(33);
    final SignedBlockAndState checkpoint4BlockAndState = chainBuilder.getBlockAndStateAtSlot(32);
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint2BlockAndState.getSlot().longValue())
            .toList());

    // One update imports the blocks of epochs 2 to 4, writing the nodes of epochs 3 and 4, and
    // finalizes epoch 2: the blocks are not in the stored hot block index yet
    final StoreTransaction transaction = recentChainData.startStoreTransaction();
    chainBuilder
        .streamBlocksAndStates(checkpoint2BlockAndState.getSlot().increment(), UInt64.valueOf(33))
        .forEach(
            block ->
                transaction.putBlockAndState(
                    block, List.of(), spec.calculateBlockCheckpoints(block.getState())));
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState, transaction);
    commit(transaction);

    final List<SignedBlockAndState> hotNodeBlocks =
        List.of(checkpoint3BlockAndState, checkpoint4BlockAndState);
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(chainsOfTheAnchorAndTheHotBlocks())
        .contains(checkpoint3BlockAndState.getRoot(), checkpoint4BlockAndState.getRoot());
    for (final SignedBlockAndState block : hotNodeBlocks) {
      assertThat(database.getHotState(block.getRoot())).contains(block.getState());
    }
    assertStateDiffsVerify();
    final UpdatableStore restartedStore = recreateStore();
    for (final SignedBlockAndState block : hotNodeBlocks) {
      assertThat(database.getHotState(block.getRoot())).contains(block.getState());
      assertThat(restartedStore.retrieveBlockState(block.getRoot()))
          .isCompletedWithValue(Optional.of(block.getState()));
    }
  }

  @TestTemplate
  public void stateDiffs_lateAnchorWhoseDiffBaseCannotBeRebuiltIsWrittenAsASnapshot(
      final DatabaseContext context) throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // Every slot has a block except the first slot of epoch 16, a level 16 epoch, whose checkpoint
    // block is the block at slot 127
    chainBuilder.generateBlocksUpToSlot(127);
    chainBuilder.generateBlockAtSlot(129);
    chainBuilder.generateBlocksUpToSlot(152);
    final List<SignedBlockAndState> checkpointBlocks =
        IntStream.rangeClosed(0, 19)
            .mapToObj(chainBuilder::getLatestBlockAndStateAtEpochBoundary)
            .toList();
    final List<Bytes32> checkpointRoots =
        checkpointBlocks.stream().map(SignedBlockAndState::getRoot).toList();
    final Bytes32 anchor16 = checkpointRoots.get(16);
    final Bytes32 node15 = checkpointRoots.get(15);
    assertThat(checkpointBlocks.get(16).getSlot()).isEqualTo(UInt64.valueOf(127));

    // Nodes for epochs 1 to 15
    addBlocks(chainBuilder.streamBlocksAndStates(1, 127).toList());
    justifyAndFinalizeEpoch(UInt64.valueOf(2), checkpointBlocks.get(2));
    // The node for epoch 16 is skipped, so the node for epoch 17 diffs against epoch 15
    addBlocks(chainBuilder.streamBlocksAndStates(129, 152).toList());
    assertThat(dao().getStateDiffNodeMeta(anchor16)).isEmpty();
    assertThat(stateDiffNode(checkpointRoots.get(17)).parentNodeRoot()).isEqualTo(node15);
    // The payload of node 15, the late anchor's diff base, is damaged under intact metadata: its
    // chain loads by metadata, but its state cannot be rebuilt. A restart empties the base cache
    final Bytes meta15 = dao().getStateDiffNodeMeta(node15).orElseThrow();
    final Bytes refs15 = dao().getStateDiffNodeRefs(node15).orElseThrow();
    final Bytes damagedPayload = Bytes.of(2, 2, 3);
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(node15, meta15, damagedPayload, refs15);
      updater.commit();
    }
    restartStorage();

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      justifyAndFinalizeEpoch(UInt64.valueOf(16), checkpointBlocks.get(16));
      assertThat(logCaptor.getErrorLogs())
          .filteredOn(log -> log.contains("of the finalized anchor"))
          .singleElement()
          .asString()
          .contains(anchor16.toHexString(), "writing it as a snapshot");
    }

    // The finalization commits. The late anchor is a snapshot at the level of its epoch, the level
    // a late anchor whose base fails always had
    assertThat(dao().getFinalizedCheckpoint().map(Checkpoint::getRoot)).contains(anchor16);
    assertThat(stateDiffNodeCount("anchor_created_late")).isEqualTo(1);
    final StateDiffNodeMeta anchorNode = stateDiffNode(anchor16);
    assertThat(anchorNode.snapshot()).isTrue();
    assertThat(anchorNode.level()).isEqualTo(2);
    assertThat(stateDiffReconstructionChain(anchor16)).containsExactly(anchor16);
    assertThat(database.getHotState(anchor16)).contains(checkpointBlocks.get(16).getState());
    // The damaged base is neither read again nor rewritten, and is kept for the chain of the hot
    // node of epoch 17, whose state is regenerated by replaying blocks
    assertThat(dao().getStateDiffNodeMeta(node15)).contains(meta15);
    assertThat(dao().getStateDiffNodePayload(node15)).contains(damagedPayload);
    assertThat(dao().getStateDiffNodeRefs(node15)).contains(refs15);
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(chainsOfTheAnchorAndTheHotBlocks())
        .contains(node15);
    assertThat(database.getHotState(checkpointRoots.get(17))).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_finalizingAnAnchorWhoseChainLostANodeStopsAndCommitsNothing(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
    final Bytes32 anchor2 = checkpoint2BlockAndState.getRoot();
    final Bytes32 anchor3 = checkpoint3BlockAndState.getRoot();
    final Bytes32 node1 = checkpoint1BlockAndState.getRoot();
    assertThat(stateDiffReconstructionChain(anchor2))
        .contains(node1, genesisBlockAndState.getRoot());
    assertThat(stateDiffNode(anchor3).parentNodeRoot()).isEqualTo(anchor2);

    // A node of the stored chain of the next anchor, which already has a node, is lost
    deleteStoredNodes(Set.of(node1));
    final Bytes anchor3Meta = dao().getStateDiffNodeMeta(anchor3).orElseThrow();
    final Set<Bytes32> nodes = storedStateDiffNodeRoots();
    final StorageUpdate update =
        captureStorageUpdate(
            transaction ->
                justifyAndFinalizeEpoch(
                    checkpoint3.getEpoch(), checkpoint3BlockAndState, transaction));

    // It stops each time, the same way: the anchor's node is not replaced, nothing is committed
    for (int attempt = 0; attempt < 2; attempt++) {
      assertThatThrownBy(() -> database.update(update))
          .isInstanceOf(DatabaseInconsistencyException.class)
          .hasMessageContaining(
              "Cannot finalize the state diff node of anchor "
                  + anchor3
                  + ": its chain is broken (Missing parent node "
                  + node1)
          .hasMessageContaining("its node is not replaced")
          .hasMessageContaining("verify-state-diffs")
          .hasCauseInstanceOf(DatabaseInconsistencyException.class);
      assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
      assertThat(dao().getStateDiffNodeMeta(anchor3)).contains(anchor3Meta);
      assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes);
    }

    // The stored anchor of epoch 2 lost a link too: a node start is refused, naming the way out
    assertThat(assertNodeStartRefused(StateStorageMode.PRUNE))
        .hasMessageContaining("State diff storage cannot reconstruct the finalized state")
        .hasMessageContaining("teku debug-tools db verify-state-diffs");
    // The offline tools open the database, and verify reports the loss
    openOffline(StateStorageMode.PRUNE);
    final StateDiffVerificationReport report = database.verifyStateDiffs();
    assertThat(report.hasProblems()).isTrue();
    assertThat(report.nodesWithMissingParent()).contains(anchor2);
    assertThat(report.anchorReconstructionOk()).isFalse();
  }

  @TestTemplate
  public void stateDiffs_finalizingAnAnchorWhoseMetadataCannotBeDecodedStopsAndTheDatabaseReopens(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
    final Bytes32 anchor3 = checkpoint3BlockAndState.getRoot();
    // The metadata of the next anchor's node, a hot node above the stored anchor, cannot be decoded
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(
          anchor3,
          Bytes.of(3),
          dao().getStateDiffNodePayload(anchor3).orElseThrow(),
          dao().getStateDiffNodeRefs(anchor3).orElseThrow());
      updater.commit();
    }
    final StorageUpdate update =
        captureStorageUpdate(
            transaction ->
                justifyAndFinalizeEpoch(
                    checkpoint3.getEpoch(), checkpoint3BlockAndState, transaction));
    final String failure =
        "Cannot finalize the state diff node of anchor "
            + anchor3
            + ": its chain is broken (Corrupt state diff node metadata "
            + anchor3;

    // The message names the failed check, then what the operator does next
    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(failure)
        .hasMessageContaining("Storage stops accepting updates and the node exits")
        .hasMessageContaining("does not advance")
        .hasMessageContaining(
            "The database is kept as it is for inspection, not wiped: inspect it with `teku"
                + " debug-tools db verify-state-diffs")
        .hasMessageContaining(
            "restore a backup of the data directory or sync again into a fresh data directory")
        .hasMessageNotContaining("This is an archive database");
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
    assertThat(dao().getStateDiffNodeMeta(anchor3)).contains(Bytes.of(3));

    // The database reopens on the finalized checkpoint it kept
    restartStorage();
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
    assertThat(recentChainData.getStore().getFinalizedCheckpoint()).isEqualTo(checkpoint2);
    assertThat(database.getHotState(checkpoint2BlockAndState.getRoot()))
        .contains(checkpoint2BlockAndState.getState());
    // Verify reports the damage
    final StateDiffVerificationReport report = database.verifyStateDiffs();
    assertThat(report.hasProblems()).isTrue();
    assertThat(report.corruptNodes()).extracting(CorruptNode::root).containsExactly(anchor3);
    // The same update against the unchanged damage stops the same way
    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(failure);
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
  }

  @TestTemplate
  public void stateDiffs_corruptHotNodeFallsBackToReplay(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    chainBuilder.generateBlocksUpToSlot(33);
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    final Bytes32 node2 = checkpoint2BlockAndState.getRoot();
    final Bytes32 node3 = checkpoint3BlockAndState.getRoot();
    assertThat(stateDiffNode(node3).parentNodeRoot()).isEqualTo(node2);
    // The node of checkpoint 2, above the genesis anchor, gets corrupted
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(
          node2,
          dao().getStateDiffNodeMeta(node2).orElseThrow(),
          Bytes.of(2, 2, 3),
          dao().getStateDiffNodeRefs(node2).orElseThrow());
      updater.commit();
    }

    final UpdatableStore restartedStore = recreateStore();

    assertThat(database.getHotState(node2)).isEmpty();
    assertThat(database.getHotState(node3)).isEmpty();
    // States above it are regenerated by replaying blocks from the anchor
    final SignedBlockAndState block = chainBuilder.getBlockAndStateAtSlot(20);
    assertThat(restartedStore.retrieveBlockState(block.getRoot()))
        .isCompletedWithValue(Optional.of(block.getState()));
    assertThat(restartedStore.retrieveBlockState(node3))
        .isCompletedWithValue(Optional.of(checkpoint3BlockAndState.getState()));

    // A later node whose diff base cannot be reconstructed is written as a snapshot instead
    addBlocks(chainBuilder.streamBlocksAndStates(25, 33).toList());
    final SignedBlockAndState checkpoint4BlockAndState = chainBuilder.getBlockAndStateAtSlot(32);
    final StateDiffNodeMeta node4 = stateDiffNode(checkpoint4BlockAndState.getRoot());
    assertThat(node4.snapshot()).isTrue();
    assertThat(database.getHotState(checkpoint4BlockAndState.getRoot()))
        .contains(checkpoint4BlockAndState.getState());
  }

  @TestTemplate
  public void stateDiffs_pruneFinalizationStopsOnAnUndecodableNodeOutsideTheRetainedSet(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    final Bytes32 node2 = checkpoint2BlockAndState.getRoot();
    final Bytes32 node3 = checkpoint3BlockAndState.getRoot();
    assertThat(stateDiffNode(node3).parentNodeRoot()).isEqualTo(node2);
    // The metadata of the node of checkpoint 2, a hot block above the next anchor, cannot be
    // decoded. The walks from it and from the hot node above it stop before it, so it is not
    // retained, and retention has to delete it
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(
          node2,
          Bytes.of(3),
          dao().getStateDiffNodePayload(node2).orElseThrow(),
          dao().getStateDiffNodeRefs(node2).orElseThrow());
      updater.commit();
    }
    final Set<Bytes32> nodes = storedStateDiffNodeRoots();
    final StorageUpdate update =
        captureStorageUpdate(
            transaction ->
                justifyAndFinalizeEpoch(
                    checkpoint1.getEpoch(), checkpoint1BlockAndState, transaction));

    // Its references cannot be told: the finalization stops, deleting and releasing nothing
    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(
            "Cannot delete state diff node " + node2 + ": its metadata cannot be decoded")
        .hasMessageContaining("nothing of it is released or deleted")
        .hasMessageContaining("verify-state-diffs");
    assertThat(dao().getFinalizedCheckpoint()).contains(genesisCheckpoint);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes).contains(node2, node3);
    assertThat(dao().getStateDiffNodeMeta(node2)).contains(Bytes.of(3));

    // The database reopens on the genesis anchor, and verify reports the node
    restartStorage();
    assertThat(dao().getFinalizedCheckpoint()).contains(genesisCheckpoint);
    assertThat(database.verifyStateDiffs().corruptNodes())
        .extracting(CorruptNode::root)
        .containsExactly(node2);
  }

  @TestTemplate
  public void stateDiffs_restartRecreatesStoreFromDag(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint2BlockAndState.getSlot().longValue())
            .toList());
    // The checkpoint block sits on the epoch's start slot: the store wrote its node on import, as a
    // diff against the genesis anchor, so finalization does not have to create it
    assertThat(stateDiffNode(checkpoint1BlockAndState.getRoot()).parentNodeRoot())
        .isEqualTo(genesisBlockAndState.getRoot());
    justifyAndFinalizeEpoch(checkpoint1.getEpoch(), checkpoint1BlockAndState);
    assertThat(stateDiffNodeCount("anchor_created_late")).isZero();

    final UpdatableStore result = recreateStore();

    assertThat(result.getFinalizedCheckpoint()).isEqualTo(checkpoint1);
    assertThat(result.getLatestFinalized().getState().hashTreeRoot())
        .isEqualTo(checkpoint1BlockAndState.getState().hashTreeRoot());
    assertThat(result.retrieveBlockState(checkpoint2BlockAndState.getRoot()))
        .isCompletedWithValue(Optional.of(checkpoint2BlockAndState.getState()));
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_doesNotWriteHotStatesColumn(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    final List<SignedBlockAndState> blocks =
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList();
    addBlocks(blocks);
    storeStateDiffNodesOnChain(List.of(checkpoint1BlockAndState));

    for (final SignedBlockAndState block : blocks) {
      assertThat(dao().getHotState(block.getRoot())).isEmpty();
    }
    assertThat(database.getHotState(checkpoint1BlockAndState.getRoot()))
        .contains(checkpoint1BlockAndState.getState());
  }

  @TestTemplate
  public void stateDiffs_everyBlockStateRegeneratesAfterRestart(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    // The canonical chain fills every slot through epoch 4; a fork leaves it after slot 12 and
    // skips slots, so its epoch crossings happen on different blocks
    chainBuilder.generateBlocksUpToSlot(12);
    final ChainBuilder fork = chainBuilder.fork();
    chainBuilder.generateBlocksUpToSlot(34);
    final List<SignedBlockAndState> forkBlocks =
        List.of(
            fork.generateBlockAtSlot(14),
            fork.generateBlockAtSlot(17),
            fork.generateBlockAtSlot(26),
            fork.generateBlockAtSlot(33));
    final List<SignedBlockAndState> blocks =
        new ArrayList<>(chainBuilder.streamBlocksAndStates(1, 34).toList());
    blocks.addAll(forkBlocks);
    blocks.sort(Comparator.comparing(SignedBlockAndState::getSlot));

    // Imported one block per transaction, as the node does, so every node goes through the store
    blocks.forEach(block -> addBlocks(block));
    // Finalizing moves the anchor, so later ancestor lists end at the new anchor. The anchor, on
    // the start slot of epoch 1, already has its node: finalization does not create it late
    final SignedBlockAndState anchor = chainBuilder.getLatestBlockAndStateAtEpochBoundary(1);
    assertThat(dao().getStateDiffNodeMeta(anchor.getRoot())).isPresent();
    justifyAndFinalizeEpoch(ONE, anchor);
    assertThat(stateDiffNodeCount("anchor_created_late")).isZero();
    final List<SignedBlockAndState> blocksAfterFinalization =
        chainBuilder.generateBlocksUpToSlot(42);
    blocksAfterFinalization.forEach(block -> addBlocks(block));

    // A node for the checkpoint block of every epoch on both branches, none in the legacy column:
    // on the canonical chain the blocks on epoch start slots, on the fork, which skips those
    // slots, the parents of the first blocks of its epochs
    final List<SignedBlockAndState> checkpointBlocks =
        List.of(
            chainBuilder.getBlockAndStateAtSlot(16),
            chainBuilder.getBlockAndStateAtSlot(24),
            chainBuilder.getBlockAndStateAtSlot(32),
            chainBuilder.getBlockAndStateAtSlot(40),
            forkBlocks.get(0),
            forkBlocks.get(1),
            forkBlocks.get(2));
    for (final SignedBlockAndState checkpointBlock : checkpointBlocks) {
      assertThat(dao().getStateDiffNodeMeta(checkpointBlock.getRoot()))
          .describedAs("node of checkpoint block at slot %s", checkpointBlock.getSlot())
          .isPresent();
      assertThat(database.getHotState(checkpointBlock.getRoot()))
          .contains(checkpointBlock.getState());
    }
    final List<SignedBlockAndState> hotBlocks =
        Stream.concat(
                Stream.concat(blocks.stream(), blocksAfterFinalization.stream())
                    .filter(block -> block.getSlot().isGreaterThan(anchor.getSlot())),
                Stream.of(anchor))
            .toList();
    for (final SignedBlockAndState block : hotBlocks) {
      assertThat(dao().getHotState(block.getRoot())).isEmpty();
    }
    final StateDiffVerificationReport report = assertStateDiffsVerify();
    assertThat(report.anchorRoot()).contains(anchor.getRoot());

    final UpdatableStore restartedStore = recreateStore();

    assertThat(restartedStore.getLatestFinalized().getRoot()).isEqualTo(anchor.getRoot());
    for (final SignedBlockAndState block : hotBlocks) {
      assertThat(restartedStore.retrieveBlockState(block.getRoot()))
          .describedAs("state of block at slot %s", block.getSlot())
          .isCompletedWithValue(Optional.of(block.getState()));
    }
  }

  @TestTemplate
  public void stateDiffs_anchorAfterEmptyFirstSlotReconstructs(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    // The first slot of epoch 1 is empty: its checkpoint block is the block at slot 7
    chainBuilder.generateBlocksUpToSlot(7);
    chainBuilder.generateBlockAtSlot(9);
    chainBuilder.generateBlocksUpToSlot(20);
    chainBuilder.streamBlocksAndStates(1, 20).forEach(block -> addBlocks(block));
    final SignedBlockAndState anchor = chainBuilder.getLatestBlockAndStateAtEpochBoundary(1);
    assertThat(anchor.getSlot()).isEqualTo(UInt64.valueOf(7));

    justifyAndFinalizeEpoch(ONE, anchor);

    // The store wrote the anchor's node on import, so finalization did not have to create it
    assertThat(stateDiffNodeCount("anchor_created_late")).isZero();
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    assertStateDiffsVerify();
    final UpdatableStore restartedStore = recreateStore();
    assertThat(restartedStore.getLatestFinalized().getState()).isEqualTo(anchor.getState());
    final SignedBlockAndState head = chainBuilder.getBlockAndStateAtSlot(20);
    assertThat(restartedStore.retrieveBlockState(head.getRoot()))
        .isCompletedWithValue(Optional.of(head.getState()));
  }

  @TestTemplate
  public void stateDiffs_supernodeRefCountsBatchReadMatchesSingleReads(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    storeStateDiffNodesOnChain(
        List.of(checkpoint1BlockAndState, checkpoint2BlockAndState, checkpoint3BlockAndState));
    final List<Bytes32> hashes = new ArrayList<>();
    try (final Stream<ColumnEntry<Bytes32, UInt64>> counts =
        dao().streamStateSupernodeRefCounts()) {
      counts.forEach(entry -> hashes.add(entry.getKey()));
    }
    assertThat(hashes).isNotEmpty();
    hashes.add(dataStructureUtil.randomBytes32());

    final Map<Bytes32, UInt64> singleReads = new HashMap<>();
    hashes.forEach(
        hash -> dao().getStateSupernodeRefCount(hash).ifPresent(c -> singleReads.put(hash, c)));
    assertThat(singleReads).hasSize(hashes.size() - 1);
    assertThat(dao().getStateSupernodeRefCounts(hashes)).isEqualTo(singleReads);
  }

  @TestTemplate
  public void stateDiffs_readBySlotAnswersFromTheFloorEntryAndNothingBelowTheFirst(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    final SignedBlockAndState node12 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(12);
    final SignedBlockAndState node14 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(14);
    indexFinalizedNodes(anchor, node12, node14);
    // Nodes, payloads, reference lists and supernodes are stored around the index. On LevelDB every
    // column shares one key space, and the reference lists sort just below the index: a floor
    // lookup below the first index key must not answer with one of them
    try (final Stream<ColumnEntry<Bytes32, Bytes>> refs = dao().streamStateDiffNodeRefs()) {
      assertThat(refs).isNotEmpty();
    }
    try (final Stream<ColumnEntry<Bytes32, Bytes>> payloads = dao().streamStateDiffNodePayloads()) {
      assertThat(payloads).isNotEmpty();
    }

    assertReadBySlotAnswers(anchor.getSlot(), node12.getSlot().minus(ONE), anchor);
    assertReadBySlotAnswers(node12.getSlot(), node14.getSlot().minus(ONE), node12);
    assertReadBySlotAnswers(node14.getSlot(), node14.getSlot(), node14);
    // Above the last entry, its state
    assertReadBySlotAnswers(node14.getSlot().increment(), node14.getSlot().plus(12), node14);
    assertThat(database.getLatestAvailableFinalizedState(anchor.getSlot().minus(ONE))).isEmpty();
    assertThat(database.getLatestAvailableFinalizedState(ZERO)).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_readBySlotAboveTheAnchorReturnsTheAnchorsState(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    // As an archive start leaves it: the anchor's entry and nothing else, with hot nodes above it
    indexFinalizedNodes(anchor);
    final SignedBlockAndState head = chainBuilder.getLatestBlockAndState();
    assertThat(
            dao()
                .getStateDiffNodeMeta(
                    chainBuilder.getLatestBlockAndStateAtEpochBoundary(14).getRoot()))
        .isPresent();

    // The caller replays the blocks above the anchor from its state
    assertReadBySlotAnswers(anchor.getSlot(), anchor.getSlot().plus(9), anchor);
    assertReadBySlotAnswers(head.getSlot(), head.getSlot(), anchor);
    assertReadBySlotAnswers(head.getSlot().plus(1000), head.getSlot().plus(1000), anchor);
  }

  @TestTemplate
  public void stateDiffs_readBySlotFailsWhenItsEntrysNodeIsMissingAndUsesNoEarlierEntry(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    final SignedBlockAndState node12 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(12);
    indexFinalizedNodes(anchor, node12);
    deleteStoredNodes(Set.of(node12.getRoot()));

    // The anchor's entry below would answer, with a longer replay: the read fails instead
    long failures = verificationFailures();
    for (final UInt64 slot : List.of(node12.getSlot(), node12.getSlot().plus(3))) {
      assertThatThrownBy(() -> database.getLatestAvailableFinalizedState(slot))
          .isInstanceOf(StateDiffVerificationException.class)
          .hasMessageContaining("slot " + node12.getSlot())
          .hasMessageContaining(node12.getRoot().toHexString());
      // A failure kept under an unmoved checkpoint is counted once
      assertThat(verificationFailures()).isEqualTo(++failures);
    }
    assertReadBySlotAnswers(anchor.getSlot(), node12.getSlot().minus(ONE), anchor);
    assertThat(verificationFailures()).isEqualTo(failures);
  }

  @TestTemplate
  public void stateDiffs_readBySlotFailsWhenItsEntrysChainCannotBeRebuilt(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    final SignedBlockAndState node12 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(12);
    final SignedBlockAndState node14 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(14);
    indexFinalizedNodes(anchor, node12, node14);
    // A link of node 14's chain below it, and above node 12, is lost
    final Bytes32 lostLink = stateDiffNode(node14.getRoot()).parentNodeRoot();
    assertThat(lostLink).isNotIn(anchor.getRoot(), node12.getRoot());
    assertThat(stateDiffReconstructionChain(node12.getRoot())).doesNotContain(lostLink);
    deleteStoredNodes(Set.of(lostLink));
    final long failures = verificationFailures();

    // The entry's node is there, its chain is not: no earlier entry answers instead
    assertThatThrownBy(() -> database.getLatestAvailableFinalizedState(node14.getSlot()))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("slot " + node14.getSlot())
        .hasMessageContaining(node14.getRoot().toHexString())
        .hasMessageContaining(lostLink.toHexString());
    assertThat(verificationFailures()).isEqualTo(failures + 1);
    assertReadBySlotAnswers(node12.getSlot(), node14.getSlot().minus(ONE), node12);
    assertThat(verificationFailures()).isEqualTo(failures + 1);
  }

  @TestTemplate
  public void stateDiffs_readBySlotFailsWhenTheEntryNamesANodeAtAnotherSlot(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    final SignedBlockAndState node12 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(12);
    indexFinalizedNodes(anchor, node12);
    // An entry at the start slot of epoch 11 names the sound node of epoch 12
    final UInt64 brokenEntrySlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(11));
    assertThat(brokenEntrySlot).isGreaterThan(anchor.getSlot()).isLessThan(node12.getSlot());
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffFinalizedNodeBySlot(brokenEntrySlot, node12.getRoot());
      updater.commit();
    }

    // Its state root is sound, so only the slot check stops the later state from being served
    for (UInt64 slot = brokenEntrySlot;
        slot.isLessThan(node12.getSlot());
        slot = slot.increment()) {
      final UInt64 requestedSlot = slot;
      assertThatThrownBy(() -> database.getLatestAvailableFinalizedState(requestedSlot))
          .isInstanceOf(StateDiffVerificationException.class)
          .hasMessageContaining("slot " + brokenEntrySlot)
          .hasMessageContaining(node12.getRoot().toHexString());
    }
    assertReadBySlotAnswers(anchor.getSlot(), brokenEntrySlot.minus(ONE), anchor);
    assertReadBySlotAnswers(node12.getSlot(), node12.getSlot(), node12);
  }

  @TestTemplate
  public void stateDiffs_hotStateWithAHoleAnswersNoStateAndTheFinalizedRootRaises(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
    final Bytes32 anchor2 = checkpoint2BlockAndState.getRoot();
    final Bytes32 hot3 = checkpoint3BlockAndState.getRoot();
    final Bytes32 node1 = checkpoint1BlockAndState.getRoot();
    assertThat(stateDiffReconstructionChain(anchor2)).contains(node1);
    assertThat(stateDiffNode(hot3).parentNodeRoot()).isEqualTo(anchor2);

    // A node of the anchor's chain, which the hot node's chain passes through too, is lost
    deleteStoredNodes(Set.of(node1));
    // Read with nothing cached, as after a restart: a cached base would hide the hole
    final StubMetricsSystem readerMetrics = new StubMetricsSystem();
    final StateDiffHotStateStorage storage = uncachedStorage(dao(), readerMetrics);

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      // The hot state is regenerated by its caller from an earlier state: the failure is counted
      // and logged once
      assertThat(storage.getHotState(hot3)).isEmpty();
      assertThat(verificationFailures(readerMetrics)).isEqualTo(1);
      assertThat(logCaptor.getErrorLogs()).singleElement().asString().contains(hot3.toHexString());
      // The finalized state has no fallback: the failure is counted once, and raised
      assertThatThrownBy(() -> storage.getHotState(anchor2))
          .isInstanceOf(StateDiffVerificationException.class)
          .hasMessageContaining(node1.toHexString());
      assertThat(verificationFailures(readerMetrics)).isEqualTo(2);
      assertThat(logCaptor.getErrorLogs()).hasSize(1);
    }
  }

  @TestTemplate
  public void stateDiffs_hotStateOfTheFinalizedRootWithoutANodeRaisesAndAHotRootAnswersNoState(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    justifyAndFinalizeEpoch(checkpoint1.getEpoch(), checkpoint1BlockAndState);
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
    final Bytes32 anchor2 = checkpoint2BlockAndState.getRoot();
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
    assertThat(database.getHotState(anchor2)).contains(checkpoint2BlockAndState.getState());
    // A hot block between two checkpoint blocks: the store wrote no node for it
    final Bytes32 hotWithoutNode =
        chainBuilder.getBlockAndStateAtSlot(checkpoint2BlockAndState.getSlot().plus(ONE)).getRoot();
    assertThat(dao().getStateDiffNodeMeta(hotWithoutNode)).isEmpty();

    // The three values of the finalized anchor's node are lost
    deleteStoredNodes(Set.of(anchor2));
    final long failures = verificationFailures();

    // The finalized state has no fallback: raised and counted, never answered as no state. It is
    // the failure of a query, not a confirmed inconsistency found by a write
    assertThatThrownBy(() -> database.getHotState(anchor2))
        .isExactlyInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(anchor2.toHexString());
    assertThat(verificationFailures()).isEqualTo(failures + 1);
    // A hot root without a node answers no state, its caller replaying blocks, uncounted
    assertThat(database.getHotState(hotWithoutNode)).isEmpty();
    assertThat(verificationFailures()).isEqualTo(failures + 1);

    // The query stopped nothing: the next update is written
    final SignedBlockAndState nextBlock =
        chainBuilder.generateBlockAtSlot(chainBuilder.getLatestSlot().increment());
    final StorageUpdate update =
        captureStorageUpdate(
            transaction ->
                transaction.putBlockAndState(
                    nextBlock, List.of(), spec.calculateBlockCheckpoints(nextBlock.getState())));
    database.update(update);
    assertThat(database.getHotBlock(nextBlock.getRoot())).contains(nextBlock.getBlock());
  }

  @TestTemplate
  public void stateDiffs_readOfTheAnchorAcrossTheFinalizationThatDeletesItAnswersAsAReadAfterIt(
      final DatabaseContext context) throws IOException {
    // The anchor of epoch 5 is created late and the node of epoch 6 does not chain through it, so
    // finalizing epoch 6 deletes it (see stateDiffs_finalizingTwiceKeepsOnlyAnchorChainAndHotNodes)
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    chainBuilder.generateBlocksUpToSlot(39);
    chainBuilder.generateBlockAtSlot(41);
    chainBuilder.generateBlocksUpToSlot(48);
    final SignedBlockAndState checkpoint5 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(5);
    final SignedBlockAndState checkpoint6 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(6);
    addBlocks(chainBuilder.streamBlocksAndStates(1, 39).toList());
    finalizeCheckpointOfEpoch(2);
    addBlocks(chainBuilder.streamBlocksAndStates(40, 48).toList());
    finalizeCheckpointOfEpoch(5);
    final Bytes32 anchor5 = checkpoint5.getRoot();
    assertThat(stateDiffReconstructionChain(checkpoint6.getRoot())).doesNotContain(anchor5);
    assertThat(database.getHotState(anchor5)).contains(checkpoint5.getState());

    // The finalization of epoch 6 commits once the read has the anchor's metadata, and before it
    // reads the anchor's payload: the read of the anchor's chain finds a hole
    final KvStoreCombinedDao readerDao = spy(dao());
    final AtomicBoolean finalized = new AtomicBoolean();
    doAnswer(
            invocation -> {
              final Object stored = invocation.callRealMethod();
              if (finalized.compareAndSet(false, true)) {
                finalizeCheckpointOfEpoch(6);
              }
              return stored;
            })
        .when(readerDao)
        .getStateDiffNodeMeta(anchor5);

    final StubMetricsSystem readerMetrics = new StubMetricsSystem();
    final Optional<BeaconState> state;
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      state = uncachedStorage(readerDao, readerMetrics).getHotState(anchor5);
      // The first attempt's failure is dropped with it: neither logged nor counted
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    assertThat(finalized).isTrue();
    assertThat(verificationFailures(readerMetrics)).isZero();
    assertThat(dao().getStateDiffNodeMeta(anchor5)).isEmpty();
    assertThat(state).isEqualTo(database.getHotState(anchor5)).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_readOfTheAnchorThatFindsNoNodeAcrossTheFinalizationThatMovesItIsReadAgain(
      final DatabaseContext context) throws IOException {
    // The anchor of epoch 5 is created late and the node of epoch 6 does not chain through it, so
    // finalizing epoch 6 deletes it (see stateDiffs_finalizingTwiceKeepsOnlyAnchorChainAndHotNodes)
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    chainBuilder.generateBlocksUpToSlot(39);
    chainBuilder.generateBlockAtSlot(41);
    chainBuilder.generateBlocksUpToSlot(48);
    final SignedBlockAndState checkpoint5 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(5);
    final SignedBlockAndState checkpoint6 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(6);
    addBlocks(chainBuilder.streamBlocksAndStates(1, 39).toList());
    finalizeCheckpointOfEpoch(2);
    addBlocks(chainBuilder.streamBlocksAndStates(40, 48).toList());
    finalizeCheckpointOfEpoch(5);
    final Bytes32 anchor5 = checkpoint5.getRoot();
    assertThat(stateDiffReconstructionChain(checkpoint6.getRoot())).doesNotContain(anchor5);
    assertThat(database.getHotState(anchor5)).contains(checkpoint5.getState());

    // The finalization of epoch 6 commits right after the read's first look at the finalized
    // checkpoint: the first attempt reads the root as the anchor and finds no node for it
    final KvStoreCombinedDao readerDao = spy(dao());
    final AtomicInteger looks = new AtomicInteger();
    doAnswer(
            invocation -> {
              final Object checkpoint = invocation.callRealMethod();
              if (looks.incrementAndGet() == 1) {
                finalizeCheckpointOfEpoch(6);
                assertThat(dao().getStateDiffNodeMeta(anchor5)).isEmpty();
              }
              return checkpoint;
            })
        .when(readerDao)
        .getFinalizedCheckpoint();

    final StubMetricsSystem readerMetrics = new StubMetricsSystem();
    final Optional<BeaconState> state;
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      state = uncachedStorage(readerDao, readerMetrics).getHotState(anchor5);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    // Two looks around each of two attempts: the second reads the root as a hot root, no longer
    // the anchor, and its answer is kept; the first attempt's failure is dropped, uncounted
    assertThat(looks).hasValue(4);
    assertThat(dao().getFinalizedCheckpoint().map(Checkpoint::getRoot))
        .contains(checkpoint6.getRoot());
    assertThat(verificationFailures(readerMetrics)).isZero();
    assertThat(state).isEqualTo(database.getHotState(anchor5)).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_readOfAHotStateAcrossTheFinalizationThatMakesItTheAnchorAnswersItsState(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    final Bytes32 hot2 = checkpoint2BlockAndState.getRoot();
    assertThat(dao().getFinalizedCheckpoint().orElseThrow().getRoot())
        .isEqualTo(genesisBlockAndState.getRoot());

    // The finalization that makes the hot block the anchor commits after the read's first attempt,
    // before the read looks at the finalized checkpoint again: the second attempt reads it as the
    // anchor
    final KvStoreCombinedDao readerDao = spy(dao());
    final AtomicInteger looks = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (looks.incrementAndGet() == 2) {
                justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
              }
              return invocation.callRealMethod();
            })
        .when(readerDao)
        .getFinalizedCheckpoint();
    final StubMetricsSystem readerMetrics = new StubMetricsSystem();

    final Optional<BeaconState> state = uncachedStorage(readerDao, readerMetrics).getHotState(hot2);

    // Two looks around each of two attempts
    assertThat(looks).hasValue(4);
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint2);
    assertThat(state.map(BeaconState::hashTreeRoot))
        .contains(checkpoint2BlockAndState.getState().hashTreeRoot());
    assertThat(verificationFailures(readerMetrics)).isZero();
  }

  @TestTemplate
  public void stateDiffs_readOfAForkStateAcrossTheFinalizationThatPrunesItAnswersNoState(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    final ChainBuilder fork = chainBuilder.fork();
    generateCheckpoints();
    // A fork built on genesis crossing into epoch 1: the store writes a node for its block 6
    final SignedBlockAndState forkCheckpointBlock = fork.generateBlockAtSlot(6);
    final SignedBlockAndState forkBlock = fork.generateBlockAtSlot(9);
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    addBlocks(forkCheckpointBlock, forkBlock);
    final Bytes32 forkRoot = forkCheckpointBlock.getRoot();
    assertThat(database.getHotState(forkRoot)).contains(forkCheckpointBlock.getState());

    // The finalization that prunes the fork commits after the read has rebuilt the fork's state,
    // before the read looks at the finalized checkpoint again
    final KvStoreCombinedDao readerDao = spy(dao());
    final AtomicInteger looks = new AtomicInteger();
    final AtomicBoolean finalized = new AtomicBoolean();
    doAnswer(
            invocation -> {
              if (looks.incrementAndGet() == 2) {
                justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
                finalized.set(true);
              }
              return invocation.callRealMethod();
            })
        .when(readerDao)
        .getFinalizedCheckpoint();

    final StubMetricsSystem readerMetrics = new StubMetricsSystem();
    final Optional<BeaconState> state;
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      state = uncachedStorage(readerDao, readerMetrics).getHotState(forkRoot);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    assertThat(finalized).isTrue();
    assertThat(verificationFailures(readerMetrics)).isZero();
    assertThat(dao().getStateDiffNodeMeta(forkRoot)).isEmpty();
    // Never the state of an orphaned fork block
    assertThat(state).isEqualTo(database.getHotState(forkRoot)).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_readBySlotRepeatsAnEmptyLookupAcrossTheFinalizationThatIndexesTheSlot(
      final DatabaseContext context) throws IOException {
    initializeArchiveFromCheckpointAnchorAtEpoch10(context);
    final SignedBlockAndState node12 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(12);
    // The index is empty, so the read's first lookup finds no entry
    final List<UInt64> indexedSlots;
    try (final Stream<ColumnEntry<UInt64, Bytes32>> entries =
        dao().streamStateDiffFinalizedNodesBySlot()) {
      indexedSlots = entries.map(ColumnEntry::getKey).toList();
    }
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      indexedSlots.forEach(updater::deleteStateDiffFinalizedNodeBySlot);
      updater.commit();
    }
    assertThat(database.getLatestAvailableFinalizedState(node12.getSlot())).isEmpty();

    // The finalization of epoch 14, which indexes the node of epoch 12, commits right after the
    // read's first lookup
    final KvStoreCombinedDao readerDao = spy(dao());
    final AtomicBoolean finalized = new AtomicBoolean();
    doAnswer(
            invocation -> {
              final Object entry = invocation.callRealMethod();
              if (finalized.compareAndSet(false, true)) {
                finalizeCheckpointOfEpoch(14);
              }
              return entry;
            })
        .when(readerDao)
        .getStateDiffFinalizedNodeAtOrBefore(node12.getSlot());

    final Optional<BeaconState> state =
        uncachedStorage(readerDao).getLatestAvailableFinalizedState(node12.getSlot());

    assertThat(finalized).isTrue();
    assertThat(state.map(BeaconState::hashTreeRoot)).contains(node12.getState().hashTreeRoot());
  }

  @TestTemplate
  public void stateDiffs_archiveServesFinalizedStatesFromDagWithoutLegacyStates(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    // The first slot of epoch 2 is empty: its checkpoint block is the block at slot 15
    chainBuilder.generateBlocksUpToSlot(15);
    chainBuilder.generateBlockAtSlot(17);
    chainBuilder.generateBlocksUpToSlot(40);
    chainBuilder.streamBlocksAndStates(1, 40).forEach(block -> addBlocks(block));

    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(4);

    // The DAG holds the finalized states: none is written to the legacy finalized state storage
    try (final Stream<UInt64> slots = database.streamFinalizedStateSlots(ZERO, anchor.getSlot())) {
      assertThat(slots).isEmpty();
    }
    // History starts at the genesis anchor
    assertThat(earliestAvailableFinalizedStateSlot()).contains(ZERO);
    assertFinalizedStatesServedFromDag(ZERO, anchor.getSlot());
    // Without any state in memory
    restartStorage();
    assertFinalizedStatesServedFromDag(ZERO, anchor.getSlot());
  }

  @TestTemplate
  public void stateDiffs_archiveIndexesEveryNodeAfterLongNonFinality(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    // 70 epochs without finality: more blocks than one finalized transaction takes, and several
    // times the slots a state's state roots vector covers. Slots 100 to 102 and the first slot of
    // epoch 25 are empty
    chainBuilder.generateBlocksUpToSlot(99);
    chainBuilder.generateBlockAtSlot(103);
    chainBuilder.generateBlocksUpToSlot(199);
    chainBuilder.generateBlockAtSlot(201);
    chainBuilder.generateBlocksUpToSlot(566);
    chainBuilder.streamBlocksAndStates(1, 566).forEach(block -> addBlocks(block));

    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(70);

    // The node of every finalized checkpoint block, by the slot of its state
    final Map<UInt64, Bytes32> expectedEntries = new TreeMap<>();
    for (int epoch = 0; epoch <= 70; epoch++) {
      final SignedBlockAndState checkpointBlock =
          chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch);
      expectedEntries.put(checkpointBlock.getSlot(), checkpointBlock.getRoot());
    }
    assertThat(indexEntries()).containsExactlyElementsOf(expectedEntries.entrySet());
    assertStateRootsIndexed(anchor.getSlot());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveIndexesTheStateRootsBeforeALongStretchWithoutBlocks(
      final DatabaseContext context) throws IOException {
    // No state cache: the finalization reads the stored states it indexes state roots from
    createStorageSystem(
        context,
        StateStorageMode.ARCHIVE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // A state roots vector covers 64 slots. The state at slot 43 is left out as not due, and the
    // next stored state, of the first block of epoch 9 at slot 72, no longer holds the roots of
    // the first slots
    chainBuilder.generateBlocksUpToSlot(43);
    chainBuilder.generateBlockAtSlot(70);
    chainBuilder.generateBlocksUpToSlot(96);
    addBlocks(chainBuilder.streamBlocksAndStates(1, 96).toList());

    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(10);

    assertStateRootsIndexed(anchor.getSlot());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveIndexesEveryFinalizedNodeAndServesThemBySlot(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    final ChainBuilder fork = chainBuilder.fork();
    generateCheckpoints();
    // A fork built on genesis crossing into epoch 1: the store writes a node for its block 6
    final SignedBlockAndState forkCheckpointBlock = fork.generateBlockAtSlot(6);
    final SignedBlockAndState forkBlock = fork.generateBlockAtSlot(9);
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    addBlocks(forkCheckpointBlock, forkBlock);
    final Bytes32 forkRoot = forkCheckpointBlock.getRoot();
    assertThat(dao().getStateDiffNodeMeta(forkRoot)).isPresent();

    // The finalization prunes the fork: a sound one logs no error
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    assertThat(dao().getStateDiffNodeMeta(forkRoot)).isEmpty();
    final Map<UInt64, Bytes32> expectedEntries = new TreeMap<>();
    for (final SignedBlockAndState canonical :
        List.of(genesisBlockAndState, checkpoint1BlockAndState, checkpoint2BlockAndState)) {
      final StateDiffNodeMeta node = stateDiffNode(canonical.getRoot());
      assertThat(node.stateSlot()).isEqualTo(canonical.getSlot());
      expectedEntries.put(node.stateSlot(), canonical.getRoot());
    }
    assertThat(indexEntries()).containsExactlyElementsOf(expectedEntries.entrySet());
    // The hot node above the anchor has no entry yet
    assertThat(dao().getStateDiffNodeMeta(checkpoint3BlockAndState.getRoot())).isPresent();
    assertFinalizedStatesServedFromDag(ZERO, checkpoint2BlockAndState.getSlot());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveReadBySlotAcrossASkippedNodeAnswersTheEntryBelowIt(
      final DatabaseContext context) throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        StateStorageMode.ARCHIVE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // The first slot of epoch 5 is empty, and its first block is imported in another transaction
    // than the block before it: the node of epoch 5 is skipped
    chainBuilder.generateBlocksUpToSlot(39);
    chainBuilder.generateBlockAtSlot(41);
    chainBuilder.generateBlocksUpToSlot(56);
    addBlocks(chainBuilder.streamBlocksAndStates(1, 39).toList());
    addBlocks(chainBuilder.streamBlocksAndStates(40, 56).toList());
    final SignedBlockAndState checkpoint4 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(4);
    final SignedBlockAndState checkpoint5 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(5);
    assertThat(checkpoint5.getSlot()).isEqualTo(UInt64.valueOf(39));
    assertThat(dao().getStateDiffNodeMeta(checkpoint5.getRoot())).isEmpty();

    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(6);

    // Only an anchor's node is created late
    assertThat(dao().getStateDiffNodeMeta(checkpoint5.getRoot())).isEmpty();
    assertThat(indexEntries())
        .extracting(Map.Entry::getKey)
        .contains(checkpoint4.getSlot(), anchor.getSlot())
        .doesNotContain(checkpoint5.getSlot());
    // From the entry below the skipped node up to the entry above it, the entry below answers
    assertReadBySlotAnswers(checkpoint4.getSlot(), anchor.getSlot().minus(ONE), checkpoint4);
    assertReadBySlotAnswers(anchor.getSlot(), anchor.getSlot(), anchor);
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveIsRefusedInPruneAndMinimalModeUntilPruned(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState archiveAnchor = finalizeArchiveAtEpoch36(context);
    final Set<Bytes32> archiveNodes = storedStateDiffNodeRoots();

    // Prune and minimal mode keep the anchor's chain and would never delete the archive's nodes
    for (final StateStorageMode mode : List.of(StateStorageMode.PRUNE, StateStorageMode.MINIMAL)) {
      assertThatThrownBy(() -> restartStorage(mode))
          .isInstanceOfSatisfying(
              DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
          .hasMessageContaining("(from slot 0)")
          .hasMessageContaining(mode + " mode")
          .hasMessageContaining("debug-tools db prune-state-diffs");
    }

    // A refused open changes nothing: the archive opens again and serves its history
    restartStorage(StateStorageMode.ARCHIVE);
    assertThat(earliestAvailableFinalizedStateSlot()).contains(ZERO);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(archiveNodes);
    assertFinalizedStatesServedFromDag(
        spec.computeStartSlotAtEpoch(UInt64.valueOf(30)), archiveAnchor.getSlot());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsLeavesOnlyTheRetainedChains(final DatabaseContext context)
      throws IOException {
    final SignedBlockAndState archiveAnchor = finalizeArchiveAtEpoch36(context);
    assertThat(storedStateDiffNodeRoots()).hasSize(41);
    // The checkpoint blocks of epochs 0 to 36
    assertThat(indexEntries()).hasSize(37);
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    openOffline(StateStorageMode.ARCHIVE);
    final StateDiffPruneReport report = database.pruneStateDiffs(progress::add);

    // The DAG holds what a database in prune mode from the start would: the anchor's chain and the
    // hot nodes above it, and an empty slot index
    assertThat(report).isEqualTo(new StateDiffPruneReport(41, 30, 37));
    assertThat(progress).last().isEqualTo(report);
    assertThat(indexEntries()).isEmpty();
    assertThat(dao().isStateDiffDraining()).isFalse();
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(pruneRetainedNodes(36, MODE_SWITCH_HEAD_EPOCH))
        .hasSize(11);
    assertStateDiffsVerify();

    restartStorage(StateStorageMode.PRUNE);
    assertStateDiffsVerify();
    assertThat(database.getHotState(archiveAnchor.getRoot())).contains(archiveAnchor.getState());
    final SignedBlockAndState anchor38 = finalizeCheckpointOfEpoch(38);
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(pruneRetainedNodes(38, MODE_SWITCH_HEAD_EPOCH));
    assertThat(database.getHotState(anchor38.getRoot())).contains(anchor38.getState());
    assertStateDiffsVerify();

    restartStorage(StateStorageMode.MINIMAL);
    assertStateDiffsVerify();
    assertThat(database.getHotState(anchor38.getRoot())).contains(anchor38.getState());
    // Past a 16-epoch boundary, where the anchor's chain leaves the finest nodes behind
    final UInt64 nextBlockSlot = chainBuilder.getLatestSlot().increment();
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(52)));
    chainBuilder.streamBlocksAndStates(nextBlockSlot).forEach(block -> addBlocks(block));
    finalizeCheckpointOfEpoch(50);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(pruneRetainedNodes(50, 52)).hasSize(8);
    assertStateDiffsVerify();

    // Nothing is left to delete, on a database that never was an archive either
    openOffline(StateStorageMode.MINIMAL);
    assertThat(database.pruneStateDiffs(__ -> {})).isEqualTo(new StateDiffPruneReport(8, 0, 0));
    assertThat(storedStateDiffNodeRoots()).isEqualTo(pruneRetainedNodes(50, 52));
    restartStorage(StateStorageMode.PRUNE);
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_interruptedPruneStateDiffsRefusesNodeStartsUntilItCompletes(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    // One block per epoch, on its start slot: 100 nodes with few blocks
    for (int epoch = 1; epoch <= 100; epoch++) {
      chainBuilder.generateBlockAtSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    }
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(98);
    assertThat(storedStateDiffNodeRoots()).hasSize(101);
    assertThat(indexEntries()).hasSize(99);
    final Set<Bytes32> retained = pruneRetainedNodes(98, 100);

    // Interrupted after its first transaction of node deletions
    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(
            () ->
                database.pruneStateDiffs(
                    __ -> {
                      throw new IllegalStateException("interrupted");
                    }))
        .hasMessage("interrupted");

    // That transaction deleted 64 nodes, and the marker stays
    assertThat(storedStateDiffNodeRoots()).containsAll(retained).hasSize(37);
    assertThat(indexEntries()).hasSize(99);
    assertThat(dao().isStateDiffDraining()).isTrue();
    // The offline tools open the database: verify reports the marker
    final StateDiffVerificationReport interrupted = database.verifyStateDiffs();
    assertThat(interrupted.draining()).isTrue();
    assertThat(interrupted.anchorReconstructionOk()).isTrue();
    // A node start is refused: in archive mode by the marker; in prune and minimal mode first by
    // the slot index, which also names the command
    assertThat(assertNodeStartRefused(StateStorageMode.ARCHIVE))
        .hasMessage(StateDiffHotStateStorage.DRAINING_MESSAGE);
    for (final StateStorageMode mode : List.of(StateStorageMode.PRUNE, StateStorageMode.MINIMAL)) {
      assertThat(assertNodeStartRefused(mode))
          .hasMessageContaining("(from slot 0)")
          .hasMessageContaining("debug-tools db prune-state-diffs");
    }

    // Run again, it is interrupted after deleting the slot index: every node start is refused by
    // the marker
    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(
            () ->
                database.pruneStateDiffs(
                    progress -> {
                      if (progress.deletedIndexEntries() > 0) {
                        throw new IllegalStateException("interrupted");
                      }
                    }))
        .hasMessage("interrupted");
    assertThat(storedStateDiffNodeRoots()).isEqualTo(retained);
    assertThat(indexEntries()).isEmpty();
    assertThat(dao().isStateDiffDraining()).isTrue();
    for (final StateStorageMode mode : StateStorageMode.values()) {
      assertThat(assertNodeStartRefused(mode))
          .hasMessage(StateDiffHotStateStorage.DRAINING_MESSAGE);
    }

    // Run again, it completes
    openOffline(StateStorageMode.PRUNE);
    assertThat(database.pruneStateDiffs(__ -> {}))
        .isEqualTo(new StateDiffPruneReport(retained.size(), 0, 0));
    assertThat(dao().isStateDiffDraining()).isFalse();
    assertThat(storedStateDiffNodeRoots()).isEqualTo(retained);
    restartStorage(StateStorageMode.PRUNE);
    assertStateDiffsVerify();
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    restartStorage(StateStorageMode.MINIMAL);
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsWritesNothingWhenANodeToDeleteIsUndecodable(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    // One block per epoch, on its start slot: 100 nodes with few blocks
    for (int epoch = 1; epoch <= 100; epoch++) {
      chainBuilder.generateBlockAtSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    }
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    finalizeCheckpointOfEpoch(98);
    final Set<Bytes32> retained = pruneRetainedNodes(98, 100);
    // The first node of the second batch of deletions cannot be decoded
    final List<Bytes32> deletable = StateDiffStorageFaults.unretainedNodesInScanOrder(database);
    assertThat(deletable).hasSize(101 - retained.size()).doesNotContainAnyElementsOf(retained);
    final Bytes32 undecodable = deletable.get(64);
    StateDiffStorageFaults.makeMetadataUndecodable(database, undecodable);
    final String failure =
        "Cannot delete state diff node " + undecodable + ": its metadata cannot be decoded";
    final Set<Bytes32> nodes = storedStateDiffNodeRoots();
    final List<Map.Entry<UInt64, Bytes32>> index = indexEntries();

    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(() -> database.pruneStateDiffs(__ -> {}))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(failure)
        .hasMessageContaining(
            "Nothing was written: a node still starts on this database with"
                + " --data-storage-mode=archive. Running prune-state-diffs again stops at the same"
                + " node.")
        .hasMessageContaining("teku debug-tools db verify-state-diffs")
        .hasMessageContaining("a backup restores its history")
        .hasMessageNotContaining("draining marker")
        .cause()
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageStartingWith(failure);

    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes);
    assertThat(indexEntries()).isEqualTo(index).isNotEmpty();
    assertThat(dao().isStateDiffDraining()).isFalse();
    // Prune and minimal mode are still refused by the slot index, and archive mode still starts
    for (final StateStorageMode mode : List.of(StateStorageMode.PRUNE, StateStorageMode.MINIMAL)) {
      assertThat(assertNodeStartRefused(mode))
          .hasMessageContaining("(from slot 0)")
          .hasMessageEndingWith(StateDiffHotStateStorage.PRUNE_STOPPED_AT_A_NODE_NOTE);
    }
    restartStorage(StateStorageMode.ARCHIVE);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes);
  }

  @TestTemplate
  public void stateDiffs_rerunOfAnInterruptedPruneStopsAtANodeDamagedSince(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    for (int epoch = 1; epoch <= 100; epoch++) {
      chainBuilder.generateBlockAtSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    }
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    finalizeCheckpointOfEpoch(98);
    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(
            () ->
                database.pruneStateDiffs(
                    __ -> {
                      throw new IllegalStateException("interrupted");
                    }))
        .hasMessage("interrupted");
    final Bytes32 undecodable =
        StateDiffStorageFaults.unretainedNodesInScanOrder(database).getLast();
    StateDiffStorageFaults.makeMetadataUndecodable(database, undecodable);
    final Set<Bytes32> remaining = storedStateDiffNodeRoots();

    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(() -> database.pruneStateDiffs(__ -> {}))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining("Cannot delete state diff node " + undecodable)
        .hasMessageContaining(
            "prune-state-diffs stopped after deleting 0 nodes in this run. The draining marker"
                + " stays set, so no node starts on this database, and running the command again"
                + " stops at the same place.")
        .hasMessageContaining(
            "The archive may be partly drained: the finalized states of the nodes that this or an"
                + " earlier run deleted are gone.");

    assertThat(storedStateDiffNodeRoots()).isEqualTo(remaining);
    assertThat(dao().isStateDiffDraining()).isTrue();
    assertThat(assertNodeStartRefused(StateStorageMode.ARCHIVE))
        .hasMessage(StateDiffHotStateStorage.DRAINING_MESSAGE)
        .hasMessageEndingWith(StateDiffHotStateStorage.PRUNE_STOPPED_AT_A_NODE_NOTE);
  }

  @TestTemplate
  public void stateDiffs_storeBuiltInArchiveModeAfterTheCommandNeedsTheCommandAgain(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    openOffline(StateStorageMode.ARCHIVE);
    assertThat(database.pruneStateDiffs(__ -> {})).isEqualTo(new StateDiffPruneReport(41, 30, 37));
    assertThat(indexEntries()).isEmpty();
    final Set<Bytes32> retained = storedStateDiffNodeRoots();

    // A node start still in archive mode builds the store: it puts the anchor's entry, and served
    // history starts there again
    restartStorage(StateStorageMode.ARCHIVE);
    assertThat(indexEntries()).containsExactly(Map.entry(anchor.getSlot(), anchor.getRoot()));
    assertThat(storedStateDiffNodeRoots()).isEqualTo(retained);
    assertStateDiffsVerify();

    // So a start in prune mode is refused again, naming the command
    assertThat(assertNodeStartRefused(StateStorageMode.PRUNE))
        .hasMessageContaining("(from slot " + anchor.getSlot() + ")")
        .hasMessageContaining("debug-tools db prune-state-diffs");

    // The refused start closed the store: the command opens it, and deletes the one entry
    openOffline(StateStorageMode.ARCHIVE);
    assertThat(database.pruneStateDiffs(__ -> {}))
        .isEqualTo(new StateDiffPruneReport(retained.size(), 0, 1));
    assertThat(indexEntries()).isEmpty();
    assertThat(dao().isStateDiffDraining()).isFalse();
    assertThat(storedStateDiffNodeRoots()).isEqualTo(retained);

    restartStorage(StateStorageMode.PRUNE);
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    assertStateDiffsVerify();
  }

  /**
   * {@code debug-tools db get-latest-finalized-state}, the one offline tool that builds the store,
   * opens the database in its recorded mode and calls {@link Database#createMemoryStore()}, which
   * runs the node start's checks: as a node start, it puts the anchor's entry on an archive whose
   * index is empty, and it is refused on a database carrying the draining marker.
   */
  @TestTemplate
  public void stateDiffs_storeBuiltByAnOfflineToolAfterTheCommandNeedsTheCommandAgain(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    openOffline(StateStorageMode.ARCHIVE);
    assertThat(database.pruneStateDiffs(__ -> {})).isEqualTo(new StateDiffPruneReport(41, 30, 37));
    final Set<Bytes32> retained = storedStateDiffNodeRoots();

    openOffline(StateStorageMode.ARCHIVE);
    assertThat(database.createMemoryStore()).isPresent();
    assertThat(indexEntries()).containsExactly(Map.entry(anchor.getSlot(), anchor.getRoot()));
    assertThat(assertNodeStartRefused(StateStorageMode.PRUNE))
        .hasMessageContaining("debug-tools db prune-state-diffs");

    // The command is interrupted once it has deleted that entry: the tool is refused
    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(
            () ->
                database.pruneStateDiffs(
                    __ -> {
                      throw new IllegalStateException("interrupted");
                    }))
        .hasMessage("interrupted");
    assertThat(indexEntries()).isEmpty();
    assertThat(dao().isStateDiffDraining()).isTrue();
    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(database::createMemoryStore)
        .isInstanceOfSatisfying(
            DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
        .hasMessage(StateDiffHotStateStorage.DRAINING_MESSAGE);
    assertThat(indexEntries()).isEmpty();

    openOffline(StateStorageMode.ARCHIVE);
    assertThat(database.pruneStateDiffs(__ -> {}))
        .isEqualTo(new StateDiffPruneReport(retained.size(), 0, 0));
    assertThat(dao().isStateDiffDraining()).isFalse();
    assertThat(storedStateDiffNodeRoots()).isEqualTo(retained);
    restartStorage(StateStorageMode.PRUNE);
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsWritesNothingWhenTheAnchorChainLostANode(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    // The anchor's chain passes through the node of epoch 32
    final Bytes32 epoch32Root = chainBuilder.getLatestBlockAndStateAtEpochBoundary(32).getRoot();
    assertThat(stateDiffReconstructionChain(anchor.getRoot())).contains(epoch32Root);
    deleteStoredNodes(Set.of(epoch32Root));

    assertPruneStateDiffsWritesNothing("Missing parent node " + epoch32Root);
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsWritesNothingWhenAnAnchorChainPayloadIsLost(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    final Bytes32 epoch32Root = chainBuilder.getLatestBlockAndStateAtEpochBoundary(32).getRoot();
    assertThat(stateDiffReconstructionChain(anchor.getRoot())).contains(epoch32Root);
    // Its metadata stays: only a read of the payload sees the loss
    deleteStoredPayload(epoch32Root);

    assertPruneStateDiffsWritesNothing(epoch32Root.toHexString());
  }

  @TestTemplate
  public void stateDiffs_lostAnchorChainPayloadIsNotRepairedAndFailsCleanlyAfterARestart(
      final DatabaseContext context) throws IOException {
    finalizeArchiveAtEpoch36(context);
    final Bytes32 epoch32Root = chainBuilder.getLatestBlockAndStateAtEpochBoundary(32).getRoot();
    deleteStoredPayload(epoch32Root);

    // The finalization checks the new anchor's chain by metadata alone, reading no payload: it
    // commits
    final SignedBlockAndState anchor38 = finalizeCheckpointOfEpoch(38);
    assertThat(dao().getFinalizedCheckpoint().orElseThrow().getRoot())
        .isEqualTo(anchor38.getRoot());
    assertThat(stateDiffReconstructionChain(anchor38.getRoot())).contains(epoch32Root);
    assertThat(dao().getStateDiffNodePayload(epoch32Root)).isEmpty();

    // The next node start fails, naming the way out
    assertThat(assertNodeStartRefused(StateStorageMode.ARCHIVE))
        .hasMessageContaining("State diff storage cannot reconstruct the finalized state")
        .hasMessageContaining(anchor38.getRoot().toHexString())
        .hasMessageContaining("teku debug-tools db verify-state-diffs");
    // The offline tools open the database: verify reports the loss, and the prune writes nothing
    openOffline(StateStorageMode.ARCHIVE);
    // A read by slot whose floor entry is a node above the lost payload fails, naming that node
    final SignedBlockAndState epoch34CheckpointBlock =
        chainBuilder.getLatestBlockAndStateAtEpochBoundary(34);
    assertThat(stateDiffReconstructionChain(epoch34CheckpointBlock.getRoot()))
        .contains(epoch32Root);
    assertThatThrownBy(
            () -> database.getLatestAvailableFinalizedState(epoch34CheckpointBlock.getSlot()))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(
            "Cannot reconstruct the node of the finalized node index entry at slot "
                + epoch34CheckpointBlock.getSlot())
        .hasMessageContaining(epoch32Root.toHexString());
    final StateDiffVerificationReport report = database.verifyStateDiffs();
    assertThat(report.hasProblems()).isTrue();
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertPruneStateDiffsWritesNothing(epoch32Root.toHexString());
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsCompletesWhenAHotChainHasAHole(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    // A hot node above the anchor is lost: the walk from the hot node above it stops there
    final Bytes32 epoch38Root = chainBuilder.getLatestBlockAndStateAtEpochBoundary(38).getRoot();
    final Bytes32 epoch39Root = chainBuilder.getLatestBlockAndStateAtEpochBoundary(39).getRoot();
    assertThat(stateDiffNode(epoch39Root).parentNodeRoot()).isEqualTo(epoch38Root);
    deleteStoredNodes(Set.of(epoch38Root));
    final Set<Bytes32> walked = chainsOfTheAnchorAndTheHotBlocks();
    assertThat(walked).contains(epoch39Root).doesNotContain(epoch38Root);

    openOffline(StateStorageMode.ARCHIVE);
    final StateDiffPruneReport report = database.pruneStateDiffs(__ -> {});

    // What the walks reached is retained, and the command completes
    assertThat(report.deletedIndexEntries()).isEqualTo(37);
    assertThat(storedStateDiffNodeRoots())
        .isEqualTo(walked)
        .containsAll(stateDiffReconstructionChain(anchor.getRoot()));
    assertThat(indexEntries()).isEmpty();
    assertThat(dao().isStateDiffDraining()).isFalse();
    restartStorage(StateStorageMode.PRUNE);
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    assertThat(database.getHotState(epoch39Root)).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsWritesNothingWhenTheAnchorChainHasAParentCycle(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    final Set<Bytes32> deletable = new HashSet<>(storedStateDiffNodeRoots());
    deletable.removeAll(pruneRetainedNodes(36, MODE_SWITCH_HEAD_EPOCH));
    final Bytes32 deletableRoot = deletable.stream().findFirst().orElseThrow();
    // The anchor's parent gets back as its own parent a copy of the anchor's node, which points
    // to it: anchor -> parent -> grandparent -> parent
    final Bytes32 parentRoot = stateDiffNode(anchor.getRoot()).parentNodeRoot();
    final Bytes32 grandparentRoot = stateDiffNode(parentRoot).parentNodeRoot();
    assertThat(grandparentRoot).isNotEqualTo(Bytes32.ZERO);
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(
          grandparentRoot,
          dao().getStateDiffNodeMeta(anchor.getRoot()).orElseThrow(),
          dao().getStateDiffNodePayload(anchor.getRoot()).orElseThrow(),
          dao().getStateDiffNodeRefs(anchor.getRoot()).orElseThrow());
      updater.commit();
    }

    assertPruneStateDiffsWritesNothing(
        "Reconstruction chain of node " + anchor.getRoot() + " exceeds");
    assertThat(storedStateDiffNodeRoots()).contains(deletableRoot);
  }

  @TestTemplate
  public void stateDiffs_pruneStateDiffsWritesNothingWithoutANodeForTheAnchor(
      final DatabaseContext context) throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch36(context);
    deleteStoredNodes(Set.of(anchor.getRoot()));
    // The anchor's state cannot be rebuilt: no retained set is computed
    assertPruneStateDiffsWritesNothing(
        "No state diff node for the finalized anchor " + anchor.getRoot());

    // Without the hot nodes either
    deleteStoredNodes(checkpointRoots(37, MODE_SWITCH_HEAD_EPOCH));
    assertPruneStateDiffsWritesNothing(
        "No state diff node for the finalized anchor " + anchor.getRoot());
  }

  /**
   * An archive database keeping all history, with blocks up to the start of epoch {@value
   * #MODE_SWITCH_HEAD_EPOCH} and epoch 36 finalized: far more finalized nodes than the anchor's
   * reconstruction chain, which passes through the coarse nodes of epochs 32 and 16.
   */
  private SignedBlockAndState finalizeArchiveAtEpoch36(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    chainBuilder.generateBlocksUpToSlot(
        spec.computeStartSlotAtEpoch(UInt64.valueOf(MODE_SWITCH_HEAD_EPOCH)));
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(36);
    assertThat(earliestAvailableFinalizedStateSlot()).contains(ZERO);
    assertThat(storedStateDiffNodeRoots())
        .containsAll(checkpointRoots(0, MODE_SWITCH_HEAD_EPOCH))
        .hasSizeGreaterThan(stateDiffReconstructionChain(anchor.getRoot()).size());
    return anchor;
  }

  @TestTemplate
  public void stateDiffs_switchFromMinimalToArchiveStartsHistoryAtTheAnchor(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.MINIMAL);
    chainBuilder.generateBlocksUpToSlot(
        spec.computeStartSlotAtEpoch(UInt64.valueOf(MODE_SWITCH_HEAD_EPOCH)));
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(36);
    final Set<Bytes32> anchorChain = stateDiffReconstructionChain(anchor.getRoot());
    final SignedBlockAndState epoch16CheckpointBlock =
        chainBuilder.getLatestBlockAndStateAtEpochBoundary(16);
    assertThat(anchorChain).contains(epoch16CheckpointBlock.getRoot());
    assertThat(indexEntries()).isEmpty();

    restartStorage(StateStorageMode.ARCHIVE);

    // The start puts the anchor's entry only: the nodes kept below it serve no history
    for (int start = 0; start < 2; start++) {
      assertThat(indexEntries()).containsExactly(Map.entry(anchor.getSlot(), anchor.getRoot()));
      assertThat(storedStateDiffNodeRoots()).containsAll(anchorChain);
      assertReadBySlotAnswers(anchor.getSlot(), anchor.getSlot(), anchor);
      assertThat(database.getLatestAvailableFinalizedState(anchor.getSlot().minus(ONE))).isEmpty();
      assertThat(database.getLatestAvailableFinalizedState(epoch16CheckpointBlock.getSlot()))
          .isEmpty();
      assertThat(database.getLatestAvailableFinalizedState(ZERO)).isEmpty();
      assertStateDiffsVerify();
      // The same after another start, which puts nothing
      restartStorage();
    }

    // History grows from the anchor
    final SignedBlockAndState anchor38 = finalizeCheckpointOfEpoch(38);
    assertThat(earliestAvailableFinalizedStateSlot()).contains(anchor.getSlot());
    assertFinalizedStatesServedFromDag(anchor.getSlot(), anchor38.getSlot());
    assertThat(database.getLatestAvailableFinalizedState(anchor.getSlot().minus(ONE))).isEmpty();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_switchOfALegacyArchiveServesHistoryFromTheSwitchAndWarns(
      final DatabaseContext context) throws IOException {
    final DatabaseContext legacyContext =
        new DatabaseContext(context.getDatabaseVersion(), context.isInMemoryStorage(), false);
    initialize(legacyContext, StateStorageMode.ARCHIVE);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(14)));
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    finalizeCheckpointOfEpoch(4);
    final SignedBlockAndState anchor = finalizeCheckpointOfEpoch(8);
    final UInt64 anchorSlot = anchor.getState().getSlot();
    final UInt64 belowAnchor = chainBuilder.getLatestBlockAndStateAtEpochBoundary(6).getSlot();
    // The legacy archive serves finalized states below its latest finalized slot
    assertThat(database.isStateDiffStorageActive()).isFalse();
    assertThat(database.getLatestAvailableFinalizedState(belowAnchor)).isPresent();

    try (final LogCaptor logCaptor = LogCaptor.forClass(FullHotStateStorage.class)) {
      setDefaultStorage(storageSystem.restartedWithStateDiffs(true));
      assertThat(logCaptor.getWarnLogs())
          .singleElement()
          .asString()
          .contains("Switched the archive database to state diff storage")
          .contains("finalized states are served from slot " + anchorSlot + " on")
          .contains("stored before the switch are no longer served and stay on disk");
      assertThat(logCaptor.getInfoLogs()).noneMatch(log -> log.contains("Switched"));
    }

    assertThat(database.isStateDiffStorageActive()).isTrue();
    assertThat(indexEntries()).containsExactly(Map.entry(anchorSlot, anchor.getRoot()));
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot))
        .map(BeaconState::hashTreeRoot)
        .contains(anchor.getState().hashTreeRoot());
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot.plus(3)))
        .map(BeaconState::hashTreeRoot)
        .contains(anchor.getState().hashTreeRoot());
    // The finalized states the legacy archive stored below the anchor are no longer served
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot.minus(ONE))).isEmpty();
    assertThat(database.getLatestAvailableFinalizedState(belowAnchor)).isEmpty();
    assertThat(database.getLatestAvailableFinalizedState(ZERO)).isEmpty();

    // History grows from the anchor
    finalizeCheckpointOfEpoch(9);
    final SignedBlockAndState anchor10 = finalizeCheckpointOfEpoch(10);
    final Map<UInt64, Bytes32> expectedEntries = new TreeMap<>();
    for (int epoch = 8; epoch <= 10; epoch++) {
      final SignedBlockAndState checkpointBlock =
          chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch);
      expectedEntries.put(checkpointBlock.getState().getSlot(), checkpointBlock.getRoot());
    }
    assertThat(indexEntries()).containsExactlyElementsOf(expectedEntries.entrySet());
    assertFinalizedStatesServedFromDag(anchorSlot, anchor10.getSlot());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveFromCheckpointAnchorServesHistoryFromAnchorEpoch(
      final DatabaseContext context) throws IOException {
    createStorageSystem(
        context, StateStorageMode.ARCHIVE, StoreConfig.builder().stateCacheSize(32).build(), false);
    final UInt64 anchorEpoch = UInt64.valueOf(10);
    final UInt64 anchorSlot = spec.computeStartSlotAtEpoch(anchorEpoch);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(16)));
    final SignedBlockAndState anchorBlock = chainBuilder.getBlockAndStateAtSlot(anchorSlot);
    // Checkpoint sync: the database starts from the anchor, with no block before it
    recentChainData.initializeFromAnchorPoint(
        AnchorPoint.create(spec, new Checkpoint(anchorEpoch, anchorBlock.getRoot()), anchorBlock),
        ZERO);
    assertThat(earliestAvailableFinalizedStateSlot()).contains(anchorSlot);
    assertThat(stateDiffNode(anchorBlock.getRoot()).snapshot()).isTrue();
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot))
        .contains(anchorBlock.getState());
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot.minus(ONE))).isEmpty();

    addBlocks(chainBuilder.streamBlocksAndStates(anchorSlot.increment()).toList());
    final SignedBlockAndState anchor14 = finalizeCheckpointOfEpoch(14);
    assertFinalizedStatesServedFromDag(anchorSlot, anchor14.getSlot());

    // Backfilling the blocks before the anchor does not make history before it available: no node
    // serves it
    database.storeFinalizedBlocks(
        chainBuilder
            .streamBlocksAndStates(ZERO, anchorSlot.minus(ONE))
            .map(SignedBlockAndState::getBlock)
            .toList(),
        Map.of(),
        Map.of(),
        Optional.empty());
    assertThat(database.getEarliestAvailableBlockSlot()).contains(ZERO);
    assertThat(earliestAvailableFinalizedStateSlot()).contains(anchorSlot);
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot.minus(ONE))).isEmpty();
    assertThat(database.getLatestAvailableFinalizedState(ZERO)).isEmpty();
    assertStateDiffsVerify();

    restartStorage();
    assertFinalizedStatesServedFromDag(anchorSlot, anchor14.getSlot());
    assertThat(database.getLatestAvailableFinalizedState(anchorSlot.minus(ONE))).isEmpty();
  }

  @TestTemplate
  public void stateDiffs_pruneDeletesNodeOfCanonicalBlockLeftByForkChild(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    final SignedBlockAndState forkParent = importChainWithForkChildCrossingEpoch();

    finalizeCheckpointOfEpoch(9);

    // No kept chain reaches the node: neither the anchor's nor a hot node's
    assertThat(dao().getStateDiffNodeMeta(forkParent.getRoot())).isEmpty();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveFromStateOnlyCheckpointAnchorRetainsAnchorNode(
      final DatabaseContext context) throws IOException {
    initializeFromStateOnlyAnchorAtEpoch10(context, StateStorageMode.ARCHIVE);
    final SignedBlockAndState anchor14 = finalizeCheckpointOfEpoch(14);

    assertThat(earliestAvailableFinalizedStateSlot())
        .contains(spec.computeStartSlotAtEpoch(UInt64.valueOf(10)));
    assertFinalizedStatesServedFromDag(
        spec.computeStartSlotAtEpoch(UInt64.valueOf(11)), anchor14.getSlot());
    assertStateDiffsVerify();
    restartStorage();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveFromStateOnlyCheckpointAnchorIsIndexedAtTheStatesSlot(
      final DatabaseContext context) throws Exception {
    createStorageSystem(
        context, StateStorageMode.ARCHIVE, StoreConfig.builder().stateCacheSize(32).build(), false);
    final UInt64 anchorEpoch = UInt64.valueOf(10);
    final UInt64 anchorSlot = spec.computeStartSlotAtEpoch(anchorEpoch);
    // The start slot of epoch 10 is empty: the anchor state is the block's state advanced to it
    chainBuilder.generateBlocksUpToSlot(anchorSlot.minus(ONE));
    chainBuilder.generateBlockAtSlot(anchorSlot.increment());
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(16)));
    final SignedBlockAndState anchorBlock =
        chainBuilder.getBlockAndStateAtSlot(anchorSlot.minus(ONE));
    final BeaconState anchorState = spec.processSlots(anchorBlock.getState(), anchorSlot);
    recentChainData.initializeFromAnchorPoint(
        AnchorPoint.create(
            spec,
            new Checkpoint(anchorEpoch, anchorBlock.getRoot()),
            anchorState,
            Optional.empty()),
        ZERO);

    for (int start = 0; start < 2; start++) {
      assertThat(stateDiffNode(anchorBlock.getRoot()).stateSlot()).isEqualTo(anchorSlot);
      assertThat(indexEntries()).first().isEqualTo(Map.entry(anchorSlot, anchorBlock.getRoot()));
      // Indexed at the state's slot, not at the block's: not served between the two
      assertThat(indexEntries())
          .extracting(Map.Entry::getKey)
          .doesNotContain(anchorBlock.getSlot());
      assertThat(database.getLatestAvailableFinalizedState(anchorBlock.getSlot())).isEmpty();
      assertThat(database.getLatestAvailableFinalizedState(anchorSlot))
          .map(BeaconState::hashTreeRoot)
          .contains(anchorState.hashTreeRoot());
      assertStateDiffsVerify();
      if (start == 0) {
        addBlocks(chainBuilder.streamBlocksAndStates(anchorSlot.increment()).toList());
        final SignedBlockAndState anchor14 = finalizeCheckpointOfEpoch(14);
        assertFinalizedStatesServedFromDag(
            spec.computeStartSlotAtEpoch(UInt64.valueOf(11)), anchor14.getSlot());
        restartStorage();
      }
    }
  }

  @TestTemplate
  public void stateDiffs_baseOnlyAPrunedForkUsedStaysUnretainedUntilTheCommand(
      final DatabaseContext context) throws IOException {
    // No state cache: a checkpoint block state is available only within its own transaction
    createStorageSystem(
        context,
        StateStorageMode.PRUNE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build(),
        false);
    initGenesis();
    // The first slot of epoch 16 is empty. A fork leaves the chain after block 127 with blocks 130
    // and 136
    chainBuilder.generateBlocksUpToSlot(127);
    final ChainBuilder fork = chainBuilder.fork();
    chainBuilder.generateBlockAtSlot(129);
    chainBuilder.generateBlocksUpToSlot(152);
    final SignedBlockAndState forkBlock = fork.generateBlockAtSlot(130);
    final SignedBlockAndState forkChild = fork.generateBlockAtSlot(136);
    final SignedBlockAndState checkpoint15 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(15);
    final SignedBlockAndState checkpoint16 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(16);
    assertThat(checkpoint16.getSlot()).isEqualTo(UInt64.valueOf(127));
    addBlocks(chainBuilder.streamBlocksAndStates(1, 127).toList());
    finalizeCheckpointOfEpoch(2);
    // Block 127 gets no node, so the fork's node, of block 136 on the start slot of epoch 17,
    // diffs against node 15
    addBlocks(forkBlock, forkChild);
    assertThat(dao().getStateDiffNodeMeta(checkpoint16.getRoot())).isEmpty();
    assertThat(stateDiffNode(forkChild.getRoot()).parentNodeRoot())
        .isEqualTo(checkpoint15.getRoot());
    // While finalizing epoch 16, the payload of node 15 is damaged: the anchor's node, created
    // late, cannot be a diff on it and is written as a snapshot, so the anchor's chain does not
    // reach node 15. The payload is put back afterwards
    final Bytes32 node15 = checkpoint15.getRoot();
    final Bytes meta15 = dao().getStateDiffNodeMeta(node15).orElseThrow();
    final Bytes payload15 = dao().getStateDiffNodePayload(node15).orElseThrow();
    final Bytes refs15 = dao().getStateDiffNodeRefs(node15).orElseThrow();
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(node15, meta15, Bytes.of(2, 2, 3), refs15);
      updater.commit();
    }
    // A restart empties the base cache, which holds node 15's state
    restartStorage();
    finalizeCheckpointOfEpoch(16);
    assertThat(stateDiffNodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(stateDiffNode(checkpoint16.getRoot()).snapshot()).isTrue();
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(node15, meta15, payload15, refs15);
      updater.commit();
    }
    final Set<Bytes32> forkBases = stateDiffReconstructionChain(checkpoint15.getRoot());
    assertThat(storedStateDiffNodeRoots()).containsAll(forkBases);

    // Archive from here on, then the fork is pruned with the next finalization
    restartStorage(StateStorageMode.ARCHIVE);
    addBlocks(chainBuilder.streamBlocksAndStates(129, 152).toList());
    finalizeCheckpointOfEpoch(18);

    // The fork's node is deleted; the nodes below it stay, with no kept chain reaching them and no
    // read by slot serving them. Verify lists them as a warning
    assertThat(dao().getStateDiffNodeMeta(forkChild.getRoot())).isEmpty();
    assertThat(storedStateDiffNodeRoots()).containsAll(forkBases);
    assertThat(indexEntries())
        .extracting(Map.Entry::getValue)
        .doesNotContainAnyElementsOf(forkBases);
    assertThat(database.getLatestAvailableFinalizedState(checkpoint15.getSlot())).isEmpty();
    final StateDiffVerificationReport report = assertStateDiffsHaveNoProblems();
    assertThat(report.unretainedNodes())
        .hasValueSatisfying(
            unretained -> assertThat(unretained).containsExactlyInAnyOrderElementsOf(forkBases));
    // A restart in archive mode keeps them
    restartStorage(StateStorageMode.ARCHIVE);
    assertThat(storedStateDiffNodeRoots()).containsAll(forkBases);

    // The command deletes them
    openOffline(StateStorageMode.ARCHIVE);
    database.pruneStateDiffs(__ -> {});
    assertThat(storedStateDiffNodeRoots())
        .doesNotContainAnyElementsOf(forkBases)
        .isEqualTo(chainsOfTheAnchorAndTheHotBlocks());
    restartStorage(StateStorageMode.PRUNE);
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_deleteHotBlocksDeletesTheirNodesOnAnArchive(final DatabaseContext context)
      throws IOException {
    final SignedBlockAndState anchor = finalizeArchiveAtEpoch2(context);
    final Set<Bytes32> nodesBefore = storedStateDiffNodeRoots();
    final UInt64 firstDeletedSlot = spec.computeStartSlotAtEpoch(UInt64.valueOf(5));
    final List<SignedBlockAndState> deletedBlocks =
        chainBuilder.streamBlocksAndStates(firstDeletedSlot).toList();
    final Set<Bytes32> deletedRoots =
        deletedBlocks.stream().map(SignedBlockAndState::getRoot).collect(Collectors.toSet());
    final Set<Bytes32> deletedNodes = checkpointRoots(5, 7);
    assertThat(nodesBefore).containsAll(deletedNodes);

    openOffline(StateStorageMode.ARCHIVE);
    database.deleteHotBlocks(deletedRoots);

    final Set<Bytes32> expectedNodes = new HashSet<>(nodesBefore);
    expectedNodes.removeAll(deletedNodes);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(expectedNodes).contains(anchor.getRoot());
    for (final Bytes32 deletedRoot : deletedRoots) {
      assertThat(database.getHotBlock(deletedRoot)).isEmpty();
      assertThat(database.getHotState(deletedRoot)).isEmpty();
    }
    assertStateDiffsVerify();

    // The node starts from what is left, and stores the nodes again when the blocks come back
    restartStorage(StateStorageMode.ARCHIVE);
    addBlocks(deletedBlocks);
    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodesBefore);
    finalizeCheckpointOfEpoch(6);
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_deleteHotBlocksKeepsANodeThatARemainingNodeNeeds(
      final DatabaseContext context) throws IOException {
    finalizeArchiveAtEpoch2(context);
    final Bytes32 base = chainBuilder.getLatestBlockAndStateAtEpochBoundary(5).getRoot();
    final SignedBlockAndState remaining = chainBuilder.getLatestBlockAndStateAtEpochBoundary(6);
    final Bytes32 unneeded = chainBuilder.getLatestBlockAndStateAtEpochBoundary(7).getRoot();
    assertThat(stateDiffNode(remaining.getRoot()).parentNodeRoot()).isEqualTo(base);
    final Set<Bytes32> expectedNodes = storedStateDiffNodeRoots();
    assertThat(expectedNodes.remove(unneeded)).isTrue();

    openOffline(StateStorageMode.ARCHIVE);
    database.deleteHotBlocks(Set.of(base, unneeded));

    assertThat(database.getHotBlock(base)).isEmpty();
    assertThat(database.getHotBlock(unneeded)).isEmpty();
    assertThat(storedStateDiffNodeRoots()).isEqualTo(expectedNodes).contains(base);
    assertThat(uncachedStorage(dao()).getHotState(remaining.getRoot()))
        .contains(remaining.getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_deleteHotBlocksThatFailsChangesNeitherBlocksNorNodes(
      final DatabaseContext context) throws IOException {
    finalizeArchiveAtEpoch2(context);
    final Set<Bytes32> roots = checkpointRoots(5, 7);
    // The references of this node are unknown, so it cannot be deleted
    final Bytes32 undecodable = chainBuilder.getLatestBlockAndStateAtEpochBoundary(7).getRoot();
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(undecodable, Bytes.of(3), Bytes.EMPTY, Bytes.EMPTY);
      updater.commit();
    }
    final Set<Bytes32> nodes = storedStateDiffNodeRoots();
    final Map<Bytes32, UInt64> supernodeRefCounts = storedSupernodeRefCounts();

    openOffline(StateStorageMode.ARCHIVE);
    assertThatThrownBy(() -> database.deleteHotBlocks(roots))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining("Cannot delete state diff node " + undecodable);

    for (final Bytes32 root : roots) {
      assertThat(database.getHotBlock(root)).isPresent();
    }
    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes);
    assertThat(storedSupernodeRefCounts()).isEqualTo(supernodeRefCounts);
  }

  /**
   * An archive with the blocks up to the start of epoch 7 and the checkpoint block of epoch 2
   * finalized, so with hot nodes for epochs 3 to 7.
   *
   * @return the finalized block
   */
  private SignedBlockAndState finalizeArchiveAtEpoch2(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(7)));
    addBlocks(chainBuilder.streamBlocksAndStates(1).toList());
    return finalizeCheckpointOfEpoch(2);
  }

  @TestTemplate
  public void stateDiffs_switchingModesFourTimesKeepsEveryRule(final DatabaseContext context)
      throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    final List<StateStorageMode> modes =
        List.of(
            StateStorageMode.ARCHIVE,
            StateStorageMode.PRUNE,
            StateStorageMode.ARCHIVE,
            StateStorageMode.PRUNE,
            StateStorageMode.ARCHIVE,
            StateStorageMode.PRUNE,
            StateStorageMode.ARCHIVE,
            StateStorageMode.PRUNE);
    chainBuilder.generateBlocksUpToSlot(
        spec.computeStartSlotAtEpoch(UInt64.valueOf(4L * modes.size())));
    SignedBlockAndState anchor = genesisBlockAndState;
    SignedBlockAndState historyStart = genesisBlockAndState;
    int headEpoch = 0;
    for (int phase = 0; phase < modes.size(); phase++) {
      final StateStorageMode mode = modes.get(phase);
      if (phase > 0) {
        if (!mode.storesFinalizedStates()) {
          // Leaving archive mode: the command first, on the stopped node's database
          openOffline(StateStorageMode.ARCHIVE);
          final StateDiffPruneReport report = database.pruneStateDiffs(__ -> {});
          assertThat(report.deletedIndexEntries()).isPositive();
          assertStateDiffsVerify();
        }
        restartStorage(mode);
        historyStart = anchor;
        assertModeRules(mode, anchor, historyStart, headEpoch);
      }
      // Two finalizations in each mode
      for (int step = 0; step < 2; step++) {
        final int nextHeadEpoch = headEpoch + 2;
        addBlocks(
            chainBuilder
                .streamBlocksAndStates(
                    spec.computeStartSlotAtEpoch(UInt64.valueOf(headEpoch)).increment(),
                    spec.computeStartSlotAtEpoch(UInt64.valueOf(nextHeadEpoch)))
                .toList());
        headEpoch = nextHeadEpoch;
        assertModeRules(mode, anchor, historyStart, headEpoch);
        anchor = finalizeCheckpointOfEpoch(headEpoch - 1);
        assertModeRules(mode, anchor, historyStart, headEpoch);
      }
    }
  }

  /**
   * Checks what {@code mode} keeps and serves with {@code anchor} finalized and blocks up to the
   * start of {@code headEpoch}: offline verify reports no problem, the anchor's and the hot
   * checkpoint blocks' states are served, and on an archive database the finalized states from
   * {@code historyStart}, where its history starts, and nothing below it.
   */
  private void assertModeRules(
      final StateStorageMode mode,
      final SignedBlockAndState anchor,
      final SignedBlockAndState historyStart,
      final int headEpoch) {
    assertStateDiffsVerify();
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
    final int anchorEpoch = spec.computeEpochAtSlot(anchor.getSlot()).intValue();
    for (int epoch = anchorEpoch + 1; epoch <= headEpoch; epoch++) {
      final SignedBlockAndState checkpointBlock =
          chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch);
      assertThat(database.getHotState(checkpointBlock.getRoot()))
          .describedAs("hot state of epoch %s", epoch)
          .contains(checkpointBlock.getState());
    }
    if (mode.storesFinalizedStates()) {
      assertThat(earliestAvailableFinalizedStateSlot()).contains(historyStart.getSlot());
      // The state roots of the blocks finalized before the switch are not indexed: the history
      // start's state is checked by slot alone
      assertReadBySlotAnswers(historyStart.getSlot(), historyStart.getSlot(), historyStart);
      if (anchor.getSlot().isGreaterThan(historyStart.getSlot())) {
        assertFinalizedStatesServedFromDag(historyStart.getSlot().increment(), anchor.getSlot());
      }
      if (historyStart.getSlot().isGreaterThan(ZERO)) {
        assertThat(database.getLatestAvailableFinalizedState(historyStart.getSlot().minus(ONE)))
            .isEmpty();
      }
    } else {
      assertThat(indexEntries()).isEmpty();
    }
  }

  @TestTemplate
  public void stateDiffs_nodeWithoutSupernodesIsWrittenAndDeletedOnEveryStore(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    generateCheckpoints();
    addBlocks(
        chainBuilder
            .streamBlocksAndStates(1, checkpoint3BlockAndState.getSlot().longValue())
            .toList());
    // A node whose state is the genesis anchor's: its diff against it references no supernode, so
    // its reference list is empty
    final Bytes32 root = dataStructureUtil.randomBytes32();
    storeStateDiffNode(
        root, genesisBlockAndState.getState(), ONE, List.of(genesisBlockAndState.getRoot()));
    assertThat(stateDiffNode(root).parentNodeRoot()).isEqualTo(genesisBlockAndState.getRoot());
    assertThat(
            TreeDiffCodec.deserialize(dao().getStateDiffNodePayload(root).orElseThrow())
                .supernodes())
        .isEmpty();
    assertThat(dao().getStateDiffNodeRefs(root)).isPresent();
    assertThat(database.getHotState(root)).contains(genesisBlockAndState.getState());
    assertThat(assertStateDiffsHaveNoProblems().unretainedNodes())
        .hasValueSatisfying(unretained -> assertThat(unretained).containsExactly(root));
    // As read after a restart
    restartStorage();
    assertThat(dao().getStateDiffNodeRefs(root)).isPresent();
    assertThat(database.getHotState(root)).contains(genesisBlockAndState.getState());

    // No kept chain reaches it: the finalization deletes its three values
    justifyAndFinalizeEpoch(checkpoint2.getEpoch(), checkpoint2BlockAndState);

    assertThat(dao().getStateDiffNodeMeta(root)).isEmpty();
    assertThat(dao().getStateDiffNodePayload(root)).isEmpty();
    assertThat(dao().getStateDiffNodeRefs(root)).isEmpty();
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveFinalizationStopsWhenTheStoredAnchorStateCannotBeRebuilt(
      final DatabaseContext context) throws IOException {
    final Bytes32 anchor10 = startArchiveFromStateOnlyAnchorAtEpoch10WithoutStateCache(context);
    final Checkpoint anchorCheckpoint = dao().getFinalizedCheckpoint().orElseThrow();
    assertThat(anchorCheckpoint.getRoot()).isEqualTo(anchor10);
    // The anchor's payload is lost under intact metadata: the chain of the next anchor, which
    // passes through it, still loads by metadata
    deleteStoredPayload(anchor10);
    final SignedBlockAndState checkpoint14 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(14);
    final StorageUpdate update =
        captureStorageUpdate(
            transaction -> justifyAndFinalizeEpoch(UInt64.valueOf(14), checkpoint14, transaction));
    // The anchor has no block and the update carries no state of it: the finalization reads the
    // anchor's state by root, to index state roots from it
    assertThat(update.getFinalizedStates()).doesNotContainKey(anchor10);
    final long failures = verificationFailures();

    final Throwable thrown = catchThrowable(() -> database.update(update));

    // The read raised after its stable-read retry, counted once: the update stops at once
    assertThat(thrown)
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(
            "Cannot finalize: the stored state of the finalized block "
                + anchor10
                + " cannot be rebuilt from state diff storage")
        .hasMessageContaining("verify-state-diffs")
        .hasMessageContaining("not wiped")
        .hasMessageContaining(
            "This is an archive database: a backup restores its history, while a fresh"
                + " checkpoint sync starts history at its checkpoint and does not bring back the"
                + " finalized states stored before it");
    assertThat(thrown.getCause())
        .isInstanceOf(DatabaseInconsistencyException.class)
        .cause()
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(anchor10.toHexString());
    assertThat(verificationFailures()).isEqualTo(failures + 1);
    assertThat(dao().getFinalizedCheckpoint()).contains(anchorCheckpoint);
  }

  /**
   * Starts an archive database from a state-only checkpoint anchor at epoch 10 without a state
   * cache, imports the blocks up to the start of epoch 16, then restarts it: the anchor's state is
   * loaded at the start, and the store holds no state of it that a storage update would carry.
   *
   * @return the anchor's block root
   */
  private Bytes32 startArchiveFromStateOnlyAnchorAtEpoch10WithoutStateCache(
      final DatabaseContext context) throws IOException {
    initializeFromStateOnlyAnchorAtEpoch10(
        context,
        StateStorageMode.ARCHIVE,
        StoreConfig.builder().stateCacheSize(0).epochStateCacheSize(0).build());
    restartStorage();
    return chainBuilder
        .getBlockAndStateAtSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(10)))
        .getRoot();
  }

  @TestTemplate
  public void stateDiffs_pruneFromStateOnlyCheckpointAnchorRetainsAnchorNode(
      final DatabaseContext context) throws IOException {
    initializeFromStateOnlyAnchorAtEpoch10(context, StateStorageMode.PRUNE);
    final SignedBlockAndState anchor14 = finalizeCheckpointOfEpoch(14);

    assertThat(database.getHotState(anchor14.getRoot())).contains(anchor14.getState());
    assertStateDiffsVerify();
  }

  @TestTemplate
  public void stateDiffs_archiveIndexingSkipsARootWithoutMetadataAndStopsOnUndecodableMetadata(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.ARCHIVE);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(6)));
    chainBuilder.streamBlocksAndStates(1).forEach(block -> addBlocks(block));
    // A newly finalized block without metadata has no node, as most finalized blocks
    final Bytes32 withoutNode = chainBuilder.getBlockAndStateAtSlot(9).getRoot();
    assertThat(dao().getStateDiffNodeMeta(withoutNode)).isEmpty();

    final SignedBlockAndState anchor2 = finalizeCheckpointOfEpoch(2);

    // Skipped: the update commits, and the index names nodes only
    assertThat(dao().getFinalizedCheckpoint().map(Checkpoint::getRoot)).contains(anchor2.getRoot());
    assertThat(indexEntries())
        .extracting(Map.Entry::getValue)
        .contains(anchor2.getRoot())
        .doesNotContain(withoutNode);

    // A block that the next update finalizes has metadata that cannot be decoded: its state slot is
    // unknown, so it cannot be indexed
    final Bytes32 undecodable = chainBuilder.getBlockAndStateAtSlot(25).getRoot();
    assertThat(dao().getStateDiffNodeMeta(undecodable)).isEmpty();
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      updater.putStateDiffNode(undecodable, Bytes.of(3), Bytes.EMPTY, Bytes.EMPTY);
      updater.commit();
    }
    final List<Map.Entry<UInt64, Bytes32>> index = indexEntries();
    final SignedBlockAndState checkpoint4 = chainBuilder.getLatestBlockAndStateAtEpochBoundary(4);
    final StorageUpdate update =
        captureStorageUpdate(
            transaction -> justifyAndFinalizeEpoch(UInt64.valueOf(4), checkpoint4, transaction));
    assertThat(update.getFinalizedChildToParentMap()).containsKey(undecodable);

    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(
            "Cannot index the state diff node of finalized block "
                + undecodable
                + " by slot: its metadata cannot be decoded")
        .hasMessageContaining("verify-state-diffs");
    // The persisted hot checkpoint does not advance and nothing is indexed. The batches of
    // finalized blocks an archive writes before its hot transaction may have committed: not
    // checked here
    assertThat(dao().getFinalizedCheckpoint().map(Checkpoint::getRoot)).contains(anchor2.getRoot());
    assertThat(indexEntries()).isEqualTo(index);
  }

  /**
   * One update that writes the hot node of a block and finalizes that block. The node's one-block
   * transactions do not make it: the anchor's hot node is written by the first transaction with a
   * child of it in a later epoch, and a block's own transaction cannot finalize its parent. A
   * transaction with several blocks, as tests make, or an update made by hand can. The hot node
   * write diffs against its base's cached state and reads no link below it; the anchor's chain
   * check then finds a lost link below the base and stops the update. The same damage with the
   * anchor finalized alone, its node created late, gives a snapshot instead.
   */
  @TestTemplate
  public void stateDiffs_anchorWrittenAsAHotNodeOfItsFinalizingUpdateStopsOnALostLinkBelowItsBase(
      final DatabaseContext context) throws IOException {
    initialize(context, StateStorageMode.PRUNE);
    // Block 17 is the last block before the empty start slot of epoch 3, so it is the checkpoint
    // block of epoch 3. Its child, at slot 33, is in epoch 4
    chainBuilder.generateBlocksUpToSlot(17);
    final SignedBlockAndState anchor = chainBuilder.getBlockAndStateAtSlot(17);
    final SignedBlockAndState child = chainBuilder.generateBlockAtSlot(33);
    addBlocks(chainBuilder.streamBlocksAndStates(1, 17).toList());
    final Bytes32 node8 = chainBuilder.getBlockAndStateAtSlot(8).getRoot();
    final Bytes32 node16 = chainBuilder.getBlockAndStateAtSlot(16).getRoot();
    assertThat(dao().getStateDiffNodeMeta(anchor.getRoot())).isEmpty();
    assertThat(stateDiffNode(node16).parentNodeRoot()).isEqualTo(node8);
    // The link below node 16, the anchor's diff base, is lost; node 16's state stays cached
    deleteStoredNodes(Set.of(node8));
    final Checkpoint checkpoint = new Checkpoint(UInt64.valueOf(3), anchor.getRoot());

    final StorageUpdate update =
        captureStorageUpdate(
            transaction -> {
              transaction.putBlockAndState(
                  child, List.of(), spec.calculateBlockCheckpoints(child.getState()));
              justifyAndFinalizeEpoch(checkpoint.getEpoch(), anchor, transaction);
            });
    assertThat(update.getHotStates()).containsKey(anchor.getRoot());
    assertThat(update.getFinalizedCheckpoint()).contains(checkpoint);

    assertThatThrownBy(() -> database.update(update))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(
            "Cannot finalize the state diff node of anchor "
                + anchor.getRoot()
                + ": its chain is broken (Missing parent node "
                + node8);
    assertThat(dao().getFinalizedCheckpoint()).contains(genesisCheckpoint);
    assertThat(dao().getStateDiffNodeMeta(anchor.getRoot())).isEmpty();

    // Finalized without its child, the anchor's node is created late: the chain of its parent is
    // walked first, and the anchor is written as a snapshot
    restartStorage();
    justifyAndFinalizeEpoch(checkpoint.getEpoch(), anchor);
    assertThat(dao().getFinalizedCheckpoint()).contains(checkpoint);
    assertThat(stateDiffNode(anchor.getRoot()).snapshot()).isTrue();
    assertThat(database.getHotState(anchor.getRoot())).contains(anchor.getState());
  }

  /**
   * Starts the database from the state of the block at the start slot of epoch 10 without its
   * block, as a checkpoint sync does when it is given the finalized state alone: the anchor's block
   * is never stored. Imports the blocks after it up to the start of epoch 16, and checks the anchor
   * node is retained: its block is in no block index, so only the finalized checkpoint names it.
   */
  private void initializeFromStateOnlyAnchorAtEpoch10(
      final DatabaseContext context, final StateStorageMode storageMode) throws IOException {
    initializeFromStateOnlyAnchorAtEpoch10(
        context, storageMode, StoreConfig.builder().stateCacheSize(32).build());
  }

  private void initializeFromStateOnlyAnchorAtEpoch10(
      final DatabaseContext context,
      final StateStorageMode storageMode,
      final StoreConfig storeConfig)
      throws IOException {
    createStorageSystem(context, storageMode, storeConfig, false);
    final UInt64 anchorEpoch = UInt64.valueOf(10);
    final UInt64 anchorSlot = spec.computeStartSlotAtEpoch(anchorEpoch);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(16)));
    final SignedBlockAndState anchorBlock = chainBuilder.getBlockAndStateAtSlot(anchorSlot);
    recentChainData.initializeFromAnchorPoint(
        AnchorPoint.create(
            spec,
            new Checkpoint(anchorEpoch, anchorBlock.getRoot()),
            anchorBlock.getState(),
            Optional.empty()),
        ZERO);
    assertThat(database.getSlotForFinalizedBlockRoot(anchorBlock.getRoot())).isEmpty();
    assertThat(stateDiffNode(anchorBlock.getRoot()).snapshot()).isTrue();
    assertStateDiffsVerify();
    addBlocks(chainBuilder.streamBlocksAndStates(anchorSlot.increment()).toList());
    assertStateDiffsVerify();
  }

  /**
   * Imports a chain up to the start of epoch 12 whose canonical block at slot 30 also has a child
   * on a fork at slot 33, in epoch 4: the store writes a node for the block at slot 30 serving
   * epoch 4, although the canonical checkpoint block of epoch 4 is the block at slot 31.
   *
   * @return the canonical block at slot 30
   */
  private SignedBlockAndState importChainWithForkChildCrossingEpoch() {
    chainBuilder.generateBlocksUpToSlot(30);
    final ChainBuilder fork = chainBuilder.fork();
    final SignedBlockAndState forkChild = fork.generateBlockAtSlot(33);
    chainBuilder.generateBlockAtSlot(31);
    chainBuilder.generateBlockAtSlot(34);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(12)));
    final SignedBlockAndState forkParent = chainBuilder.getBlockAndStateAtSlot(30);
    final SignedBlockAndState epoch4CheckpointBlock =
        chainBuilder.getLatestBlockAndStateAtEpochBoundary(4);
    assertThat(epoch4CheckpointBlock.getSlot()).isEqualTo(UInt64.valueOf(31));
    // The fork child is imported in the transaction of its parent, so the parent's state is the
    // transaction's own rather than one the store's state cache may have dropped
    final List<SignedBlockAndState> blocksUpToForkChild =
        new ArrayList<>(chainBuilder.streamBlocksAndStates(1, 30).toList());
    blocksUpToForkChild.add(forkChild);
    addBlocks(blocksUpToForkChild);
    addBlocks(chainBuilder.streamBlocksAndStates(31).toList());
    assertThat(dao().getStateDiffNodeMeta(forkParent.getRoot())).isPresent();
    assertThat(dao().getStateDiffNodeMeta(epoch4CheckpointBlock.getRoot())).isPresent();
    return forkParent;
  }

  /**
   * Starts an archive database from the block at the start slot of epoch 10, as a checkpoint sync
   * does, and imports the blocks after it up to the start of epoch 16: the store writes the nodes
   * of their checkpoint blocks. No finalization.
   *
   * @return the anchor block
   */
  private SignedBlockAndState initializeArchiveFromCheckpointAnchorAtEpoch10(
      final DatabaseContext context) throws IOException {
    createStorageSystem(
        context, StateStorageMode.ARCHIVE, StoreConfig.builder().stateCacheSize(32).build(), false);
    final UInt64 anchorEpoch = UInt64.valueOf(10);
    final UInt64 anchorSlot = spec.computeStartSlotAtEpoch(anchorEpoch);
    chainBuilder.generateBlocksUpToSlot(spec.computeStartSlotAtEpoch(UInt64.valueOf(16)));
    final SignedBlockAndState anchorBlock = chainBuilder.getBlockAndStateAtSlot(anchorSlot);
    recentChainData.initializeFromAnchorPoint(
        AnchorPoint.create(spec, new Checkpoint(anchorEpoch, anchorBlock.getRoot()), anchorBlock),
        ZERO);
    addBlocks(chainBuilder.streamBlocksAndStates(anchorSlot.increment()).toList());
    return anchorBlock;
  }

  /**
   * Puts the slot index entries of the nodes of {@code blocks} through the DAO, as an archive
   * finalization would: each under its node's state slot.
   */
  private void indexFinalizedNodes(final SignedBlockAndState... blocks) {
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      for (final SignedBlockAndState block : blocks) {
        final StateDiffNodeMeta node = stateDiffNode(block.getRoot());
        assertThat(node.stateSlot()).isEqualTo(block.getSlot());
        updater.putStateDiffFinalizedNodeBySlot(node.stateSlot(), block.getRoot());
      }
      updater.commit();
    }
  }

  /**
   * Checks that a read by slot of every slot from {@code fromSlot} to {@code toSlot} answers the
   * state of {@code expected}.
   */
  private void assertReadBySlotAnswers(
      final UInt64 fromSlot, final UInt64 toSlot, final SignedBlockAndState expected) {
    for (UInt64 slot = fromSlot; slot.isLessThanOrEqualTo(toSlot); slot = slot.increment()) {
      assertThat(database.getLatestAvailableFinalizedState(slot))
          .describedAs("stored state for slot %s", slot)
          .map(BeaconState::hashTreeRoot)
          .contains(expected.getState().hashTreeRoot());
    }
  }

  /**
   * The state diff storage of this database's mode reading through {@code dao}, with a DAG of its
   * own whose base cache is empty, as after a restart.
   */
  private StateDiffHotStateStorage uncachedStorage(final KvStoreCombinedDao dao) {
    return uncachedStorage(dao, new StubMetricsSystem());
  }

  /** As {@link #uncachedStorage(KvStoreCombinedDao)}, its DAG reporting to {@code metrics}. */
  private StateDiffHotStateStorage uncachedStorage(
      final KvStoreCombinedDao dao, final StubMetricsSystem metrics) {
    return new StateDiffHotStateStorage(
        dao,
        new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metrics),
        storageMode.storesFinalizedStates());
  }

  /** {@code storage_state_diff_verification_failures_total} of the current database. */
  private long verificationFailures() {
    return verificationFailures(storageSystem.getDatabaseMetricsSystem());
  }

  private static long verificationFailures(final StubMetricsSystem metrics) {
    return metrics.getCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_verification_failures_total");
  }

  /**
   * The storage update that committing a store transaction with {@code changes} sends, captured
   * instead of written: the database is not written, and the store applies the transaction in
   * memory as it does once it has sent an update. The caller applies the update with {@link
   * Database#update}, then restarts the storage before it uses the store again.
   */
  private StorageUpdate captureStorageUpdate(final Consumer<StoreTransaction> changes) {
    final AtomicReference<StorageUpdate> captured = new AtomicReference<>();
    final StorageUpdateChannel channel = mock(StorageUpdateChannel.class);
    when(channel.onStorageUpdate(any()))
        .thenAnswer(
            invocation -> {
              captured.set(invocation.getArgument(0));
              return SafeFuture.completedFuture(UpdateResult.EMPTY);
            });
    final StoreTransaction transaction = recentChainData.getStore().startTransaction(channel);
    changes.accept(transaction);
    commit(transaction);
    return Optional.ofNullable(captured.get()).orElseThrow();
  }

  /** Justifies and finalizes the checkpoint block of {@code epoch}, and returns it. */
  private SignedBlockAndState finalizeCheckpointOfEpoch(final int epoch) {
    final SignedBlockAndState checkpointBlock =
        chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch);
    justifyAndFinalizeEpoch(UInt64.valueOf(epoch), checkpointBlock);
    return checkpointBlock;
  }

  /**
   * The nodes a database in prune mode from the start holds with the checkpoint block of {@code
   * anchorEpoch} finalized and blocks up to the start of {@code headEpoch}: the anchor's
   * reconstruction chain and the hot nodes above it.
   */
  private Set<Bytes32> pruneRetainedNodes(final int anchorEpoch, final int headEpoch) {
    final Set<Bytes32> nodes =
        new HashSet<>(
            stateDiffReconstructionChain(
                chainBuilder.getLatestBlockAndStateAtEpochBoundary(anchorEpoch).getRoot()));
    nodes.addAll(checkpointRoots(anchorEpoch, headEpoch));
    return nodes;
  }

  private void restartStorage(final StateStorageMode storageMode) {
    closeOffline();
    this.storageMode = storageMode;
    restartStorage();
  }

  /**
   * Opens the database in {@code mode} as the offline debug tools do, after closing the running
   * one: no node start runs. {@link #database} is the offline database until the next restart.
   */
  private void openOffline(final StateStorageMode mode) {
    closeOffline();
    final Database offline = storageSystem.reopenedOffline(mode);
    offlineDatabase = Optional.of(offline);
    database = offline;
  }

  @AfterEach
  public void closeOffline() {
    offlineDatabase.ifPresent(
        offline -> {
          try {
            offline.close();
          } catch (final Exception e) {
            throw new IllegalStateException(e);
          }
        });
    offlineDatabase = Optional.empty();
  }

  /**
   * Starts a node on this database in {@code mode} and checks the start is refused with an
   * unrecoverable {@link DatabaseStorageException}, which it returns.
   */
  private DatabaseStorageException assertNodeStartRefused(final StateStorageMode mode) {
    closeOffline();
    this.storageMode = mode;
    final Throwable thrown = catchThrowable(this::restartStorage);
    Throwable cause = thrown;
    while (cause != null && !(cause instanceof DatabaseStorageException)) {
      cause = cause.getCause();
    }
    assertThat(cause).describedAs("start in %s mode", mode).isNotNull();
    final DatabaseStorageException refusal = (DatabaseStorageException) cause;
    assertThat(refusal.isUnrecoverable()).isTrue();
    return refusal;
  }

  /** The entries of the slot index, in slot order. */
  private List<Map.Entry<UInt64, Bytes32>> indexEntries() {
    try (final Stream<ColumnEntry<UInt64, Bytes32>> entries =
        dao().streamStateDiffFinalizedNodesBySlot()) {
      return entries.map(entry -> Map.entry(entry.getKey(), entry.getValue())).toList();
    }
  }

  /** The distinct checkpoint block roots of the epochs {@code fromEpoch..toEpoch}. */
  private Set<Bytes32> checkpointRoots(final int fromEpoch, final int toEpoch) {
    return IntStream.rangeClosed(fromEpoch, toEpoch)
        .mapToObj(epoch -> chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch).getRoot())
        .collect(Collectors.toSet());
  }

  /**
   * Checks that every slot from {@code fromSlot} to {@code toSlot} reads from the database the
   * state of the latest checkpoint block at or before it, that the state of every block in that
   * range is regenerated from it, and that the root of that state is indexed.
   */
  private void assertFinalizedStatesServedFromDag(final UInt64 fromSlot, final UInt64 toSlot) {
    for (UInt64 slot = fromSlot; slot.isLessThanOrEqualTo(toSlot); slot = slot.increment()) {
      final UInt64 epoch = spec.computeEpochAtSlot(slot);
      // The node of an epoch whose start slot is empty holds its checkpoint block's state, at that
      // block's slot in the epoch before
      final SignedBlockAndState nextCheckpointBlock =
          chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch.increment());
      final SignedBlockAndState checkpointBlock =
          nextCheckpointBlock.getSlot().isLessThanOrEqualTo(slot)
              ? nextCheckpointBlock
              : chainBuilder.getLatestBlockAndStateAtEpochBoundary(epoch);
      assertThat(database.getLatestAvailableFinalizedState(slot))
          .describedAs("stored state for slot %s", slot)
          .map(BeaconState::hashTreeRoot)
          .contains(checkpointBlock.getState().hashTreeRoot());
      final SignedBlockAndState block = chainBuilder.getBlockAndStateAtSlot(slot);
      if (block == null) {
        continue;
      }
      assertThat(safeJoin(storageSystem.chainStorage().getLatestFinalizedStateAtSlot(slot)))
          .describedAs("regenerated state for slot %s", slot)
          .map(BeaconState::hashTreeRoot)
          .contains(block.getState().hashTreeRoot());
      assertThat(database.getSlotForFinalizedStateRoot(block.getState().hashTreeRoot()))
          .contains(slot);
    }
  }

  /**
   * Checks that the state root of every slot from genesis to {@code toSlot} is indexed, the roots
   * of the empty slots included.
   */
  private void assertStateRootsIndexed(final UInt64 toSlot) {
    final long slotsPerHistoricalRoot = spec.getSlotsPerHistoricalRoot(ZERO);
    final List<SignedBlockAndState> blocks =
        chainBuilder.streamBlocksAndStates(ZERO, toSlot).toList();
    for (int i = 1; i < blocks.size(); i++) {
      final BeaconState state = blocks.get(i).getState();
      for (UInt64 slot = blocks.get(i - 1).getSlot();
          slot.isLessThan(state.getSlot());
          slot = slot.increment()) {
        final Bytes32 stateRoot =
            state.getStateRoots().getElement(slot.mod(slotsPerHistoricalRoot).intValue());
        assertThat(database.getSlotForFinalizedStateRoot(stateRoot))
            .describedAs("state root of slot %s", slot)
            .contains(slot);
      }
      assertThat(database.getSlotForFinalizedStateRoot(state.hashTreeRoot()))
          .describedAs("state root of slot %s", state.getSlot())
          .contains(state.getSlot());
    }
  }

  /** The slot from which finalized states are served: the first key of the slot index. */
  private Optional<UInt64> earliestAvailableFinalizedStateSlot() {
    return dao().getEarliestStateDiffFinalizedNode().map(ColumnEntry::getKey);
  }

  /**
   * Checks the stored DAG with {@link Database#verifyStateDiffs()}: supernode reference counts,
   * supernode content, parent pointers, the reconstruction of the finalized anchor, and that every
   * stored node is retained.
   */
  private StateDiffVerificationReport assertStateDiffsVerify() {
    final StateDiffVerificationReport report = assertStateDiffsHaveNoProblems();
    assertThat(report.unretainedNodes()).describedAs("%s", report).contains(List.of());
    return report;
  }

  /**
   * Checks the stored DAG as {@link #assertStateDiffsVerify()} does, except for the retention of
   * the stored nodes, which is only a warning of the report.
   */
  private StateDiffVerificationReport assertStateDiffsHaveNoProblems() {
    final StateDiffVerificationReport report = database.verifyStateDiffs();
    assertThat(report.hasProblems()).describedAs("%s", report).isFalse();
    return report;
  }

  /**
   * {@code storage_state_diff_nodes_total{state}} of the current database, counted since it was
   * opened.
   */
  private long stateDiffNodeCount(final String state) {
    return storageSystem
        .getDatabaseMetricsSystem()
        .getLabelledCounterValue(TekuMetricCategory.STORAGE, "state_diff_nodes_total", state);
  }

  private StateDiffNodeMeta stateDiffNode(final Bytes32 blockRoot) {
    return StateDiffNodeMetaCodec.decode(dao().getStateDiffNodeMeta(blockRoot).orElseThrow());
  }

  /** The nodes needed to reconstruct {@code blockRoot}, following parent pointers to a snapshot. */
  private Set<Bytes32> stateDiffReconstructionChain(final Bytes32 blockRoot) {
    final Set<Bytes32> chain = new HashSet<>();
    Bytes32 current = blockRoot;
    while (true) {
      chain.add(current);
      final StateDiffNodeMeta record = stateDiffNode(current);
      if (record.snapshot()) {
        return chain;
      }
      current = record.parentNodeRoot();
    }
  }

  /**
   * The nodes prune and minimal mode keep, found apart from the retention code: the stored
   * metadata's parent pointers walked from the finalized checkpoint's root and from every root of
   * the stored hot block index, each walk ending at a snapshot or before a node that is not stored.
   */
  private Set<Bytes32> chainsOfTheAnchorAndTheHotBlocks() {
    final Set<Bytes32> walkStarts = new HashSet<>();
    walkStarts.add(dao().getFinalizedCheckpoint().orElseThrow().getRoot());
    try (final Stream<Map.Entry<Bytes32, BlockCheckpoints>> hotBlocks =
        dao().streamBlockCheckpoints()) {
      hotBlocks.forEach(hotBlock -> walkStarts.add(hotBlock.getKey()));
    }
    final Set<Bytes32> chains = new HashSet<>();
    for (final Bytes32 walkStart : walkStarts) {
      Bytes32 current = walkStart;
      Optional<Bytes> meta = dao().getStateDiffNodeMeta(current);
      while (meta.isPresent() && chains.add(current)) {
        final StateDiffNodeMeta decoded = StateDiffNodeMetaCodec.decode(meta.get());
        if (decoded.snapshot()) {
          break;
        }
        current = decoded.parentNodeRoot();
        meta = dao().getStateDiffNodeMeta(current);
      }
    }
    return chains;
  }

  private Map<Bytes32, UInt64> storedSupernodeRefCounts() {
    try (final Stream<ColumnEntry<Bytes32, UInt64>> counts =
        dao().streamStateSupernodeRefCounts()) {
      return counts.collect(Collectors.toMap(ColumnEntry::getKey, ColumnEntry::getValue));
    }
  }

  private Set<Bytes32> storedStateDiffNodeRoots() {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao().streamStateDiffNodeMeta()) {
      return nodes.map(ColumnEntry::getKey).collect(Collectors.toSet());
    }
  }

  /**
   * Checks that {@code pruneStateDiffs} fails with {@code message}, naming {@code
   * verify-state-diffs}, without writing: the stored nodes and the slot index are unchanged, and no
   * draining marker is set.
   */
  private void assertPruneStateDiffsWritesNothing(final String message) {
    final Set<Bytes32> nodes = storedStateDiffNodeRoots();
    final List<Map.Entry<UInt64, Bytes32>> index = indexEntries();

    assertThatThrownBy(() -> database.pruneStateDiffs(__ -> {}))
        .isInstanceOfSatisfying(
            DatabaseStorageException.class, e -> assertThat(e.isUnrecoverable()).isTrue())
        .hasMessageContaining(message)
        .hasMessageContaining("Nothing was written")
        .hasMessageContaining("teku debug-tools db verify-state-diffs");

    assertThat(storedStateDiffNodeRoots()).isEqualTo(nodes);
    assertThat(indexEntries()).isEqualTo(index).isNotEmpty();
    assertThat(dao().isStateDiffDraining()).isFalse();
  }

  /**
   * Deletes the payload of the node of {@code root} alone, through the store under the DAO: no DAO
   * call deletes one value of a node.
   */
  private void deleteStoredPayload(final Bytes32 root) {
    final KvStoreAccessor store = daoField("db", KvStoreAccessor.class);
    final SchemaCombined schema = daoField("schema", SchemaCombined.class);
    try (final KvStoreAccessor.KvStoreTransaction transaction = store.startTransaction()) {
      transaction.delete(schema.getColumnStateDiffNodePayloads(), root);
      transaction.commit();
    }
    assertThat(dao().getStateDiffNodePayload(root)).isEmpty();
    assertThat(dao().getStateDiffNodeMeta(root)).isPresent();
  }

  private <T> T daoField(final String name, final Class<T> type) {
    try {
      final Field field = CombinedKvStoreDao.class.getDeclaredField(name);
      field.setAccessible(true);
      return type.cast(field.get(dao()));
    } catch (final ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private void deleteStoredNodes(final Set<Bytes32> roots) {
    try (final KvStoreCombinedDao.HotUpdater updater = dao().hotUpdater()) {
      roots.forEach(updater::deleteStateDiffNode);
      updater.commit();
    }
    assertThat(storedStateDiffNodeRoots()).doesNotContainAnyElementsOf(roots);
  }

  /**
   * Stores a node for each given block, serving the epoch of its slot, chained from the genesis
   * anchor, through a storage update that bypasses the store. The store itself keys nodes by the
   * parent of the first block of each epoch, see {@code
   * stateDiffs_everyBlockStateRegeneratesAfterRestart}.
   */
  private void storeStateDiffNodesOnChain(final List<SignedBlockAndState> checkpointBlocks) {
    final List<Bytes32> ancestorCheckpointRoots = new ArrayList<>();
    ancestorCheckpointRoots.add(genesisBlockAndState.getRoot());
    for (final SignedBlockAndState checkpointBlock : checkpointBlocks) {
      storeStateDiffNode(
          checkpointBlock,
          spec.computeEpochAtSlot(checkpointBlock.getSlot()),
          List.copyOf(ancestorCheckpointRoots));
      ancestorCheckpointRoots.addFirst(checkpointBlock.getRoot());
    }
  }

  private void storeStateDiffNode(
      final SignedBlockAndState checkpointBlock,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    storeStateDiffNode(
        checkpointBlock.getRoot(), checkpointBlock.getState(), epoch, ancestorCheckpointRoots);
  }

  private void storeStateDiffNode(
      final Bytes32 root,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    database.update(
        new StorageUpdate(
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Map.of(
                root,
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
            false));
  }
}
