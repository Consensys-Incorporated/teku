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

import static com.google.common.base.Preconditions.checkState;

import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Keeps each XMSS key's {@link XmssLeafCounter} in its own file, {@code <public
 * key>.xmss-leaf-counter}, beside the slashing protection records. A leaf is handed out only once
 * the counter past it is written and synced, so a crash after signing never lets the key sign at
 * that leaf again. Keys take their leaves independently.
 *
 * <p>The counters are read once and then kept in memory, so two processes using one directory would
 * hand out the same leaves. The directory is therefore locked until the process ends.
 */
public class LocalXmssLeafCounters implements XmssLeafCounters {
  private static final Logger LOG = LogManager.getLogger();

  static final String FILE_SUFFIX = ".xmss-leaf-counter";
  static final String LOCK_FILE = "xmss-leaf-counters.lock";

  // Izar has no way to give a validator another key
  private static final String HOW_TO_GO_ON_VALIDATING =
      "A validator's key can't be changed: to go on validating, exit it with a withdrawal request"
          + " from its execution address and deposit a new validator with a new key, or consolidate"
          + " it into a new validator with a different key";

  private final Map<XmssPublicKey, Lock> locks = new ConcurrentHashMap<>();
  // Written only under the key's lock
  private final Map<XmssPublicKey, XmssLeafCounter> counters = new ConcurrentHashMap<>();
  private final Map<XmssPublicKey, UInt64> loadTimesInMillis = new ConcurrentHashMap<>();
  // Those last refused a leaf, to log why once and not at each of their duties
  private final Set<XmssPublicKey> refusedKeys = ConcurrentHashMap.newKeySet();
  private final Set<XmssPublicKey> keysWarnedToBeRunningOut = ConcurrentHashMap.newKeySet();
  private final SyncDataAccessor dataAccessor;
  private final Path baseDir;
  private final XmssLeafLimit leafLimit;
  private final FileLock directoryLock;

  /**
   * @throws InvalidConfigurationException if another process uses the counters in {@code baseDir}
   */
  public LocalXmssLeafCounters(
      final SyncDataAccessor dataAccessor, final Path baseDir, final XmssLeafLimit leafLimit) {
    this.dataAccessor = dataAccessor;
    this.baseDir = baseDir;
    this.leafLimit = leafLimit;
    this.directoryLock = lockDirectory(baseDir);
  }

  // The operating system releases the lock when the process ends, even in a crash. The file stays:
  // deleting it would let one process lock a new file while another still holds the old one.
  private static FileLock lockDirectory(final Path baseDir) {
    final Path lockFile = baseDir.resolve(LOCK_FILE);
    try {
      // Stays open while the lock is held, as closing it releases the lock
      final FileChannel channel =
          FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
      try {
        final FileLock lock = channel.tryLock();
        if (lock != null) {
          return lock;
        }
      } catch (final OverlappingFileLockException e) {
        // Held by this process already, which is refused as another process holding it is
      }
      channel.close();
    } catch (final IOException e) {
      throw new InvalidConfigurationException(
          "Unable to lock the XMSS leaf counters with " + lockFile + ": " + e.getMessage(), e);
    }
    throw new InvalidConfigurationException(
        "The XMSS leaf counters in "
            + baseDir
            + " are in use by another Teku. Two nodes signing with the same keys would reuse their"
            + " leaves, which lets anyone forge their signatures");
  }

  @Override
  public boolean openCounter(final XmssPublicKey publicKey) throws IOException {
    final Lock lock = lockFor(publicKey);
    lock.lock();
    try {
      loadTimesInMillis.put(publicKey, leafLimit.getTimeInMillis());
      return loadCounter(publicKey).isPresent();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public SafeFuture<UInt64> takeNextLeaf(
      final XmssPublicKey publicKey, final UInt64 firstLeafIndex, final UInt64 lastLeafIndex) {
    return leafLimit
        .getGenesisTime()
        .thenCompose(
            genesisTime ->
                SafeFuture.of(
                    () -> takeAndRecord(publicKey, firstLeafIndex, lastLeafIndex, genesisTime)));
  }

  private UInt64 takeAndRecord(
      final XmssPublicKey publicKey,
      final UInt64 firstLeafIndex,
      final UInt64 lastLeafIndex,
      final UInt64 genesisTime)
      throws IOException {
    final Lock lock = lockFor(publicKey);
    lock.lock();
    try {
      final Optional<XmssLeafCounter> recorded = loadCounter(publicKey);
      final XmssLeafCounter counter =
          recorded
              .orElseGet(() -> initCounter(publicKey, firstLeafIndex, genesisTime))
              .atLeast(firstLeafIndex.plus(1));
      final UInt64 leafIndex = counter.nextLeafIndex();
      if (leafIndex.isGreaterThan(lastLeafIndex)) {
        final String reason =
            recorded.isPresent()
                ? usedUp(publicKey, lastLeafIndex)
                : possiblyUsedUp(publicKey, lastLeafIndex);
        logOnce(Level.ERROR, publicKey, reason);
        throw new XmssLeavesUsedUpException(reason);
      }
      // A request for a leaf above 64 + 1 * slot is rejected: a key that signed there and then lost
      // its counter file would start below that leaf, and reuse it
      final UInt64 limit = leafLimitAt(leafLimit.getTimeInMillis(), firstLeafIndex, genesisTime);
      if (leafIndex.isGreaterThanOrEqualTo(limit)) {
        final String reason = tooEarly(publicKey, leafIndex, limit);
        logOnce(Level.WARN, publicKey, reason);
        throw new IllegalStateException(reason);
      }
      saveCounter(publicKey, counter.next().counter());
      refusedKeys.remove(publicKey);
      warnIfRunningOut(publicKey, leafIndex, firstLeafIndex, lastLeafIndex);
      return leafIndex;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Starts the counter of a key that has no counter file.
   *
   * <p>If PQ had already started when the key was loaded (past genesis, or past the Izar fork if
   * that comes later), {@code 64 + 1 * slot} leaves count as used. The key may be new or may have
   * lost its file, and this protects the validator from reusing leaves. Otherwise it starts at the
   * second leaf of its range, as the first one signed the EIP-8483 proof of possession.
   */
  private XmssLeafCounter initCounter(
      final XmssPublicKey publicKey, final UInt64 firstLeafIndex, final UInt64 genesisTime) {
    return new XmssLeafCounter(
        leafLimitAt(loadTimeInMillis(publicKey), firstLeafIndex, genesisTime));
  }

  // Kept from the first request on, or a key that was not opened would wait for ever
  private UInt64 loadTimeInMillis(final XmssPublicKey publicKey) {
    return loadTimesInMillis.computeIfAbsent(publicKey, __ -> leafLimit.getTimeInMillis());
  }

  // The first leaf past the limit: counted from the start of the key's range, after the leaf of the
  // proof of possession
  private UInt64 leafLimitAt(
      final UInt64 timeInMillis, final UInt64 firstLeafIndex, final UInt64 genesisTime) {
    return firstLeafIndex.plus(1).plus(leafLimit.getMostLeavesUsedBy(timeInMillis, genesisTime));
  }

  private static String usedUp(final XmssPublicKey publicKey, final UInt64 lastLeafIndex) {
    return String.format(
        "XMSS key %s has used every leaf up to %s and can't sign any more. %s",
        publicKey, lastLeafIndex, HOW_TO_GO_ON_VALIDATING);
  }

  private String possiblyUsedUp(final XmssPublicKey publicKey, final UInt64 lastLeafIndex) {
    return String.format(
        "Refusing to sign with XMSS key %s: it has no leaf counter, and by now it can have used"
            + " every leaf up to %s. If you know which leaves it has used, write a higher one to"
            + " %s, as \"next_leaf_index: <leaf>\"",
        publicKey, lastLeafIndex, counterPath(publicKey));
  }

  private static String tooEarly(
      final XmssPublicKey publicKey, final UInt64 leafIndex, final UInt64 limit) {
    return String.format(
        "Not signing with XMSS key %s yet: its next leaf is %s, and by now keys may only sign below"
            + " leaf %s, where one that loses its leaf counter would start",
        publicKey, leafIndex, limit);
  }

  // Once less than a tenth of the key's leaves are left, which gives time to replace the validator
  private void warnIfRunningOut(
      final XmssPublicKey publicKey,
      final UInt64 leafIndex,
      final UInt64 firstLeafIndex,
      final UInt64 lastLeafIndex) {
    final UInt64 leavesLeft = lastLeafIndex.minus(leafIndex);
    final UInt64 leafCount = lastLeafIndex.minus(firstLeafIndex).plus(1);
    if (leavesLeft.times(10).isLessThan(leafCount) && keysWarnedToBeRunningOut.add(publicKey)) {
      LOG.warn(
          "XMSS key {} has {} of its {} leaves left, and signs nothing once they are used. {}",
          publicKey,
          leavesLeft,
          leafCount,
          HOW_TO_GO_ON_VALIDATING);
    }
  }

  // Duties log that they failed, but not why
  private void logOnce(final Level level, final XmssPublicKey publicKey, final String reason) {
    if (refusedKeys.add(publicKey)) {
      LOG.log(level, reason);
    }
  }

  // If the write fails, the counter in memory stays where it was: no signature was made at the
  // leaf, so it is still unused
  private void saveCounter(final XmssPublicKey publicKey, final XmssLeafCounter counter)
      throws IOException {
    checkState(directoryLock.isValid(), "The XMSS leaf counters in %s are closed", baseDir);
    dataAccessor.syncedWrite(counterPath(publicKey), counter.toBytes());
    counters.put(publicKey, counter);
  }

  private Optional<XmssLeafCounter> loadCounter(final XmssPublicKey publicKey) throws IOException {
    final XmssLeafCounter cached = counters.get(publicKey);
    if (cached != null) {
      return Optional.of(cached);
    }
    return dataAccessor.read(counterPath(publicKey)).map(XmssLeafCounter::fromBytes);
  }

  private Lock lockFor(final XmssPublicKey publicKey) {
    return locks.computeIfAbsent(publicKey, __ -> new ReentrantLock());
  }

  private Path counterPath(final XmssPublicKey publicKey) {
    return baseDir.resolve(publicKey.toBytes().toUnprefixedHexString() + FILE_SUFFIX);
  }

  /** Lets the directory be opened again, as a restart does. */
  @VisibleForTesting
  public void close() throws IOException {
    directoryLock.acquiredBy().close();
  }
}
