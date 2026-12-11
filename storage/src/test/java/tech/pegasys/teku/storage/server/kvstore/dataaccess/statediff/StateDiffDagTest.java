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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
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
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreVariable;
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
    damageRefs(nodes, damage);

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

  /** Damages the reference list of the diff of {@code nodes} as {@code damage} says. */
  private void damageRefs(final SupernodeNodes nodes, final RefsDamage damage) {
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
  }

  /** The paths of a finalization that delete or replace a node. */
  enum FinalizationPath {
    PRUNE_RETENTION_OF_A_DIFF,
    PRUNE_RETENTION_OF_A_SNAPSHOT,
    FORK_NODE_IN_PRUNE_MODE,
    FORK_NODE_IN_ARCHIVE_MODE,
    REPAIR_IN_PRUNE_MODE,
    REPAIR_IN_ARCHIVE_MODE
  }

  @ParameterizedTest
  @EnumSource(FinalizationPath.class)
  void finalizationReleasesExactlyTheReferencesOfANodeWhoseListWasRemoved(
      final FinalizationPath path) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final boolean repair =
        path == FinalizationPath.REPAIR_IN_PRUNE_MODE
            || path == FinalizationPath.REPAIR_IN_ARCHIVE_MODE;
    if (repair) {
      // The diff, finalized as the anchor, loses the snapshot below it: its chain is broken
      update(tx -> tx.deleteNodes(List.of(nodes.snapshot())));
    }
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
          case REPAIR_IN_PRUNE_MODE ->
              tx ->
                  tx.onAnchorFinalized(
                      nodes.diff(),
                      nodes.secondState(),
                      epoch(1),
                      List.of(),
                      FinalizedRetention.anchorAndHotChains(Set.of()));
          case REPAIR_IN_ARCHIVE_MODE ->
              tx ->
                  tx.onAnchorFinalized(
                      nodes.diff(),
                      nodes.secondState(),
                      epoch(1),
                      List.of(),
                      FinalizedRetention.history(List.of(), List.of()));
        };

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(finalization);

      assertThat(logCaptor.getErrorLogs())
          .filteredOn(
              log ->
                  log.contains(damaged.toHexString()) && log.contains("rebuilt from its payload"))
          .hasSize(1);
    }

    // Every count equals the number of stored nodes referencing its supernode
    assertDagConsistent();
    assertThat(nodeCount("refs_rebuilt")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    if (repair) {
      assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
      assertThat(meta(nodes.diff()).snapshot()).isTrue();
      assertReconstructs(nodes.diff(), nodes.secondState());
    } else {
      assertThat(isStored(damaged)).isFalse();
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

  /** What a node whose metadata cannot be decoded holds beside it. */
  enum ValuesBesideUndecodableMetadata {
    LIST_EQUAL_TO_THE_PAYLOADS,
    PAYLOAD_MISSING,
    LIST_OF_ANOTHER_NODE,
    LIST_NAMING_A_SUPERNODE_WITHOUT_A_COUNT
  }

  @ParameterizedTest
  @EnumSource(ValuesBesideUndecodableMetadata.class)
  void deleteWithUndecodableMetadataReleasesItsListOnlyWhenItEqualsThePayloads(
      final ValuesBesideUndecodableMetadata values) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    final Bytes32 noCount = dataStructureUtil.randomBytes32();
    corruptMeta(nodes.diff());
    final String logged =
        switch (values) {
          case LIST_EQUAL_TO_THE_PAYLOADS -> "which equals the list rebuilt from its payload";
          case PAYLOAD_MISSING -> {
            deleteRaw(schema.getColumnStateDiffNodePayloads(), nodes.diff());
            yield "payload missing; releasing none";
          }
          case LIST_OF_ANOTHER_NODE -> {
            putRefs(nodes.diff(), dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow());
            yield "differs from the list rebuilt from its payload; releasing none";
          }
          case LIST_NAMING_A_SUPERNODE_WITHOUT_A_COUNT -> {
            // Released, the hash would fail the flush: the list differs, so nothing is released
            final Bytes refs = dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow();
            putRefs(nodes.diff(), Bytes.concatenate(refs, noCount));
            yield "differs from the list rebuilt from its payload; releasing none";
          }
        };

    updateLoggingOneError(nodes.diff(), logged, tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("refs_rebuilt")).isZero();
    if (values == ValuesBesideUndecodableMetadata.LIST_EQUAL_TO_THE_PAYLOADS) {
      // Released exactly: every count equals the number of stored nodes referencing it
      assertThat(nodeCount("deleted")).isEqualTo(1);
      assertThat(nodeCount("deleted_corrupt")).isZero();
      assertDagConsistent();
    } else {
      assertThat(nodeCount("deleted")).isZero();
      assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
      assertOnlyCountsOneAboveTheRecount(diffReferences);
    }
    assertThat(dao.getStateSupernodeRefCount(noCount)).isEmpty();
    assertReconstructs(nodes.snapshot(), nodes.firstState());
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
  }

  @Test
  void deleteWithUndecodableMetadataAndAnUndecodablePayloadReleasesNothing() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    corruptMeta(nodes.diff());
    // The list is intact, but no other value of the node confirms it
    overwritePayload(nodes.diff(), Bytes.of(9, 9, 9));

    updateLoggingOneError(
        nodes.diff(),
        "payload undecodable; releasing none",
        tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("refs_rebuilt")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertOnlyCountsOneAboveTheRecount(diffReferences);
  }

  @Test
  void deleteWithUndecodableMetadataAndNoUsableListReadsNoPayload() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
    corruptMeta(nodes.otherSnapshot());
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    putRefs(nodes.otherSnapshot(), otherRefs.slice(0, otherRefs.size() - 1));
    clearInvocations(db);

    update(tx -> tx.deleteNodes(List.of(nodes.diff(), nodes.otherSnapshot())));

    // Nothing is released without a usable list, so the payload is not needed
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(isStored(nodes.otherSnapshot())).isFalse();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(2);
  }

  /** Payloads that cannot be decoded. */
  enum GarbagePayload {
    EMPTY,
    VERSION_AND_TRUNCATED_VARINT,
    COUNT_BEYOND_THE_REMAINING_BYTES,
    HALF_OF_THE_PAYLOAD
  }

  @ParameterizedTest
  @EnumSource(GarbagePayload.class)
  void garbagePayloadOfANodeWithUndecodableMetadataIsUndecodableAndReleasesNothing(
      final GarbagePayload garbage) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    final Bytes payload = payload(nodes.diff());
    corruptMeta(nodes.diff());
    final Bytes version = payload.slice(0, 1);
    final Bytes corrupt =
        switch (garbage) {
          case EMPTY -> Bytes.EMPTY;
          // A varint whose continuation bit promises a byte that is not there
          case VERSION_AND_TRUNCATED_VARINT -> Bytes.concatenate(version, Bytes.of(0x80));
          // A leaf count of 100 with 2 bytes left
          case COUNT_BEYOND_THE_REMAINING_BYTES -> Bytes.concatenate(version, Bytes.of(100, 1, 1));
          case HALF_OF_THE_PAYLOAD -> payload.slice(0, payload.size() / 2);
        };
    // Each is rejected by another check of the codec, always as an IllegalArgumentException
    final Optional<String> rejection =
        switch (garbage) {
          case EMPTY -> Optional.of("Empty tree diff");
          case VERSION_AND_TRUNCATED_VARINT -> Optional.of("Truncated varint");
          case COUNT_BEYOND_THE_REMAINING_BYTES -> Optional.of("Count 100 exceeds remaining 2");
          case HALF_OF_THE_PAYLOAD -> Optional.empty();
        };
    assertThatThrownBy(() -> TreeDiffCodec.supernodeHashes(corrupt))
        .isInstanceOf(IllegalArgumentException.class)
        .satisfies(
            e -> rejection.ifPresent(message -> assertThat(e).hasMessageContaining(message)));
    overwritePayload(nodes.diff(), corrupt);

    // The parse fails, and only as "undecodable": no other exception escapes the delete
    updateLoggingOneError(
        nodes.diff(),
        "payload undecodable; releasing none",
        tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertOnlyCountsOneAboveTheRecount(diffReferences);
  }

  @Test
  void repairOfAnAnchorWithUndecodableMetadataAndAWrongListTakesNothingFromAnotherNode() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> otherReferences = supernodeHashes(nodes.otherSnapshot());
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(otherReferences);
    final Bytes32 snapshotOnly = onlyInSnapshot.iterator().next();
    assertThat(dao.getStateSupernodeRefCount(snapshotOnly)).contains(UInt64.ONE);
    // The other snapshot is the anchor: undecodable metadata, and a list that also names a
    // supernode only the snapshot holds
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    corruptMeta(nodes.otherSnapshot());
    putRefs(nodes.otherSnapshot(), Bytes.concatenate(refs, snapshotOnly));

    final List<String> errors =
        errorsOf(
            tx ->
                tx.onAnchorFinalized(
                    nodes.otherSnapshot(),
                    nodes.secondState(),
                    epoch(1),
                    List.of(),
                    FinalizedRetention.history(List.of(), List.of())));

    assertThat(errors)
        .satisfiesExactly(
            log ->
                assertThat(log).contains("Repairing the state diff node of the finalized anchor"),
            log ->
                assertThat(log)
                    .contains(nodes.otherSnapshot().toHexString())
                    .contains("differs from the list rebuilt from its payload; releasing none"));

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertThat(meta(nodes.otherSnapshot()).snapshot()).isTrue();
    assertThat(dao.getStateSupernodeRefCount(snapshotOnly)).contains(UInt64.ONE);
    assertThat(dao.getStateSupernode(snapshotOnly)).isPresent();
    // The old node's references leak, each by one, under the new snapshot's
    assertOnlyCountsOneAboveTheRecount(otherReferences);
    assertReconstructs(nodes.snapshot(), nodes.firstState());
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
  }

  @Test
  void deleteWithUndecodableMetadataAndNoUsableListReleasesNothing() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot())) {
      supernodeHashes(root)
          .forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    }
    corruptMeta(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
    // A list that is not whole hashes is not used either
    corruptMeta(nodes.otherSnapshot());
    final Bytes otherRefs = dao.getStateDiffNodeRefs(nodes.otherSnapshot()).orElseThrow();
    putRefs(nodes.otherSnapshot(), otherRefs.slice(0, otherRefs.size() - 1));
    // Their payloads are intact, but a payload alone does not release references

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(tx -> tx.deleteNodes(List.of(nodes.diff(), nodes.otherSnapshot())));

      assertThat(logCaptor.getErrorLogs())
          .satisfiesExactlyInAnyOrder(
              log ->
                  assertThat(log)
                      .contains(nodes.diff().toHexString())
                      .contains("reference list missing; releasing none"),
              log ->
                  assertThat(log)
                      .contains(nodes.otherSnapshot().toHexString())
                      .contains("not a whole number of hashes; releasing none"));
    }

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(isStored(nodes.otherSnapshot())).isFalse();
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("refs_rebuilt")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(2);
    // Every count leaks rather than going below its true value
    countsBefore.forEach(
        (hash, count) -> {
          assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count);
          assertThat(dao.getStateSupernode(hash)).isPresent();
        });
    assertReconstructs(nodes.snapshot(), nodes.firstState());
  }

  @Test
  void wrongListOfANodeWithUndecodableMetadataTakesNothingFromANodeDeletedWithIt() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    final Bytes32 snapshotOnly = onlyInSnapshot.iterator().next();
    assertThat(dao.getStateSupernodeRefCount(snapshotOnly)).contains(UInt64.ONE);
    // The diff's list names a supernode only the snapshot holds, deleted in the same transaction
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow();
    corruptMeta(nodes.diff());
    putRefs(nodes.diff(), Bytes.concatenate(refs, snapshotOnly));

    updateLoggingOneError(
        nodes.diff(),
        "differs from the list rebuilt from its payload; releasing none",
        tx -> tx.deleteNodes(List.of(nodes.diff(), nodes.snapshot())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(isStored(nodes.snapshot())).isFalse();
    // Released once, by the snapshot
    assertThat(dao.getStateSupernodeRefCount(snapshotOnly)).isEmpty();
    assertThat(dao.getStateSupernode(snapshotOnly)).isEmpty();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertOnlyCountsOneAboveTheRecount(diffReferences);
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
  }

  @Test
  void listWithARepeatedHashOfANodeWithUndecodableMetadataReleasesNothing() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    final Bytes refs = dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow();
    corruptMeta(nodes.diff());
    // Its first hash twice: not the canonical list of its payload, which holds each hash once
    putRefs(nodes.diff(), Bytes.concatenate(refs, refs.slice(0, Bytes32.SIZE)));

    updateLoggingOneError(
        nodes.diff(),
        "differs from the list rebuilt from its payload; releasing none",
        tx -> tx.deleteNodes(List.of(nodes.diff())));

    assertThat(isStored(nodes.diff())).isFalse();
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertOnlyCountsOneAboveTheRecount(diffReferences);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void repairFailsTheFlushForASupernodeOfItsSnapshotLostWithItsCountWhateverItsMetadata(
      final boolean metadataUndecodable) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    final Bytes32 lost = onlyInSnapshot.iterator().next();
    // One supernode of the anchor's list is gone with its count, a double fault. With undecodable
    // metadata the list equals its payload's, so it is released as a list matching its checksum is
    if (metadataUndecodable) {
      corruptMeta(nodes.snapshot());
    }
    updateDao(updater -> updater.deleteStateSupernode(lost));

    // The old list's release and the new snapshot's reference cancel out: the repair cannot tell
    // how many nodes reference the supernode, so it fails rather than guess a count
    final List<String> errors =
        flushFailsCommittingNothing(
            List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot()),
            repairFailure(nodes.snapshot(), lost),
            tx -> tx.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0));

    assertThat(dao.getStateSupernode(lost)).isEmpty();
    assertThat(dao.getStateSupernodeRefCount(lost)).isEmpty();
    if (metadataUndecodable) {
      // The delete rule's error for the metadata; the failed flush logs nothing
      assertThat(errors)
          .satisfiesExactly(
              log ->
                  assertThat(log)
                      .contains("metadata undecodable")
                      .contains("which equals the list rebuilt from its payload"));
    } else {
      assertThat(errors).isEmpty();
    }
  }

  @Test
  void repairFailsTheFlushNamingTheFirstOfTwoLostSupernodesOfItsSnapshot() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    assertThat(onlyInSnapshot).hasSize(2);
    onlyInSnapshot.forEach(lost -> updateDao(updater -> updater.deleteStateSupernode(lost)));
    // The release of the old list touches its hashes first, in the list's order
    final Bytes32 firstLost =
        StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(nodes.snapshot()).orElseThrow()).stream()
            .filter(onlyInSnapshot::contains)
            .findFirst()
            .orElseThrow();

    final List<String> errors =
        flushFailsCommittingNothing(
            List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot()),
            repairFailure(nodes.snapshot(), firstLost),
            tx -> tx.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0));

    assertThat(errors).isEmpty();
    onlyInSnapshot.forEach(
        lost -> {
          assertThat(dao.getStateSupernode(lost)).isEmpty();
          assertThat(dao.getStateSupernodeRefCount(lost)).isEmpty();
        });
  }

  @Test
  void repairedNodeDeletedInTheSameTransactionDoesNotFailTheFlush() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // A state whose three validator supernodes no stored node references
    final BeaconState newState = withValidators(states.get(0), 600, i -> UInt64.valueOf(i + 7));
    final List<String> errors =
        errorsOf(
            tx -> {
              tx.replaceNodeWithSnapshot(nodes.otherSnapshot(), newState, 0);
              final Set<Bytes32> newHashes = supernodeHashes(tx, nodes.otherSnapshot());
              assertThat(newHashes)
                  .hasSize(3)
                  .doesNotContainAnyElementsOf(supernodeHashes(nodes.snapshot()))
                  .doesNotContainAnyElementsOf(supernodeHashes(nodes.diff()));
              tx.deleteNodes(List.of(nodes.otherSnapshot()));
            });

    // The new supernodes are added and released in the transaction, a net change of 0 with no
    // stored count: their marks went with the delete, so the flush does not fail on them
    assertThat(errors).isEmpty();
    assertThat(isStored(nodes.otherSnapshot())).isFalse();
    assertThat(supernodeOps("inserted")).isEqualTo(5);
    assertDagConsistent();
  }

  @Test
  void repairFailsTheFlushForASupernodeOfItsSnapshotWhoseCountAloneWasLost() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    final Bytes32 lost = onlyInSnapshot.iterator().next();
    deleteRefCount(lost);
    final Optional<Bytes> lostBytes = dao.getStateSupernode(lost);
    assertThat(lostBytes).isPresent();

    final List<String> errors =
        flushFailsCommittingNothing(
            List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot()),
            repairFailure(nodes.snapshot(), lost),
            tx -> tx.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0));

    assertThat(errors).isEmpty();
    assertThat(dao.getStateSupernode(lost)).isEqualTo(lostBytes);
    assertThat(dao.getStateSupernodeRefCount(lost)).isEmpty();
  }

  /** The message of a flush that fails a repair of {@code repairedRoot} for {@code hash}. */
  private static String repairFailure(final Bytes32 repairedRoot, final Bytes32 hash) {
    return "Repairing state diff node "
        + repairedRoot
        + ": the reference count of supernode "
        + hash
        + ", which its snapshot references, is missing, so the repair cannot tell how many nodes"
        + " reference it. Run verify-state-diffs";
  }

  /**
   * Runs {@code action} in a transaction whose flush must fail with {@code message}, then checks
   * that nothing is committed or published: the three values of each node of {@code roots}, the
   * bytes and the count of each supernode their payloads reference, and the node and supernode
   * metrics.
   *
   * @return the errors logged
   */
  private List<String> flushFailsCommittingNothing(
      final List<Bytes32> roots,
      final String message,
      final Consumer<StateDiffDagTransaction> action) {
    final Map<Bytes32, List<Optional<Bytes>>> valuesBefore = new HashMap<>();
    final Map<Bytes32, List<Optional<?>>> supernodesBefore = new HashMap<>();
    for (final Bytes32 root : roots) {
      valuesBefore.put(root, storedValues(root));
      supernodeHashes(root).forEach(hash -> supernodesBefore.put(hash, storedSupernode(hash)));
    }
    final Map<String, Long> metricsBefore = nodeAndSupernodeMetrics();

    final List<String> errors;
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class);
        final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      action.accept(transaction);
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(message);
      errors = logCaptor.getErrorLogs();
    }

    valuesBefore.forEach((root, values) -> assertThat(storedValues(root)).isEqualTo(values));
    supernodesBefore.forEach(
        (hash, supernode) -> assertThat(storedSupernode(hash)).isEqualTo(supernode));
    assertThat(nodeAndSupernodeMetrics()).isEqualTo(metricsBefore);
    return errors;
  }

  /** The stored bytes and count of the supernode {@code hash}, each empty when absent. */
  private List<Optional<?>> storedSupernode(final Bytes32 hash) {
    return List.of(dao.getStateSupernode(hash), dao.getStateSupernodeRefCount(hash));
  }

  /** Every label of the node and supernode counters, with its value. */
  private Map<String, Long> nodeAndSupernodeMetrics() {
    final Map<String, Long> values = new HashMap<>();
    for (final String state :
        List.of(
            "written",
            "deleted",
            "deleted_corrupt",
            "refs_rebuilt",
            "anchor_repaired",
            "anchor_created_late")) {
      values.put("nodes " + state, nodeCount(state));
    }
    for (final String op : List.of("inserted", "incremented", "deleted")) {
      values.put("supernodes " + op, supernodeOps(op));
    }
    return values;
  }

  /**
   * A snapshot, a diff on it and a diff on that, of states with 600 validators, so three validator
   * supernodes each, written with levels 4, 2, 1 so that the top diff's parent is the middle one.
   * The second state changes the validators of the last two supernodes, the third state has the
   * second one of the first state again and changes the last one once more. So the snapshot
   * references the first state's three supernodes; the middle diff two of its own; the top diff the
   * snapshot's second supernode and one of its own; and a snapshot of the third state the
   * snapshot's first and second supernodes and the top diff's own one.
   *
   * @param untouchedByTheDiffs the snapshot's first supernode, which neither diff references
   * @param heldByTheTopDiff the snapshot's second supernode, which the top diff references too
   */
  private record RepairChain(
      Bytes32 snapshot,
      Bytes32 middle,
      Bytes32 top,
      BeaconState topState,
      Bytes32 untouchedByTheDiffs,
      Bytes32 heldByTheTopDiff) {}

  private RepairChain writeRepairChain() {
    dag = new StateDiffDag(spec, DiffLevels.of(List.of(4L, 2L, 1L)), metricsSystem);
    buildChain(1);
    final BeaconState first = withValidators(states.get(0), 600, UInt64::valueOf);
    final BeaconState second =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 256 ? i : i + 1));
    final BeaconState third =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 512 ? i : i + 2));
    final Bytes32 snapshot = dataStructureUtil.randomBytes32();
    final Bytes32 middle = dataStructureUtil.randomBytes32();
    final Bytes32 top = dataStructureUtil.randomBytes32();
    update(tx -> tx.writeNode(snapshot, first, epoch(0), epoch(0), List.of(), true));
    update(tx -> tx.writeNode(middle, second, epoch(2), epoch(2), List.of(snapshot), false));
    update(tx -> tx.writeNode(top, third, epoch(3), epoch(3), List.of(middle, snapshot), false));
    assertThat(meta(middle).parentNodeRoot()).isEqualTo(snapshot);
    assertThat(meta(top).parentNodeRoot()).isEqualTo(middle);
    final Set<Bytes32> snapshotHashes = supernodeHashes(snapshot);
    final Set<Bytes32> topHashes = supernodeHashes(top);
    final Set<Bytes32> thirdSnapshotHashes = snapshotHashesOf(third);
    assertThat(snapshotHashes).hasSize(3);
    assertThat(supernodeHashes(middle)).hasSize(2).doesNotContainAnyElementsOf(snapshotHashes);
    assertThat(topHashes).hasSize(2);
    assertThat(thirdSnapshotHashes).hasSize(3).containsAll(topHashes);
    final Set<Bytes32> heldByTheTopDiff = new HashSet<>(snapshotHashes);
    heldByTheTopDiff.retainAll(topHashes);
    final Set<Bytes32> untouchedByTheDiffs = new HashSet<>(snapshotHashes);
    untouchedByTheDiffs.retainAll(thirdSnapshotHashes);
    untouchedByTheDiffs.removeAll(topHashes);
    assertThat(heldByTheTopDiff).hasSize(1);
    assertThat(untouchedByTheDiffs).hasSize(1);
    assertDagConsistent();
    return new RepairChain(
        snapshot,
        middle,
        top,
        third,
        untouchedByTheDiffs.iterator().next(),
        heldByTheTopDiff.iterator().next());
  }

  /** The supernode hashes a snapshot of {@code state} references, written in no store. */
  private Set<Bytes32> snapshotHashesOf(final BeaconState state) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      final Bytes32 root = dataStructureUtil.randomBytes32();
      transaction.writeNode(root, state, epoch(0), epoch(0), List.of(), true);
      // Closed without a commit: nothing is stored or published
      return supernodeHashes(transaction, root);
    }
  }

  @Test
  void repairInPruneRetentionFailsTheFlushForALostSupernodeRetentionReleases() {
    final RepairChain chain = writeRepairChain();
    final Bytes32 lost = chain.untouchedByTheDiffs();
    // The middle diff is lost: the top's chain is broken, and the snapshot below the hole is
    // reached by no walk once the top is repaired
    update(tx -> tx.deleteNodes(List.of(chain.middle())));
    updateDao(updater -> updater.deleteStateSupernode(lost));

    // The deleted snapshot's release and the new snapshot's reference cancel out: net 0 with no
    // count, which fails the flush. The accepted rule, and its cost: the update fails, and the
    // repair is retried and fails again at every finalization until the store is fixed
    final List<String> errors =
        flushFailsCommittingNothing(
            List.of(chain.snapshot(), chain.top()),
            repairFailure(chain.top(), lost),
            tx ->
                tx.onAnchorFinalized(
                    chain.top(),
                    chain.topState(),
                    epoch(3),
                    List.of(),
                    FinalizedRetention.anchorAndHotChains(Set.of())));

    assertThat(storedNodeRoots()).containsExactlyInAnyOrder(chain.snapshot(), chain.top());
    assertThat(meta(chain.top()).snapshot()).isFalse();
    assertThat(dao.getStateSupernode(lost)).isEmpty();
    assertThat(dao.getStateSupernodeRefCount(lost)).isEmpty();
    assertThat(errors)
        .satisfiesExactly(
            log ->
                assertThat(log).contains("Repairing the state diff node of the finalized anchor"));
  }

  @Test
  void repairInPruneRetentionFailsTheFlushForALostSupernodeItsOldNodeHeldTooTheAcceptedRule() {
    final RepairChain chain = writeRepairChain();
    final Bytes32 lost = chain.heldByTheTopDiff();
    update(tx -> tx.deleteNodes(List.of(chain.middle())));
    updateDao(updater -> updater.deleteStateSupernode(lost));
    final List<Optional<Bytes>> topBefore = storedValues(chain.top());
    final List<Optional<Bytes>> snapshotBefore = storedValues(chain.snapshot());
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    for (final Bytes32 root : List.of(chain.snapshot(), chain.top())) {
      supernodeHashes(root)
          .forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    }

    // The snapshot's and the old top diff's releases take two references, the new snapshot adds
    // one: net -1 without a count, which fails the flush as any release without a count does
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.onAnchorFinalized(
          chain.top(),
          chain.topState(),
          epoch(3),
          List.of(),
          FinalizedRetention.anchorAndHotChains(Set.of()));
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Releasing 1 references of supernode " + lost + " without a count");
    }

    // Nothing is committed
    assertThat(storedValues(chain.top())).isEqualTo(topBefore);
    assertThat(storedValues(chain.snapshot())).isEqualTo(snapshotBefore);
    countsBefore.forEach(
        (hash, count) -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count));
    assertThat(nodeCount("anchor_repaired")).isZero();
  }

  @Test
  void repairOnAHealthySupernodeStoreWritesNoSupernodeAndNoCount() {
    useEmptyDb(true);
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    supernodeHashes(nodes.snapshot())
        .forEach(hash -> countsBefore.put(hash, dao.getStateSupernodeRefCount(hash)));
    clearInvocations(db);

    try (final HotUpdater committedUpdater = dao.hotUpdater()) {
      final HotUpdater updater = spy(committedUpdater);
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0);
      transaction.flushToUpdater();

      // The new snapshot's references cancel the old ones: nothing of a supernode is written
      verify(updater, never()).putStateSupernode(any(), any());
      verify(updater, never()).setStateSupernodeRefCount(any(), any());
      verify(updater, never()).deleteStateSupernode(any());
      updater.commit();
      transaction.publishAfterCommit();
    }
    // The repair reads the counts of its snapshot's supernodes, at net change 0, and no other
    assertThat(refCountReads(db)).isEqualTo(countsBefore.keySet());
    countsBefore.forEach(
        (hash, count) -> assertThat(dao.getStateSupernodeRefCount(hash)).isEqualTo(count));
    assertDagConsistent();
  }

  @Test
  void flushOfAFinalizationWithoutARepairReadsOnlyTheCountsItChanges() {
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
          tx.deleteNodes(List.of(cancelled));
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
    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(storedNodeRoots()).containsExactlyInAnyOrder(nodes.snapshot(), hot);
    // Only the counts that change are read: not the anchor's, not one at net 0
    assertThat(refCountReads(db)).isEqualTo(changed);
    assertDagConsistent();
  }

  @Test
  void listOfANodeWithUndecodableMetadataIsReleasedBesideTheRepairOfAnAnchorCreatedLate() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    assertThat(onlyInSnapshot)
        .allSatisfy(hash -> assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE));
    // The snapshot below the diff cannot be decoded: an anchor created late against the cached
    // diff has a chain that does not load, so it is repaired in the same transaction
    corruptMeta(nodes.snapshot());
    assertThat(dag.baseCache().find(nodes.diff())).isPresent();
    // The anchor's state is the snapshot's: its diff against the diff, and its repaired snapshot,
    // reference the supernodes only the undecodable snapshot holds
    final Bytes32 anchor = dataStructureUtil.randomBytes32();

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  anchor,
                  nodes.firstState(),
                  epoch(2),
                  List.of(nodes.diff()),
                  FinalizedRetention.anchorAndHotChains(Set.of())));

      assertThat(logCaptor.getErrorLogs()).noneMatch(log -> log.contains("releasing none"));
    }

    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(meta(anchor).snapshot()).isTrue();
    // Retention keeps the anchor alone, deleting the undecodable snapshot, whose list equals its
    // payload's and is released
    assertThat(storedNodeRoots()).containsExactly(anchor);
    assertThat(supernodeHashes(anchor)).containsAll(onlyInSnapshot);
    onlyInSnapshot.forEach(
        hash -> assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.ONE));
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
    assertReconstructs(anchor, nodes.firstState());
  }

  /** How the references of a node are found by the delete rule. */
  enum ReleasedList {
    STORED_LIST_MATCHING_ITS_CHECKSUM,
    LIST_REBUILT_FROM_THE_PAYLOAD,
    STORED_LIST_EQUAL_TO_THE_PAYLOADS_WITH_UNDECODABLE_METADATA
  }

  @ParameterizedTest
  @EnumSource(ReleasedList.class)
  void releaseOfAHashWithoutACountFailsTheFlushWhereverTheListComesFrom(final ReleasedList list) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final Bytes32 hash = supernodeHashes(nodes.diff()).iterator().next();
    updateDao(updater -> updater.deleteStateSupernode(hash));
    switch (list) {
      case STORED_LIST_MATCHING_ITS_CHECKSUM -> {}
      case LIST_REBUILT_FROM_THE_PAYLOAD ->
          deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.diff());
      case STORED_LIST_EQUAL_TO_THE_PAYLOADS_WITH_UNDECODABLE_METADATA -> corruptMeta(nodes.diff());
    }
    final List<Optional<Bytes>> valuesBefore = storedValues(nodes.diff());
    final Map<Bytes32, Optional<UInt64>> countsBefore = new HashMap<>();
    for (final Bytes32 root : List.of(nodes.snapshot(), nodes.diff(), nodes.otherSnapshot())) {
      supernodeHashes(root)
          .forEach(
              supernode -> countsBefore.put(supernode, dao.getStateSupernodeRefCount(supernode)));
    }

    // One rule for every release: the damaged count fails the flush, every retry of it too
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      transaction.deleteNodes(List.of(nodes.diff()));
      assertThatThrownBy(transaction::flushToUpdater)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Releasing 1 references of supernode " + hash + " without a count");
    }

    // Nothing is committed and nothing is published
    assertThat(storedValues(nodes.diff())).isEqualTo(valuesBefore);
    countsBefore.forEach(
        (supernode, count) ->
            assertThat(dao.getStateSupernodeRefCount(supernode)).isEqualTo(count));
    for (final String state : List.of("deleted", "deleted_corrupt", "refs_rebuilt")) {
      assertThat(nodeCount(state)).describedAs(state).isZero();
    }
  }

  /** The paths that delete a node: tests, prune retention, the archive fork path, the drain. */
  enum DeletePath {
    DELETE_NODES,
    PRUNE_RETENTION,
    ARCHIVE_FORK_NODE,
    DRAIN
  }

  @ParameterizedTest
  @EnumSource(DeletePath.class)
  void wrongListOfANodeWithUndecodableMetadataTakesNoReferenceFromTheAnchor(final DeletePath path) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    corruptMeta(nodes.diff());

    assertWrongListOfAnUnreadableNodeTakesNoReferenceFromTheAnchor(nodes, path);
  }

  @Test
  void wrongListOfANodeWhoseMetadataWasLostTakesNoReferenceFromTheAnchor() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // Only the archive fork path finds a node without metadata
    deleteRaw(schema.getColumnStateDiffNodeMeta(), nodes.diff());

    assertWrongListOfAnUnreadableNodeTakesNoReferenceFromTheAnchor(
        nodes, DeletePath.ARCHIVE_FORK_NODE);
  }

  /**
   * Gives the diff of {@code nodes}, whose metadata cannot be read, a well-formed list that names
   * its own supernodes and one only the snapshot holds, deletes the diff through {@code path} with
   * the snapshot as the finalized anchor and the other snapshot hot, and checks that the anchor
   * keeps its supernode: the diff releases nothing, and leaks its own references.
   */
  private void assertWrongListOfAnUnreadableNodeTakesNoReferenceFromTheAnchor(
      final SupernodeNodes nodes, final DeletePath path) {
    final Set<Bytes32> onlyInSnapshot = new HashSet<>(supernodeHashes(nodes.snapshot()));
    onlyInSnapshot.removeAll(supernodeHashes(nodes.otherSnapshot()));
    final Bytes32 anchorOnly = onlyInSnapshot.iterator().next();
    assertThat(dao.getStateSupernodeRefCount(anchorOnly)).contains(UInt64.ONE);
    final Set<Bytes32> diffReferences = supernodeHashes(nodes.diff());
    assertThat(diffReferences).doesNotContain(anchorOnly);
    final Set<Bytes32> wrongList = new HashSet<>(diffReferences);
    wrongList.add(anchorOnly);
    putRefs(nodes.diff(), StateDiffNodeRefs.canonical(wrongList));

    final List<String> errors;
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      switch (path) {
        case DELETE_NODES -> update(tx -> tx.deleteNodes(List.of(nodes.diff())));
        case PRUNE_RETENTION ->
            update(
                tx ->
                    tx.onAnchorFinalized(
                        nodes.snapshot(),
                        nodes.firstState(),
                        epoch(0),
                        List.of(),
                        FinalizedRetention.anchorAndHotChains(Set.of(nodes.otherSnapshot()))));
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
            assertThat(
                    dag.drain(
                        dao,
                        dao::hotUpdater,
                        nodes.snapshot(),
                        Set.of(nodes.otherSnapshot()),
                        __ -> {}))
                .isEqualTo(new StateDiffPruneReport(3, 1, 0));
      }
      errors = logCaptor.getErrorLogs();
    }

    assertThat(storedValues(nodes.diff()))
        .containsExactly(Optional.empty(), Optional.empty(), Optional.empty());
    assertThat(storedNodeRoots())
        .containsExactlyInAnyOrder(nodes.snapshot(), nodes.otherSnapshot());
    assertThat(dao.getStateSupernodeRefCount(anchorOnly)).contains(UInt64.ONE);
    assertThat(dao.getStateSupernode(anchorOnly)).isPresent();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertThat(nodeCount("deleted")).isZero();
    assertThat(nodeCount("refs_rebuilt")).isZero();
    // The anchor is rebuilt with nothing cached, as after a restart, then through the cache
    assertReconstructs(nodes.snapshot(), nodes.firstState());
    // The diff's own references leak, each by one; no count is below its recount
    assertOnlyCountsOneAboveTheRecount(diffReferences);
    assertThat(errors)
        .singleElement()
        .satisfies(
            log ->
                assertThat(log)
                    .contains(nodes.diff().toHexString())
                    .contains("differs from the list rebuilt from its payload")
                    .contains("releasing none of its supernode references"));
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
      final long diffBasesBefore =
          baseCache(metricsSystem, "hit") + baseCache(metricsSystem, "miss");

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
      // Refused before any work: no diff base was looked up for the node write
      assertThat(baseCache(metricsSystem, "hit") + baseCache(metricsSystem, "miss"))
          .isEqualTo(diffBasesBefore);
      // The enclosing commit fails: the updater is closed without committing
    }

    assertThat(isStored(nodes.diff())).isTrue();
    assertThat(isStored(nodes.otherSnapshot())).isTrue();
    assertDagConsistent();
  }

  enum RepairedSnapshotDamage {
    NONE,
    UNDECODABLE_METADATA,
    LIST_REMOVED,
    LIST_AND_PAYLOAD_REMOVED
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
      case LIST_AND_PAYLOAD_REMOVED -> {
        deleteRaw(schema.getColumnStateDiffNodeRefs(), nodes.snapshot());
        deleteRaw(schema.getColumnStateDiffNodePayloads(), nodes.snapshot());
      }
    }
    // With nothing telling the old snapshot's references, none is released: each count keeps one
    // reference too many
    final boolean leaked = damage == RepairedSnapshotDamage.LIST_AND_PAYLOAD_REMOVED;

    // The anchor rewritten as a snapshot of its own state: the new snapshot shares every supernode
    // of the old one
    update(tx -> tx.replaceNodeWithSnapshot(nodes.snapshot(), nodes.firstState(), 0));

    assertThat(meta(nodes.snapshot()).snapshot()).isTrue();
    assertThat(supernodeHashes(nodes.snapshot())).isEqualTo(hashes);
    countsBefore.forEach(
        (hash, count) -> {
          assertThat(dao.getStateSupernodeRefCount(hash))
              .isEqualTo(leaked ? count.map(stored -> stored.plus(1)) : count);
          assertThat(dao.getStateSupernode(hash)).isPresent();
        });
    assertThat(nodeCount("refs_rebuilt"))
        .isEqualTo(damage == RepairedSnapshotDamage.LIST_REMOVED ? 1 : 0);
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(leaked ? 1 : 0);
    assertThat(nodeCount("deleted")).isZero();
    if (leaked) {
      assertThat(dag.verify(dao, NOT_CHECKED).refCountMismatches())
          .extracting(StateDiffVerificationReport.RefCountMismatch::hash)
          .containsExactlyInAnyOrderElementsOf(hashes);
    } else {
      assertDagConsistent();
    }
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

  /** The number of streams opened over {@code column} of {@code db}. */
  private static long streams(final KvStoreAccessor db, final KvStoreColumn<?, ?> column) {
    return mockingDetails(db).getInvocations().stream()
        .filter(
            invocation ->
                invocation.getMethod().getName().equals("stream")
                    && invocation.getArguments().length == 1
                    && invocation.getArgument(0).equals(column))
        .count();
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
    assertThat(nodeCount("deleted_corrupt")).isZero();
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
          tx.deleteNodes(List.of(stray));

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

  @Test
  void pruneRetentionDeletesAnUndecodableNodeNothingReaches() {
    buildChain(21);
    writeEpochs(0, 20);
    corruptMeta(roots.get(10));

    updateLoggingOneError(
        roots.get(10),
        "metadata undecodable",
        tx ->
            tx.onAnchorFinalized(
                roots.get(20),
                states.get(20),
                epoch(20),
                ancestorsBefore(20),
                FinalizedRetention.anchorAndHotChains(Set.of())));

    assertStoredEpochs(union(Set.of(0), range(16, 20)));
    // Released from its stored list, which equals the list rebuilt from its payload
    assertThat(nodeCount("deleted")).isEqualTo(15);
    assertThat(nodeCount("refs_rebuilt")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertDagConsistent();
    assertReconstructs(20);
  }

  @Test
  void brokenHotChainKeepsWhatItWalkedAndFailsNoFinalization() {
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
    // Branch C: node Q of epoch 17 on node 16, node C of epoch 18 on node Q
    final Bytes32 undecodableParent = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                undecodableParent,
                withChangedValidator(states.get(17)),
                epoch(17),
                epoch(17),
                ancestorsBefore(17),
                false));
    final Bytes32 cut = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                cut,
                withChangedValidator(states.get(18)),
                epoch(18),
                epoch(18),
                prepend(undecodableParent, ancestorsBefore(17)),
                false));
    assertThat(meta(sibling).parentNodeRoot()).isEqualTo(roots.get(15));
    assertThat(meta(broken).parentNodeRoot()).isEqualTo(lostParent);
    assertThat(meta(cut).parentNodeRoot()).isEqualTo(undecodableParent);
    // P is lost, Q's metadata cannot be decoded
    updateDao(updater -> updater.deleteStateDiffNode(lostParent));
    corruptMeta(undecodableParent);
    final Set<Bytes32> hotRoots = Set.of(sibling, broken, cut);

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

    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(nodeCount("deleted_corrupt")).isZero();
    // Each broken walk keeps the node above its hole; the undecodable node, which no walk passes,
    // is deleted; the sibling keeps its whole chain
    assertThat(isStored(broken)).isTrue();
    assertThat(isStored(cut)).isTrue();
    assertThat(isStored(undecodableParent)).isFalse();
    assertStoredEpochs(range(0, 17));
    // With nothing cached, as after a reopen
    assertThat(uncachedDag().reconstruct(dao, sibling).orElseThrow().hashTreeRoot())
        .isEqualTo(siblingState.hashTreeRoot());
    assertThat(uncachedDag().reconstructUnreported(dao, sibling).orElseThrow().hashTreeRoot())
        .isEqualTo(siblingState.hashTreeRoot());
    assertUnreadableAndReported(broken, cut);
  }

  @Test
  void anchorWithAMissingLinkIsRepairedAsSnapshotAtItsOldLevel() {
    final Bytes32 anchor = writeAnchorNodeAtLevelOne();
    // The snapshot below it is lost
    update(tx -> tx.deleteNodes(List.of(roots.get(0))));

    updateLoggingOneError(
        anchor,
        "its chain cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                anchor,
                states.get(1),
                epoch(48),
                List.of(),
                FinalizedRetention.anchorAndHotChains(Set.of())));

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("anchor_created_late")).isZero();
    final StateDiffNodeMeta repaired = meta(anchor);
    assertThat(repaired.snapshot()).isTrue();
    // The level of the node it replaces: neither the finest level nor that of epoch 48
    assertThat(repaired.level()).isEqualTo(1);
    assertReconstructs(anchor, states.get(1));
    assertDagConsistent();
  }

  @Test
  void anchorCreatedLateWithAMissingLinkIsRepairedAtTheFinestLevelItWasWrittenAt() {
    buildChain(17);
    writeEpochs(0, 15);
    final int finestLevel = dag.levels().levelCount() - 1;
    final int levelOfEpoch16 = dag.levels().maxLevelInRange(epoch(16), epoch(16));
    assertThat(levelOfEpoch16).isEqualTo(2).isNotEqualTo(finestLevel);
    // Node 14 is lost; node 15, the diff base of a late anchor node of epoch 16, is still cached
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(14)));

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(16),
                  states.get(16),
                  epoch(16),
                  ancestorsBefore(16),
                  FinalizedRetention.anchorAndHotChains(Set.of())));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(roots.get(16).toHexString())
                      .contains("its chain cannot be loaded"));
    }

    // Created late at the finest level, then found with a broken chain and repaired at that level
    assertThat(nodeCount("anchor_created_late")).isEqualTo(1);
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    final StateDiffNodeMeta repaired = meta(roots.get(16));
    assertThat(repaired.snapshot()).isTrue();
    assertThat(repaired.level()).isEqualTo(finestLevel);
    assertThat(snapshots("forced")).isEqualTo(1);
    // The anchor alone is its chain: no walk reaches another node
    assertStoredEpochs(Set.of(16));
    assertReconstructs(16);
  }

  @Test
  void anchorWithUndecodableMetadataIsRepairedAtTheLevelOfItsEpoch() {
    final Bytes32 anchor = writeAnchorNodeAtLevelOne();
    corruptMeta(anchor);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  anchor,
                  states.get(1),
                  epoch(48),
                  List.of(roots.get(0)),
                  FinalizedRetention.history(List.of(), List.of())));

      assertThat(logCaptor.getErrorLogs())
          .anySatisfy(
              log ->
                  assertThat(log)
                      .contains(anchor.toHexString())
                      .contains("its stored node cannot be decoded"));
    }

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("anchor_created_late")).isZero();
    final StateDiffNodeMeta repaired = meta(anchor);
    assertThat(repaired.snapshot()).isTrue();
    // The level of epoch 48: neither the old node's level, which cannot be read, nor the finest
    assertThat(repaired.level()).isEqualTo(2);
    assertStoredEpochs(range(0, 1));
    assertThat(indexEntries()).containsExactly(entry(states.get(1).getSlot(), anchor));
    assertReconstructs(anchor, states.get(1));
    assertDagConsistent();
  }

  /**
   * Writes the snapshot of epoch 0 and, under the root of epoch 1, a node serving epochs 48 to 64
   * that diffs against it: a stored node at level 1, which is neither the finest level, 3, nor the
   * level of epoch 48, 2.
   */
  private Bytes32 writeAnchorNodeAtLevelOne() {
    buildChain(2);
    writeEpochs(0, 0);
    final DiffLevels levels = dag.levels();
    assertThat(levels.levelCount() - 1).isEqualTo(3);
    assertThat(levels.maxLevelInRange(epoch(48), epoch(64))).isEqualTo(1);
    assertThat(levels.maxLevelInRange(epoch(48), epoch(48))).isEqualTo(2);
    final Bytes32 anchor = roots.get(1);
    update(
        tx ->
            tx.writeNode(
                anchor, states.get(1), epoch(48), epoch(64), List.of(roots.get(0)), false));
    final StateDiffNodeMeta stored = meta(anchor);
    assertThat(stored.level()).isEqualTo(1);
    assertThat(stored.parentNodeRoot()).isEqualTo(roots.get(0));
    return anchor;
  }

  @Test
  void repairedAnchorInPruneModeKeepsOnlyWhatAWalkReaches() {
    buildChain(10);
    writeEpochs(0, 9);
    retain(5, hotAbove(5));
    // A hot fork node of epoch 7 on node 6
    final Bytes32 fork = dataStructureUtil.randomBytes32();
    update(
        tx ->
            tx.writeNode(
                fork,
                withChangedValidator(states.get(7)),
                epoch(7),
                epoch(7),
                ancestorsBefore(7),
                false));
    assertThat(meta(fork).parentNodeRoot()).isEqualTo(roots.get(6));
    // Node 3 is lost: the chains of nodes 4 and later and of the fork are broken
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(3)));
    assertThatThrownBy(() -> uncachedDag().reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class);

    updateLoggingOneError(
        roots.get(7),
        "its chain cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                roots.get(7),
                states.get(7),
                epoch(7),
                List.of(roots.get(6), roots.get(5)),
                FinalizedRetention.anchorAndHotChains(Set.of(roots.get(8), roots.get(9), fork))));

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    assertThat(nodeCount("anchor_created_late")).isZero();
    final StateDiffNodeMeta repaired = meta(roots.get(7));
    assertThat(repaired.snapshot()).isTrue();
    // The level of the node it replaces
    assertThat(repaired.level()).isEqualTo(3);
    assertThat(snapshots("forced")).isEqualTo(1);
    // The anchor alone is its chain and nodes 8 and 9 reach it; the fork's walk keeps nodes 6, 5
    // and 4 down to the hole; no walk reaches nodes 0 to 2
    assertStoredEpochs(Set.of(4, 5, 6, 7, 8, 9));
    assertThat(isStored(fork)).isTrue();
    assertThat(nodeCount("deleted")).isEqualTo(3);
    assertReconstructs(7);
    // Nodes above the anchor that diff against it work again
    assertReconstructs(8);
    assertReconstructs(9);
    // The fork stays unreadable
    assertUnreadableAndReported(fork);
  }

  @Test
  void anchorChainWithALostPayloadIsNotRepaired() {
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

    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(nodeCount("written")).isEqualTo(10);
    assertThat(storedNodeRoots()).isEqualTo(rootsOf(range(0, 9)));
    assertThatThrownBy(() -> uncachedDag().reconstruct(dao, roots.get(7)))
        .isInstanceOf(StateDiffVerificationException.class)
        .hasMessageContaining("State diff node " + roots.get(3) + " has metadata and no payload");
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
    retain(16, hotAbove(16));
    // Node 17 is lost: the chain of node 18 is broken, that of node 32, which diffs against node
    // 16, is not
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(17)));
    assertThat(meta(roots.get(32)).parentNodeRoot()).isEqualTo(roots.get(16));

    updateLoggingOneError(
        roots.get(18),
        "its chain cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                roots.get(18),
                states.get(18),
                epoch(18),
                List.of(roots.get(17), roots.get(16)),
                FinalizedRetention.anchorAndHotChains(rootsOf(hotAbove(18)))));

    assertThat(meta(roots.get(18)).snapshot()).isTrue();
    assertReconstructs(19);
    // Nodes 16 and 0 are still there: node 32 loads through them, and node 33 through node 32
    assertReconstructs(32);
    assertReconstructs(33);

    // Later finalizations delete as usual
    retain(32, hotAbove(32));
    assertStoredEpochs(Set.of(0, 16, 32, 33));
  }

  @Test
  void anchorWrittenAndRepairedInOneTransactionIsRecordedOnce() {
    buildChain(3);
    writeEpochs(0, 1);
    final long sectionEntriesBefore = sectionEntries("leaves") + sectionEntries("deltas");
    // The snapshot below the previous anchor is lost. The anchor node of epoch 2 can still be
    // created against the cached node 1, but its chain no longer loads
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(0)));

    // The anchor of epoch 2 is created late, then rewritten by a repair in the same transaction
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(2),
                states.get(2),
                epoch(2),
                ancestorsBefore(2),
                FinalizedRetention.anchorAndHotChains(Set.of())));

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
                roots.get(2),
                states.get(2),
                epoch(2),
                ancestorsBefore(2),
                FinalizedRetention.anchorAndHotChains(Set.of())));

    assertThat(nodeCount("anchor_created_late")).isZero();
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    final StateDiffNodeMeta repaired = meta(roots.get(2));
    assertThat(repaired.snapshot()).isTrue();
    // Without a node to take it from, the level of the anchor's epoch
    assertThat(repaired.level()).isEqualTo(3);
    // Retention runs after the repair: the anchor alone is its chain, and no walk reaches node 1
    assertStoredEpochs(Set.of(2));
    assertReconstructs(2);
  }

  @Test
  void archiveAnchorWithUnreadableMetadataIsRepairedFromTheSuppliedState() {
    buildChain(3);
    writeEpochs(0, 2);
    corruptMeta(roots.get(2));

    // The ensure step finds the anchor's metadata undecodable
    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(2),
                  states.get(2),
                  epoch(2),
                  ancestorsBefore(2),
                  FinalizedRetention.history(List.of(roots.get(2)), List.of())));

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
    // Indexed at the state slot of the repaired node
    assertThat(indexEntries()).containsExactly(entry(states.get(2).getSlot(), roots.get(2)));
    assertReconstructs(2);
  }

  @Test
  void historyRetentionRepairsAnAnchorWithAMissingLinkAndDeletesNothingElse() {
    buildChain(10);
    writeEpochs(0, 9);
    // Node 3 is lost: the chains of nodes 4 and later are broken
    updateDao(updater -> updater.deleteStateDiffNode(roots.get(3)));

    updateLoggingOneError(
        roots.get(7),
        "its chain cannot be loaded",
        tx ->
            tx.onAnchorFinalized(
                roots.get(7),
                states.get(7),
                epoch(7),
                ancestorsBefore(7),
                FinalizedRetention.history(roots.subList(4, 8), List.of())));

    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    final StateDiffNodeMeta repaired = meta(roots.get(7));
    assertThat(repaired.snapshot()).isTrue();
    assertThat(repaired.level()).isEqualTo(3);
    // The nodes below the hole still serve the history below it
    assertStoredEpochs(Set.of(0, 1, 2, 4, 5, 6, 7, 8, 9));
    assertThat(nodeCount("deleted")).isZero();
    // Each newly finalized node is indexed, the repaired anchor at its state slot
    final Map<UInt64, Bytes32> expectedIndex = new HashMap<>();
    for (int epoch = 4; epoch <= 7; epoch++) {
      expectedIndex.put(states.get(epoch).getSlot(), roots.get(epoch));
    }
    assertThat(indexEntries()).isEqualTo(expectedIndex);
    assertReconstructs(7);
    assertReconstructs(8);
    assertReconstructs(9);
    assertReconstructs(2);
  }

  @Test
  void pruneRetentionDeletesANodeWhoseReferencesNothingTellsWithoutRepair() {
    buildChain(22);
    writeEpochs(0, 21);
    retain(5, hotAbove(5));
    // Node 10 is finalized by the move to anchor 20 and is not in the chain of anchor 20. Its
    // reference list is lost and its payload cannot be decoded: nothing tells its references
    overwritePayload(roots.get(10), Bytes.of(9, 9, 9));
    deleteRaw(schema.getColumnStateDiffNodeRefs(), roots.get(10));
    final long deletedBefore = nodeCount("deleted");

    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(20),
                states.get(20),
                epoch(20),
                ancestorsBefore(20),
                FinalizedRetention.anchorAndHotChains(rootsOf(hotAbove(20)))));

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
      transaction.deleteNodes(List.of(roots.get(0)));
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
      // Neither a write nor a replacement after the flush, not even through the package entries
      assertThatThrownBy(
              () ->
                  transaction.writeNode(
                      dataStructureUtil.randomBytes32(),
                      states.get(0),
                      Optional.empty(),
                      0,
                      List.of(),
                      true))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> transaction.replaceNodeWithSnapshot(roots.get(0), states.get(0), 0))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(
              () -> transaction.ensureNode(roots.get(0), states.get(0), epoch(0), List.of()))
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
  void historyRetentionDeletesPrunedForkNodesAndProbesTheOthersInTwoReads() {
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

    // A pruned fork root without a node: its reference list and its metadata, no payload; one
    // with a node and an intact list: the same two reads
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrder(fork, noNode);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(prepend(fork, prepend(noNode, anchorChain)));
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads())).isEmpty();
    assertThat(isStored(fork)).isFalse();
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertStoredEpochs(range(0, 5));
    assertReconstructs(5);
    assertDagConsistent();
  }

  @Test
  void historyRetentionKeepsANewlyFinalizedNodeAlsoGivenAsAPrunedFork() {
    buildChain(6);
    writeEpochs(0, 5);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(4),
                  states.get(4),
                  epoch(4),
                  ancestorsBefore(4),
                  FinalizedRetention.history(
                      List.of(roots.get(3)), List.of(roots.get(3), roots.get(5)))));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(roots.get(3).toHexString())
                      .contains("both as a pruned fork block and as finalized"));
    }

    // Node 3 stays stored and indexed; node 5, a pruned fork only, is deleted
    assertStoredEpochs(range(0, 4));
    assertThat(indexEntries())
        .containsExactly(
            entry(states.get(3).getSlot(), roots.get(3)),
            entry(states.get(4).getSlot(), roots.get(4)));
    assertThat(nodeCount("deleted")).isEqualTo(1);
    assertDagConsistent();
  }

  @Test
  void historyRetentionKeepsTheAnchorNodeAlsoGivenAsAPrunedFork() {
    buildChain(5);
    writeEpochs(0, 4);

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(4),
                  states.get(4),
                  epoch(4),
                  ancestorsBefore(4),
                  FinalizedRetention.history(List.of(), List.of(roots.get(4)))));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(roots.get(4).toHexString())
                      .contains("both as a pruned fork block and as finalized"));
    }

    assertStoredEpochs(range(0, 4));
    assertThat(indexEntries()).containsExactly(entry(states.get(4).getSlot(), roots.get(4)));
    assertThat(nodeCount("deleted")).isZero();
    assertReconstructs(4);
    assertDagConsistent();
  }

  @Test
  void historyRetentionSkipsTheEntryOfANewlyFinalizedNodeWithUndecodableMetadata() {
    buildChain(17);
    writeEpochs(0, 16);
    corruptMeta(roots.get(10));

    try (final LogCaptor logCaptor = LogCaptor.forClass(FinalizedChainMaintenance.class)) {
      update(
          tx ->
              tx.onAnchorFinalized(
                  roots.get(16),
                  states.get(16),
                  epoch(16),
                  ancestorsBefore(16),
                  FinalizedRetention.history(roots.subList(0, 16), List.of())));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(log -> assertThat(log).contains(roots.get(10).toHexString()));
    }

    // The anchor's chain, nodes 16 and 0, does not pass the undecodable node: no repair
    assertThat(nodeCount("anchor_repaired")).isZero();
    final Map<UInt64, Bytes32> expected = new HashMap<>();
    for (int epoch = 0; epoch <= 16; epoch++) {
      if (epoch != 10) {
        expected.put(states.get(epoch).getSlot(), roots.get(epoch));
      }
    }
    assertThat(indexEntries()).isEqualTo(expected);
    assertThat(dao.getStateDiffNodeMeta(roots.get(10))).isPresent();
    assertStoredEpochs(range(0, 16));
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
    // references from its intact list, its payload unread
    assertThat(valueReads(db, schema.getColumnStateDiffNodePayloads()))
        .containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeMeta()))
        .containsExactlyInAnyOrderElementsOf(anchorChain);
    assertThat(streams(db, schema.getColumnStateDiffNodeMeta())).isEqualTo(1);
    assertThat(valueReads(db, schema.getColumnStateDiffNodeRefs()))
        .containsExactlyInAnyOrderElementsOf(deleted);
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
  void drainSetsTheMarkerBeforeItsFirstDeletion() {
    buildChain(20);
    writeEpochs(0, 19);
    indexEveryNode();
    final List<String> commits = new ArrayList<>();

    dag.drain(
        dao,
        observedUpdaters(updater -> commits.add(describeDrainCommit(updater))),
        roots.get(19),
        Set.of(),
        __ -> {});

    assertThat(commits)
        .containsExactly(
            "marker absent: [setStateDiffDraining]",
            "marker present: [deleteStateDiffNode]",
            "marker present: [deleteStateDiffFinalizedNodeBySlot]",
            "marker present: [clearStateDiffDraining]");
    assertThat(dao.isStateDiffDraining()).isFalse();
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

  @Test
  void drainReleasesNothingForAWrongListOfANodeWithUndecodableMetadataScannedFirst() {
    buildChain(1);
    final BeaconState first = withValidators(states.get(0), 600, UInt64::valueOf);
    final BeaconState second =
        withValidators(states.get(0), 600, i -> UInt64.valueOf(i < 256 ? i : i + 1));
    final Bytes32 anchor = dataStructureUtil.randomBytes32();
    // The lowest and the highest key: first and last in the scan order, with more than a batch of
    // deletable nodes between them
    final Bytes32 undecodable = Bytes32.fromHexString("0x" + "00".repeat(31) + "01");
    final Bytes32 decodable = Bytes32.fromHexString("0x" + "ff".repeat(32));
    update(
        tx -> {
          tx.writeNode(anchor, second, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(undecodable, second, epoch(0), epoch(0), List.of(), true);
          tx.writeNode(decodable, first, epoch(0), epoch(0), List.of(), true);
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
    final Set<Bytes32> undecodableReferences = supernodeHashes(undecodable);
    final Set<Bytes32> decodableOnly = new HashSet<>(supernodeHashes(decodable));
    decodableOnly.removeAll(undecodableReferences);
    final Bytes32 taken = decodableOnly.iterator().next();
    assertThat(dao.getStateSupernodeRefCount(taken)).contains(UInt64.ONE);
    // The undecodable node's list names a supernode only the decodable node holds, which a later
    // batch deletes
    corruptMeta(undecodable);
    final Set<Bytes32> wrongList = new HashSet<>(undecodableReferences);
    wrongList.add(taken);
    putRefs(undecodable, StateDiffNodeRefs.canonical(wrongList));
    final List<Bytes32> scanOrder;
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      scanOrder = nodes.map(ColumnEntry::getKey).filter(root -> !root.equals(anchor)).toList();
    }
    assertThat(scanOrder.getFirst()).isEqualTo(undecodable);
    assertThat(scanOrder.getLast()).isEqualTo(decodable);
    assertThat(scanOrder).hasSizeGreaterThan(StateDiffDag.DELETION_BATCH_NODES + 1);

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      final StateDiffPruneReport report =
          dag.drain(dao, dao::hotUpdater, anchor, Set.of(), __ -> {});

      // The anchor and every scanned node, all but the anchor deleted, no index entry
      assertThat(report)
          .isEqualTo(new StateDiffPruneReport(scanOrder.size() + 1, scanOrder.size(), 0));
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .satisfies(
              log ->
                  assertThat(log)
                      .contains(undecodable.toHexString())
                      .contains("differs from the list rebuilt from its payload; releasing none"));
    }

    // The decodable node's reference is released once, by the decodable node
    assertThat(storedNodeRoots()).containsExactly(anchor);
    assertThat(dao.getStateSupernodeRefCount(taken)).isEmpty();
    assertThat(dao.getStateSupernode(taken)).isEmpty();
    assertThat(nodeCount("deleted_corrupt")).isEqualTo(1);
    assertThat(dao.isStateDiffDraining()).isFalse();
    // The undecodable node's own references leak, each by one
    assertOnlyCountsOneAboveTheRecount(undecodableReferences);
    assertReconstructs(anchor, second);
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
  void drainGoesOnPastAHotChainWithAHole() {
    buildChain(40);
    writeEpochs(0, 33);
    // Node 34 is a snapshot, so the list its deletion releases is not empty
    update(
        tx ->
            tx.writeNode(
                roots.get(34), states.get(34), epoch(34), epoch(34), ancestorsBefore(34), true));
    writeEpochs(35, 39);
    indexEveryNode();
    assertThat(dao.getStateDiffNodeRefs(roots.get(34)).orElseThrow().isEmpty()).isFalse();
    // Node 39's chain runs through 38..35 to node 34: its walk stops before node 34, whose
    // metadata cannot be decoded. Node 33's chain runs through 32 and 16 to 0. Node 27's walk
    // stops before node 26, which is missing
    corruptMeta(roots.get(34));
    update(tx -> tx.deleteNodes(List.of(roots.get(26))));
    final Set<Bytes32> hotRoots = rootsOf(Set.of(39, 33, 27));

    final StateDiffPruneReport report =
        dag.drain(dao, dao::hotUpdater, roots.get(20), hotRoots, __ -> {});

    final Set<Integer> kept = union(range(16, 20), range(35, 39));
    kept.addAll(Set.of(0, 27, 32, 33));
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertStoredEpochs(kept);
    // Node 26 is deleted, its index entry is not
    assertThat(report).isEqualTo(new StateDiffPruneReport(39, 39 - kept.size(), 40));
    assertThat(indexEntries()).isEmpty();
    assertThat(dao.isStateDiffDraining()).isFalse();
    // The two walked chains stay unreadable below their holes; every count is exact
    assertCountsExact();
    assertThat(dag.verify(dao, NOT_CHECKED).nodesWithMissingParent())
        .containsExactlyInAnyOrder(roots.get(27), roots.get(35));
    for (final int epoch : Set.of(20, 33)) {
      assertReconstructs(epoch);
    }
  }

  @ParameterizedTest
  @EnumSource(RefsDamage.class)
  void drainReleasesExactlyTheReferencesOfANodeWhateverHappenedToItsList(final RefsDamage damage) {
    final SupernodeNodes nodes = writeSupernodeNodes();
    damageRefs(nodes, damage);
    final String listProblem =
        switch (damage) {
          case REMOVED -> "reference list missing";
          case TRUNCATED -> "reference list of 63 bytes not a whole number of hashes";
          default -> "reference list fails the checksum of its metadata";
        };

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      // The other snapshot is the anchor: the snapshot and the diff are deleted
      final StateDiffPruneReport report =
          dag.drain(dao, dao::hotUpdater, nodes.otherSnapshot(), Set.of(), __ -> {});

      assertThat(report).isEqualTo(new StateDiffPruneReport(3, 2, 0));
      assertThat(logCaptor.getErrorLogs())
          .filteredOn(log -> log.contains(nodes.diff().toHexString()))
          .singleElement()
          .satisfies(
              log -> assertThat(log).contains(listProblem).contains("rebuilt from its payload"));
    }

    assertThat(storedNodeRoots()).containsExactly(nodes.otherSnapshot());
    // Every count equals the number of stored nodes referencing its supernode
    assertDagConsistent();
    assertThat(nodeCount("deleted")).isEqualTo(2);
    assertThat(nodeCount("refs_rebuilt")).isEqualTo(1);
    assertThat(nodeCount("deleted_corrupt")).isZero();
    assertReconstructs(nodes.otherSnapshot(), nodes.secondState());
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

  /**
   * Whether the draining marker is committed when {@code updater} commits, and which of the drain's
   * changes it holds.
   */
  private String describeDrainCommit(final HotUpdater updater) {
    final List<String> changes =
        mockingDetails(updater).getInvocations().stream()
            .map(invocation -> invocation.getMethod().getName())
            .filter(
                name ->
                    Set.of(
                            "setStateDiffDraining",
                            "deleteStateDiffNode",
                            "deleteStateDiffFinalizedNodeBySlot",
                            "clearStateDiffDraining")
                        .contains(name))
            .distinct()
            .toList();
    return (dao.isStateDiffDraining() ? "marker present: " : "marker absent: ") + changes;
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

  /** Every value of {@code source}, column by column, and every variable. */
  private StoreContent storeContent(final KvStoreAccessor source) {
    final Map<KvStoreColumn<?, ?>, Map<Bytes, Bytes>> columns = new HashMap<>();
    for (final KvStoreColumn<?, ?> column : schema.getAllColumns()) {
      try (final Stream<ColumnEntry<Bytes, Bytes>> entries = source.streamRaw(column)) {
        columns.put(
            column, entries.collect(Collectors.toMap(ColumnEntry::getKey, ColumnEntry::getValue)));
      }
    }
    final Map<KvStoreVariable<?>, Bytes> variables = new HashMap<>();
    for (final KvStoreVariable<?> variable : schema.getAllVariables()) {
      source.getRaw(variable).ifPresent(value -> variables.put(variable, value));
    }
    return new StoreContent(columns, variables);
  }

  private record StoreContent(
      Map<KvStoreColumn<?, ?>, Map<Bytes, Bytes>> columns,
      Map<KvStoreVariable<?>, Bytes> variables) {}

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
  void verifyReportsANodeWithMetadataAndNoPayload() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    // The diff is the anchor; its two supernodes are also the other snapshot's
    updateDao(updater -> updater.setFinalizedCheckpoint(new Checkpoint(epoch(1), nodes.diff())));
    final Set<Bytes32> lostReferences = supernodeHashes(nodes.diff());
    deleteRaw(schema.getColumnStateDiffNodePayloads(), nodes.diff());

    final StateDiffVerificationReport report =
        dag.verify(dao, nodeRoots -> Optional.of(Set.of(nodes.diff(), nodes.otherSnapshot())));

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

  @Test
  void verifyReportsAPayloadWithoutMetadata() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes32 leftover = dataStructureUtil.randomBytes32();
    putRaw(schema.getColumnStateDiffNodePayloads(), leftover, payload(roots.get(1)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(leftover, NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA));
    assertThat(report.nodeCount()).isEqualTo(3);
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  @Test
  void verifyReportsAReferenceListWithoutMetadata() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes32 leftover = dataStructureUtil.randomBytes32();
    putRefs(leftover, dao.getStateDiffNodeRefs(roots.get(1)).orElseThrow());

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(leftover, NodeValueProblem.Kind.REFS_WITHOUT_METADATA));
    assertThat(report.nodeCount()).isEqualTo(3);
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  @Test
  void verifyReportsAReferenceListThatFailsTheChecksumOfItsMetadata() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final StateDiffNodeMeta meta = meta(roots.get(1));
    // The list matches the payload; the checksum recorded for it does not
    overwriteMeta(
        roots.get(1),
        new StateDiffNodeMeta(
            meta.stateSlot(),
            meta.stateRoot(),
            meta.level(),
            meta.parentNodeRoot(),
            meta.refsChecksum() + 1));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH));
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  @Test
  void verifyReportsAReferenceListThatMatchesItsChecksumAndDiffersFromThePayload() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    final Bytes wrongRefs = withExtraHash(roots.get(1));
    // List and checksum changed together: only a comparison with the payload finds it
    putRefs(roots.get(1), wrongRefs);
    final StateDiffNodeMeta meta = meta(roots.get(1));
    overwriteMeta(
        roots.get(1),
        new StateDiffNodeMeta(
            meta.stateSlot(),
            meta.stateRoot(),
            meta.level(),
            meta.parentNodeRoot(),
            StateDiffNodeRefs.checksum(wrongRefs)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
    // Counted from the payloads, not from the list
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.missingSupernodes()).isEmpty();
    assertThat(report.anchorReconstructionOk()).isTrue();
  }

  @Test
  void verifyReportsAReferenceListThatFailsItsChecksumAndDiffersFromThePayloadUnderBothKinds() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    putRefs(roots.get(1), withExtraHash(roots.get(1)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report,
        new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH),
        new NodeValueProblem(roots.get(1), NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
    assertThat(report.refCountMismatches()).isEmpty();
  }

  @Test
  void verifyReportsAnIndexEntryThatNamesNoNode() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    indexEveryNode();
    final Bytes32 unknownRoot = dataStructureUtil.randomBytes32();
    final UInt64 slot = meta(roots.get(2)).stateSlot().plus(1);
    updateDao(updater -> updater.putStateDiffFinalizedNodeBySlot(slot, unknownRoot));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.indexProblems())
        .containsExactly(new IndexProblem(slot, unknownRoot, IndexProblem.Kind.NO_NODE));
    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.hasProblems()).isTrue();
  }

  @Test
  void verifyReportsAnIndexEntryWhoseSlotIsNotTheStateSlotOfItsNode() {
    buildChain(3);
    writeEpochs(0, 2);
    setFinalizedCheckpoint(2);
    indexEveryNode();
    final UInt64 wrongSlot = meta(roots.get(1)).stateSlot().plus(1);
    updateDao(updater -> updater.putStateDiffFinalizedNodeBySlot(wrongSlot, roots.get(1)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertThat(report.indexProblems())
        .containsExactly(
            new IndexProblem(wrongSlot, roots.get(1), IndexProblem.Kind.SLOT_MISMATCH));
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
    writeEpochs(0, 20);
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
    // The anchor of the second loses its parent, the only node above which is the anchor: the
    // finalization repairs the anchor
    update(tx -> tx.deleteNodes(List.of(roots.get(19))));
    retainHistory(20, List.copyOf(range(11, 20)), List.of());
    assertThat(nodeCount("anchor_repaired")).isEqualTo(1);
    setFinalizedCheckpoint(20);
    final Map<UInt64, Bytes32> index = indexEntries();
    // Every finalized root with a node, node 19 deleted
    assertThat(index).hasSize(19);
    final Set<Bytes32> seeds = new HashSet<>(index.values());
    seeds.add(roots.get(20));

    final StateDiffVerificationReport report = dag.verify(dao, nodeRoots -> Optional.of(seeds));

    assertThat(report.hasProblems()).describedAs("%s", report).isFalse();
    assertThat(report.nodeValueProblems()).isEmpty();
    assertThat(report.indexProblems()).isEmpty();
    assertThat(report.draining()).isFalse();
    assertThat(report.unretainedNodes()).isEqualTo(Optional.of(List.of()));
    assertThat(report.nodeCount()).isEqualTo(20).isEqualTo(storedNodeCount());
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
    assertThat(nodeCount("anchor_repaired")).isZero();
    assertThat(meta(root).parentNodeRoot()).isEqualTo(nodes.snapshot());
    assertThat(indexEntries()).containsExactly(entry(meta(root).stateSlot(), root));
    assertValuesOfANewNode(root, anchorState, leftover);
    assertReconstructs(root, anchorState);
    assertOnlyCountsOneAboveTheRecount(leftoverReferences);
  }

  /**
   * Asserts that the three stored values of {@code root} are those of a node of {@code state}
   * written over {@code leftover}, the values a lost metadata left: none of them is the leftover's,
   * the list is the canonical list of the payload and matches the checksum of the metadata.
   */
  private void assertValuesOfANewNode(
      final Bytes32 root, final BeaconState state, final List<Optional<Bytes>> leftover) {
    final List<Optional<Bytes>> values = storedValues(root);
    assertThat(values).allSatisfy(value -> assertThat(value).isPresent());
    assertThat(values.get(1)).isNotEqualTo(leftover.get(1));
    assertThat(values.get(2)).isNotEqualTo(leftover.get(2));
    final StateDiffNodeMeta meta = meta(root);
    assertThat(meta.stateRoot()).isEqualTo(state.hashTreeRoot());
    final Bytes refs = values.get(2).orElseThrow();
    assertThat(refs).isEqualTo(payloadRefs(root));
    assertThat(StateDiffNodeRefs.checksum(refs)).isEqualTo(meta.refsChecksum());
  }

  /**
   * Asserts with {@link StateDiffDag#verify} that no stored supernode count is below its recount,
   * and that the counts above it are exactly those of {@code leftoverReferences}, each by one: the
   * supernodes of a list a lost metadata left, or of a node deleted without releasing them, each by
   * the one reference that leaked. The store has no other problem.
   */
  private void assertOnlyCountsOneAboveTheRecount(final Set<Bytes32> leftoverReferences) {
    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.refCountMismatches())
        .describedAs("%s", report)
        .extracting(StateDiffVerificationReport.RefCountMismatch::hash)
        .containsExactlyInAnyOrderElementsOf(leftoverReferences);
    assertThat(report.refCountMismatches())
        .allSatisfy(
            mismatch ->
                assertThat(mismatch.storedCount())
                    .contains(UInt64.valueOf(mismatch.referencingNodes() + 1)));
    assertNoProblemBesideRefCountMismatches(report);
  }

  /**
   * Asserts that {@code report} has no problem, its reference count mismatches and draining marker
   * aside.
   */
  private static void assertNoProblemBesideRefCountMismatches(
      final StateDiffVerificationReport report) {
    assertThat(
            List.of(
                report.missingSupernodes(),
                report.unreferencedSupernodes(),
                report.supernodeHashMismatches(),
                report.nodesWithMissingParent(),
                report.corruptNodes(),
                report.nodeValueProblems(),
                report.indexProblems()))
        .describedAs("%s", report)
        .allSatisfy(problems -> assertThat(problems).isEmpty());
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
  void verifyReportsAListOfThePayloadsHashesOutOfOrderAsDifferingFromThePayload() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final List<Bytes32> hashes =
        StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow());
    assertThat(hashes).hasSize(2);

    assertListMatchingItsChecksumDiffersFromThePayload(
        nodes.diff(), Bytes.concatenate(hashes.get(1), hashes.get(0)));
  }

  @Test
  void verifyReportsAListWithARepeatedHashAsDifferingFromThePayload() {
    final SupernodeNodes nodes = writeSupernodeNodes();
    final List<Bytes32> hashes =
        StateDiffNodeRefs.hashes(dao.getStateDiffNodeRefs(nodes.diff()).orElseThrow());
    assertThat(hashes).hasSize(2);

    assertListMatchingItsChecksumDiffersFromThePayload(
        nodes.diff(), Bytes.concatenate(hashes.get(0), hashes.get(0), hashes.get(1)));
  }

  /**
   * Replaces the reference list of {@code root} with {@code refs}, which holds the same hashes as
   * the payload, and the checksum of its metadata with that of {@code refs}; checks that verify
   * reports the list as differing from the payload, and nothing else of the node.
   */
  private void assertListMatchingItsChecksumDiffersFromThePayload(
      final Bytes32 root, final Bytes refs) {
    assertThat(new HashSet<>(StateDiffNodeRefs.hashes(refs)))
        .isEqualTo(new HashSet<>(StateDiffNodeRefs.hashes(payloadRefs(root))));
    putRefs(root, refs);
    final StateDiffNodeMeta meta = meta(root);
    overwriteMeta(
        root,
        new StateDiffNodeMeta(
            meta.stateSlot(),
            meta.stateRoot(),
            meta.level(),
            meta.parentNodeRoot(),
            StateDiffNodeRefs.checksum(refs)));

    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);

    assertOnlyNodeValueProblems(
        report, new NodeValueProblem(root, NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
    assertThat(report.refCountMismatches()).isEmpty();
    assertThat(report.corruptNodes()).isEmpty();
  }

  /** The canonical reference list of the payload of {@code root}. */
  private Bytes payloadRefs(final Bytes32 root) {
    return StateDiffNodeRefs.ofPayload(payload(root));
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
   * supernode content, parent pointers, the three values of every node, the slot index and the
   * draining marker. Its anchor reconstruction is not asserted: most tests store no finalized
   * checkpoint.
   */
  private void assertDagConsistent() {
    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.refCountMismatches()).describedAs("%s", report).isEmpty();
    assertNoProblemBesideRefCountMismatches(report);
    assertThat(report.draining()).describedAs("%s", report).isFalse();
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

  /**
   * Moves the anchor to {@code anchorEpoch} in prune mode, the roots of {@code hotEpochs} staying
   * hot, then checks that the anchor's chain is stored and the DAG consistent.
   */
  private void retain(final int anchorEpoch, final Set<Integer> hotEpochs) {
    finalizeAnchor(anchorEpoch, FinalizedRetention.anchorAndHotChains(rootsOf(hotEpochs)));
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

  private void finalizeAnchor(final int anchorEpoch, final FinalizedRetention retention) {
    update(
        tx ->
            tx.onAnchorFinalized(
                roots.get(anchorEpoch),
                states.get(anchorEpoch),
                epoch(anchorEpoch),
                ancestorsBefore(anchorEpoch),
                retention));
    for (final Bytes32 root : dag.reconstructionChain(dao, roots.get(anchorEpoch))) {
      assertThat(isStored(root)).isTrue();
    }
    assertDagConsistent();
  }

  /** The epochs of the chain above {@code epoch}, whose nodes stay hot. */
  private Set<Integer> hotAbove(final int epoch) {
    return range(epoch + 1, roots.size() - 1);
  }

  private Set<Bytes32> rootsOf(final Set<Integer> epochs) {
    return epochs.stream().map(roots::get).collect(Collectors.toSet());
  }

  /** The roots of the stored nodes, those with metadata. */
  private Set<Bytes32> storedNodeRoots() {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      return nodes.map(ColumnEntry::getKey).collect(Collectors.toSet());
    }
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

  private void assertStoredEpochs(final Set<Integer> expected) {
    final Set<Integer> stored = new HashSet<>();
    for (int epoch = 0; epoch < roots.size(); epoch++) {
      if (isStored(roots.get(epoch))) {
        stored.add(epoch);
      }
    }
    assertThat(stored).isEqualTo(expected);
  }

  private static <T> Set<T> union(final Set<T> a, final Set<T> b) {
    final Set<T> result = new HashSet<>(a);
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

  /** Removes the reference count of the supernode {@code hash} alone, leaving its bytes. */
  private void deleteRefCount(final Bytes32 hash) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.delete(schema.getColumnStateSupernodeRefCounts(), hash);
      transaction.commit();
    }
  }

  /** Runs {@link #update} and returns the errors it logged. */
  private List<String> errorsOf(final Consumer<StateDiffDagTransaction> action) {
    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffDagTransaction.class)) {
      update(action);
      return logCaptor.getErrorLogs();
    }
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
