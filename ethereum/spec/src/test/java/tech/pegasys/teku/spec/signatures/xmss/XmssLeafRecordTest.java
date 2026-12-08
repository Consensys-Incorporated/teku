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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_AGGREGATE_AND_PROOF;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_BEACON_PROPOSER;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_EXECUTION_PAYLOAD_ENVELOPE;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_PROPOSER_PREFERENCES;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_PTC_ATTESTER;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_ATTESTATION_LEAVES;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_BUILDER_BID_LEAVES;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_RESERVED_LEAVES;

import java.nio.ByteOrder;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafRecord.StartLimits;
import tech.pegasys.teku.xmss.XmssConstants;

class XmssLeafRecordTest {

  private static final UInt64 FIRST_ATTESTATION_LEAF = XMSS_RESERVED_LEAVES;
  private static final UInt64 FIRST_BUILDER_BID_LEAF =
      XMSS_RESERVED_LEAVES.plus(XMSS_ATTESTATION_LEAVES);
  private static final UInt64 FIRST_PER_SLOT_LEAF =
      FIRST_BUILDER_BID_LEAF.plus(XMSS_BUILDER_BID_LEAVES);

  private static final Bytes32 ROOT_A = Bytes32.fromHexStringLenient("0xa1");
  private static final Bytes32 ROOT_B = Bytes32.fromHexStringLenient("0xb2");

  // Minimal preset: 8 slots per epoch
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final MiscHelpersPq miscHelpers =
      MiscHelpersPq.required(spec.getGenesisSpec().miscHelpers());

  @Test
  void maySign_allowsAnUnusedLeafInEveryRegion() {
    for (final UInt64 leaf :
        new UInt64[] {
          UInt64.ZERO,
          FIRST_ATTESTATION_LEAF,
          FIRST_BUILDER_BID_LEAF,
          FIRST_PER_SLOT_LEAF,
          XmssConstants.MAX_LEAF_INDEX
        }) {
      final XmssLeafRecord record = XmssLeafRecord.empty().maySign(leaf, ROOT_A).orElseThrow();
      assertThat(record.getSigningRoot(leaf)).contains(ROOT_A);
    }
  }

  @Test
  void maySign_allowsTheSameRootAgainWithoutChangingTheRecord() {
    final UInt64 leaf = FIRST_PER_SLOT_LEAF.plus(80);
    final XmssLeafRecord record = XmssLeafRecord.empty().maySign(leaf, ROOT_A).orElseThrow();

    assertThat(record.maySign(leaf, ROOT_A)).containsSame(record);
  }

  @Test
  void maySign_refusesADifferentRootAtAUsedLeaf() {
    final UInt64 leaf = FIRST_ATTESTATION_LEAF.plus(7);
    final XmssLeafRecord record = XmssLeafRecord.empty().maySign(leaf, ROOT_A).orElseThrow();
    assertThat(record.maySign(leaf, ROOT_B)).isEmpty();

    final XmssLeafRecord reserved =
        XmssLeafRecord.empty().maySign(UInt64.valueOf(3), ROOT_A).orElseThrow();
    assertThat(reserved.maySign(UInt64.valueOf(3), ROOT_B)).isEmpty();
  }

  @Test
  void maySign_rejectsLeavesBeyondTheKey() {
    assertThatThrownBy(
            () -> XmssLeafRecord.empty().maySign(XmssConstants.MAX_LEAF_INDEX.plus(1), ROOT_A))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void nextReservedLeaf_allocatesInIncreasingOrder() {
    XmssLeafRecord record = XmssLeafRecord.empty();
    assertThat(record.nextReservedLeaf()).contains(UInt64.ZERO);

    record = record.maySign(UInt64.ZERO, ROOT_A).orElseThrow();
    assertThat(record.nextReservedLeaf()).contains(UInt64.ONE);

    // A reserved leaf signed out of order moves allocation past it; lower unused leaves are skipped
    record = record.maySign(UInt64.valueOf(9), ROOT_B).orElseThrow();
    assertThat(record.nextReservedLeaf()).contains(UInt64.valueOf(10));
  }

  @Test
  void nextReservedLeaf_isEmptyOnceTheLastReservedLeafIsUsed() {
    final XmssLeafRecord record =
        XmssLeafRecord.empty().maySign(XMSS_RESERVED_LEAVES.minus(1), ROOT_A).orElseThrow();

    assertThat(record.nextReservedLeaf()).isEmpty();
  }

  @Test
  void maySign_refusesAttestationLeavesOlderThanTheWindow() {
    XmssLeafRecord record = XmssLeafRecord.empty();
    for (int epoch = 0; epoch < 100; epoch++) {
      record = record.maySign(FIRST_ATTESTATION_LEAF.plus(epoch), ROOT_A).orElseThrow();
    }

    // The newest 64 epochs keep their exact roots
    assertThat(record.maySign(FIRST_ATTESTATION_LEAF.plus(36), ROOT_A)).containsSame(record);
    assertThat(record.maySign(FIRST_ATTESTATION_LEAF.plus(36), ROOT_B)).isEmpty();
    // Older ones are refused, whatever the root
    assertThat(record.getSigningRoot(FIRST_ATTESTATION_LEAF.plus(35))).isEmpty();
    assertThat(record.maySign(FIRST_ATTESTATION_LEAF.plus(35), ROOT_A)).isEmpty();
    assertThat(record.maySign(FIRST_ATTESTATION_LEAF, ROOT_A)).isEmpty();
  }

  @Test
  void maySign_allowsPerSlotLeavesBelowOnesSignedAhead() {
    final UInt64 slot = UInt64.valueOf(1000);
    // Proposer preferences (offset 3) for a slot an epoch ahead
    XmssLeafRecord record =
        XmssLeafRecord.empty().maySign(perSlotLeaf(slot.plus(32), 3), ROOT_A).orElseThrow();

    // A payload attestation (offset 2) and a block (offset 0) for the current slot
    record = record.maySign(perSlotLeaf(slot, 2), ROOT_B).orElseThrow();
    assertThat(record.maySign(perSlotLeaf(slot, 0), ROOT_A)).isPresent();
  }

  @Test
  void maySign_keepsRegionsApart() {
    final XmssLeafRecord record =
        XmssLeafRecord.empty().maySign(FIRST_PER_SLOT_LEAF.plus(1L << 20), ROOT_A).orElseThrow();

    // A far per-slot leaf does not raise the attestation or reserved watermarks
    assertThat(record.maySign(FIRST_ATTESTATION_LEAF, ROOT_A)).isPresent();
    assertThat(record.maySign(UInt64.ZERO, ROOT_A)).isPresent();
  }

  @Test
  void toBytes_roundTrips() {
    XmssLeafRecord record = XmssLeafRecord.empty();
    record = record.maySign(UInt64.valueOf(2), ROOT_A).orElseThrow();
    for (int epoch = 0; epoch < 70; epoch++) {
      record = record.maySign(FIRST_ATTESTATION_LEAF.plus(epoch), ROOT_B).orElseThrow();
    }
    record = record.maySign(perSlotLeaf(UInt64.valueOf(12), 0), ROOT_A).orElseThrow();

    final XmssLeafRecord decoded = XmssLeafRecord.fromBytes(record.toBytes());

    assertThat(decoded).isEqualTo(record);
    assertThat(decoded.maySign(FIRST_ATTESTATION_LEAF.plus(5), ROOT_B)).isEmpty();
    assertThat(decoded.nextReservedLeaf()).contains(UInt64.valueOf(3));
    assertThat(XmssLeafRecord.fromBytes(XmssLeafRecord.empty().toBytes()))
        .isEqualTo(XmssLeafRecord.empty());
  }

  @Test
  void fromBytes_rejectsMalformedRecords() {
    final Bytes valid =
        XmssLeafRecord.empty().maySign(UInt64.valueOf(2), ROOT_A).orElseThrow().toBytes();

    assertThatThrownBy(() -> XmssLeafRecord.fromBytes(Bytes.EMPTY))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> XmssLeafRecord.fromBytes(Bytes.concatenate(Bytes.of(3), valid.slice(1))))
        .isInstanceOf(IllegalArgumentException.class);
    // A start limits flag other than 0 or 1
    assertThatThrownBy(
            () ->
                XmssLeafRecord.fromBytes(
                    Bytes.concatenate(valid.slice(0, 1), Bytes.of(2), valid.slice(2))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> XmssLeafRecord.fromBytes(valid.slice(0, valid.size() - 1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> XmssLeafRecord.fromBytes(Bytes.concatenate(valid, Bytes.of(0))))
        .isInstanceOf(IllegalArgumentException.class);
    // The reserved region's one leaf (after version, start limits flag, watermark and count)
    // replaced by an attestation leaf
    final Bytes leafOutsideRegion =
        Bytes.concatenate(
            valid.slice(0, 14),
            Bytes.ofUnsignedLong(FIRST_ATTESTATION_LEAF.longValue(), ByteOrder.LITTLE_ENDIAN),
            valid.slice(22));
    assertThatThrownBy(() -> XmssLeafRecord.fromBytes(leafOutsideRegion))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void startingAt_refusesWhatAnEarlierRecordCouldHaveSigned() {
    // Slot 21 is in epoch 2: an earlier record could have signed attestations for epoch 2,
    // preferences up to the end of epoch 3 and other messages up to slot 21
    final XmssLeafRecord record = XmssLeafRecord.startingAt(spec, UInt64.valueOf(21));

    assertThat(record.getStartLimits())
        .contains(new StartLimits(UInt64.valueOf(21), UInt64.valueOf(3), UInt64.valueOf(32)));

    assertRefused(record, miscHelpers.computeXmssAttestationLeafIndex(UInt64.valueOf(2)));
    assertAllowed(record, miscHelpers.computeXmssAttestationLeafIndex(UInt64.valueOf(3)));

    for (final UInt64 offset :
        new UInt64[] {
          LEAF_OFFSET_BEACON_PROPOSER,
          LEAF_OFFSET_AGGREGATE_AND_PROOF,
          LEAF_OFFSET_PTC_ATTESTER,
          LEAF_OFFSET_EXECUTION_PAYLOAD_ENVELOPE
        }) {
      assertRefused(record, miscHelpers.computeXmssLeafIndex(UInt64.valueOf(21), offset));
      assertAllowed(record, miscHelpers.computeXmssLeafIndex(UInt64.valueOf(22), offset));
    }

    assertRefused(
        record,
        miscHelpers.computeXmssLeafIndex(UInt64.valueOf(22), LEAF_OFFSET_PROPOSER_PREFERENCES));
    assertRefused(
        record,
        miscHelpers.computeXmssLeafIndex(UInt64.valueOf(31), LEAF_OFFSET_PROPOSER_PREFERENCES));
    assertAllowed(
        record,
        miscHelpers.computeXmssLeafIndex(UInt64.valueOf(32), LEAF_OFFSET_PROPOSER_PREFERENCES));

    // Nothing says which reserved leaves were used, and the VC never signs builder bids
    assertAllowed(record, UInt64.ZERO);
    assertAllowed(record, FIRST_BUILDER_BID_LEAF);
  }

  @Test
  void startingAt_keepsItsLimitsAfterSigning() {
    final UInt64 attestationLeaf = miscHelpers.computeXmssAttestationLeafIndex(UInt64.valueOf(3));
    final XmssLeafRecord record =
        XmssLeafRecord.startingAt(spec, UInt64.valueOf(21))
            .maySign(attestationLeaf, ROOT_A)
            .orElseThrow();

    assertThat(record.getStartLimits()).isPresent();
    assertRefused(record, miscHelpers.computeXmssAttestationLeafIndex(UInt64.valueOf(2)));
  }

  @Test
  void newRecord_hasNoLimitsBeforeGenesis() {
    final UInt64 genesisTime = UInt64.valueOf(1_000);

    assertThat(XmssLeafRecord.newRecord(spec, genesisTime, genesisTime.minus(1)))
        .isEqualTo(XmssLeafRecord.empty());
  }

  @Test
  void newRecord_startsAtTheCurrentSlotFromGenesis() {
    final UInt64 genesisTime = UInt64.valueOf(1_000);

    assertThat(XmssLeafRecord.newRecord(spec, genesisTime, genesisTime))
        .isEqualTo(XmssLeafRecord.startingAt(spec, UInt64.ZERO));
    assertThat(
            XmssLeafRecord.newRecord(
                spec, genesisTime, spec.computeTimeAtSlot(UInt64.valueOf(21), genesisTime)))
        .isEqualTo(XmssLeafRecord.startingAt(spec, UInt64.valueOf(21)));
  }

  @Test
  void toBytes_roundTripsStartLimits() {
    final XmssLeafRecord record =
        XmssLeafRecord.startingAt(spec, UInt64.valueOf(21))
            .maySign(perSlotLeaf(UInt64.valueOf(40), 0), ROOT_A)
            .orElseThrow();

    final XmssLeafRecord decoded = XmssLeafRecord.fromBytes(record.toBytes());

    assertThat(decoded).isEqualTo(record);
    assertThat(decoded.getStartLimits()).isEqualTo(record.getStartLimits());
  }

  @Test
  void fromBytes_readsVersion1RecordsWithoutStartLimits() {
    final XmssLeafRecord record =
        XmssLeafRecord.empty().maySign(UInt64.valueOf(2), ROOT_A).orElseThrow();
    final Bytes version2 = record.toBytes();
    // Version 1 has no start limits flag after the version
    final Bytes version1 = Bytes.concatenate(Bytes.of(1), version2.slice(2));

    final XmssLeafRecord decoded = XmssLeafRecord.fromBytes(version1);

    assertThat(decoded).isEqualTo(record);
    assertThat(decoded.getStartLimits()).isEmpty();
  }

  private static void assertRefused(final XmssLeafRecord record, final UInt64 leaf) {
    assertThat(record.isBeforeStart(leaf)).describedAs("leaf %s before start", leaf).isTrue();
    assertThat(record.maySign(leaf, ROOT_A)).describedAs("leaf %s", leaf).isEmpty();
  }

  private static void assertAllowed(final XmssLeafRecord record, final UInt64 leaf) {
    assertThat(record.isBeforeStart(leaf)).describedAs("leaf %s before start", leaf).isFalse();
    assertThat(record.maySign(leaf, ROOT_A)).describedAs("leaf %s", leaf).isPresent();
  }

  private static UInt64 perSlotLeaf(final UInt64 slot, final int offset) {
    return FIRST_PER_SLOT_LEAF.plus(slot.times(8)).plus(offset);
  }
}
