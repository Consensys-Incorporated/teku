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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.rocksdb.ColumnFamilyDescriptor;
import org.rocksdb.ConfigOptions;
import org.rocksdb.DBOptions;
import org.rocksdb.OptionsUtil;
import org.rocksdb.RocksDBException;
import tech.pegasys.teku.storage.server.kvstore.schema.KvStoreColumn;

/** The blob options of a column, as recorded in the latest options file of its database. */
record PersistedBlobOptions(boolean blobFiles, boolean garbageCollection) {

  static PersistedBlobOptions load(final Path databaseDir, final KvStoreColumn<?, ?> column)
      throws RocksDBException {
    RocksDbUtil.loadNativeLibrary();
    final List<ColumnFamilyDescriptor> descriptors = new ArrayList<>();
    try (final ConfigOptions configOptions = new ConfigOptions();
        final DBOptions dbOptions = new DBOptions()) {
      OptionsUtil.loadLatestOptions(configOptions, databaseDir.toString(), dbOptions, descriptors);
      return descriptors.stream()
          .filter(descriptor -> Bytes.wrap(descriptor.getName()).equals(column.getId()))
          .map(ColumnFamilyDescriptor::getOptions)
          .map(
              options ->
                  new PersistedBlobOptions(
                      options.enableBlobFiles(), options.enableBlobGarbageCollection()))
          .findFirst()
          .orElseThrow();
    } finally {
      descriptors.forEach(descriptor -> descriptor.getOptions().close());
    }
  }
}
