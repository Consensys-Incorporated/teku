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
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor.KvStoreTransaction;
import tech.pegasys.teku.storage.server.kvstore.MockKvStoreInstance;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedStateSnapshotStorageLogic;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreVariable;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;

/**
 * The fixture of the state diff DAG tests: a store, a DAG over it and a chain of states, with the
 * helpers its test classes share.
 */
abstract class AbstractStateDiffDagTest {

  static final int VALIDATOR_COUNT = 32;

  /** Leaves the retention check out, for the tests of the other checks. */
  static final Supplier<Optional<Set<Bytes32>>> NOT_CHECKED = Optional::empty;

  Spec spec = TestSpecFactory.createMinimalElectra();
  DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);

  /** The store under {@link #dao}, for damage to a single value of a node. */
  KvStoreAccessor db = createDb(schema);

  KvStoreCombinedDao dao = createDao(db, schema);
  final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  StateDiffDag dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);

  final List<BeaconState> states = new ArrayList<>();
  final List<Bytes32> roots = new ArrayList<>();

  /** Every label of the node and supernode counters, with its value. */
  Map<String, Long> nodeAndSupernodeMetrics() {
    final Map<String, Long> values = new HashMap<>();
    for (final String state : List.of("written", "deleted", "anchor_created_late")) {
      values.put("nodes " + state, nodeCount(state));
    }
    for (final String op : List.of("inserted", "incremented", "deleted")) {
      values.put("supernodes " + op, supernodeOps(op));
    }
    return values;
  }

  /** The keys whose values were read from {@code column} of {@code db} by key, one per read. */
  static List<Object> valueReads(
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

  /** The number of streams opened over {@code column} of {@code db}. */
  static long streams(final KvStoreAccessor db, final KvStoreColumn<?, ?> column) {
    return mockingDetails(db).getInvocations().stream()
        .filter(
            invocation ->
                invocation.getMethod().getName().equals("stream")
                    && invocation.getArguments().length == 1
                    && invocation.getArgument(0).equals(column))
        .count();
  }

  /** Every value of {@code source}, column by column, and every variable. */
  StoreContent storeContent(final KvStoreAccessor source) {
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

  record StoreContent(
      Map<KvStoreColumn<?, ?>, Map<Bytes, Bytes>> columns,
      Map<KvStoreVariable<?>, Bytes> variables) {}

  /**
   * Asserts that the three stored values of {@code root} are those of a node of {@code state}
   * written over {@code leftover}, the values a lost metadata left: none of them is the leftover's,
   * the list is the canonical list of the payload and matches the checksum of the metadata.
   */
  void assertValuesOfANewNode(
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
  void assertOnlyCountsOneAboveTheRecount(final Set<Bytes32> leftoverReferences) {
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
  static void assertNoProblemBesideRefCountMismatches(final StateDiffVerificationReport report) {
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

  /** The canonical reference list of the payload of {@code root}. */
  Bytes payloadRefs(final Bytes32 root) {
    return TestTreeDiffs.refsOfPayload(payload(root));
  }

  /**
   * Replaces the store, and the DAO over it, by an empty store of the current spec, spied when
   * {@code spied}, for the tests that count its reads.
   */
  void useEmptyDb(final boolean spied) {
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
  void assertDagConsistent() {
    final StateDiffVerificationReport report = dag.verify(dao, NOT_CHECKED);
    assertThat(report.refCountMismatches()).describedAs("%s", report).isEmpty();
    assertNoProblemBesideRefCountMismatches(report);
    assertThat(report.draining()).describedAs("%s", report).isFalse();
  }

  void setFinalizedCheckpoint(final int epoch) {
    updateDao(
        updater -> updater.setFinalizedCheckpoint(new Checkpoint(epoch(epoch), roots.get(epoch))));
  }

  static KvStoreAccessor createDb(final V6SchemaCombinedSnapshot schema) {
    return MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
  }

  static KvStoreCombinedDao createDao(
      final KvStoreAccessor db, final V6SchemaCombinedSnapshot schema) {
    return new CombinedKvStoreDao<>(
        db, schema, new V4FinalizedStateSnapshotStorageLogic<>(1), new StubMetricsSystem());
  }

  /**
   * Builds the checkpoint states of epochs {@code 0..count-1} by processing slots from a genesis
   * state. A random state cannot be used: its random slashings overflow epoch processing.
   */
  void buildChain(final int count) {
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

  BeaconState processToEpoch(final BeaconState state, final int epoch) {
    return processToSlot(state, spec.computeStartSlotAtEpoch(epoch(epoch)));
  }

  BeaconState processToSlot(final BeaconState state, final UInt64 slot) {
    try {
      return spec.processSlots(state, slot);
    } catch (final SlotProcessingException | EpochProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Writes the nodes of epochs {@code from..to}, one transaction per epoch. */
  void writeEpochs(final int from, final int to) {
    for (int epoch = from; epoch <= to; epoch++) {
      final int e = epoch;
      update(
          tx ->
              tx.writeNode(
                  roots.get(e), states.get(e), epoch(e), epoch(e), ancestorsBefore(e), false));
    }
  }

  /** Checkpoint roots of the epochs before {@code epoch}, nearest first. */
  List<Bytes32> ancestorsBefore(final int epoch) {
    final List<Bytes32> ancestors = new ArrayList<>();
    for (int i = epoch - 1; i >= 0; i--) {
      ancestors.add(roots.get(i));
    }
    return ancestors;
  }

  static List<Bytes32> prepend(final Bytes32 root, final List<Bytes32> roots) {
    final List<Bytes32> result = new ArrayList<>();
    result.add(root);
    result.addAll(roots);
    return result;
  }

  /**
   * Moves the anchor to {@code anchorEpoch} in prune mode, the roots of {@code hotEpochs} staying
   * hot, then checks that the anchor's chain is stored and the DAG consistent.
   */
  void retain(final int anchorEpoch, final Set<Integer> hotEpochs) {
    finalizeAnchor(anchorEpoch, FinalizedRetention.anchorAndHotChains(rootsOf(hotEpochs)));
  }

  void finalizeAnchor(final int anchorEpoch, final FinalizedRetention retention) {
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
  Set<Integer> hotAbove(final int epoch) {
    return range(epoch + 1, roots.size() - 1);
  }

  Set<Bytes32> rootsOf(final Set<Integer> epochs) {
    return epochs.stream().map(roots::get).collect(Collectors.toSet());
  }

  /** The roots of the stored nodes, those with metadata. */
  Set<Bytes32> storedNodeRoots() {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      return nodes.map(ColumnEntry::getKey).collect(Collectors.toSet());
    }
  }

  void assertStoredEpochs(final Set<Integer> expected) {
    final Set<Integer> stored = new HashSet<>();
    for (int epoch = 0; epoch < roots.size(); epoch++) {
      if (isStored(roots.get(epoch))) {
        stored.add(epoch);
      }
    }
    assertThat(stored).isEqualTo(expected);
  }

  static Set<Integer> range(final int from, final int to) {
    return IntStream.rangeClosed(from, to).boxed().collect(Collectors.toCollection(HashSet::new));
  }

  void update(final Consumer<StateDiffDagTransaction> action) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      action.accept(transaction);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
  }

  void updateDao(final Consumer<HotUpdater> action) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      action.accept(updater);
      updater.commit();
    }
  }

  /**
   * Writes nodes that reference supernodes, of states with 600 validators, so with three validator
   * supernodes each: a snapshot of a first state; a diff, against it, of a second state that
   * changes the validators of the last two supernodes, which references the two new supernodes; a
   * snapshot of the second state, which references the first supernode of the first state and the
   * two of the diff. The diff and the other snapshot share some supernodes, not all.
   */
  SupernodeNodes writeSupernodeNodes() {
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
  record SupernodeNodes(
      Bytes32 snapshot,
      Bytes32 diff,
      Bytes32 otherSnapshot,
      BeaconState firstState,
      BeaconState secondState) {}

  /** The supernode the other snapshot of {@code nodes} references and the diff does not. */
  Bytes32 onlyInOtherSnapshot(final SupernodeNodes nodes) {
    final Set<Bytes32> hashes = new HashSet<>(supernodeHashes(nodes.otherSnapshot()));
    hashes.removeAll(supernodeHashes(nodes.diff()));
    assertThat(hashes).hasSize(1);
    return hashes.iterator().next();
  }

  /**
   * {@code state} with {@code count} validators: validator {@code i} is a copy of validator {@code
   * i} modulo the validators of {@code state}, with the effective balance {@code
   * effectiveBalance(i)}.
   */
  static BeaconState withValidators(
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

  /** Replaces the payload of {@code root} alone with {@code payload}, which may be any bytes. */
  void overwritePayload(final Bytes32 root, final Bytes payload) {
    putRaw(schema.getColumnStateDiffNodePayloads(), root, payload);
  }

  /** Replaces the metadata of {@code root} alone with {@code meta}. */
  void overwriteMeta(final Bytes32 root, final StateDiffNodeMeta meta) {
    putRaw(schema.getColumnStateDiffNodeMeta(), root, StateDiffNodeMetaCodec.encode(meta));
  }

  /**
   * Replaces the metadata of {@code root} alone with a copy of an unknown version: it cannot be
   * decoded, the payload and the reference list are intact.
   */
  void corruptMeta(final Bytes32 root) {
    final MutableBytes corrupt = dao.getStateDiffNodeMeta(root).orElseThrow().mutableCopy();
    corrupt.set(0, (byte) 0xFF);
    putRaw(schema.getColumnStateDiffNodeMeta(), root, corrupt);
  }

  /** Removes one value of the node of {@code root} from the store, leaving the other two. */
  void deleteRaw(final KvStoreColumn<Bytes32, Bytes> column, final Bytes32 root) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.delete(column, root);
      transaction.commit();
    }
  }

  /** Writes one value of the node of {@code root} to the store, past the DAO. */
  void putRaw(final KvStoreColumn<Bytes32, Bytes> column, final Bytes32 root, final Bytes value) {
    try (final KvStoreTransaction transaction = db.startTransaction()) {
      transaction.put(column, root, value);
      transaction.commit();
    }
  }

  StateDiffNodeMeta meta(final Bytes32 root) {
    return StateDiffNodeMetaCodec.decode(dao.getStateDiffNodeMeta(root).orElseThrow());
  }

  Bytes payload(final Bytes32 root) {
    return dao.getStateDiffNodePayload(root).orElseThrow();
  }

  /** The three stored values of the node of {@code root}, each empty when absent. */
  List<Optional<Bytes>> storedValues(final Bytes32 root) {
    return List.of(
        dao.getStateDiffNodeMeta(root),
        dao.getStateDiffNodePayload(root),
        dao.getStateDiffNodeRefs(root));
  }

  /** Whether {@code root} has a node, checking that its three values are stored or not together. */
  boolean isStored(final Bytes32 root) {
    final List<Optional<Bytes>> values = storedValues(root);
    final boolean stored = values.getFirst().isPresent();
    assertThat(values)
        .describedAs("values of node %s", root)
        .allSatisfy(value -> assertThat(value.isPresent()).isEqualTo(stored));
    return stored;
  }

  Set<Bytes32> supernodeHashes(final Bytes32 root) {
    return TreeDiffCodec.deserialize(payload(root)).supernodes().stream()
        .map(SupernodeEntry::hash)
        .collect(Collectors.toSet());
  }

  static BeaconState withChangedValidator(final BeaconState state) {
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

  static Set<Bytes32> supernodeHashes(
      final StateDiffDagTransaction transaction, final Bytes32 root) {
    return TreeDiffCodec.deserialize(transaction.reader().getPayload(root).orElseThrow())
        .supernodes()
        .stream()
        .map(SupernodeEntry::hash)
        .collect(Collectors.toCollection(HashSet::new));
  }

  void assertReconstructs(final int epoch) {
    assertReconstructs(roots.get(epoch), states.get(epoch));
  }

  /**
   * Reconstructs {@code root} from its whole chain, as after a restart, and through the base cache
   * of {@link #dag}, from the nearest cached node of the chain.
   */
  void assertReconstructs(final Bytes32 root, final BeaconState expected) {
    for (final StateDiffDag reader : List.of(uncachedDag(), dag)) {
      final BeaconState reconstructed = reader.reconstruct(dao, root).orElseThrow();
      assertThat(reconstructed.hashTreeRoot()).isEqualTo(expected.hashTreeRoot());
      assertThat(reconstructed).isEqualTo(expected);
    }
  }

  /** A DAG over the same database with nothing cached, as after a restart. */
  StateDiffDag uncachedDag() {
    return new StateDiffDag(spec, dag.levels(), metricsSystem);
  }

  static UInt64 epoch(final int epoch) {
    return UInt64.valueOf(epoch);
  }

  long baseCache(final StubMetricsSystem metrics, final String result) {
    return metrics.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_base_cache_total", result);
  }

  long verificationFailures() {
    return metricsSystem.getCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_verification_failures_total");
  }

  long nodeCount(final String state) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_nodes_total", state);
  }

  long snapshots(final String reason) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_diff_snapshots_total", reason);
  }

  long supernodeOps(final String op) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.STORAGE, "state_supernodes_total", op);
  }
}
