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

package tech.pegasys.teku.spec.datastructures.state.versions.pq;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.PayloadTimelinessCommitteeWindowSchema;

class AttestingSetTest {

  private final SpecConfigPq config =
      SpecConfigPq.required(
          TestSpecFactory.createMinimalPq().forMilestone(SpecMilestone.IZAR).getConfig());
  private final AttestingSetSchema schema = new AttestingSetSchema(config);

  @Test
  void holdsTheCoreInRankOrderAndTheOrbit() {
    final AttestingSet attestingSet =
        schema.create(
            UInt64.valueOf(4),
            List.of(UInt64.valueOf(9), UInt64.valueOf(2)),
            List.of(UInt64.valueOf(3), UInt64.valueOf(5)),
            UInt64.valueOf(12));

    assertThat(schema.getFieldNames())
        .containsExactly("epoch", "core", "orbit", "orbit_candidate_count");
    assertThat(attestingSet.getEpoch()).isEqualTo(UInt64.valueOf(4));
    assertThat(attestingSet.getCore().asListUnboxed())
        .containsExactly(UInt64.valueOf(9), UInt64.valueOf(2));
    assertThat(attestingSet.getOrbit().asListUnboxed())
        .containsExactly(UInt64.valueOf(3), UInt64.valueOf(5));
    assertThat(attestingSet.getOrbitCandidateCount()).isEqualTo(UInt64.valueOf(12));
    assertThat(schema.sszDeserialize(attestingSet.sszSerialize())).isEqualTo(attestingSet);
  }

  @Test
  void indicesAreLimitedByTheAttestingSetLimit() {
    assertThat(schema.getIndicesSchema().getMaxLength()).isEqualTo(config.getAttestingSetLimit());
  }

  @Test
  void keepsOneSetPerEpochOfTheWindow() {
    final AttestingSetsSchema setsSchema = new AttestingSetsSchema(config);
    final SszVector<AttestingSet> sets = setsSchema.getDefault();

    assertThat(setsSchema.getLength()).isEqualTo(3);
    assertThat(sets.get(0).getCore().isEmpty()).isTrue();
  }

  @Test
  void ptcWindowHoldsCommitteesOfThePqSize() {
    final PayloadTimelinessCommitteeWindowSchema window =
        new PayloadTimelinessCommitteeWindowSchema(config, config.getPtcSizeIzar());

    assertThat(window.getPayloadTimelinessCommitteeSchema().getLength())
        .isEqualTo(config.getPtcSizeIzar());
    assertThat(window.getLength())
        .isEqualTo((long) (2 + config.getMinSeedLookahead()) * config.getSlotsPerEpoch());
  }
}
