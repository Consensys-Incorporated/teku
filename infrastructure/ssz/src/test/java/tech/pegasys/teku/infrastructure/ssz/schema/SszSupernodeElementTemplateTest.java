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

package tech.pegasys.teku.infrastructure.ssz.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.ssz.SszContainer;
import tech.pegasys.teku.infrastructure.ssz.impl.SszContainerImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszContainerSchema.NamedSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.SszNodeTemplate;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;

class SszSupernodeElementTemplateTest {

  private static final int SUPER_NODE_DEPTH = 4;

  /** A fixed size element of two leaves: uint64 + bytes32 = 40 bytes. */
  private static final SszContainerSchema<SszContainer> ELEMENT_SCHEMA =
      SszContainerSchema.create(
          "FixedElem",
          List.of(
              NamedSchema.of("a", SszPrimitiveSchemas.UINT64_SCHEMA),
              NamedSchema.of("b", SszPrimitiveSchemas.BYTES32_SCHEMA)),
          SszContainerImpl::new);

  private static final int ELEMENT_SIZE = ELEMENT_SCHEMA.getSszFixedPartSize();

  static Stream<Arguments> hintedSchemas() {
    final SszSchemaHints hints = SszSchemaHints.sszSuperNode(SUPER_NODE_DEPTH);
    // Element counts that leave the last supernode partly filled, then the elements expected in
    // supernodes: all of them, but for the progressive list, whose first element is an ordinary
    // node
    return Stream.of(
        Arguments.of("list", SszListSchema.create(ELEMENT_SCHEMA, 1L << 10, hints), 40, 40),
        Arguments.of("vector", SszVectorSchema.create(ELEMENT_SCHEMA, 40, hints), 40, 40),
        Arguments.of(
            "progressive list", SszProgressiveListSchema.create(ELEMENT_SCHEMA, hints), 100, 99));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("hintedSchemas")
  void rebuildsTheSupernodesOfTheSchemasTree(
      final String name,
      final SszCollectionSchema<?, ?> schema,
      final int elementCount,
      final int packedElementCount) {
    final SszNodeTemplate template = schema.getSupernodeElementTemplate();
    final TreeNode tree =
        schema.sszDeserialize(Bytes.random(elementCount * ELEMENT_SIZE)).getBackingNode();

    final List<SszSuperNode> packed = new ArrayList<>();
    tree.iterateAll(
        node -> {
          if (node instanceof SszSuperNode superNode) {
            packed.add(superNode);
          }
        });

    assertThat(template.getSszLength()).isEqualTo(ELEMENT_SIZE);
    assertThat(packed).isNotEmpty();
    int elementsSeen = 0;
    for (final SszSuperNode node : packed) {
      final Bytes content = node.getData();
      final SszSuperNode rebuilt = new SszSuperNode(node.getDepth(), template, content);

      assertThat(rebuilt.hashTreeRoot()).isEqualTo(node.hashTreeRoot());
      // Each element read through the template is the element its own schema reads from the bytes
      for (int i = 0; i < content.size() / ELEMENT_SIZE; i++) {
        final long elementGIndex =
            GIndexUtil.gIdxChildGIndex(GIndexUtil.SELF_G_INDEX, i, node.getDepth());
        assertThat(rebuilt.get(elementGIndex).hashTreeRoot())
            .describedAs("element %s of a supernode of depth %s", i, node.getDepth())
            .isEqualTo(
                ELEMENT_SCHEMA
                    .sszDeserialize(content.slice(i * ELEMENT_SIZE, ELEMENT_SIZE))
                    .hashTreeRoot());
        elementsSeen++;
      }
    }
    assertThat(elementsSeen).isEqualTo(packedElementCount);
  }

  @Test
  void describesAnElementOfACollectionWithoutSupernodes() {
    final SszListSchema<SszContainer, ?> unhinted = SszListSchema.create(ELEMENT_SCHEMA, 1L << 10);

    assertThat(unhinted.getSuperNodeLayout()).isEmpty();
    assertThat(unhinted.getSupernodeElementTemplate().getSszLength()).isEqualTo(ELEMENT_SIZE);
  }

  @Test
  void rejectsElementsOfVariableSize() {
    final SszListSchema<?, ?> listOfLists =
        SszListSchema.create(SszListSchema.create(ELEMENT_SCHEMA, 4), 4);

    assertThatThrownBy(listOfLists::getSupernodeElementTemplate)
        .isInstanceOf(IllegalArgumentException.class);
  }
}
