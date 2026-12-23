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

package tech.pegasys.teku.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.google.common.io.Resources;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.data.slashinginterchange.Metadata;
import tech.pegasys.teku.ethereum.signingrecord.ValidatorSigningRecord;
import tech.pegasys.teku.infrastructure.logging.SubCommandLogger;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class SlashingProtectionImporterTest {
  private static final Logger LOG = LogManager.getLogger();
  private static final Bytes32 GENESIS_ROOT =
      Bytes32.fromHexString("0x0000000000000000000000000000000000000000000000000000000000123456");
  private final String pubkey =
      "b845089a1457f811bfc000588fbb4e713669be8ce060ea6be3c6ece09afc3794106c91ca73acda5e5457122d58723bed";
  private final BLSPublicKey publicKey =
      BLSPublicKey.fromBytesCompressed(Bytes48.wrap(Bytes.fromHexString(pubkey)));

  @Test
  public void shouldFailWithParseError(@TempDir final Path tempDir)
      throws URISyntaxException, IOException {
    final String errorString = loadAndGetErrorText("minimal_invalidKey.json", tempDir);
    assertThat(errorString).startsWith("Json does not appear valid.");
  }

  @Test
  public void shouldFailWithInvalidJson(@TempDir final Path tempDir)
      throws URISyntaxException, IOException {
    final String errorString = loadAndGetErrorText("invalid_json.json", tempDir);
    assertThat(errorString).startsWith("Json does not appear valid");
  }

  @ParameterizedTest
  @CsvSource({"oldMetadata.json, 3", "v4Metadata.json, 4", "futureMetadata.json, 6"})
  public void shouldFailWithVersionCheckFailure(
      final String resourceFile, final String fileVersion, @TempDir final Path tempDir)
      throws URISyntaxException, IOException {
    final String errorString = loadAndGetErrorText(resourceFile, tempDir);
    assertThat(errorString)
        .isEqualTo(
            "Import data has unsupported format version "
                + fileVersion
                + ". Required version is "
                + Metadata.INTERCHANGE_VERSION);
  }

  @Test
  public void shouldFailIfMetadataNotPresent(@TempDir final Path tempDir)
      throws IOException, URISyntaxException {
    final String errorString = loadAndGetErrorText("signedBlock.json", tempDir);
    assertThat(errorString).contains("required fields: (metadata");
  }

  @Test
  public void shouldImportSingleRecord(@TempDir final Path tempDir)
      throws URISyntaxException, IOException {
    final File ruleFile = usingResourceFile("slashProtection.yml", tempDir);
    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    importer.initialise(ruleFile);
    final Optional<String> maybeError = importer.updateSigningRecord(publicKey, (__) -> {});
    assertThat(maybeError).isEmpty();
    assertThat(tempDir.resolve(pubkey + ".yml").toFile()).exists();
  }

  @Test
  public void shouldExportAndImportFile(@TempDir final Path tempDir)
      throws IOException, URISyntaxException {
    final Path exportedFile = tempDir.resolve("exportedFile.json").toAbsolutePath();

    final SlashingProtectionExporter exporter = new SlashingProtectionExporter(tempDir);
    final File ruleFile = usingResourceFile("slashProtection.yml", tempDir);
    final Optional<String> exportError = exporter.readSlashProtectionFile(ruleFile, LOG::debug);
    final ValidatorSigningRecord originalRecord = loadSigningRecord(ruleFile);
    assertThat(exportError).isEmpty();

    assertThat(Files.exists(ruleFile.toPath())).isTrue();
    assertThat(Files.exists(exportedFile)).isFalse();
    exporter.saveToFile(exportedFile.toString(), LOG::debug);
    ruleFile.delete();
    assertThat(Files.exists(exportedFile)).isTrue();
    assertThat(Files.exists(ruleFile.toPath())).isFalse();

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(new File(exportedFile.toString()))).isEmpty();
    final Map<BLSPublicKey, String> errors = importer.updateLocalRecords((__) -> {});
    assertThat(errors).isEmpty();
    assertThat(Files.exists(ruleFile.toPath())).isTrue();

    // The export has no genesis validators root, so the import adds the expected one
    assertThat(originalRecord.genesisValidatorsRoot()).isEmpty();
    assertThat(loadSigningRecord(ruleFile))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT),
                originalRecord.blockSlot(),
                originalRecord.attestationSourceEpoch(),
                originalRecord.attestationTargetEpoch()));
  }

  @Test
  void shouldImportFileOverRepairedRecords(@TempDir final Path tempDir) throws Exception {
    final SubCommandLogger logger = mock(SubCommandLogger.class);
    final Path initialRecords = tempDir.resolve("initial");
    final Path repairedRecords = tempDir.resolve("repaired");
    assertThat(initialRecords.toFile().mkdirs()).isTrue();
    assertThat(repairedRecords.toFile().mkdirs()).isTrue();

    final Path exportedFile = tempDir.resolve("exportedFile.json").toAbsolutePath();
    final File initialRuleFile =
        usingResourceFile("slashProtectionWithGenesisRoot.yml", initialRecords);
    final File repairedRuleFile =
        usingResourceFile("slashProtectionWithGenesisRoot.yml", repairedRecords);

    final SlashingProtectionExporter exporter = new SlashingProtectionExporter(tempDir);
    exporter.readSlashProtectionFile(repairedRuleFile, LOG::debug);
    final String originalFileContent = Files.readString(initialRuleFile.toPath());

    assertThat(exportedFile).doesNotExist();
    exporter.saveToFile(exportedFile.toString(), LOG::debug);
    assertThat(exportedFile).exists();

    final SlashingProtectionRepairer repairer =
        SlashingProtectionRepairer.create(logger, repairedRecords, true);
    final UInt64 repairedSlot = UInt64.valueOf(1566);
    final UInt64 repairedEpoch = UInt64.valueOf(7668);
    repairer.updateRecords(repairedSlot, repairedEpoch);
    verify(logger, never()).error(any());
    verify(logger, never()).error(any(), any());
    assertThat(Files.readString(repairedRuleFile.toPath())).isNotEqualTo(originalFileContent);

    final ValidatorSigningRecord initialRecord = loadSigningRecord(initialRuleFile);
    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(repairedRecords, initialRecord.genesisValidatorsRoot());
    assertThat(importer.initialise(exportedFile.toFile())).isEmpty();
    final Map<BLSPublicKey, String> errors = importer.updateLocalRecords((__) -> {});

    assertThat(errors).isEmpty();
    // Should wind up with a file that contains the slot and epochs from the repair, combined with
    // the genesis root from the initial file
    final ValidatorSigningRecord importedRecord = loadSigningRecord(repairedRuleFile);
    assertThat(importedRecord)
        .isEqualTo(
            new ValidatorSigningRecord(
                initialRecord.genesisValidatorsRoot(), repairedSlot, repairedEpoch, repairedEpoch));
  }

  @Test
  void shouldWriteExpectedGenesisValidatorsRootWhenInterchangeHasNone(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, rootlessInterchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();

    assertThat(loadSigningRecord(tempDir.resolve(pubkey + ".yml").toFile()))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT), UInt64.ZERO, UInt64.valueOf(3), UInt64.valueOf(4)));
  }

  @Test
  void shouldRejectInterchangeWithNoRootForExistingRecordFromAnotherNetwork(
      @TempDir final Path tempDir) throws IOException {
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    final ValidatorSigningRecord existingRecord =
        new ValidatorSigningRecord(
            Optional.of(Bytes32.ZERO), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2));
    Files.write(recordFile, existingRecord.toBytes().toArrayUnsafe());
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, rootlessInterchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();

    assertThat(importer.updateLocalRecords(__ -> {}))
        .containsExactly(
            Map.entry(publicKey, "Genesis validators root did not match what was expected."));
    assertThat(loadSigningRecord(recordFile.toFile())).isEqualTo(existingRecord);
  }

  @Test
  void shouldRejectInterchangeWithAnotherRootThanExpected(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, interchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(Bytes32.ZERO));

    assertThat(importer.initialise(importFile.toFile()))
        .contains(
            "Interchange genesis validators root "
                + GENESIS_ROOT
                + " does not match the expected root "
                + Bytes32.ZERO
                + ".");
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();
    assertThat(tempDir.resolve(pubkey + ".yml")).doesNotExist();
  }

  @Test
  void shouldWriteNoGenesisValidatorsRootWithoutExpectedRootWhenInterchangeHasNone(
      @TempDir final Path tempDir) throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, rootlessInterchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.empty());
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();

    assertThat(loadSigningRecord(tempDir.resolve(pubkey + ".yml").toFile()))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.empty(), UInt64.ZERO, UInt64.valueOf(3), UInt64.valueOf(4)));
  }

  @ParameterizedTest(name = "existing root {0}")
  @CsvSource({"''", "0x0000000000000000000000000000000000000000000000000000000000000001"})
  void shouldKeepExistingGenesisValidatorsRootWithoutExpectedRootWhenInterchangeHasNone(
      final String existingRoot, @TempDir final Path tempDir) throws IOException {
    final Optional<Bytes32> existingGenesisValidatorsRoot =
        Optional.ofNullable(existingRoot)
            .filter(root -> !root.isEmpty())
            .map(Bytes32::fromHexString);
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    Files.write(
        recordFile,
        new ValidatorSigningRecord(
                existingGenesisValidatorsRoot, UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2))
            .toBytes()
            .toArrayUnsafe());
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, rootlessInterchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.empty());
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();

    assertThat(loadSigningRecord(recordFile.toFile()))
        .isEqualTo(
            new ValidatorSigningRecord(
                existingGenesisValidatorsRoot,
                UInt64.valueOf(5),
                UInt64.valueOf(3),
                UInt64.valueOf(4)));
  }

  @Test
  void shouldUseInterchangeGenesisValidatorsRootWithoutExpectedRoot(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, interchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.empty());
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    assertThat(importer.getInterchangeGenesisValidatorsRoot()).contains(GENESIS_ROOT);
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();

    assertThat(loadSigningRecord(tempDir.resolve(pubkey + ".yml").toFile()))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT), UInt64.ZERO, UInt64.valueOf(3), UInt64.valueOf(4)));
  }

  @Test
  void shouldRejectExistingRecordWithAnotherRootThanInterchangeWithoutExpectedRoot(
      @TempDir final Path tempDir) throws IOException {
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    final ValidatorSigningRecord existingRecord =
        new ValidatorSigningRecord(
            Optional.of(Bytes32.ZERO), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2));
    Files.write(recordFile, existingRecord.toBytes().toArrayUnsafe());
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(importFile, interchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.empty());
    assertThat(importer.initialise(importFile.toFile())).isEmpty();

    assertThat(importer.updateLocalRecords(__ -> {}))
        .containsExactly(
            Map.entry(publicKey, "Genesis validators root did not match what was expected."));
    assertThat(loadSigningRecord(recordFile.toFile())).isEqualTo(existingRecord);
  }

  @Test
  void shouldFailImportingIfValidatorExistingRecordHasDifferentGenesisValidatorsRoot(
      @TempDir final Path tempDir) throws URISyntaxException, IOException {
    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));

    final File slashProtection = getResourceFile("format2_minimal.json");

    importer.initialise(slashProtection);

    Map<BLSPublicKey, String> errors = importer.updateLocalRecords(__ -> {});

    assertThat(errors).isEmpty();

    final File slashProtectionWithDifferentGvr =
        getResourceFile("format2_minimal_different_genesis_validators_root.json");

    final SlashingProtectionImporter otherNetworkImporter =
        new SlashingProtectionImporter(tempDir, Optional.of(Bytes32.fromHexString("0x123457")));
    assertThat(otherNetworkImporter.initialise(slashProtectionWithDifferentGvr)).isEmpty();

    errors = otherNetworkImporter.updateLocalRecords(__ -> {});

    assertThat(errors)
        .hasSize(1)
        .containsEntry(publicKey, "Genesis validators root did not match what was expected.");
  }

  @Test
  void shouldRejectValidatorWithMaxValueAttestationEpoch(@TempDir final Path tempDir)
      throws IOException {
    // A stored UInt64.MAX_VALUE reads back as "never signed", so importing it would silently drop
    // protection - see https://github.com/Consensys-Incorporated/teku-internal/issues/383
    final BLSPublicKey otherPublicKey =
        new DataStructureUtil(TestSpecFactory.createDefault()).randomPublicKey();
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        interchangeJson(
            signingHistoryJson(publicKey, "0", "18446744073709551615"),
            signingHistoryJson(otherPublicKey, "3", "4")));
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    final ValidatorSigningRecord existingRecord =
        new ValidatorSigningRecord(
            Optional.of(GENESIS_ROOT), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2));
    Files.write(recordFile, existingRecord.toBytes().toArrayUnsafe());

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    final Map<BLSPublicKey, String> errors = importer.updateLocalRecords(__ -> {});

    assertThat(errors)
        .containsExactly(
            Map.entry(
                publicKey,
                "Slashing protection data could not be imported: "
                    + "signed attestation epoch 18446744073709551615 is not supported"));
    // The rejected validator's existing record is left untouched
    assertThat(loadSigningRecord(recordFile.toFile())).isEqualTo(existingRecord);
    // Other validators in the same file are still imported
    final File otherRecordFile =
        tempDir
            .resolve(otherPublicKey.toBytesCompressed().toUnprefixedHexString() + ".yml")
            .toFile();
    assertThat(loadSigningRecord(otherRecordFile))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT), UInt64.ZERO, UInt64.valueOf(3), UInt64.valueOf(4)));
  }

  @Test
  void shouldRejectSingleValidatorUpdateWithMaxValueBlockSlot(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        interchangeJson(
            "{\"pubkey\":\""
                + publicKey.toHexString()
                + "\",\"signed_blocks\":[{\"slot\":\"18446744073709551615\"}],"
                + "\"signed_attestations\":[]}"));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();

    assertThat(importer.updateSigningRecord(publicKey, __ -> {}))
        .contains(
            "Slashing protection data could not be imported: "
                + "signed block slot 18446744073709551615 is not supported");
    assertThat(tempDir.resolve(pubkey + ".yml")).doesNotExist();
  }

  @Test
  void shouldRejectValidatorWithAttestationSourceAfterTarget(@TempDir final Path tempDir)
      throws IOException {
    // A source epoch far above the target would block every honest attestation - see
    // https://github.com/Consensys-Incorporated/teku/issues/11606
    final BLSPublicKey otherPublicKey =
        new DataStructureUtil(TestSpecFactory.createDefault()).randomPublicKey();
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        interchangeJson(
            signingHistoryJson(publicKey, "999999999", "1"),
            signingHistoryJson(otherPublicKey, "3", "4")));
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    final ValidatorSigningRecord existingRecord =
        new ValidatorSigningRecord(
            Optional.of(GENESIS_ROOT), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2));
    Files.write(recordFile, existingRecord.toBytes().toArrayUnsafe());

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    final Map<BLSPublicKey, String> errors = importer.updateLocalRecords(__ -> {});

    assertThat(errors)
        .containsExactly(
            Map.entry(
                publicKey,
                "Slashing protection data could not be imported: "
                    + "signed attestation source epoch 999999999 is after its target epoch 1"));
    assertThat(loadSigningRecord(recordFile.toFile())).isEqualTo(existingRecord);
    final File otherRecordFile =
        tempDir
            .resolve(otherPublicKey.toBytesCompressed().toUnprefixedHexString() + ".yml")
            .toFile();
    assertThat(loadSigningRecord(otherRecordFile))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT), UInt64.ZERO, UInt64.valueOf(3), UInt64.valueOf(4)));
  }

  @Test
  void shouldRejectSourceAfterTargetHiddenByLaterAttestation(@TempDir final Path tempDir)
      throws IOException {
    // The max source and max target (9, 10) look valid, so the check must use each attestation
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        interchangeJson(
            signingHistoryJson(publicKey, List.of(Map.entry("8", "7"), Map.entry("9", "10")))));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();

    assertThat(importer.updateSigningRecord(publicKey, __ -> {}))
        .contains(
            "Slashing protection data could not be imported: "
                + "signed attestation source epoch 8 is after its target epoch 7");
    assertThat(tempDir.resolve(pubkey + ".yml")).doesNotExist();
  }

  @Test
  void shouldRejectValidatorWhenAnyDuplicateEntryIsInvalid(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        interchangeJson(
            signingHistoryJson(publicKey, "3", "4"), signingHistoryJson(publicKey, "8", "7")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();

    assertThat(importer.updateLocalRecords(__ -> {})).containsOnlyKeys(publicKey);
    assertThat(tempDir.resolve(pubkey + ".yml")).doesNotExist();
  }

  @Test
  void shouldClearRejectionsWhenInitialisedAgain(@TempDir final Path tempDir) throws IOException {
    final Path invalidFile = tempDir.resolve("invalid.json");
    Files.writeString(invalidFile, interchangeJson(signingHistoryJson(publicKey, "8", "7")));
    final Path validFile = tempDir.resolve("valid.json");
    Files.writeString(validFile, interchangeJson(signingHistoryJson(publicKey, "3", "4")));

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(invalidFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).containsOnlyKeys(publicKey);

    assertThat(importer.initialise(validFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();
  }

  @Test
  void shouldKeepExistingGenesisValidatorsRootWhenImportDataHasNone(@TempDir final Path tempDir)
      throws IOException {
    final Path importFile = tempDir.resolve("import.json");
    Files.writeString(
        importFile,
        "{\"metadata\":{\"interchange_format_version\":\"5\"},\"data\":["
            + signingHistoryJson(publicKey, "3", "4")
            + "]}");
    final Path recordFile = tempDir.resolve(pubkey + ".yml");
    Files.write(
        recordFile,
        new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT), UInt64.valueOf(5), UInt64.ONE, UInt64.valueOf(2))
            .toBytes()
            .toArrayUnsafe());

    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));
    assertThat(importer.initialise(importFile.toFile())).isEmpty();
    assertThat(importer.updateLocalRecords(__ -> {})).isEmpty();

    assertThat(loadSigningRecord(recordFile.toFile()))
        .isEqualTo(
            new ValidatorSigningRecord(
                Optional.of(GENESIS_ROOT),
                UInt64.valueOf(5),
                UInt64.valueOf(3),
                UInt64.valueOf(4)));
  }

  private static String interchangeJson(final String... signingHistories) {
    return "{\"metadata\":{\"interchange_format_version\":\"5\","
        + "\"genesis_validators_root\":\""
        + GENESIS_ROOT
        + "\"},\"data\":["
        + String.join(",", signingHistories)
        + "]}";
  }

  private static String rootlessInterchangeJson(final String... signingHistories) {
    return "{\"metadata\":{\"interchange_format_version\":\"5\"},\"data\":["
        + String.join(",", signingHistories)
        + "]}";
  }

  private static String signingHistoryJson(
      final BLSPublicKey publicKey, final String sourceEpoch, final String targetEpoch) {
    return signingHistoryJson(publicKey, List.of(Map.entry(sourceEpoch, targetEpoch)));
  }

  /**
   * @param attestations each as a source epoch to target epoch entry
   */
  private static String signingHistoryJson(
      final BLSPublicKey publicKey, final List<Map.Entry<String, String>> attestations) {
    final String attestationsJson =
        attestations.stream()
            .map(
                attestation ->
                    "{\"source_epoch\":\""
                        + attestation.getKey()
                        + "\",\"target_epoch\":\""
                        + attestation.getValue()
                        + "\"}")
            .collect(Collectors.joining(","));
    return "{\"pubkey\":\""
        + publicKey.toHexString()
        + "\",\"signed_blocks\":[],\"signed_attestations\":["
        + attestationsJson
        + "]}";
  }

  private ValidatorSigningRecord loadSigningRecord(final File repairedRuleFile) throws IOException {
    return ValidatorSigningRecord.fromBytes(
        Bytes.wrap(Files.readAllBytes(repairedRuleFile.toPath())));
  }

  private String loadAndGetErrorText(final String resourceFile, final Path tempDir)
      throws URISyntaxException, IOException {
    final SlashingProtectionImporter importer =
        new SlashingProtectionImporter(tempDir, Optional.of(GENESIS_ROOT));

    final Optional<String> errorString =
        importer.initialise(new File(Resources.getResource(resourceFile).toURI()));

    return errorString.orElse("");
  }

  private File usingResourceFile(final String resourceFileName, final Path tempDir)
      throws URISyntaxException, IOException {
    final Path tempFile = tempDir.resolve(pubkey + ".yml").toAbsolutePath();
    Files.copy(
        getResourceFile(resourceFileName).toPath(), tempFile, StandardCopyOption.REPLACE_EXISTING);
    return tempFile.toFile();
  }

  private File getResourceFile(final String resourceFileName) throws URISyntaxException {
    return new File(Resources.getResource(resourceFileName).toURI());
  }
}
