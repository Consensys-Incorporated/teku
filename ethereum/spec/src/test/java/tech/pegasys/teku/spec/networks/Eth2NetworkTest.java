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

package tech.pegasys.teku.spec.networks;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class Eth2NetworkTest {

  @Test
  void shouldHaveMainnetGenesisValidatorsRoot() {
    assertThat(Eth2Network.MAINNET.genesisValidatorsRoot())
        .contains(
            Bytes32.fromHexString(
                "0x4b363db94e286120d76eb905340fdd4e54bfe9f06bf33ff6cf5ad27f511bfe95"));
  }

  @ParameterizedTest
  @EnumSource(
      value = Eth2Network.class,
      names = {"EPHEMERY", "MINIMAL", "SWIFT", "LESS_SWIFT"})
  void shouldHaveNoGenesisValidatorsRootForResettableAndTestNetworks(final Eth2Network network) {
    assertThat(network.genesisValidatorsRoot()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = Eth2Network.class,
      names = {"EPHEMERY", "MINIMAL", "SWIFT", "LESS_SWIFT"},
      mode = EnumSource.Mode.EXCLUDE)
  void shouldHaveDistinctGenesisValidatorsRootForLiveNetworks(final Eth2Network network) {
    assertThat(network.genesisValidatorsRoot()).isPresent();
    for (final Eth2Network other : Eth2Network.values()) {
      if (other != network) {
        assertThat(other.genesisValidatorsRoot()).isNotEqualTo(network.genesisValidatorsRoot());
      }
    }
  }

  @Test
  void shouldFindNetworksLeniently() {
    assertThat(Eth2Network.fromStringLenient(" Hoodi ")).contains(Eth2Network.HOODI);
    assertThat(Eth2Network.fromStringLenient("less-swift")).contains(Eth2Network.LESS_SWIFT);
    assertThat(Eth2Network.fromStringLenient("mainet")).isEmpty();
  }
}
