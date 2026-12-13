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

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.apache.logging.log4j.util.Strings;
import org.apache.tuweni.bytes.Bytes32;
import picocli.CommandLine;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.cli.converter.Bytes32Converter;
import tech.pegasys.teku.cli.converter.PicoCliVersionProvider;
import tech.pegasys.teku.cli.options.ValidatorClientDataOptions;
import tech.pegasys.teku.cli.util.SlashingProtectionCommandUtils;
import tech.pegasys.teku.data.SlashingProtectionImporter;
import tech.pegasys.teku.infrastructure.logging.SubCommandLogger;
import tech.pegasys.teku.spec.networks.Eth2Network;

@CommandLine.Command(
    name = "import",
    description =
        "Import slashing protection database. Supports minimal or complete interchange format.",
    showDefaultValues = true,
    mixinStandardHelpOptions = true,
    abbreviateSynopsis = true,
    versionProvider = PicoCliVersionProvider.class,
    synopsisHeading = "%n",
    descriptionHeading = "%nDescription:%n%n",
    optionListHeading = "%nOptions:%n",
    footerHeading = "%n",
    footer = "Teku is licensed under the Apache License 2.0")
public class ImportCommand implements Callable<Integer> {
  public static final SubCommandLogger SUB_COMMAND_LOG = new SubCommandLogger();

  @CommandLine.Mixin(name = "Data")
  private ValidatorClientDataOptions dataOptions;

  @CommandLine.Option(
      names = {"--from"},
      paramLabel = "<FILENAME>",
      description = "The file to import the slashing protection database from.",
      required = true,
      arity = "1")
  private String fromFileName = Strings.EMPTY;

  @CommandLine.Option(
      names = {"-n", "--network"},
      paramLabel = "<NETWORK>",
      description =
          "Destination network. Defaults to mainnet when neither network nor root is supplied.")
  private String network;

  @CommandLine.Option(
      names = "--genesis-validators-root",
      paramLabel = "<BYTES32>",
      description =
          "Genesis validators root of the destination network, from /eth/v1/beacon/genesis. "
              + "Required for networks without a known root. Must match --network if both are set.",
      converter = Bytes32Converter.class)
  private Bytes32 genesisValidatorsRoot;

  @CommandLine.Spec private CommandLine.Model.CommandSpec spec;

  @Override
  public Integer call() {
    // The beacon node has its own --network, which would leave this command on mainnet
    if (spec.root().commandLine().getParseResult().hasMatchedOption("--network")) {
      SUB_COMMAND_LOG.error("--network must be specified after the import command, not before it.");
      return 1;
    }
    final Path slashProtectionPath =
        SlashingProtectionCommandUtils.getSlashingProtectionPath(dataOptions);
    final File importFile = new File(fromFileName);
    final String destination = network == null ? Eth2Network.MAINNET.configName() : network;
    final Optional<Eth2Network> knownNetwork = Eth2Network.fromStringLenient(destination);
    final Optional<Bytes32> networkRoot = knownNetwork.flatMap(Eth2Network::genesisValidatorsRoot);
    if (genesisValidatorsRoot == null && networkRoot.isEmpty()) {
      SUB_COMMAND_LOG.error(
          (knownNetwork.isEmpty() ? "Unknown network " : "No known genesis validators root for ")
              + destination
              + ". Supply --genesis-validators-root.");
      return 1;
    }
    if (network != null
        && genesisValidatorsRoot != null
        && networkRoot.isPresent()
        && !networkRoot.get().equals(genesisValidatorsRoot)) {
      SUB_COMMAND_LOG.error(
          "--genesis-validators-root does not match --network "
              + network
              + " (expected "
              + networkRoot.get()
              + ").");
      return 1;
    }
    final Bytes32 expectedRoot =
        genesisValidatorsRoot == null ? networkRoot.orElseThrow() : genesisValidatorsRoot;

    final Optional<String> pathError =
        verifyImportFileExists(importFile)
            .or(() -> prepareOutputPath(slashProtectionPath.toFile()));
    if (pathError.isPresent()) {
      SUB_COMMAND_LOG.error(pathError.get());
      return 1;
    }

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(slashProtectionPath, expectedRoot);

    try {
      SUB_COMMAND_LOG.display("Reading slashing protection data from: " + importFile);
      final Optional<String> errorCondition = importer.initialise(importFile);
      if (errorCondition.isPresent()) {
        SUB_COMMAND_LOG.error(errorCondition.get());
        return 1;
      }
    } catch (final IOException e) {
      final String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
      SUB_COMMAND_LOG.error(
          String.format("Failed to read from import file: %s. %s", importFile, cause));
      return 1;
    }

    SUB_COMMAND_LOG.display("Writing slashing protection data to: " + slashProtectionPath);
    return updateLocalRecords(importer, SUB_COMMAND_LOG) ? 0 : 1;
  }

  /**
   * Writes the imported data to the local records, reporting any validators that failed.
   *
   * @return true if every validator was imported
   */
  static boolean updateLocalRecords(
      final SlashingProtectionImporter importer, final SubCommandLogger log) {
    final Map<BLSPublicKey, String> errors = importer.updateLocalRecords(log::display);
    if (errors.isEmpty()) {
      return true;
    }
    errors.forEach((publicKey, error) -> log.error(publicKey.toHexString() + ": " + error));
    log.error("Slashing protection data was not imported for " + errors.size() + " validator(s).");
    return false;
  }

  private Optional<String> verifyImportFileExists(final File importFile) {
    if (!importFile.exists() || !importFile.isFile() || !importFile.canRead()) {
      return Optional.of("Cannot open " + importFile + " for reading.");
    }
    return Optional.empty();
  }

  private Optional<String> prepareOutputPath(final File outputPath) {
    if (!outputPath.exists() && !outputPath.mkdirs()) {
      return Optional.of("Failed to create path to store slashing protection data " + outputPath);
    }
    if (!outputPath.isDirectory() || !outputPath.canWrite()) {
      return Optional.of("Path " + outputPath + " is not a directory or can't be written to.");
    }
    return Optional.empty();
  }
}
