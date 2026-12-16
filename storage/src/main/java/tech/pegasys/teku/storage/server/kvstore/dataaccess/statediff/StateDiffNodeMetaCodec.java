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

import static com.google.common.base.Preconditions.checkArgument;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * Binary encoding of a {@link StateDiffNodeMeta}.
 *
 * <p>Layout, {@value #ENCODED_SIZE} bytes, integers big-endian: {@code u8 version=3}, {@code u64
 * stateSlot}, 32-byte stateRoot, {@code u8 level}, 32-byte parentNodeRoot, {@code u32
 * refsChecksum}.
 */
public final class StateDiffNodeMetaCodec {

  public static final int VERSION = 3;

  private static final int VERSION_OFFSET = 0;
  private static final int STATE_SLOT_OFFSET = VERSION_OFFSET + 1;
  private static final int STATE_ROOT_OFFSET = STATE_SLOT_OFFSET + Long.BYTES;
  private static final int LEVEL_OFFSET = STATE_ROOT_OFFSET + Bytes32.SIZE;
  private static final int PARENT_NODE_ROOT_OFFSET = LEVEL_OFFSET + 1;
  private static final int REFS_CHECKSUM_OFFSET = PARENT_NODE_ROOT_OFFSET + Bytes32.SIZE;

  public static final int ENCODED_SIZE = REFS_CHECKSUM_OFFSET + Integer.BYTES;

  private StateDiffNodeMetaCodec() {}

  public static Bytes encode(final StateDiffNodeMeta meta) {
    checkArgument(
        meta.level() >= 0 && meta.level() <= 0xFF, "Level %s does not fit in a byte", meta.level());
    final MutableBytes encoded = MutableBytes.create(ENCODED_SIZE);
    encoded.set(VERSION_OFFSET, (byte) VERSION);
    encoded.setLong(STATE_SLOT_OFFSET, meta.stateSlot().longValue());
    encoded.set(STATE_ROOT_OFFSET, meta.stateRoot());
    encoded.set(LEVEL_OFFSET, (byte) meta.level());
    encoded.set(PARENT_NODE_ROOT_OFFSET, meta.parentNodeRoot());
    encoded.setInt(REFS_CHECKSUM_OFFSET, meta.refsChecksum());
    return encoded;
  }

  /**
   * Decodes metadata; its roots are copies, so they do not keep {@code encoded} alive.
   *
   * @throws StateDiffVerificationException on another length or version
   */
  public static StateDiffNodeMeta decode(final Bytes encoded) {
    if (encoded.size() != ENCODED_SIZE) {
      throw new StateDiffVerificationException(
          "State diff node metadata of " + encoded.size() + " bytes instead of " + ENCODED_SIZE);
    }
    final int version = Byte.toUnsignedInt(encoded.get(VERSION_OFFSET));
    if (version != VERSION) {
      throw new StateDiffVerificationException(
          "Unknown state diff node metadata version " + version);
    }
    return new StateDiffNodeMeta(
        UInt64.fromLongBits(encoded.getLong(STATE_SLOT_OFFSET)),
        readRoot(encoded, STATE_ROOT_OFFSET),
        Byte.toUnsignedInt(encoded.get(LEVEL_OFFSET)),
        readRoot(encoded, PARENT_NODE_ROOT_OFFSET),
        encoded.getInt(REFS_CHECKSUM_OFFSET));
  }

  private static Bytes32 readRoot(final Bytes encoded, final int offset) {
    return Bytes32.wrap(encoded.slice(offset, Bytes32.SIZE).toArray());
  }
}
