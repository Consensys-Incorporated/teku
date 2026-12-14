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

package tech.pegasys.teku.cli.slashingprotection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.cli.slashingprotection.ImportCommand.updateLocalRecords;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.cli.BeaconNodeCommand;
import tech.pegasys.teku.cli.StartAction;
import tech.pegasys.teku.data.SlashingProtectionImporter;
import tech.pegasys.teku.ethereum.signingrecord.ValidatorSigningRecord;
import tech.pegasys.teku.infrastructure.logging.SubCommandLogger;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ImportCommandTest extends AbstractBeaconNodeCommandTest {
  private static final String PUBKEY =
      "0xa99a76ed7796f7be22d5b7e85deeb7c5677e88e511e0b337618f8c4eb61349b4bf2d153f649f7b53359fe8b94a38e44c";

  private static final Bytes32 MAINNET_ROOT =
      Bytes32.fromHexString("0x4b363db94e286120d76eb905340fdd4e54bfe9f06bf33ff6cf5ad27f511bfe95");
  private static final Bytes32 HOODI_ROOT =
      Bytes32.fromHexString("0x212f13fc4df078b6cb7db228f1c8307566dcecf900867401a92023d7ba99cb5f");

  private final SubCommandLogger log = mock(SubCommandLogger.class);

  @Test
  void shouldRejectOtherNetworkBeforeCreatingRecord(@TempDir final Path tempDir)
      throws IOException {
    final Path file = tempDir.resolve("import.json");
    Files.writeString(
        file,
        """
        {"metadata":{"interchange_format_version":"5","genesis_validators_root":"%s"},
         "data":[{"pubkey":"%s","signed_blocks":[],"signed_attestations":[]}]}
        """
            .formatted(Bytes32.ZERO, PUBKEY));
    final Path record =
        tempDir.resolve("validator/slashprotection").resolve(PUBKEY.substring(2) + ".yml");
    final String[] args = {
      "slashing-protection",
      "import",
      "--data-path",
      tempDir.toString(),
      "--from",
      file.toString(),
      "--genesis-validators-root",
      Bytes32.fromHexString("0x01").toHexString()
    };

    assertThat(beaconNodeCommand.parse(args)).isOne();
    assertThat(record).doesNotExist();

    args[7] = Bytes32.ZERO.toHexString();
    assertThat(beaconNodeCommand.parse(args)).isZero();
    assertThat(record).exists();
  }

  @Test
  void shouldFailWhenImportFileCannotBeRead(@TempDir final Path tempDir) {
    final String[] args = {
      "slashing-protection",
      "import",
      "--data-path",
      tempDir.toString(),
      "--from",
      tempDir.resolve("missing.json").toString(),
      "--genesis-validators-root",
      Bytes32.ZERO.toHexString()
    };

    assertThat(parseCapturingStdErr(args))
        .isEqualTo("Cannot open %s for reading.%n".formatted(args[5]));
  }

  @Test
  void shouldFailWhenOutputPathIsNotADirectory(@TempDir final Path tempDir) throws IOException {
    final Path file = tempDir.resolve("import.json");
    Files.writeString(
        file,
        """
        {"metadata":{"interchange_format_version":"5","genesis_validators_root":"%s"},
         "data":[{"pubkey":"%s","signed_blocks":[],"signed_attestations":[]}]}
        """
            .formatted(Bytes32.ZERO, PUBKEY));
    final Path dataPath = tempDir.resolve("data");
    Files.createDirectories(dataPath.resolve("validator"));
    final Path slashProtectionPath = dataPath.resolve("validator/slashprotection");
    Files.writeString(slashProtectionPath, "not a directory");
    final String[] args = {
      "slashing-protection",
      "import",
      "--data-path",
      dataPath.toString(),
      "--from",
      file.toString(),
      "--genesis-validators-root",
      Bytes32.ZERO.toHexString()
    };

    assertThat(parseCapturingStdErr(args))
        .isEqualTo(
            "Path %s is not a directory or can't be written to.%n".formatted(slashProtectionPath));
    assertThat(getCommandLineOutput()).isEmpty();
  }

  /** Runs the command, checks it fails and returns what it printed to stderr. */
  private String parseCapturingStdErr(final String[] args) {
    final CommandResult result = parseCapturingResult(args);
    assertThat(result.exitCode()).isOne();
    return result.stdErr();
  }

  private CommandResult parseCapturingResult(final String[] args) {
    return parseCapturingResult(beaconNodeCommand, args);
  }

  private static CommandResult parseCapturingResult(
      final BeaconNodeCommand command, final String[] args) {
    final PrintStream originalErr = System.err;
    final ByteArrayOutputStream err = new ByteArrayOutputStream();
    System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    try {
      final int exitCode = command.parse(args);
      return new CommandResult(exitCode, err.toString(StandardCharsets.UTF_8));
    } finally {
      System.setErr(originalErr);
    }
  }

  private record CommandResult(int exitCode, String stdErr) {}

  @Test
  void shouldImportRootlessInterchangeWithoutRootWhenNoNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    final CommandResult result = importRootless(tempDir);

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).isEmpty();
  }

  @Test
  void shouldKeepExistingRecordRootlessWhenNoNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    writeExistingRecord(tempDir, Optional.empty());

    final CommandResult result = importRootless(tempDir);

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecord(tempDir))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.empty(), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2)));
  }

  @Test
  void shouldKeepRootOfExistingRecordWhenNoNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    writeExistingRecord(tempDir, Optional.of(HOODI_ROOT));

    final CommandResult result = importRootless(tempDir);

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldImportMainnetInterchangeWhenNoNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    final CommandResult result = importWithRoot(tempDir, MAINNET_ROOT);

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(MAINNET_ROOT);
  }

  @Test
  void shouldRejectInterchangeFromAnotherNetworkWhenNoNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    final CommandResult result = importWithRoot(tempDir, HOODI_ROOT);

    assertThat(result.exitCode()).isOne();
    assertThat(result.stdErr())
        .isEqualTo(
            ("Interchange genesis validators root %s is not the mainnet root %s. Set --network or"
                    + " --genesis-validators-root to import it for another network.%n")
                .formatted(HOODI_ROOT, MAINNET_ROOT));
    assertThat(recordPath(tempDir)).doesNotExist();
  }

  @Test
  void shouldRejectExistingRecordFromAnotherNetworkWhenNetworkIsSet(@TempDir final Path tempDir)
      throws IOException {
    writeExistingRecord(tempDir, Optional.of(HOODI_ROOT));

    final CommandResult result = importRootless(tempDir, "--network", "mainnet");

    assertThat(result.exitCode()).isOne();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldUseNetworkFromConfigFile(@TempDir final Path tempDir) throws IOException {
    final Path configFile = tempDir.resolve("config.yaml");
    Files.writeString(configFile, "network: hoodi\n");

    final CommandResult result = importRootless(tempDir, "--config-file", configFile.toString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldUseNetworkFromEnvironment(@TempDir final Path tempDir) throws IOException {
    final BeaconNodeCommand command =
        new BeaconNodeCommand(
            outputWriter,
            errorWriter,
            Map.of("TEKU_NETWORK", "hoodi"),
            mock(StartAction.class),
            loggingConfigurator);

    final CommandResult result = parseCapturingResult(command, rootlessImportArgs(tempDir));

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldReadRootOfCustomNetworkFromGenesisState(@TempDir final Path tempDir)
      throws IOException {
    final Path networkConfig = writeCustomNetworkConfig(tempDir);
    final BeaconState genesisState =
        new DataStructureUtil(TestSpecFactory.createMinimalPhase0()).randomBeaconState();
    final Path genesisStateFile = tempDir.resolve("genesis.ssz");
    Files.write(genesisStateFile, genesisState.sszSerialize().toArrayUnsafe());
    final Path configFile = tempDir.resolve("teku.yaml");
    Files.writeString(
        configFile,
        "network: \"%s\"\ngenesis-state: \"%s\"\n".formatted(networkConfig, genesisStateFile));

    final CommandResult result = importRootless(tempDir, "--config-file", configFile.toString());

    assertThat(result.exitCode()).describedAs(result.stdErr()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(genesisState.getGenesisValidatorsRoot());
  }

  @Test
  void shouldFailWhenGenesisStateOfCustomNetworkCannotBeRead(@TempDir final Path tempDir)
      throws IOException {
    final Path networkConfig = writeCustomNetworkConfig(tempDir);
    final Path genesisStateFile = tempDir.resolve("missing.ssz");

    final CommandResult result =
        importRootless(
            tempDir,
            "--network",
            networkConfig.toString(),
            "--genesis-state",
            genesisStateFile.toString());

    assertThat(result.exitCode()).isOne();
    assertThat(result.stdErr())
        .startsWith(
            "Failed to read the genesis validators root of %s from %s: "
                .formatted(networkConfig, genesisStateFile))
        .endsWith(". Supply --genesis-validators-root.%n".formatted());
    assertThat(tempDir.resolve("validator")).doesNotExist();
  }

  @Test
  void shouldUseRootForCustomNetworkWithoutReadingState(@TempDir final Path tempDir)
      throws IOException {
    final Path networkConfig = writeCustomNetworkConfig(tempDir);
    final Bytes32 root = Bytes32.fromHexString("0x01");

    final CommandResult result =
        importRootless(
            tempDir,
            "--network",
            networkConfig.toString(),
            "--genesis-state",
            tempDir.resolve("missing.ssz").toString(),
            "--genesis-validators-root",
            root.toHexString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(root);
  }

  @Test
  void shouldNotReadStateOfNetworkWithKnownRoot(@TempDir final Path tempDir) throws IOException {
    final CommandResult result =
        importRootless(
            tempDir,
            "--network",
            "hoodi",
            "--genesis-state",
            tempDir.resolve("missing.ssz").toString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldDescribeNetworkOptionInHelp() {
    assertThat(beaconNodeCommand.parse(new String[] {"slashing-protection", "import", "--help"}))
        .isZero();
    final String help = getCommandLineOutput().replaceAll("\\s+", " ");

    assertThat(help)
        .contains(ImportOptionsTransformer.NETWORK_DESCRIPTION)
        .contains("--genesis-validators-root")
        .contains("--genesis-state")
        .contains("--initial-state");
    ImportOptionsTransformer.UNUSED_OPTIONS.forEach(
        option -> assertThat(help).doesNotContain(option));
  }

  @Test
  void shouldUseRootOfKnownNetwork(@TempDir final Path tempDir) throws IOException {
    final CommandResult result = importRootless(tempDir, "--network", "hoodi");

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldFailForNetworkWithoutKnownRootOrState(@TempDir final Path tempDir) throws IOException {
    final CommandResult result = importRootless(tempDir, "--network", "minimal");

    assertThat(result.exitCode()).isOne();
    assertThat(result.stdErr())
        .isEqualTo(
            ("No genesis validators root is known for minimal and it has no genesis or initial"
                    + " state to read it from. Supply --genesis-state or"
                    + " --genesis-validators-root.%n")
                .formatted());
    assertThat(tempDir.resolve("validator")).doesNotExist();
  }

  @Test
  void shouldFailForUnknownNetworkWithoutRoot(@TempDir final Path tempDir) throws IOException {
    final CommandResult result = importRootless(tempDir, "--network", "mainet");

    assertThat(result.exitCode()).isOne();
    assertThat(result.stdErr())
        .startsWith("Failed to load network mainet: ")
        .endsWith(". Check --network, or supply --genesis-validators-root.%n".formatted());
    assertThat(tempDir.resolve("validator")).doesNotExist();
  }

  @Test
  void shouldFailWhenNetworkAndRootDoNotMatch(@TempDir final Path tempDir) throws IOException {
    final CommandResult result =
        importRootless(
            tempDir, "--network", "hoodi", "--genesis-validators-root", MAINNET_ROOT.toHexString());

    assertThat(result.exitCode()).isOne();
    assertThat(result.stdErr())
        .isEqualTo(
            "--genesis-validators-root does not match --network hoodi (expected %s).%n"
                .formatted(HOODI_ROOT));
    assertThat(tempDir.resolve("validator")).doesNotExist();
  }

  @Test
  void shouldImportWhenNetworkAndRootMatch(@TempDir final Path tempDir) throws IOException {
    final CommandResult result =
        importRootless(
            tempDir, "--network", "hoodi", "--genesis-validators-root", HOODI_ROOT.toHexString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(HOODI_ROOT);
  }

  @Test
  void shouldUseRootForNetworkWithoutKnownRoot(@TempDir final Path tempDir) throws IOException {
    final Bytes32 root = Bytes32.fromHexString("0x01");
    final CommandResult result =
        importRootless(
            tempDir, "--network", "ephemery", "--genesis-validators-root", root.toHexString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(root);
  }

  @Test
  void shouldUseRootWithoutNetwork(@TempDir final Path tempDir) throws IOException {
    final Bytes32 root = Bytes32.fromHexString("0x01");
    final CommandResult result =
        importRootless(tempDir, "--genesis-validators-root", root.toHexString());

    assertThat(result.exitCode()).isZero();
    assertThat(importedRecordRoot(tempDir)).contains(root);
  }

  @Test
  void shouldRejectNetworkBeforeSubcommand(@TempDir final Path tempDir) throws IOException {
    final Path file = tempDir.resolve("import.json");
    Files.writeString(
        file,
        """
        {"metadata":{"interchange_format_version":"5"},
         "data":[{"pubkey":"%s","signed_blocks":[],"signed_attestations":[]}]}
        """
            .formatted(PUBKEY));
    final String[] args = {
      "--network",
      "hoodi",
      "slashing-protection",
      "import",
      "--data-path",
      tempDir.toString(),
      "--from",
      file.toString()
    };

    assertThat(parseCapturingStdErr(args))
        .isEqualTo(
            "--network must be specified after the import command, not before it.%n".formatted());
    assertThat(tempDir.resolve("validator/slashprotection").resolve(PUBKEY.substring(2) + ".yml"))
        .doesNotExist();
  }

  /** Imports an interchange with no genesis validators root. */
  private CommandResult importRootless(final Path tempDir, final String... extraArgs)
      throws IOException {
    return parseCapturingResult(rootlessImportArgs(tempDir, extraArgs));
  }

  private static String[] rootlessImportArgs(final Path tempDir, final String... extraArgs)
      throws IOException {
    final Path file = tempDir.resolve("import.json");
    Files.writeString(
        file,
        """
        {"metadata":{"interchange_format_version":"5"},
         "data":[{"pubkey":"%s","signed_blocks":[],"signed_attestations":[]}]}
        """
            .formatted(PUBKEY));
    return importArgs(tempDir, file, extraArgs);
  }

  private CommandResult importWithRoot(
      final Path tempDir, final Bytes32 genesisValidatorsRoot, final String... extraArgs)
      throws IOException {
    final Path file = tempDir.resolve("import.json");
    Files.writeString(
        file,
        """
        {"metadata":{"interchange_format_version":"5","genesis_validators_root":"%s"},
         "data":[{"pubkey":"%s","signed_blocks":[],"signed_attestations":[]}]}
        """
            .formatted(genesisValidatorsRoot, PUBKEY));
    return parseCapturingResult(importArgs(tempDir, file, extraArgs));
  }

  private static String[] importArgs(
      final Path tempDir, final Path file, final String... extraArgs) {
    return Stream.concat(
            Stream.of(
                "slashing-protection",
                "import",
                "--data-path",
                tempDir.toString(),
                "--from",
                file.toString()),
            Stream.of(extraArgs))
        .toArray(String[]::new);
  }

  /** Writes the config of a network Teku has no genesis validators root for. */
  private static Path writeCustomNetworkConfig(final Path tempDir) throws IOException {
    final Path networkConfig = tempDir.resolve("network-config.yaml");
    try (final InputStream minimalConfig =
        SpecConfig.class.getResourceAsStream("configs/minimal.yaml")) {
      assertThat(minimalConfig).isNotNull();
      Files.copy(minimalConfig, networkConfig);
    }
    return networkConfig;
  }

  private static void writeExistingRecord(
      final Path tempDir, final Optional<Bytes32> genesisValidatorsRoot) throws IOException {
    Files.createDirectories(recordPath(tempDir).getParent());
    Files.write(
        recordPath(tempDir),
        new ValidatorSigningRecord(
                genesisValidatorsRoot, UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2))
            .toBytes()
            .toArrayUnsafe());
  }

  private static Path recordPath(final Path tempDir) {
    return tempDir.resolve("validator/slashprotection").resolve(PUBKEY.substring(2) + ".yml");
  }

  private static ValidatorSigningRecord importedRecord(final Path tempDir) throws IOException {
    return ValidatorSigningRecord.fromBytes(Bytes.wrap(Files.readAllBytes(recordPath(tempDir))));
  }

  private static Optional<Bytes32> importedRecordRoot(final Path tempDir) throws IOException {
    return importedRecord(tempDir).genesisValidatorsRoot();
  }

  @Test
  void shouldSucceedWhenEveryValidatorIsImported(@TempDir final Path tempDir) throws IOException {
    final SlashingProtectionImporter importer = initialiseImporter(tempDir, "3", "4");

    assertThat(updateLocalRecords(importer, log)).isTrue();
    verify(log, never()).error(anyString());
  }

  @Test
  void shouldFailAndReportValidatorsThatWereNotImported(@TempDir final Path tempDir)
      throws IOException {
    final SlashingProtectionImporter importer = initialiseImporter(tempDir, "8", "7");

    assertThat(updateLocalRecords(importer, log)).isFalse();
    verify(log)
        .error(
            PUBKEY
                + ": Slashing protection data could not be imported: "
                + "signed attestation source epoch 8 is after its target epoch 7");
    verify(log).error("Slashing protection data was not imported for 1 validator(s).");
  }

  private static SlashingProtectionImporter initialiseImporter(
      final Path tempDir, final String sourceEpoch, final String targetEpoch) throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        "{\"metadata\":{\"interchange_format_version\":\"5\",\"genesis_validators_root\":"
            + "\"0x0000000000000000000000000000000000000000000000000000000000123456\"},"
            + "\"data\":[{\"pubkey\":\""
            + PUBKEY
            + "\",\"signed_blocks\":[],\"signed_attestations\":[{\"source_epoch\":\""
            + sourceEpoch
            + "\",\"target_epoch\":\""
            + targetEpoch
            + "\"}]}]}");
    final Path slashProtectionPath = Files.createDirectories(tempDir.resolve("slashprotection"));
    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(
            slashProtectionPath, Optional.of(Bytes32.fromHexString("0x123456")));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    return importer;
  }
}
