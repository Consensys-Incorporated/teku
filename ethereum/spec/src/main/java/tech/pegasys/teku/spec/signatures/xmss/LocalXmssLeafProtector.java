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

import static tech.pegasys.teku.infrastructure.logging.ValidatorLogger.VALIDATOR_LOGGER;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafRecord.StartLimits;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Keeps each key's {@link XmssLeafRecord} in its own file, {@code <public key>.xmss-leaves}, in the
 * slashing protection directory. A record is written and synced to disk before signing is allowed.
 *
 * <p>A key without a record file gets one from {@code newRecords}. A validator client supplies a
 * record with start limits from the current slot, so that a deleted record doesn't let the key sign
 * again at leaves it already used.
 */
public class LocalXmssLeafProtector implements XmssLeafProtector {

  static final String FILE_SUFFIX = ".xmss-leaves";

  private final Map<XmssPublicKey, XmssLeafRecord> records = new HashMap<>();
  private final SyncDataAccessor dataAccessor;
  private final Path baseDir;
  private final Supplier<SafeFuture<XmssLeafRecord>> newRecords;

  /** Starts every missing record with no limits, as for keys that have never signed. */
  public LocalXmssLeafProtector(final SyncDataAccessor dataAccessor, final Path baseDir) {
    this(dataAccessor, baseDir, () -> SafeFuture.completedFuture(XmssLeafRecord.empty()));
  }

  public LocalXmssLeafProtector(
      final SyncDataAccessor dataAccessor,
      final Path baseDir,
      final Supplier<SafeFuture<XmssLeafRecord>> newRecords) {
    this.dataAccessor = dataAccessor;
    this.baseDir = baseDir;
    this.newRecords = newRecords;
  }

  @Override
  public SafeFuture<LeafCheck> maySign(
      final XmssPublicKey publicKey, final UInt64 leafIndex, final Bytes32 signingRoot) {
    return createMissingRecords(List.of(publicKey))
        .thenCompose(__ -> SafeFuture.of(() -> checkAndRecord(publicKey, leafIndex, signingRoot)));
  }

  @Override
  public SafeFuture<Optional<UInt64>> allocateReservedLeaf(
      final XmssPublicKey publicKey, final Bytes32 signingRoot) {
    return createMissingRecords(List.of(publicKey))
        .thenCompose(__ -> SafeFuture.of(() -> allocateAndRecord(publicKey, signingRoot)));
  }

  @Override
  public SafeFuture<Void> createMissingRecords(final Collection<XmssPublicKey> publicKeys) {
    return SafeFuture.of(() -> findKeysWithoutRecords(publicKeys))
        .thenCompose(
            missing ->
                missing.isEmpty()
                    ? SafeFuture.COMPLETE
                    : newRecords
                        .get()
                        .thenCompose(
                            newRecord ->
                                SafeFuture.fromRunnable(() -> createRecords(missing, newRecord))));
  }

  private synchronized LeafCheck checkAndRecord(
      final XmssPublicKey publicKey, final UInt64 leafIndex, final Bytes32 signingRoot)
      throws IOException {
    final XmssLeafRecord record = loadRecord(publicKey).orElseThrow();
    if (record.isBeforeStart(leafIndex)) {
      return LeafCheck.BEFORE_RECORD_START;
    }
    final Optional<XmssLeafRecord> updated = record.maySign(leafIndex, signingRoot);
    if (updated.isEmpty()) {
      return LeafCheck.ALREADY_USED;
    }
    writeRecord(publicKey, record, updated.get());
    return LeafCheck.ALLOWED;
  }

  private synchronized Optional<UInt64> allocateAndRecord(
      final XmssPublicKey publicKey, final Bytes32 signingRoot) throws IOException {
    final XmssLeafRecord record = loadRecord(publicKey).orElseThrow();
    final Optional<UInt64> leaf = record.nextReservedLeaf();
    if (leaf.isEmpty()) {
      return Optional.empty();
    }
    // The next reserved leaf is above every recorded one, so it is always unused
    final XmssLeafRecord updated = record.maySign(leaf.get(), signingRoot).orElseThrow();
    writeRecord(publicKey, record, updated);
    return leaf;
  }

  private synchronized Set<XmssPublicKey> findKeysWithoutRecords(
      final Collection<XmssPublicKey> publicKeys) throws IOException {
    final Set<XmssPublicKey> missing = new LinkedHashSet<>();
    for (final XmssPublicKey publicKey : publicKeys) {
      if (loadRecord(publicKey).isEmpty()) {
        missing.add(publicKey);
      }
    }
    return missing;
  }

  private synchronized void createRecords(
      final Set<XmssPublicKey> publicKeys, final XmssLeafRecord newRecord) throws IOException {
    final Set<XmssPublicKey> created = new LinkedHashSet<>();
    for (final XmssPublicKey publicKey : publicKeys) {
      // Another caller may have created it while the new record was being prepared
      if (loadRecord(publicKey).isEmpty()) {
        dataAccessor.syncedWrite(recordPath(publicKey), newRecord.toBytes());
        records.put(publicKey, newRecord);
        created.add(publicKey);
      }
    }
    if (!created.isEmpty()) {
      logCreatedRecords(created, newRecord.getStartLimits());
    }
  }

  private static void logCreatedRecords(
      final Set<XmssPublicKey> publicKeys, final Optional<StartLimits> startLimits) {
    final Set<String> keys =
        publicKeys.stream()
            .map(publicKey -> publicKey.toBytes().toUnprefixedHexString().substring(0, 7))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    startLimits.ifPresentOrElse(
        limits ->
            VALIDATOR_LOGGER.xmssLeafRecordsStartedAfterGenesis(
                keys, limits.slot(), limits.firstAttestationEpoch(), limits.firstPreferencesSlot()),
        () -> VALIDATOR_LOGGER.xmssLeafRecordsCreated(keys));
  }

  /** The key's record, from memory or its file, or empty if it has none yet. */
  private Optional<XmssLeafRecord> loadRecord(final XmssPublicKey publicKey) throws IOException {
    final XmssLeafRecord cached = records.get(publicKey);
    if (cached != null) {
      return Optional.of(cached);
    }
    final Optional<XmssLeafRecord> record =
        dataAccessor.read(recordPath(publicKey)).map(XmssLeafRecord::fromBytes);
    record.ifPresent(loaded -> records.put(publicKey, loaded));
    return record;
  }

  private void writeRecord(
      final XmssPublicKey publicKey, final XmssLeafRecord current, final XmssLeafRecord updated)
      throws IOException {
    if (updated.equals(current)) {
      // Already recorded with this signing root
      return;
    }
    dataAccessor.syncedWrite(recordPath(publicKey), updated.toBytes());
    records.put(publicKey, updated);
  }

  private Path recordPath(final XmssPublicKey publicKey) {
    return baseDir.resolve(publicKey.toBytes().toUnprefixedHexString() + FILE_SUFFIX);
  }
}
