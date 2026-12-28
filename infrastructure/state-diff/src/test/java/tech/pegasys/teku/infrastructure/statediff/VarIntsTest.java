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

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class VarIntsTest {

  @Test
  void roundTripsUnsignedBoundaries() {
    final long[] values = {0L, 127L, 128L, 16383L, 16384L, Long.MAX_VALUE, Long.MIN_VALUE, -1L};
    for (final long value : values) {
      final byte[] out = new byte[VarInts.MAX_VARINT_BYTES];
      final int length = VarInts.writeUnsigned(out, 0, value);
      assertThat(length).isEqualTo(VarInts.unsignedLength(value));
      final ByteBuffer in = ByteBuffer.wrap(out, 0, length);
      assertThat(VarInts.readUnsigned(in)).isEqualTo(value);
      assertThat(in.hasRemaining()).isFalse();
    }
  }

  @Test
  void roundTripsSignedBoundaries() {
    final long[] values = {0L, 1L, -1L, 63L, -64L, 64L, Long.MIN_VALUE, Long.MAX_VALUE};
    for (final long value : values) {
      final byte[] out = new byte[VarInts.MAX_VARINT_BYTES];
      final int length = VarInts.writeSigned(out, 0, value);
      assertThat(length).isEqualTo(VarInts.unsignedLength(VarInts.zigzagEncode(value)));
      final ByteBuffer in = ByteBuffer.wrap(out, 0, length);
      assertThat(VarInts.readSigned(in)).isEqualTo(value);
      assertThat(in.hasRemaining()).isFalse();
    }
  }

  @Test
  void zigzagKnownValues() {
    assertThat(VarInts.zigzagEncode(0L)).isEqualTo(0L);
    assertThat(VarInts.zigzagEncode(-1L)).isEqualTo(1L);
    assertThat(VarInts.zigzagEncode(1L)).isEqualTo(2L);
    assertThat(VarInts.zigzagEncode(-2L)).isEqualTo(3L);
    assertThat(VarInts.zigzagEncode(2147483647L)).isEqualTo(4294967294L);
    assertThat(VarInts.zigzagEncode(-2147483648L)).isEqualTo(4294967295L);

    assertThat(VarInts.zigzagDecode(0L)).isEqualTo(0L);
    assertThat(VarInts.zigzagDecode(1L)).isEqualTo(-1L);
    assertThat(VarInts.zigzagDecode(2L)).isEqualTo(1L);
    assertThat(VarInts.zigzagDecode(3L)).isEqualTo(-2L);
    assertThat(VarInts.zigzagDecode(4294967294L)).isEqualTo(2147483647L);
    assertThat(VarInts.zigzagDecode(4294967295L)).isEqualTo(-2147483648L);
  }

  @Test
  void encodingSizes() {
    assertThat(unsignedEncodedSize(0L)).isEqualTo(1);
    assertThat(unsignedEncodedSize(127L)).isEqualTo(1);
    assertThat(unsignedEncodedSize(128L)).isEqualTo(2);
    assertThat(unsignedEncodedSize(16383L)).isEqualTo(2);
    assertThat(unsignedEncodedSize(16384L)).isEqualTo(3);
    assertThat(unsignedEncodedSize(Long.MAX_VALUE)).isEqualTo(9);
    assertThat(unsignedEncodedSize(-1L)).isEqualTo(10);
    for (int bits = 0; bits < Long.SIZE; bits++) {
      final long value = 1L << bits;
      assertThat(VarInts.unsignedLength(value)).isEqualTo(unsignedEncodedSize(value));
      assertThat(VarInts.unsignedLength(value - 1)).isEqualTo(unsignedEncodedSize(value - 1));
    }
  }

  @Test
  void rejectsTruncatedInput() {
    assertThatThrownBy(() -> VarInts.readUnsigned(ByteBuffer.wrap(new byte[] {(byte) 0x80})))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsBitsBeyondBit63() {
    final byte[] bytes = new byte[VarInts.MAX_VARINT_BYTES];
    Arrays.fill(bytes, (byte) 0x80);
    bytes[bytes.length - 1] = 2;

    assertThatThrownBy(() -> VarInts.readUnsigned(ByteBuffer.wrap(bytes)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Varint exceeds 64 bits");
  }

  @Test
  void rejectsRedundantFinalZeroGroup() {
    assertThatThrownBy(() -> VarInts.readUnsigned(ByteBuffer.wrap(new byte[] {(byte) 0x87, 0})))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Overlong varint");
  }

  @Test
  void rejectsMoreThanTenBytes() {
    final byte[] eleven = new byte[11];
    Arrays.fill(eleven, (byte) 0x80);
    final ByteBuffer in = ByteBuffer.wrap(eleven);

    assertThatThrownBy(() -> VarInts.readUnsigned(in))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Varint longer than 10 bytes");
    assertThat(in.position()).isEqualTo(10);
  }

  private static int unsignedEncodedSize(final long value) {
    return VarInts.writeUnsigned(new byte[VarInts.MAX_VARINT_BYTES], 0, value);
  }
}
