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

import static com.google.common.base.Preconditions.checkNotNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.json.exceptions.MissingRequiredFieldException;

class DeserializableObjectTypeDefinitionTest {

  public static final DeserializableTypeDefinition<MutableValue> MUTABLE_TYPE_DEFINITION =
      DeserializableTypeDefinition.object(MutableValue.class)
          .initializer(MutableValue::new)
          .withField(
              "required",
              CoreTypes.STRING_TYPE,
              MutableValue::getRequired,
              MutableValue::setRequired)
          .withOptionalField(
              "optional",
              CoreTypes.STRING_TYPE,
              MutableValue::getOptional,
              MutableValue::setOptional)
          .build();

  public static final DeserializableTypeDefinition<ImmutableValue> IMMUTABLE_TYPE_DEFINITION =
      DeserializableTypeDefinition.object(ImmutableValue.class, ImmutableValueBuilder.class)
          .initializer(ImmutableValueBuilder::new)
          .finisher(ImmutableValueBuilder::build)
          .withField(
              "required",
              CoreTypes.STRING_TYPE,
              ImmutableValue::getRequired,
              ImmutableValueBuilder::required)
          .withOptionalField(
              "optional",
              CoreTypes.STRING_TYPE,
              ImmutableValue::getOptional,
              ImmutableValueBuilder::optional)
          .build();

  @Test
  void shouldDeserializeIntoMutableObject() throws Exception {
    final MutableValue result =
        JsonUtil.parse(
            "{\"required\":\"value1\", \"optional\":\"value2\"}", MUTABLE_TYPE_DEFINITION);

    assertThat(result.required).isEqualTo("value1");
    assertThat(result.optional).contains("value2");
  }

  @Test
  void shouldFailToDeserializeIntoMutableObjectWhenRequiredFieldMissing() {
    assertThatThrownBy(() -> JsonUtil.parse("{\"optional\":\"value2\"}", MUTABLE_TYPE_DEFINITION))
        .isInstanceOf(MissingRequiredFieldException.class);
  }

  @Test
  void shouldDeserializeIntoMutableObjectWithoutOptionalField() throws Exception {
    final MutableValue result =
        JsonUtil.parse("{\"required\":\"value1\"}", MUTABLE_TYPE_DEFINITION);

    assertThat(result.required).isEqualTo("value1");
    assertThat(result.optional).isEmpty();
  }

  @Test
  void shouldDeserializeUsingABuilder() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse(
            "{\"required\":\"value1\", \"optional\":\"value2\"}", IMMUTABLE_TYPE_DEFINITION);

    assertThat(result.required).isEqualTo("value1");
    assertThat(result.optional).contains("value2");
  }

  @Test
  void shouldFailToDeserializeIntoImmutableObjectWhenRequiredFieldMissing() {
    assertThatThrownBy(() -> JsonUtil.parse("{\"optional\":\"value2\"}", IMMUTABLE_TYPE_DEFINITION))
        .isInstanceOf(MissingRequiredFieldException.class);
  }

  @Test
  void shouldDeserializeUsingABuilderWithoutOptionalField() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse("{\"required\":\"value1\"}", IMMUTABLE_TYPE_DEFINITION);

    assertThat(result.required).isEqualTo("value1");
    assertThat(result.optional).isEmpty();
  }

  @Test
  void shouldIgnoreUnknownFieldWithSimpleValue() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse(
            "{\"required\":\"value\", \"unknown\":\"ignored\"}", IMMUTABLE_TYPE_DEFINITION);
    assertThat(result.required).isEqualTo("value");
  }

  @Test
  void shouldIgnoreUnknownFieldWithObjectValue() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse(
            "{\"unknown\":{\"optional\":\"ignored\"}, \"required\":\"value\"}",
            IMMUTABLE_TYPE_DEFINITION);
    assertThat(result.required).isEqualTo("value");
    assertThat(result.optional).isEmpty();
  }

  @Test
  void shouldIgnoreUnknownFieldWithArrayValue() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse(
            "{\"unknown\":[\"optional\"], \"required\":\"value\"}", IMMUTABLE_TYPE_DEFINITION);
    assertThat(result.required).isEqualTo("value");
    assertThat(result.optional).isEmpty();
  }

  @Test
  void shouldIgnoreUnknownFieldWithArrayOfObjectValue() throws Exception {
    final ImmutableValue result =
        JsonUtil.parse(
            "{\"unknown\":[{\"optional\":\"ignored\"}], \"required\":\"value\"}",
            IMMUTABLE_TYPE_DEFINITION);
    assertThat(result.required).isEqualTo("value");
    assertThat(result.optional).isEmpty();
  }

  @Test
  void shouldBeEqualToStructurallyEqualDefinition() {
    final DeserializableTypeDefinition<MutableValue> other =
        DeserializableTypeDefinition.object(MutableValue.class)
            .initializer(MutableValue::new)
            .withField(
                "required",
                CoreTypes.STRING_TYPE,
                MutableValue::getRequired,
                MutableValue::setRequired)
            .withOptionalField(
                "optional",
                CoreTypes.STRING_TYPE,
                MutableValue::getOptional,
                MutableValue::setOptional)
            .build();

    assertThat(other).isEqualTo(MUTABLE_TYPE_DEFINITION);
    assertThat(other.hashCode()).isEqualTo(MUTABLE_TYPE_DEFINITION.hashCode());
  }

  @Test
  void shouldNotBeEqualWhenOptionalFieldBecomesRequired() {
    final DeserializableTypeDefinition<MutableValue> other =
        DeserializableTypeDefinition.object(MutableValue.class)
            .initializer(MutableValue::new)
            .withField(
                "required",
                CoreTypes.STRING_TYPE,
                MutableValue::getRequired,
                MutableValue::setRequired)
            .withField(
                "optional",
                CoreTypes.STRING_TYPE,
                value -> value.getOptional().orElse(null),
                (value, optional) -> value.setOptional(Optional.ofNullable(optional)))
            .build();

    assertThat(other).isNotEqualTo(MUTABLE_TYPE_DEFINITION);
  }

  @Test
  void shouldNotBeEqualToSerializableOnlyDefinitionWithSameFields() {
    final SerializableTypeDefinition<MutableValue> serializableOnly =
        SerializableTypeDefinition.object(MutableValue.class)
            .withField("required", CoreTypes.STRING_TYPE, MutableValue::getRequired)
            .withOptionalField("optional", CoreTypes.STRING_TYPE, MutableValue::getOptional)
            .build();

    assertThat(serializableOnly).isNotEqualTo(MUTABLE_TYPE_DEFINITION);
    assertThat(MUTABLE_TYPE_DEFINITION).isNotEqualTo(serializableOnly);
  }

  @Test
  @Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
  void shouldHashEachNestingLevelOnce() {
    // Each nesting level used to hash its subtree four times (4^depth), so this never finished
    final DeserializableTypeDefinition<NestedValue> type = nestedType(40);

    assertThat(type.hashCode()).isEqualTo(nestedType(40).hashCode());
    assertThat(type.getReferencedTypeDefinitions()).hasSize(40);
  }

  private static DeserializableTypeDefinition<NestedValue> nestedType(final int depth) {
    DeserializableTypeDefinition<NestedValue> type =
        DeserializableTypeDefinition.object(NestedValue.class)
            .name("Leaf")
            .initializer(NestedValue::new)
            .build();
    for (int level = 0; level < depth; level++) {
      final DeserializableObjectTypeDefinitionBuilder<NestedValue, NestedValue> builder =
          DeserializableTypeDefinition.object(NestedValue.class)
              .name("Level" + level)
              .initializer(NestedValue::new);
      // Alternate required and optional fields to cover both field definition types
      if (level % 2 == 0) {
        builder.withField("child", type, NestedValue::getChild, NestedValue::setChild);
      } else {
        builder.withOptionalField(
            "child",
            type,
            value -> Optional.ofNullable(value.getChild()),
            (value, child) -> value.setChild(child.orElse(null)));
      }
      type = builder.build();
    }
    return type;
  }

  private static class MutableValue {
    private String required;
    private Optional<String> optional;

    public String getRequired() {
      return required;
    }

    public void setRequired(final String required) {
      this.required = required;
    }

    public Optional<String> getOptional() {
      return optional;
    }

    public void setOptional(final Optional<String> optional) {
      this.optional = optional;
    }
  }

  private static class NestedValue {
    private NestedValue child;

    public NestedValue getChild() {
      return child;
    }

    public void setChild(final NestedValue child) {
      this.child = child;
    }
  }

  private static class ImmutableValue {
    private final String required;
    private final Optional<String> optional;

    private ImmutableValue(final String required, final Optional<String> optional) {
      this.required = required;
      this.optional = optional;
    }

    public String getRequired() {
      return required;
    }

    public Optional<String> getOptional() {
      return optional;
    }
  }

  private static class ImmutableValueBuilder {
    private String required;
    private Optional<String> optional;

    public ImmutableValueBuilder required(final String required) {
      this.required = required;
      return this;
    }

    public ImmutableValueBuilder optional(final Optional<String> optional) {
      this.optional = optional;
      return this;
    }

    public ImmutableValue build() {
      checkNotNull(required);
      checkNotNull(optional);
      return new ImmutableValue(required, optional);
    }
  }
}
