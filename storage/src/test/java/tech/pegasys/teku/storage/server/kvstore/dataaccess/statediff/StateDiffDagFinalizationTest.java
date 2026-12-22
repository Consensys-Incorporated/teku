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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.google.common.collect.Iterables;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.statediff.DiffLevels;
import tech.pegasys.teku.infrastructure.statediff.ParallelSupernodeHasher;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;

/**
 * Tests of what a finalization and the offline drain do to the stored DAG: the anchor's node, prune
 * and archive retention, the slot index and the draining marker. {@link StateDiffDagTest} tests the
 * node operations they are built on.
 */
class StateDiffDagFinalizationTest extends AbstractStateDiffDagTest {

  @Test
  void loadChainPrefixOfAnIntactChainIsItsChain() {
    buildChain(8);
    writeEpochs(0, 7);

    update(
        tx ->
            assertThat(dag.loadChainPrefix(tx.reader(), roots.get(7)))
                .isEqualTo(dag.loadChain(tx.reader(), roots.get(7)))
                .hasSize(8));
  }

  @Test
  void loadChainPrefixStopsBeforeAMissingNode() {
    buildChain(8);
    writeEpochs(0, 7);
    final List<ChainLink> chain = loadChain(roots.get(7));
    assertThat(chain).extracting(ChainLink::root).containsExactlyElementsOf(roots.reversed());
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(3)));

    update(
        tx ->
            assertThat(dag.loadChainPrefix(tx.reader(), roots.get(7)))
                .isEqualTo(chain.subList(0, 4)));
  }

  @Test
  void loadChainPrefixStopsBeforeANodeWhoseMetadataCannotBeDecoded() {
    buildChain(8);
    writeEpochs(0, 7);
    final List<ChainLink> chain = loadChain(roots.get(7));
    corruptMeta(roots.get(3));

    update(
        tx ->
            assertThat(dag.loadChainPrefix(tx.reader(), roots.get(7)))
                .isEqualTo(chain.subList(0, 4)));
  }

  /** The paths of a finalization that delete a node. */
  enum FinalizationPath {
    PRUNE_RETENTION_OF_A_DIFF,
    PRUNE_RETENTION_OF_A_SNAPSHOT,
    FORK_NODE_IN_PRUNE_MODE,
    FORK_NODE_IN_ARCHIVE_MODE
  }

  @ParameterizedTest
  @EnumSource(FinalizationPath.class)
  void everyFinalizationPathRejectsANodeWhoseListIsMissing(final FinalizationPath path) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 damaged =
        path == FinalizationPath.PRUNE_RETENTION_OF_A_SNAPSHOT ? nodes.snapshot() : nodes.diff();
    deleteRaw(schema.getColumnStateDiffNodeRefs(), damaged);
    final Consumer<StateDiffDagTransaction> finalization =
        switch (path) {
          // The other snapshot is the anchor: no walk reaches the snapshot and the diff
          case PRUNE_RETENTION_OF_A_DIFF, PRUNE_RETENTION_OF_A_SNAPSHOT ->
              tx ->
                  tx.onAnchorFinalized(
                      nodes.otherSnapshot(),
                      nodes.secondState(),
                      epoch(1),
                      List.of(),
                      FinalizedRetention.anchorAndHotChains(Set.of()));
          // The snapshot is the anchor and the diff above it does not stay hot
          case FORK_NODE_IN_PRUNE_MODE ->
              tx ->
                  tx.onAnchorFinalized(
                      nodes.snapshot(),
                      nodes.firstState(),
                      epoch(0),
                      List.of(),
                      FinalizedRetention.anchorAndHotChains(Set.of(nodes.otherSnapshot())));
          case FORK_NODE_IN_ARCHIVE_MODE ->
              tx ->
                  tx.onAnchorFinalized(
                      nodes.snapshot(),
                      nodes.firstState(),
                      epoch(0),
                      List.of(),
                      FinalizedRetention.history(List.of(), List.of(nodes.diff())));
        };
    final StoreContent before = storeContent(db);
    final Map<String, Long> metricsBefore = nodeAndSupernodeMetrics();

    // No list is rebuilt from the payload: the finalization stops and commits nothing
    assertThatThrownBy(() -> update(finalization))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(damaged.toHexString())
        .hasMessageContaining("its reference list is missing")
        .hasMessageContaining("verify-state-diffs");

    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeAndSupernodeMetrics()).isEqualTo(metricsBefore);
  }

  /** The stored bytes and count of the supernode {@code hash}, each empty when absent. */
  private List<Optional<?>> storedSupernode(final Bytes32 hash) {
    return List.of(dao.getStateSupernode(hash), dao.getStateSupernodeRefCount(hash));
  }

  /** The paths that delete a node: tests, prune retention, the archive fork path, the drain. */
  enum DeletePath {
    DELETE_NODE_IF_STORED,
    PRUNE_RETENTION,
    ARCHIVE_FORK_NODE,
    DRAIN
  }

  @ParameterizedTest
  @EnumSource(DeletePath.class)
  void everyDeletePathRejectsANodeWithUndecodableMetadata(final DeletePath path) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());
    final StoreContent before = storeContent(db);

    // The snapshot is the finalized anchor and the other snapshot stays hot: only the diff is
    // deleted
    assertThatThrownBy(
            () -> {
              switch (path) {
                case DELETE_NODE_IF_STORED -> update(tx -> tx.deleteNodeIfStored(nodes.diff()));
                case PRUNE_RETENTION ->
                    update(
                        tx ->
                            tx.onAnchorFinalized(
                                nodes.snapshot(),
                                nodes.firstState(),
                                epoch(0),
                                List.of(),
                                FinalizedRetention.anchorAndHotChains(
                                    Set.of(nodes.otherSnapshot()))));
                case ARCHIVE_FORK_NODE ->
                    update(
                        tx ->
                            tx.onAnchorFinalized(
                                nodes.snapshot(),
                                nodes.firstState(),
                                epoch(0),
                                List.of(),
                                FinalizedRetention.history(List.of(), List.of(nodes.diff()))));
                case DRAIN ->
                    dag.drain(
                        dao,
                        dao::hotUpdater,
                        nodes.snapshot(),
                        Set.of(nodes.otherSnapshot()),
                        __ -> {});
              }
            })
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(nodes.diff().toHexString())
        .hasMessageContaining("its metadata cannot be decoded")
        .hasMessageContaining("verify-state-diffs");

    // The drain finds it before it puts the marker
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeCount("deleted")).isZero();
  }

  @Test
  void archiveForkRootWhoseMetadataWasLostIsNoNodeAndKeepsItsLeftovers() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    deleteRaw(schema.getColumnStateDiffNodeMeta(), nodes.diff());
    final List<Optional<Bytes>> leftovers = storedValues(nodes.diff());
    final Map<Bytes32, List<Optional<?>>> supernodesBefore = new HashMap<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.otherSnapshot())) {
      supernodeHashes(root).forEach(hash -> supernodesBefore.put(hash, storedSupernode(hash)));
    }
    clearInvocations(db);

    update(
        tx ->
            tx.onAnchorFinalized(
                nodes.snapshot(),
                nodes.firstState(),
                epoch(0),
                List.of(),
                FinalizedRetention.history(List.of(), List.of(nodes.diff()))));

    // One read, of its metadata: its payload and reference list are neither read nor deleted, and
    // release nothing. A leak verify-state-diffs reports
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .filteredOn(nodes.diff()::equals)
        .hasSize(1);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(storedValues(nodes.diff())).isEqualTo(leftovers);
    supernodesBefore.forEach(
        (hash, supernode) -> assertThat(storedSupernode(hash)).isEqualTo(supernode));
    assertThat(nodeCount("deleted")).isZero();
  }

  @Test
  void archiveForkRootWithUndecodableMetadataAbortsAfterOneRead() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());
    final StoreContent before = storeContent(db);
    clearInvocations(db);

    assertThatThrownBy(
            () ->
                update(
                    tx ->
                        tx.onAnchorFinalized(
                            nodes.snapshot(),
                            nodes.firstState(),
                            epoch(0),
                            List.of(),
                            FinalizedRetention.history(List.of(), List.of(nodes.diff())))))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(nodes.diff().toHexString())
        .hasMessageContaining("its metadata cannot be decoded");

    // Present and undecodable is a node whose references are unknown: nothing else is read
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .filteredOn(nodes.diff()::equals)
        .hasSize(1);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(storeContent(db)).isEqualTo(before);
  }

  @Test
  void pruneRetentionAlongOneChainKeepsTheAnchorChainAndTheNodesAboveIt() {
    buildChain(40);
    writeEpochs(0, 39);

    // Every node above the anchor is hot and keeps its chain
    retain(5, hotAbove(5));
    assertStoredEpochs(range(0, 39));

    retain(20, hotAbove(20));
    final Set<Integer> afterAnchor20 = range(21, 39);
    afterAnchor20.addAll(Set.of(0, 16, 17, 18, 19, 20));
    assertStoredEpochs(afterAnchor20);

    retain(39, hotAbove(39));
    final Set<Integer> afterAnchor39 = range(32, 39);
    afterAnchor39.addAll(Set.of(0, 16));
    assertStoredEpochs(afterAnchor39);

    for (final int epoch : afterAnchor39) {
      assertReconstructs(epoch);
    }
  }

  @Test
  void pruneRetentionReadsTheAnchorChainByKeyAndEveryOtherNodeFromOneScan() {
    useEmptyDb(true);
    buildChain(21);
    writeEpochs(0, 20);
    retain(5, hotAbove(5));
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(20));
    clearInvocations(db);

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(20),
                states.get(20),
                epoch(20),
                ancestorsBefore(20),
                FinalizedRetention.anchorAndHotChains(Set.of())));

    // The anchor's chain is checked by key, each metadata once; every other node's metadata comes
    // from the one stream of the scan, and is not read again to delete the node
    final List<Object> metaReads = valueReads(db, schema.getColumnStateDiffNodeMeta());
    assertThat(metaReads).containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(metaReads).doesNotHaveDuplicates();
    assertThat(streams(db, schema.getColumnStateDiffNodeMeta())).isEqualTo(1);
    // A deleted node's references are released from its reference list, read once and checked
    // against its metadata: no payload is read
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(range(1, 15).stream().map(roots::get).toList());
    assertStoredEpochs(union(Set.of(0), range(16, 20)));
  }

  /** The chain of {@code root} as {@link StateDiffDag#loadChain} loads it. */
  private List<ChainLink> loadChain(final Bytes32 root) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      return dag.loadChain(dag.begin(dao, updater).reader(), root);
    }
  }

  @Test
  void pruneRetentionDropsTheOldSnapshotOnceTheAnchorChainEndsAtANewOne() {
    dag = new StateDiffDag(spec, DiffLevels.of(List.of(4L, 2L, 1L)), metricsSystem);
    buildChain(10);
    writeEpochs(0, 5);
    // A forced snapshot at epoch 6, as written for a new anchor
    update(
        tx ->
            tx.writeNode(
                roots.get(6), states.get(6), epoch(6), epoch(6), ancestorsBefore(6), true));
    writeEpochs(7, 9);
    assertThat(meta(roots.get(6)).snapshot()).isTrue();
    // The snapshot is a valid base for every level; epoch 8, the coarsest level, is a snapshot
    assertThat(meta(roots.get(7)).parentNodeRoot()).isEqualTo(roots.get(6));
    assertThat(meta(roots.get(8)).snapshot()).isTrue();

    retain(3, hotAbove(3));
    assertStoredEpochs(Set.of(0, 2, 3, 4, 5, 6, 7, 8, 9));

    retain(7, hotAbove(7));

    assertStoredEpochs(Set.of(6, 7, 8, 9));
    assertThat(isStored(roots.get(0))).isFalse();
    for (int epoch = 6; epoch < 10; epoch++) {
      assertReconstructs(epoch);
    }
  }

  @Test
  void pruneRetentionDropsTheNodesALateAnchorNodeSkips() {
    buildChain(11);
    writeEpochs(0, 9);
    retain(5, hotAbove(5));
    assertStoredEpochs(range(0, 9));

    // The node of epoch 10 was skipped; finalization creates it against the previous anchor, so
    // its parent, its previous node, skips the nodes of epochs 6..9
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(10),
                states.get(10),
                epoch(10),
                List.of(roots.get(5)),
                FinalizedRetention.anchorAndHotChains(Set.of())));
    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertStoredEpochs(union(range(0, 5), Set.of(10)));
    assertThat(dag.reconstructionChain(dao, roots.get(10)))
        .containsExactly(
            roots.get(10),
            roots.get(5),
            roots.get(4),
            roots.get(3),
            roots.get(2),
            roots.get(1),
            roots.get(0));
    assertReconstructs(10);
    assertDagConsistent();
  }

  @Test
  void pruneRetentionKeepsTheParentOfAHotNodeWhenTheAnchorNodeIsCreatedLate() {
    buildChain(7);
    writeEpochs(0, 4);
    retain(2, hotAbove(2));
    // The node of epoch 5 was skipped, so the node of epoch 6 diffs against epoch 4
    update(
        tx ->
            tx.writeNode(
                roots.get(6), states.get(6), epoch(6), epoch(6), ancestorsBefore(6), false));
    assertThat(meta(roots.get(6)).parentNodeRoot()).isEqualTo(roots.get(4));

    // Finalizing epoch 5 creates its node from its finalized ancestors, down to the previous anchor
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(5),
                states.get(5),
                epoch(5),
                List.of(roots.get(4), roots.get(3), roots.get(2)),
                FinalizedRetention.anchorAndHotChains(Set.of(roots.get(6)))));

    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(meta(roots.get(5)).parentNodeRoot()).isEqualTo(roots.get(4));
    assertStoredEpochs(range(0, 6));
    assertReconstructs(6);
    assertDagConsistent();

    // The next anchor move drops the node of epoch 5 alone
    retain(6, hotAbove(6));
    assertStoredEpochs(Set.of(0, 1, 2, 3, 4, 6));
    assertReconstructs(6);
  }

  @Test
  void pruneRetentionKeepsTheParentOfAHotNodeWhenACoarseAnchorNodeIsCreatedLate() {
    buildChain(19);
    writeEpochs(0, 15);
    retain(14, hotAbove(14));
    // The node of epoch 16 was skipped, so the node of epoch 17 diffs against epoch 15
    update(
        tx ->
            tx.writeNode(
                roots.get(17), states.get(17), epoch(17), epoch(17), ancestorsBefore(17), false));
    assertThat(meta(roots.get(17)).parentNodeRoot()).isEqualTo(roots.get(15));

    // Finalizing epoch 16, a coarse epoch, creates its node late, at the finest level: at the
    // level of epoch 16 its parent would be the genesis snapshot
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(16),
                states.get(16),
                epoch(16),
                ancestorsBefore(16),
                FinalizedRetention.anchorAndHotChains(Set.of(roots.get(17)))));

    final StateDiffNodeMeta late = meta(roots.get(16));
    assertThat(late.snapshot()).isFalse();
    assertThat(late.level()).isEqualTo(3);
    assertThat(late.parentNodeRoot()).isEqualTo(roots.get(15));
    assertReconstructs(16);
    assertReconstructs(17);
    assertDagConsistent();

    // The next two finalizations load every chain they need
    retain(17, hotAbove(17));
    assertStoredEpochs(union(range(0, 15), Set.of(17)));
    assertReconstructs(17);
    writeEpochs(18, 18);
    assertThat(meta(roots.get(18)).parentNodeRoot()).isEqualTo(roots.get(17));
    retain(18, hotAbove(18));
    assertStoredEpochs(union(range(0, 15), Set.of(17, 18)));
    assertReconstructs(18);
  }

  @Test
  void pruneRetentionKeepsExactlyTheChainsOfTheAnchorAndTheHotNodes() {
    buildChain(21);
    writeEpochs(0, 20);
    // A fork node of epoch 19 beside the canonical one
    final Bytes32 fork = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                fork,
                withChangedValidator(states.get(19)),
                epoch(19),
                epoch(19),
                ancestorsBefore(19),
                false));
    assertThat(meta(fork).parentNodeRoot()).isEqualTo(roots.get(18));

    finalizeAndAssertStoredAreExactlyTheChains(5, union(rootsOf(range(6, 20)), Set.of(fork)));
    assertThat(storedNodeCount()).isEqualTo(22);
    // Node 18 is not hot itself, and node 19 is in its chain
    finalizeAndAssertStoredAreExactlyTheChains(17, Set.of(roots.get(19), roots.get(20), fork));
    // The fork is pruned
    finalizeAndAssertStoredAreExactlyTheChains(18, Set.of(roots.get(20)));

    assertStoredEpochs(union(Set.of(0), range(16, 20)));
    assertThat(isStored(fork)).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(16);
    assertReconstructs(18);
    assertReconstructs(20);
  }

  /**
   * Finalizes {@code anchorEpoch} in prune mode with {@code hotRoots}, then checks that the stored
   * nodes are exactly the chains, as they were before, of the anchor and of the hot roots.
   */
  private void finalizeAndAssertStoredAreExactlyTheChains(
      final int anchorEpoch, final Set<Bytes32> hotRoots) {
    final Set<Bytes32> expected =
        new HashSet<>(dag.reconstructionChain(dao, roots.get(anchorEpoch)));
    hotRoots.forEach(root -> expected.addAll(dag.reconstructionChain(dao, root)));

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(anchorEpoch),
                states.get(anchorEpoch),
                epoch(anchorEpoch),
                ancestorsBefore(anchorEpoch),
                FinalizedRetention.anchorAndHotChains(hotRoots)));

    assertThat(storedNodeRoots()).isEqualTo(expected);
    assertDagConsistent();
  }

  @Test
  void pruneRetentionKeepsABaseThatOnlyAHotNodeUses() {
    buildChain(18);
    writeEpochs(0, 15);
    // The branch of node 17 has no checkpoint block at epoch 16: node 17 diffs against node 15
    update(
        tx ->
            tx.writeNode(
                roots.get(17), states.get(17), epoch(17), epoch(17), ancestorsBefore(16), false));
    writeEpochs(16, 16);
    assertThat(meta(roots.get(17)).parentNodeRoot()).isEqualTo(roots.get(15));
    // Node 16, coarser, diffs against the snapshot: nodes 1 to 15 are in the chain of node 17 only
    assertThat(dag.reconstructionChain(dao, roots.get(16)))
        .containsExactly(roots.get(16), roots.get(0));

    retain(16, Set.of(17));

    assertStoredEpochs(range(0, 17));
    // Also from its whole chain, as after a restart
    assertReconstructs(17);
  }

  @Test
  void pruneRetentionSeesNodesWrittenInTheSameTransaction() {
    buildChain(18);
    writeEpochs(0, 16);
    final Bytes32 stray = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                stray,
                withChangedValidator(states.get(16)),
                epoch(16),
                epoch(16),
                ancestorsBefore(16),
                false));
    final Bytes32 fork = dataStructureUtil.randomBytes32();

    update(
        tx -> {
          // A hot node written in the finalizing transaction, whose chain runs through nodes 15 to
          // 1, below the anchor's chain; a fork node written beside it, which does not stay hot
          tx.writeNode(
              roots.get(17), states.get(17), epoch(17), epoch(17), ancestorsBefore(16), false);
          tx.writeNode(
              fork,
              withChangedValidator(states.get(17)),
              epoch(17),
              epoch(17),
              ancestorsBefore(16),
              false);
          tx.deleteNodeIfStored(stray);

          // The scan merges the transaction's writes and deletions into the stored metadata
          final Map<Bytes32, Bytes> scanned = tx.scanNodes();
          assertThat(scanned.keySet())
              .containsExactlyInAnyOrderElementsOf(union(rootsOf(range(0, 17)), Set.of(fork)));
          assertThat(Optional.of(scanned.get(roots.get(17))))
              .isEqualTo(tx.reader().getEncodedMeta(roots.get(17)));
          assertThat(dao.getStateDiffNodeMeta(roots.get(17))).isEmpty();

          tx.onAnchorFinalized(
              roots.get(16),
              states.get(16),
              epoch(16),
              ancestorsBefore(16),
              FinalizedRetention.anchorAndHotChains(Set.of(roots.get(17))));
        });

    assertThat(meta(roots.get(17)).parentNodeRoot()).isEqualTo(roots.get(15));
    assertStoredEpochs(range(0, 17));
    assertThat(isStored(fork)).isFalse();
    assertThat(isStored(stray)).isFalse();
    assertReconstructs(17);
    assertDagConsistent();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void pruneRetentionAbortsOnAnUndecodableNodeOutsideTheRetainedSet(final boolean onAHotChain) {
    buildChain(21);
    writeEpochs(0, 20);
    corruptMeta(roots.get(10));
    // Node 11's chain runs through node 10: its walk stops before node 10, which is not retained
    assertThat(meta(roots.get(11)).parentNodeRoot()).isEqualTo(roots.get(10));
    final Set<Bytes32> hotRoots = onAHotChain ? Set.of(roots.get(11)) : Set.of();
    final StoreContent before = storeContent(db);

    assertThatThrownBy(
            () ->
                update(
                    tx ->
                        tx.onAnchorFinalized(
                            roots.get(20),
                            states.get(20),
                            epoch(20),
                            ancestorsBefore(20),
                            FinalizedRetention.anchorAndHotChains(hotRoots))))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(roots.get(10).toHexString())
        .hasMessageContaining("its metadata cannot be decoded")
        .hasMessageContaining("verify-state-diffs");

    // No node deleted, no count changed
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeCount("deleted")).isZero();
  }

  @Test
  void missingLinkOnAHotChainKeepsTheReadablePrefixAndTheFinalizationCommits() {
    buildChain(19);
    writeEpochs(0, 15);
    // Branch S has no checkpoint block at epoch 16: its node diffs against node 15, an older base
    // than the anchor's
    final Bytes32 sibling = dataStructureUtil.randomBytes32();
    final BeaconState siblingState = withChangedValidator(states.get(17));
    update(
        tx ->
            tx.writeNode(sibling, siblingState, epoch(17), epoch(17), ancestorsBefore(16), false));
    writeEpochs(16, 16);
    // Branch B: node P of epoch 17 on node 16, node B of epoch 18 on node P
    final Bytes32 lostParent = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                lostParent, states.get(17), epoch(17), epoch(17), ancestorsBefore(17), false));
    final Bytes32 broken = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                broken,
                states.get(18),
                epoch(18),
                epoch(18),
                prepend(lostParent, ancestorsBefore(17)),
                false));
    assertThat(meta(sibling).parentNodeRoot()).isEqualTo(roots.get(15));
    assertThat(meta(broken).parentNodeRoot()).isEqualTo(lostParent);
    // P is lost
    updateDao(updater -> updater.deleteStateDiffNode(lostParent));
    final Set<Bytes32> hotRoots = Set.of(sibling, broken);

    // Two finalizations commit
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(16),
                states.get(16),
                epoch(16),
                ancestorsBefore(16),
                FinalizedRetention.anchorAndHotChains(hotRoots)));
    writeEpochs(17, 17);
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(17),
                states.get(17),
                epoch(17),
                ancestorsBefore(17),
                FinalizedRetention.anchorAndHotChains(hotRoots)));

    // The broken walk keeps the node above its missing link; the sibling keeps its whole chain
    assertThat(isStored(broken)).isTrue();
    assertStoredEpochs(range(0, 17));
    assertCountsExact();
    // With nothing cached, as after a reopen
    assertThat(uncachedDag().reconstruct(dao, sibling).orElseThrow().hashTreeRoot())
        .isEqualTo(siblingState.hashTreeRoot());
    assertThat(uncachedDag().reconstructUnreported(dao, sibling).orElseThrow().hashTreeRoot())
        .isEqualTo(siblingState.hashTreeRoot());
    assertUnreadableAndReported(broken);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void lateAnchorWithoutANodeIsCreatedAsADiffAtTheFinestLevelAndCommits(final boolean archive) {
    useEmptyDb(true);
    buildChain(17);
    writeEpochs(0, 15);
    final int finestLevel = dag.levels().levelCount() - 1;
    assertThat(dag.levels().maxLevelInRange(epoch(16), epoch(16))).isNotEqualTo(finestLevel);
    clearInvocations(db);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(16),
                  states.get(16),
                  epoch(16),
                  ancestorsBefore(16),
                  archive
                      ? FinalizedRetention.history(roots.subList(1, 16), List.of())
                      : FinalizedRetention.anchorAndHotChains(Set.of())));

      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    final StateDiffNodeMeta created = meta(roots.get(16));
    assertThat(created.snapshot()).isFalse();
    assertThat(created.level()).isEqualTo(finestLevel);
    assertThat(created.parentNodeRoot()).isEqualTo(roots.get(15));
    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(snapshots("forced")).isZero();
    // The diff base, node 15, is cached: its chain is checked by metadata, no payload is read
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertReconstructs(16);
    assertDagConsistent();
  }

  /** How a link of a chain is broken in the anchor tests. */
  enum LinkDamage {
    MISSING("Missing parent node "),
    UNDECODABLE("Corrupt state diff node metadata "),
    /** The payload alone: the metadata, by which chains are walked, is intact. */
    PAYLOAD_LOST("");

    /** What the failure of a broken anchor chain says of the link, followed by its root. */
    private final String failure;

    LinkDamage(final String failure) {
      this.failure = failure;
    }
  }

  /** Breaks the node of {@code root} as {@code damage} says. */
  private void damageLink(final Bytes32 root, final LinkDamage damage) {
    switch (damage) {
      case MISSING -> updateDao(updater -> updater.deleteStateDiffNode(root));
      case UNDECODABLE -> corruptMeta(root);
      case PAYLOAD_LOST -> deleteRaw(schema.getColumnStateDiffNodePayloads(), root);
    }
  }

  static Stream<Arguments> brokenChainsOfAStoredAnchor() {
    final List<Arguments> arguments = new ArrayList<>();
    for (final LinkDamage damage : List.of(LinkDamage.MISSING, LinkDamage.UNDECODABLE)) {
      for (final boolean directlyUnderTheAnchor : List.of(true, false)) {
        for (final boolean archive : List.of(false, true)) {
          arguments.add(Arguments.of(damage, directlyUnderTheAnchor, archive));
        }
      }
    }
    return arguments.stream();
  }

  @ParameterizedTest(name = "{0}, directly under the anchor: {1}, archive: {2}")
  @MethodSource("brokenChainsOfAStoredAnchor")
  void storedAnchorWithABrokenChainAbortsAndIsNotReplaced(
      final LinkDamage damage, final boolean directlyUnderTheAnchor, final boolean archive) {
    buildChain(10);
    writeEpochs(0, 9);
    final Bytes32 anchor = roots.get(7);
    assertThat(dag.reconstructionChain(dao, anchor))
        .containsExactly(
            anchor,
            roots.get(6),
            roots.get(5),
            roots.get(4),
            roots.get(3),
            roots.get(2),
            roots.get(1),
            roots.get(0));
    final Bytes32 broken = directlyUnderTheAnchor ? roots.get(6) : roots.get(3);
    damageLink(broken, damage);

    assertFinalizationAbortsCommittingNothing(
        anchor,
        archive
            ? FinalizedRetention.history(roots.subList(4, 8), List.of())
            : FinalizedRetention.anchorAndHotChains(rootsOf(Set.of(8, 9))),
        broken,
        damage.failure);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void storedAnchorWhoseOwnMetadataCannotBeDecodedAbortsAndIsNotReplaced(final boolean archive) {
    buildChain(10);
    writeEpochs(0, 9);
    final Bytes32 anchor = roots.get(7);
    corruptMeta(anchor);

    assertFinalizationAbortsCommittingNothing(
        anchor,
        archive
            ? FinalizedRetention.history(roots.subList(4, 8), List.of())
            : FinalizedRetention.anchorAndHotChains(rootsOf(Set.of(8, 9))),
        anchor,
        LinkDamage.UNDECODABLE.failure);
  }

  /**
   * Finalizes {@code anchor}, the node of epoch 7, with {@code retention}, and checks that it fails
   * naming the anchor, {@code failure} followed by the {@code broken} link, which the failure of
   * the chain walk says and is the cause of, and {@code verify-state-diffs}, and that nothing is
   * committed or published and nothing is logged: the anchor's node is not replaced.
   */
  private void assertFinalizationAbortsCommittingNothing(
      final Bytes32 anchor,
      final FinalizedRetention retention,
      final Bytes32 broken,
      final String failure) {
    final StoreContent before = storeContent(db);
    final Map<String, Long> metricsBefore = nodeAndSupernodeMetrics();

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      assertThatThrownBy(
              () ->
                  update(
                      tx ->
                          tx.onAnchorFinalized(
                              anchor, states.get(7), epoch(7), ancestorsBefore(7), retention)))
          .isInstanceOf(DatabaseInconsistencyException.class)
          .hasMessageContaining("anchor " + anchor)
          .hasMessageContaining("its chain is broken (" + failure + broken)
          .hasMessageContaining("its node is not replaced")
          .hasMessageContaining("verify-state-diffs")
          .cause()
          .isInstanceOf(StateDiffVerificationException.class)
          .hasMessageStartingWith(failure + broken);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }

    // The store byte for byte, the anchor's node included
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeAndSupernodeMetrics()).isEqualTo(metricsBefore);
    assertThat(snapshots("forced")).isZero();
  }

  static Stream<Arguments> lateAnchorsWhoseDiffBaseCannotBeHad() {
    return Stream.of(
        // The diff base, node 15, is not cached and its reconstruction fails
        Arguments.of(LinkDamage.MISSING, false, false),
        Arguments.of(LinkDamage.MISSING, false, true),
        Arguments.of(LinkDamage.UNDECODABLE, false, true),
        Arguments.of(LinkDamage.PAYLOAD_LOST, false, false),
        Arguments.of(LinkDamage.PAYLOAD_LOST, false, true),
        // The diff base is cached, and the stored chain below it is broken
        Arguments.of(LinkDamage.MISSING, true, false),
        Arguments.of(LinkDamage.MISSING, true, true),
        Arguments.of(LinkDamage.UNDECODABLE, true, true));
  }

  /**
   * The late anchor of epoch 16, whose previous node is node 15, on a chain broken at node 14. In
   * prune mode an undecodable node 14 would stop the finalization at its delete, as {@link
   * #pruneRetentionAbortsOnAnUndecodableNodeOutsideTheRetainedSet} shows; it is run in archive mode
   * only.
   */
  @ParameterizedTest(name = "{0}, base cached: {1}, archive: {2}")
  @MethodSource("lateAnchorsWhoseDiffBaseCannotBeHad")
  void lateAnchorWhoseDiffBaseCannotBeHadIsWrittenAsASnapshotAtTheLevelOfItsEpoch(
      final LinkDamage damage, final boolean baseCached, final boolean archive) {
    useEmptyDb(true);
    buildChain(17);
    writeEpochs(0, 15);
    final int level = dag.levels().maxLevelInRange(epoch(16), epoch(16));
    assertThat(level).isEqualTo(2).isNotEqualTo(dag.levels().levelCount() - 1);
    final Bytes32 anchor = roots.get(16);
    final Bytes32 damaged = roots.get(14);
    assertThat(meta(roots.get(15)).parentNodeRoot()).isEqualTo(damaged);
    damageLink(damaged, damage);
    if (!baseCached) {
      // As after a restart
      dag = uncachedDag();
    }
    assertThat(dag.baseCache().find(roots.get(15)).isPresent()).isEqualTo(baseCached);
    final List<List<Optional<Bytes>>> chainBefore =
        roots.subList(0, 16).stream().map(this::storedValues).toList();
    clearInvocations(db);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      // No exception: the finalization commits
      update(
          tx ->
              tx.onAnchorFinalized(
                  anchor,
                  states.get(16),
                  epoch(16),
                  ancestorsBefore(16),
                  archive
                      ? FinalizedRetention.history(List.of(), List.of())
                      : FinalizedRetention.anchorAndHotChains(Set.of())));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(anchor.toHexString())
                      .contains("writing it as a snapshot"));
    }

    final StateDiffNodeMeta written = meta(anchor);
    assertThat(written.snapshot()).isTrue();
    assertThat(written.level()).isEqualTo(level);
    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(snapshots("forced")).isEqualTo(1);
    assertReconstructs(16);
    // The damaged node is not read again: its metadata at most once, its payload at most once
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .filteredOn(damaged::equals)
        .hasSizeLessThanOrEqualTo(1);
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .filteredOn(damaged::equals)
        .hasSizeLessThanOrEqualTo(damage == LinkDamage.PAYLOAD_LOST ? 1 : 0);
    if (archive) {
      // Nothing below the anchor is rewritten or deleted
      assertThat(roots.subList(0, 16).stream().map(this::storedValues).toList())
          .isEqualTo(chainBefore);
      assertThat(indexEntries()).containsExactly(entry(written.stateSlot(), anchor));
    } else {
      // The anchor alone is its chain: retention deletes what no walk reaches, by the delete rule
      assertStoredEpochs(Set.of(16));
    }

    // The three values of a snapshot of the anchor's state written directly at that level
    final List<Optional<Bytes>> stored = storedValues(anchor);
    useEmptyDb(false);
    update(tx -> tx.writeNode(anchor, states.get(16), "16..16", level, List.of(), true));
    assertThat(stored).isEqualTo(storedValues(anchor));
  }

  @Test
  void historyIndexSkipsARootWithoutMetadataAndAbortsOnMetadataThatCannotBeDecoded() {
    buildChain(17);
    writeEpochs(0, 16);
    final Bytes32 noNode = dataStructureUtil.randomBytes32();

    // A newly finalized root without metadata has no node: no entry, and the finalization commits
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(8),
                states.get(8),
                epoch(8),
                ancestorsBefore(8),
                FinalizedRetention.history(prepend(noNode, roots.subList(1, 8)), List.of())));

    final Map<UInt64, Bytes32> expected = new HashMap<>();
    for (int epoch = 1; epoch <= 8; epoch++) {
      expected.put(states.get(epoch).getSlot(), roots.get(epoch));
    }
    assertThat(indexEntries()).isEqualTo(expected);

    // A newly finalized root whose metadata cannot be decoded: not on the anchor's chain, so the
    // index is what meets it
    corruptMeta(roots.get(10));
    assertThat(dag.reconstructionChain(dao, roots.get(16))).doesNotContain(roots.get(10));
    final StoreContent before = storeContent(db);

    assertThatThrownBy(
            () ->
                update(
                    tx ->
                        tx.onAnchorFinalized(
                            roots.get(16),
                            states.get(16),
                            epoch(16),
                            ancestorsBefore(16),
                            FinalizedRetention.history(
                                prepend(noNode, roots.subList(9, 16)), List.of()))))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(roots.get(10).toHexString())
        .hasMessageContaining("its metadata cannot be decoded")
        .hasMessageContaining("verify-state-diffs");

    // Not one entry of the finalization is committed, those of the sound roots included
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(indexEntries()).isEqualTo(expected);
  }

  @Test
  void anchorChainWithALostPayloadIsNotLookedForByAFinalization() {
    buildChain(10);
    writeEpochs(0, 9);
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(3));

    // In prune mode, then in archive mode
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(7),
                states.get(7),
                epoch(7),
                ancestorsBefore(7),
                FinalizedRetention.anchorAndHotChains(rootsOf(Set.of(8, 9)))));
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(8),
                states.get(8),
                epoch(8),
                ancestorsBefore(8),
                FinalizedRetention.history(List.of(roots.get(8)), List.of())));

    // Both commit: the anchor's chain is whole by metadata
    assertThat(nodeCount("written")).isEqualTo(10);
    assertThat(storedNodeRoots()).isEqualTo(rootsOf(range(0, 9)));
    assertThatThrownBy(() -> uncachedDag().reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("State diff node " + roots.get(3) + " has metadata and no payload");
  }

  @Test
  void discardedFlushPublishesNoLateAnchorCreation() {
    buildChain(3);
    writeEpochs(0, 1);
    final long written = nodeCount("written");

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.onAnchorFinalized(
          roots.get(2),
          states.get(2),
          epoch(2),
          ancestorsBefore(2),
          FinalizedRetention.anchorAndHotChains(Set.of()));
      transaction.flushToUpdater();
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(roots.get(2))).isFalse();
    assertThat(nodeCount("anchor_created_late")).isZero();
    assertThat(nodeCount("written")).isEqualTo(written);
    assertThat(dag.baseCache().find(roots.get(2))).isEmpty();
  }

  @Test
  void resolvesCoarseParentAfterRetention() {
    buildChain(65);
    writeEpochs(0, 39);
    retain(39, hotAbove(39));
    assertStoredEpochs(union(Set.of(0, 16), range(32, 39)));

    writeEpochs(40, 48);

    assertThat(meta(roots.get(48)).snapshot()).isFalse();
    assertThat(meta(roots.get(48)).parentNodeRoot()).isEqualTo(roots.get(32));

    // The walk from 63 must cross 47..33, whose predecessors 31..17 were deleted
    writeEpochs(49, 64);

    final StateDiffNodeMeta record64 = meta(roots.get(64));
    assertThat(record64.level()).isEqualTo(1);
    assertThat(record64.snapshot()).isFalse();
    assertThat(record64.parentNodeRoot()).isEqualTo(roots.get(0));
    // Only the first node, at the coarsest level, is a snapshot
    assertThat(snapshots("periodic")).isEqualTo(1);
    assertThat(snapshots("no_parent") + snapshots("forced") + snapshots("milestone")).isZero();
    assertReconstructs(64);
    assertDagConsistent();
  }

  @Test
  void historyRetentionKeepsEveryNode() {
    buildChain(21);
    writeEpochs(0, 20);

    retainHistory(20, List.copyOf(range(1, 20)), List.of());

    assertStoredEpochs(range(0, 20));
  }

  @Test
  void finalizationThatWritesNoNodeReadsNoPayload() {
    useEmptyDb(true);
    buildChain(21);
    writeEpochs(0, 20);
    final long written = nodeCount("written");
    final List<Bytes32> pruneAnchorChain = dag.reconstructionChain(dao, roots.get(18));
    // Most hot blocks have no node
    final Bytes32 hotWithoutNode = dataStructureUtil.randomBytes32();
    clearInvocations(db);

    // Prune mode: nodes 1 to 15 leave the retained set
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(18),
                states.get(18),
                epoch(18),
                ancestorsBefore(18),
                FinalizedRetention.anchorAndHotChains(
                    union(rootsOf(Set.of(19, 20)), Set.of(hotWithoutNode)))));

    // A hot root without a node is read by key from no column
    final List<Object> keysRead =
        mockingDetails(db).getInvocations().stream()
            .filter(
                invocation ->
                    invocation.getMethod().getName().equals("get")
                        && invocation.getArguments().length == 2)
            .map(invocation -> invocation.getArguments()[1])
            .toList();
    assertThat(keysRead).isNotEmpty().doesNotContain(hotWithoutNode);

    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    // The anchor's chain by key, each metadata once; the other metadata from one stream
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(pruneAnchorChain);
    assertThat(streams(db, schema.getColumnStateDiffNodeMeta())).isEqualTo(1);
    // One reference list per deleted node
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(rootsOf(range(1, 15)));
    assertThat(nodeCount("written")).isEqualTo(written);
    assertStoredEpochs(union(Set.of(0), range(16, 20)));

    // Archive mode, on a new store holding the same nodes
    useEmptyDb(true);
    writeEpochs(0, 20);
    final long writtenInArchive = nodeCount("written");
    final List<Bytes32> archiveAnchorChain = dag.reconstructionChain(dao, roots.get(20));
    final Bytes32 noNode = dataStructureUtil.randomBytes32();
    clearInvocations(db);

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(20),
                states.get(20),
                epoch(20),
                ancestorsBefore(20),
                FinalizedRetention.history(
                    List.of(roots.get(17), roots.get(18), roots.get(19), noNode), List.of())));

    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    // Without a fork root, no reference list is read
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
    // The anchor's chain, which holds the newly finalized nodes, and the root without a node
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(prepend(noNode, archiveAnchorChain));
    assertThat(streams(db, schema.getColumnStateDiffNodeMeta())).isZero();
    assertThat(nodeCount("written")).isEqualTo(writtenInArchive);
    assertThat(indexEntries().values())
        .containsExactlyInAnyOrder(roots.get(17), roots.get(18), roots.get(19), roots.get(20));
    assertStoredEpochs(range(0, 20));
  }

  @Test
  void historyRetentionIndexesTheAnchorAndNewlyFinalizedNodesByStateSlot() {
    buildChain(21);
    writeEpochs(0, 20);
    final Bytes32 noNode = dataStructureUtil.randomBytes32();

    // The anchor is indexed though it is not among the newly finalized roots
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(20),
                states.get(20),
                epoch(20),
                ancestorsBefore(20),
                FinalizedRetention.history(prepend(noNode, roots.subList(0, 20)), List.of())));

    final Map<UInt64, Bytes32> expected = new HashMap<>();
    for (int epoch = 0; epoch <= 20; epoch++) {
      expected.put(states.get(epoch).getSlot(), roots.get(epoch));
    }
    assertThat(indexEntries()).isEqualTo(expected);
    assertStoredEpochs(range(0, 20));
    assertThat(
            dao.getStateDiffFinalizedNodeAtOrBefore(states.get(20).getSlot().decrement())
                .map(ColumnEntry::getValue))
        .contains(roots.get(19));

    // A root without a node gets no entry
    update(
        tx -> {
          assertThat(tx.indexFinalizedNode(noNode)).isFalse();
          assertThat(tx.indexFinalizedNode(roots.get(3))).isTrue();
        });
    assertThat(indexEntries()).isEqualTo(expected);
  }

  @Test
  void historyIndexKeyIsTheStatesSlotWhenTheStateIsPastItsBlock() {
    buildChain(2);
    writeEpochs(0, 0);
    // The checkpoint block of epoch 1 is at its first slot; the anchor's state, as a checkpoint
    // sync anchor's may be, is advanced three slots past it
    final UInt64 blockSlot = spec.computeStartSlotAtEpoch(epoch(1));
    final BeaconState advanced = processToSlot(states.get(1), blockSlot.plus(3));

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(1),
                advanced,
                epoch(1),
                List.of(roots.get(0)),
                FinalizedRetention.history(List.of(roots.get(0)), List.of())));

    assertThat(meta(roots.get(1)).stateSlot()).isEqualTo(blockSlot.plus(3));
    assertThat(indexEntries())
        .containsExactly(
            entry(states.get(0).getSlot(), roots.get(0)), entry(blockSlot.plus(3), roots.get(1)));
    // A slot between the block's and the state's is not the anchor's
    assertThat(
            dao.getStateDiffFinalizedNodeAtOrBefore(blockSlot.plus(2)).map(ColumnEntry::getValue))
        .contains(roots.get(0));
    assertReconstructs(roots.get(1), advanced);
  }

  @Test
  void historyRetentionDeletesPrunedForkNodesAndProbesTheOthersByMetadataAlone() {
    useEmptyDb(true);
    buildChain(6);
    writeEpochs(0, 5);
    final Bytes32 fork = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                fork,
                withChangedValidator(states.get(5)),
                epoch(5),
                epoch(5),
                ancestorsBefore(5),
                false));
    final Bytes32 noNode = dataStructureUtil.randomBytes32();
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(4));
    clearInvocations(db);

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(4),
                states.get(4),
                epoch(4),
                ancestorsBefore(4),
                FinalizedRetention.history(List.of(), List.of(fork, noNode))));

    // A pruned fork root without a node: its metadata alone; one with a node: its metadata and
    // its reference list, no payload
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).containsExactly(fork);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(prepend(fork, prepend(noNode, anchorChain)));
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(isStored(fork)).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertStoredEpochs(range(0, 5));
    assertReconstructs(5);
    assertDagConsistent();
  }

  /**
   * How a root given as a pruned fork root is also finalized by the move to the anchor of epoch 4:
   * the two enter the set of finalized roots that retention keeps differently.
   */
  enum FinalizedRole {
    /** The anchor itself, not among the newly finalized roots. */
    ANCHOR(4),
    /** A root below the anchor, among the newly finalized roots. */
    NEWLY_FINALIZED_NON_ANCHOR(3);

    private final int epoch;

    FinalizedRole(final int epoch) {
      this.epoch = epoch;
    }
  }

  @ParameterizedTest
  @EnumSource(FinalizedRole.class)
  void historyRetentionKeepsAFinalizedNodeAlsoGivenAsAPrunedFork(final FinalizedRole role) {
    buildChain(6);
    writeEpochs(0, 5);
    final Bytes32 conflicting = roots.get(role.epoch);
    final List<Integer> newlyFinalizedEpochs =
        role == FinalizedRole.ANCHOR ? List.of() : List.of(role.epoch);
    // A pruned fork root only
    final Bytes32 fork = roots.get(5);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(4),
                  states.get(4),
                  epoch(4),
                  ancestorsBefore(4),
                  FinalizedRetention.history(
                      newlyFinalizedEpochs.stream().map(roots::get).toList(),
                      List.of(conflicting, fork))));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(conflicting.toHexString())
                      .contains("both as a pruned fork block and as finalized"));
    }

    // The conflicting node stays stored, indexed and reconstructible; the fork's is deleted
    assertThat(isStored(fork)).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertStoredEpochs(range(0, 4));
    final Map<UInt64, Bytes32> expectedIndex = new LinkedHashMap<>();
    Stream.concat(newlyFinalizedEpochs.stream(), Stream.of(4))
        .forEach(epoch -> expectedIndex.put(states.get(epoch).getSlot(), roots.get(epoch)));
    assertThat(indexEntries()).containsExactlyEntriesOf(expectedIndex);
    assertReconstructs(role.epoch);
    assertDagConsistent();
  }

  @Test
  void drainLeavesOnlyTheRetainedChainsAnEmptyIndexAndNoMarker() {
    useEmptyDb(true);
    buildChain(40);
    writeEpochs(0, 39);
    indexEveryNode();
    final Set<Bytes32> hotRoots =
        Set.of(roots.get(35), roots.get(39), dataStructureUtil.randomBytes32());
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(30));
    final Set<Bytes32> retained = new HashSet<>(anchorChain);
    retained.addAll(dag.reconstructionChain(dao, roots.get(35)));
    retained.addAll(dag.reconstructionChain(dao, roots.get(39)));
    final List<Bytes32> deleted = roots.stream().filter(root -> !retained.contains(root)).toList();
    assertThat(deleted).hasSizeBetween(1, StateDiffDag.DELETION_BATCH_NODES);
    final List<StateDiffPruneReport> progress = new ArrayList<>();
    clearInvocations(db);

    final StateDiffPruneReport report =
        dag.drain(dao, dao::hotUpdater, roots.get(30), hotRoots, progress::add);

    // The anchor is rebuilt from its snapshot: each metadata and payload of its chain is read
    // once. Every other metadata comes from the one stream of the scan, and a deleted node's
    // references from its intact list, read by the check before the marker and by the deletion, its
    // payload unread
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(streams(db, schema.getColumnStateDiffNodeMeta())).isEqualTo(1);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(Iterables.concat(deleted, deleted));
    assertThat(storedNodeRoots()).isEqualTo(retained);
    assertThat(indexEntries()).isEmpty();
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertThat(report).isEqualTo(new StateDiffPruneReport(40, deleted.size(), 40));
    // One batch of nodes and one of index entries, each followed by the totals so far
    assertThat(progress).containsExactly(new StateDiffPruneReport(40, deleted.size(), 0), report);
    assertThat(nodeCount("deleted")).isEqualTo(deleted.size());
    assertDagConsistent();
    for (final Bytes32 root : retained) {
      assertReconstructs(root, states.get(roots.indexOf(root)));
    }

    // Run again on the drained database: the marker is put and cleared, nothing else changes
    final StoreContent drained = storeContent(db);
    final AtomicInteger commits = new AtomicInteger();
    final List<StateDiffPruneReport> rerunProgress = new ArrayList<>();
    assertThat(
            dag.drain(
                dao,
                observedUpdaters(updater -> commits.incrementAndGet()),
                roots.get(30),
                hotRoots,
                rerunProgress::add))
        .isEqualTo(new StateDiffPruneReport(retained.size(), 0, 0));
    assertThat(commits.get()).isEqualTo(2);
    assertThat(rerunProgress).isEmpty();
    assertThat(storeContent(db)).isEqualTo(drained);
  }

  @Test
  void drainStoppedAfterEachOfItsCommitsAndRunAgainEndsTheSame() {
    // More than two batches of nodes to delete and more than one of index entries
    buildChain(150);
    writeEpochs(0, 149);
    indexEveryNode();
    updateDao(
        updater -> {
          for (int i = 0; i < StateDiffDag.INDEX_DELETION_BATCH_ENTRIES; i++) {
            updater.putStateDiffFinalizedNodeBySlot(
                UInt64.valueOf(1_000_000 + i), roots.get(i % roots.size()));
          }
        });
    // Nodes that hold supernode references, of states with 600 validators: a hot snapshot of a
    // first state, retained, and two snapshots of a second state, deleted, whose roots put one
    // first and one last in the scan order, so in the first and the last batch of nodes. The two
    // share one supernode with the retained snapshot and hold two only they hold
    final BeaconState first = withValidators(states.get(0), 600, UInt64::valueOf);
    final BeaconState second =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 256 ? i : i + 1));
    final Bytes32 hotSnapshot = dataStructureUtil.randomBytes32();
    final Bytes32 firstDeleted = Bytes32.fromHexString("0x" + "00".repeat(31) + "02");
    final Bytes32 lastDeleted = Bytes32.fromHexString("0x" + "ff".repeat(31) + "fe");
    update(
        tx -> {
          tx.writeNode(hotSnapshot, first, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(firstDeleted, second, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(lastDeleted, second, epoch(0), epoch(0), List.of(), true);
        });
    final Set<Bytes32> shared = new HashSet<>(supernodeHashes(firstDeleted));
    shared.retainAll(supernodeHashes(hotSnapshot));
    final Set<Bytes32> deletedOnly = new HashSet<>(supernodeHashes(firstDeleted));
    deletedOnly.removeAll(shared);
    assertThat(shared).hasSize(1);
    assertThat(deletedOnly).hasSize(2);
    assertThat(supernodeHashes(lastDeleted)).isEqualTo(supernodeHashes(firstDeleted));
    for (final Bytes32 root : List.of(firstDeleted, lastDeleted)) {
      assertThat(dao.getStateDiffNodeRefs(root).orElseThrow().size()).isEqualTo(3 * Bytes32.SIZE);
    }

    final Bytes32 anchorRoot = roots.get(149);
    final Set<Bytes32> hotRoots = Set.of(roots.get(100), hotSnapshot);
    final Set<Bytes32> retained = new HashSet<>(dag.reconstructionChain(dao, anchorRoot));
    retained.addAll(dag.reconstructionChain(dao, roots.get(100)));
    retained.add(hotSnapshot);
    final List<Bytes32> deletionOrder;
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      deletionOrder =
          nodes.map(ColumnEntry::getKey).filter(root -> !retained.contains(root)).toList();
    }
    final int deletable = deletionOrder.size();
    assertThat(deletable)
        .isGreaterThan(2 * StateDiffDag.DELETION_BATCH_NODES)
        .isLessThanOrEqualTo(3 * StateDiffDag.DELETION_BATCH_NODES);
    assertThat(deletionOrder.indexOf(firstDeleted) / StateDiffDag.DELETION_BATCH_NODES).isZero();
    assertThat(deletionOrder.indexOf(lastDeleted) / StateDiffDag.DELETION_BATCH_NODES).isEqualTo(2);
    final int indexed = indexEntries().size();
    assertThat(indexed)
        .isGreaterThan(StateDiffDag.INDEX_DELETION_BATCH_ENTRIES)
        .isLessThanOrEqualTo(2 * StateDiffDag.INDEX_DELETION_BATCH_ENTRIES);
    assertSupernodesOfTheDeletedSnapshots(shared, deletedOnly, 2);
    final KvStoreAccessor fixture = copyOf(db);
    final AtomicInteger commits = new AtomicInteger();
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    dag.drain(
        dao,
        observedUpdaters(updater -> commits.incrementAndGet()),
        anchorRoot,
        hotRoots,
        progress::add);

    // The marker, three batches of nodes, two of index entries, the marker cleared
    assertThat(commits.get()).isEqualTo(7);
    final long scanned = (long) retained.size() + deletable;
    assertThat(progress)
        .containsExactly(
            new StateDiffPruneReport(scanned, StateDiffDag.DELETION_BATCH_NODES, 0),
            new StateDiffPruneReport(scanned, 2L * StateDiffDag.DELETION_BATCH_NODES, 0),
            new StateDiffPruneReport(scanned, deletable, 0),
            new StateDiffPruneReport(scanned, deletable, StateDiffDag.INDEX_DELETION_BATCH_ENTRIES),
            new StateDiffPruneReport(scanned, deletable, indexed));
    assertThat(storedNodeRoots()).isEqualTo(retained);
    assertThat(indexEntries()).isEmpty();
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertSupernodesOfTheDeletedSnapshots(shared, deletedOnly, 0);
    assertDagConsistent();
    final StoreContent uninterrupted = storeContent(db);

    for (int failing = 1; failing <= commits.get(); failing++) {
      useCopyOf(fixture);
      final int failingCommit = failing;
      assertThatThrownBy(
              () ->
                  dag.drain(
                      dao,
                      observedUpdaters(failingAt(failingCommit)),
                      anchorRoot,
                      hotRoots,
                      __ -> {}))
          .hasMessage("interrupted");
      // Only a stop at the first commit, which puts it, leaves no marker
      assertThat(dao.isStateDiffDraining()).isEqualTo(failing > 1);
      // Commit 1 puts the marker and deletes nothing. Commits 2 to 4 delete one batch of nodes
      // each and no index entry; only then commits 5 and 6 delete one batch of index entries each
      final int nodeBatches = Math.clamp(failing - 2, 0, 3);
      assertThat(storedNodeCount())
          .describedAs("nodes stored when stopped at commit %s", failing)
          .isEqualTo(
              scanned
                  - Math.min((long) nodeBatches * StateDiffDag.DELETION_BATCH_NODES, deletable));
      final int indexBatches = Math.clamp(failing - 5, 0, 2);
      assertThat(indexEntries())
          .describedAs("index entries stored when stopped at commit %s", failing)
          .hasSize(Math.max(indexed - indexBatches * StateDiffDag.INDEX_DELETION_BATCH_ENTRIES, 0));
      // Commit 2 deletes the first batch of nodes, commit 4 the last: whole nodes are gone, with
      // their references, and a supernode a stored node references is stored
      final int stillStored = (failing <= 2 ? 1 : 0) + (failing <= 4 ? 1 : 0);
      assertThat(storedNodeRoots().contains(firstDeleted)).isEqualTo(failing <= 2);
      assertThat(storedNodeRoots().contains(lastDeleted)).isEqualTo(failing <= 4);
      assertSupernodesOfTheDeletedSnapshots(shared, deletedOnly, stillStored);
      assertCountsExact();

      dag.drain(dao, dao::hotUpdater, anchorRoot, hotRoots, __ -> {});

      assertThat(storeContent(db))
          .describedAs("stopped at commit %s", failing)
          .isEqualTo(uninterrupted);
      assertDagConsistent();
    }
  }

  /**
   * Checks the supernodes of the two deleted snapshots of the interruption fixture when {@code
   * stored} of them are still stored: the one they share with the retained snapshot has one
   * reference more, and the two only they hold are stored exactly while one of them is.
   */
  private void assertSupernodesOfTheDeletedSnapshots(
      final Set<Bytes32> shared, final Set<Bytes32> deletedOnly, final int stored) {
    for (final Bytes32 hash : shared) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(1 + stored));
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    for (final Bytes32 hash : deletedOnly) {
      assertThat(dao.getStateSupernodeRefCount(hash))
          .isEqualTo(stored == 0 ? Optional.empty() : Optional.of(UInt64.valueOf(stored)));
      assertThat(dao.getStateSupernode(hash).isPresent()).isEqualTo(stored > 0);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void drainRefusesToDeleteASupernodeNeededByTheAnchorChain(final boolean diffAnchor) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 anchor = diffAnchor ? nodes.diff() : nodes.otherSnapshot();
    // For a diff anchor this hash is loaded only by its parent snapshot.
    final Bytes32 shared =
        diffAnchor ? onlyInOtherSnapshot(nodes) : supernodeHashes(nodes.diff()).iterator().next();
    assertThat(dao.getStateSupernodeRefCount(shared)).contains(UInt64.valueOf(2));
    updateDao(updater -> updater.setStateSupernodeRefCount(shared, UInt64.ONE));
    final List<StateDiffPruneReport> progress = new ArrayList<>();
    final KvStoreCombinedDao reads = spy(dao);

    assertThatThrownBy(() -> dag.drain(reads, dao::hotUpdater, anchor, Set.of(), progress::add))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(shared.toHexString())
        .hasMessageContaining("finalized anchor")
        .hasMessageContaining("verify-state-diffs");

    final int chainLength = diffAnchor ? 2 : 1;
    verify(reads, times(chainLength)).getStateDiffNodePayload(any());
    verify(reads, times(chainLength)).getStateSupernodes(any());
    assertThat(progress).isEmpty();
    assertThat(dao.isStateDiffDraining()).isTrue();
    assertThat(storedNodeCount()).isEqualTo(3);
    assertThat(uncachedDag().reconstruct(dao, anchor)).contains(nodes.secondState());
  }

  @Test
  void offlineDeletionKeepsSharedSupernodesAndDeletesTheOthers() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 ownSupernodes = writeSnapshotWithItsOwnSupernodes();
    final Set<Bytes32> shared = supernodeHashes(nodes.diff());
    final Set<Bytes32> deletedOnly = supernodeHashes(ownSupernodes);

    deleteOffline(nodes.snapshot(), Set.of(nodes.diff(), ownSupernodes));

    assertThat(storedNodeRoots())
        .containsExactlyInAnyOrder(nodes.snapshot(), nodes.otherSnapshot());
    for (final Bytes32 hash : shared) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
    }
    for (final Bytes32 hash : deletedOnly) {
      assertThat(storedSupernode(hash)).containsOnly(Optional.empty());
    }
    assertDagConsistent();
    assertThat(uncachedDag().reconstruct(dao, nodes.snapshot())).contains(nodes.firstState());
    assertThat(uncachedDag().reconstruct(dao, nodes.otherSnapshot())).contains(nodes.secondState());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void offlineDeletionRefusesToDeleteASupernodeARemainingNodeReferences(
      final boolean referencedByTheAnchor) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 anchor = referencedByTheAnchor ? nodes.otherSnapshot() : nodes.snapshot();
    final Bytes32 shared = supernodeHashes(nodes.diff()).iterator().next();
    assertThat(dao.getStateSupernodeRefCount(shared)).contains(UInt64.valueOf(2));
    updateDao(updater -> updater.setStateSupernodeRefCount(shared, UInt64.ONE));
    final StoreContent before = storeContent(db);

    assertThatThrownBy(() -> deleteOffline(anchor, Set.of(nodes.diff())))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(shared.toHexString())
        .hasMessageContaining(nodes.otherSnapshot() + " still references it")
        .hasMessageContaining("verify-state-diffs");

    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(uncachedDag().reconstruct(dao, nodes.otherSnapshot())).contains(nodes.secondState());
  }

  /** {@code keptBytes} of the 96 bytes of the list are left, none for a missing list. */
  @ParameterizedTest
  @ValueSource(ints = {0, 63, 64})
  void offlineDeletionStopsWhenTheListOfARemainingNodeDoesNotCheckOut(final int keptBytes) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 ownSupernodes = writeSnapshotWithItsOwnSupernodes();
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    assertThat(refs.size()).isEqualTo(3 * Bytes32.SIZE);
    if (keptBytes == 0) {
      deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.otherSnapshot());
    } else {
      putRaw(schema.getColumnStateDiffNodeRefs(), nodes.otherSnapshot(), refs.slice(0, keptBytes));
    }
    final StoreContent before = storeContent(db);

    assertThatThrownBy(() -> deleteOffline(nodes.snapshot(), Set.of(ownSupernodes)))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(nodes.otherSnapshot().toHexString())
        .hasMessageContaining(
            switch (keptBytes) {
              case 0 -> "its reference list is missing";
              case 63 -> "its reference list is malformed: 63 bytes";
              default -> "its reference list fails the checksum";
            })
        .hasMessageContaining("verify-state-diffs");

    assertThat(storeContent(db)).isEqualTo(before);
  }

  @Test
  void offlineDeletionIsNotStoppedByARemainingNodeWhoseMetadataCannotBeDecoded() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 ownSupernodes = writeSnapshotWithItsOwnSupernodes();
    corruptMeta(nodes.otherSnapshot());

    deleteOffline(nodes.snapshot(), Set.of(ownSupernodes));

    assertThat(storedNodeRoots())
        .containsExactlyInAnyOrder(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot());
    assertThat(uncachedDag().reconstruct(dao, nodes.diff())).contains(nodes.secondState());
  }

  @Test
  void offlineDeletionThatDeletesNoSupernodeReadsNoOtherList() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    clearInvocations(db);

    deleteOffline(nodes.otherSnapshot(), Set.of(nodes.diff()));

    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).containsExactly(nodes.diff());
    assertDagConsistent();
  }

  private void deleteOffline(final Bytes32 anchorRoot, final Set<Bytes32> blockRoots) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodesOfBlocksAndFlush(anchorRoot, blockRoots);
      updater.commit();
      transaction.publishAfterCommit();
    }
  }

  /** Writes a snapshot whose supernodes no other node of the fixture references. */
  private Bytes32 writeSnapshotWithItsOwnSupernodes() {
    final Bytes32 root = dataStructureUtil.randomBytes32();
    final BeaconState state = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    update(tx -> tx.writeNode(root, state, epoch(2), epoch(2), List.of(), true));
    for (final Bytes32 hash : supernodeHashes(root)) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
    }
    return root;
  }

  @Test
  void drainStopsAtADamagedSupernodeCountKeepingTheEarlierBatchesAndTheMarker() {
    buildChain(1);
    final BeaconState first = withValidators(states.get(0), 600, UInt64::valueOf);
    final BeaconState second =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 256 ? i : i + 1));
    final BeaconState third = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final Bytes32 anchor = dataStructureUtil.randomBytes32();
    // The lowest and the highest key: first and last in the scan order, with more than a batch of
    // deletable nodes between them, so in the first and in the second batch
    final Bytes32 sound = Bytes32.fromHexString("0x" + "00".repeat(31) + "01");
    final Bytes32 miscounted = Bytes32.fromHexString("0x" + "ff".repeat(32));
    update(
        tx -> {
          tx.writeNode(anchor, second, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(sound, first, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(miscounted, third, epoch(0), epoch(0), List.of(), true);
          for (int i = 0; i < StateDiffDag.DELETION_BATCH_NODES + 6; i++) {
            tx.writeNode(
                dataStructureUtil.randomBytes32(),
                states.get(0),
                epoch(0),
                epoch(0),
                List.of(),
                true);
          }
        });
    final Set<Bytes32> soundOnly = new HashSet<>(supernodeHashes(sound));
    soundOnly.removeAll(supernodeHashes(anchor));
    soundOnly.removeAll(supernodeHashes(miscounted));
    assertThat(soundOnly).isNotEmpty();
    // A supernode that only the last node references, so no earlier batch changes its count
    final Bytes32 damaged = supernodeHashes(miscounted).iterator().next();
    assertThat(dao.getStateSupernodeRefCount(damaged)).contains(UInt64.ONE);
    updateDao(updater -> updater.setStateSupernodeRefCount(damaged, UInt64.ZERO));
    final List<Bytes32> scanOrder;
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      scanOrder = nodes.map(ColumnEntry::getKey).filter(root -> !root.equals(anchor)).toList();
    }
    assertThat(scanOrder.getFirst()).isEqualTo(sound);
    assertThat(scanOrder.getLast()).isEqualTo(miscounted);
    assertThat(scanOrder)
        .hasSizeGreaterThan(StateDiffDag.DELETION_BATCH_NODES + 1)
        .hasSizeLessThanOrEqualTo(2 * StateDiffDag.DELETION_BATCH_NODES);
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, anchor, Set.of(), progress::add))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(damaged.toHexString());

    // The first batch is committed, the second rolled back whole, and the marker stays set
    assertThat(progress)
        .containsExactly(
            new StateDiffPruneReport(scanOrder.size() + 1, StateDiffDag.DELETION_BATCH_NODES, 0));
    final Set<Bytes32> expectedStored =
        new HashSet<>(scanOrder.subList(StateDiffDag.DELETION_BATCH_NODES, scanOrder.size()));
    expectedStored.add(anchor);
    assertThat(storedNodeRoots()).isEqualTo(expectedStored);
    for (final Bytes32 root : expectedStored) {
      assertThat(isStored(root)).isTrue();
    }
    assertThat(dao.isStateDiffDraining()).isTrue();
    // The supernodes the first batch released for good are gone; every count equals the number
    // of stored reference lists naming it
    for (final Bytes32 hash : soundOnly) {
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
      assertThat(dao.getStateSupernode(hash)).isEmpty();
    }

    // Run again against the same damage, it stops at the same place and changes nothing
    final StoreContent stopped = storeContent(db);
    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, anchor, Set.of(), __ -> {}))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(damaged.toHexString());
    assertThat(storeContent(db)).isEqualTo(stopped);

    // Beside the damaged count, every count equals the number of stored lists naming it
    updateDao(updater -> updater.setStateSupernodeRefCount(damaged, UInt64.ONE));
    assertCountsMatchTheStoredLists();
  }

  /** The damaged node is the last to delete, more than a batch after the first. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void drainWritesNothingWhenANodeToDeleteFailsTheDeleteRule(final boolean lostReferenceList) {
    buildChain(1);
    final Bytes32 anchor = dataStructureUtil.randomBytes32();
    final Bytes32 damaged = Bytes32.fromHexString("0x" + "ff".repeat(32));
    update(
        tx -> {
          tx.writeNode(anchor, states.get(0), epoch(0), epoch(0), List.of(), true);
          tx.writeNode(damaged, states.get(0), epoch(0), epoch(0), List.of(), true);
          for (int i = 0; i < StateDiffDag.DELETION_BATCH_NODES + 6; i++) {
            tx.writeNode(
                dataStructureUtil.randomBytes32(),
                states.get(0),
                epoch(0),
                epoch(0),
                List.of(),
                true);
          }
          tx.indexFinalizedNode(anchor);
        });
    if (lostReferenceList) {
      deleteRaw(schema.getColumnStateDiffNodeRefs(), damaged);
    } else {
      corruptMeta(damaged);
    }
    final StoreContent before = storeContent(db);
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, anchor, Set.of(), progress::add))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining(damaged.toHexString())
        .hasMessageContaining(
            lostReferenceList ? "its reference list is missing" : "its metadata cannot be decoded")
        .hasMessageContaining("verify-state-diffs");

    assertThat(progress).isEmpty();
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(dao.isStateDiffDraining()).isFalse();
  }

  /**
   * Checks that every stored supernode count equals the number of stored reference lists that name
   * its hash, and that each such hash has its bytes stored: counted from the lists, so that it
   * holds beside a node whose metadata cannot be decoded.
   */
  private void assertCountsMatchTheStoredLists() {
    final Map<Bytes32, UInt64> expected = new HashMap<>();
    try (final Stream<ColumnEntry<Bytes32, Bytes>> lists = dao.streamStateDiffNodeRefs()) {
      lists.forEach(
          list ->
              StateDiffNodeRefs.hashes(list.getValue())
                  .forEach(hash -> expected.merge(hash, UInt64.ONE, UInt64::plus)));
    }
    final Map<Bytes32, UInt64> stored = new HashMap<>();
    try (final Stream<ColumnEntry<Bytes32, UInt64>> counts = dao.streamStateSupernodeRefCounts()) {
      counts.forEach(count -> stored.put(count.getKey(), count.getValue()));
    }
    assertThat(stored).isEqualTo(expected);
    expected.keySet().forEach(hash -> assertThat(dao.getStateSupernode(hash)).isPresent());
  }

  @Test
  void drainWrapsAFailureOfAnotherTypeOfTheAnchorRebuild() {
    buildChain(3);
    writeEpochs(0, 2);
    indexEveryNode();
    final ParallelSupernodeHasher hasher = spy(new ParallelSupernodeHasher(1, 2));
    final IllegalStateException failure = new IllegalStateException("hasher failed");
    doThrow(failure).when(hasher).hash(any());
    final StateDiffDag drainer = new StateDiffDag(spec, dag.levels(), metricsSystem, hasher);
    final StoreContent before = storeContent(db);
    final long failures = verificationFailures();

    assertThatThrownBy(() -> drainer.drain(dao, dao::hotUpdater, roots.get(2), Set.of(), __ -> {}))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(roots.get(2).toHexString())
        .hasCause(failure);

    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertThat(verificationFailures()).isEqualTo(failures + 1);
  }

  @Test
  void retainedSetOfAHotChainWithAParentCycleEnds() {
    buildChain(4);
    writeEpochs(0, 3);
    pointParentAt(1, 2);
    final Map<Bytes32, Bytes> scan = new LinkedHashMap<>();
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      nodes.forEach(node -> scan.put(node.getKey(), node.getValue()));
    }

    // Node 3's walk goes round nodes 2 and 1 until its length bound
    assertThat(dag.retainedRoots(scan, roots.get(0), Set.of(roots.get(3))))
        .isEqualTo(rootsOf(range(0, 3)));
  }

  @Test
  void drainWritesNothingWhenTheAnchorChainHasAParentCycle() {
    buildChain(4);
    writeEpochs(0, 3);
    indexEveryNode();
    pointParentAt(1, 2);
    final StoreContent before = storeContent(db);

    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, roots.get(3), Set.of(), __ -> {}))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(roots.get(3).toHexString())
        .hasMessageContaining("exceeds");

    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(dao.isStateDiffDraining()).isFalse();
  }

  /** Points the parent of the node of {@code epoch} at the node of {@code parentEpoch}. */
  private void pointParentAt(final int epoch, final int parentEpoch) {
    final StateDiffNodeMeta meta = meta(roots.get(epoch));
    overwriteMeta(
        roots.get(epoch),
        new StateDiffNodeMeta(
            meta.stateSlot(),
            meta.stateRoot(),
            meta.level(),
            roots.get(parentEpoch),
            meta.refsChecksum()));
  }

  @Test
  void drainWritesNothingWhenTheAnchorCannotBeRebuilt() {
    buildChain(20);
    writeEpochs(0, 19);
    indexEveryNode();
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(17));
    // From the cached node 18, the anchor's state does not need the lost payload
    assertThat(dag.reconstruct(dao, roots.get(19))).contains(states.get(19));
    final StoreContent before = storeContent(db);
    final long failures = verificationFailures();

    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, roots.get(19), Set.of(), __ -> {}))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("State diff node " + roots.get(17) + " has metadata and no payload");
    final Bytes32 noNode = dataStructureUtil.randomBytes32();
    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, noNode, Set.of(), __ -> {}))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("No state diff node for the finalized anchor " + noNode);

    // No marker, no deletion, no index change
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertThat(verificationFailures()).isEqualTo(failures + 2);
  }

  @Test
  void drainRebuildsTheAnchorOnARerunWithTheMarkerPresent() {
    useEmptyDb(true);
    buildChain(20);
    writeEpochs(0, 19);
    indexEveryNode();
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(19));
    // Stopped at its first batch of nodes: the marker is set, nothing is deleted
    assertThatThrownBy(
            () -> dag.drain(dao, observedUpdaters(failingAt(2)), roots.get(19), Set.of(), __ -> {}))
        .hasMessage("interrupted");
    assertThat(dao.isStateDiffDraining()).isTrue();
    assertThat(storedNodeRoots()).hasSize(20);
    final Bytes lost = payload(roots.get(17));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(17));
    final StoreContent before = storeContent(db);

    assertThatThrownBy(() -> dag.drain(dao, dao::hotUpdater, roots.get(19), Set.of(), __ -> {}))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("State diff node " + roots.get(17) + " has metadata and no payload");
    assertThat(storeContent(db)).isEqualTo(before);

    overwritePayload(roots.get(17), lost);
    clearInvocations(db);
    dag.drain(dao, dao::hotUpdater, roots.get(19), Set.of(), __ -> {});

    // Every payload of the anchor's chain is read again, whatever the base cache holds
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(storedNodeRoots()).containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(indexEntries()).isEmpty();
    assertThat(dao.isStateDiffDraining()).isFalse();
    assertDagConsistent();
  }

  @Test
  void drainGoesOnPastAHotChainWithAMissingLink() {
    buildChain(40);
    writeEpochs(0, 39);
    indexEveryNode();
    // Node 33's chain runs through 32 and 16 to 0. Node 27's walk stops before node 26, which is
    // missing
    update(tx -> tx.deleteNodeIfStored(roots.get(26)));
    final Set<Bytes32> hotRoots = rootsOf(Set.of(33, 27));

    final StateDiffPruneReport report =
        dag.drain(dao, dao::hotUpdater, roots.get(20), hotRoots, __ -> {});

    final Set<Integer> kept = range(16, 20);
    kept.addAll(Set.of(0, 27, 32, 33));
    assertStoredEpochs(kept);
    // Node 26 is deleted, its index entry is not
    assertThat(report).isEqualTo(new StateDiffPruneReport(39, 39 - kept.size(), 40));
    assertThat(indexEntries()).isEmpty();
    assertThat(dao.isStateDiffDraining()).isFalse();
    // The walked chain stays unreadable below its missing link; every count is exact
    assertCountsExact();
    assertThat(dag.verify(dao, NOT_CHECKED).nodesWithMissingParent())
        .containsExactly(roots.get(27));
    for (final int epoch : Set.of(20, 33)) {
      assertReconstructs(epoch);
    }
  }

  /** Puts the slot index entry of every stored node, by the slot of its state. */
  private void indexEveryNode() {
    updateDao(
        updater -> {
          for (final Bytes32 root : storedNodeRoots()) {
            updater.putStateDiffFinalizedNodeBySlot(meta(root).stateSlot(), root);
          }
        });
  }

  /**
   * The hot updaters of {@link #dao}, each spied, with {@code beforeCommit} run before each commit:
   * it may throw, to make the commit fail.
   */
  private KvStoreCombinedDao.HotUpdaterSource observedUpdaters(
      final Consumer<HotUpdater> beforeCommit) {
    final KvStoreCombinedDao source = spy(dao);
    doAnswer(
            opened -> {
              final HotUpdater updater = spy((HotUpdater) opened.callRealMethod());
              doAnswer(
                      commit -> {
                        beforeCommit.accept(updater);
                        return commit.callRealMethod();
                      })
                  .when(updater)
                  .commit();
              return updater;
            })
        .when(source)
        .hotUpdater();
    return source::hotUpdater;
  }

  /** Fails the commit numbered {@code failingCommit}, counted from 1, and no other. */
  private static Consumer<HotUpdater> failingAt(final int failingCommit) {
    final AtomicInteger commits = new AtomicInteger();
    return updater -> {
      if (commits.incrementAndGet() == failingCommit) {
        throw new IllegalStateException("interrupted");
      }
    };
  }

  /** Checks that every supernode count equals the number of stored nodes referencing it. */
  private void assertCountsExact() {
    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(
            List.of(
                report.refCountMismatches(),
                report.missingSupernodes(),
                report.unreferencedSupernodes(),
                report.supernodeHashMismatches(),
                report.corruptNodes()))
        .describedAs("%s", report)
        .allSatisfy(problems -> assertThat(problems).isEmpty());
  }

  /** A new store of the current schema holding a copy of every value of {@code source}. */
  private KvStoreAccessor copyOf(final KvStoreAccessor source) {
    final StoreContent content = storeContent(source);
    final KvStoreAccessor copy = createDb(schema);
    try (final KvStoreTransaction transaction = copy.startTransaction()) {
      content
          .columns()
          .forEach(
              (column, entries) ->
                  entries.forEach((key, value) -> transaction.putRaw(column, key, value)));
      content.variables().forEach((variable, value) -> transaction.putRaw(variable, value));
      transaction.commit();
    }
    return copy;
  }

  /** Replaces the store, and the DAO over it, by a copy of {@code source}. */
  private void useCopyOf(final KvStoreAccessor source) {
    db = copyOf(source);
    dao = createDao(db, schema);
  }

  private long storedNodeCount() {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      return nodes.count();
    }
  }

  @ParameterizedTest
  @EnumSource(IndexProblem.Kind.class)
  void verifyReportsAnInvalidIndexEntry(final IndexProblem.Kind kind) {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    indexEveryNode();
    final Bytes32 root =
        switch (kind) {
          // An unknown root, at the slot after the last node
          case NO_NODE -> dataStructureUtil.randomBytes32();
          // A stored node, at the slot after its own
          case SLOT_MISMATCH -> roots.get(1);
        };
    final UInt64 slot =
        switch (kind) {
          case NO_NODE -> meta(roots.get(2)).stateSlot().plus(1);
          case SLOT_MISMATCH -> meta(roots.get(1)).stateSlot().plus(1);
        };
    updateDao(updater -> updater.putStateDiffFinalizedNodeBySlot(slot, root));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.indexProblems()).containsExactly(new IndexProblem(slot, root, kind));
    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyLeavesTheIndexEntryOfANodeWithUndecodableMetadataToTheCorruptNodes() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    indexEveryNode();
    corruptMeta(roots.get(1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.corruptNodes()).extracting(CorruptNode::root).containsExactly(roots.get(1));
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.nodeValueProblems()).isEmpty();
  }

  @Test
  void verifyReportsTheDrainingMarker() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    updateDao(HotUpdater::setStateDiffDraining);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.draining()).isTrue();
    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyOfASoundArchiveReportsNothing() {
    buildChain(21);
    // The anchor of the second finalization has no node: it is created late
    writeEpochs(0, 19);
    // A fork node, deleted by the first archive finalization
    final Bytes32 forkRoot = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                forkRoot,
                withChangedValidator(states.get(5)),
                epoch(5),
                epoch(5),
                ancestorsBefore(5),
                false));
    retainHistory(10, List.copyOf(range(1, 10)), List.of(forkRoot));
    assertThat(isStored(forkRoot)).isFalse();
    retainHistory(20, List.copyOf(range(11, 20)), List.of());
    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    setFinalizedCheckpoint(20);
    final Map<UInt64, Bytes32> index = indexEntries();
    // Every finalized root with a node
    assertThat(index).hasSize(20);
    final Set<Bytes32> seeds = new HashSet<>(index.values());
    seeds.add(roots.get(20));

    final StateDiffVerificationReport report = dag.verify(dao, () -> Optional.of(seeds));

    assertThat(report.hasProblems()).describedAs("%s", report).isFalse();
    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.draining()).isFalse();
    assertThat(report.unretainedNodes()).isEqualTo(Optional.of(List.of()));
    assertThat(report.nodeCount()).isEqualTo(21).isEqualTo(storedNodeCount());
  }

  @Test
  void anchorCreatedLateOverTheLeftoverOfALostMetadataLeavesTheLeftoversCountsOneTooHigh() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 root = nodes.diff();
    final List<Optional<Bytes>> leftover = storedValues(root);
    final Set<Bytes32> leftoverReferences = supernodeHashes(root);
    deleteRaw(schema.getColumnStateDiffNodeMeta(), root);
    // The leftover's state with the validators of its first supernode changed too: the new list
    // holds the leftover's two supernodes and a third one
    final BeaconState anchorState = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 1));

    update(
        tx ->
            tx.onAnchorFinalized(
                root,
                anchorState,
                epoch(2),
                List.of(nodes.snapshot()),
                FinalizedRetention.history(List.of(), List.of())));

    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(meta(root).parentNodeRoot()).isEqualTo(nodes.snapshot());
    assertThat(indexEntries()).containsExactly(entry(meta(root).stateSlot(), root));
    assertValuesOfANewNode(root, anchorState, leftover);
    assertReconstructs(root, anchorState);
    assertOnlyCountsOneAboveTheRecount(leftoverReferences);
  }

  @Test
  void verifyReportsAnIndexEntryNamingTheLeftoverOfALostMetadataAsNamingNoNode() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    indexEveryNode();
    // Node 2 has no child: losing its metadata leaves its payload and its list, and no hole
    final UInt64 slot = meta(roots.get(2)).stateSlot();
    deleteRaw(schema.getColumnStateDiffNodeMeta(), roots.get(2));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.indexProblems())
        .containsExactly(new IndexProblem(slot, roots.get(2), IndexProblem.Kind.NO_NODE));
    assertThat(report.nodeValueProblems())
        .containsExactly(
            new NodeValueProblem(roots.get(2), NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA),
            new NodeValueProblem(roots.get(2), NodeValueProblem.Kind.REFS_WITHOUT_METADATA));
    assertThat(report.nodesWithMissingParent()).isEmpty();
  }

  /**
   * Moves the anchor to {@code anchorEpoch} in archive mode, finalizing the roots of {@code
   * newlyFinalizedEpochs} and pruning {@code prunedForkRoots}, then checks that the anchor's chain
   * is stored and the DAG consistent.
   */
  private void retainHistory(
      final int anchorEpoch,
      final List<Integer> newlyFinalizedEpochs,
      final List<Bytes32> prunedForkRoots) {
    finalizeAnchor(
        anchorEpoch,
        FinalizedRetention.history(
            newlyFinalizedEpochs.stream().map(roots::get).toList(), prunedForkRoots));
  }

  /** The entries of the slot index, block roots by state slot, in slot order. */
  private Map<UInt64, Bytes32> indexEntries() {
    final Map<UInt64, Bytes32> entries = new LinkedHashMap<>();
    try (final Stream<ColumnEntry<UInt64, Bytes32>> index =
        dao.streamStateDiffFinalizedNodesBySlot()) {
      index.forEach(indexEntry -> entries.put(indexEntry.getKey(), indexEntry.getValue()));
    }
    return entries;
  }

  private static <T> Set<T> union(final Set<T> a, final Set<T> b) {
    final Set<T> result = new HashSet<>(a);
    result.addAll(b);
    return result;
  }

  /**
   * Reconstructs each of {@code unreadable} with nothing cached, as after a reopen, through one
   * DAG: each fails, neither counted nor logged, and the caller's report of each failure counts it,
   * the first report alone being logged at ERROR, the others falling within its throttle period.
   */
  private void assertUnreadableAndReported(final Bytes32... unreadable) {
    final StateDiffDag reader = uncachedDag();
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      for (final Bytes32 root : unreadable) {
        final long failures = verificationFailures();
        final int logged = logCaptor.getErrorLogs().size();
        final StateDiffVerificationException failure =
            catchThrowableOfType(
                StateDiffVerificationException.class,
                () -> reader.reconstructUnreported(dao, root));
        assertThat(failure).describedAs("failure of %s", root).isNotNull();
        assertThat(verificationFailures()).isEqualTo(failures);
        assertThat(logCaptor.getErrorLogs()).hasSize(logged);

        reader.reportReconstructionFailure(root, failure);
        assertThat(verificationFailures()).isEqualTo(failures + 1);
      }
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains(unreadable[0].toHexString());
    }
  }
}
