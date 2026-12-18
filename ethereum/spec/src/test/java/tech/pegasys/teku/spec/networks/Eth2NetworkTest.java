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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class Eth2NetworkTest {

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

  // Sepolia, Holesky and Hoodi roots are read from the genesis.ssz of each network, at the URLs in
  // Eth2NetworkConfiguration. Plataberget's is from the /eth/v1/beacon/genesis response of
  // https://checkpoint-sync.plataberget.ethpandaops.io. The roots of networks with a bundled
  // genesis state are checked against it in Eth2NetworkConfigurationTest.
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "SEPOLIA, 0xd8ea171f3c94aea21ebc42a1ed61052acf3f9209c00e4efbaaddac09ed9b8078",
    "HOLESKY, 0x9143aa7c615a7f7115e2b6aac319c03529df8242ae705fba9df39b79c59fa8b1",
    "HOODI, 0x212f13fc4df078b6cb7db228f1c8307566dcecf900867401a92023d7ba99cb5f",
    "PLATABERGET, 0xbb4a1a9e3f7f4e10edcd734e4acc3b5ffd4f830efe0af2748fa458cfee5d2658"
  })
  void shouldHaveGenesisValidatorsRootOfNetworkWithoutBundledGenesisState(
      final Eth2Network network, final String genesisValidatorsRoot) {
    assertThat(network.genesisValidatorsRoot())
        .contains(Bytes32.fromHexString(genesisValidatorsRoot));
  }

  @Test
  void shouldFindNetworksLeniently() {
    assertThat(Eth2Network.fromStringLenient(" Hoodi ")).contains(Eth2Network.HOODI);
    assertThat(Eth2Network.fromStringLenient("less-swift")).contains(Eth2Network.LESS_SWIFT);
    assertThat(Eth2Network.fromStringLenient("mainet")).isEmpty();
  }
}
