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

package tech.pegasys.teku.reference.altair.light_client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.reference.TestDataUtils;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdate;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdateSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsAltair;
import tech.pegasys.teku.statetransition.lightclient.LightClientUpdateStore;
import tech.pegasys.teku.storage.api.StoredLightClientUpdate;

public class LightClientUpdateRankingTestExecutor implements TestExecutor {

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    final MetaData metaData = TestDataUtils.loadYaml(testDefinition, "meta.yaml", MetaData.class);
    final Spec spec = testDefinition.getSpec();
    final LightClientUpdateSchema schema =
        SchemaDefinitionsAltair.required(spec.getGenesisSchemaDefinitions())
            .getLightClientUpdateSchema();
    // Ordered by descending precedence
    final List<LightClientUpdate> updates =
        IntStream.range(0, metaData.updatesCount)
            .mapToObj(
                i -> TestDataUtils.loadSsz(testDefinition, "updates_" + i + ".ssz_snappy", schema))
            .toList();
    assertThat(updates).hasSizeGreaterThan(1);

    for (int better = 0; better < updates.size(); better++) {
      for (int worse = better + 1; worse < updates.size(); worse++) {
        assertThat(selectBest(spec, updates.get(better), updates.get(worse)))
            .describedAs("Update %s should not be replaced by update %s", better, worse)
            .isEqualTo(updates.get(better));
        assertThat(selectBest(spec, updates.get(worse), updates.get(better)))
            .describedAs("Update %s should replace update %s", better, worse)
            .isEqualTo(updates.get(better));
      }
    }
  }

  /**
   * Loads both updates for the same period, whatever period they are really from, as the vectors
   * also rank updates of different periods.
   */
  private static LightClientUpdate selectBest(
      final Spec spec, final LightClientUpdate first, final LightClientUpdate second) {
    final LightClientUpdateStore store = new LightClientUpdateStore(spec);
    store.loadUpdates(
        List.of(
            new StoredLightClientUpdate(UInt64.ZERO, first, Bytes32.ZERO),
            new StoredLightClientUpdate(UInt64.ZERO, second, Bytes32.ZERO)));
    return store.getBestUpdatesInRange(UInt64.ZERO, 1).getFirst();
  }

  private static class MetaData {
    @JsonProperty(value = "updates_count", required = true)
    private int updatesCount;
  }
}
