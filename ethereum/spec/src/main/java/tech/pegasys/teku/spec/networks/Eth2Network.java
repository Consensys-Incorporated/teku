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

import java.util.Locale;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;

public enum Eth2Network {
  // Live networks
  MAINNET("mainnet", "0x4b363db94e286120d76eb905340fdd4e54bfe9f06bf33ff6cf5ad27f511bfe95"),
  SEPOLIA("sepolia", "0xd8ea171f3c94aea21ebc42a1ed61052acf3f9209c00e4efbaaddac09ed9b8078"),
  LUKSO("lukso", "0xa27edd68cde5c396f499157945d062a010308ce5ed5719a6b1e12ad2a51b97e6"),
  GNOSIS("gnosis", "0xf5dcb5564e829aab27264b9becd5dfaa017085611224cb3036f573368dbb9d47"),
  CHIADO("chiado", "0x9d642dac73058fbf39c0ae41ab1e34e4d889043cb199851ded7095bc99eb4c1e"),
  HOLESKY("holesky", "0x9143aa7c615a7f7115e2b6aac319c03529df8242ae705fba9df39b79c59fa8b1"),
  EPHEMERY("ephemery"),
  HOODI("hoodi", "0x212f13fc4df078b6cb7db228f1c8307566dcecf900867401a92023d7ba99cb5f"),
  PLATABERGET("plataberget", "0xbb4a1a9e3f7f4e10edcd734e4acc3b5ffd4f830efe0af2748fa458cfee5d2658"),
  // Test networks
  MINIMAL("minimal"),
  SWIFT("swift"),
  LESS_SWIFT("less-swift");

  private final String configName;
  private final Optional<Bytes32> genesisValidatorsRoot;

  Eth2Network(final String configName) {
    this.configName = configName;
    this.genesisValidatorsRoot = Optional.empty();
  }

  Eth2Network(final String configName, final String genesisValidatorsRoot) {
    this.configName = configName;
    this.genesisValidatorsRoot = Optional.of(Bytes32.fromHexStringStrict(genesisValidatorsRoot));
  }

  public Optional<Bytes32> genesisValidatorsRoot() {
    return genesisValidatorsRoot;
  }

  public String configName() {
    return configName;
  }

  public static Eth2Network fromString(final String networkName) {
    return fromStringLenient(networkName)
        .orElseThrow(() -> new IllegalArgumentException("Unknown network: " + networkName));
  }

  public static Optional<Eth2Network> fromStringLenient(final String networkName) {
    final String normalizedNetworkName =
        networkName.strip().toUpperCase(Locale.US).replace("-", "_");
    for (Eth2Network value : values()) {
      if (value.name().equals(normalizedNetworkName)) {
        return Optional.of(value);
      }
    }
    return Optional.empty();
  }
}
