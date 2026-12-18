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

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffNodeMetaCodec;

/**
 * Damages the state diff storage of a {@link KvStoreDatabase} as a fault on disk would, and reads
 * the stored nodes a test of such damage needs, for tests outside this package.
 */
public final class StateDiffStorageFaults {

  private StateDiffStorageFaults() {}

  /** The root of the parent node of the node of {@code root}. */
  public static Bytes32 parentNodeRoot(final Database database, final Bytes32 root) {
    return StateDiffNodeMetaCodec.decode(dao(database).getStateDiffNodeMeta(root).orElseThrow())
        .parentNodeRoot();
  }

  /** Deletes the three values of the node of {@code root}. */
  public static void deleteNode(final Database database, final Bytes32 root) {
    try (final HotUpdater updater = dao(database).hotUpdater()) {
      updater.deleteStateDiffNode(root);
      updater.commit();
    }
  }

  private static KvStoreCombinedDao dao(final Database database) {
    return ((KvStoreDatabase) database).dao;
  }
}
