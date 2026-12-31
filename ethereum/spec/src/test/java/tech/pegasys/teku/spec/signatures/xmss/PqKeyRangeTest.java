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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.XmssConstants;

class PqKeyRangeTest {

  @Test
  void parsesFirstAndLast() {
    assertThat(PqKeyRange.parse("0:1048575")).isEqualTo(PqKeyRange.of(0, 1_048_575));
    assertThat(PqKeyRange.parse("100:100")).isEqualTo(PqKeyRange.of(100, 100));
    assertThat(PqKeyRange.parse("0:4294967295"))
        .isEqualTo(new PqKeyRange(UInt64.ZERO, PqKeyRange.MAX_INDEX));
  }

  @Test
  void parsesFull() {
    assertThat(PqKeyRange.parse("full"))
        .isEqualTo(new PqKeyRange(UInt64.ZERO, PqKeyRange.MAX_INDEX));
  }

  @Test
  void coversTheLeavesOfALogLifetime() {
    assertThat(PqKeyRange.ofLogLifetime(0)).isEqualTo(PqKeyRange.of(0, 0));
    assertThat(PqKeyRange.ofLogLifetime(20)).isEqualTo(PqKeyRange.of(0, 1_048_575));
    assertThat(PqKeyRange.ofLogLifetime(32)).isEqualTo(PqKeyRange.parse("full"));
  }

  @Test
  void writesWhatItParses() {
    assertThat(PqKeyRange.parse("16:65535")).hasToString("16:65535");
    assertThat(PqKeyRanges.DEFAULT.xmssLeaves()).hasToString("0:65535");
    assertThat(PqKeyRanges.DEFAULT.vrfSlots()).hasToString("0:1048575");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "0", "65535", "0:", ":65535", "0:1:2", "a:b", "-1:5", "0:-1", "FULL", " 0:1"})
  void rejectsWhatIsNotARange(final String value) {
    assertThatThrownBy(() -> PqKeyRange.parse(value))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Expected first:last or full");
  }

  @Test
  void parsesTheLeavesOfAnXmssKey() {
    assertThat(PqKeyRange.parseXmssLeaves("0:1048575")).isEqualTo(PqKeyRange.of(0, 1_048_575));
    assertThat(PqKeyRange.parseXmssLeaves("0:0")).isEqualTo(PqKeyRange.of(0, 0));
    assertThat(PqKeyRange.parseXmssLeaves("full"))
        .isEqualTo(new PqKeyRange(UInt64.ZERO, PqKeyRange.MAX_INDEX));
  }

  @ParameterizedTest
  @ValueSource(strings = {"16:65535", "0:65536", "0:2", "1:1", "65536:131071"})
  void rejectsLeavesNoXmssKeyIsBuiltOver(final String value) {
    assertThatThrownBy(() -> PqKeyRange.parseXmssLeaves(value))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(
            "A leanXMSS key is built over the leaves 0 to 2^n - 1, such as 0:1048575, not over "
                + value);
  }

  @Test
  void rejectsARangeThatEndsBeforeItStarts() {
    assertThatThrownBy(() -> PqKeyRange.parse("10:9"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("The range 10:9 ends before it starts");
  }

  @Test
  void rejectsARangePastTheLastIndex() {
    assertThatThrownBy(() -> PqKeyRange.parse("0:4294967296"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("The range 0:4294967296 ends past the last index 4294967295");
  }

  @Test
  void lastIndexIsThatOfAnXmssKeyAndOfAVrfTree() {
    assertThat(PqKeyRange.MAX_INDEX).isEqualTo(XmssConstants.MAX_LEAF_INDEX);
    assertThat(PqKeyRange.MAX_INDEX).isEqualTo(UInt64.valueOf((1L << Vrf.TREE_DEPTH) - 1));
  }
}
