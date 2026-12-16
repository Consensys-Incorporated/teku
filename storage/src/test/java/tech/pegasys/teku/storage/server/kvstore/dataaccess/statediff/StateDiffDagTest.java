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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.Histogram;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import org.hyperledger.besu.plugin.services.metrics.MetricCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.crypto.Sha256;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.DiffLevels;
import tech.pegasys.teku.infrastructure.statediff.MissingSupernodeException;
import tech.pegasys.teku.infrastructure.statediff.ParallelSupernodeHasher;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffApplier;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffMetrics.WritePhase;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;

class StateDiffDagTest extends AbstractStateDiffDagTest {

  @Test
  void writesSnapshotForFirstNode() {
    buildChain(1);

    writeEpochs(0, 0);

    final StateDiffNodeMeta meta = meta(roots.get(0));
    assertThat(meta.snapshot()).isTrue();
    assertThat(meta.parentNodeRoot()).isEqualTo(Bytes32.ZERO);
    assertThat(meta.stateSlot()).isEqualTo(states.get(0).getSlot());
    assertThat(meta.stateRoot()).isEqualTo(states.get(0).hashTreeRoot());
    assertThat(meta.level()).isZero();
    assertReconstructs(0);
    assertThat(nodeCount("written")).isEqualTo(1);
  }

  @Test
  void writesDiffAgainstPreviousEpoch() {
    buildChain(2);

    writeEpochs(0, 1);

    final StateDiffNodeMeta meta = meta(roots.get(1));
    assertThat(meta.snapshot()).isFalse();
    assertThat(meta.parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta.level()).isEqualTo(3);
    assertThat(payload(roots.get(1)).size()).isLessThan(payload(roots.get(0)).size());
    assertReconstructs(1);
    assertThat(dag.reconstructionChain(dao, roots.get(1)))
        .containsExactly(roots.get(1), roots.get(0));
  }

  @Test
  void reconstructsEveryNodeInChainOf40Epochs() {
    buildChain(40);

    writeEpochs(0, 39);

    for (int epoch = 0; epoch < 40; epoch++) {
      assertReconstructs(epoch);
    }
    assertThat(meta(roots.get(0)).level()).isZero();
    assertThat(meta(roots.get(16)).level()).isEqualTo(2);
    assertThat(meta(roots.get(32)).level()).isEqualTo(2);
    assertThat(meta(roots.get(31)).level()).isEqualTo(3);
    // A level 16 node diffs against the previous level 16 (or coarser) node
    assertThat(meta(roots.get(32)).parentNodeRoot()).isEqualTo(roots.get(16));
    assertThat(meta(roots.get(16)).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta(roots.get(33)).parentNodeRoot()).isEqualTo(roots.get(32));

    final List<Bytes32> chain = dag.reconstructionChain(dao, roots.get(39));
    assertThat(chain).hasSizeLessThanOrEqualTo(1 + 3 + 7);
    assertThat(chain)
        .containsExactly(
            roots.get(39),
            roots.get(38),
            roots.get(37),
            roots.get(36),
            roots.get(35),
            roots.get(34),
            roots.get(33),
            roots.get(32),
            roots.get(16),
            roots.get(0));
    // Every diff base came from the per-level cache
    assertThat(baseCache(metricsSystem, "hit")).isEqualTo(39);
    assertThat(baseCache(metricsSystem, "miss")).isZero();
    assertDagConsistent();
  }

  @Test
  void reconstructsParentsAfterRestart() {
    buildChain(43);
    writeEpochs(0, 40);

    final StubMetricsSystem restartedMetrics = new StubMetricsSystem();
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, restartedMetrics);
    writeEpochs(41, 42);

    assertThat(meta(roots.get(41)).parentNodeRoot()).isEqualTo(roots.get(40));
    assertReconstructs(41);
    assertReconstructs(42);
    assertThat(baseCache(restartedMetrics, "miss")).isEqualTo(1);
    assertThat(baseCache(restartedMetrics, "hit")).isEqualTo(1);
  }

  @Test
  void writesTwoBranchesAtCoarseBoundaryIndependently() {
    buildChain(17);
    writeEpochs(0, 15);

    final Bytes32 rootA16 = roots.get(16);
    final BeaconState stateA16 = states.get(16);
    final Bytes32 rootB16 = dataStructureUtil.randomBytes32();
    final BeaconState stateB16 =
        stateA16.updated(
            state -> state.getBalances().setElement(0, UInt64.valueOf(31_000_000_000L)));
    assertThat(stateB16.hashTreeRoot()).isNotEqualTo(stateA16.hashTreeRoot());

    final Bytes32 rootA17 = dataStructureUtil.randomBytes32();
    final BeaconState stateA17 = processToEpoch(stateA16, 17);
    final Bytes32 rootB17 = dataStructureUtil.randomBytes32();
    final BeaconState stateB17 = processToEpoch(stateB16, 17);

    final List<Bytes32> ancestorsA = ancestorsBefore(16);
    // Branch B forked before epoch 15's checkpoint block
    final List<Bytes32> ancestorsB = ancestorsBefore(15);
    update(
        tx -> {
          tx.writeNode(rootA16, stateA16, epoch(16), epoch(16), ancestorsA, false);
          tx.writeNode(rootB16, stateB16, epoch(16), epoch(16), ancestorsB, false);
        });
    update(
        tx ->
            tx.writeNode(
                rootA17, stateA17, epoch(17), epoch(17), prepend(rootA16, ancestorsA), false));
    update(
        tx ->
            tx.writeNode(
                rootB17, stateB17, epoch(17), epoch(17), prepend(rootB16, ancestorsB), false));
    assertThat(meta(rootA16).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta(rootB16).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta(rootA17).parentNodeRoot()).isEqualTo(rootA16);
    assertThat(meta(rootB17).parentNodeRoot()).isEqualTo(rootB16);
    assertReconstructs(rootA16, stateA16);
    assertReconstructs(rootB16, stateB16);
    assertReconstructs(rootA17, stateA17);
    assertReconstructs(rootB17, stateB17);
  }

  @Test
  void checkpointAfterEmptyEpochsDiffsAgainstTheNodeBeforeThem() {
    buildChain(16);
    writeEpochs(0, 15);
    final Bytes32 root15 = roots.get(15);
    final List<Optional<Bytes>> original = storedValues(root15);

    // The checkpoint block of epoch 15 is also that of the empty epochs 16 and 17: written again,
    // its node is left as it is
    update(
        tx ->
            tx.writeNode(root15, states.get(15), epoch(15), epoch(17), ancestorsBefore(15), false));
    assertThat(storedValues(root15)).isEqualTo(original);

    // The next checkpoint block, after the empty epochs 16 and 17, is served at epoch 18
    final Bytes32 root18 = dataStructureUtil.randomBytes32();
    final BeaconState state18 = processToEpoch(states.get(15), 18);
    update(tx -> tx.writeNode(root18, state18, epoch(18), epoch(18), ancestorsBefore(16), false));

    final StateDiffNodeMeta meta18 = meta(root18);
    assertThat(meta18.parentNodeRoot()).isEqualTo(root15);
    assertThat(meta18.level()).isEqualTo(3);
    assertReconstructs(root18, state18);
    assertReconstructs(15);
  }

  @Test
  void writesMetadataPayloadAndTheCanonicalReferenceList() {
    buildChain(2);

    writeEpochs(0, 1);

    for (final Bytes32 root : roots) {
      final Bytes payload = payload(root);
      final Bytes refs = dao.getStateDiffNodeRefs(root).orElseThrow();
      assertThat(dao.getStateDiffNodeMeta(root))
          .hasValueSatisfying(meta -> assertThat(meta.size()).isEqualTo(78));
      assertThat(refs).isEqualTo(TestTreeDiffs.refsOfPayload(payload));
      assertThat(meta(root).refsChecksum()).isEqualTo(StateDiffNodeRefs.checksum(refs));
      assertThat(TreeDiffCodec.deserialize(payload)).isNotNull();
    }
    // The snapshot references supernodes, one entry of 32 bytes per distinct hash
    assertThat(dao.getStateDiffNodeRefs(roots.get(0)))
        .hasValueSatisfying(
            refs ->
                assertThat(refs.size())
                    .isEqualTo(supernodeHashes(roots.get(0)).size() * Bytes32.SIZE)
                    .isPositive());
  }

  @Test
  void nodeSizeMetricCountsTheThreeValues() {
    final Map<String, List<Double>> histograms = new HashMap<>();
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, recordingMetrics(histograms));
    buildChain(2);

    writeEpochs(0, 1);

    assertThat(histograms.get("state_diff_node_bytes"))
        .containsExactlyElementsOf(
            roots.stream()
                .map(
                    root ->
                        (double)
                            storedValues(root).stream()
                                .mapToInt(value -> value.orElseThrow().size())
                                .sum())
                .toList());
  }

  @Test
  void nodeWithoutSupernodesStoresAnEmptyReferenceList() {
    buildChain(2);
    writeEpochs(0, 0);
    // A changed validator is patched inline: the diff references no supernode
    final BeaconState changed = withChangedValidator(states.get(1));
    final Bytes32 changedRoot = roots.get(1);

    update(tx -> tx.writeNode(changedRoot, changed, epoch(1), epoch(1), ancestorsBefore(1), false));

    assertThat(TreeDiffCodec.deserialize(payload(changedRoot)).supernodes()).isEmpty();
    assertThat(dao.getStateDiffNodeRefs(changedRoot)).contains(Bytes.EMPTY);
    assertThat(meta(changedRoot).refsChecksum()).isEqualTo(StateDiffNodeRefs.checksum(Bytes.EMPTY));
    assertReconstructs(changedRoot, changed);
    assertDagConsistent();
  }

  @Test
  void writingAnExistingNodeAgainChangesNoValue() {
    buildChain(2);
    writeEpochs(0, 1);
    final Bytes32 root = roots.get(1);
    final List<Optional<Bytes>> original = storedValues(root);
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    supernodeHashes(root)
        .forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    final long written = nodeCount("written");

    update(tx -> tx.writeNode(root, states.get(1), epoch(1), epoch(5), ancestorsBefore(1), false));

    assertThat(storedValues(root)).isEqualTo(original);
    countsBefore.forEach(
        (hash, count) -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count));
    assertThat(nodeCount("written")).isEqualTo(written);
    assertDagConsistent();
  }

  @Test
  void reconstructionFailsNamingANodeWithMetadataAndNoPayload() {
    buildChain(8);
    writeEpochs(0, 7);
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(3));

    assertThatThrownBy(() -> uncachedDag().reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("State diff node " + roots.get(3) + " has metadata and no payload");
  }

  @Test
  void missingPayloadAboveACachedBaseFailsTheReconstruction() {
    buildChain(8);
    writeEpochs(0, 7);
    dag = uncachedDag();
    assertThat(dag.reconstructAndCache(dao, roots.get(4))).contains(states.get(4));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(6));

    // Nodes 5 to 7 are applied to the cached node 4
    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("State diff node " + roots.get(6) + " has metadata and no payload");
  }

  @Test
  void missingPayloadAtOrBelowACachedBaseGoesUnnoticedWhileTheCacheHoldsIt() {
    buildChain(8);
    writeEpochs(0, 7);
    dag = uncachedDag();
    assertThat(dag.reconstructAndCache(dao, roots.get(4))).contains(states.get(4));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(2));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(4));

    // A rebuild that starts from the cached node 4 reads nothing at or below it
    assertThat(dag.reconstruct(dao, roots.get(7))).contains(states.get(7));
    // Without the cache, the rebuild from the snapshot up meets the lowest missing payload
    assertThatThrownBy(() -> uncachedDag().reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessage("State diff node " + roots.get(2) + " has metadata and no payload");
  }

  @Test
  void reconstructionWithAnEmptyCacheReadsEachPayloadOfItsChainOnce() {
    useEmptyDb(true);
    buildChain(8);
    writeEpochs(0, 7);
    assertThat(dag.reconstructionChain(dao, roots.get(7))).hasSize(8);
    clearInvocations(db);

    assertThat(uncachedDag().reconstruct(dao, roots.get(7))).contains(states.get(7));

    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .containsExactlyInAnyOrderElementsOf(roots);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
  }

  @Test
  void nodeWriteLeavesANodeWhoseMetadataCannotBeDecodedAloneAndLogsIt() {
    buildChain(2);
    writeEpochs(0, 1);
    corruptMeta(roots.get(1));
    final List<Optional<Bytes>> stored = storedValues(roots.get(1));
    final long written = nodeCount("written");

    updateLoggingOneError(
        roots.get(1),
        "metadata cannot be decoded",
        tx ->
            tx.writeNode(
                roots.get(1), states.get(1), epoch(1), epoch(1), ancestorsBefore(1), false));

    assertThat(storedValues(roots.get(1))).isEqualTo(stored);
    assertThat(nodeCount("written")).isEqualTo(written);
  }

  @Test
  void chainWalkReadsNoPayload() {
    useEmptyDb(true);
    buildChain(21);
    writeEpochs(0, 19);
    // A node whose payload alone is lost is walked through like any other
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(17));
    clearInvocations(db);

    assertThat(dag.reconstructionChain(dao, roots.get(19)))
        .containsExactly(roots.get(19), roots.get(18), roots.get(17), roots.get(16), roots.get(0));
    update(
        tx ->
            assertThat(dag.loadChainPrefix(tx.reader(), roots.get(19)))
                .extracting(ChainLink::root)
                .contains(roots.get(17)));
    // The diff base of node 20, node 19, is cached: the previous node and parent are found by
    // metadata alone
    writeEpochs(20, 20);

    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta())).isNotEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
  }

  @Test
  void nodeWriteWhoseDiffBaseCannotBeRebuiltIsWrittenAsSnapshot() {
    buildChain(5);
    writeEpochs(0, 3);
    // Node 1 is on the chain of node 3, the parent of node 4, whose state is not cached
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(1));
    dag = uncachedDag();
    final List<List<Optional<Bytes>>> chainBefore =
        roots.subList(0, 4).stream().map(this::storedValues).toList();

    // No exception: the write commits
    updateLoggingOneError(
        roots.get(4),
        "writing it as a snapshot",
        tx ->
            tx.writeNodeOrSnapshot(
                roots.get(4), states.get(4), epoch(4), epoch(4), ancestorsBefore(4)));

    assertThat(meta(roots.get(4)).snapshot()).isTrue();
    assertThat(snapshots("forced")).isEqualTo(1);
    assertReconstructs(4);
    // The damaged base and the chain it is on are left as they were
    assertThat(roots.subList(0, 4).stream().map(this::storedValues).toList())
        .isEqualTo(chainBefore);
  }

  @Test
  void forcesSnapshotAtMilestoneChange() {
    setUpWithFuluForkEpoch(4);
    buildChain(6);

    writeEpochs(0, 5);

    assertThat(spec.atSlot(states.get(3).getSlot()).getMilestone())
        .isEqualTo(SpecMilestone.ELECTRA);
    assertThat(spec.atSlot(states.get(4).getSlot()).getMilestone()).isEqualTo(SpecMilestone.FULU);
    assertThat(meta(roots.get(3)).snapshot()).isFalse();
    final StateDiffNodeMeta forkNode = meta(roots.get(4));
    assertThat(forkNode.snapshot()).isTrue();
    assertThat(forkNode.parentNodeRoot()).isEqualTo(Bytes32.ZERO);
    assertThat(meta(roots.get(5)).parentNodeRoot()).isEqualTo(roots.get(4));
    for (int epoch = 0; epoch < 6; epoch++) {
      assertReconstructs(epoch);
    }
  }

  @Test
  void nodesOfEveryLevelAfterAMilestoneChangeChainToItsSnapshot() {
    // A fork epoch that starts no level: the snapshot is a node of the finest level
    setUpWithFuluForkEpoch(20);
    buildChain(65);

    writeEpochs(0, 64);

    for (int epoch = 0; epoch <= 64; epoch++) {
      assertThat(meta(roots.get(epoch)).snapshot())
          .describedAs("epoch %s", epoch)
          .isEqualTo(epoch == 0 || epoch == 20);
      assertReconstructs(epoch);
    }
    assertThat(meta(roots.get(20)).level()).isEqualTo(3);
    // The first nodes of the coarser levels after the fork stop at its snapshot instead of
    // reaching for the node of their own level before it
    assertThat(meta(roots.get(16)).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta(roots.get(32)).parentNodeRoot()).isEqualTo(roots.get(20));
    assertThat(meta(roots.get(48)).parentNodeRoot()).isEqualTo(roots.get(32));
    assertThat(meta(roots.get(64)).parentNodeRoot()).isEqualTo(roots.get(20));
    assertThat(snapshots("milestone")).isEqualTo(1);
  }

  @Test
  void snapshotAtMilestoneChangeWaitsForTheFirstStateOfTheMilestone() {
    setUpWithFuluForkEpoch(20);
    buildChain(20);
    // The first slot of the fork epoch is empty: its checkpoint block is a block of the epoch
    // before, whose state is from before the fork
    final UInt64 lastSlotBeforeFork = spec.computeStartSlotAtEpoch(epoch(20)).minus(1);
    BeaconState state = processToSlot(states.get(19), lastSlotBeforeFork);
    states.add(state);
    roots.add(dataStructureUtil.randomBytes32());
    for (int epoch = 21; epoch <= 32; epoch++) {
      state = processToEpoch(state, epoch);
      states.add(state);
      roots.add(dataStructureUtil.randomBytes32());
    }

    writeEpochs(0, 32);

    assertThat(spec.atSlot(states.get(20).getSlot()).getMilestone())
        .isEqualTo(SpecMilestone.ELECTRA);
    assertThat(spec.atSlot(states.get(21).getSlot()).getMilestone()).isEqualTo(SpecMilestone.FULU);
    for (int epoch = 0; epoch <= 32; epoch++) {
      assertThat(meta(roots.get(epoch)).snapshot())
          .describedAs("epoch %s", epoch)
          .isEqualTo(epoch == 0 || epoch == 21);
      assertReconstructs(epoch);
    }
    assertThat(meta(roots.get(20)).parentNodeRoot()).isEqualTo(roots.get(19));
    assertThat(meta(roots.get(32)).parentNodeRoot()).isEqualTo(roots.get(21));
    assertThat(snapshots("milestone")).isEqualTo(1);
  }

  @Test
  void verificationFailureThrows() {
    buildChain(2);
    writeEpochs(0, 1);
    final byte[] corruptedRoot = meta(roots.get(1)).stateRoot().toArrayUnsafe().clone();
    corruptedRoot[0] ^= 1;
    overwriteStateRoot(roots.get(1), Bytes32.wrap(corruptedRoot));

    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(1)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(roots.get(1).toHexString())
        .hasMessageContaining(roots.get(0).toHexString());
    assertThat(verificationFailures()).isEqualTo(1);
  }

  @Test
  void unreportedReconstructionLeavesTheReportToItsCaller() {
    buildChain(2);
    writeEpochs(0, 1);
    final Bytes32 corrupt = roots.get(1);
    final byte[] corruptedRoot = meta(corrupt).stateRoot().toArrayUnsafe().clone();
    corruptedRoot[0] ^= 1;
    overwriteStateRoot(corrupt, Bytes32.wrap(corruptedRoot));

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDag.class)) {
      final StateDiffVerificationException failure =
          catchThrowableOfType(
              StateDiffVerificationException.class, () -> dag.reconstructUnreported(dao, corrupt));

      // Neither counted nor logged, as the same failure of reconstruct would be counted
      assertThat(failure).hasMessageContaining(corrupt.toHexString());
      assertThat(dag.reconstructUnreported(dao, dataStructureUtil.randomBytes32())).isEmpty();
      assertThat(dag.reconstructUnreported(dao, roots.get(0)).orElseThrow().hashTreeRoot())
          .isEqualTo(states.get(0).hashTreeRoot());
      assertThat(verificationFailures()).isZero();
      assertThat(logCaptor.getErrorLogs()).isEmpty();

      // A failure the caller keeps and raises is counted
      dag.reportVerificationFailure();
      assertThat(verificationFailures()).isEqualTo(1);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
      // A failure the caller keeps and answers as no state is counted and logged
      dag.reportReconstructionFailure(corrupt, failure);
      assertThat(verificationFailures()).isEqualTo(2);
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains(corrupt.toHexString());
    }
  }

  @Test
  void commitWritesSupernodesWithRefCounts() {
    buildChain(1);
    final Bytes32 rootA = dataStructureUtil.randomBytes32();
    final Bytes32 rootB = dataStructureUtil.randomBytes32();

    // Both nodes are written in one transaction, so the counts are accumulated in memory
    update(
        tx -> {
          tx.writeNode(rootA, states.get(0), epoch(0), epoch(0), List.of(), false);
          tx.writeNode(rootB, states.get(0), epoch(0), epoch(0), List.of(rootA), true);
        });

    final Set<Bytes32> hashes = supernodeHashes(rootA);
    assertThat(hashes).isNotEmpty();
    assertThat(supernodeHashes(rootB)).isEqualTo(hashes);
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(2));
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertThat(supernodeOps("inserted")).isEqualTo(hashes.size());
    assertDagConsistent();
  }

  @Test
  void missingSupernodeFailsReconstruction() {
    buildChain(1);
    writeEpochs(0, 0);
    final Bytes32 hash = supernodeHashes(roots.get(0)).iterator().next();

    updateDao(updater -> updater.deleteStateSupernode(hash));

    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(0)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(hash.toHexString())
        .hasMessageContaining(roots.get(0).toHexString())
        .hasCauseInstanceOf(MissingSupernodeException.class);
    assertThat(verificationFailures()).isEqualTo(1);
  }

  @Test
  void deleteNodeIfStoredReleasesSupernodes() {
    buildChain(2);
    writeEpochs(0, 1);
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    update(
        tx -> {
          assertThat(tx.deleteNodeIfStored(roots.get(1))).isTrue();
          assertThat(tx.deleteNodeIfStored(roots.get(0))).isTrue();
          assertThat(tx.deleteNodeIfStored(dataStructureUtil.randomBytes32())).isFalse();
          // Each of the three values of a committed node the transaction deleted reads as absent
          assertThat(tx.reader().getMeta(roots.get(0))).isEmpty();
          assertThat(tx.reader().getPayload(roots.get(0))).isEmpty();
          assertThat(tx.getRefs(roots.get(0))).isEmpty();
        });

    assertThat(isStored(roots.get(0))).isFalse();
    assertThat(isStored(roots.get(1))).isFalse();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernode(hash)).isEmpty();
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
    }
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertThat(supernodeOps("deleted")).isEqualTo(supernodeOps("inserted"));
    assertDagConsistent();
  }

  @Test
  void deleteNodeIfStoredReleasesTheIntactListOfANodeWhosePayloadIsCorrupt() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffHashes = supernodeHashes(nodes.diff());
    // A pruned node whose payload cannot be decoded: its reference list is not read from it
    overwritePayload(nodes.diff(), Bytes.of(9, 9, 9));

    update(tx -> tx.deleteNodeIfStored(nodes.diff()));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    // Each of its supernodes is released once: the other snapshot alone holds them now
    for (final Bytes32 hash : diffHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
    }
    assertDagConsistent();
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
  }

  @Test
  void keepsSupernodeReferencedByRetainedNode() {
    buildChain(1);
    final Bytes32 rootA = dataStructureUtil.randomBytes32();
    final Bytes32 rootB = dataStructureUtil.randomBytes32();
    update(tx -> tx.writeNode(rootA, states.get(0), epoch(0), epoch(0), List.of(), false));
    update(tx -> tx.writeNode(rootB, states.get(0), epoch(0), epoch(0), List.of(rootA), true));
    final Set<Bytes32> hashes = supernodeHashes(rootA);

    update(tx -> tx.deleteNodeIfStored(rootA));

    assertThat(isStored(rootA)).isFalse();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertReconstructs(rootB, states.get(0));
    assertDagConsistent();
  }

  /** Damage to one value of a node that fails the delete rule, with the check that fails. */
  enum NodeDamage {
    METADATA_UNDECODABLE("its metadata cannot be decoded"),
    LIST_REMOVED("its reference list is missing"),
    LIST_TRUNCATED("its reference list is malformed: 63 bytes"),
    LIST_ONE_HASH_SHORT("its reference list fails the checksum of its metadata"),
    LIST_ONE_HASH_REPLACED("its reference list fails the checksum of its metadata"),
    LIST_ONE_EXTRA("its reference list fails the checksum of its metadata"),
    LIST_OF_ANOTHER_NODE("its reference list fails the checksum of its metadata");

    private final String failedCheck;

    NodeDamage(final String failedCheck) {
      this.failedCheck = failedCheck;
    }
  }

  @ParameterizedTest
  @EnumSource(NodeDamage.class)
  void deletionFailingTheDeleteRuleIsRejectedAndTheTransactionCommitsNothing(
      final NodeDamage damage) {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    damage(nodes, damage);
    // A state whose three validator supernodes no stored node references
    final BeaconState newState = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final Bytes32 newRoot = dataStructureUtil.randomBytes32();
    final StoreContent before = storeContent(db);
    final Map<String, Long> metricsBefore = nodeAndSupernodeMetrics();
    clearInvocations(db);

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      // Changes the transaction made before: a node written, a sound node deleted
      transaction.writeNode(newRoot, newState, epoch(2), epoch(2), List.of(), true);
      transaction.deleteNodeIfStored(nodes.otherSnapshot());

      assertThatThrownBy(() -> transaction.deleteNodeIfStored(nodes.diff()))
          .isInstanceOf(DatabaseInconsistencyException.class)
          .hasMessageContaining(nodes.diff().toHexString())
          .hasMessageContaining(damage.failedCheck)
          .hasMessageContaining("verify-state-diffs");
      // Nothing of the node is deleted: the transaction still sees it
      assertThat(transaction.hasNode(nodes.diff())).isTrue();
      // Its caller does not commit: the updater is closed without committing
    }

    // The rule reads no payload, and nothing of the transaction is stored or published
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeAndSupernodeMetrics()).isEqualTo(metricsBefore);
  }

  /** Damages one value of the diff of {@code nodes} as {@code damage} says. */
  private void damage(final SupernodeNodes nodes, final NodeDamage damage) {
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow();
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    assertThat(refs.size()).isEqualTo(2 * Bytes32.SIZE);
    assertThat(otherRefs).isNotEqualTo(refs);
    // Held by both snapshots and not by the diff
    final Bytes32 foreign = onlyInOtherSnapshot(nodes);
    final Bytes lastHashCut = refs.slice(0, refs.size() - Bytes32.SIZE);
    switch (damage) {
      case METADATA_UNDECODABLE -> corruptMeta(nodes.diff());
      case LIST_REMOVED -> deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
      case LIST_TRUNCATED -> putRefs(nodes.diff(), refs.slice(0, refs.size() - 1));
      case LIST_ONE_HASH_SHORT -> putRefs(nodes.diff(), lastHashCut);
      case LIST_ONE_HASH_REPLACED -> putRefs(nodes.diff(), Bytes.concatenate(lastHashCut, foreign));
      case LIST_ONE_EXTRA -> putRefs(nodes.diff(), Bytes.concatenate(refs, foreign));
      case LIST_OF_ANOTHER_NODE -> putRefs(nodes.diff(), otherRefs);
    }
  }

  @Test
  void deleteOfANodeWithTwoPositionsOnOneSupernodeReleasesItOnce() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 twin = writeTwinSnapshot();
    final List<Bytes32> entries =
        TreeDiffCodec.deserialize(payload(twin)).supernodes().stream()
            .map(SupernodeEntry::hash)
            .toList();
    assertThat(entries).hasSize(2).containsOnly(entries.getFirst());
    final Bytes32 hash = entries.getFirst();
    assertThat(supernodeHashes(nodes.snapshot())).contains(hash);
    // The two snapshots and the twin, which holds one reference for its two positions
    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(3));
    assertThat(StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(twin).orElseThrow()))
        .containsExactly(hash);

    update(tx -> tx.deleteNodeIfStored(twin));

    // Its list holds the hash once
    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(2));
    assertThat(isStored(twin)).isFalse();
    assertDagConsistent();
  }

  @Test
  void validDeletionReleasesItsListDeletesItsThreeValuesAndReadsNoPayload() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffHashes = supernodeHashes(nodes.diff());
    final Bytes32 sharedWithSnapshot = onlyInOtherSnapshot(nodes);
    assertThat(dao.getStateSupernodeRefCount(sharedWithSnapshot)).contains(UInt64.valueOf(2));
    clearInvocations(db);

    update(
        tx -> {
          tx.deleteNodeIfStored(nodes.diff());
          assertThat(tx.deleteNodeIfStored(nodes.otherSnapshot())).isTrue();
        });

    // One read of the metadata and one of the reference list per node, none of the payload
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrder(nodes.diff(), nodes.otherSnapshot());
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrder(nodes.diff(), nodes.otherSnapshot());
    for (final Bytes32 root : List.of(nodes.diff(), nodes.otherSnapshot())) {
      assertThat(storedValues(root))
          .containsExactly(Optional.empty(), Optional.empty(), Optional.empty());
    }
    // One reference released per hash of each list: the diff's supernodes, which the two deleted
    // nodes alone held, go; the one the other snapshot shared with the snapshot keeps one
    for (final Bytes32 hash : diffHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
      assertThat(dao.getStateSupernode(hash)).isEmpty();
    }
    assertThat(dao.getStateSupernodeRefCount(sharedWithSnapshot)).contains(UInt64.ONE);
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertDagConsistent();
  }

  /**
   * Runs {@code action} in a transaction whose flush must fail with {@code message}, then checks
   * that nothing is committed or published: every value of the store and the node and supernode
   * metrics are as before.
   */
  private void flushFailsCommittingNothing(
      final String message, final Consumer<StateDiffDagTransaction> action) {
    final StoreContent before = storeContent(db);
    final Map<String, Long> metricsBefore = nodeAndSupernodeMetrics();

    try (final HotUpdater actualUpdater = dao.hotUpdater()) {
      final HotUpdater updater = spy(actualUpdater);
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      action.accept(transaction);
      clearInvocations(updater);
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(DatabaseInconsistencyException.class)
          .hasMessage(message);
      verifyNoInteractions(updater);
    }

    assertThat(storeContent(db)).isEqualTo(before);
    assertThat(nodeAndSupernodeMetrics()).isEqualTo(metricsBefore);
  }

  @Test
  void flushOfAFinalizationReadsOnlyTheCountsItChanges() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> anchorHashes = supernodeHashes(nodes.snapshot());
    final Set<Bytes32> otherHashes = supernodeHashes(nodes.otherSnapshot());
    // The snapshot is the anchor and a snapshot of the second state, written in the transaction,
    // stays hot: the diff and the other snapshot are deleted. The counts of the diff's two
    // supernodes change by -1; the one the other snapshot shares with the anchor changes by 0,
    // released by the other snapshot and referenced by the new one; the anchor's other two do not
    // change
    final Set<Bytes32> changed = supernodeHashes(nodes.diff());
    final Set<Bytes32> netZero = new HashSet<>(otherHashes);
    netZero.removeAll(changed);
    assertThat(netZero).hasSize(1);
    assertThat(anchorHashes).containsAll(netZero).doesNotContainAnyElementsOf(changed);
    final Bytes32 hot = dataStructureUtil.randomBytes32();
    // A node written and deleted in the transaction: its supernodes change by 0 too
    final BeaconState unchanged = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final Bytes32 cancelled = dataStructureUtil.randomBytes32();
    final Set<Bytes32> cancelledHashes = new HashSet<>();
    clearInvocations(db);

    update(
        tx -> {
          tx.writeNode(cancelled, unchanged, epoch(2), epoch(2), List.of(), true);
          cancelledHashes.addAll(supernodeHashes(tx, cancelled));
          tx.deleteNodeIfStored(cancelled);
          tx.writeNode(hot, nodes.secondState(), epoch(1), epoch(1), List.of(), true);
          assertThat(supernodeHashes(tx, hot)).isEqualTo(otherHashes);
          tx.onAnchorFinalized(
              nodes.snapshot(),
              nodes.firstState(),
              epoch(0),
              List.of(),
              FinalizedRetention.anchorAndHotChains(Set.of(hot)));
        });

    assertThat(cancelledHashes)
        .hasSize(3)
        .doesNotContainAnyElementsOf(anchorHashes)
        .doesNotContainAnyElementsOf(otherHashes);
    assertThat(storedNodeRoots()).containsExactlyInAnyOrder(nodes.snapshot(), hot);
    // Only the counts that change are read: not the anchor's, not one at net 0
    assertThat(refCountReads(db)).isEqualTo(changed);
    assertDagConsistent();
  }

  @Test
  void releaseOfAHashWithoutACountFailsTheFlushAndPermitsNeitherRetryNorPublication() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 hash = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.deleteStateSupernode(hash));
    final List<Optional<Bytes>> valuesBefore = storedValues(nodes.diff());
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot())) {
      supernodeHashes(root)
          .forEach(
              supernode -> countsBefore.put(supernode, dao.getStateSupernodeRefCount(supernode)));
    }

    // The damaged count fails the flush; the transaction can then be neither flushed again nor
    // published
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodeIfStored(nodes.diff());
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(DatabaseInconsistencyException.class)
          .hasMessage(missingCountFailure(1, hash));
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining(hash.toHexString());
      assertThatThrownBy(transaction::publishAfterCommit).isInstanceOf(IllegalStateException.class);
    }

    // Nothing is committed and nothing is published
    assertThat(storedValues(nodes.diff())).isEqualTo(valuesBefore);
    countsBefore.forEach(
        (supernode, count) ->
            assertThat(dao.getStateSupernodeRefCount(supernode)).isEqualTo(count));
    assertThat(nodeCount("deleted")).isZero();
  }

  /** The message of a flush that releases {@code count} references of a supernode without one. */
  private static String missingCountFailure(final int count, final Bytes32 hash) {
    return "Releasing "
        + count
        + " references of supernode "
        + hash
        + ": its reference count is missing. Run verify-state-diffs";
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 3})
  void newReferencesCannotMaskAnInsufficientStoredCount(final int newHolders) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 hash = supernodeHashes(nodes.diff()).iterator().next();
    // Held by the diff and the other snapshot, but counted once
    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(2));
    updateDao(updater -> updater.setStateSupernodeRefCount(hash, UInt64.ONE));

    flushFailsCommittingNothing(
        "Releasing 2 references of supernode "
            + hash
            + ": its reference count is 1. Run verify-state-diffs",
        tx -> {
          tx.deleteNodeIfStored(nodes.diff());
          tx.deleteNodeIfStored(nodes.otherSnapshot());
          for (int i = 0; i < newHolders; i++) {
            tx.writeNode(
                dataStructureUtil.randomBytes32(),
                nodes.secondState(),
                epoch(2),
                epoch(2),
                List.of(),
                true);
          }
        });
  }

  @Test
  void releaseFromAStoredNodeOfASupernodeWithoutACountAbortsAtAPositiveNetChange() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Held by the diff and the other snapshot; its count alone is lost
    final Bytes32 lost = supernodeHashes(nodes.diff()).iterator().next();
    deleteRefCount(lost);
    final Bytes32 first = dataStructureUtil.randomBytes32();
    final Bytes32 second = dataStructureUtil.randomBytes32();

    // The stored diff is deleted and two new snapshots of its state reference the supernode: a net
    // change of +1, which without the check would store a count of 1 for three holders
    flushFailsCommittingNothing(
        missingCountFailure(1, lost),
        tx -> {
          tx.deleteNodeIfStored(nodes.diff());
          tx.writeNode(first, nodes.secondState(), epoch(2), epoch(2), List.of(), true);
          tx.writeNode(second, nodes.secondState(), epoch(2), epoch(2), List.of(), true);
          assertThat(supernodeHashes(tx, first)).contains(lost);
          assertThat(supernodeHashes(tx, second)).contains(lost);
        });
  }

  @Test
  void storedZeroCountAbortsTheFlushAtAPositiveNetChange() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Held by the diff and the other snapshot; its count is damaged to 0
    final Bytes32 zeroed = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.setStateSupernodeRefCount(zeroed, UInt64.ZERO));
    final Bytes32 root = dataStructureUtil.randomBytes32();

    // A new snapshot of the second state references it too: a net change of +1, which without the
    // check would store a count of 1 for three holders, so that deleting the new node would then
    // delete the supernode the other two still reference
    flushFailsCommittingNothing(
        storedZeroCountFailure(zeroed),
        tx -> {
          tx.writeNode(root, nodes.secondState(), epoch(2), epoch(2), List.of(), true);
          assertThat(supernodeHashes(tx, root)).contains(zeroed);
        });
  }

  static List<UInt64> countsThatCannotBeIncremented() {
    return List.of(UInt64.MAX_VALUE, UInt64.valueOf(Long.MAX_VALUE));
  }

  @ParameterizedTest
  @MethodSource("countsThatCannotBeIncremented")
  void incrementBeyondTheSignedCountRangeAbortsTheFlush(final UInt64 count) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 hash = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.setStateSupernodeRefCount(hash, count));
    final Bytes32 root = dataStructureUtil.randomBytes32();

    flushFailsCommittingNothing(
        "Supernode "
            + hash
            + ": reference count "
            + count
            + " with delta 1 exceeds the supported range. Run verify-state-diffs",
        tx -> {
          tx.writeNode(root, nodes.secondState(), epoch(2), epoch(2), List.of(), true);
          assertThat(supernodeHashes(tx, root)).contains(hash);
        });
  }

  @Test
  void netReleaseFromAStoredZeroCountAbortsTheFlushAsAStoredZero() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Held by the diff and the other snapshot; its count is damaged to 0
    final Bytes32 zeroed = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.setStateSupernodeRefCount(zeroed, UInt64.ZERO));

    // A net change of -1, which would take the count below zero: the stored 0 is reported, not
    // the release
    flushFailsCommittingNothing(
        storedZeroCountFailure(zeroed), tx -> tx.deleteNodeIfStored(nodes.diff()));
  }

  @Test
  void storedZeroCountAtANetChangeOfZeroIsNotReadAndCommits() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Held by the diff and the other snapshot; its count is damaged to 0
    final Bytes32 zeroed = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.setStateSupernodeRefCount(zeroed, UInt64.ZERO));
    final Bytes32 root = dataStructureUtil.randomBytes32();

    // The documented limit: the stored diff is deleted and a new snapshot of its state references
    // the supernode, a net change of 0. Its count is not read (as
    // flushOfAFinalizationReadsOnlyTheCountsItChanges pins), so the flush commits and the 0 stays
    update(
        tx -> {
          tx.deleteNodeIfStored(nodes.diff());
          tx.writeNode(root, nodes.secondState(), epoch(2), epoch(2), List.of(), true);
          assertThat(supernodeHashes(tx, root)).contains(zeroed);
        });

    assertThat(isStored(root)).isTrue();
    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(dao.getStateSupernodeRefCount(zeroed)).contains(UInt64.ZERO);
    assertThat(dag.verify(dao, NOT_CHECKED).refCountMismatches())
        .containsExactly(
            new StateDiffVerificationReport.RefCountMismatch(zeroed, 2, Optional.of(UInt64.ZERO)));
  }

  /** The message of a flush that reads a stored count of 0 for the supernode {@code hash}. */
  private static String storedZeroCountFailure(final Bytes32 hash) {
    return "Supernode "
        + hash
        + " has a stored reference count of 0: a stored count is never zero, so how many nodes"
        + " reference it is unknown. Run verify-state-diffs";
  }

  @Test
  void releaseFromANodeWrittenInTheSameTransactionIsNoEvidenceOfALostCount() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> storedHashes = storedHashes(nodes);
    // A state whose three validator supernodes no stored node references
    final BeaconState newState = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final Bytes32 cancelled = dataStructureUtil.randomBytes32();
    final Bytes32 kept = dataStructureUtil.randomBytes32();
    final Set<Bytes32> newHashes = new HashSet<>();

    // Two new nodes reference the new supernodes and one of them is deleted again: a release, but
    // of a reference this transaction added, so the supernodes are new and the flush commits
    update(
        tx -> {
          tx.writeNode(cancelled, newState, epoch(2), epoch(2), List.of(), true);
          tx.writeNode(kept, newState, epoch(2), epoch(2), List.of(), true);
          newHashes.addAll(supernodeHashes(tx, kept));
          tx.deleteNodeIfStored(cancelled);
        });

    assertThat(newHashes).hasSize(3).doesNotContainAnyElementsOf(storedHashes);
    for (final Bytes32 hash : newHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertThat(isStored(cancelled)).isFalse();
    assertDagConsistent();
  }

  @Test
  void firstInsertionWithoutAReleaseFromAStoredNodeCommits() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> storedHashes = storedHashes(nodes);
    final BeaconState newState = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final Bytes32 root = dataStructureUtil.randomBytes32();
    final Set<Bytes32> newHashes = new HashSet<>();

    update(
        tx -> {
          tx.writeNode(root, newState, epoch(2), epoch(2), List.of(), true);
          newHashes.addAll(supernodeHashes(tx, root));
        });

    assertThat(newHashes).hasSize(3).doesNotContainAnyElementsOf(storedHashes);
    for (final Bytes32 hash : newHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertDagConsistent();
  }

  @Test
  void lostCountWithoutAReleaseFromAStoredNodeIsCreatedFromTheTransactionsReferences() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Held by the diff and the other snapshot; its count alone is lost
    final Bytes32 lost = supernodeHashes(nodes.diff()).iterator().next();
    deleteRefCount(lost);
    final Bytes32 root = dataStructureUtil.randomBytes32();

    // The documented limit: a new node referencing it, and no release from a stored node, makes
    // it look new. Its count is created from this transaction's reference alone
    update(tx -> tx.writeNode(root, nodes.secondState(), epoch(2), epoch(2), List.of(), true));

    assertThat(dao.getStateSupernodeRefCount(lost)).contains(UInt64.ONE);
    assertThat(dag.verify(dao, NOT_CHECKED).refCountMismatches())
        .containsExactly(
            new StateDiffVerificationReport.RefCountMismatch(lost, 3, Optional.of(UInt64.ONE)));
  }

  /** The supernode hashes the nodes of {@code nodes} reference. */
  private Set<Bytes32> storedHashes(final SupernodeNodes nodes) {
    final Set<Bytes32> hashes = new HashSet<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot())) {
      hashes.addAll(supernodeHashes(root));
    }
    return hashes;
  }

  @Test
  void rootWithoutMetadataIsNoNodeAfterOneRead() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 noNode = dataStructureUtil.randomBytes32();
    clearInvocations(db);

    update(tx -> assertThat(tx.deleteNodeIfStored(noNode)).isFalse());

    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta())).containsExactly(noNode);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();

    // A root whose node this transaction deleted has no node either: nothing is read or sent
    try (final HotUpdater committedUpdater = dao.hotUpdater()) {
      final HotUpdater updater = spy(committedUpdater);
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodeIfStored(nodes.diff());
      clearInvocations(db, updater);

      assertThat(transaction.deleteNodeIfStored(nodes.diff())).isFalse();

      verifyNoInteractions(updater);
      assertThat(mockingDetails(db).getInvocations()).isEmpty();
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertDagConsistent();
  }

  @Test
  void writingANodeThisTransactionDeletedFails() {
    final SupernodeNodes nodes = writeSupernodeNodes();

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodeIfStored(nodes.diff());
      assertThat(transaction.deleteNodeIfStored(nodes.otherSnapshot())).isTrue();
      final long diffBasesBefore =
          baseCache(metricsSystem, "hit") + baseCache(metricsSystem, "miss");

      // A delete and a put of one key in one batch: refused, for a node write and for a late
      // anchor node
      assertThatThrownBy(
              () ->
                  transaction.writeNode(
                      nodes.diff(),
                      nodes.secondState(),
                      epoch(1),
                      epoch(1),
                      List.of(nodes.snapshot()),
                      false))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(nodes.diff().toHexString());
      assertThatThrownBy(
              () ->
                  transaction.onAnchorFinalized(
                      nodes.otherSnapshot(),
                      nodes.secondState(),
                      epoch(1),
                      List.of(nodes.snapshot()),
                      FinalizedRetention.anchorAndHotChains(Set.of())))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(nodes.otherSnapshot().toHexString());
      // Refused before any work: no diff base was looked up for either write
      assertThat(baseCache(metricsSystem, "hit") + baseCache(metricsSystem, "miss"))
          .isEqualTo(diffBasesBefore);
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(nodes.diff())).isTrue();
    assertThat(isStored(nodes.otherSnapshot())).isTrue();
    assertDagConsistent();
  }

  @Test
  void deleteNodeIfStoredCancelsNodesWrittenInTheSameTransaction() {
    buildChain(1);
    final Bytes32 retained = dataStructureUtil.randomBytes32();
    final Bytes32 sharing = dataStructureUtil.randomBytes32();
    final Bytes32 alone = dataStructureUtil.randomBytes32();
    final Set<Bytes32> sharedHashes = new HashSet<>();
    final Set<Bytes32> unsharedHashes = new HashSet<>();

    update(
        tx -> {
          tx.writeNode(retained, states.get(0), epoch(0), epoch(0), List.of(), false);
          // A second snapshot of the same state references the supernodes of the first
          tx.writeNode(sharing, states.get(0), epoch(0), epoch(0), List.of(retained), true);
          // A snapshot of a state with another validator references a supernode of its own
          tx.writeNode(
              alone,
              withChangedValidator(states.get(0)),
              epoch(0),
              epoch(0),
              List.of(retained),
              true);
          sharedHashes.addAll(supernodeHashes(tx, sharing));
          unsharedHashes.addAll(supernodeHashes(tx, alone));
          unsharedHashes.removeAll(sharedHashes);
          // The transaction reads the three values it wrote, none of which is committed
          assertThat(dao.getStateDiffNodeMeta(alone)).isEmpty();
          assertThat(tx.reader().getMeta(alone).orElseThrow().stateRoot())
              .isEqualTo(withChangedValidator(states.get(0)).hashTreeRoot());
          assertThat(tx.getRefs(alone))
              .contains(TestTreeDiffs.refsOfPayload(tx.reader().getPayload(alone).orElseThrow()));

          tx.deleteNodeIfStored(sharing);
          tx.deleteNodeIfStored(alone);

          assertThat(tx.hasNode(sharing)).isFalse();
          assertThat(tx.hasNode(alone)).isFalse();
          // Each of the three values of a node the transaction deleted reads as absent
          for (final Bytes32 root : List.of(sharing, alone)) {
            assertThat(tx.reader().getEncodedMeta(root)).isEmpty();
            assertThat(tx.reader().getPayload(root)).isEmpty();
            assertThat(tx.getRefs(root)).isEmpty();
          }
        });

    assertThat(isStored(sharing)).isFalse();
    assertThat(isStored(alone)).isFalse();
    assertThat(dag.baseCache().find(sharing)).isEmpty();
    assertThat(dag.baseCache().find(alone)).isEmpty();
    // The retained node keeps the one reference to each supernode it shared
    assertThat(sharedHashes).isNotEmpty().isEqualTo(supernodeHashes(retained));
    for (final Bytes32 hash : sharedHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    // A supernode only a cancelled node referenced is never stored
    assertThat(unsharedHashes).isNotEmpty();
    for (final Bytes32 hash : unsharedHashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
      assertThat(dao.getStateSupernode(hash)).isEmpty();
    }
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertThat(supernodeOps("inserted")).isEqualTo(sharedHashes.size());
    assertThat(supernodeOps("deleted")).isZero();
    assertReconstructs(retained, states.get(0));
    assertDagConsistent();
  }

  /** The supernode hashes whose reference count was read from {@code db}, one by one or batched. */
  private Set<Object> refCountReads(final KvStoreAccessor db) {
    final Set<Object> hashes = new HashSet<>();
    mockingDetails(db).getInvocations().stream()
        .filter(
            invocation ->
                invocation.getArguments().length == 2
                    && invocation.getArgument(0).equals(schema.getColumnStateSupernodeRefCounts()))
        .forEach(
            invocation -> {
              switch (invocation.getMethod().getName()) {
                case "get" -> hashes.add(invocation.getArgument(1));
                case "getAll" -> hashes.addAll(invocation.<Collection<?>>getArgument(1));
                default -> {}
              }
            });
    return hashes;
  }

  /** The number of key-only streams opened over {@code column} of {@code db}, ranged or not. */
  private static long keyStreams(final KvStoreAccessor db, final KvStoreColumn<?, ?> column) {
    return mockingDetails(db).getInvocations().stream()
        .filter(
            invocation ->
                invocation.getMethod().getName().startsWith("streamKeys")
                    && invocation.getArguments().length >= 1
                    && invocation.getArgument(0).equals(column))
        .count();
  }

  @Test
  void reconstructsAndCachesANodeWhoseLevelIsPastTheConfiguredLevels() {
    buildChain(2);
    writeEpochs(0, 1);
    assertThat(meta(roots.get(1)).level()).isEqualTo(3);
    // The same database opened with fewer levels than it was written with
    final StateDiffDag fewerLevels =
        new StateDiffDag(spec, DiffLevels.of(List.of(1L)), new StubMetricsSystem());

    final BeaconState reconstructed =
        fewerLevels.reconstructAndCache(dao, roots.get(1)).orElseThrow();

    assertThat(reconstructed).isEqualTo(states.get(1));
    assertThat(fewerLevels.baseCache().find(roots.get(1))).isPresent();
  }

  @Test
  void corruptMetadataFailsWithVerificationException() {
    buildChain(2);
    writeEpochs(0, 1);
    // Metadata of the current version cut short
    putRaw(schema.getColumnStateDiffNodeMeta(), roots.get(1), Bytes.of(3, 2, 3));

    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(1)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(roots.get(1).toHexString())
        .hasMessageContaining("3 bytes instead of 78")
        .hasCauseInstanceOf(StateDiffVerificationException.class);
    assertThat(verificationFailures()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void mismatchedParentStateRootForcesSnapshotRegardlessOfCache(final boolean warmCache) {
    buildChain(2);
    writeEpochs(0, 0);
    final Bytes32 parent = roots.get(0);
    if (!warmCache) {
      dag = uncachedDag();
    }
    assertThat(dag.baseCache().find(parent).isPresent()).isEqualTo(warmCache);
    overwriteStateRoot(parent, dataStructureUtil.randomBytes32());

    updateLoggingOneError(
        roots.get(1),
        "writing it as a snapshot",
        tx ->
            tx.writeNodeOrSnapshot(
                roots.get(1), states.get(1), epoch(1), epoch(1), ancestorsBefore(1)));

    assertThat(meta(roots.get(1)).snapshot()).isTrue();
    assertThat(uncachedDag().reconstruct(dao, roots.get(1))).contains(states.get(1));
  }

  @Test
  void writeNodeOrSnapshotWritesSnapshotWhenPreviousNodeMetadataIsUnreadable() {
    buildChain(3);
    writeEpochs(0, 1);
    putRaw(schema.getColumnStateDiffNodeMeta(), roots.get(1), Bytes.of(3, 2, 3));

    updateLoggingOneError(
        roots.get(2),
        "writing it as a snapshot",
        tx ->
            tx.writeNodeOrSnapshot(
                roots.get(2), states.get(2), epoch(2), epoch(2), ancestorsBefore(2)));

    assertThat(meta(roots.get(2)).snapshot()).isTrue();
    assertThat(snapshots("forced")).isEqualTo(1);
    assertReconstructs(2);
  }

  @Test
  void periodicSnapshotIsWrittenWhenPreviousNodeMetadataIsUnreadable() {
    dag = new StateDiffDag(spec, DiffLevels.of(List.of(4L, 2L, 1L)), metricsSystem);
    buildChain(5);
    writeEpochs(0, 3);
    putRaw(schema.getColumnStateDiffNodeMeta(), roots.get(3), Bytes.of(3, 2, 3));
    final long periodicBefore = snapshots("periodic");

    update(
        tx ->
            tx.writeNode(
                roots.get(4), states.get(4), epoch(4), epoch(4), ancestorsBefore(4), false));

    assertThat(meta(roots.get(4)).snapshot()).isTrue();
    assertThat(snapshots("periodic")).isEqualTo(periodicBefore + 1);
    assertReconstructs(4);
  }

  @Test
  void corruptPayloadFailsWithVerificationException() {
    buildChain(2);
    writeEpochs(0, 1);
    overwritePayload(roots.get(1), Bytes.of(9, 9, 9));

    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(1)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining(roots.get(1).toHexString())
        .hasCauseInstanceOf(IllegalArgumentException.class);
    assertThat(verificationFailures()).isEqualTo(1);
  }

  @Test
  void reconstructChainMatchesPerLinkApplication() {
    assertFoldedReconstructionMatchesPerLinkReference();
  }

  @Test
  void reconstructChainMatchesPerLinkApplicationWithProgressiveLists() {
    useSpec(TestSpecFactory.createMinimalGloas());
    assertThat(dag.support().schemaFor(UInt64.ZERO)).isInstanceOf(BeaconStateSchemaGloas.class);

    assertFoldedReconstructionMatchesPerLinkReference();
  }

  private void assertFoldedReconstructionMatchesPerLinkReference() {
    buildChain(10);
    writeEpochs(0, 9);
    final List<Bytes32> chain = dag.reconstructionChain(dao, roots.get(9));
    assertThat(chain).hasSize(10);

    // The per-link reference: every diff applied in full, building its delta fields each time
    final BeaconStateSchema<?, ?> schema = dag.support().schemaFor(states.get(9).getSlot());
    final TreeDiffApplier applier = new TreeDiffApplier(schema);
    TreeNode perLink = schema.getDefaultTree();
    int deltaSections = 0;
    for (final Bytes32 root : chain.reversed()) {
      final TreeDiff diff = TreeDiffCodec.deserialize(payload(root));
      deltaSections += diff.deltas().size();
      perLink = TestTreeDiffs.apply(applier, perLink, diff, dao::getStateSupernodes);
    }

    final BeaconState folded = uncachedDag().reconstruct(dao, roots.get(9)).orElseThrow();

    assertThat(folded.hashTreeRoot()).isEqualTo(perLink.hashTreeRoot());
    assertThat(folded.sszSerialize())
        .isEqualTo(schema.createFromBackingNode(perLink).sszSerialize());
    assertThat(folded).isEqualTo(states.get(9));
    // Balances change every epoch, so every link carries deltas for the reconstruction to fold
    assertThat(deltaSections).isGreaterThanOrEqualTo(chain.size());
  }

  @Test
  void recordsWritePhases() {
    buildChain(2);

    writeEpochs(0, 1);

    final StateDiffMetrics metrics = dag.metrics();
    assertThat(metrics.writePhaseSeconds(WritePhase.BASE)).isNotNegative();
    assertThat(metrics.writePhaseSeconds(WritePhase.WALK)).isPositive();
    assertThat(metrics.writePhaseSeconds(WritePhase.ENCODE)).isPositive();
    assertThat(metrics.writePhaseSeconds(WritePhase.STORE)).isPositive();
  }

  @Test
  void writesPeriodicSnapshotAtCoarsestLevel() {
    dag = new StateDiffDag(spec, DiffLevels.of(List.of(4L, 2L, 1L)), metricsSystem);
    buildChain(21);

    writeEpochs(0, 20);

    for (final int epoch : List.of(4, 8, 12, 16, 20)) {
      final StateDiffNodeMeta meta = meta(roots.get(epoch));
      assertThat(meta.snapshot()).describedAs("snapshot at epoch %s", epoch).isTrue();
      assertThat(meta.level()).isZero();
      assertThat(meta.parentNodeRoot()).isEqualTo(Bytes32.ZERO);
    }
    // The first node, at epoch 0, is a periodic snapshot too
    assertThat(snapshots("periodic")).isEqualTo(6);
    assertThat(snapshots("no_parent") + snapshots("forced") + snapshots("milestone")).isZero();
    for (int epoch = 0; epoch <= 20; epoch++) {
      // A snapshot, then at most one node per finer level: 1 + (2 - 1) + (2 - 1)
      assertThat(dag.reconstructionChain(dao, roots.get(epoch)))
          .describedAs("reconstruction chain of epoch %s", epoch)
          .hasSizeLessThanOrEqualTo(3);
      assertReconstructs(epoch);
    }

    retain(5, hotAbove(5));
    assertStoredEpochs(range(4, 20));
    // Once the anchor passes the next periodic snapshot, the whole older chain goes in one step
    retain(9, hotAbove(9));
    assertStoredEpochs(range(8, 20));
    retain(13, hotAbove(13));
    assertStoredEpochs(range(12, 20));
    for (int epoch = 12; epoch <= 20; epoch++) {
      assertThat(dag.reconstructionChain(dao, roots.get(epoch))).hasSizeLessThanOrEqualTo(3);
      assertReconstructs(epoch);
    }
  }

  @Test
  void siblingNodesForTheSameEpochShareTheCachedParent() {
    buildChain(17);
    writeEpochs(0, 15);
    final long hitsBefore = baseCache(metricsSystem, "hit");
    final long missesBefore = baseCache(metricsSystem, "miss");
    final Bytes32 rootA16 = roots.get(16);
    final BeaconState stateA16 = states.get(16);
    // Another checkpoint block for epoch 16 with the same parent, as after a start-slot reorg
    final Bytes32 rootB16 = dataStructureUtil.randomBytes32();
    final BeaconState stateB16 =
        stateA16.updated(
            state -> state.getBalances().setElement(0, UInt64.valueOf(31_000_000_000L)));

    update(tx -> tx.writeNode(rootA16, stateA16, epoch(16), epoch(16), ancestorsBefore(16), false));
    update(tx -> tx.writeNode(rootB16, stateB16, epoch(16), epoch(16), ancestorsBefore(16), false));

    assertThat(meta(rootA16).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(meta(rootB16).parentNodeRoot()).isEqualTo(roots.get(0));
    assertThat(baseCache(metricsSystem, "hit")).isEqualTo(hitsBefore + 2);
    assertThat(baseCache(metricsSystem, "miss")).isEqualTo(missesBefore);
    assertReconstructs(rootA16, stateA16);
    assertReconstructs(rootB16, stateB16);
  }

  @Test
  void reconstructionStartsFromTheNearestCachedNodeOfTheChain() {
    buildChain(10);
    writeEpochs(0, 9);
    final Map<String, List<Double>> histograms = new HashMap<>();
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, recordingMetrics(histograms));
    final BeaconState fullChain = dag.reconstruct(dao, roots.get(9)).orElseThrow();
    assertThat(dag.reconstructionChain(dao, roots.get(9))).hasSize(10);

    // Node 5 is cached: reconstructing node 9 applies only the four nodes above it
    assertThat(dag.reconstructAndCache(dao, roots.get(5))).contains(states.get(5));
    final BeaconState fromCachedNode = dag.reconstruct(dao, roots.get(9)).orElseThrow();

    assertThat(fromCachedNode.hashTreeRoot()).isEqualTo(fullChain.hashTreeRoot());
    // Balances change every epoch, so the folded delta fields start from node 5's values
    assertThat(fromCachedNode).isEqualTo(states.get(9));
    assertThat(histograms.get("state_diff_reconstruct_chain_length"))
        .containsExactly(10.0, 6.0, 4.0);
  }

  @Test
  void reconstructionAppliesTheNodeItselfEvenWhenItsStateIsCached() {
    buildChain(2);
    writeEpochs(0, 1);
    final Map<String, List<Double>> histograms = new HashMap<>();
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, recordingMetrics(histograms));
    assertThat(dag.reconstructAndCache(dao, roots.get(1))).isPresent();

    assertReconstructs(1);
    // Starts from the snapshot, as node 1 is the head and node 0 is not cached
    assertThat(histograms.get("state_diff_reconstruct_chain_length")).containsExactly(2.0, 2.0);
  }

  @Test
  void firstWriteAfterRestartDiffsAgainstTheCachedAnchor() {
    buildChain(12);
    writeEpochs(0, 10);
    final StubMetricsSystem restartedMetrics = new StubMetricsSystem();
    final Map<String, List<Double>> histograms = new HashMap<>();
    dag =
        new StateDiffDag(
            spec, StateDiffDag.DEFAULT_LEVELS, recordingMetrics(restartedMetrics, histograms));
    // The finalized anchor, reconstructed when the store is loaded
    assertThat(dag.reconstructAndCache(dao, roots.get(10))).isPresent();
    final int reconstructions = histograms.get("state_diff_reconstruct_chain_length").size();

    writeEpochs(11, 11);

    assertThat(meta(roots.get(11)).parentNodeRoot()).isEqualTo(roots.get(10));
    assertThat(baseCache(restartedMetrics, "hit")).isEqualTo(1);
    assertThat(baseCache(restartedMetrics, "miss")).isZero();
    assertThat(histograms.get("state_diff_reconstruct_chain_length")).hasSize(reconstructions);
    assertReconstructs(11);
  }

  @Test
  void missedDiffBaseIsReconstructedFromTheNearestCachedNodeOfItsChain() {
    buildChain(14);
    writeEpochs(0, 12);
    final StubMetricsSystem restartedMetrics = new StubMetricsSystem();
    final Map<String, List<Double>> histograms = new HashMap<>();
    dag =
        new StateDiffDag(
            spec, StateDiffDag.DEFAULT_LEVELS, recordingMetrics(restartedMetrics, histograms));
    assertThat(dag.reconstructAndCache(dao, roots.get(8))).isPresent();

    // The parent, node 12, is not cached: nodes 9 to 12 are applied to the cached node 8
    writeEpochs(13, 13);

    assertThat(meta(roots.get(13)).parentNodeRoot()).isEqualTo(roots.get(12));
    assertThat(baseCache(restartedMetrics, "miss")).isEqualTo(1);
    assertThat(histograms.get("state_diff_reconstruct_chain_length")).containsExactly(9.0, 4.0);
    assertReconstructs(13);
  }

  @Test
  void failedTransactionDoesNotCountOrCacheItsNodes() {
    buildChain(2);
    writeEpochs(0, 0);
    final long written = nodeCount("written");
    final long periodic = snapshots("periodic");
    final long leafEntries = sectionEntries("leaves");

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(
          roots.get(1), states.get(1), epoch(1), epoch(1), ancestorsBefore(1), false);
      // The transaction fails before it is committed: its finalization would write a node it has
      // deleted
      transaction.deleteNodeIfStored(roots.get(0));
      assertThatThrownBy(
              () ->
                  transaction.onAnchorFinalized(
                      roots.get(0),
                      states.get(0),
                      epoch(0),
                      List.of(),
                      FinalizedRetention.anchorAndHotChains(Set.of())))
          .isInstanceOf(IllegalStateException.class);
    }

    assertThat(isStored(roots.get(0))).isTrue();
    assertThat(isStored(roots.get(1))).isFalse();
    assertThat(nodeCount("written")).isEqualTo(written);
    assertThat(snapshots("periodic")).isEqualTo(periodic);
    assertThat(sectionEntries("leaves")).isEqualTo(leafEntries);
    assertThat(dag.baseCache().find(roots.get(1))).isEmpty();
  }

  @Test
  void discardedFlushPublishesNoWrittenNodeButKeepsTheReconstructedDiffBase() {
    buildChain(2);
    writeEpochs(0, 0);
    // After a restart nothing is cached: the diff base of node 1, node 0, is reconstructed
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
    final long written = nodeCount("written");
    final long inserted = supernodeOps("inserted");
    final long incremented = supernodeOps("incremented");
    final long leafEntries = sectionEntries("leaves");

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(
          roots.get(1), states.get(1), epoch(1), epoch(1), ancestorsBefore(1), false);
      transaction.flushToUpdater();
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(roots.get(1))).isFalse();
    assertThat(nodeCount("written")).isEqualTo(written);
    assertThat(supernodeOps("inserted")).isEqualTo(inserted);
    assertThat(supernodeOps("incremented")).isEqualTo(incremented);
    assertThat(sectionEntries("leaves")).isEqualTo(leafEntries);
    assertThat(dag.metrics().writePhaseSeconds(WritePhase.WALK)).isZero();
    assertThat(dag.baseCache().find(roots.get(1))).isEmpty();
    // What was read stays observed and cached: the stored parent reconstructed on the miss
    assertThat(baseCache(metricsSystem, "miss")).isEqualTo(1);
    assertThat(dag.baseCache().find(roots.get(0))).isPresent();
  }

  @Test
  void publishesAWrittenNodeOnlyAfterTheCommit() {
    buildChain(1);

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(roots.get(0), states.get(0), epoch(0), epoch(0), List.of(), false);
      transaction.flushToUpdater();
      updater.commit();

      // Durable, but not published yet
      assertThat(isStored(roots.get(0))).isTrue();
      assertThat(nodeCount("written")).isZero();
      assertThat(snapshots("periodic")).isZero();
      assertThat(sectionEntries("leaves")).isZero();
      assertThat(supernodeOps("inserted")).isZero();
      assertThat(dag.metrics().writePhaseSeconds(WritePhase.WALK)).isZero();
      assertThat(dag.baseCache().find(roots.get(0))).isEmpty();

      transaction.publishAfterCommit();
    }

    assertThat(nodeCount("written")).isEqualTo(1);
    assertThat(snapshots("periodic")).isEqualTo(1);
    assertThat(sectionEntries("leaves")).isPositive();
    assertThat(supernodeOps("inserted")).isEqualTo(supernodeHashes(roots.get(0)).size());
    assertThat(dag.metrics().writePhaseSeconds(WritePhase.WALK)).isPositive();
    assertThat(dag.baseCache().find(roots.get(0))).isPresent();
  }

  @Test
  void discardedFlushPublishesNoDeletion() {
    buildChain(1);
    writeEpochs(0, 0);
    // Node 0 holds the only references of its supernodes
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodeIfStored(roots.get(0));
      transaction.flushToUpdater();
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(roots.get(0))).isTrue();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertThat(nodeCount("deleted")).isZero();
    assertThat(supernodeOps("deleted")).isZero();
  }

  @Test
  void publishesDeletionsOnlyAfterTheCommit() {
    buildChain(1);
    writeEpochs(0, 0);
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodeIfStored(roots.get(0));
      transaction.flushToUpdater();
      updater.commit();

      // Durable, but not published yet
      assertThat(isStored(roots.get(0))).isFalse();
      assertThat(nodeCount("deleted")).isZero();
      assertThat(supernodeOps("deleted")).isZero();

      transaction.publishAfterCommit();
    }

    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
      assertThat(dao.getStateSupernode(hash)).isEmpty();
    }
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(supernodeOps("deleted")).isEqualTo(hashes.size());
    assertDagConsistent();
  }

  @Test
  void publicationRequiresOneSuccessfulFlush() {
    buildChain(1);

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(roots.get(0), states.get(0), epoch(0), epoch(0), List.of(), false);
      assertThatThrownBy(transaction::publishAfterCommit).isInstanceOf(IllegalStateException.class);

      transaction.flushToUpdater();
      assertThatThrownBy(transaction::flushToUpdater).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> transaction.deleteNodeIfStored(roots.get(0)))
          .isInstanceOf(IllegalStateException.class);
      // No write after the flush, not even through the package entries
      assertThatThrownBy(
              () ->
                  transaction.writeNode(
                      dataStructureUtil.randomBytes32(), states.get(0), "0..0", 0, List.of(), true))
          .isInstanceOf(IllegalStateException.class);
      // Prune retention would change nothing here, so only the check at the entry can refuse it
      assertThatThrownBy(
              () ->
                  transaction.onAnchorFinalized(
                      roots.get(0),
                      states.get(0),
                      epoch(0),
                      List.of(),
                      FinalizedRetention.anchorAndHotChains(Set.of())))
          .isInstanceOf(IllegalStateException.class);
      updater.commit();

      transaction.publishAfterCommit();
      assertThatThrownBy(transaction::publishAfterCommit).isInstanceOf(IllegalStateException.class);
    }

    // Published exactly once
    assertThat(nodeCount("written")).isEqualTo(1);
    assertThat(supernodeOps("inserted")).isEqualTo(supernodeHashes(roots.get(0)).size());
  }

  @Test
  void countsPayloadSectionsOfWrittenNodes() {
    buildChain(2);

    writeEpochs(0, 1);

    final List<Bytes> nodes = List.of(payload(roots.get(0)), payload(roots.get(1)));
    final List<TreeDiff> diffs = nodes.stream().map(TreeDiffCodec::deserialize).toList();
    final List<TreeDiffCodec.SectionBytes> spans = nodes.stream().map(this::sectionBytes).toList();
    assertThat(sectionEntries("supernodes"))
        .isEqualTo(diffs.stream().mapToLong(diff -> diff.supernodes().size()).sum())
        .isPositive();
    assertThat(sectionBytes("supernodes"))
        .isEqualTo(spans.stream().mapToLong(TreeDiffCodec.SectionBytes::supernodes).sum());
    assertThat(sectionEntries("leaves")).isPositive();
    assertThat(sectionBytes("leaves"))
        .isEqualTo(spans.stream().mapToLong(TreeDiffCodec.SectionBytes::leaves).sum());
    // Balances and inactivity scores are delta sections, counted raw and compressed as stored
    assertThat(sectionEntries("deltas")).isPositive();
    assertThat(sectionEntries("deltas_compressed")).isEqualTo(sectionEntries("deltas"));
    assertThat(sectionBytes("deltas"))
        .isEqualTo(
            diffs.stream()
                .flatMap(diff -> diff.deltas().stream())
                .mapToLong(delta -> delta.encodedDeltas().size())
                .sum());
    assertThat(sectionBytes("deltas_compressed"))
        .isEqualTo(spans.stream().mapToLong(TreeDiffCodec.SectionBytes::deltas).sum())
        .isPositive()
        .isLessThan(sectionBytes("deltas"));
    // The sections as stored fill the payloads but for their version bytes
    assertThat(
            sectionBytes("leaves")
                + sectionBytes("supernodes")
                + sectionBytes("patches")
                + sectionBytes("zeroed")
                + sectionBytes("copied")
                + sectionBytes("deltas_compressed"))
        .isEqualTo(nodes.stream().mapToLong(node -> node.size() - 1).sum());
  }

  @Test
  void changedValidatorIsPatchedInlineWithoutStoringOrCountingASupernode() {
    buildChain(2);
    writeEpochs(0, 0);
    final Set<Bytes32> storedHashes = supernodeHashes(roots.get(0));
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    storedHashes.forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    final long insertedBefore = supernodeOps("inserted");
    final BeaconState changed = withChangedValidator(states.get(1));
    final Bytes32 changedRoot = roots.get(1);

    update(tx -> tx.writeNode(changedRoot, changed, epoch(1), epoch(1), ancestorsBefore(1), false));

    assertThat(meta(changedRoot).snapshot()).isFalse();
    final TreeDiff diff = TreeDiffCodec.deserialize(payload(changedRoot));
    assertThat(diff.supernodes()).isEmpty();
    assertThat(diff.patches())
        .singleElement()
        .satisfies(patch -> assertThat(patch.elementIndices().toIntArray()).containsExactly(0));
    // Nothing stored or counted for the patched supernode
    assertThat(supernodeOps("inserted")).isEqualTo(insertedBefore);
    storedHashes.forEach(
        hash -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(countsBefore.get(hash)));
    assertThat(sectionEntries("patches")).isEqualTo(1);
    // The patch section of the changed node, and the empty one of the snapshot below it
    assertThat(sectionBytes("patches"))
        .isEqualTo(
            sectionBytes(payload(changedRoot)).patches()
                + sectionBytes(payload(roots.get(0))).patches())
        .isGreaterThan(diff.patches().getFirst().elements().size());
    assertReconstructs(changedRoot, changed);
    setFinalizedCheckpoint(0);
    assertDagConsistent();

    // Deleting the node releases no reference
    update(tx -> tx.deleteNodeIfStored(changedRoot));
    storedHashes.forEach(
        hash -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(countsBefore.get(hash)));
    assertDagConsistent();
  }

  @Test
  void reconstructReturnsEmptyForUnknownRoot() {
    assertThat(dag.reconstruct(dao, dataStructureUtil.randomBytes32())).isEmpty();
    assertThat(dag.reconstructionChain(dao, dataStructureUtil.randomBytes32())).isEmpty();
  }

  @Test
  void verifyReportsConsistentDag() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.nodeCount()).isEqualTo(3);
    assertThat(report.supernodeCount()).isEqualTo(allSupernodeHashes().size()).isPositive();
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.missingSupernodes()).isEmpty();
    assertThat(report.unreferencedSupernodes()).isEmpty();
    assertThat(report.supernodesHashChecked()).isEqualTo(report.supernodeCount());
    assertThat(report.supernodeHashMismatches()).isEmpty();
    assertThat(report.nodesWithMissingParent()).isEmpty();
    assertThat(report.anchorRoot()).contains(roots.get(2));
    assertThat(report.anchorChainLength()).isEqualTo(3);
    assertThat(report.anchorReconstructionOk()).isTrue();
    assertThat(report.anchorReconstructionMillis()).isNotNegative();
    assertThat(report.anchorReconstructionError()).isEmpty();
    assertThat(report.unretainedNodes()).isEmpty();
    assertThat(report.hasProblems()).isFalse();
  }

  @Test
  void verifyReportsNodesOutsideTheChainsOfTheRetentionSeeds() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes32 strayRoot = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                strayRoot,
                withChangedValidator(states.get(0)),
                epoch(0),
                epoch(0),
                List.of(),
                false));
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(2));
    final Set<Bytes32> expected = new HashSet<>(roots);
    expected.add(strayRoot);
    anchorChain.forEach(expected::remove);

    final StateDiffVerificationReport report =
        dag.verify(dao, () -> Optional.of(Set.of(roots.get(2), dataStructureUtil.randomBytes32())));

    assertThat(report.unretainedNodes()).contains(expected.stream().sorted().toList());
    // A warning, not a problem
    assertThat(report.hasProblems()).isFalse();

    final StateDiffVerificationReport retainingAll =
        dag.verify(dao, () -> Optional.of(Set.of(roots.get(2), strayRoot)));
    assertThat(retainingAll.unretainedNodes()).contains(List.of());
  }

  @Test
  void verifyRetainsNothingBelowAnUndecodableLink() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(2));
    assertThat(anchorChain).hasSize(3);

    putRaw(schema.getColumnStateDiffNodeMeta(), anchorChain.get(1), Bytes.of(3, 2, 3));

    // The corrupt node is reported as such, not as unretained; the chain below it is cut off
    final StateDiffVerificationReport report =
        dag.verify(dao, () -> Optional.of(Set.of(roots.get(2))));
    assertThat(report.corruptNodes())
        .extracting(CorruptNode::root)
        .containsExactly(anchorChain.get(1));
    assertThat(report.unretainedNodes()).contains(List.of(anchorChain.get(2)));
  }

  @Test
  void verifyReportsRefCountMismatch() {
    buildChain(2);
    writeEpochs(0, 1);
    setFinalizedCheckpoint(1);
    final Bytes32 hash = supernodeHashes(roots.get(0)).iterator().next();
    final UInt64 count = dao.getStateSupernodeRefCount(hash).orElseThrow();

    updateDao(updater -> updater.setStateSupernodeRefCount(hash, count.plus(3)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.refCountMismatches())
        .containsExactly(
            new StateDiffVerificationReport.RefCountMismatch(
                hash, count.longValue(), Optional.of(count.plus(3))));
    assertThat(report.missingSupernodes()).isEmpty();
    // Reconstruction does not depend on counts
    assertThat(report.anchorReconstructionOk()).isTrue();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyReportsMissingAndUnreferencedSupernodes() {
    buildChain(1);
    writeEpochs(0, 0);
    setFinalizedCheckpoint(0);
    final Bytes32 hash = supernodeHashes(roots.get(0)).iterator().next();
    final Bytes ssz = dao.getStateSupernode(hash).orElseThrow();
    final Bytes32 orphanHash = dataStructureUtil.randomBytes32();

    updateDao(
        updater -> {
          updater.deleteStateSupernode(hash);
          updater.putStateSupernode(orphanHash, ssz);
        });

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    // Deleting the supernode removed its count too
    assertThat(report.refCountMismatches())
        .containsExactly(
            new StateDiffVerificationReport.RefCountMismatch(hash, 1, Optional.empty()));
    assertThat(report.missingSupernodes()).containsExactly(hash);
    assertThat(report.unreferencedSupernodes()).containsExactly(orphanHash);
    // Neither the missing nor the unreferenced supernode can be hashed
    assertThat(report.supernodesHashChecked()).isEqualTo(report.supernodeCount() - 1);
    assertThat(report.supernodeHashMismatches()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(error -> assertThat(error).contains(hash.toHexString()));
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyReportsSupernodesWhoseContentDoesNotHashToTheirKey() {
    buildChain(1);
    writeEpochs(0, 0);
    setFinalizedCheckpoint(0);
    final Bytes32 changedRoot = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                changedRoot,
                withChangedValidator(states.get(0)),
                epoch(0),
                epoch(0),
                List.of(),
                false));
    final Set<Bytes32> allHashes = new HashSet<>(supernodeHashes(roots.get(0)));
    allHashes.addAll(supernodeHashes(changedRoot));
    final List<Bytes32> hashes = allHashes.stream().sorted().toList();
    assertThat(hashes).hasSizeGreaterThan(1);
    final Bytes32 flippedHash = hashes.get(0);
    final Bytes32 truncatedHash = hashes.get(1);
    final Bytes flipped = dao.getStateSupernode(flippedHash).orElseThrow();
    final Bytes truncated = dao.getStateSupernode(truncatedHash).orElseThrow();

    updateDao(
        updater -> {
          updater.putStateSupernode(
              flippedHash, Bytes.concatenate(Bytes.of((byte) ~flipped.get(0)), flipped.slice(1)));
          updater.putStateSupernode(truncatedHash, truncated.slice(0, truncated.size() - 1));
        });

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.supernodesHashChecked()).isEqualTo(hashes.size());
    assertThat(report.supernodeHashMismatches()).containsExactly(flippedHash, truncatedHash);
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void reconstructionFailsWhenSupernodeContentDoesNotMatchItsKey() {
    buildChain(1);
    writeEpochs(0, 0);
    final Bytes32 hash = supernodeHashes(roots.get(0)).iterator().next();
    final Bytes ssz = dao.getStateSupernode(hash).orElseThrow();

    updateDao(
        updater ->
            updater.putStateSupernode(
                hash, Bytes.concatenate(Bytes.of((byte) ~ssz.get(0)), ssz.slice(1))));

    // A supernode is hashed from its content, so the state root check sees the tampered content
    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(0)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("Reconstructed state of node " + roots.get(0))
        .hasMessageContaining("but the node records " + states.get(0).hashTreeRoot());
    assertThat(verificationFailures()).isEqualTo(1);
  }

  @Test
  void reconstructionHasTheSupernodesItRebuiltHashedBeforeTheRootCheck() {
    buildChain(1);
    writeEpochs(0, 0);
    final int supernodeCount = supernodeHashes(roots.get(0)).size();
    assertThat(supernodeCount).isPositive();
    // For each call of the hasher, the supernodes it is given and the digests their roots still
    // take: none would mean the root check had hashed them before the hasher got them
    final List<Integer> supernodesGiven = new ArrayList<>();
    final List<Integer> digestsLeftToHash = new ArrayList<>();
    final ParallelSupernodeHasher hasher = spy(new ParallelSupernodeHasher(1, 2));
    doAnswer(
            invocation -> {
              final Collection<SszSuperNode> supernodes = invocation.getArgument(0);
              final Sha256 sha256 = spy(Hash.getSha256Instance());
              supernodes.forEach(node -> node.hashTreeRoot(sha256));
              supernodesGiven.add(supernodes.size());
              digestsLeftToHash.add(mockingDetails(sha256).getInvocations().size());
              return invocation.callRealMethod();
            })
        .when(hasher)
        .hash(any());
    // Nothing cached, so the chain is applied from its snapshot
    final StateDiffDag reader = new StateDiffDag(spec, dag.levels(), metricsSystem, hasher);

    final BeaconState reconstructed = reader.reconstruct(dao, roots.get(0)).orElseThrow();

    assertThat(reconstructed).isEqualTo(states.get(0));
    assertThat(supernodesGiven).containsExactly(supernodeCount);
    assertThat(digestsLeftToHash).singleElement().satisfies(left -> assertThat(left).isPositive());
  }

  @Test
  void reconstructionLoadsTheSupernodesOfEachLinkInOneBatch() {
    dao = spy(createDao(db, schema));
    buildChain(3);
    writeEpochs(0, 2);
    final List<Bytes32> chain = dag.reconstructionChain(dao, roots.get(2));
    final long linksWithSupernodes =
        chain.stream().filter(root -> !supernodeHashes(root).isEmpty()).count();
    assertThat(linksWithSupernodes).isPositive();
    clearInvocations(dao);

    assertThat(uncachedDag().reconstruct(dao, roots.get(2)).orElseThrow()).isEqualTo(states.get(2));

    final List<String> supernodeReads =
        mockingDetails(dao).getInvocations().stream()
            .map(invocation -> invocation.getMethod().getName())
            .filter(name -> name.startsWith("getStateSupernode"))
            .toList();
    assertThat(supernodeReads)
        .containsOnly("getStateSupernodes")
        .hasSize((int) linksWithSupernodes);
  }

  @Test
  void transactionReaderServesPendingSupernodesBeforeCommittedOnes() {
    buildChain(1);
    writeEpochs(0, 0);
    final Set<Bytes32> committedHashes = supernodeHashes(roots.get(0));
    final Bytes32 committedHash = committedHashes.iterator().next();
    final Bytes32 missingHash = dataStructureUtil.randomBytes32();
    // A changed validator puts its supernode in the new node only
    final BeaconState changed = withChangedValidator(states.get(0));
    final Bytes32 changedRoot = dataStructureUtil.randomBytes32();

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.writeNode(changedRoot, changed, epoch(0), epoch(0), List.of(), false);
      final Set<Bytes32> pendingHashes = supernodeHashes(transaction, changedRoot);
      pendingHashes.removeAll(committedHashes);
      assertThat(pendingHashes).isNotEmpty();
      pendingHashes.forEach(hash -> assertThat(dao.getStateSupernode(hash)).isEmpty());
      final List<Bytes32> found = new ArrayList<>(pendingHashes);
      found.add(committedHash);
      final List<Bytes32> requested = new ArrayList<>(found);
      requested.add(missingHash);

      final Map<Bytes32, Bytes> loaded = transaction.reader().loadAll(requested);

      assertThat(loaded.keySet()).containsExactlyInAnyOrderElementsOf(found);
      assertThat(loaded.get(committedHash))
          .isEqualTo(dao.getStateSupernode(committedHash).orElseThrow());
      assertThat(
              dag.reconstruct(transaction.reader(), changedRoot, root -> Optional.empty())
                  .orElseThrow())
          .isEqualTo(changed);
    }
  }

  @Test
  void appliersAreMemoizedPerMilestoneAcrossReaders() {
    buildChain(1);
    writeEpochs(0, 0);
    final TreeDiffApplier applier = dag.support().applierFor(states.get(0).getSlot());

    assertReconstructs(0);
    update(
        tx ->
            assertThat(dag.reconstruct(tx.reader(), roots.get(0), root -> Optional.empty()))
                .isPresent());

    assertThat(dag.support().applierFor(states.get(0).getSlot())).isSameAs(applier);
  }

  @Test
  void verifyReportsOnlyCycleMembersOutsideTheAnchorChain() {
    buildChain(6);
    writeEpochs(0, 5);
    setFinalizedCheckpoint(0);
    // 2 -> 1 -> 1 and 5 -> 4 -> 3 -> 4, with a healthy anchor at 0.
    for (final int index : List.of(1, 3)) {
      final Bytes32 root = roots.get(index);
      final StateDiffNodeMeta meta = meta(root);
      overwriteMeta(
          root,
          new StateDiffNodeMeta(
              meta.stateSlot(),
              meta.stateRoot(),
              meta.level(),
              roots.get(index == 1 ? 1 : 4),
              meta.refsChecksum()));
    }

    final StateDiffVerificationReport report =
        dag.verify(dao, () -> Optional.of(Set.of(roots.get(0), roots.get(2), roots.get(5))));

    assertThat(report.anchorReconstructionOk()).isTrue();
    assertThat(report.hasProblems()).isTrue();
    assertThat(report.corruptNodes())
        .extracting(CorruptNode::root)
        .containsExactlyInAnyOrder(roots.get(1), roots.get(3), roots.get(4));
    assertThat(report.unretainedNodes()).contains(List.of());
    assertThat(report.refCountMismatches()).isEmpty();
  }

  @Test
  void verifyReportsNodeWithMissingParent() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);

    // Bypasses the transaction, so the supernode references of the deleted node are not released
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(1)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.nodesWithMissingParent()).containsExactly(roots.get(2));
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorChainLength()).isZero();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyReportsCorruptCompressedDeltasOutsideTheAnchorChain() {
    buildChain(2);
    writeEpochs(0, 0);
    setFinalizedCheckpoint(0);
    final Bytes32 root = roots.get(1);
    update(tx -> tx.writeNode(root, states.get(1), epoch(1), epoch(1), List.of(), true));

    // Damage the end of the last compressed delta, leaving the frame header readable.
    final MutableBytes damaged = payload(root).mutableCopy();
    damaged.mutableSlice(damaged.size() - 8, 8).fill((byte) 0xff);
    assertThat(TreeDiffCodec.supernodeEntries(damaged)).isNotEmpty();
    overwritePayload(root, damaged);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.anchorReconstructionOk()).isTrue();
    assertThat(report.hasProblems()).isTrue();
    assertThat(report.corruptNodes())
        .singleElement()
        .satisfies(
            node -> {
              assertThat(node.root()).isEqualTo(root);
              assertThat(node.reason()).contains("Corrupt compressed deltas");
            });
  }

  @Test
  void verifyReportsCorruptNode() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);

    // Metadata of the current version cut short
    putRaw(schema.getColumnStateDiffNodeMeta(), roots.get(1), Bytes.of(3, 2, 3));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.corruptNodes())
        .singleElement()
        .satisfies(
            node -> {
              assertThat(node.root()).isEqualTo(roots.get(1));
              assertThat(node.reason()).contains("3 bytes instead of 78");
            });
    assertThat(report.nodesWithMissingParent()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(error -> assertThat(error).contains(roots.get(1).toHexString()));
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyReportsANodeWithMetadataAndNoPayload() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // The diff is the anchor; its two supernodes are also the other snapshot's
    updateDao(updater -> updater.setFinalizedCheckpoint(new Checkpoint(epoch(1), nodes.diff())));
    final Set<Bytes32> lostReferences = supernodeHashes(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodePayloads(), nodes.diff());

    final StateDiffVerificationReport report =
        dag.verify(dao, () -> Optional.of(Set.of(nodes.diff(), nodes.otherSnapshot())));

    assertThat(report.nodeCount()).isEqualTo(3);
    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(nodes.diff(), NodeValueProblem.Kind.NO_PAYLOAD));
    // Reported once, as a missing value, and its metadata still links its neighbours: the walk
    // from the anchor passes through it to its snapshot
    assertThat(report.corruptNodes()).isEmpty();
    assertThat(report.nodesWithMissingParent()).isEmpty();
    assertThat(report.unretainedNodes()).contains(List.of());
    // Its references are recounted from no payload: each count it holds is one above the recount
    assertThat(report.refCountMismatches())
        .allSatisfy(
            mismatch ->
                assertThat(mismatch.storedCount())
                    .contains(UInt64.valueOf(mismatch.referencingNodes() + 1)))
        .extracting(StateDiffVerificationReport.RefCountMismatch::hash)
        .containsExactlyInAnyOrderElementsOf(lostReferences);
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(
            error ->
                assertThat(error)
                    .contains(nodes.diff().toHexString())
                    .contains("has metadata and no payload"));
  }

  @Test
  void verifyReportsANodeWithMetadataAndNoReferenceList() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    deleteRaw(schema.getColumnStateDiffNodeRefs(), roots.get(1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.NO_REFS));
    // Counted from the payloads, which are intact
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.corruptNodes()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  @Test
  void verifyDoesNotReportTheEmptyReferenceListOfANodeWithoutSupernodes() {
    buildChain(2);
    writeEpochs(0, 0);
    // A changed validator is patched inline: the diff references no supernode
    final BeaconState changed = withChangedValidator(states.get(1));
    update(
        tx -> tx.writeNode(roots.get(1), changed, epoch(1), epoch(1), ancestorsBefore(1), false));
    assertThat(dao.getStateDiffNodeRefs(roots.get(1))).contains(Bytes.EMPTY);
    setFinalizedCheckpoint(1);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.hasProblems()).describedAs("%s", report).isFalse();
  }

  @ParameterizedTest
  @EnumSource(
      value = NodeValueProblem.Kind.class,
      names = {"PAYLOAD_WITHOUT_METADATA", "REFS_WITHOUT_METADATA"})
  void verifyReportsAValueWithoutMetadata(final NodeValueProblem.Kind kind) {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes32 leftover = dataStructureUtil.randomBytes32();
    switch (kind) {
      // Found by the stream of the payloads
      case PAYLOAD_WITHOUT_METADATA ->
          putRaw(schema.getColumnStateDiffNodePayloads(), leftover, payload(roots.get(1)));
      // Found by the stream of the reference lists
      case REFS_WITHOUT_METADATA ->
          putRefs(leftover, dao.getStateDiffNodeRefs(roots.get(1)).orElseThrow());
      default -> throw new IllegalArgumentException("Not a value without metadata: " + kind);
    }

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(report, new NodeValueProblem(leftover, kind));
    assertThat(report.nodeCount()).isEqualTo(3);
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  /** What is changed of a node's reference list and of the checksum its metadata records for it. */
  enum RefsDamage {
    CHECKSUM_ALONE,
    LIST_AND_CHECKSUM,
    LIST_ALONE
  }

  @ParameterizedTest
  @EnumSource(RefsDamage.class)
  void verifyReportsADamagedReferenceListUnderTheKindsOfItsDamage(final RefsDamage damage) {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes32 root = roots.get(1);
    final StateDiffNodeMeta meta = meta(root);
    final Bytes wrongRefs = withExtraHash(root);
    final List<NodeValueProblem.Kind> expectedKinds =
        switch (damage) {
          // The list matches the payload; the checksum recorded for it does not
          case CHECKSUM_ALONE -> {
            overwriteRefsChecksum(root, meta, meta.refsChecksum() + 1);
            yield List.of(NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH);
          }
          // List and checksum changed together: only a comparison with the payload finds it
          case LIST_AND_CHECKSUM -> {
            putRefs(root, wrongRefs);
            overwriteRefsChecksum(root, meta, StateDiffNodeRefs.checksum(wrongRefs));
            yield List.of(NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD);
          }
          // The list changed and the checksum not: reported under both kinds
          case LIST_ALONE -> {
            putRefs(root, wrongRefs);
            yield List.of(
                NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH,
                NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD);
          }
        };

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report,
        expectedKinds.stream()
            .map(kind -> new NodeValueProblem(root, kind))
            .toArray(NodeValueProblem[]::new));
    // Counted from the payloads, not from the list
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.missingSupernodes()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  /** Stores {@code meta} for {@code root} with {@code refsChecksum} as its checksum. */
  private void overwriteRefsChecksum(
      final Bytes32 root, final StateDiffNodeMeta meta, final int refsChecksum) {
    overwriteMeta(
        root,
        new StateDiffNodeMeta(
            meta.stateSlot(), meta.stateRoot(), meta.level(), meta.parentNodeRoot(), refsChecksum));
  }

  @Test
  void verifyCountsANodeWhoseMetadataAloneWasLostAsALeftoverAndNoCountGoesBelowItsTrueValue() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> leftoverReferences = supernodeHashes(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodeMeta(), nodes.diff());

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.nodeCount()).isEqualTo(2);
    assertThat(report.nodeValueProblems())
        .containsExactly(
            new NodeValueProblem(nodes.diff(), NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA),
            new NodeValueProblem(nodes.diff(), NodeValueProblem.Kind.REFS_WITHOUT_METADATA));
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.hasProblems()).isTrue();
    // The counts the leftover holds stay: each of its supernodes is counted once more than the
    // stored nodes referencing it. Every other count equals its recount, so none is below it
    assertThat(report.refCountMismatches())
        .extracting(StateDiffVerificationReport.RefCountMismatch::hash)
        .containsExactlyInAnyOrderElementsOf(leftoverReferences);
    assertThat(report.refCountMismatches())
        .allSatisfy(
            mismatch -> {
              assertThat(mismatch.storedCount())
                  .hasValueSatisfying(
                      stored ->
                          assertThat(stored.longValue())
                              .isGreaterThanOrEqualTo(mismatch.referencingNodes()));
              assertThat(mismatch.storedCount())
                  .contains(UInt64.valueOf(mismatch.referencingNodes() + 1));
            });
  }

  @Test
  void nodeWrittenOverTheLeftoverOfALostMetadataLeavesTheLeftoversCountsOneTooHigh() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 root = nodes.diff();
    final List<Optional<Bytes>> leftover = storedValues(root);
    final Set<Bytes32> leftoverReferences = supernodeHashes(root);
    deleteRaw(schema.getColumnStateDiffNodeMeta(), root);
    final long written = nodeCount("written");

    // A snapshot of the first state, which references none of the leftover's supernodes
    update(tx -> tx.writeNode(root, nodes.firstState(), epoch(2), epoch(2), List.of(), true));

    assertThat(nodeCount("written")).isEqualTo(written + 1);
    assertThat(meta(root).snapshot()).isTrue();
    assertValuesOfANewNode(root, nodes.firstState(), leftover);
    assertReconstructs(root, nodes.firstState());
    assertOnlyCountsOneAboveTheRecount(leftoverReferences);
  }

  /** Asserts that {@code report} has exactly {@code expected} node value problems, and no other. */
  private static void assertOnlyNodeValueProblems(
      final StateDiffVerificationReport report, final NodeValueProblem... expected) {
    assertThat(report.nodeValueProblems()).describedAs("%s", report).containsExactly(expected);
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.hasProblems()).isTrue();
  }

  /**
   * The reference list of {@code root} with one hash the payload does not reference: well formed,
   * and not the payload's.
   */
  private Bytes withExtraHash(final Bytes32 root) {
    final List<Bytes32> hashes =
        new ArrayList<>(StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(root).orElseThrow()));
    hashes.add(dataStructureUtil.randomBytes32());
    return StateDiffNodeRefs.canonical(hashes);
  }

  @Test
  void verifyReportsTheMissingPayloadOfASnapshotBelowTheAnchor() {
    buildChain(2);
    writeEpochs(0, 1);
    setFinalizedCheckpoint(1);
    assertThat(dag.reconstructionChain(dao, roots.get(1)))
        .containsExactly(roots.get(1), roots.get(0));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(0));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(roots.get(0), NodeValueProblem.Kind.NO_PAYLOAD));
    assertThat(report.corruptNodes()).isEmpty();
    assertThat(report.nodesWithMissingParent()).isEmpty();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(
            error ->
                assertThat(error)
                    .contains("State diff node " + roots.get(0) + " has metadata and no payload"));
  }

  @Test
  void verifyReportsANodeWithUndecodableMetadataAndNoPayloadAsBoth() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    corruptMeta(roots.get(1));
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.NO_PAYLOAD));
    assertThat(report.corruptNodes())
        .singleElement()
        .satisfies(
            node -> {
              assertThat(node.root()).isEqualTo(roots.get(1));
              assertThat(node.reason()).contains("Unknown state diff node metadata version 255");
            });
  }

  @Test
  void verifyReportsANodeWithMetadataAloneAsMissingItsPayloadAndItsList() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(1));
    deleteRaw(schema.getColumnStateDiffNodeRefs(), roots.get(1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report,
        new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.NO_PAYLOAD),
        new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.NO_REFS));
    assertThat(report.corruptNodes()).isEmpty();
  }

  @Test
  void outOfOrderHashesFailVerificationAndPreventDeletion() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final List<Bytes32> hashes =
        StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow());
    assertThat(hashes).hasSize(2);

    assertNonCanonicalRefsRejected(nodes.diff(), Bytes.concatenate(hashes.get(1), hashes.get(0)));
  }

  @Test
  void repeatedHashesFailVerificationAndPreventDeletion() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final List<Bytes32> hashes =
        StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow());
    assertThat(hashes).hasSize(2);

    assertNonCanonicalRefsRejected(
        nodes.diff(), Bytes.concatenate(hashes.get(0), hashes.get(0), hashes.get(1)));
  }

  /**
   * Replaces the reference list of {@code root} with {@code refs}, which holds the same hashes as
   * the payload, and the checksum of its metadata with that of {@code refs}; checks that verify
   * reports the list as differing from the payload, and nothing else of the node.
   */
  private void assertNonCanonicalRefsRejected(final Bytes32 root, final Bytes refs) {
    assertThat(new HashSet<>(StateDiffNodeRefs.hashes(refs)))
        .isEqualTo(new HashSet<>(StateDiffNodeRefs.hashes(payloadRefs(root))));
    putRefs(root, refs);
    overwriteRefsChecksum(root, meta(root), StateDiffNodeRefs.checksum(refs));

    final StoreContent before = storeContent(db);
    assertThatThrownBy(() -> update(tx -> tx.deleteNodeIfStored(root)))
        .isInstanceOf(DatabaseInconsistencyException.class)
        .hasMessageContaining("reference hashes are not strictly ascending");
    assertThat(storeContent(db)).isEqualTo(before);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(root, NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.corruptNodes()).isEmpty();
  }

  @Test
  void verifyReadsEachPayloadOnceInItsScanAndAgainOnlyForTheAnchorsChain() {
    useEmptyDb(true);
    buildChain(6);
    writeEpochs(0, 5);
    setFinalizedCheckpoint(3);
    final List<Bytes32> anchorChain = dag.reconstructionChain(dao, roots.get(3));
    // Nodes off the anchor's chain too
    assertThat(anchorChain).hasSizeLessThan(roots.size());
    clearInvocations(db);

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.hasProblems()).describedAs("%s", report).isFalse();
    assertThat(report.nodeCount()).isEqualTo(roots.size());
    final KvStoreColumn<Bytes32, Bytes> payloads = schema.getColumnStateDiffNodePayloads();
    assertThat(streams(db, payloads)).isEqualTo(1);
    assertThat(keyStreams(db, payloads)).isZero();
    // Read by key only by the anchor's reconstruction, each link once
    assertThat(valueReads(db, payloads)).containsExactlyInAnyOrderElementsOf(anchorChain);
  }

  @Test
  void verifyReportsMissingAnchorNode() {
    buildChain(1);
    writeEpochs(0, 0);
    final Bytes32 unknownRoot = dataStructureUtil.randomBytes32();
    updateDao(updater -> updater.setFinalizedCheckpoint(new Checkpoint(epoch(1), unknownRoot)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.anchorRoot()).contains(unknownRoot);
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(error -> assertThat(error).contains("No state diff node"));
    assertThat(report.hasProblems()).isTrue();
  }

  private void useSpec(final Spec newSpec) {
    spec = newSpec;
    dataStructureUtil = new DataStructureUtil(spec);
    useEmptyDb(false);
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
  }

  private Set<Bytes32> allSupernodeHashes() {
    final Set<Bytes32> hashes = new HashSet<>();
    roots.forEach(root -> hashes.addAll(supernodeHashes(root)));
    return hashes;
  }

  /** Replaces the spec, and what was built on it, by one that forks to Fulu at {@code epoch}. */
  private void setUpWithFuluForkEpoch(final int epoch) {
    spec = TestSpecFactory.createMinimalWithFuluForkEpoch(UInt64.valueOf(epoch));
    dataStructureUtil = new DataStructureUtil(spec);
    useEmptyDb(false);
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
  }

  /**
   * Runs {@link #update} and checks it logs exactly one error, which names {@code root} and
   * contains {@code message}.
   */
  private void updateLoggingOneError(
      final Bytes32 root, final String message, final Consumer<StateDiffDagTransaction> action) {
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(action);

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(log -> assertThat(log).contains(root.toHexString()).contains(message));
    }
  }

  /**
   * Writes a snapshot of a state with 512 validators whose two validator supernodes are equal, and
   * equal to the first one of the first state of {@link #writeSupernodeNodes()}: one supernode at
   * two positions.
   */
  private Bytes32 writeTwinSnapshot() {
    final BeaconState twin = withValidators(states.get(0), 512, i -> UInt64.valueOf(i % 256));
    final Bytes32 root = dataStructureUtil.randomBytes32();
    update(tx -> tx.writeNode(root, twin, epoch(1), epoch(1), List.of(), true));
    return root;
  }

  /**
   * Replaces the reference list of {@code root} alone with {@code refs}, which may be any bytes.
   */
  private void putRefs(final Bytes32 root, final Bytes refs) {
    putRaw(schema.getColumnStateDiffNodeRefs(), root, refs);
  }

  /** Replaces the metadata of {@code root} alone with a copy naming {@code stateRoot}. */
  private void overwriteStateRoot(final Bytes32 root, final Bytes32 stateRoot) {
    final StateDiffNodeMeta meta = meta(root);
    overwriteMeta(
        root,
        new StateDiffNodeMeta(
            meta.stateSlot(), stateRoot, meta.level(), meta.parentNodeRoot(), meta.refsChecksum()));
  }

  /** Removes the reference count of the supernode {@code hash} alone, leaving its bytes. */
  private void deleteRefCount(final Bytes32 hash) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.delete(schema.getColumnStateSupernodeRefCounts(), hash);
      transaction.commit();
    }
  }

  private static StubMetricsSystem recordingMetrics(final Map<String, List<Double>> histograms) {
    return recordingMetrics(new StubMetricsSystem(), histograms);
  }

  /** {@code metrics}' counters, with the observations of every histogram recorded by name. */
  private static StubMetricsSystem recordingMetrics(
      final StubMetricsSystem metrics, final Map<String, List<Double>> histograms) {
    return new StubMetricsSystem() {
      @Override
      public LabelledMetric<Counter> createLabelledCounter(
          final MetricCategory category,
          final String name,
          final String help,
          final String... labelNames) {
        return metrics.createLabelledCounter(category, name, help, labelNames);
      }

      @Override
      public Histogram createHistogram(
          final MetricCategory category,
          final String name,
          final String help,
          final double[] buckets) {
        final List<Double> observations = histograms.computeIfAbsent(name, __ -> new ArrayList<>());
        return observations::add;
      }

      @Override
      public LabelledMetric<Histogram> createLabelledHistogram(
          final MetricCategory category,
          final String name,
          final String help,
          final double[] buckets,
          final String... labelNames) {
        final List<Double> observations = histograms.computeIfAbsent(name, __ -> new ArrayList<>());
        return labels -> observations::add;
      }
    };
  }

  private long sectionEntries(final String section) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_section_entries_total", section);
  }

  /** The section spans of a stored payload, which re-encodes to the same bytes. */
  private TreeDiffCodec.SectionBytes sectionBytes(final Bytes payload) {
    final TreeDiffCodec.Encoded encoded =
        TreeDiffCodec.encode(TreeDiffCodec.deserialize(payload), 0);
    assertThat(encoded.payload()).isEqualTo(payload);
    return encoded.sectionBytes();
  }

  private long sectionBytes(final String section) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_section_bytes_total", section);
  }
}
