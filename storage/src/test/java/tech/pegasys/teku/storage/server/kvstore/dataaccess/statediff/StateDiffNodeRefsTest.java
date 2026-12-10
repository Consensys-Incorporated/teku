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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;

class StateDiffNodeRefsTest {

  private static final Bytes32 LOW =
      Bytes32.fromHexString("0x00000000000000000000000000000000000000000000000000000000000000ff");
  private static final Bytes32 MID =
      Bytes32.fromHexString("0x7f00000000000000000000000000000000000000000000000000000000000000");
  private static final Bytes32 HIGH =
      Bytes32.fromHexString("0x8000000000000000000000000000000000000000000000000000000000000000");

  @Test
  void canonicalListIsDistinctSortedUnsignedAndConcatenated() {
    assertThat(StateDiffNodeRefs.canonical(List.of(HIGH, LOW, MID, HIGH)))
        .isEqualTo(Bytes.concatenate(LOW, MID, HIGH));
  }

  @Test
  void emptyListIsAnEmptyValue() {
    assertThat(StateDiffNodeRefs.canonical(List.of())).isEqualTo(Bytes.EMPTY);
    assertThat(StateDiffNodeRefs.checksum(Bytes.EMPTY))
        .isEqualTo(0xe3b0c442); // SHA-256 of no bytes
    assertThat(StateDiffNodeRefs.hashes(Bytes.EMPTY)).isEmpty();
  }

  @Test
  void checksumIsTheFirstFourBytesOfTheSha256OfTheValue() {
    // SHA-256 of "abc" starts with ba7816bf
    assertThat(StateDiffNodeRefs.checksum(Bytes.wrap("abc".getBytes(UTF_8)))).isEqualTo(0xba7816bf);
  }

  @Test
  void listOfAPayloadHoldsARepeatedHashOnce() {
    final TreeDiff diff =
        new TreeDiff(
            List.of(),
            List.of(new SupernodeEntry(0, 8, 3, MID), new SupernodeEntry(0, 9, 3, MID)),
            List.of(),
            List.of(),
            List.of(),
            List.of());

    final Bytes refs = StateDiffNodeRefs.ofPayload(TestTreeDiffs.serialize(diff));

    assertThat(refs.size()).isEqualTo(32);
    assertThat(refs).isEqualTo(MID);
  }

  @Test
  void listOfAPayloadIsCanonical() {
    final TreeDiff diff =
        new TreeDiff(
            List.of(),
            List.of(
                new SupernodeEntry(0, 8, 3, HIGH),
                new SupernodeEntry(0, 9, 3, LOW),
                new SupernodeEntry(1, 8, 3, MID),
                new SupernodeEntry(1, 9, 3, HIGH)),
            List.of(),
            List.of(),
            List.of(),
            List.of());

    assertThat(StateDiffNodeRefs.ofPayload(TestTreeDiffs.serialize(diff)))
        .isEqualTo(StateDiffNodeRefs.canonical(List.of(LOW, MID, HIGH)));
  }

  @Test
  void listOfAnUndecodablePayloadIsRejected() {
    final Bytes payload =
        TestTreeDiffs.serialize(
            new TreeDiff(
                List.of(),
                List.of(new SupernodeEntry(0, 8, 3, MID)),
                List.of(),
                List.of(),
                List.of(),
                List.of()));
    final Bytes truncated = payload.slice(0, payload.size() - 1);

    assertThatThrownBy(() -> StateDiffNodeRefs.ofPayload(Bytes.fromHexString("0xdeadbeef")))
        .isInstanceOf(StateDiffVerificationException.class);
    assertThatThrownBy(() -> StateDiffNodeRefs.ofPayload(truncated))
        .isInstanceOf(StateDiffVerificationException.class);
    assertThatThrownBy(() -> StateDiffNodeRefs.ofPayload(Bytes.EMPTY))
        .isInstanceOf(StateDiffVerificationException.class);
  }

  @Test
  void hashesRejectAValueThatIsNotWholeHashes() {
    assertThatThrownBy(() -> StateDiffNodeRefs.hashes(Bytes.wrap(new byte[33])))
        .isInstanceOf(StateDiffVerificationException.class);
  }

  @Test
  void hashesSplitTheValueWithoutSharingItsArray() {
    // The callers keep the hashes in long-lived sets: they must not retain the value
    final byte[] array = StateDiffNodeRefs.canonical(List.of(LOW, MID, HIGH)).toArray();

    final List<Bytes32> hashes = StateDiffNodeRefs.hashes(Bytes.wrap(array));
    Arrays.fill(array, (byte) 0x11);

    assertThat(hashes).containsExactly(LOW, MID, HIGH);
  }
}
