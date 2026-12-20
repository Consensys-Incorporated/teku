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

package tech.pegasys.teku.infrastructure.json.types;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * Serializes a {@link UInt64} as a JSON number rather than a quoted string. Deserialization also
 * accepts a quoted decimal string so responses from older nodes can still be read.
 */
class RawUInt64TypeDefinition extends PrimitiveTypeDefinition<UInt64> {

  @Override
  public void serializeOpenApiTypeFields(final JsonGenerator gen) throws IOException {
    gen.writeStringField("type", "number");
  }

  @Override
  public void serialize(final UInt64 value, final JsonGenerator gen) throws IOException {
    gen.writeNumber(value.bigIntegerValue());
  }

  @Override
  public UInt64 deserialize(final JsonParser parser) throws IOException {
    if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT) {
      return UInt64.valueOf(parser.getBigIntegerValue());
    }
    return deserializeFromString(parser.getValueAsString());
  }

  @Override
  public String serializeToString(final UInt64 value) {
    return value != null ? value.toString() : null;
  }

  @Override
  public UInt64 deserializeFromString(final String value) {
    return UInt64.valueOf(value);
  }
}
