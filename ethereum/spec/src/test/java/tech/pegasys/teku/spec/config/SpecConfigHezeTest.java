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

package tech.pegasys.teku.spec.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class SpecConfigHezeTest {
  private final Spec spec = TestSpecFactory.createMinimalGloas();

  @Test
  public void equals_mainnet() {
    final SpecConfigHeze configA =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionHeze().orElseThrow();
    final SpecConfigHeze configB =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionHeze().orElseThrow();

    assertThat(configA).isEqualTo(configB);
    assertThat(configA.hashCode()).isEqualTo(configB.hashCode());
  }

  @Test
  public void equals_sameRandomValues() {
    final SpecConfigGloas specConfigGloas =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionGloas().orElseThrow();
    final SpecConfigHeze configA = createRandomHezeConfig(specConfigGloas, 1);
    final SpecConfigHeze configB = createRandomHezeConfig(specConfigGloas, 1);

    assertThat(configA).isEqualTo(configB);
    assertThat(configA.hashCode()).isEqualTo(configB.hashCode());
  }

  @Test
  public void equals_differentRandomValues() {
    final SpecConfigGloas specConfigGloas =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionGloas().orElseThrow();
    final SpecConfigHeze configA = createRandomHezeConfig(specConfigGloas, 1);
    final SpecConfigHeze configB = createRandomHezeConfig(specConfigGloas, 2);

    assertThat(configA).isNotEqualTo(configB);
    assertThat(configA.hashCode()).isNotEqualTo(configB.hashCode());
  }

  @Test
  public void equals_gloasConfigDiffer() {
    final SpecConfigGloas gloasA =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionGloas().orElseThrow();
    final SpecConfigGloas gloasB =
        SpecConfigLoader.loadConfig(
                "mainnet",
                b ->
                    b.gloasBuilder(
                        gb -> gb.builderRegistryLimit(gloasA.getBuilderRegistryLimit() + 4)))
            .specConfig()
            .toVersionGloas()
            .orElseThrow();

    final SpecConfigHeze configA = createRandomHezeConfig(gloasA, 1);
    final SpecConfigHeze configB = createRandomHezeConfig(gloasB, 1);

    assertThat(configA).isNotEqualTo(configB);
    assertThat(configA.hashCode()).isNotEqualTo(configB.hashCode());
  }

  @Test
  public void hezeKeepsBaselineTimingWithExperimentalConfig() {
    final SpecConfigHeze config =
        loadHezeConfig("minimal", Map.of("HEZE_FORK_EPOCH", "1", "SLOT_DURATION_MS_HEZE", "5000"));
    final MiscHelpers miscHelpers = new MiscHelpers(config);
    final UInt64 slot = UInt64.valueOf(10);
    final UInt64 timeMillis = slot.times(config.getSlotDurationMillis());

    assertThat(miscHelpers.computeTimeMillisAtSlot(UInt64.ZERO, slot)).isEqualTo(timeMillis);
    assertThat(miscHelpers.computeSlotAtTimeMillis(UInt64.ZERO, timeMillis)).isEqualTo(slot);
    assertThat(miscHelpers.computeTimeAtSlot(UInt64.ZERO, slot))
        .isEqualTo(slot.times(config.getSecondsPerSlot()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"mainnet", "minimal", "swift", "plataberget"})
  void defaultInclusionListDeadlineMatchesBeta5(final String network) {
    assertThat(loadHezeConfig(network, Map.of()).getInclusionListDueBps()).isEqualTo(7500);
  }

  @ParameterizedTest
  @ValueSource(strings = {"mainnet", "minimal", "swift", "gnosis"})
  void shouldUseBoundedOmissionClaimsPreset(final String network) {
    assertThat(loadHezeConfig(network, Map.of()).getMaxOmissionClaims()).isEqualTo(4096);
  }

  private SpecConfigHeze loadHezeConfig(
      final String network, final Map<String, Object> configOverrides) {
    return SpecConfigLoader.loadConfig(network, __ -> {}, configOverrides)
        .specConfig()
        .toVersionHeze()
        .orElseThrow();
  }

  private SpecConfigHeze createRandomHezeConfig(final SpecConfigGloas gloasConfig, final int seed) {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(seed, spec);
    return new SpecConfigHezeImpl(
        gloasConfig,
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt(),
        dataStructureUtil.randomPositiveInt()) {};
  }
}
