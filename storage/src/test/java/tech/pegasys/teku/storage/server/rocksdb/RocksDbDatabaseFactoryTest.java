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

package tech.pegasys.teku.storage.server.rocksdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.StateDiffDagConfig;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.kvstore.KvStoreConfiguration;
import tech.pegasys.teku.storage.server.kvstore.schema.V6SchemaCombinedSnapshot;

class RocksDbDatabaseFactoryTest {

  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @TempDir Path hotDir;
  @TempDir Path finalizedDir;

  @ParameterizedTest
  @CsvSource({"ARCHIVE,false", "PRUNE,false", "MINIMAL,true"})
  void createV4_shouldCollectBlobGarbageOfFinalizedBlocksOnlyWhenTheyArePruned(
      final StateStorageMode mode, final boolean garbageCollection) throws Exception {
    try (final Database database =
        RocksDbDatabaseFactory.createV4(
            new StubMetricsSystem(),
            KvStoreConfiguration.v5HotDefaults().withDatabaseDir(hotDir).withBlobDbEnabled(true),
            KvStoreConfiguration.v5ArchiveDefaults()
                .withDatabaseDir(finalizedDir)
                .withBlobDbEnabled(true),
            mode,
            1,
            false,
            spec)) {
      storeFinalizedBlock(database);
    }

    assertThat(
            PersistedBlobOptions.load(
                finalizedDir,
                V6SchemaCombinedSnapshot.createV4(spec).getColumnFinalizedBlocksBySlot()))
        .isEqualTo(new PersistedBlobOptions(true, garbageCollection));
  }

  @ParameterizedTest
  @CsvSource({"ARCHIVE,false", "PRUNE,false", "MINIMAL,true"})
  void createV6_shouldCollectBlobGarbageOfFinalizedBlocksOnlyWhenTheyArePruned(
      final StateStorageMode mode, final boolean garbageCollection) throws Exception {
    final V6SchemaCombinedSnapshot schema = V6SchemaCombinedSnapshot.createV6(spec);
    try (final Database database =
        RocksDbDatabaseFactory.createV6(
            new StubMetricsSystem(),
            KvStoreConfiguration.v6SingleDefaults().withDatabaseDir(hotDir).withBlobDbEnabled(true),
            schema,
            mode,
            1,
            false,
            spec,
            StateDiffDagConfig.disabled())) {
      storeFinalizedBlock(database);
    }

    assertThat(PersistedBlobOptions.load(hotDir, schema.getColumnFinalizedBlocksBySlot()))
        .isEqualTo(new PersistedBlobOptions(true, garbageCollection));
  }

  /** The column is only created with its first write. */
  private void storeFinalizedBlock(final Database database) {
    database.storeInitialAnchor(dataStructureUtil.randomAnchorPoint(UInt64.ZERO));
  }
}
