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

package tech.pegasys.teku.storage.server.kvstore.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;

class StateDiffSchemaTest {
  static Stream<Arguments> schemas() {
    final Spec spec = TestSpecFactory.createMinimalElectra();
    final var snapshot = V6SchemaCombinedSnapshot.createV6(spec);
    final var tree = new V6SchemaCombinedTreeState(spec);
    final var hot = V6SchemaCombinedSnapshot.createV4(spec).asSchemaHot();
    return Stream.of(
        Arguments.of(snapshot, snapshot.getColumnMap(), snapshot.getVariableMap()),
        Arguments.of(tree, tree.getColumnMap(), tree.getVariableMap()),
        Arguments.of(hot, hot.getColumnMap(), hot.getVariableMap()));
  }

  @ParameterizedTest
  @MethodSource("schemas")
  void registersStateDiffIdentifiersWithoutCollisions(
      final Schema schema,
      final Map<String, KvStoreColumn<?, ?>> columns,
      final Map<String, KvStoreVariable<?>> variables) {
    assertColumn(columns.get("STATE_SUPERNODE_REFCOUNTS"), 13, false);
    assertColumn(columns.get("STATE_DIFF_NODE_PAYLOADS"), 14, true);
    assertColumn(columns.get("STATE_SUPERNODES"), 15, true);
    assertColumn(columns.get("STATE_DIFF_NODE_META"), 16, false);
    assertColumn(columns.get("STATE_DIFF_NODE_REFS"), 17, true);
    assertColumn(columns.get("STATE_DIFF_FINALIZED_NODES_BY_SLOT"), 18, false);
    assertThat(columns).doesNotContainKey("STATE_DIFF_NODES");
    assertThat(variables.get("STATE_DIFF_MODE").getId())
        .isEqualTo(KvStoreVariable.asVariableId(15));
    assertThat(variables.get("STATE_DIFF_DRAINING").getId())
        .isEqualTo(KvStoreVariable.asVariableId(16));
    assertThat(variables).doesNotContainKey("STATE_DIFF_WINDOW_START");
    assertThat(schema.getAllColumns())
        .extracting(KvStoreColumn::getId)
        .doesNotHaveDuplicates()
        .noneMatch(schema.getDeletedColumnIds()::contains);
    assertThat(schema.getAllVariables())
        .extracting(KvStoreVariable::getId)
        .doesNotHaveDuplicates()
        .doesNotContain(KvStoreVariable.asVariableId(14))
        .noneMatch(schema.getDeletedVariableIds()::contains);
  }

  static Stream<SchemaCombined> combinedSchemas() {
    final Spec spec = TestSpecFactory.createMinimalElectra();
    return Stream.of(V6SchemaCombinedSnapshot.createV6(spec), new V6SchemaCombinedTreeState(spec));
  }

  @ParameterizedTest
  @MethodSource("combinedSchemas")
  void registersTheColumnsAndVariablesItsGettersReturn(final SchemaCombined schema) {
    assertThat(schema.getColumnMap())
        .containsEntry("STATE_DIFF_NODE_META", schema.getColumnStateDiffNodeMeta())
        .containsEntry("STATE_DIFF_NODE_PAYLOADS", schema.getColumnStateDiffNodePayloads())
        .containsEntry("STATE_DIFF_NODE_REFS", schema.getColumnStateDiffNodeRefs())
        .containsEntry(
            "STATE_DIFF_FINALIZED_NODES_BY_SLOT", schema.getColumnStateDiffFinalizedNodesBySlot())
        .containsEntry("STATE_SUPERNODES", schema.getColumnStateSupernodes())
        .containsEntry("STATE_SUPERNODE_REFCOUNTS", schema.getColumnStateSupernodeRefCounts());
    assertThat(schema.getVariableMap())
        .containsEntry("STATE_DIFF_MODE", schema.getVariableStateDiffMode())
        .containsEntry("STATE_DIFF_DRAINING", schema.getVariableStateDiffDraining());
  }

  private static void assertColumn(
      final KvStoreColumn<?, ?> column, final int id, final boolean staticData) {
    assertThat(column.getId()).isEqualTo(KvStoreColumn.asColumnId(id));
    assertThat(column.containsStaticData()).isEqualTo(staticData);
  }
}
