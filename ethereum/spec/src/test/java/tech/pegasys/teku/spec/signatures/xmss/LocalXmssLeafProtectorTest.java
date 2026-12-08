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

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafProtector.LeafCheck;
import tech.pegasys.teku.xmss.XmssPublicKey;

class LocalXmssLeafProtectorTest {

  private static final XmssPublicKey KEY_1 =
      XmssPublicKey.fromBytes(Bytes32.fromHexStringLenient("0x01"));
  private static final XmssPublicKey KEY_2 =
      XmssPublicKey.fromBytes(Bytes32.fromHexStringLenient("0x02"));
  private static final UInt64 LEAF = UInt64.valueOf(40_000);
  private static final Bytes32 ROOT_A = Bytes32.fromHexStringLenient("0xa1");
  private static final Bytes32 ROOT_B = Bytes32.fromHexStringLenient("0xb2");

  // Minimal preset: 8 slots per epoch
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final MiscHelpersPq miscHelpers =
      MiscHelpersPq.required(spec.getGenesisSpec().miscHelpers());
  private final AtomicInteger newRecordRequests = new AtomicInteger();

  @TempDir Path dir;

  private LocalXmssLeafProtector createProtector() {
    return new LocalXmssLeafProtector(SyncDataAccessor.create(dir), dir);
  }

  /** A protector whose new records start at {@code slot}, as a validator client's do. */
  private LocalXmssLeafProtector createProtectorStartingAt(final long slot) {
    return new LocalXmssLeafProtector(
        SyncDataAccessor.create(dir),
        dir,
        () -> {
          newRecordRequests.incrementAndGet();
          return SafeFuture.completedFuture(XmssLeafRecord.startingAt(spec, UInt64.valueOf(slot)));
        });
  }

  private UInt64 preferencesLeaf(final long slot) {
    return miscHelpers.computeXmssLeafIndex(
        UInt64.valueOf(slot), PqConstants.LEAF_OFFSET_PROPOSER_PREFERENCES);
  }

  private Path recordFile(final XmssPublicKey key) {
    return dir.resolve(key.toBytes().toUnprefixedHexString() + LocalXmssLeafProtector.FILE_SUFFIX);
  }

  @Test
  void maySign_refusesLeavesBeforeAMissingRecordsStart() {
    final LocalXmssLeafProtector protector = createProtectorStartingAt(21);

    // Slot 21 is in epoch 2, so preferences up to the end of epoch 3 may have been signed
    assertThat(safeJoin(protector.maySign(KEY_1, preferencesLeaf(31), ROOT_A)))
        .isEqualTo(LeafCheck.BEFORE_RECORD_START);
    assertThat(safeJoin(protector.maySign(KEY_1, preferencesLeaf(32), ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);
    assertThat(newRecordRequests).hasValue(1);
  }

  @Test
  void maySign_refusesNothingMoreWhenTheRecordExists() {
    assertThat(safeJoin(createProtector().maySign(KEY_1, LEAF, ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);

    final LocalXmssLeafProtector restarted = createProtectorStartingAt(21);

    assertThat(safeJoin(restarted.maySign(KEY_1, preferencesLeaf(31), ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);
    assertThat(newRecordRequests).hasValue(0);
  }

  @Test
  void createMissingRecords_writesRecordsThatKeepTheirStartAcrossRestarts() throws Exception {
    assertThat(safeJoin(createProtector().maySign(KEY_2, LEAF, ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);

    safeJoin(createProtectorStartingAt(21).createMissingRecords(List.of(KEY_1, KEY_2)));

    assertThat(newRecordRequests).hasValue(1);
    assertThat(XmssLeafRecord.fromBytes(Bytes.wrap(Files.readAllBytes(recordFile(KEY_1)))))
        .isEqualTo(XmssLeafRecord.startingAt(spec, UInt64.valueOf(21)));
    // An existing record is kept as it is
    assertThat(
            XmssLeafRecord.fromBytes(Bytes.wrap(Files.readAllBytes(recordFile(KEY_2))))
                .getStartLimits())
        .isEmpty();

    // A later start doesn't move the limits of a record that already exists
    final LocalXmssLeafProtector restarted = createProtectorStartingAt(100);
    assertThat(safeJoin(restarted.maySign(KEY_1, preferencesLeaf(32), ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);
    assertThat(safeJoin(restarted.maySign(KEY_1, preferencesLeaf(31), ROOT_A)))
        .isEqualTo(LeafCheck.BEFORE_RECORD_START);
  }

  @Test
  void createMissingRecords_doesNothingWhenEveryKeyHasARecord() {
    final LocalXmssLeafProtector protector = createProtectorStartingAt(21);
    safeJoin(protector.createMissingRecords(List.of(KEY_1)));

    safeJoin(protector.createMissingRecords(List.of(KEY_1)));
    safeJoin(createProtectorStartingAt(30).createMissingRecords(List.of(KEY_1)));

    assertThat(newRecordRequests).hasValue(1);
  }

  @Test
  void createMissingRecords_failsWhenTheNewRecordCannotBeDecided() {
    final LocalXmssLeafProtector protector =
        new LocalXmssLeafProtector(
            SyncDataAccessor.create(dir),
            dir,
            () -> SafeFuture.failedFuture(new IllegalStateException("genesis unknown")));

    assertThat(protector.maySign(KEY_1, LEAF, ROOT_A)).isCompletedExceptionally();
    assertThat(recordFile(KEY_1)).doesNotExist();
  }

  @Test
  void allocateReservedLeaf_isNotLimitedByTheRecordsStart() {
    assertThat(safeJoin(createProtectorStartingAt(21).allocateReservedLeaf(KEY_1, ROOT_A)))
        .contains(UInt64.ZERO);
  }

  @Test
  void maySign_recordsTheLeafBeforeAllowing() throws Exception {
    final LocalXmssLeafProtector protector = createProtector();

    assertThat(safeJoin(protector.maySign(KEY_1, LEAF, ROOT_A))).isEqualTo(LeafCheck.ALLOWED);

    final Path file = recordFile(KEY_1);
    assertThat(XmssLeafRecord.fromBytes(Bytes.wrap(Files.readAllBytes(file))).getSigningRoot(LEAF))
        .contains(ROOT_A);
  }

  @Test
  void maySign_refusesReuseAfterARestart() {
    assertThat(safeJoin(createProtector().maySign(KEY_1, LEAF, ROOT_A)))
        .isEqualTo(LeafCheck.ALLOWED);

    final LocalXmssLeafProtector restarted = createProtector();

    assertThat(safeJoin(restarted.maySign(KEY_1, LEAF, ROOT_B))).isEqualTo(LeafCheck.ALREADY_USED);
    assertThat(safeJoin(restarted.maySign(KEY_1, LEAF, ROOT_A))).isEqualTo(LeafCheck.ALLOWED);
  }

  @Test
  void maySign_keepsKeysApart() {
    final LocalXmssLeafProtector protector = createProtector();

    assertThat(safeJoin(protector.maySign(KEY_1, LEAF, ROOT_A))).isEqualTo(LeafCheck.ALLOWED);
    assertThat(safeJoin(protector.maySign(KEY_2, LEAF, ROOT_B))).isEqualTo(LeafCheck.ALLOWED);
    assertThat(safeJoin(protector.maySign(KEY_1, LEAF, ROOT_B))).isEqualTo(LeafCheck.ALREADY_USED);
  }

  @Test
  void allocateReservedLeaf_allocatesEachLeafOnceAcrossRestarts() {
    final LocalXmssLeafProtector protector = createProtector();

    assertThat(safeJoin(protector.allocateReservedLeaf(KEY_1, ROOT_A))).contains(UInt64.ZERO);
    assertThat(safeJoin(protector.allocateReservedLeaf(KEY_1, ROOT_A))).contains(UInt64.ONE);

    final LocalXmssLeafProtector restarted = createProtector();
    assertThat(safeJoin(restarted.allocateReservedLeaf(KEY_1, ROOT_B))).contains(UInt64.valueOf(2));
    assertThat(safeJoin(restarted.maySign(KEY_1, UInt64.ONE, ROOT_B)))
        .isEqualTo(LeafCheck.ALREADY_USED);
    assertThat(safeJoin(restarted.allocateReservedLeaf(KEY_2, ROOT_B))).contains(UInt64.ZERO);
  }
}
