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

package tech.pegasys.teku.infrastructure.statediff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.List;
import java.util.Random;
import java.util.function.LongFunction;
import java.util.stream.LongStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.CopiedEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.DeltaEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.LeafEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.PatchEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.ZeroedEntry;

class TreeDiffCodecTest {

  private static final Bytes32 HASH_A = Bytes32.repeat((byte) 0xaa);
  private static final Bytes32 HASH_B = Bytes32.repeat((byte) 0xbb);

  @Test
  void roundTripsEmptyDiff() {
    final Bytes serialized = TestTreeDiffs.serialize(TestTreeDiffs.EMPTY);

    assertThat(serialized.size()).isEqualTo(7);
    final TreeDiff deserialized = TreeDiffCodec.deserialize(serialized);
    assertThat(deserialized).isEqualTo(TestTreeDiffs.EMPTY);
  }

  @Test
  void roundTripsAllSections() {
    final Bytes leafData = Bytes.wrap(sequentialBytes(40));
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(5, leafData)),
            List.of(new SupernodeEntry(3, 7, 2, HASH_A)),
            List.of(patch(3, 6, 2, 4, 3, IntList.of(1, 3))),
            List.of(new ZeroedEntry(13, HASH_B)),
            List.of(new CopiedEntry(13, 5)),
            List.of(new DeltaEntry(12, Bytes.of(1, 2, 3))));

    final TreeDiff deserialized = TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff));

    assertThat(deserialized).isEqualTo(diff);
    assertThat(TestTreeDiffs.entryCount(deserialized)).isEqualTo(6);
    assertThat(deserialized.leaves().getFirst().data()).isEqualTo(leafData);
    assertThat(deserialized.deltas().getFirst().encodedDeltas()).isEqualTo(Bytes.of(1, 2, 3));
  }

  @Test
  void ordersSupernodesByFieldThenGIndexAndPreservesRepeatedHashes() {
    final Bytes32 hashC = Bytes32.repeat((byte) 0xcc);
    final TreeDiff diff =
        new TreeDiff(
            List.of(),
            List.of(
                new SupernodeEntry(4, 40, 2, HASH_B),
                new SupernodeEntry(3, 9, 2, HASH_A),
                new SupernodeEntry(3, 7, 2, hashC),
                new SupernodeEntry(4, 41, 2, HASH_B)),
            List.of(),
            List.of(),
            List.of(),
            List.of());

    assertThat(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff)).supernodes())
        .extracting(SupernodeEntry::hash)
        .containsExactly(hashC, HASH_A, HASH_B, HASH_B);
  }

  @Test
  void rejectsCorruptLeafLengthThatConsumesAZeroDataByte() {
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(5, Bytes.ofUnsignedLong(0))),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of());
    final MutableBytes corrupted = TestTreeDiffs.serialize(diff).mutableCopy();
    // After version, count and gIndex, 87 00 would read as length 7, leaving seven zero
    // bytes with the same padded root as the original eight.
    assertThat(corrupted.get(3)).isEqualTo((byte) 8);
    corrupted.set(3, (byte) 0x87);

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Overlong varint");
  }

  @Test
  void roundTripsPatches() {
    final TreeDiff diff =
        TestTreeDiffs.onlyPatches(
            // One rewritten element
            patch(2, 1L << 20, 8, 256, 121, IntList.of(17)),
            // Rewritten and appended elements, written in index order
            patch(2, (1L << 20) + 3, 8, 200, 121, IntList.of(0, 130, 150, 199)),
            // Appended elements left unwritten, zero
            patch(2, (1L << 20) + 1, 8, 12, 121, IntList.of()),
            // Another field with another element size
            patch(7, 50, 3, 8, 32, IntList.of(7)));

    final TreeDiff deserialized = TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff));

    // Sorted by field index, then gIndex
    assertThat(deserialized.patches())
        .containsExactly(
            diff.patches().get(0),
            diff.patches().get(2),
            diff.patches().get(1),
            diff.patches().get(3));
    assertThat(TestTreeDiffs.entryCount(deserialized)).isEqualTo(4);
    assertThat(deserialized.supernodes()).isEmpty();
  }

  @Test
  void rejectsPatchWritingAnElementBeyondItsCount() {
    final Bytes serialized =
        TestTreeDiffs.serialize(TestTreeDiffs.onlyPatches(patch(2, 8, 2, 3, 4, IntList.of(2))));
    // version, leaf count, supernode groups, patch groups, field index, entry count, gIndex delta,
    // depth, element size, element count 3
    final int elementCountOffset = 9;
    assertThat(serialized.get(elementCountOffset)).isEqualTo((byte) 3);
    final MutableBytes corrupted = serialized.mutableCopy();
    corrupted.set(elementCountOffset, (byte) 2);

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("element 2");
  }

  @Test
  void patchEntryRejectsInconsistentContent() {
    assertThatThrownBy(() -> patch(2, 8, 2, 5, 4, IntList.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> patch(2, 8, 2, 4, 4, IntList.of(2, 2)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> patch(2, 8, 2, 4, 0, IntList.of(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> patch(2, 8, 31, 4, 4, IntList.of(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new PatchEntry(2, 8, 2, 4, 4, IntList.of(1), Bytes.wrap(sequentialBytes(5))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void sortsLeavesByGIndex() {
    final TreeDiff diff =
        new TreeDiff(
            List.of(
                new LeafEntry(13, Bytes.of(13)),
                new LeafEntry(5, Bytes.of(5)),
                new LeafEntry(7, Bytes.of(7))),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of());

    final TreeDiff deserialized = TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff));

    assertThat(deserialized.leaves())
        .containsExactly(
            new LeafEntry(5, Bytes.of(5)),
            new LeafEntry(7, Bytes.of(7)),
            new LeafEntry(13, Bytes.of(13)));
  }

  @Test
  void rejectsUnknownVersion() {
    // Versions 1 and 2 too: a database holding them is rejected when it is opened
    for (final int version : List.of(1, 2, 4)) {
      final MutableBytes serialized = TestTreeDiffs.serialize(TestTreeDiffs.EMPTY).mutableCopy();
      serialized.set(0, (byte) version);

      assertThatThrownBy(() -> TreeDiffCodec.deserialize(serialized))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("Unknown tree diff version " + version);
    }
  }

  @Test
  void writesVersionThree() {
    assertThat(TestTreeDiffs.serialize(sampleDiff()).get(0)).isEqualTo((byte) 3);
  }

  @Test
  void rejectsTruncatedInputAtEveryOffset() {
    final Bytes serialized =
        TestTreeDiffs.serialize(
            new TreeDiff(
                List.of(new LeafEntry(5, Bytes.of(1, 2, 3))),
                List.of(new SupernodeEntry(3, 7, 2, HASH_A)),
                List.of(
                    patch(3, 6, 2, 4, 3, IntList.of(0, 3)),
                    patch(3, 9, 2, 1, 3, IntList.of()),
                    patch(5, 4, 1, 2, 7, IntList.of(1))),
                List.of(new ZeroedEntry(13, HASH_B)),
                List.of(new CopiedEntry(13, 5)),
                List.of(
                    new DeltaEntry(12, Bytes.wrap(sequentialBytes(300))),
                    new DeltaEntry(14, Bytes.EMPTY),
                    new DeltaEntry(21, Bytes.of(1, 2, 3)))));

    for (int length = 0; length < serialized.size(); length++) {
      final Bytes truncated = serialized.slice(0, length);
      assertThatThrownBy(() -> TreeDiffCodec.deserialize(truncated))
          .describedAs("truncated to %s of %s bytes", length, serialized.size())
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void reportsTheEncodedBytesOfEachSection() {
    for (final int prefixLength : List.of(0, 91)) {
      final TreeDiffCodec.Encoded encoded = TreeDiffCodec.encode(sampleDiff(), prefixLength);
      final TreeDiffCodec.SectionBytes sections = encoded.sectionBytes();

      // The sections follow the version byte and fill the rest of the payload
      assertThat(
              sections.leaves()
                  + sections.supernodes()
                  + sections.patches()
                  + sections.zeroed()
                  + sections.copied()
                  + sections.deltas())
          .isEqualTo(encoded.payload().size() - 1);
      // Count, gIndex delta, length, 3 data bytes
      assertThat(sections.leaves()).isEqualTo(6);
      // Group count, field index, entry count, gIndex delta, depth, hash
      assertThat(sections.supernodes()).isEqualTo(5 + 32);
      // Count, gIndex delta, zero root
      assertThat(sections.zeroed()).isEqualTo(2 + 32);
      // Count, target and source gIndex deltas
      assertThat(sections.copied()).isEqualTo(3);
    }
    final TreeDiffCodec.SectionBytes empty =
        TreeDiffCodec.encode(TestTreeDiffs.EMPTY, 0).sectionBytes();
    assertThat(empty).isEqualTo(new TreeDiffCodec.SectionBytes(1, 1, 1, 1, 1, 1));
  }

  @Test
  void readsPayloadViewInPlace() {
    final Bytes serialized = TestTreeDiffs.serialize(sampleDiff());
    final byte[] record = Bytes.concatenate(Bytes.of(7, 7, 7), serialized, Bytes.of(9)).toArray();

    final Bytes view = TreeDiffCodec.payloadView(record, 3, serialized.size());

    assertThat(view).isEqualTo(serialized);
    assertThat(TreeDiffCodec.deserialize(view)).isEqualTo(sampleDiff());
    // Read in place: the leaf data, after the version, the leaf count, the gIndex and the length,
    // is a view of the record
    final TreeDiff read = TreeDiffCodec.deserialize(view);
    record[3 + 4] = 42;
    assertThat(read.leaves().getFirst().data()).isEqualTo(Bytes.of(42, 2, 3));
    assertThat(TreeDiffCodec.payloadView(record, record.length, 0)).isEqualTo(Bytes.EMPTY);
  }

  @Test
  void roundTripsZeroLengthLeafAtTheEndOfTheLeavesAndRejectsItsTruncation() {
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(5, Bytes.of(1)), new LeafEntry(9, Bytes.EMPTY)),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of());
    final Bytes serialized = TestTreeDiffs.serialize(diff);

    assertThat(TreeDiffCodec.deserialize(serialized)).isEqualTo(diff);
    // version, leaf count, gIndex delta 5, length 1, data, gIndex delta 4, length 0
    final Bytes endingWithEmptyLeaf = serialized.slice(0, 7);
    assertThat(endingWithEmptyLeaf.get(6)).isZero();
    for (int length = 0; length < serialized.size(); length++) {
      final Bytes truncated = serialized.slice(0, length);
      assertThatThrownBy(() -> TreeDiffCodec.deserialize(truncated))
          .describedAs("truncated to %s of %s bytes", length, serialized.size())
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void roundTripsDeltaBlocks() {
    final Random random = new Random(7);
    final long[] randomBase = new long[10_000];
    final long[] randomTarget = new long[10_003];
    for (int i = 0; i < randomBase.length; i++) {
      randomBase[i] = random.nextLong();
    }
    for (int i = 0; i < randomTarget.length; i++) {
      randomTarget[i] = random.nextLong();
    }
    final List<Bytes> blocks =
        List.of(
            Bytes.EMPTY,
            UInt64DeltaCodec.encode(new long[0], new long[] {42L}),
            UInt64DeltaCodec.encode(new long[2_000_000], new long[2_000_000]),
            UInt64DeltaCodec.encode(randomBase, randomTarget));
    for (final Bytes block : blocks) {
      final TreeDiff diff = TestTreeDiffs.onlyDeltas(new DeltaEntry(4, block));

      final TreeDiff deserialized = TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff));

      assertThat(deserialized).describedAs("block of %s bytes", block.size()).isEqualTo(diff);
    }
  }

  @Test
  void compressesZeroDeltaBlock() {
    final Bytes zeros = UInt64DeltaCodec.encode(new long[2_000_000], new long[2_000_000]);
    final TreeDiff diff = TestTreeDiffs.onlyDeltas(new DeltaEntry(21, zeros));

    final TreeDiffCodec.Encoded encoded = TreeDiffCodec.encode(diff, 0);

    assertThat(zeros.size()).isGreaterThan(2_000_000);
    assertThat(encoded.sectionBytes().deltas()).isLessThan(1_024);
    assertThat(encoded.payload()).isEqualTo(TestTreeDiffs.serialize(diff));
    assertThat(encoded.payload().size()).isLessThan(1_100);
  }

  @Test
  void rejectsDeltaBlockWhoseRawLengthDoesNotMatch() {
    final TreeDiff diff =
        TestTreeDiffs.onlyDeltas(new DeltaEntry(4, Bytes.wrap(sequentialBytes(100))));
    final Bytes serialized = TestTreeDiffs.serialize(diff);
    // version, leaf count, supernode groups, patch groups, zeroed count, copied count, delta count,
    // field index, then the raw length 100, a one-byte varint
    final int rawLengthOffset = 8;
    assertThat(serialized.get(rawLengthOffset)).isEqualTo((byte) 100);
    final MutableBytes corrupted = serialized.mutableCopy();
    corrupted.set(rawLengthOffset, (byte) 101);

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("101");
  }

  @Test
  void rejectsCorruptDeltaFrameHeader() {
    final TreeDiff diff = TestTreeDiffs.onlyDeltas(new DeltaEntry(4, Bytes.of(1, 2, 3)));
    final MutableBytes corrupted = TestTreeDiffs.serialize(diff).mutableCopy();
    // The field index and both lengths fit in one byte. Damage the zstd magic number.
    final int frameStart = 10;
    assertThat(corrupted.slice(frameStart, 4)).isEqualTo(Bytes.fromHexString("0x28b52ffd"));
    corrupted.set(frameStart, (byte) 0);

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Corrupt zstd frame header for deltas of field 4");
  }

  @Test
  void rejectsCorruptCompressedDeltaBlock() {
    final TreeDiff diff =
        TestTreeDiffs.onlyDeltas(new DeltaEntry(4, Bytes.wrap(sequentialBytes(1_000))));
    final Bytes serialized = TestTreeDiffs.serialize(diff);
    final MutableBytes corrupted = serialized.mutableCopy();
    // The last bytes of the compressed block, past its frame header
    for (int i = serialized.size() - 8; i < serialized.size(); i++) {
      corrupted.set(i, (byte) 0xff);
    }

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Corrupt zstd frame body for deltas of field 4");
  }

  @Test
  void rejectsTrailingBytes() {
    final Bytes serialized = Bytes.concatenate(TestTreeDiffs.serialize(sampleDiff()), Bytes.of(0));

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(serialized))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void roundTripsLargeGIndexes() {
    final long large = 1L << 40;
    final long largest = Long.MAX_VALUE >>> 1;
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(large, Bytes.of(1)), new LeafEntry(largest, Bytes.of(2))),
            List.of(
                new SupernodeEntry(4, large, 3, HASH_A), new SupernodeEntry(4, largest, 3, HASH_B)),
            List.of(
                patch(4, large + 1, 30, 1 << 30, 2, IntList.of(0, (1 << 30) - 1)),
                patch(4, largest - 1, 3, 8, 2, IntList.of(5))),
            List.of(new ZeroedEntry(large, HASH_A), new ZeroedEntry(largest, HASH_B)),
            List.of(new CopiedEntry(largest, large)),
            List.of());

    assertThat(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff))).isEqualTo(diff);
  }

  @Test
  void roundTripsTheSmallestAndTheLargestGIndex() {
    // 1 is the root, which is the only field of a container of one
    final long smallest = 1;
    final long largest = Long.MAX_VALUE;
    final TreeDiff diff =
        new TreeDiff(
            List.of(new LeafEntry(smallest, Bytes.of(1)), new LeafEntry(largest, Bytes.of(2))),
            List.of(
                new SupernodeEntry(4, smallest, 3, HASH_A),
                new SupernodeEntry(4, largest, 3, HASH_B)),
            List.of(
                patch(4, smallest, 3, 8, 2, IntList.of(5)),
                patch(4, largest, 3, 8, 2, IntList.of(5))),
            List.of(new ZeroedEntry(smallest, HASH_A), new ZeroedEntry(largest, HASH_B)),
            List.of(new CopiedEntry(smallest, largest), new CopiedEntry(largest, smallest)),
            List.of());

    assertThat(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff))).isEqualTo(diff);
  }

  @Test
  void rejectsAGIndexDeltaThatOverflows() {
    // The encoder writes the gIndexes of a section in ascending order, each as its distance from
    // the one before. A distance of 2^64 - 1 after gIndex 5 would wrap around to gIndex 4
    final List<LongFunction<TreeDiff>> sections =
        List.of(
            second ->
                new TreeDiff(
                    List.of(new LeafEntry(5, Bytes.of(1)), new LeafEntry(second, Bytes.of(2))),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of()),
            second ->
                new TreeDiff(
                    List.of(),
                    List.of(
                        new SupernodeEntry(4, 5, 3, HASH_A),
                        new SupernodeEntry(4, second, 3, HASH_B)),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of()),
            second ->
                TestTreeDiffs.onlyPatches(
                    patch(4, 5, 3, 8, 2, IntList.of(5)), patch(4, second, 3, 8, 2, IntList.of(5))),
            second ->
                new TreeDiff(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(new ZeroedEntry(5, HASH_A), new ZeroedEntry(second, HASH_B)),
                    List.of(),
                    List.of()));
    final byte[] overflowingDelta = new byte[VarInts.MAX_VARINT_BYTES];
    assertThat(VarInts.writeUnsigned(overflowingDelta, 0, -1L)).isEqualTo(overflowingDelta.length);
    for (final LongFunction<TreeDiff> section : sections) {
      // The distance to the second gIndex is the first byte that differs with that gIndex
      final Bytes valid = TestTreeDiffs.serialize(section.apply(6));
      final Bytes other = TestTreeDiffs.serialize(section.apply(7));
      final int deltaOffset = valid.commonPrefixLength(other);
      assertThat(valid.get(deltaOffset)).isEqualTo((byte) 1);
      final Bytes serialized =
          Bytes.concatenate(
              valid.slice(0, deltaOffset),
              Bytes.wrap(overflowingDelta),
              valid.slice(deltaOffset + 1));

      assertThatThrownBy(() -> TreeDiffCodec.deserialize(serialized))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("gIndex delta 18446744073709551615 after gIndex 5 overflows");
    }
  }

  @Test
  void storesTheCopiesOfAShiftedQueueInTwoBytesEach() {
    // The elements of a queue that dropped its first 12, deep enough for a gIndex to take 5 bytes
    final long firstGIndex = 1L << 34;
    final int count = 1_000;
    final TreeDiff diff =
        onlyCopied(
            LongStream.range(firstGIndex, firstGIndex + count)
                .mapToObj(target -> new CopiedEntry(target, target + 12))
                .toArray(CopiedEntry[]::new));

    final TreeDiffCodec.Encoded encoded = TreeDiffCodec.encode(diff, 0);

    assertThat(TreeDiffCodec.deserialize(encoded.payload())).isEqualTo(diff);
    // The count takes 2 bytes, the first target, a delta from 0, 6 and its source 1
    assertThat(encoded.sectionBytes().copied()).isEqualTo(2 + 7 + 2 * (count - 1));
  }

  @Test
  void keepsTheOrderOfCopiesAcrossFields() {
    // As the differ walks the fields: targets ascend within a queue but not from one to the next,
    // and a whole field is copied from one before or after it
    final TreeDiff diff =
        onlyCopied(
            new CopiedEntry(1L << 40, (1L << 40) + 3),
            new CopiedEntry((1L << 40) + 1, (1L << 40) + 4),
            new CopiedEntry(70, 69),
            new CopiedEntry(1L << 33, (1L << 33) + 20_000),
            new CopiedEntry((1L << 33) + 7, (1L << 33) + 20_007),
            new CopiedEntry(65, 90),
            new CopiedEntry(65, 65));

    assertThat(TreeDiffCodec.deserialize(TestTreeDiffs.serialize(diff))).isEqualTo(diff);
  }

  @Test
  void pinsTheBytesOfTheCopiedSection() {
    // A round trip does not notice the encoder and the decoder changing together: when these bytes
    // change, the payload version and the database format version must change too
    final TreeDiff diff =
        onlyCopied(new CopiedEntry(300, 302), new CopiedEntry(301, 303), new CopiedEntry(70, 69));
    final Bytes expected =
        Bytes.concatenate(
            // version, leaf count, supernode groups, patch groups, zeroed count, copied count
            Bytes.of(3, 0, 0, 0, 0, 3),
            // Zigzag-mapped varints: target +300, source +2
            Bytes.of(0xd8, 0x04, 0x04),
            // target +1, source +2
            Bytes.of(0x02, 0x04),
            // target -231, source -1
            Bytes.of(0xcd, 0x03, 0x01),
            // delta count
            Bytes.of(0));

    assertThat(TestTreeDiffs.serialize(diff)).isEqualTo(expected);
    assertThat(TreeDiffCodec.deserialize(expected)).isEqualTo(diff);
  }

  @Test
  void rejectsACopiedGIndexDeltaThatLeavesTheValidRange() {
    final byte[] largestDelta = new byte[VarInts.MAX_VARINT_BYTES];
    assertThat(VarInts.writeSigned(largestDelta, 0, Long.MAX_VALUE)).isEqualTo(largestDelta.length);
    final Bytes serialized = TestTreeDiffs.serialize(onlyCopied(new CopiedEntry(5, 6)));
    // version, leaf count, supernode groups, patch groups, zeroed count, copied count, then the
    // target delta 5 and the source delta 1, zigzag-mapped, and the delta count
    final int targetOffset = 6;
    assertThat(serialized.slice(targetOffset)).isEqualTo(Bytes.of(10, 2, 0));

    // A target at 0, a source at 0 and a source past the largest gIndex
    assertRejectsCopied(serialized, targetOffset, Bytes.of(0), 0);
    assertRejectsCopied(serialized, targetOffset + 1, Bytes.of(9), 0);
    assertRejectsCopied(serialized, targetOffset + 1, Bytes.wrap(largestDelta), Long.MIN_VALUE + 4);
  }

  private static void assertRejectsCopied(
      final Bytes serialized, final int offset, final Bytes delta, final long gIndex) {
    final Bytes corrupted =
        Bytes.concatenate(serialized.slice(0, offset), delta, serialized.slice(offset + 1));

    assertThatThrownBy(() -> TreeDiffCodec.deserialize(corrupted))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Invalid gIndex " + gIndex);
  }

  @Test
  void rejectsGIndexesOfNoTreeNode() {
    // The encoder writes the entries it is given, so it makes the payloads a decoder must reject
    for (final long gIndex : List.of(0L, -1L, Long.MIN_VALUE, Long.MIN_VALUE + 5)) {
      final List<TreeDiff> diffs =
          List.of(
              new TreeDiff(
                  List.of(new LeafEntry(gIndex, Bytes.of(1)), new LeafEntry(5, Bytes.of(2))),
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of()),
              new TreeDiff(
                  List.of(),
                  List.of(
                      new SupernodeEntry(4, gIndex, 3, HASH_A),
                      new SupernodeEntry(4, 5, 3, HASH_B)),
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of()),
              TestTreeDiffs.onlyPatches(
                  patch(4, gIndex, 3, 8, 2, IntList.of(5)), patch(4, 5, 3, 8, 2, IntList.of(5))),
              new TreeDiff(
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(new ZeroedEntry(gIndex, HASH_A), new ZeroedEntry(5, HASH_B)),
                  List.of(),
                  List.of()),
              new TreeDiff(
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(new CopiedEntry(gIndex, 5)),
                  List.of()),
              new TreeDiff(
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(),
                  List.of(new CopiedEntry(5, gIndex)),
                  List.of()));
      for (final TreeDiff diff : diffs) {
        final Bytes serialized = TestTreeDiffs.serialize(diff);

        assertThatThrownBy(() -> TreeDiffCodec.deserialize(serialized))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Invalid gIndex " + gIndex);
      }
    }
  }

  @Test
  void rejectsNegativePrefixLength() {
    assertThatThrownBy(() -> TreeDiffCodec.encode(sampleDiff(), -1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Negative prefix length -1");
    assertThatThrownBy(() -> TreeDiffCodec.encode(TestTreeDiffs.EMPTY, Integer.MIN_VALUE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Negative prefix length " + Integer.MIN_VALUE);
  }

  private static TreeDiff sampleDiff() {
    return new TreeDiff(
        List.of(new LeafEntry(5, Bytes.of(1, 2, 3))),
        List.of(new SupernodeEntry(3, 7, 2, HASH_A)),
        List.of(patch(3, 6, 2, 4, 3, IntList.of(2))),
        List.of(new ZeroedEntry(13, HASH_B)),
        List.of(new CopiedEntry(13, 5)),
        List.of(new DeltaEntry(12, Bytes.of(1, 2, 3))));
  }

  private static TreeDiff onlyCopied(final CopiedEntry... entries) {
    return new TreeDiff(List.of(), List.of(), List.of(), List.of(), List.of(entries), List.of());
  }

  /** A patch whose written elements hold distinct bytes. */
  private static PatchEntry patch(
      final int fieldIndex,
      final long gIndex,
      final int depth,
      final int elementCount,
      final int elementSize,
      final IntList elementIndices) {
    final byte[] elements = new byte[elementIndices.size() * elementSize];
    for (int i = 0; i < elements.length; i++) {
      elements[i] = (byte) (gIndex + i);
    }
    return new PatchEntry(
        fieldIndex, gIndex, depth, elementCount, elementSize, elementIndices, Bytes.wrap(elements));
  }

  private static byte[] sequentialBytes(final int length) {
    final byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) i;
    }
    return bytes;
  }
}
