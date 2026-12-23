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

package tech.pegasys.teku.infrastructure.ssz.schema.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.ssz.schema.json.SszPrimitiveTypeDefinitions.SSZ_UINT16_TYPE_DEFINITION;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt16;

class SszPrimitiveTypeDefinitionsTest {

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 256, 65535})
  void uint16_shouldRoundTrip(final int value) throws Exception {
    final String json = JsonUtil.serialize(SszUInt16.of(value), SSZ_UINT16_TYPE_DEFINITION);

    assertThat(json).isEqualTo("\"" + value + "\"");
    assertThat(JsonUtil.parse(json, SSZ_UINT16_TYPE_DEFINITION)).isEqualTo(SszUInt16.of(value));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "abc", "1.5", "0x01", "99999999999"})
  void uint16_shouldRejectInvalidNumber(final String value) {
    assertThatThrownBy(() -> JsonUtil.parse("\"" + value + "\"", SSZ_UINT16_TYPE_DEFINITION))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Invalid uint16 value: " + value);
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "65536"})
  void uint16_shouldRejectValueOutsideRange(final String value) {
    assertThatThrownBy(() -> JsonUtil.parse("\"" + value + "\"", SSZ_UINT16_TYPE_DEFINITION))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Value %s is outside range for uint16", value);
  }
}
