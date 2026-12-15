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

package tech.pegasys.teku.spec.signatures.xmss;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafCounter.NextLeaf;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Keeps each XMSS key's {@link XmssLeafCounter} in its own file, {@code <public
 * key>.xmss-leaf-counter}, beside the slashing protection records. A leaf is handed out only once
 * the counter past it is written and synced, so a crash after signing never lets the key sign at
 * that leaf again. Keys take their leaves independently.
 *
 * <p>A key with no record starts past the first leaf of its range: the EIP-8483 proof of possession
 * is signed there (leaf 0 of a full key; eth2-val-tools signs a pruned key's at the first leaf of
 * its range), and the counter must start past every leaf used for one (validator.md,
 * get_next_xmss_leaf_index).
 */
public class LocalXmssLeafCounters implements XmssLeafCounters {

  static final String FILE_SUFFIX = ".xmss-leaf-counter";

  private final Map<XmssPublicKey, Object> locks = new ConcurrentHashMap<>();
  // Written only under the key's lock
  private final Map<XmssPublicKey, XmssLeafCounter> counters = new ConcurrentHashMap<>();
  private final SyncDataAccessor dataAccessor;
  private final Path baseDir;

  public LocalXmssLeafCounters(final SyncDataAccessor dataAccessor, final Path baseDir) {
    this.dataAccessor = dataAccessor;
    this.baseDir = baseDir;
  }

  @Override
  public SafeFuture<UInt64> takeNextLeaf(
      final XmssPublicKey publicKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    return SafeFuture.of(() -> takeAndRecord(publicKey, firstLeafIndex, lastLeafIndex));
  }

  private UInt64 takeAndRecord(
      final XmssPublicKey publicKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex)
      throws IOException {
    synchronized (locks.computeIfAbsent(publicKey, __ -> new Object())) {
      final NextLeaf next =
          loadCounter(publicKey)
              .orElse(XmssLeafCounter.REGISTERED_KEY)
              .atLeast(firstLeafIndex.plus(1))
              .next();
      if (next.leafIndex().isGreaterThan(lastLeafIndex)) {
        throw new XmssLeavesUsedUpException(
            String.format(
                "Every leaf of XMSS key %s up to %s is used: the validator must rotate its key",
                publicKey, lastLeafIndex));
      }
      // If the write fails, the counter in memory stays where it was: no signature was made at
      // the leaf, so it is still unused
      dataAccessor.syncedWrite(counterPath(publicKey), next.counter().toBytes());
      counters.put(publicKey, next.counter());
      return next.leafIndex();
    }
  }

  private Optional<XmssLeafCounter> loadCounter(final XmssPublicKey publicKey) throws IOException {
    final XmssLeafCounter cached = counters.get(publicKey);
    if (cached != null) {
      return Optional.of(cached);
    }
    return dataAccessor.read(counterPath(publicKey)).map(XmssLeafCounter::fromBytes);
  }

  private Path counterPath(final XmssPublicKey publicKey) {
    return baseDir.resolve(publicKey.toBytes().toUnprefixedHexString() + FILE_SUFFIX);
  }
}
