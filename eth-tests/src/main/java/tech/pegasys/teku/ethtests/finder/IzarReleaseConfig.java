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

package tech.pegasys.teku.ethtests.finder;

import java.util.Map;
import tech.pegasys.teku.ethtests.TestFork;
import tech.pegasys.teku.ethtests.TestSpecConfig;

/**
 * The mainnet values of Izar in the consensus-specs release, which its vectors are generated with.
 * Teku's own mainnet config has the values of the Orbit measurements instead, with a core whose
 * size cycles.
 */
public class IzarReleaseConfig {

  private static final Map<String, Object> MAINNET_VALUES =
      Map.of(
          "ATTESTING_SET_LIMIT", "16384",
          "MAX_ATTESTATION_SIGNATURES_PER_BLOCK", "576",
          "CORE_SIZE", "5120",
          "CORE_SIZE_MAX", "5120",
          "CORE_SIZE_CYCLE_EPOCHS", "1",
          "ORBIT_SIZE", "1024");

  private IzarReleaseConfig() {}

  /** The values to override for a vector, empty unless it is a mainnet vector of Izar. */
  public static Map<String, Object> overridesFor(final TestDefinition testDefinition) {
    return testDefinition.getFork().equals(TestFork.IZAR)
            && testDefinition.getConfigName().equals(TestSpecConfig.MAINNET)
        ? MAINNET_VALUES
        : Map.of();
  }
}
