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
import tech.pegasys.teku.cli.options.Eth2NetworkOptions;
import tech.pegasys.teku.cli.options.ValidatorClientDataOptions;
import tech.pegasys.teku.cli.util.SlashingProtectionCommandUtils;
import tech.pegasys.teku.data.SlashingProtectionImporter;
import tech.pegasys.teku.infrastructure.http.UrlSanitizer;
import tech.pegasys.teku.infrastructure.logging.SubCommandLogger;
import tech.pegasys.teku.networks.Eth2NetworkConfiguration;
import tech.pegasys.teku.networks.StateBoostrapConfig;
import tech.pegasys.teku.spec.datastructures.util.ChainDataLoader;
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
    footer = "Teku is licensed under the Apache License 2.0",
    modelTransformer = ImportOptionsTransformer.class)
public class ImportCommand implements Callable<Integer> {
  public static final SubCommandLogger SUB_COMMAND_LOG = new SubCommandLogger();

  @CommandLine.Mixin(name = "Data")
  private ValidatorClientDataOptions dataOptions;

  @CommandLine.Mixin(name = "Network")
  private Eth2NetworkOptions eth2NetworkOptions;

  @CommandLine.Option(
      names = {"--from"},
      paramLabel = "<FILENAME>",
      description = "The file to import the slashing protection database from.",
      required = true,
      arity = "1")
  private String fromFileName = Strings.EMPTY;

  @CommandLine.Option(
      names = "--genesis-validators-root",
      paramLabel = "<BYTES32>",
      description =
          "Genesis validators root of the destination network, from /eth/v1/beacon/genesis. "
              + "Needed when the root can't be read from the network's genesis or initial state. "
              + "Must match --network if both are set and Teku knows the network's root.",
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
    try {
      return importSlashingProtection();
    } catch (final ImportFailedException e) {
      SUB_COMMAND_LOG.error(e.getMessage());
      return 1;
    }
  }

  private int importSlashingProtection() throws ImportFailedException {
    final Path slashProtectionPath =
        SlashingProtectionCommandUtils.getSlashingProtectionPath(dataOptions);
    final File importFile = new File(fromFileName);
    verifyImportFileExists(importFile);
    // May load a genesis or initial state, and runs before the data path is created
    final Optional<Bytes32> expectedRoot = getExpectedGenesisValidatorsRoot();
    prepareOutputPath(slashProtectionPath.toFile());

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(slashProtectionPath, expectedRoot);

    try {
      SUB_COMMAND_LOG.display("Reading slashing protection data from: " + importFile);
      final Optional<String> errorCondition = importer.initialise(importFile);
      if (errorCondition.isPresent()) {
        throw new ImportFailedException(errorCondition.get());
      }
    } catch (final IOException e) {
      final String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
      throw new ImportFailedException(
          String.format("Failed to read from import file: %s. %s", importFile, cause));
    }
    if (expectedRoot.isEmpty()) {
      verifyInterchangeIsForMainnet(importer.getInterchangeGenesisValidatorsRoot());
    }

    SUB_COMMAND_LOG.display("Writing slashing protection data to: " + slashProtectionPath);
    return updateLocalRecords(importer, SUB_COMMAND_LOG) ? 0 : 1;
  }

  /**
   * The root of the network the records are imported for.
   *
   * @return empty when neither --network nor --genesis-validators-root is set (on the command line,
   *     in the config file or in the environment), so that an interchange without a root is
   *     imported as it was before the network check existed
   */
  private Optional<Bytes32> getExpectedGenesisValidatorsRoot() throws ImportFailedException {
    if (!spec.commandLine().getParseResult().hasMatchedOption("--network")) {
      return Optional.ofNullable(genesisValidatorsRoot);
    }
    final String network = eth2NetworkOptions.getNetwork();
    final Optional<Bytes32> knownRoot =
        Eth2Network.fromStringLenient(network).flatMap(Eth2Network::genesisValidatorsRoot);
    if (knownRoot.isPresent()) {
      if (genesisValidatorsRoot != null && !knownRoot.get().equals(genesisValidatorsRoot)) {
        throw new ImportFailedException(
            "--genesis-validators-root does not match --network "
                + network
                + " (expected "
                + knownRoot.get()
                + ").");
      }
      return knownRoot;
    }
    if (genesisValidatorsRoot != null) {
      return Optional.of(genesisValidatorsRoot);
    }
    return Optional.of(readGenesisValidatorsRoot(UrlSanitizer.sanitizePotentialUrl(network)));
  }

  /** Reads the root from the genesis or initial state of a network Teku has no root for. */
  private Bytes32 readGenesisValidatorsRoot(final String network) throws ImportFailedException {
    final Eth2NetworkConfiguration networkConfiguration;
    try {
      networkConfiguration = eth2NetworkOptions.getNetworkConfiguration();
    } catch (final RuntimeException e) {
      throw new ImportFailedException(
          "Failed to load network "
              + network
              + ": "
              + e.getMessage()
              + ". Check --network, or supply --genesis-validators-root.");
    }
    final StateBoostrapConfig bootstrapConfig = networkConfiguration.getNetworkBoostrapConfig();
    final Optional<String> stateResource =
        bootstrapConfig.getGenesisState().or(bootstrapConfig::getInitialState);
    if (stateResource.isEmpty()) {
      throw new ImportFailedException(
          "No genesis validators root is known for "
              + network
              + " and it has no genesis or initial state to read it from. "
              + "Supply --genesis-state or --genesis-validators-root.");
    }
    final String sanitizedStateResource = UrlSanitizer.sanitizePotentialUrl(stateResource.get());
    try {
      SUB_COMMAND_LOG.display("Reading genesis validators root from: " + sanitizedStateResource);
      return ChainDataLoader.loadState(networkConfiguration.getSpec(), stateResource.get())
          .getGenesisValidatorsRoot();
    } catch (final IOException | RuntimeException e) {
      throw new ImportFailedException(
          "Failed to read the genesis validators root of "
              + network
              + " from "
              + sanitizedStateResource
              + ": "
              + e.getMessage()
              + ". Supply --genesis-validators-root.");
    }
  }

  /** Without a network, an interchange with a root must be for mainnet. */
  private static void verifyInterchangeIsForMainnet(final Optional<Bytes32> interchangeRoot)
      throws ImportFailedException {
    final Bytes32 mainnetRoot = Eth2Network.MAINNET.genesisValidatorsRoot().orElseThrow();
    if (interchangeRoot.isPresent() && !interchangeRoot.get().equals(mainnetRoot)) {
      throw new ImportFailedException(
          "Interchange genesis validators root "
              + interchangeRoot.get()
              + " is not the mainnet root "
              + mainnetRoot
              + ". Set --network or --genesis-validators-root to import it for another network.");
    }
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

  private void verifyImportFileExists(final File importFile) throws ImportFailedException {
    if (!importFile.exists() || !importFile.isFile() || !importFile.canRead()) {
      throw new ImportFailedException("Cannot open " + importFile + " for reading.");
    }
  }

  private void prepareOutputPath(final File outputPath) throws ImportFailedException {
    if (!outputPath.exists() && !outputPath.mkdirs()) {
      throw new ImportFailedException(
          "Failed to create path to store slashing protection data " + outputPath);
    }
    if (!outputPath.isDirectory() || !outputPath.canWrite()) {
      throw new ImportFailedException(
          "Path " + outputPath + " is not a directory or can't be written to.");
    }
  }

  private static class ImportFailedException extends Exception {
    ImportFailedException(final String message) {
      super(message);
    }
  }
}
