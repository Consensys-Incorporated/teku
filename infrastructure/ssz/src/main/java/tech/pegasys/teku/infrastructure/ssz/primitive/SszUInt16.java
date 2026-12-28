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

package tech.pegasys.teku.infrastructure.ssz.primitive;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas.UINT16_SCHEMA;

import tech.pegasys.teku.infrastructure.ssz.impl.AbstractSszPrimitive;

public class SszUInt16 extends AbstractSszPrimitive<Integer> {

  public static SszUInt16 of(final int value) {
    checkArgument(0 <= value && value <= 0xFFFF, "Value %s is outside range for uint16", value);
    return new SszUInt16(value);
  }

  private SszUInt16(final int value) {
    super(value, UINT16_SCHEMA);
  }
}
