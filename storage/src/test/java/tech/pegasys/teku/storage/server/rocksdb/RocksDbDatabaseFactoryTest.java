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
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.BYTES_SERIALIZER;
import static tech.pegasys.teku.storage.server.kvstore.serialization.KvStoreSerializer.UINT64_SERIALIZER;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;

class RocksDbDatabaseFactoryTest {

  private final KvStoreColumn<UInt64, Bytes> finalizedBlocksBySlot =
      KvStoreColumn.create(130, UINT64_SERIALIZER, BYTES_SERIALIZER, true);

  @ParameterizedTest
  @EnumSource(
      value = StateStorageMode.class,
      names = {"ARCHIVE", "PRUNE"})
  void shouldSkipBlobGarbageCollectionForFinalizedBlocksWhenAllBlocksAreKept(
      final StateStorageMode mode) {
    assertThat(
            RocksDbDatabaseFactory.columnsWithoutBlobGarbageCollection(mode, finalizedBlocksBySlot))
        .containsExactly(finalizedBlocksBySlot);
  }

  @Test
  void shouldKeepBlobGarbageCollectionWhenBlocksArePruned() {
    assertThat(
            RocksDbDatabaseFactory.columnsWithoutBlobGarbageCollection(
                StateStorageMode.MINIMAL, finalizedBlocksBySlot))
        .isEmpty();
  }
}
