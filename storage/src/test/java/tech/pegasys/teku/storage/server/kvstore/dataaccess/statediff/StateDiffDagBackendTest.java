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
import static org.assertj.core.api.Assumptions.assumeThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.DatabaseVersion;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.KvStoreConfiguration;
import tech.pegasys.teku.storage.server.kvstore.MockKvStoreInstance;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedStateSnapshotStorageLogic;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;
import tech.pegasys.teku.storage.server.leveldb.LevelDbInstanceFactory;
import tech.pegasys.teku.storage.server.rocksdb.RocksDbInstanceFactory;

/** State diff DAG behaviour that depends on how a key-value store keeps a value. */
class StateDiffDagBackendTest {

  private final Spec spec = TestSpecFactory.createMinimalElectra();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();

  @TempDir Path databaseDir;

  private KvStoreAccessor db;
  private KvStoreCombinedDao dao;

  /** The key-value stores the state diff columns can be kept in. */
  enum Backend {
    IN_MEMORY,
    ROCKSDB,
    ROCKSDB_WITH_BLOB_FILES,
    LEVELDB
  }

  @AfterEach
  void tearDown() throws Exception {
    if (db != null) {
      db.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Backend.class)
  void nodeWithAnEmptyReferenceListIsDeletedInALaterTransaction(final Backend backend)
      throws Exception {
    open(backend);
    final BeaconState genesis =
        ChainBuilder.create(spec, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, 32))
            .generateGenesis()
            .getState();
    final BeaconState next = withChangedValidator(processToEpoch(genesis, 1));
    final Bytes32 snapshotRoot = dataStructureUtil.randomBytes32();
    final Bytes32 emptyListRoot = dataStructureUtil.randomBytes32();
    final StateDiffDag dag = new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
    update(
        dag, tx -> tx.writeNode(snapshotRoot, genesis, UInt64.ZERO, UInt64.ZERO, List.of(), true));
    // A changed validator is patched inline: the diff references no supernode
    update(
        dag,
        tx ->
            tx.writeNode(
                emptyListRoot, next, UInt64.ONE, UInt64.ONE, List.of(snapshotRoot), false));
    final Optional<Bytes> snapshotRefs = dao.getStateDiffNodeRefs(snapshotRoot);
    // Read back from the files, not from what the writing instance still holds
    reopen(backend);

    assertThat(TreeDiffCodec.deserialize(dao.getStateDiffNodePayload(emptyListRoot).orElseThrow()))
        .satisfies(diff -> assertThat(diff.supernodes()).isEmpty());
    assertThat(dao.getStateDiffNodeRefs(emptyListRoot)).contains(Bytes.EMPTY);

    // The empty list is present and matches the checksum, so the delete rule accepts it
    final StateDiffDag reopened =
        new StateDiffDag(spec, StateDiffDag.DEFAULT_LEVELS, metricsSystem);
    update(reopened, tx -> tx.deleteNodes(List.of(emptyListRoot)));

    assertThat(dao.getStateDiffNodeMeta(emptyListRoot)).isEmpty();
    assertThat(dao.getStateDiffNodePayload(emptyListRoot)).isEmpty();
    assertThat(dao.getStateDiffNodeRefs(emptyListRoot)).isEmpty();
    assertThat(dao.getStateDiffNodeRefs(snapshotRoot)).isEqualTo(snapshotRefs);
    assertThat(
            metricsSystem.getLabelledCounterValue(
                TekuMetricCategory.STORAGE, "state_diff_nodes_total", "deleted"))
        .isEqualTo(1);
    assertThat(reopened.reconstruct(dao, snapshotRoot).orElseThrow()).isEqualTo(genesis);
  }

  private void open(final Backend backend) {
    final KvStoreConfiguration configuration =
        KvStoreConfiguration.v6SingleDefaults().withDatabaseDir(databaseDir);
    db =
        switch (backend) {
          case IN_MEMORY ->
              MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
          case ROCKSDB -> openRocksDb(configuration);
          case ROCKSDB_WITH_BLOB_FILES -> openRocksDb(configuration.withBlobDbEnabled(true));
          case LEVELDB -> {
            assumeThat(DatabaseVersion.tryLoadLeveldbNativeLibrary())
                .describedAs("LevelDB is supported on this platform")
                .isTrue();
            yield LevelDbInstanceFactory.create(
                new StubMetricsSystem(),
                TekuMetricCategory.STORAGE,
                configuration,
                schema.getAllColumns(),
                List.of(),
                schema.getAllVariables(),
                List.of());
          }
        };
    dao =
        new CombinedKvStoreDao<>(
            db, schema, new V4FinalizedStateSnapshotStorageLogic<>(1), new StubMetricsSystem());
  }

  private KvStoreAccessor openRocksDb(final KvStoreConfiguration configuration) {
    assumeThat(DatabaseVersion.tryLoadRocksdbLibrary())
        .describedAs("RocksDB is supported on this platform")
        .isTrue();
    return RocksDbInstanceFactory.create(
        new StubMetricsSystem(),
        TekuMetricCategory.STORAGE,
        configuration,
        schema.getAllColumns(),
        List.of(),
        schema.getAllVariables(),
        List.of());
  }

  /** Closes and opens again a store kept in files; the in-memory store stays as it is. */
  private void reopen(final Backend backend) throws Exception {
    if (backend == Backend.IN_MEMORY) {
      return;
    }
    db.close();
    db = null;
    open(backend);
  }

  private void update(final StateDiffDag dag, final Consumer<StateDiffDagTransaction> action) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      final StateDiffDagTransaction transaction = dag.begin(dao, updater);
      action.accept(transaction);
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }
  }

  private BeaconState processToEpoch(final BeaconState state, final int epoch) {
    try {
      return spec.processSlots(state, spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    } catch (final SlotProcessingException | EpochProcessingException e) {
      throw new IllegalStateException(e);
    }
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
}
