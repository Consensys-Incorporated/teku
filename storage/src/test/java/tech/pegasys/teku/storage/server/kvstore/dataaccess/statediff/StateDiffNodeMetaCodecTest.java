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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class StateDiffNodeMetaCodecTest {

  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalElectra());

  @Test
  void encodesSeventyEightBytesAtTheSpecOffsets() {
    final Bytes32 stateRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final StateDiffNodeMeta meta =
        new StateDiffNodeMeta(
            UInt64.valueOf(0x0102030405060708L), stateRoot, 5, parentRoot, 0xa1b2c3d4);
    final Bytes encoded = StateDiffNodeMetaCodec.encode(meta);
    assertThat(encoded.size()).isEqualTo(78);
    assertThat(encoded.get(0)).isEqualTo((byte) 3);
    assertThat(encoded.slice(1, 8)).isEqualTo(Bytes.fromHexString("0x0102030405060708"));
    assertThat(encoded.slice(9, 32)).isEqualTo(stateRoot);
    assertThat(encoded.get(41)).isEqualTo((byte) 5);
    assertThat(encoded.slice(42, 32)).isEqualTo(parentRoot);
    assertThat(encoded.slice(74, 4)).isEqualTo(Bytes.fromHexString("0xa1b2c3d4"));
    assertThat(StateDiffNodeMetaCodec.decode(encoded)).isEqualTo(meta);
  }

  @Test
  void roundTripsTheExtremesOfEachField() {
    final StateDiffNodeMeta meta =
        new StateDiffNodeMeta(UInt64.MAX_VALUE, Bytes32.ZERO, 255, Bytes32.ZERO, -1);

    assertThat(StateDiffNodeMetaCodec.decode(StateDiffNodeMetaCodec.encode(meta))).isEqualTo(meta);
  }

  @Test
  void rejectsALevelThatIsNotOneUnsignedByte() {
    for (final int level : new int[] {-1, 256}) {
      final StateDiffNodeMeta meta =
          new StateDiffNodeMeta(UInt64.ONE, Bytes32.ZERO, level, Bytes32.ZERO, 0);
      assertThatThrownBy(() -> StateDiffNodeMetaCodec.encode(meta))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void rejectsAnotherVersionOrLength() {
    final Bytes valid = StateDiffNodeMetaCodec.encode(anyMeta());
    final MutableBytes otherVersion = valid.mutableCopy();
    otherVersion.set(0, (byte) 2);
    assertThatThrownBy(() -> StateDiffNodeMetaCodec.decode(otherVersion))
        .isInstanceOf(StateDiffVerificationException.class);
    // Built from a valid encoding, so that only the length is wrong
    assertThatThrownBy(() -> StateDiffNodeMetaCodec.decode(valid.slice(0, 77)))
        .isInstanceOf(StateDiffVerificationException.class);
    assertThatThrownBy(() -> StateDiffNodeMetaCodec.decode(Bytes.concatenate(valid, Bytes.of(0))))
        .isInstanceOf(StateDiffVerificationException.class);
    assertThatThrownBy(() -> StateDiffNodeMetaCodec.decode(Bytes.EMPTY))
        .isInstanceOf(StateDiffVerificationException.class);
  }

  @Test
  void decodedRootsDoNotShareTheEncodedArray() {
    // A root kept after decoding (verify keeps every parent root) must not retain the value
    final StateDiffNodeMeta meta = anyMeta();
    final byte[] array = StateDiffNodeMetaCodec.encode(meta).toArray();

    final StateDiffNodeMeta decoded = StateDiffNodeMetaCodec.decode(Bytes.wrap(array));
    Arrays.fill(array, (byte) 0xff);

    assertThat(decoded.stateRoot()).isEqualTo(meta.stateRoot());
    assertThat(decoded.parentNodeRoot()).isEqualTo(meta.parentNodeRoot());
  }

  @Test
  void snapshotIsAZeroParent() {
    final StateDiffNodeMeta snapshot =
        new StateDiffNodeMeta(UInt64.ONE, dataStructureUtil.randomBytes32(), 0, Bytes32.ZERO, 0);

    assertThat(snapshot.snapshot()).isTrue();
    assertThat(anyMeta().snapshot()).isFalse();
  }

  private StateDiffNodeMeta anyMeta() {
    return new StateDiffNodeMeta(
        UInt64.valueOf(1_234_567),
        dataStructureUtil.randomBytes32(),
        5,
        dataStructureUtil.randomBytes32(),
        0x01020304);
  }
}
