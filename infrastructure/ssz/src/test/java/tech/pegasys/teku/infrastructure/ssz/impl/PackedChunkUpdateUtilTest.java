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

package tech.pegasys.teku.infrastructure.ssz.impl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.LeafNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

class PackedChunkUpdateUtilTest {
  @ParameterizedTest
  @CsvSource({"1,1", "2,1", "4,3", "-1,0"})
  void rejectsDuplicateDecreasingOrNegativeIndices(final int first, final int second) {
    final List<Map.Entry<Integer, SszUInt64>> changes =
        List.of(
            Map.entry(first, SszUInt64.of(UInt64.ONE)),
            Map.entry(second, SszUInt64.of(UInt64.ZERO)));
    assertThatThrownBy(
            () ->
                PackedChunkUpdateUtil.buildPackedChunkUpdates(
                    changes, LeafNode.EMPTY_LEAF, 4, 0, SszPrimitiveSchemas.UINT64_SCHEMA))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly increasing");
  }
}
