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

import org.junit.jupiter.api.Test;

public class SpecConfigHezeTest {
  @Test
  void pqLimitsLoadAndCanBeOverridden() {
    final SpecConfigHeze defaults =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionHeze().orElseThrow();
    assertThat(defaults.getMaxValidatorPqRegistrationRequestsPerPayload()).isEqualTo(1024);
    assertThat(defaults.getMaxBuilderPqRegistrationRequestsPerPayload()).isEqualTo(1024);
    final SpecConfigHeze custom =
        SpecConfigLoader.loadConfig(
                "minimal",
                b ->
                    b.hezeBuilder(
                        h ->
                            h.maxValidatorPqRegistrationRequestsPerPayload(12)
                                .maxBuilderPqRegistrationRequestsPerPayload(34)))
            .specConfig()
            .toVersionHeze()
            .orElseThrow();
    assertThat(custom.getMaxValidatorPqRegistrationRequestsPerPayload()).isEqualTo(12);
    assertThat(custom.getMaxBuilderPqRegistrationRequestsPerPayload()).isEqualTo(34);
  }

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
  public void equals_sameGloasConfig() {
    final SpecConfigGloas specConfigGloas =
        SpecConfigLoader.loadConfig("mainnet").specConfig().toVersionGloas().orElseThrow();
    final SpecConfigHeze configA = new SpecConfigHezeImpl(specConfigGloas, 1024, 1024);
    final SpecConfigHeze configB = new SpecConfigHezeImpl(specConfigGloas, 1024, 1024);

    assertThat(configA).isEqualTo(configB);
    assertThat(configA.hashCode()).isEqualTo(configB.hashCode());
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
                        gb ->
                            gb.maxBuildersPerWithdrawalsSweep(
                                gloasA.getMaxBuildersPerWithdrawalsSweep() + 4)))
            .specConfig()
            .toVersionGloas()
            .orElseThrow();

    final SpecConfigHeze configA = new SpecConfigHezeImpl(gloasA, 1024, 1024);
    final SpecConfigHeze configB = new SpecConfigHezeImpl(gloasB, 1024, 1024);

    assertThat(configA).isNotEqualTo(configB);
    assertThat(configA.hashCode()).isNotEqualTo(configB.hashCode());
  }
}
