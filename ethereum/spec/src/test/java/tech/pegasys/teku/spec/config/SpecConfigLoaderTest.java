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

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;
import static tech.pegasys.teku.spec.config.SpecConfigAssertions.assertAllAltairFieldsSet;
import static tech.pegasys.teku.spec.config.SpecConfigAssertions.assertAllBellatrixFieldsSet;
import static tech.pegasys.teku.spec.config.SpecConfigAssertions.assertAllFieldsSet;
import static tech.pegasys.teku.spec.config.SpecConfigLoader.EPHEMERY_CONFIG_URL;
import static tech.pegasys.teku.spec.networks.Eth2Network.EPHEMERY;

import com.google.common.io.Resources;
import java.io.BufferedReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.commons.io.IOUtils;
import org.assertj.core.api.AssertionsForInterfaceTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecFactory;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.networks.Eth2Network;

public class SpecConfigLoaderTest {

  @ParameterizedTest(name = "{0}")
  @EnumSource(Eth2Network.class)
  public void shouldLoadAllKnownNetworks(final Eth2Network network) throws Exception {
    assumeThat(network).isNotEqualTo(EPHEMERY);
    final SpecConfig config = SpecConfigLoader.loadConfigStrict(network.configName()).specConfig();
    // testing latest SpecConfig ensures all fields will be asserted on
    assertAllFieldsSet(config, SpecConfigElectra.class);
  }

  @Test
  void shouldLoadEphemeryNetwork() throws Exception {
    final SpecConfig config = SpecConfigLoader.loadConfig(EPHEMERY_CONFIG_URL).specConfig();
    assertAllFieldsSet(config, SpecConfigElectra.class);
  }

  /**
   * For the three networks supported by Infura, go the extra mile and ensure the CONFIG_NAME key is
   * still included in the raw config which is exposed by the config/spec REST API.
   *
   * <p>Prior to Altair, Lighthouse required this field to be a known testnet name, mainnet or
   * minimal. Post-Altair we will be able to remove this as the new PRESET_BASE key will be
   * sufficient.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"hoodi", "mainnet"})
  public void shouldMaintainConfigNameBackwardsCompatibility(final String name) {
    final SpecConfig config = SpecConfigLoader.loadConfig(name).specConfig();
    assertThat(config.getRawConfig().get("CONFIG_NAME")).isEqualTo(name);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "mainnet,501248",
    "hoodi,148672",
    "sepolia,373880",
    // far future: these networks have not set an epoch
    "minimal,18446744073709551615",
    "gnosis,18446744073709551615",
    "plataberget,18446744073709551615"
  })
  public void shouldSetAttesterSlashingsDisabledEpoch(final String network, final String epoch) {
    final SpecConfig config = SpecConfigLoader.loadConfigStrict(network).specConfig();

    assertThat(SpecConfigFulu.required(config).getAttesterSlashingsDisabledEpoch())
        .isEqualTo(UInt64.valueOf(epoch));
    // config/spec publishes the raw config, so it needs the value even when it is the default
    assertThat(config.getRawConfig().get("ATTESTER_SLASHINGS_DISABLED_EPOCH")).hasToString(epoch);
  }

  @Test
  public void shouldNotDisableAttesterSlashingsWhenEpochIsNotConfigured(@TempDir final Path tempDir)
      throws Exception {
    // Strict loading stops the missing value being defaulted from the builtin mainnet config
    final Path configFile =
        writeMainnetConfigWithout(tempDir, "ATTESTER_SLASHINGS_DISABLED_EPOCH:");

    final SpecConfig config =
        SpecConfigLoader.loadConfig(configFile.toString(), true, __ -> {}).specConfig();

    assertThat(SpecConfigFulu.required(config).getAttesterSlashingsDisabledEpoch())
        .isEqualTo(SpecConfig.FAR_FUTURE_EPOCH);
  }

  @Test
  public void shouldScheduleGloasOnMainnet() {
    final SpecConfig config = SpecConfigLoader.loadConfig("mainnet").specConfig();

    assertThat(config.getGloasForkEpoch()).isEqualTo(UInt64.valueOf(505600));
    AssertionsForInterfaceTypes.assertThat(SpecConfigGloas.required(config).getGasLimitSchedule())
        .containsExactly(
            new GasLimitScheduleEntry(UInt64.valueOf(505600), UInt64.valueOf(200_000_000)));
  }

  @Test
  public void shouldLoadConfigWithoutGasLimitSchedule(@TempDir final Path tempDir)
      throws Exception {
    // a config predating EIP-8261 must still load: the field is optional. Strict loading stops the
    // missing field being defaulted from the builtin mainnet config, which now schedules a gas
    // limit
    final Path configFile = writeMainnetConfigWithout(tempDir, "GAS_LIMIT_SCHEDULE:");

    final SpecConfig config =
        SpecConfigLoader.loadConfig(configFile.toString(), true, __ -> {}).specConfig();

    AssertionsForInterfaceTypes.assertThat(SpecConfigGloas.required(config).getGasLimitSchedule())
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"mainnet", "minimal"})
  public void shouldLoadHezeConfigWithoutInclusionListKeys(
      final String preset, @TempDir final Path tempDir) throws Exception {
    final Map<String, Object> configValues;
    try (final InputStream inputStream =
        SpecConfig.class.getResourceAsStream("configs/" + preset + ".yaml")) {
      configValues = new YamlConfigReader().readValues(inputStream);
    }
    configValues.keySet().removeIf(key -> key.contains("INCLUSION_LIST"));
    configValues.replaceAll((key, value) -> key.endsWith("_FORK_EPOCH") ? "0" : value);
    configValues.put("CONFIG_NAME", "hegota-devnet-0");
    configValues.put("HEZE_FORK_EPOCH", "1");
    configValues.put("IZAR_FORK_EPOCH", SpecConfig.FAR_FUTURE_EPOCH.toString());
    final Path configFile = tempDir.resolve("hegota.yaml");
    Files.writeString(configFile, new Yaml().dump(configValues));

    final SpecConfigAndParent<? extends SpecConfig> loadedConfig =
        SpecConfigLoader.loadConfigStrict(configFile.toString());
    final SpecConfig config = loadedConfig.specConfig();
    final Spec spec = SpecFactory.create(loadedConfig);

    assertThat(config.getHezeForkEpoch()).isEqualTo(UInt64.ONE);
    assertThat(spec.atEpoch(UInt64.ZERO).getMilestone()).isEqualTo(SpecMilestone.GLOAS);
    assertThat(spec.atEpoch(UInt64.ONE).getMilestone()).isEqualTo(SpecMilestone.HEZE);
    AssertionsForInterfaceTypes.assertThat(config.getRawConfig().keySet())
        .noneMatch(key -> key.contains("INCLUSION_LIST"));
  }

  @Test
  public void shouldLoadConfigWithGasLimitSchedule(@TempDir final Path tempDir) throws Exception {
    final Path configFile =
        writeMainnetConfigWithout(tempDir, "GLOAS_FORK_EPOCH:", "GAS_LIMIT_SCHEDULE:");
    try (final FileWriter writer =
        new FileWriter(configFile.toFile(), StandardCharsets.UTF_8, true)) {
      writer.write(
          """

          GLOAS_FORK_EPOCH: 500000
          GAS_LIMIT_SCHEDULE:
            - EPOCH: 510000
              GAS_LIMIT: 45000000
            - EPOCH: 500000
              GAS_LIMIT: 60000000
          """);
    }

    final SpecConfig config = SpecConfigLoader.loadConfigStrict(configFile.toString()).specConfig();

    // entries are sorted by epoch
    AssertionsForInterfaceTypes.assertThat(SpecConfigGloas.required(config).getGasLimitSchedule())
        .containsExactly(
            new GasLimitScheduleEntry(UInt64.valueOf(500000), UInt64.valueOf(60_000_000)),
            new GasLimitScheduleEntry(UInt64.valueOf(510000), UInt64.valueOf(45_000_000)));
  }

  @Test
  public void shouldNotVerifyGasLimitScheduleWhenGloasIsNotScheduled(@TempDir final Path tempDir)
      throws Exception {
    final Path configFile =
        writeMainnetConfigWithout(tempDir, "GLOAS_FORK_EPOCH:", "GAS_LIMIT_SCHEDULE:");
    try (final FileWriter writer =
        new FileWriter(configFile.toFile(), StandardCharsets.UTF_8, true)) {
      writer.write(
          """

          GLOAS_FORK_EPOCH: 18446744073709551615
          GAS_LIMIT_SCHEDULE:
            - EPOCH: 500000
              GAS_LIMIT: 60000000
          """);
    }

    final SpecConfig config = SpecConfigLoader.loadConfigStrict(configFile.toString()).specConfig();

    assertThat(config.getGloasForkEpoch()).isEqualTo(SpecConfig.FAR_FUTURE_EPOCH);
    AssertionsForInterfaceTypes.assertThat(SpecConfigGloas.required(config).getGasLimitSchedule())
        .hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  public void shouldLoadAPqNetworksConfigWithOrWithoutFocilKeys(
      final boolean withFocilKeys, @TempDir final Path tempDir) throws Exception {
    // As eth-beacon-genesis writes a config for pq-orbit, which has no FOCIL; other configs
    // still carry its keys, which Teku ignores since FOCIL was declined for Hegota
    final String focilKeys =
        """
        INCLUSION_LIST_DUE_BPS: 6667
        MAX_REQUEST_INCLUSION_LIST: 16
        MIN_SLOTS_FOR_INCLUSION_LISTS_REQUESTS: 1
        MAX_TRANSACTIONS_BYTES_PER_INCLUSION_LIST: 8192
        EIP7805_FORK_VERSION: 0xe7805000
        EIP7805_FORK_EPOCH: 18446744073709551615
        """;
    final Path configFile = tempDir.resolve("config.yaml");
    try (final InputStream inputStream = getMainnetConfigAsStream()) {
      Files.writeString(
          configFile,
          IOUtils.toString(inputStream, StandardCharsets.UTF_8)
                  .lines()
                  .map(line -> line.replaceFirst("^([A-Z]+_FORK_EPOCH): .*", "$1: 0"))
                  // Not a built-in network, whose config would give missing values
                  .map(line -> line.replaceFirst("^CONFIG_NAME: .*", "CONFIG_NAME: 'testnet'"))
                  .collect(Collectors.joining("\n"))
              + "\n"
              + (withFocilKeys ? focilKeys : ""));
    }

    final SpecConfig config = SpecConfigLoader.loadConfigStrict(configFile.toString()).specConfig();

    assertThat(config.toVersionPq()).isPresent();
    assertThat(SpecConfigHeze.required(config).getHezeForkEpoch()).isEqualTo(UInt64.ZERO);
  }

  /**
   * Copies the bundled mainnet config, dropping each entry starting with one of the keys, together
   * with its indented continuation lines (such as the items of a list).
   */
  private Path writeMainnetConfigWithout(final Path tempDir, final String... keys)
      throws IOException {
    final Path configFile = tempDir.resolve("config.yaml");
    try (final InputStream inputStream = getMainnetConfigAsStream()) {
      final String config = IOUtils.toString(inputStream, StandardCharsets.UTF_8);
      final List<String> kept = new ArrayList<>();
      boolean dropping = false;
      for (final String line : config.lines().toList()) {
        if (dropping && line.startsWith(" ")) {
          continue;
        }
        dropping = Arrays.stream(keys).anyMatch(line::startsWith);
        if (!dropping) {
          kept.add(line);
        }
      }
      Files.writeString(configFile, String.join("\n", kept));
    }
    return configFile;
  }

  @Test
  public void shouldLoadMainnet() throws Exception {
    final SpecConfig config = SpecConfigLoader.loadConfig("mainnet").specConfig();
    assertAllBellatrixFieldsSet(config);
  }

  @Test
  public void shouldReadConfigByDefaults(@TempDir final Path tempDir) throws Exception {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(
        configFile,
        """
            CONFIG_NAME: 'mainnet'
            PRESET_BASE: 'mainnet'
            """);
    final SpecConfig config =
        SpecConfigLoader.loadConfig(configFile.toString(), false, true, __ -> {}).specConfig();
    assertAllBellatrixFieldsSet(config);
    assertAllBellatrixFieldsSet(config);
  }

  @Test
  public void shouldFailToReadConfigWithMissingItemsWhenStrict(@TempDir final Path tempDir)
      throws IOException {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(configFile, "CONFIG_NAME: 'mainnet'");
    assertThatThrownBy(
            () -> SpecConfigLoader.loadConfig(configFile.toString(), true, true, __ -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(
            "The specified network configuration had missing or invalid values for constants");
  }

  @Test
  public void shouldFailToReadConfigIfNotForgivingAndHasExtraItems(@TempDir final Path tempDir)
      throws Exception {
    final Path file = tempDir.resolve("mainnet.yml");
    try (final InputStream inputStream = getMainnetConfigAsStream()) {
      writeStreamToFile(inputStream, file);
    }
    try (FileWriter writer = new FileWriter(file.toFile(), StandardCharsets.UTF_8, true)) {
      writer.write("\nUNKNOWN_OPTION: FOO");
    }
    assertThatThrownBy(() -> SpecConfigLoader.loadConfig(file.toString(), true, false, __ -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Detected unknown spec config entries: UNKNOWN_OPTION");
  }

  @Test
  public void shouldReadConfigByDefaultsWithoutPreset(@TempDir final Path tempDir)
      throws Exception {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(configFile, "CONFIG_NAME: 'mainnet'\n");
    final SpecConfig config =
        SpecConfigLoader.loadConfig(configFile.toString(), false, true, __ -> {}).specConfig();
    assertAllBellatrixFieldsSet(config);
    assertAllBellatrixFieldsSet(config);
  }

  @Test
  public void shouldFailToReadConfigWithoutDefaulting(@TempDir final Path tempDir)
      throws Exception {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(configFile, "PRESET_BASE: 'mainnet'\n");
    assertThatThrownBy(
            () -> SpecConfigLoader.loadConfig(configFile.toString(), true, true, __ -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(
            "The specified network configuration had missing or invalid values for constants");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ALTAIR_FORK_VERSION",
        "BELLATRIX_FORK_VERSION",
        "CAPELLA_FORK_VERSION",
        "DENEB_FORK_VERSION"
      })
  public void shouldFailToReadConfigMissingKeyVariablesIfStrict(
      final String parameter, @TempDir final Path tempDir) throws Exception {
    final Path file = tempDir.resolve("mainnet.yml");
    try (final InputStream inputStream = getMainnetConfigAsStream();
        final FileWriter writer = new FileWriter(file.toFile(), StandardCharsets.UTF_8)) {
      final InputStreamReader isr = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
      final BufferedReader reader = new BufferedReader(isr);
      String line;
      while ((line = reader.readLine()) != null) {
        if (!line.contains(parameter)) {
          writer.write(line + "\n");
        }
      }
    }
    assertThatThrownBy(() -> SpecConfigLoader.loadConfig(file.toString(), true, true, __ -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(parameter);
  }

  @Test
  public void shouldFailToReadConfigWithMissingConfigName(@TempDir final Path tempDir)
      throws Exception {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(
        configFile,
        """
            CONFIG_NAME: 'missing'
            PRESET_BASE: 'mainnet'
            """);
    assertThatThrownBy(
            () -> SpecConfigLoader.loadConfig(configFile.toString(), true, true, __ -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(
            "The specified network configuration had missing or invalid values for constants");
  }

  @Test
  public void shouldLoadMainnetFromFileUrl() throws Exception {
    final URL url = getMainnetConfigResourceAsUrl();
    final SpecConfig config = SpecConfigLoader.loadConfig(url.toString()).specConfig();
    assertAllBellatrixFieldsSet(config);
  }

  @Test
  public void shouldLoadMainnetFromFile(@TempDir final Path tempDir) throws Exception {
    try (final InputStream inputStream = getMainnetConfigAsStream()) {
      final Path file = tempDir.resolve("mainnet.yml");
      writeStreamToFile(inputStream, file);
      final SpecConfig config =
          SpecConfigLoader.loadConfig(file.toAbsolutePath().toString()).specConfig();
      assertAllBellatrixFieldsSet(config);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"altairForkSpec.json", "mergeForkSpec.json", "bellatrixForkSpec.json"})
  void shouldLoadMainnetPreservingBackwardsCompatibilityWithRestApi(final String specFilename)
      throws Exception {
    try (final InputStream in =
        Resources.getResource(SpecConfigLoaderTest.class, specFilename).openStream()) {
      final SpecConfig config = SpecConfigLoader.loadRemoteConfig(readJsonConfig(in)).specConfig();
      assertAllAltairFieldsSet(config);
    }
  }

  @Test
  public void shouldHandleInvalidPresetValue_wrongType(@TempDir final Path tempDir)
      throws Exception {
    try (final InputStream inputStream = loadInvalidFile("invalidPreset_wrongType.yaml")) {
      final Path file = tempDir.resolve("invalid.yml");
      writeStreamToFile(inputStream, file);
      assertThatThrownBy(() -> SpecConfigLoader.loadConfig(file.toAbsolutePath().toString()))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Unable to load configuration for network \""
                  + file.toAbsolutePath()
                  + "\": Could not load spec config preset '300' specified in config '"
                  + file.toAbsolutePath()
                  + "'");
    }
  }

  @Test
  public void shouldHandleInvalidPresetValue_unknownPreset(@TempDir final Path tempDir)
      throws Exception {
    try (final InputStream inputStream = loadInvalidFile("invalidPreset_unknown.yaml")) {
      final Path file = tempDir.resolve("invalid.yml");
      writeStreamToFile(inputStream, file);
      assertThatThrownBy(() -> SpecConfigLoader.loadConfig(file.toAbsolutePath().toString()))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Unable to load configuration for network \""
                  + file.toAbsolutePath()
                  + "\": Could not load spec config preset 'foo' specified in config '"
                  + file.toAbsolutePath()
                  + "'")
          .hasRootCauseMessage(
              "Could not load spec config preset 'foo' specified in config '%s'",
              file.toAbsolutePath().toString());
    }
  }

  @Test
  public void shouldBeAbleToOverridePresetValues() {
    final URL configUrl = SpecConfigLoaderTest.class.getResource("standard/with-overrides.yaml");
    final SpecConfig config =
        SpecConfigLoader.loadConfig(configUrl.toString(), false, __ -> {}).specConfig();
    assertThat(config).isNotNull();
    assertThat(config.getMaxCommitteesPerSlot()).isEqualTo(12); // Mainnet preset is 64.
  }

  private void writeStreamToFile(final InputStream inputStream, final Path filePath)
      throws Exception {
    try (final OutputStream outputStream = Files.newOutputStream(filePath)) {
      IOUtils.copy(inputStream, outputStream);
    }
  }

  private InputStream getMainnetConfigAsStream() {
    return SpecConfig.class.getResourceAsStream("configs/mainnet.yaml");
  }

  private URL getMainnetConfigResourceAsUrl() {
    return SpecConfig.class.getResource("configs/mainnet.yaml");
  }

  private InputStream loadInvalidFile(final String file) {
    return getClass().getResourceAsStream("invalid/" + file);
  }

  private Map<String, Object> readJsonConfig(final InputStream source) {
    YamlConfigReader reader = new YamlConfigReader();
    return reader.readValues(source);
  }
}
