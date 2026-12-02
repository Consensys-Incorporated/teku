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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.networks.Eth2Network;

/** X_COMMITTEE_COUNTS (consensus-specs #5879): reading, checking and publishing the rotation. */
class XCommitteeCountsConfigTest {

  // The minimal config is PQ from genesis, as a rotation needs
  private static final Consumer<SpecConfigBuilder> PQ_AT_GENESIS =
      builder ->
          builder
              .altairForkEpoch(ZERO)
              .bellatrixForkEpoch(ZERO)
              .capellaForkEpoch(ZERO)
              .denebForkEpoch(ZERO)
              .electraForkEpoch(ZERO)
              .fuluForkEpoch(ZERO)
              .gloasForkEpoch(ZERO)
              .eip8483ForkEpoch(ZERO)
              .pqForkEpoch(ZERO);

  @Test
  void isEmptyByDefaultAndPublishedAsAnEmptyList() {
    final SpecConfigPq config = load(Map.of());

    assertThat(config.getXCommitteeCounts()).isEmpty();
    assertThat(config.getRawConfig()).containsEntry("X_COMMITTEE_COUNTS", List.of());
  }

  @Test
  void isPublishedAsAnEmptyListWhenTheConfigOmitsIt(@TempDir final Path tempDir)
      throws IOException {
    final Path file = minimalConfigWith(tempDir, null);

    final SpecConfigPq config =
        SpecConfigPq.required(
            SpecConfigLoader.loadConfig(file.toString(), PQ_AT_GENESIS).specConfig());

    assertThat(config.getXCommitteeCounts()).isEmpty();
    assertThat(config.getRawConfig()).containsEntry("X_COMMITTEE_COUNTS", List.of());
  }

  @Test
  void readsTheInlineYamlListInOrder(@TempDir final Path tempDir) throws IOException {
    final Path file = minimalConfigWith(tempDir, "X_COMMITTEE_COUNTS: [2, 4, 1]");

    final SpecConfigPq config =
        SpecConfigPq.required(
            SpecConfigLoader.loadConfig(file.toString(), PQ_AT_GENESIS).specConfig());

    // The order is kept, never sorted
    assertThat(config.getXCommitteeCounts()).containsExactly(2, 4, 1);
    // The config API publishes it as an array of decimal strings
    assertThat(config.getRawConfig()).containsEntry("X_COMMITTEE_COUNTS", List.of("2", "4", "1"));
  }

  @Test
  void readsTheConfigApisArrayOfDecimalStrings() {
    // As a validator client loads its beacon node's /eth/v1/config/spec, whose values are strings
    final Map<String, Object> remote = new HashMap<>();
    remote.put("PRESET_BASE", "minimal");
    remote.put("CONFIG_NAME", "minimal");
    List.of("ALTAIR", "BELLATRIX", "CAPELLA", "DENEB", "ELECTRA", "FULU", "GLOAS", "EIP8483", "PQ")
        .forEach(fork -> remote.put(fork + "_FORK_EPOCH", "0"));
    remote.put("X_COMMITTEE_COUNTS", List.of("4", "2", "1"));

    final SpecConfigPq config =
        SpecConfigPq.required(SpecConfigLoader.loadRemoteConfig(remote).specConfig());

    assertThat(config.getXCommitteeCounts()).containsExactly(4, 2, 1);
    assertThat(config.getRawConfig()).containsEntry("X_COMMITTEE_COUNTS", List.of("4", "2", "1"));
  }

  @Test
  void acceptsASingleCount() {
    assertThat(load(Map.of("X_COMMITTEE_COUNTS", List.of("1"))).getXCommitteeCounts())
        .containsExactly(1);
  }

  static List<Object[]> invalidCounts() {
    return List.of(
        new Object[] {List.of("3"), "powers of two"},
        new Object[] {List.of("4", "0"), "powers of two"},
        new Object[] {List.of("2", "4", "2"), "distinct"},
        // The minimal config's X_MAX_COMMITTEE_COUNT_PER_SLOT is 4
        new Object[] {List.of("8"), "X_MAX_COMMITTEE_COUNT_PER_SLOT"},
        new Object[] {List.of("0x4"), "decimal"},
        new Object[] {List.of("-1"), "decimal"},
        new Object[] {List.of("18446744073709551616"), "X_COMMITTEE_COUNTS"},
        new Object[] {List.of(Map.of("COUNT", "4")), "uint64"},
        new Object[] {"4", "sequence"});
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidCounts")
  void rejectsInvalidCountsRatherThanRepairingThem(final Object counts, final String message) {
    assertThatThrownBy(() -> load(Map.of("X_COMMITTEE_COUNTS", counts)))
        .isInstanceOf(IllegalArgumentException.class)
        .satisfies(
            e ->
                assertThat(e.getMessage() + " " + e.getCause())
                    .contains("X_COMMITTEE_COUNTS")
                    .contains(message));
  }

  @Test
  void rejectsCountsAboveALoweredXMaxCommitteeCountPerSlot() {
    assertThatThrownBy(
            () ->
                load(
                    Map.of(
                        "X_MAX_COMMITTEE_COUNT_PER_SLOT", "1", "X_COMMITTEE_COUNTS", List.of("2"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("X_MAX_COMMITTEE_COUNT_PER_SLOT (1)");
  }

  @Test
  void rejectsARotationOnANetworkThatIsNotPqFromGenesis() {
    assertThatThrownBy(
            () ->
                SpecConfigLoader.loadConfig(
                    Eth2Network.MINIMAL.configName(),
                    PQ_AT_GENESIS.andThen(builder -> builder.pqForkEpoch(UInt64.ONE)),
                    Map.of("X_COMMITTEE_COUNTS", List.of("2"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("PQ_FORK_EPOCH");
  }

  @Test
  void anEmptyRotationNeedsNoPqFork() {
    assertThat(
            SpecConfigLoader.loadConfig(
                    Eth2Network.MINIMAL.configName(),
                    __ -> {},
                    Map.of("X_COMMITTEE_COUNTS", List.of()))
                .specConfig()
                .getRawConfig())
        .containsEntry("X_COMMITTEE_COUNTS", List.of());
  }

  private static SpecConfigPq load(final Map<String, Object> overrides) {
    return SpecConfigPq.required(
        SpecConfigLoader.loadConfig(Eth2Network.MINIMAL.configName(), PQ_AT_GENESIS, overrides)
            .specConfig());
  }

  /** The minimal config, with its X_COMMITTEE_COUNTS line replaced by {@code line}, or removed. */
  private static Path minimalConfigWith(final Path tempDir, final String line) throws IOException {
    final String minimal;
    try (InputStream in =
        XCommitteeCountsConfigTest.class.getResourceAsStream(
            "/tech/pegasys/teku/spec/config/configs/minimal.yaml")) {
      minimal = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertThat(minimal).contains("X_COMMITTEE_COUNTS: []\n");
    final Path file = tempDir.resolve("minimal.yaml");
    Files.writeString(
        file, minimal.replace("X_COMMITTEE_COUNTS: []\n", line == null ? "" : line + "\n"));
    return file;
  }
}
