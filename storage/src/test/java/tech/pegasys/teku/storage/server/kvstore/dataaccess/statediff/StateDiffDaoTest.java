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

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.KvStoreAccessor;
import tech.pegasys.teku.storage.server.kvstore.MockKvStoreInstance;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.CombinedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDaoAdapter;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4FinalizedStateSnapshotStorageLogic;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.V4HotKvStoreDao;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreVariable;
import tech.pegasys.teku.storage.server.kvstore.schema.SchemaFinalizedSnapshotStateAdapter;
import tech.pegasys.teku.storage.server.kvstore.schema.SchemaHotAdapter;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;

class StateDiffDaoTest {

  private final Spec spec = TestSpecFactory.createMinimalElectra();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);
  private final KvStoreAccessor db =
      MockKvStoreInstance.createEmpty(schema.getAllColumns(), schema.getAllVariables());
  private final KvStoreCombinedDao dao =
      new CombinedKvStoreDao<>(
          db, schema, new V4FinalizedStateSnapshotStorageLogic<>(1), new NoOpMetricsSystem());

  @Test
  void putAndGetNode() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes record = dataStructureUtil.randomBytes(200);

    update(dao, updater -> updater.putStateDiffNode(blockRoot, record));

    assertThat(dao.getStateDiffNode(blockRoot)).contains(record);
    assertThat(dao.getStateDiffNode(dataStructureUtil.randomBytes32())).isEmpty();
  }

  @Test
  void deleteNode() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 otherRoot = dataStructureUtil.randomBytes32();
    update(
        dao,
        updater -> {
          updater.putStateDiffNode(blockRoot, dataStructureUtil.randomBytes(10));
          updater.putStateDiffNode(otherRoot, dataStructureUtil.randomBytes(10));
        });

    update(dao, updater -> updater.deleteStateDiffNode(blockRoot));

    assertThat(dao.getStateDiffNode(blockRoot)).isEmpty();
    assertThat(dao.getStateDiffNode(otherRoot)).isPresent();
  }

  @Test
  void putNodeWritesThreeValuesAndDeleteRemovesThem() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 otherRoot = dataStructureUtil.randomBytes32();
    final Bytes meta = dataStructureUtil.randomBytes(78);
    final Bytes payload = dataStructureUtil.randomBytes(200);
    final Bytes refs = dataStructureUtil.randomBytes(64);
    final Bytes otherMeta = dataStructureUtil.randomBytes(78);
    final Bytes otherPayload = dataStructureUtil.randomBytes(100);
    final Bytes otherRefs = dataStructureUtil.randomBytes(32);

    update(
        dao,
        updater -> {
          updater.putStateDiffNode(blockRoot, meta, payload, refs);
          updater.putStateDiffNode(otherRoot, otherMeta, otherPayload, otherRefs);
        });

    assertThat(dao.getStateDiffNodeMeta(blockRoot)).contains(meta);
    assertThat(dao.getStateDiffNodePayload(blockRoot)).contains(payload);
    assertThat(dao.getStateDiffNodeRefs(blockRoot)).contains(refs);
    try (final Stream<ColumnEntry<Bytes32, Bytes>> metas = dao.streamStateDiffNodeMeta()) {
      assertThat(metas)
          .containsExactlyInAnyOrder(
              ColumnEntry.create(blockRoot, meta), ColumnEntry.create(otherRoot, otherMeta));
    }
    try (final Stream<Bytes32> payloadRoots = dao.streamStateDiffNodePayloadRoots()) {
      assertThat(payloadRoots).containsExactlyInAnyOrder(blockRoot, otherRoot);
    }
    try (final Stream<ColumnEntry<Bytes32, Bytes>> refLists = dao.streamStateDiffNodeRefs()) {
      assertThat(refLists)
          .containsExactlyInAnyOrder(
              ColumnEntry.create(blockRoot, refs), ColumnEntry.create(otherRoot, otherRefs));
    }

    update(dao, updater -> updater.deleteStateDiffNode(blockRoot));

    assertThat(dao.getStateDiffNodeMeta(blockRoot)).isEmpty();
    assertThat(dao.getStateDiffNodePayload(blockRoot)).isEmpty();
    assertThat(dao.getStateDiffNodeRefs(blockRoot)).isEmpty();
    assertThat(dao.getStateDiffNodeMeta(otherRoot)).contains(otherMeta);
    assertThat(dao.getStateDiffNodePayload(otherRoot)).contains(otherPayload);
    assertThat(dao.getStateDiffNodeRefs(otherRoot)).contains(otherRefs);
  }

  @Test
  void emptyReferenceListIsStoredAsPresent() {
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();

    update(
        dao,
        updater ->
            updater.putStateDiffNode(
                blockRoot,
                dataStructureUtil.randomBytes(78),
                dataStructureUtil.randomBytes(200),
                Bytes.EMPTY));

    assertThat(dao.getStateDiffNodeRefs(blockRoot)).contains(Bytes.EMPTY);
  }

  @Test
  void finalizedNodesBySlotFloorAndFirst() {
    final UInt64 slot64 = UInt64.valueOf(64);
    final UInt64 slot96 = UInt64.valueOf(96);
    final Bytes32 root64 = dataStructureUtil.randomBytes32();
    final Bytes32 root96 = dataStructureUtil.randomBytes32();
    update(
        dao,
        updater -> {
          updater.putStateDiffFinalizedNodeBySlot(slot64, root64);
          updater.putStateDiffFinalizedNodeBySlot(slot96, root96);
        });
    final ColumnEntry<UInt64, Bytes32> entry64 = ColumnEntry.create(slot64, root64);
    final ColumnEntry<UInt64, Bytes32> entry96 = ColumnEntry.create(slot96, root96);

    assertThat(dao.getStateDiffFinalizedNodeAtOrBefore(UInt64.valueOf(63))).isEmpty();
    assertThat(dao.getStateDiffFinalizedNodeAtOrBefore(slot64)).contains(entry64);
    assertThat(dao.getStateDiffFinalizedNodeAtOrBefore(UInt64.valueOf(95))).contains(entry64);
    assertThat(dao.getStateDiffFinalizedNodeAtOrBefore(UInt64.valueOf(200))).contains(entry96);
    assertThat(dao.getEarliestStateDiffFinalizedNode()).contains(entry64);
    try (final Stream<ColumnEntry<UInt64, Bytes32>> entries =
        dao.streamStateDiffFinalizedNodesBySlot()) {
      assertThat(entries).containsExactly(entry64, entry96);
    }

    update(dao, updater -> updater.deleteStateDiffFinalizedNodeBySlot(slot64));

    assertThat(dao.getEarliestStateDiffFinalizedNode()).contains(entry96);
    assertThat(dao.getStateDiffFinalizedNodeAtOrBefore(UInt64.valueOf(95))).isEmpty();
  }

  @Test
  void drainingMarkerRoundTrip() {
    assertThat(dao.isStateDiffDraining()).isFalse();

    update(dao, HotUpdater::setStateDiffDraining);

    assertThat(dao.isStateDiffDraining()).isTrue();
    assertThat(db.get(schema.getVariableStateDiffDraining())).contains(Bytes.of(1));

    update(dao, HotUpdater::clearStateDiffDraining);

    assertThat(dao.isStateDiffDraining()).isFalse();
  }

  @Test
  void putAndGetSupernode() {
    final Bytes32 hash = dataStructureUtil.randomBytes32();
    final Bytes ssz = dataStructureUtil.randomBytes(512);

    update(dao, updater -> updater.putStateSupernode(hash, ssz));

    assertThat(dao.getStateSupernode(hash)).contains(ssz);
    assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
    assertThat(dao.getStateSupernode(dataStructureUtil.randomBytes32())).isEmpty();
  }

  @Test
  void refCountRoundTrip() {
    final Bytes32 hash = dataStructureUtil.randomBytes32();
    final Bytes ssz = dataStructureUtil.randomBytes(512);
    update(
        dao,
        updater -> {
          updater.putStateSupernode(hash, ssz);
          updater.setStateSupernodeRefCount(hash, UInt64.valueOf(2));
        });
    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(2));

    update(dao, updater -> updater.setStateSupernodeRefCount(hash, UInt64.valueOf(7)));

    assertThat(dao.getStateSupernodeRefCount(hash)).contains(UInt64.valueOf(7));
    assertThat(dao.getStateSupernode(hash)).contains(ssz);
  }

  @Test
  void refCountsBatchRead() {
    final Bytes32 hashA = dataStructureUtil.randomBytes32();
    final Bytes32 hashB = dataStructureUtil.randomBytes32();
    final Bytes32 missing = dataStructureUtil.randomBytes32();
    update(
        dao,
        updater -> {
          updater.setStateSupernodeRefCount(hashA, UInt64.valueOf(2));
          updater.setStateSupernodeRefCount(hashB, UInt64.valueOf(5));
        });

    assertThat(dao.getStateSupernodeRefCounts(List.of(hashA, missing, hashB)))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(hashA, UInt64.valueOf(2), hashB, UInt64.valueOf(5)));
    assertThat(dao.getStateSupernodeRefCounts(List.of())).isEmpty();
  }

  @Test
  void supernodesBatchRead() {
    final Bytes32 hashA = dataStructureUtil.randomBytes32();
    final Bytes32 hashB = dataStructureUtil.randomBytes32();
    final Bytes32 missing = dataStructureUtil.randomBytes32();
    final Bytes sszA = dataStructureUtil.randomBytes(512);
    final Bytes sszB = dataStructureUtil.randomBytes(256);
    update(
        dao,
        updater -> {
          updater.putStateSupernode(hashA, sszA);
          updater.putStateSupernode(hashB, sszB);
        });

    assertThat(dao.getStateSupernodes(List.of(hashA, missing, hashB)))
        .containsExactlyInAnyOrderEntriesOf(Map.of(hashA, sszA, hashB, sszB));
    assertThat(dao.getStateSupernodes(List.of())).isEmpty();
  }

  @Test
  void deleteSupernodeRemovesRefCount() {
    final Bytes32 hash = dataStructureUtil.randomBytes32();
    final Bytes32 otherHash = dataStructureUtil.randomBytes32();
    update(
        dao,
        updater -> {
          updater.putStateSupernode(hash, dataStructureUtil.randomBytes(64));
          updater.setStateSupernodeRefCount(hash, UInt64.ONE);
          updater.putStateSupernode(otherHash, dataStructureUtil.randomBytes(64));
          updater.setStateSupernodeRefCount(otherHash, UInt64.ONE);
        });

    update(dao, updater -> updater.deleteStateSupernode(hash));

    assertThat(dao.getStateSupernode(hash)).isEmpty();
    assertThat(dao.getStateSupernodeRefCount(hash)).isEmpty();
    assertThat(dao.getStateSupernode(otherHash)).isPresent();
    assertThat(dao.getStateSupernodeRefCount(otherHash)).contains(UInt64.ONE);
  }

  @Test
  void modeVariableRoundTrip() {
    final Bytes marker = Bytes.fromHexString("0x01");
    assertThat(dao.getStateDiffMode()).isEmpty();

    update(dao, updater -> updater.setStateDiffMode(marker));

    assertThat(dao.getStateDiffMode()).contains(marker);
  }

  @Test
  void deleteLatestFinalizedStateRemovesVariable() {
    update(
        dao, updater -> updater.setLatestFinalizedState(dataStructureUtil.randomBeaconState(16)));
    assertThat(dao.getLatestFinalizedState()).isPresent();

    update(dao, HotUpdater::deleteLatestFinalizedState);

    assertThat(dao.getLatestFinalizedState()).isEmpty();
  }

  @Test
  void identifiersOfTheStateDiffLayout() {
    assertThat(schema.getColumnStateDiffNodeMeta().getId()).isEqualTo(KvStoreColumn.asColumnId(16));
    assertThat(schema.getColumnStateDiffNodePayloads().getId())
        .isEqualTo(KvStoreColumn.asColumnId(14));
    assertThat(schema.getColumnStateDiffNodeRefs().getId()).isEqualTo(KvStoreColumn.asColumnId(17));
    assertThat(schema.getColumnStateDiffFinalizedNodesBySlot().getId())
        .isEqualTo(KvStoreColumn.asColumnId(18));
    assertThat(schema.getColumnStateSupernodes().getId()).isEqualTo(KvStoreColumn.asColumnId(15));
    assertThat(schema.getColumnStateSupernodeRefCounts().getId())
        .isEqualTo(KvStoreColumn.asColumnId(13));
    assertThat(schema.getVariableStateDiffMode().getId())
        .isEqualTo(KvStoreVariable.asVariableId(15));
    assertThat(schema.getVariableStateDiffDraining().getId())
        .isEqualTo(KvStoreVariable.asVariableId(16));
    assertThat(schema.getColumnMap())
        .containsEntry("STATE_DIFF_NODE_META", schema.getColumnStateDiffNodeMeta())
        .containsEntry("STATE_DIFF_NODE_PAYLOADS", schema.getColumnStateDiffNodePayloads())
        .containsEntry("STATE_DIFF_NODE_REFS", schema.getColumnStateDiffNodeRefs())
        .containsEntry(
            "STATE_DIFF_FINALIZED_NODES_BY_SLOT", schema.getColumnStateDiffFinalizedNodesBySlot());
    assertThat(schema.getVariableMap())
        .containsEntry("STATE_DIFF_DRAINING", schema.getVariableStateDiffDraining())
        .doesNotContainKey("STATE_DIFF_WINDOW_START");
    assertThat(schema.getAllVariables().stream().map(KvStoreVariable::getId))
        .doesNotContain(KvStoreVariable.asVariableId(14));
    assertThat(schema.getAllColumns().stream().map(KvStoreColumn::getId))
        .doesNotHaveDuplicates()
        .doesNotContainAnyElementsOf(schema.getDeletedColumnIds());
    assertThat(schema.getAllVariables().stream().map(KvStoreVariable::getId))
        .doesNotHaveDuplicates()
        .doesNotContainAnyElementsOf(schema.getDeletedVariableIds());
  }

  @Test
  void columnsAreStaticData() {
    assertThat(schema.getColumnStateDiffNodeMeta().containsStaticData()).isFalse();
    assertThat(schema.getColumnStateDiffNodePayloads().containsStaticData()).isTrue();
    assertThat(schema.getColumnStateDiffNodeRefs().containsStaticData()).isTrue();
    assertThat(schema.getColumnStateDiffFinalizedNodesBySlot().containsStaticData()).isFalse();
    assertThat(schema.getColumnStateSupernodes().containsStaticData()).isTrue();
    assertThat(schema.getColumnStateSupernodeRefCounts().containsStaticData()).isFalse();
  }

  @Test
  void v4HotDatabaseHostsColumnsButNotStateDiffOperations() {
    final V6SchemaCombinedSnapshot v4Schema = V6SchemaCombinedSnapshot.createV4(spec);
    final SchemaHotAdapter hotSchema = v4Schema.asSchemaHot();
    final SchemaFinalizedSnapshotStateAdapter finalizedSchema = v4Schema.asSchemaFinalized();
    // The columns stay declared: the column families of opened databases must not change
    assertThat(hotSchema.getColumnMap())
        .containsEntry("STATE_DIFF_NODE_META", v4Schema.getColumnStateDiffNodeMeta())
        .containsEntry("STATE_DIFF_NODE_PAYLOADS", v4Schema.getColumnStateDiffNodePayloads())
        .containsEntry("STATE_DIFF_NODE_REFS", v4Schema.getColumnStateDiffNodeRefs())
        .containsEntry(
            "STATE_DIFF_FINALIZED_NODES_BY_SLOT", v4Schema.getColumnStateDiffFinalizedNodesBySlot())
        .containsEntry("STATE_SUPERNODES", v4Schema.getColumnStateSupernodes())
        .containsEntry("STATE_SUPERNODE_REFCOUNTS", v4Schema.getColumnStateSupernodeRefCounts());
    assertThat(hotSchema.getVariableMap())
        .containsEntry("STATE_DIFF_MODE", v4Schema.getVariableStateDiffMode())
        .containsEntry("STATE_DIFF_DRAINING", v4Schema.getVariableStateDiffDraining());
    // The V4 hot store is opened with these ids alone (the hot adapter declares no deleted ids)
    assertThat(hotSchema.getDeletedColumnIds()).isEmpty();
    assertThat(hotSchema.getAllColumns().stream().map(KvStoreColumn::getId))
        .doesNotHaveDuplicates();
    assertThat(hotSchema.getAllVariables().stream().map(KvStoreVariable::getId))
        .doesNotHaveDuplicates();
    final KvStoreCombinedDao v4Dao =
        new KvStoreCombinedDaoAdapter(
            new V4HotKvStoreDao(
                MockKvStoreInstance.createEmpty(
                    hotSchema.getAllColumns(), hotSchema.getAllVariables()),
                hotSchema),
            new V4FinalizedKvStoreDao(
                new NoOpMetricsSystem(),
                MockKvStoreInstance.createEmpty(
                    finalizedSchema.getAllColumns(), finalizedSchema.getAllVariables()),
                finalizedSchema,
                new V4FinalizedStateSnapshotStorageLogic<>(1)));
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 hash = dataStructureUtil.randomBytes32();

    assertThat(v4Dao.getStateDiffNode(blockRoot)).isEmpty();
    assertThat(v4Dao.getStateSupernode(hash)).isEmpty();
    assertThat(v4Dao.getStateSupernodeRefCount(hash)).isEmpty();
    assertThat(v4Dao.getStateSupernodeRefCounts(List.of(hash))).isEmpty();
    assertThat(v4Dao.getStateSupernodes(List.of(hash))).isEmpty();
    assertThat(v4Dao.getStateDiffMode()).isEmpty();
    assertThat(v4Dao.getStateDiffNodeMeta(blockRoot)).isEmpty();
    assertThat(v4Dao.getStateDiffNodePayload(blockRoot)).isEmpty();
    assertThat(v4Dao.getStateDiffNodeRefs(blockRoot)).isEmpty();
    assertThat(v4Dao.getStateDiffFinalizedNodeAtOrBefore(UInt64.MAX_VALUE)).isEmpty();
    assertThat(v4Dao.getEarliestStateDiffFinalizedNode()).isEmpty();
    assertThat(v4Dao.isStateDiffDraining()).isFalse();
    try (final Stream<?> nodes = v4Dao.streamStateDiffNodes()) {
      assertThat(nodes).isEmpty();
    }
    try (final Stream<?> metas = v4Dao.streamStateDiffNodeMeta()) {
      assertThat(metas).isEmpty();
    }
    try (final Stream<?> payloadRoots = v4Dao.streamStateDiffNodePayloadRoots()) {
      assertThat(payloadRoots).isEmpty();
    }
    try (final Stream<?> refLists = v4Dao.streamStateDiffNodeRefs()) {
      assertThat(refLists).isEmpty();
    }
    try (final Stream<?> slotIndex = v4Dao.streamStateDiffFinalizedNodesBySlot()) {
      assertThat(slotIndex).isEmpty();
    }
    try (final Stream<?> counts = v4Dao.streamStateSupernodeRefCounts()) {
      assertThat(counts).isEmpty();
    }
    try (final Stream<?> hashes = v4Dao.streamStateSupernodeHashes()) {
      assertThat(hashes).isEmpty();
    }

    final List<Consumer<HotUpdater>> writes =
        List.of(
            updater -> updater.putStateDiffNode(blockRoot, Bytes.of(1)),
            updater -> updater.putStateDiffNode(blockRoot, Bytes.of(1), Bytes.of(2), Bytes.EMPTY),
            updater -> updater.deleteStateDiffNode(blockRoot),
            updater -> updater.putStateDiffFinalizedNodeBySlot(UInt64.ONE, blockRoot),
            updater -> updater.deleteStateDiffFinalizedNodeBySlot(UInt64.ONE),
            HotUpdater::setStateDiffDraining,
            HotUpdater::clearStateDiffDraining,
            updater -> updater.putStateSupernode(hash, Bytes.of(1)),
            updater -> updater.setStateSupernodeRefCount(hash, UInt64.ONE),
            updater -> updater.deleteStateSupernode(hash),
            updater -> updater.setStateDiffMode(Bytes.of(1)),
            HotUpdater::deleteLatestFinalizedState);
    for (final Consumer<HotUpdater> write : writes) {
      try (final HotUpdater updater = v4Dao.hotUpdater()) {
        assertThatThrownBy(() -> write.accept(updater))
            .isInstanceOf(UnsupportedOperationException.class)
            .hasMessage("State diff storage requires a V6 database");
      }
    }

    // The legacy latest finalized state is unaffected
    update(
        v4Dao, updater -> updater.setLatestFinalizedState(dataStructureUtil.randomBeaconState(16)));
    assertThat(v4Dao.getLatestFinalizedState()).isPresent();
  }

  @Test
  void variablesPointToStateDiffsForLatestFinalizedStateWhenActive() {
    assertThat(dao.getVariables().get("LATEST_FINALIZED_STATE")).isEmpty();

    update(dao, updater -> updater.setStateDiffMode(Bytes.of(1)));

    assertThat(dao.getVariables().get("LATEST_FINALIZED_STATE"))
        .contains(
            "state diff storage active: reconstruct via verify-state-diffs or "
                + "get-latest-finalized-state");
  }

  private static void update(final KvStoreCombinedDao dao, final Consumer<HotUpdater> update) {
    try (final HotUpdater updater = dao.hotUpdater()) {
      update.accept(updater);
      updater.commit();
    }
  }
}
