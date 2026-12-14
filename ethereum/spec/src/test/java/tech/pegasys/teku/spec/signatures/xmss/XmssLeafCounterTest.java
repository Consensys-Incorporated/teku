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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.signatures.xmss.XmssLeafCounter.XMSS_KEY_LEAVES;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafCounter.NextLeaf;

/** Ports the spec's test_xmss_leaf_counter and checks the counter's file format. */
class XmssLeafCounterTest {

  @Test
  void leafCounterLastLeaf() {
    final UInt64 lastLeaf = XMSS_KEY_LEAVES.minus(1);
    final NextLeaf next = new XmssLeafCounter(lastLeaf).next();

    assertThat(next.leafIndex()).isEqualTo(lastLeaf);
    assertThat(next.counter().nextLeafIndex()).isEqualTo(XMSS_KEY_LEAVES);
  }

  @Test
  void leafCounterAfterLastLeaf() {
    final XmssLeafCounter counter = new XmssLeafCounter(XMSS_KEY_LEAVES.minus(1)).next().counter();

    assertThatThrownBy(counter::next).isInstanceOf(XmssLeavesUsedUpException.class);
  }

  @Test
  void keyLeavesAreTheLeavesOfAUint32LeafIndex() {
    assertThat(XMSS_KEY_LEAVES).isEqualTo(UInt64.valueOf(1L << 32));
  }

  @Test
  void registeredKeyStartsAfterTheLeafOfItsRegistration() {
    assertThat(XmssLeafCounter.REGISTERED_KEY.next().leafIndex()).isEqualTo(UInt64.ONE);
  }

  @Test
  void movesUpButNeverDown() {
    final XmssLeafCounter counter = new XmssLeafCounter(UInt64.valueOf(10));

    assertThat(counter.atLeast(UInt64.valueOf(20)).nextLeafIndex()).isEqualTo(UInt64.valueOf(20));
    assertThat(counter.atLeast(UInt64.valueOf(5))).isSameAs(counter);
  }

  @Test
  void roundTripsThroughItsFile() {
    final XmssLeafCounter counter = new XmssLeafCounter(UInt64.valueOf(32_257));

    assertThat(new String(counter.toBytes().toArrayUnsafe(), UTF_8))
        .isEqualTo("next_leaf_index: 32257\n");
    assertThat(XmssLeafCounter.fromBytes(counter.toBytes())).isEqualTo(counter);
    assertThat(XmssLeafCounter.fromBytes(new XmssLeafCounter(XMSS_KEY_LEAVES).toBytes()))
        .isEqualTo(new XmssLeafCounter(XMSS_KEY_LEAVES));
  }

  @Test
  void refusesAFileWithoutACounter() {
    for (final String text : new String[] {"", "next_leaf_index: ", "next_leaf_index: x", "12"}) {
      assertThatThrownBy(() -> XmssLeafCounter.fromBytes(Bytes.wrap(text.getBytes(UTF_8))))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
