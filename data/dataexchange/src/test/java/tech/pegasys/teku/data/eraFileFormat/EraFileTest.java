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

package tech.pegasys.teku.data.eraFileFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.airlift.compress.v3.snappy.SnappyCompressor;
import io.airlift.compress.v3.snappy.SnappyFramedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class EraFileTest {
  private static final byte[] VERSION_ENTRY_TYPE = {'e', '2'};

  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final int slotsPerHistoricalRoot =
      spec.getGenesisSpecConfig().getSlotsPerHistoricalRoot();
  private final UInt64 eraStartSlot = UInt64.valueOf(slotsPerHistoricalRoot);
  private final UInt64 stateSlot = eraStartSlot.plus(slotsPerHistoricalRoot);

  @TempDir Path tempDir;

  @Test
  void shouldVerifyEraWhoseFirstSlotIsEmpty() throws IOException {
    // Slot 0 of the era is empty, slot 1 holds a block, slot 2 is empty again
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(eraStartSlot.plus(1));
    final Bytes32 rootBeforeEra = dataStructureUtil.randomBytes32();
    final BeaconState state =
        stateWithBlockRoots(List.of(rootBeforeEra, block.getRoot(), block.getRoot()));

    final EraFile eraFile = writeEraFile(state, block, 3);

    assertThatNoException().isThrownBy(() -> eraFile.verifyFile(null));
    assertThat(eraFile.getLastBlock()).isEqualTo(block);
  }

  @Test
  void shouldRejectEmptySlotWhoseRootDiffersFromPreviousSlot() throws IOException {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(eraStartSlot.plus(1));
    final BeaconState state =
        stateWithBlockRoots(
            List.of(
                dataStructureUtil.randomBytes32(),
                block.getRoot(),
                dataStructureUtil.randomBytes32()));

    final EraFile eraFile = writeEraFile(state, block, 3);

    assertThatThrownBy(() -> eraFile.verifyFile(null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(
            "Empty slot %s did not repeat the root of the previous slot in the reference state.",
            eraStartSlot.plus(2));
  }

  @Test
  void shouldCheckEmptyFirstSlotAgainstLastBlockOfPreviousArchive() throws IOException {
    final SignedBeaconBlock previousArchiveLastBlock =
        dataStructureUtil.randomSignedBeaconBlock(eraStartSlot.minus(1));
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlock(
            eraStartSlot.plus(1).longValue(), previousArchiveLastBlock.getRoot());
    final BeaconState state =
        stateWithBlockRoots(
            List.of(previousArchiveLastBlock.getRoot(), block.getRoot(), block.getRoot()));

    final EraFile eraFile = writeEraFile(state, block, 3);

    assertThatNoException().isThrownBy(() -> eraFile.verifyFile(previousArchiveLastBlock));
    assertThatThrownBy(
            () -> eraFile.verifyFile(dataStructureUtil.randomSignedBeaconBlock(eraStartSlot)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(
            "Empty slot %s did not repeat the root of the last block of the previous archive.",
            eraStartSlot);
  }

  @Test
  void shouldRejectBlockAtIndexOfAnotherSlot() throws IOException {
    // The index entry for the second slot of the era holds the block of the third slot, whose
    // root matches the reference state at its own slot
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(eraStartSlot.plus(2));
    final BeaconState state =
        stateWithBlockRoots(
            List.of(dataStructureUtil.randomBytes32(), block.getRoot(), block.getRoot()));

    final EraFile eraFile = writeEraFile(state, block, 3);

    assertThatThrownBy(() -> eraFile.verifyFile(null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(
            "Block index entry for slot %s holds a block for slot %s.",
            eraStartSlot.plus(1), eraStartSlot.plus(2));
  }

  private BeaconState stateWithBlockRoots(final List<Bytes32> roots) {
    return dataStructureUtil
        .randomBeaconState(stateSlot)
        .updated(
            mutableState -> {
              for (int i = 0; i < roots.size(); i++) {
                mutableState
                    .getBlockRoots()
                    .setElement(
                        eraStartSlot.plus(i).mod(slotsPerHistoricalRoot).intValue(), roots.get(i));
              }
            });
  }

  // Writes an era file whose block index covers `count` slots from the era start, with `block` at
  // the second slot and every other slot empty, followed by the state and its index.
  private EraFile writeEraFile(
      final BeaconState state, final SignedBeaconBlock block, final int count) throws IOException {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeEntry(out, VERSION_ENTRY_TYPE, new byte[0]);
    final long blockPosition = out.size();
    writeEntry(out, ReadEntry.BLOCK_ENTRY_TYPE, compress(block.sszSerialize()));
    final long statePosition = out.size();
    writeEntry(out, ReadEntry.STATE_ENTRY_TYPE, compress(state.sszSerialize()));

    final long blockIndexPosition = out.size();
    final long[] blockOffsets = new long[count];
    for (int i = 0; i < count; i++) {
      // An empty slot points to the start of the file
      blockOffsets[i] = i == 1 ? blockPosition - blockIndexPosition : -blockIndexPosition;
    }
    writeEntry(out, ReadEntry.INDEX_ENTRY_TYPE, slotIndex(eraStartSlot, blockOffsets));

    final long stateIndexPosition = out.size();
    writeEntry(
        out,
        ReadEntry.INDEX_ENTRY_TYPE,
        slotIndex(stateSlot, new long[] {statePosition - stateIndexPosition}));

    final Path path = tempDir.resolve("minimal-00002-00000000.era");
    Files.write(path, out.toByteArray());
    final EraFile eraFile = new EraFile(path, spec);
    eraFile.readEraFile();
    return eraFile;
  }

  private static byte[] slotIndex(final UInt64 startSlot, final long[] offsets) {
    final ByteBuffer data =
        ByteBuffer.allocate(8 * offsets.length + 16).order(ByteOrder.LITTLE_ENDIAN);
    data.putLong(startSlot.longValue());
    for (final long offset : offsets) {
      data.putLong(offset);
    }
    data.putLong(offsets.length);
    return data.array();
  }

  private static byte[] compress(final Bytes ssz) throws IOException {
    final ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    try (SnappyFramedOutputStream snappy =
        new SnappyFramedOutputStream(SnappyCompressor.create(), compressed)) {
      snappy.write(ssz.toArrayUnsafe());
    }
    return compressed.toByteArray();
  }

  private static void writeEntry(
      final ByteArrayOutputStream out, final byte[] type, final byte[] data) {
    final ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
    header.put(type);
    header.putInt(data.length);
    header.putShort((short) 0);
    out.writeBytes(header.array());
    out.writeBytes(data);
  }
}
