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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;

/**
 * The reference list of a node of the state diff DAG: the distinct supernode hashes its payload
 * references, ascending as unsigned bytes, 32 bytes each, concatenated. The list is the same
 * whether it is built at the write or rebuilt from the payload, so its checksum in the node's
 * metadata checks both.
 */
public final class StateDiffNodeRefs {

  private static final Comparator<Bytes32> UNSIGNED_ORDER =
      (a, b) -> Arrays.compareUnsigned(a.toArrayUnsafe(), b.toArrayUnsafe());

  private StateDiffNodeRefs() {}

  /** Each hash once, ascending as unsigned bytes, concatenated. */
  public static Bytes canonical(final Collection<Bytes32> hashes) {
    final List<Bytes32> sorted = hashes.stream().distinct().sorted(UNSIGNED_ORDER).toList();
    final MutableBytes list = MutableBytes.create(sorted.size() * Bytes32.SIZE);
    for (int i = 0; i < sorted.size(); i++) {
      list.set(i * Bytes32.SIZE, sorted.get(i));
    }
    return list;
  }

  /**
   * The canonical list of the hashes an encoded payload references.
   *
   * @throws StateDiffVerificationException when the payload cannot be decoded
   */
  public static Bytes ofPayload(final Bytes payload) {
    final List<Bytes32> hashes;
    try {
      hashes = TreeDiffCodec.supernodeHashes(payload);
    } catch (final IllegalArgumentException e) {
      throw new StateDiffVerificationException(
          "Corrupt state diff node payload: " + e.getMessage(), e);
    }
    return canonical(hashes);
  }

  /** The first 4 bytes of SHA-256 of the value, as a big-endian int. */
  public static int checksum(final Bytes refsValue) {
    return Hash.sha256(refsValue).getInt(0);
  }

  /**
   * The hashes of a reference list, in its order. Each is a copy, so it does not keep {@code
   * refsValue} alive.
   *
   * @throws StateDiffVerificationException when the size is not a multiple of 32
   */
  public static List<Bytes32> hashes(final Bytes refsValue) {
    if (refsValue.size() % Bytes32.SIZE != 0) {
      throw new StateDiffVerificationException(
          "State diff node reference list of "
              + refsValue.size()
              + " bytes is not a whole number of hashes");
    }
    final int count = refsValue.size() / Bytes32.SIZE;
    final List<Bytes32> hashes = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      hashes.add(Bytes32.wrap(refsValue.slice(i * Bytes32.SIZE, Bytes32.SIZE).toArray()));
    }
    return hashes;
  }
}
