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
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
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
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.MockKvStoreInstance;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedStateSnapshotStorageLogic;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffMetrics.WritePhase;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;

class StateDiffDagTest {

  private static final int VALIDATOR_COUNT = 32;

  /** Leaves the retention check out, for the tests of the other checks. */
  private static final Function<Set<Bytes32>, Optional<Set<Bytes32>>> NOT_CHECKED =
      nodeRoots -> Optional.empty();

  private Spec spec = TestSpecFactory.createMinimalElectra();
  private DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);

  /** The store under {@link #dao}, for damage to a single value of a node. */
  private KvStoreAccessor db = createDb(schema);

  private KvStoreCombinedDao dao = createDao(db, schema);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private StateDiffDag dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);

  private final List<BeaconState> states = new ArrayList<>();
  private final List<Bytes32> roots = new ArrayList<>();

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
      assertThat(refs).isEqualTo(StateDiffNodeRefs.ofPayload(payload));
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
    assertThat(dag.chainRoots(dao, List.of(roots.get(19), roots.get(5))))
        .contains(roots.get(17), roots.get(5));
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

    updateLoggingOneError(
        roots.get(4),
        "writing it as a snapshot",
        tx ->
            tx.writeNodeOrSnapshot(
                roots.get(4), states.get(4), epoch(4), epoch(4), ancestorsBefore(4)));

    assertThat(meta(roots.get(4)).snapshot()).isTrue();
    assertThat(snapshots("forced")).isEqualTo(1);
    assertReconstructs(4);
  }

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
  void deleteNodesReleasesSupernodes() {
    buildChain(2);
    writeEpochs(0, 1);
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    update(
        tx -> {
          tx.deleteNodes(List.of(roots.get(1), roots.get(0), dataStructureUtil.randomBytes32()));
          // Each of the three values of a committed node the transaction deleted reads as absent
          assertThat(tx.reader().getMeta(roots.get(0))).isEmpty();
          assertThat(tx.reader().getPayload(roots.get(0))).isEmpty();
          assertThat(tx.reader().getRefs(roots.get(0))).isEmpty();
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
  void deleteNodesReleasesTheIntactListOfANodeWhosePayloadIsCorrupt() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffHashes = supernodeHashes(nodes.diff());
    // A pruned node whose payload cannot be decoded: its reference list is not read from it
    overwritePayload(nodes.diff(), Bytes.of(9, 9, 9));

    update(tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertThat(nodeCount("refs_rebuilt")).isZero();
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

    update(tx -> tx.deleteNodes(List.of(rootA)));

    assertThat(isStored(rootA)).isFalse();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertReconstructs(rootB, states.get(0));
    assertDagConsistent();
  }

  enum RefsDamage {
    REMOVED,
    TRUNCATED,
    ONE_HASH_SHORT,
    ONE_HASH_REPLACED,
    ONE_EXTRA,
    ANOTHER_NODES_LIST
  }

  @ParameterizedTest
  @EnumSource(RefsDamage.class)
  void deleteReleasesExactlyTheNodesReferencesWhateverHappenedToItsList(final RefsDamage damage) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow();
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    assertThat(refs.size()).isEqualTo(2 * Bytes32.SIZE);
    assertThat(otherRefs).isNotEqualTo(refs);
    // Held by both snapshots and not by the diff: releasing it for the diff would leave it one
    // reference short
    final Bytes32 foreign = onlyInOtherSnapshot(nodes);
    final Bytes lastHashCut = refs.slice(0, refs.size() - Bytes32.SIZE);
    switch (damage) {
      case REMOVED -> deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
      case TRUNCATED -> putRefs(nodes.diff(), refs.slice(0, refs.size() - 1));
      case ONE_HASH_SHORT -> putRefs(nodes.diff(), lastHashCut);
      case ONE_HASH_REPLACED -> putRefs(nodes.diff(), Bytes.concatenate(lastHashCut, foreign));
      case ONE_EXTRA -> putRefs(nodes.diff(), Bytes.concatenate(refs, foreign));
      case ANOTHER_NODES_LIST -> putRefs(nodes.diff(), otherRefs);
    }

    updateLoggingOneError(
        nodes.diff(), "rebuilt from its payload", tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    // Every count equals the number of stored nodes referencing its supernode
    assertDagConsistent();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(nodeCount("refs_rebuilt")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertReconstructs(nodes.snapshot(), nodes.firstState());
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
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
    deleteRaw(schema.getColumnStateDiffNodeRefs(), twin);

    updateLoggingOneError(twin, "rebuilt from its payload", tx -> tx.deleteNodes(List.of(twin)));

    // The list rebuilt from the payload holds the hash once and matches the checksum
    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(2));
    assertThat(isStored(twin)).isFalse();
    assertThat(nodeCount("refs_rebuilt")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
  }

  @Test
  void deleteWithAnIntactListReadsNoPayload() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    clearInvocations(db);

    update(
        tx -> {
          tx.deleteNodes(List.of(nodes.diff()));
          assertThat(tx.deleteNodeIfStored(nodes.otherSnapshot())).isTrue();
        });

    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrder(nodes.diff(), nodes.otherSnapshot());
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrder(nodes.diff(), nodes.otherSnapshot());
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertThat(nodeCount("refs_rebuilt")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
  }

  @Test
  void deleteWithListAndPayloadBothUnusableReleasesNothingAndIsCountedCorrupt() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 twin = writeTwinSnapshot();
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot())) {
      supernodeHashes(root)
          .forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    }
    assertThat(countsBefore).hasSize(5);
    // List missing, payload missing
    deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodePayloads(), nodes.diff());
    // List failing the checksum, payload undecodable
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    putRefs(nodes.otherSnapshot(), otherRefs.slice(0, otherRefs.size() - 1));
    overwritePayload(nodes.otherSnapshot(), Bytes.of(9, 9, 9));
    // List missing, payload of another node, whose list fails the checksum too
    deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.snapshot());
    overwritePayload(nodes.snapshot(), payload(twin));
    // Metadata undecodable, list missing, payload undecodable
    corruptMeta(twin);
    deleteRaw(schema.getColumnStateDiffNodeRefs(), twin);
    overwritePayload(twin, Bytes.of(9, 9, 9));
    final Map<Bytes32, String> problems =
        Map.of(
            nodes.diff(),
            "payload missing",
            nodes.otherSnapshot(),
            "payload undecodable",
            nodes.snapshot(),
            "the list rebuilt from its payload fails the checksum",
            twin,
            "metadata undecodable");

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(
          tx ->
              tx.deleteNodes(List.of(nodes.diff(), nodes.otherSnapshot(), nodes.snapshot(), twin)));

      assertThat(logCaptor.getErrorLogs()).hasSize(problems.size());
      problems.forEach(
          (root, problem) ->
              assertThat(logCaptor.getErrorLogs())
                  .anySatisfy(
                      log ->
                          assertThat(log)
                              .contains(root.toHexString())
                              .contains(problem)
                              .contains("releasing none of its supernode references")));
    }

    for (final Bytes32 root : problems.keySet()) {
      assertThat(isStored(root)).isFalse();
    }
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(4);
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("refs_rebuilt")).isZero();
    // Every count leaks rather than going below its true value
    countsBefore.forEach(
        (hash, count) -> {
          assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count);
          assertThat(dao.getStateSupernode(hash)).isPresent();
        });
  }

  @Test
  void deleteWithUndecodableMetadataUsesTheStoredList() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());
    // Not read: a release from it would count the node as corrupt
    overwritePayload(nodes.diff(), Bytes.of(9, 9, 9));

    updateLoggingOneError(
        nodes.diff(), "metadata undecodable", tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(nodeCount("refs_rebuilt")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
  }

  @Test
  void deleteWithUndecodableMetadataAndNoListUsesThePayload() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
    // Without a checksum, a list that is not whole hashes is not used either
    corruptMeta(nodes.otherSnapshot());
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    putRefs(nodes.otherSnapshot(), otherRefs.slice(0, otherRefs.size() - 1));

    update(tx -> tx.deleteNodes(List.of(nodes.diff(), nodes.otherSnapshot())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(isStored(nodes.otherSnapshot())).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertThat(nodeCount("refs_rebuilt")).isEqualTo(2);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
    assertReconstructs(nodes.snapshot(), nodes.firstState());
  }

  @Test
  void deleteIfStoredOnARootWithoutNodeMakesTwoReadsAndNoPayloadRead() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 noNode = dataStructureUtil.randomBytes32();
    clearInvocations(db);

    update(tx -> assertThat(tx.deleteNodeIfStored(noNode)).isFalse());

    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs())).containsExactly(noNode);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta())).containsExactly(noNode);
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();

    // A root whose node this transaction deleted has no node either: nothing is read or sent
    try (final HotUpdater committedUpdater = dao.hotUpdater()) {
      final HotUpdater updater = spy(committedUpdater);
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(nodes.diff()));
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
  void deleteIfStoredFindsANodeWhoseMetadataAloneWasLost() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    deleteRaw(schema.getColumnStateDiffNodeMeta(), nodes.diff());

    updateLoggingOneError(
        nodes.diff(),
        "metadata missing",
        tx -> assertThat(tx.deleteNodeIfStored(nodes.diff())).isTrue());

    assertThat(storedValues(nodes.diff()))
        .containsExactly(Optional.empty(), Optional.empty(), Optional.empty());
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
  }

  @Test
  void writingANodeThisTransactionDeletedFails() {
    final SupernodeNodes nodes = writeSupernodeNodes();

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(nodes.diff()));
      assertThat(transaction.deleteNodeIfStored(nodes.otherSnapshot())).isTrue();

      // A delete and a put of one key in one batch: refused, for a node write and for a repair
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
                  transaction.replaceNodeWithSnapshot(
                      nodes.otherSnapshot(), nodes.secondState(), 3))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(nodes.otherSnapshot().toHexString());
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(nodes.diff())).isTrue();
    assertThat(isStored(nodes.otherSnapshot())).isTrue();
    assertDagConsistent();
  }

  enum RepairedSnapshotDamage {
    NONE,
    UNDECODABLE_METADATA,
    LIST_REMOVED
  }

  @ParameterizedTest
  @EnumSource(RepairedSnapshotDamage.class)
  void repairOfASnapshotKeepsTheCountsOfTheSupernodesItSharesWithTheNewOne(
      final RepairedSnapshotDamage damage) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> hashes = supernodeHashes(nodes.snapshot());
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    hashes.forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    switch (damage) {
      case NONE -> {}
      case UNDECODABLE_METADATA -> corruptMeta(nodes.snapshot());
      case LIST_REMOVED -> deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.snapshot());
    }

    // The anchor rewritten as a snapshot of its own state: the new snapshot shares every supernode
    // of the old one
    update(tx -> tx.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0));

    assertThat(meta(nodes.snapshot()).snapshot()).isTrue();
    assertThat(supernodeHashes(nodes.snapshot())).isEqualTo(hashes);
    countsBefore.forEach(
        (hash, count) -> {
          assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count);
          assertThat(dao.getStateSupernode(hash)).isPresent();
        });
    assertThat(nodeCount("refs_rebuilt"))
        .isEqualTo(damage == RepairedSnapshotDamage.LIST_REMOVED ? 1 : 0);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertThat(nodeCount("deleted")).isZero();
    assertDagConsistent();
    assertReconstructs(nodes.snapshot(), nodes.firstState());
    assertReconstructs(nodes.diff(), nodes.secondState());
  }

  @Test
  void deleteNodesCancelsNodesWrittenInTheSameTransaction() {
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
          assertThat(tx.reader().getRefs(alone))
              .contains(StateDiffNodeRefs.ofPayload(tx.reader().getPayload(alone).orElseThrow()));

          tx.deleteNodes(List.of(sharing, alone));

          assertThat(tx.hasNode(sharing)).isFalse();
          assertThat(tx.hasNode(alone)).isFalse();
          // Each of the three values of a node the transaction deleted reads as absent
          for (final Bytes32 root : List.of(sharing, alone)) {
            assertThat(tx.reader().getEncodedMeta(root)).isEmpty();
            assertThat(tx.reader().getPayload(root)).isEmpty();
            assertThat(tx.reader().getRefs(root)).isEmpty();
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

  @Test
  void retainFinalizedChainKeepsOnlyAnchorChain() {
    buildChain(40);
    writeEpochs(0, 39);

    // The first anchor has no previous anchor to enumerate from
    retain(Optional.empty(), 5);
    assertStoredEpochs(range(0, 39));

    retain(Optional.of(roots.get(5)), 20);
    final Set<Integer> afterAnchor20 = range(21, 39);
    afterAnchor20.addAll(Set.of(0, 16, 17, 18, 19, 20));
    assertStoredEpochs(afterAnchor20);

    retain(Optional.of(roots.get(20)), 39);
    final Set<Integer> afterAnchor39 = range(32, 39);
    afterAnchor39.addAll(Set.of(0, 16));
    assertStoredEpochs(afterAnchor39);

    for (final int epoch : afterAnchor39) {
      assertReconstructs(epoch);
    }
  }

  @Test
  void retainFinalizedChainReadsEachNodeValueOnce() {
    useEmptyDb(true);
    buildChain(21);
    writeEpochs(0, 20);
    retain(Optional.empty(), 5);
    clearInvocations(db);

    // Both anchor chains share the snapshot, and the previous chain's nodes are also deleted
    update(
        tx ->
            tx.retainFinalizedChain(
                Optional.of(roots.get(5)),
                roots.get(20),
                roots.subList(6, 21),
                FinalizedRetention.anchorChain()));

    final List<Object> metaReads = valueReads(db, schema.getColumnStateDiffNodeMeta());
    assertThat(metaReads).contains(roots.get(0), roots.get(5), roots.get(20));
    assertThat(metaReads).doesNotHaveDuplicates();
    // A deleted node's references are released from its reference list, read once and checked
    // against its metadata: no payload is read
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(range(1, 15).stream().map(roots::get).toList());
    assertStoredEpochs(union(Set.of(0), range(16, 20)));
  }

  /** The keys whose values were read from {@code column} of {@code db} by key, one per read. */
  private static List<Object> valueReads(
      final KvStoreAccessor db, final KvStoreColumn<Bytes32, Bytes> column) {
    return mockingDetails(db).getInvocations().stream()
        .filter(
            invocation ->
                invocation.getMethod().getName().equals("get")
                    && invocation.getArguments().length == 2
                    && invocation.getArgument(0).equals(column))
        .map(invocation -> invocation.getArgument(1))
        .toList();
  }

  /** The chain of {@code root} as {@link StateDiffDag#loadChain} loads it. */
  private List<ChainLink> loadChain(final Bytes32 root) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      return dag.loadChain(dag.begin(dao, updater).reader(), root);
    }
  }

  @Test
  void retainFinalizedChainDropsOldSnapshotAfterNewOne() {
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

    retain(Optional.of(roots.get(0)), 3);
    assertStoredEpochs(Set.of(0, 2, 3, 4, 5, 6, 7, 8, 9));

    retain(Optional.of(roots.get(3)), 7);

    assertStoredEpochs(Set.of(6, 7, 8, 9));
    assertThat(isStored(roots.get(0))).isFalse();
    for (int epoch = 6; epoch < 10; epoch++) {
      assertReconstructs(epoch);
    }
  }

  @Test
  void retainFinalizedChainDropsNodesWhenAnchorNodeWasCreatedLate() {
    buildChain(11);
    writeEpochs(0, 9);
    retain(Optional.empty(), 5);
    assertStoredEpochs(range(0, 9));

    // The node of epoch 10 was skipped; finalization creates it against the previous anchor, so
    // its parent, its previous node, skips the nodes of epochs 6..9
    update(
        tx -> {
          tx.ensureNode(roots.get(10), states.get(10), epoch(10), List.of(roots.get(5)));
          tx.retainFinalizedChain(
              Optional.of(roots.get(5)),
              roots.get(10),
              roots.subList(6, 11),
              FinalizedRetention.anchorChain());
        });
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
  void retainFinalizedChainKeepsParentOfHotNodeWhenAnchorNodeWasCreatedLate() {
    buildChain(7);
    writeEpochs(0, 4);
    retain(Optional.empty(), 2);
    // The node of epoch 5 was skipped, so the node of epoch 6 diffs against epoch 4
    update(
        tx ->
            tx.writeNode(
                roots.get(6), states.get(6), epoch(6), epoch(6), ancestorsBefore(6), false));
    assertThat(meta(roots.get(6)).parentNodeRoot()).isEqualTo(roots.get(4));

    // Finalizing epoch 5 creates its node from its finalized ancestors, down to the previous anchor
    update(
        tx -> {
          tx.ensureNode(
              roots.get(5),
              states.get(5),
              epoch(5),
              List.of(roots.get(4), roots.get(3), roots.get(2)));
          tx.retainFinalizedChain(
              Optional.of(roots.get(2)),
              roots.get(5),
              roots.subList(3, 6),
              FinalizedRetention.anchorChain());
        });

    assertThat(meta(roots.get(5)).parentNodeRoot()).isEqualTo(roots.get(4));
    assertStoredEpochs(range(0, 6));
    assertReconstructs(6);
    assertDagConsistent();

    // The next anchor move drops the node of epoch 5 alone
    retain(Optional.of(roots.get(5)), 6);
    assertStoredEpochs(Set.of(0, 1, 2, 3, 4, 6));
    assertReconstructs(6);
  }

  @Test
  void retainFinalizedChainKeepsParentOfHotNodeWhenCoarseAnchorNodeWasCreatedLate() {
    buildChain(19);
    writeEpochs(0, 15);
    retain(Optional.empty(), 14);
    // The node of epoch 16 was skipped, so the node of epoch 17 diffs against epoch 15
    update(
        tx ->
            tx.writeNode(
                roots.get(17), states.get(17), epoch(17), epoch(17), ancestorsBefore(17), false));
    assertThat(meta(roots.get(17)).parentNodeRoot()).isEqualTo(roots.get(15));

    // Finalizing epoch 16, a coarse epoch, creates its node late. At level 16 its parent would be
    // the genesis snapshot and retention would delete node 15, the parent of node 17
    update(
        tx -> {
          tx.ensureNode(roots.get(16), states.get(16), epoch(16), ancestorsBefore(16));
          tx.retainFinalizedChain(
              Optional.of(roots.get(15)),
              roots.get(16),
              List.of(roots.get(15), roots.get(16)),
              FinalizedRetention.anchorChain());
        });

    final StateDiffNodeMeta late = meta(roots.get(16));
    assertThat(late.snapshot()).isFalse();
    assertThat(late.level()).isEqualTo(3);
    assertThat(late.parentNodeRoot()).isEqualTo(roots.get(15));
    assertReconstructs(16);
    assertReconstructs(17);
    assertDagConsistent();

    // The next two finalizations load every chain they need
    retain(Optional.of(roots.get(16)), 17);
    assertStoredEpochs(union(range(0, 15), Set.of(17)));
    assertReconstructs(17);
    writeEpochs(18, 18);
    assertThat(meta(roots.get(18)).parentNodeRoot()).isEqualTo(roots.get(17));
    retain(Optional.of(roots.get(17)), 18);
    assertStoredEpochs(union(range(0, 15), Set.of(17, 18)));
    assertReconstructs(18);
  }

  @Test
  void anchorWhoseChainCannotBeLoadedIsRewrittenAsSnapshotAndDeletesNothing() {
    buildChain(10);
    writeEpochs(0, 9);
    retain(Optional.empty(), 5);
    // Node 3 is lost: the chains of nodes 4 and later are broken
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(3)));
    assertThatThrownBy(() -> dag.reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class);

    updateLoggingOneError(
        roots.get(7),
        "its chain or the previous anchor's cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                Optional.of(roots.get(5)),
                roots.get(7),
                states.get(7),
                epoch(7),
                List.of(roots.get(6), roots.get(5)),
                List.of(roots.get(6), roots.get(7)),
                FinalizedRetention.anchorChain()));

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("anchor_created_late")).isZero();
    final StateDiffNodeMeta repaired = meta(roots.get(7));
    assertThat(repaired.snapshot()).isTrue();
    // The level of the node it replaces
    assertThat(repaired.level()).isEqualTo(3);
    assertThat(snapshots("forced")).isEqualTo(1);
    // Nothing is deleted: without the anchor's chain, the previous anchor's chain and the newly
    // finalized nodes cannot be told from the diff bases of the nodes above the anchor
    assertStoredEpochs(Set.of(0, 1, 2, 4, 5, 6, 7, 8, 9));
    assertReconstructs(7);
    // Nodes above the anchor that diff against it work again
    assertReconstructs(8);
    assertReconstructs(9);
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
  void repairedAnchorKeepsTheDiffBasesOfTheNodesAboveIt() {
    buildChain(34);
    writeEpochs(0, 33);
    retain(Optional.empty(), 16);
    // Node 17 is lost: the chain of node 18 is broken, that of node 32, which diffs against node
    // 16, is not
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(17)));
    assertThat(meta(roots.get(32)).parentNodeRoot()).isEqualTo(roots.get(16));

    updateLoggingOneError(
        roots.get(18),
        "its chain or the previous anchor's cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                Optional.of(roots.get(16)),
                roots.get(18),
                states.get(18),
                epoch(18),
                List.of(roots.get(17), roots.get(16)),
                List.of(roots.get(17), roots.get(18)),
                FinalizedRetention.anchorChain()));

    assertThat(meta(roots.get(18)).snapshot()).isTrue();
    assertReconstructs(19);
    // Nodes 16 and 0 are still there: node 32 loads through them, and node 33 through node 32
    assertReconstructs(32);
    assertReconstructs(33);

    // Later finalizations delete as usual
    retain(Optional.of(roots.get(18)), 32);
    assertStoredEpochs(Set.of(0, 16, 32, 33));
  }

  @Test
  void anchorWrittenAndRepairedInOneTransactionIsRecordedOnce() {
    buildChain(3);
    writeEpochs(0, 1);
    final long sectionEntriesBefore = sectionEntries("leaves") + sectionEntries("deltas");
    // The snapshot below the previous anchor is lost. The anchor node of epoch 2 can still be
    // created against the cached node 1, but the previous anchor's chain no longer loads
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(0)));

    // The anchor of epoch 2 is created late, then rewritten by a repair in the same transaction
    update(
        tx ->
            tx.onAnchorFinalized(
                Optional.of(roots.get(1)),
                roots.get(2),
                states.get(2),
                epoch(2),
                ancestorsBefore(2),
                List.of(roots.get(2)),
                FinalizedRetention.anchorChain()));

    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(meta(roots.get(2)).snapshot()).isTrue();
    assertThat(nodeCount("written")).isEqualTo(3);
    assertThat(snapshots("forced")).isEqualTo(1);
    final TreeDiff repaired = TreeDiffCodec.deserialize(payload(roots.get(2)));
    assertThat(sectionEntries("leaves") + sectionEntries("deltas") - sectionEntriesBefore)
        .isEqualTo(repaired.leaves().size() + repaired.deltas().size());
    assertReconstructs(2);
  }

  @Test
  void anchorNodeThatCannotBeCreatedIsWrittenAsSnapshot() {
    buildChain(3);
    writeEpochs(0, 1);
    // Node 0 is lost and, after a restart, node 1, the diff base of a late anchor node of epoch 2,
    // is not cached: it cannot be reconstructed
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(0)));
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);

    updateLoggingOneError(
        roots.get(2),
        "its missing node cannot be created",
        tx ->
            tx.onAnchorFinalized(
                Optional.of(roots.get(1)),
                roots.get(2),
                states.get(2),
                epoch(2),
                ancestorsBefore(2),
                List.of(roots.get(2)),
                FinalizedRetention.anchorChain()));

    assertThat(nodeCount("anchor_created_late")).isZero();
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    final StateDiffNodeMeta repaired = meta(roots.get(2));
    assertThat(repaired.snapshot()).isTrue();
    // Without a node to take it from, the level of the anchor's epoch
    assertThat(repaired.level()).isEqualTo(3);
    // The repair deletes nothing: the readable part of the previous anchor's chain stays
    assertStoredEpochs(Set.of(1, 2));
    assertReconstructs(2);
  }

  @Test
  void archiveAnchorWithUnreadableMetadataIsRepairedFromTheSuppliedState() {
    buildChain(3);
    writeEpochs(0, 2);
    corruptMeta(roots.get(2));

    // Retaining every node loads no chain: only the ensure step reads the anchor
    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  Optional.of(roots.get(1)),
                  roots.get(2),
                  states.get(2),
                  epoch(2),
                  ancestorsBefore(2),
                  List.of(roots.get(2)),
                  FinalizedRetention.all()));

      assertThat(logCaptor.getErrorLogs())
          .anySatisfy(
              log ->
                  assertThat(log)
                      .contains(roots.get(2).toHexString())
                      .contains("its stored node cannot be decoded"));
    }

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("anchor_created_late")).isZero();
    final StateDiffNodeMeta repaired = meta(roots.get(2));
    assertThat(repaired.snapshot()).isTrue();
    // The old metadata cannot be decoded: the level of the anchor's epoch
    assertThat(repaired.level()).isEqualTo(3);
    assertStoredEpochs(range(0, 2));
    assertReconstructs(2);
  }

  @Test
  void archiveAnchorWithReadableMetadataIsKeptWithoutCheckingItsPayloadOrChain() {
    buildChain(3);
    writeEpochs(0, 2);
    // Only the anchor's metadata is checked: neither its corrupt payload nor its lost parent is
    // seen
    overwritePayload(roots.get(2), Bytes.of(9, 9, 9));
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(1)));
    final List<Optional<Bytes>> stored = storedValues(roots.get(2));

    update(
        tx ->
            tx.onAnchorFinalized(
                Optional.of(roots.get(1)),
                roots.get(2),
                states.get(2),
                epoch(2),
                ancestorsBefore(2),
                List.of(roots.get(2)),
                FinalizedRetention.all()));

    assertThat(storedValues(roots.get(2))).isEqualTo(stored);
    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(nodeCount("anchor_created_late")).isZero();
  }

  @Test
  void retainFinalizedChainDeletesCorruptCandidateWithoutRepair() {
    buildChain(22);
    writeEpochs(0, 21);
    retain(Optional.empty(), 5);
    // Node 10 is finalized by the move to anchor 20 and is not in the chain of anchor 20. Its
    // reference list is lost and its payload cannot be decoded: nothing tells its references
    overwritePayload(roots.get(10), Bytes.of(9, 9, 9));
    deleteRaw(schema.getColumnStateDiffNodeRefs(), roots.get(10));
    final long deletedBefore = nodeCount("deleted");

    update(
        tx ->
            tx.retainFinalizedChain(
                Optional.of(roots.get(5)),
                roots.get(20),
                roots.subList(6, 21),
                FinalizedRetention.anchorChain()));

    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    // Nodes 1..5 of the previous chain and 6..15 but the corrupt one
    assertThat(nodeCount("deleted")).isEqualTo(deletedBefore + 14);
    assertStoredEpochs(Set.of(0, 16, 17, 18, 19, 20, 21));
    assertThat(meta(roots.get(20)).snapshot()).isFalse();
    assertReconstructs(20);
    assertReconstructs(21);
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

    retain(Optional.empty(), 5);
    assertStoredEpochs(range(4, 20));
    // Once the anchor passes the next periodic snapshot, the whole older chain goes in one step
    retain(Optional.of(roots.get(5)), 9);
    assertStoredEpochs(range(8, 20));
    retain(Optional.of(roots.get(9)), 13);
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
      // The transaction fails before it is committed
      assertThatThrownBy(
              () ->
                  transaction.retainFinalizedChain(
                      Optional.empty(),
                      dataStructureUtil.randomBytes32(),
                      List.of(),
                      FinalizedRetention.anchorChain()))
          .isInstanceOf(IllegalStateException.class);
    }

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
    final Bytes32 corruptRoot = storeCorruptNode(roots.get(0));
    // Node 0 holds the only references of its supernodes
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(roots.get(0), corruptRoot));
      transaction.flushToUpdater();
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(roots.get(0))).isTrue();
    assertThat(isStored(corruptRoot)).isTrue();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE);
      assertThat(dao.getStateSupernode(hash)).isPresent();
    }
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertThat(supernodeOps("deleted")).isZero();
  }

  @Test
  void publishesDeletionsOnlyAfterTheCommit() {
    buildChain(1);
    writeEpochs(0, 0);
    final Bytes32 corruptRoot = storeCorruptNode(roots.get(0));
    final Set<Bytes32> hashes = supernodeHashes(roots.get(0));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(roots.get(0), corruptRoot));
      transaction.flushToUpdater();
      updater.commit();

      // Durable, but not published yet
      assertThat(isStored(roots.get(0))).isFalse();
      assertThat(nodeCount("deleted")).isZero();
      assertThat(nodeCount("deleted_corrupt")).isZero();
      assertThat(supernodeOps("deleted")).isZero();

      transaction.publishAfterCommit();
    }

    assertThat(isStored(corruptRoot)).isFalse();
    for (final Bytes32 hash : hashes) {
      assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
      assertThat(dao.getStateSupernode(hash)).isEmpty();
    }
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertThat(supernodeOps("deleted")).isEqualTo(hashes.size());
    assertDagConsistent();
  }

  @Test
  void discardedFlushPublishesNoAnchorCreationOrRepair() {
    buildChain(3);
    writeEpochs(0, 1);
    final long written = nodeCount("written");
    // As in anchorWrittenAndRepairedInOneTransactionIsRecordedOnce: created late, then repaired
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(0)));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.onAnchorFinalized(
          Optional.of(roots.get(1)),
          roots.get(2),
          states.get(2),
          epoch(2),
          ancestorsBefore(2),
          List.of(roots.get(2)),
          FinalizedRetention.anchorChain());
      transaction.flushToUpdater();
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(roots.get(2))).isFalse();
    assertThat(nodeCount("anchor_created_late")).isZero();
    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(nodeCount("written")).isEqualTo(written);
    assertThat(dag.baseCache().find(roots.get(2))).isEmpty();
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
      assertThatThrownBy(() -> transaction.deleteNodes(List.of(roots.get(0))))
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
    update(tx -> tx.deleteNodes(List.of(changedRoot)));
    storedHashes.forEach(
        hash -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(countsBefore.get(hash)));
    assertDagConsistent();
  }

  @Test
  void resolvesCoarseParentAfterRetention() {
    buildChain(65);
    writeEpochs(0, 39);
    retain(Optional.empty(), 39);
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
  void retainAllKeepsEverything() {
    buildChain(21);
    writeEpochs(0, 20);

    retain(Optional.of(roots.get(0)), 20, FinalizedRetention.all());

    assertStoredEpochs(range(0, 20));
  }

  @Test
  void chainRootsAreTheChainsOfTheSeedsThatHaveANode() {
    buildChain(40);
    writeEpochs(0, 39);

    // Node 39's chain runs through nodes 38..33, 32 and 16 to the snapshot; node 20's through
    // 19..17 to node 16
    assertThat(dag.chainRoots(dao, List.of(roots.get(39), dataStructureUtil.randomBytes32())))
        .containsExactlyInAnyOrderElementsOf(dag.reconstructionChain(dao, roots.get(39)));
    final Set<Bytes32> expected = new HashSet<>(dag.reconstructionChain(dao, roots.get(39)));
    expected.addAll(dag.reconstructionChain(dao, roots.get(20)));
    assertThat(dag.chainRoots(dao, List.of(roots.get(20), roots.get(39), roots.get(38))))
        .isEqualTo(expected);
  }

  @Test
  void chainRootsFailOnAMissingParent() {
    buildChain(21);
    writeEpochs(0, 20);
    update(tx -> tx.deleteNodes(List.of(roots.get(16))));

    assertThatThrownBy(() -> dag.chainRoots(dao, List.of(roots.get(20))))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("Missing parent node " + roots.get(16));
  }

  @Test
  void chainRootsFailOnAParentCycle() {
    buildChain(4);
    writeEpochs(0, 3);
    // Node 1 points back at node 2, its child: node 3's chain never reaches a snapshot
    final StateDiffNodeMeta node1 = meta(roots.get(1));
    overwriteMeta(
        roots.get(1),
        new StateDiffNodeMeta(
            node1.stateSlot(),
            node1.stateRoot(),
            node1.level(),
            roots.get(2),
            node1.refsChecksum()));

    // The snapshot's completed chain, seeded first, does not hide the cycle
    assertThatThrownBy(() -> dag.chainRoots(dao, List.of(roots.get(0), roots.get(3))))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("cycle")
        .hasMessageContaining(roots.get(3).toHexString());
  }

  @Test
  void deleteNodesExceptDeletesInBatchesAndCanBeRunAgain() {
    final int nodeCount = StateDiffDag.DELETION_BATCH_NODES + 20;
    buildChain(nodeCount);
    writeEpochs(0, nodeCount - 1);
    final Set<Bytes32> retained = dag.chainRoots(dao, List.of(roots.get(nodeCount - 1)));
    final List<StateDiffPruneReport> progress = new ArrayList<>();

    // Interrupted after the first transaction
    assertThatThrownBy(
            () ->
                dag.deleteNodesExcept(
                    dao,
                    dao::hotUpdater,
                    retained,
                    report -> {
                      progress.add(report);
                      throw new IllegalStateException("interrupted");
                    }))
        .hasMessage("interrupted");
    assertThat(progress).hasSize(1);
    assertThat(progress.getFirst().deletedNodes()).isEqualTo(StateDiffDag.DELETION_BATCH_NODES);
    // The committed batch is published before the progress is reported
    assertThat(nodeCount("deleted")).isEqualTo(StateDiffDag.DELETION_BATCH_NODES);
    assertThat(storedNodeCount()).isEqualTo(nodeCount - StateDiffDag.DELETION_BATCH_NODES);
    // Whole nodes are gone, with their supernode references
    final StateDiffVerificationReport interrupted = dag.verify(dao, NOT_CHECKED);
    assertThat(interrupted.refCountMismatches()).isEmpty();
    assertThat(interrupted.unreferencedSupernodes()).isEmpty();

    final StateDiffPruneReport report =
        dag.deleteNodesExcept(dao, dao::hotUpdater, retained, __ -> {});

    assertThat(report.nodes()).isEqualTo(nodeCount - StateDiffDag.DELETION_BATCH_NODES);
    assertThat(report.deletedNodes())
        .isEqualTo(nodeCount - StateDiffDag.DELETION_BATCH_NODES - retained.size());
    assertThat(report.deletedNodeBytes()).isPositive();
    assertThat(storedNodeCount()).isEqualTo(retained.size());
    assertReconstructs(nodeCount - 1);
    assertDagConsistent();
  }

  @Test
  void deleteNodesExceptReadsEachDeletedNodeOnlyThroughItsPass() {
    useEmptyDb(true);
    // Past epoch 16, so the chain of the last node skips the fine nodes below it
    buildChain(20);
    writeEpochs(0, 19);
    final Set<Bytes32> retained = dag.chainRoots(dao, List.of(roots.get(19)));
    assertThat(retained).hasSizeLessThan(10);
    final List<Bytes32> deleted = roots.stream().filter(root -> !retained.contains(root)).toList();
    final long deletedBytes =
        deleted.stream()
            .flatMap(root -> storedValues(root).stream())
            .mapToLong(value -> value.orElseThrow().size())
            .sum();
    clearInvocations(db);

    final StateDiffPruneReport report =
        dag.deleteNodesExcept(dao, dao::hotUpdater, retained, __ -> {});

    // The pass streams every metadata once: it is never read again by key. A deleted node's
    // reference list, which releases its references and is counted, and its payload, read for its
    // size only, are read once; a retained node's never
    assertThat(report.deletedNodes()).isEqualTo(deleted.size()).isPositive();
    assertThat(report.deletedNodeBytes()).isEqualTo(deletedBytes);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta())).isEmpty();
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .containsExactlyInAnyOrderElementsOf(deleted);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(deleted);
    assertDagConsistent();
  }

  private long storedNodeCount() {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      return nodes.count();
    }
  }

  @Test
  void ensureNodeWritesOnlyWhenAbsent() {
    buildChain(2);
    writeEpochs(0, 0);
    final StateDiffNodeMeta original = meta(roots.get(0));

    update(
        tx -> {
          assertThat(tx.ensureNode(roots.get(0), states.get(0), epoch(3), List.of())).isFalse();
          assertThat(tx.ensureNode(roots.get(1), states.get(1), epoch(1), List.of(roots.get(0))))
              .isTrue();
        });

    assertThat(meta(roots.get(0))).isEqualTo(original);
    assertThat(meta(roots.get(1)).parentNodeRoot()).isEqualTo(roots.get(0));
    assertReconstructs(1);
  }

  @Test
  void flushRejectsReleasingMissingCountAndPermitsNeitherRetryNorPublication() {
    buildChain(1);
    writeEpochs(0, 0);
    final Bytes32 hash = supernodeHashes(roots.get(0)).iterator().next();
    updateDao(updater -> updater.deleteStateSupernode(hash));

    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(roots.get(0)));
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(hash.toHexString());
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining(hash.toHexString());
      assertThatThrownBy(transaction::publishAfterCommit).isInstanceOf(IllegalStateException.class);
    }
    assertThat(isStored(roots.get(0))).isTrue();
    assertThat(nodeCount("deleted")).isZero();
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
    final Set<Bytes32> selectedFrom = new HashSet<>();

    final StateDiffVerificationReport report =
        dag.verify(
            dao,
            nodeRoots -> {
              selectedFrom.addAll(nodeRoots);
              return Optional.of(Set.of(roots.get(2), dataStructureUtil.randomBytes32()));
            });

    assertThat(selectedFrom).containsExactlyInAnyOrderElementsOf(prepend(strayRoot, roots));
    assertThat(report.unretainedNodes()).contains(expected.stream().sorted().toList());
    // A warning, not a problem
    assertThat(report.hasProblems()).isFalse();

    final StateDiffVerificationReport retainingAll =
        dag.verify(dao, nodeRoots -> Optional.of(Set.of(roots.get(2), strayRoot)));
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
        dag.verify(dao, nodeRoots -> Optional.of(Set.of(roots.get(2))));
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
  void verifyReportsANodeWithMetadataAndNoPayloadAsCorrupt() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    deleteRaw(schema.getColumnStateDiffNodePayloads(), roots.get(1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.nodeCount()).isEqualTo(3);
    assertThat(report.corruptNodes())
        .singleElement()
        .satisfies(
            node -> {
              assertThat(node.root()).isEqualTo(roots.get(1));
              assertThat(node.reason()).contains("has metadata and no payload");
            });
    assertThat(report.anchorReconstructionOk()).isFalse();
    assertThat(report.anchorReconstructionError())
        .hasValueSatisfying(error -> assertThat(error).contains(roots.get(1).toHexString()));
    assertThat(report.hasProblems()).isTrue();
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

  // Helpers

  private void useSpec(final Spec newSpec) {
    spec = newSpec;
    dataStructureUtil = new DataStructureUtil(spec);
    useEmptyDb(false);
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
  }

  /**
   * Replaces the store, and the DAO over it, by an empty store of the current spec, spied when
   * {@code spied}, for the tests that count its reads.
   */
  private void useEmptyDb(final boolean spied) {
    schema = V6SchemaCombinedSnapshot.createV6(spec);
    db = spied ? spy(createDb(schema)) : createDb(schema);
    dao = createDao(db, schema);
  }

  /**
   * Checks the stored nodes and supernodes with {@link StateDiffDag#verify}: reference counts,
   * supernode content and parent pointers. Its anchor reconstruction is not asserted: most tests
   * store no finalized checkpoint.
   */
  private void assertDagConsistent() {
    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(
            List.of(
                report.refCountMismatches(),
                report.missingSupernodes(),
                report.unreferencedSupernodes(),
                report.supernodeHashMismatches(),
                report.nodesWithMissingParent(),
                report.corruptNodes()))
        .describedAs("%s", report)
        .allSatisfy(problems -> assertThat(problems).isEmpty());
  }

  private void setFinalizedCheckpoint(final int epoch) {
    updateDao(
        updater -> updater.setFinalizedCheckpoint(new Checkpoint(epoch(epoch), roots.get(epoch))));
  }

  private Set<Bytes32> allSupernodeHashes() {
    final Set<Bytes32> hashes = new HashSet<>();
    roots.forEach(root -> hashes.addAll(supernodeHashes(root)));
    return hashes;
  }

  private static KvStoreAccessor createDb(final V6SchemaCombinedSnapshot schema) {
    return MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
  }

  private static KvStoreCombinedDao createDao(
      final KvStoreAccessor db, final V6SchemaCombinedSnapshot schema) {
    return new CombinedKvStoreDao<>(
        db, schema, new V4FinalizedStateSnapshotStorageLogic<>(1), new StubMetricsSystem());
  }

  /**
   * Builds the checkpoint states of epochs {@code 0..count-1} by processing slots from a genesis
   * state. A random state cannot be used: its random slashings overflow epoch processing.
   */
  private void buildChain(final int count) {
    BeaconState state =
        ChainBuilder.create(
                spec, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT))
            .generateGenesis()
            .getState();
    for (int epoch = 0; epoch < count; epoch++) {
      if (epoch > 0) {
        state = processToEpoch(state, epoch);
      }
      states.add(state);
      roots.add(dataStructureUtil.randomBytes32());
    }
  }

  private BeaconState processToEpoch(final BeaconState state, final int epoch) {
    return processToSlot(state, spec.computeStartSlotAtEpoch(epoch(epoch)));
  }

  private BeaconState processToSlot(final BeaconState state, final UInt64 slot) {
    try {
      return spec.processSlots(state, slot);
    } catch (final SlotProcessingException | EpochProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Replaces the spec, and what was built on it, by one that forks to Fulu at {@code epoch}. */
  private void setUpWithFuluForkEpoch(final int epoch) {
    spec = TestSpecFactory.createMinimalWithFuluForkEpoch(UInt64.valueOf(epoch));
    dataStructureUtil = new DataStructureUtil(spec);
    useEmptyDb(false);
    dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
  }

  /** Writes the nodes of epochs {@code from..to}, one transaction per epoch. */
  private void writeEpochs(final int from, final int to) {
    for (int epoch = from; epoch <= to; epoch++) {
      final int e = epoch;
      update(
          tx ->
              tx.writeNode(
                  roots.get(e), states.get(e), epoch(e), epoch(e), ancestorsBefore(e), false));
    }
  }

  /** Checkpoint roots of the epochs before {@code epoch}, nearest first. */
  private List<Bytes32> ancestorsBefore(final int epoch) {
    final List<Bytes32> ancestors = new ArrayList<>();
    for (int i = epoch - 1; i >= 0; i--) {
      ancestors.add(roots.get(i));
    }
    return ancestors;
  }

  private static List<Bytes32> prepend(final Bytes32 root, final List<Bytes32> roots) {
    final List<Bytes32> result = new ArrayList<>();
    result.add(root);
    result.addAll(roots);
    return result;
  }

  private void retain(final Optional<Bytes32> previousAnchor, final int newAnchorEpoch) {
    retain(previousAnchor, newAnchorEpoch, FinalizedRetention.anchorChain());
  }

  /**
   * Moves the anchor to {@code newAnchorEpoch}, finalizing the roots after the previous anchor up
   * to and including the new one (from epoch 0 when there is no previous anchor).
   */
  private void retain(
      final Optional<Bytes32> previousAnchor,
      final int newAnchorEpoch,
      final FinalizedRetention retention) {
    final int firstNewlyFinalized = previousAnchor.map(root -> roots.indexOf(root) + 1).orElse(0);
    final List<Bytes32> newlyFinalizedRoots =
        List.copyOf(roots.subList(firstNewlyFinalized, newAnchorEpoch + 1));
    update(
        tx ->
            tx.retainFinalizedChain(
                previousAnchor, roots.get(newAnchorEpoch), newlyFinalizedRoots, retention));
    for (final Bytes32 root : dag.reconstructionChain(dao, roots.get(newAnchorEpoch))) {
      assertThat(isStored(root)).isTrue();
    }
    assertDagConsistent();
  }

  private void assertStoredEpochs(final Set<Integer> expected) {
    final Set<Integer> stored = new HashSet<>();
    for (int epoch = 0; epoch < roots.size(); epoch++) {
      if (isStored(roots.get(epoch))) {
        stored.add(epoch);
      }
    }
    assertThat(stored).isEqualTo(expected);
  }

  private static Set<Integer> union(final Set<Integer> a, final Set<Integer> b) {
    final Set<Integer> result = new HashSet<>(a);
    result.addAll(b);
    return result;
  }

  private static Set<Integer> range(final int from, final int to) {
    return IntStream.rangeClosed(from, to).boxed().collect(Collectors.toCollection(HashSet::new));
  }

  private void update(final Consumer<StateDiffDagTransaction> action) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      action.accept(transaction);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
  }

  private void updateDao(final Consumer<HotUpdater> action) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      action.accept(updater);
      updater.commit();
    }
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
   * Writes nodes that reference supernodes, of states with 600 validators, so with three validator
   * supernodes each: a snapshot of a first state; a diff, against it, of a second state that
   * changes the validators of the last two supernodes, which references the two new supernodes; a
   * snapshot of the second state, which references the first supernode of the first state and the
   * two of the diff. The diff and the other snapshot share some supernodes, not all.
   */
  private SupernodeNodes writeSupernodeNodes() {
    buildChain(1);
    final BeaconState first = withValidators(states.get(0), 600, UInt64::valueOf);
    final BeaconState second =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 256 ? i : i + 1));
    final SupernodeNodes nodes =
        new SupernodeNodes(
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            first,
            second);
    update(tx -> tx.writeNode(nodes.snapshot(), first, epoch(0), epoch(0), List.of(), true));
    update(
        tx ->
            tx.writeNode(
                nodes.diff(), second, epoch(1), epoch(1), List.of(nodes.snapshot()), false));
    update(tx -> tx.writeNode(nodes.otherSnapshot(), second, epoch(1), epoch(1), List.of(), true));
    assertThat(meta(nodes.diff()).parentNodeRoot()).isEqualTo(nodes.snapshot());
    final Set<Bytes32> diffHashes = supernodeHashes(nodes.diff());
    assertThat(diffHashes).hasSize(2);
    assertThat(supernodeHashes(nodes.otherSnapshot())).hasSize(3).containsAll(diffHashes);
    assertThat(supernodeHashes(nodes.snapshot()))
        .hasSize(3)
        .doesNotContainAnyElementsOf(diffHashes)
        .contains(onlyInOtherSnapshot(nodes));
    assertDagConsistent();
    return nodes;
  }

  /** The nodes {@link #writeSupernodeNodes()} writes, and the states of the two snapshots. */
  private record SupernodeNodes(
      Bytes32 snapshot,
      Bytes32 diff,
      Bytes32 otherSnapshot,
      BeaconState firstState,
      BeaconState secondState) {}

  /** The supernode the other snapshot of {@code nodes} references and the diff does not. */
  private Bytes32 onlyInOtherSnapshot(final SupernodeNodes nodes) {
    final Set<Bytes32> hashes = new HashSet<>(supernodeHashes(nodes.otherSnapshot()));
    hashes.removeAll(supernodeHashes(nodes.diff()));
    assertThat(hashes).hasSize(1);
    return hashes.iterator().next();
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
   * {@code state} with {@code count} validators: validator {@code i} is a copy of validator {@code
   * i} modulo the validators of {@code state}, with the effective balance {@code
   * effectiveBalance(i)}.
   */
  private static BeaconState withValidators(
      final BeaconState state, final int count, final IntFunction<UInt64> effectiveBalance) {
    final List<Validator> originals = state.getValidators().asList();
    return state.updated(
        mutable -> {
          for (int i = 0; i < count; i++) {
            final Validator validator =
                originals.get(i % originals.size()).withEffectiveBalance(effectiveBalance.apply(i));
            if (i < originals.size()) {
              mutable.getValidators().set(i, validator);
            } else {
              mutable.getValidators().append(validator);
            }
          }
        });
  }

  /**
   * Replaces the reference list of {@code root} alone with {@code refs}, which may be any bytes.
   */
  private void putRefs(final Bytes32 root, final Bytes refs) {
    putRaw(schema.getColumnStateDiffNodeRefs(), root, refs);
  }

  /** Replaces the payload of {@code root} alone with {@code payload}, which may be any bytes. */
  private void overwritePayload(final Bytes32 root, final Bytes payload) {
    putRaw(schema.getColumnStateDiffNodePayloads(), root, payload);
  }

  /** Replaces the metadata of {@code root} alone with a copy naming {@code stateRoot}. */
  private void overwriteStateRoot(final Bytes32 root, final Bytes32 stateRoot) {
    final StateDiffNodeMeta meta = meta(root);
    overwriteMeta(
        root,
        new StateDiffNodeMeta(
            meta.stateSlot(), stateRoot, meta.level(), meta.parentNodeRoot(), meta.refsChecksum()));
  }

  /** Replaces the metadata of {@code root} alone with {@code meta}. */
  private void overwriteMeta(final Bytes32 root, final StateDiffNodeMeta meta) {
    putRaw(schema.getColumnStateDiffNodeMeta(), root, StateDiffNodeMetaCodec.encode(meta));
  }

  /**
   * Replaces the metadata of {@code root} alone with a copy of an unknown version: it cannot be
   * decoded, the payload and the reference list are intact.
   */
  private void corruptMeta(final Bytes32 root) {
    final MutableBytes corrupt = dao.getStateDiffNodeMeta(root).orElseThrow().mutableCopy();
    corrupt.set(0, (byte) 0xFF);
    putRaw(schema.getColumnStateDiffNodeMeta(), root, corrupt);
  }

  /** Removes one value of the node of {@code root} from the store, leaving the other two. */
  private void deleteRaw(final KvStoreColumn<Bytes32, Bytes> column, final Bytes32 root) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.delete(column, root);
      transaction.commit();
    }
  }

  /** Writes one value of the node of {@code root} to the store, past the DAO. */
  private void putRaw(
      final KvStoreColumn<Bytes32, Bytes> column, final Bytes32 root, final Bytes value) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.put(column, root, value);
      transaction.commit();
    }
  }

  /**
   * Stores, under a new root, the metadata of the node of {@code root}, which references
   * supernodes, with a payload that cannot be decoded and an empty reference list, which fails the
   * checksum of the metadata: a node whose references nothing tells.
   */
  private Bytes32 storeCorruptNode(final Bytes32 root) {
    final StateDiffNodeMeta meta = meta(root);
    assertThat(meta.refsChecksum()).isNotEqualTo(StateDiffNodeRefs.checksum(Bytes.EMPTY));
    final Bytes32 corruptRoot = dataStructureUtil.randomBytes32();
    updateDao(
        updater ->
            updater.putStateDiffNode(
                corruptRoot, StateDiffNodeMetaCodec.encode(meta), Bytes.of(9, 9, 9), Bytes.EMPTY));
    return corruptRoot;
  }

  private StateDiffNodeMeta meta(final Bytes32 root) {
    return StateDiffNodeMetaCodec.decode(dao.getStateDiffNodeMeta(root).orElseThrow());
  }

  private Bytes payload(final Bytes32 root) {
    return dao.getStateDiffNodePayload(root).orElseThrow();
  }

  /** The three stored values of the node of {@code root}, each empty when absent. */
  private List<Optional<Bytes>> storedValues(final Bytes32 root) {
    return List.of(
        dao.getStateDiffNodeMeta(root),
        dao.getStateDiffNodePayload(root),
        dao.getStateDiffNodeRefs(root));
  }

  /** Whether {@code root} has a node, checking that its three values are stored or not together. */
  private boolean isStored(final Bytes32 root) {
    final List<Optional<Bytes>> values = storedValues(root);
    final boolean stored = values.getFirst().isPresent();
    assertThat(values)
        .describedAs("values of node %s", root)
        .allSatisfy(value -> assertThat(value.isPresent()).isEqualTo(stored));
    return stored;
  }

  private Set<Bytes32> supernodeHashes(final Bytes32 root) {
    return TreeDiffCodec.deserialize(payload(root)).supernodes().stream()
        .map(SupernodeEntry::hash)
        .collect(Collectors.toSet());
  }

  private static BeaconState withChangedValidator(final BeaconState state) {
    return state.updated(
        mutable ->
            mutable
                .getValidators()
                .update(
                    0,
                    validator ->
                        validator.withEffectiveBalance(
                            validator.getEffectiveBalance().minusMinZero(1))));
  }

  private static Set<Bytes32> supernodeHashes(
      final StateDiffDagTransaction transaction, final Bytes32 root) {
    return TreeDiffCodec.deserialize(transaction.reader().getPayload(root).orElseThrow())
        .supernodes()
        .stream()
        .map(SupernodeEntry::hash)
        .collect(Collectors.toCollection(HashSet::new));
  }

  private void assertReconstructs(final int epoch) {
    assertReconstructs(roots.get(epoch), states.get(epoch));
  }

  /**
   * Reconstructs {@code root} from its whole chain, as after a restart, and through the base cache
   * of {@link #dag}, from the nearest cached node of the chain.
   */
  private void assertReconstructs(final Bytes32 root, final BeaconState expected) {
    for (final StateDiffDag reader : List.of(uncachedDag(), dag)) {
      final BeaconState reconstructed = reader.reconstruct(dao, root).orElseThrow();
      assertThat(reconstructed.hashTreeRoot()).isEqualTo(expected.hashTreeRoot());
      assertThat(reconstructed).isEqualTo(expected);
    }
  }

  /** A DAG over the same database with nothing cached, as after a restart. */
  private StateDiffDag uncachedDag() {
    return new StateDiffDag(spec, dag.levels(), metricsSystem);
  }

  private static UInt64 epoch(final int epoch) {
    return UInt64.valueOf(epoch);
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

  private long baseCache(final StubMetricsSystem metrics, final String result) {
    return metrics.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_base_cache_total", result);
  }

  private long verificationFailures() {
    return metricsSystem.getCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_verification_failures_total");
  }

  private long nodeCount(final String state) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_nodes_total", state);
  }

  private long snapshots(final String reason) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_snapshots_total", reason);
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

  private long supernodeOps(final String op) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_supernodes_total", op);
  }
}
