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

package tech.pegasys.teku.validator.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.google.common.io.Resources;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.KeyStoreLoader;
import tech.pegasys.teku.ethereum.signingrecord.ValidatorSigningRecord;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.service.serviceutils.layout.SimpleDataDirLayout;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.validator.api.InteropConfig;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.api.ValidatorConfig;
import tech.pegasys.teku.validator.api.ValidatorTimingChannel;
import tech.pegasys.teku.validator.beaconnode.GenesisDataProvider;
import tech.pegasys.teku.validator.client.doppelganger.DoppelgangerDetector;
import tech.pegasys.teku.validator.client.doppelganger.DoppelgangerDetector.DetectionResult;
import tech.pegasys.teku.validator.client.loader.PublicKeyLoader;
import tech.pegasys.teku.validator.client.loader.SlashingProtectionLogger;
import tech.pegasys.teku.validator.client.loader.ValidatorLoader;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteKeysResponse;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeletionStatus;
import tech.pegasys.teku.validator.client.restapi.apis.schema.ImportStatus;
import tech.pegasys.teku.validator.client.restapi.apis.schema.PostKeyResult;
import tech.pegasys.teku.validator.client.slashingriskactions.SlashingRiskAction;

class OwnedKeyManagerPendingImportTest {
  private static final String PASSWORD = "testpassword";

  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final HttpClient httpClient = mock(HttpClient.class);
  private final DoppelgangerDetector doppelgangerDetector =
      spy(
          new DoppelgangerDetector(
              new StubAsyncRunner(),
              mock(ValidatorApiChannel.class),
              spec,
              StubTimeProvider.withTimeInSeconds(0),
              mock(GenesisDataProvider.class),
              Duration.ofSeconds(12),
              2));
  private final SlashingRiskAction doppelgangerDetectionAction = mock(SlashingRiskAction.class);
  private final SafeFuture<DetectionResult> detection = new SafeFuture<>();

  @TempDir Path tempDir;

  private DataDirLayout dataDirLayout;
  private ValidatorLoader validatorLoader;
  private OwnedKeyManager keyManager;
  private String keystoreJson;
  private BLSPublicKey publicKey;
  private Path keystoreFile;
  private Path slashingProtectionPath;

  @BeforeEach
  void setUp() throws Exception {
    dataDirLayout = new SimpleDataDirLayout(tempDir);
    validatorLoader =
        ValidatorLoader.create(
            spec,
            ValidatorConfig.builder().build(),
            InteropConfig.builder().specProvider(spec).build(),
            () -> httpClient,
            mock(SlashingProtector.class),
            mock(SlashingProtectionLogger.class),
            mock(PublicKeyLoader.class),
            new StubAsyncRunner(),
            new StubMetricsSystem(),
            Optional.of(dataDirLayout),
            (publicKey) -> Optional.empty());
    validatorLoader.loadValidators();
    keyManager = new OwnedKeyManager(validatorLoader, mock(ValidatorTimingChannel.class));

    keystoreJson =
        Resources.toString(Resources.getResource("pbkdf2TestVector.json"), StandardCharsets.UTF_8);
    publicKey =
        BLSPublicKey.fromBytesCompressed(
            Bytes48.wrap(KeyStoreLoader.loadFromString(keystoreJson).getPubkey()));
    keystoreFile =
        ValidatorClientService.getManagedLocalKeystorePath(dataDirLayout)
            .resolve(publicKey.toBytesCompressed().toUnprefixedHexString() + ".json");
    slashingProtectionPath = ValidatorClientService.getSlashingProtectionPath(dataDirLayout);
    Files.createDirectories(slashingProtectionPath);

    doReturn(detection).when(doppelgangerDetector).checkKeyManagerImport(any());
  }

  @Test
  void shouldNotActivateKeyDeletedDuringDoppelgangerDetection() throws Exception {
    writeSlashingProtectionRecord();
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);
    assertThat(keystoreFile).doesNotExist();

    final DeleteKeysResponse deleted =
        keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);
    assertThat(deleted.getData().getFirst().getStatus()).isEqualTo(DeletionStatus.DELETED);
    assertThat(deleted.getSlashingProtection()).contains(publicKey.toString());

    detection.complete(cleared());

    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
    assertThat(keystoreFile).doesNotExist();
  }

  @Test
  void shouldReportDeletedForPendingKeyWithoutSlashingProtectionData() {
    importKeystore();

    final DeleteKeysResponse deleted =
        keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);
    assertThat(deleted.getData().getFirst().getStatus()).isEqualTo(DeletionStatus.DELETED);

    detection.complete(cleared());

    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
    assertThat(keystoreFile).doesNotExist();
  }

  @Test
  void shouldNotActivateDeletedKeyWhenDoppelgangerDetectionFails() {
    importKeystore();
    keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);

    detection.completeExceptionally(new IllegalStateException("oops"));

    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
    assertThat(keystoreFile).doesNotExist();
  }

  @Test
  void shouldActivateKeyAfterDoppelgangerDetectionWhenNotDeleted() {
    importKeystore();

    detection.complete(cleared());

    assertThat(validatorLoader.getOwnedValidators().getValidator(publicKey))
        .hasValueSatisfying(
            validator -> assertThat(doppelgangerDetector.isCleared(validator)).isTrue());
    assertThat(keystoreFile).exists();
  }

  @Test
  void shouldReportDuplicateWhenImportingKeyPendingDoppelgangerDetection() {
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.DUPLICATE);
    verify(doppelgangerDetector, times(1)).checkKeyManagerImport(any());

    detection.complete(cleared());

    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldReportDuplicateWithoutCheckingPasswordWhenKeyIsPendingDoppelgangerDetection() {
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);
    // an error here would look like the original import had failed
    assertThat(importKeystore("wrong password").getImportStatus())
        .isEqualTo(ImportStatus.DUPLICATE);

    detection.complete(cleared());

    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldWaitForNewDetectionWhenKeyImportedAgainAfterPendingImportDeleted() {
    final SafeFuture<DetectionResult> secondDetection = new SafeFuture<>();
    doReturn(detection, secondDetection).when(doppelgangerDetector).checkKeyManagerImport(any());
    importKeystore();
    keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);

    // the detection for the deleted import must not activate the new import early
    detection.complete(cleared());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
    assertThat(keystoreFile).doesNotExist();

    secondDetection.complete(cleared());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldIgnoreDoppelgangerFromDetectionOfDeletedImportWhenKeyImportedAgain() {
    final SafeFuture<DetectionResult> secondDetection = new SafeFuture<>();
    doReturn(detection, secondDetection).when(doppelgangerDetector).checkKeyManagerImport(any());
    importKeystore();
    keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);
    importKeystore();

    detection.complete(new DetectionResult(Set.of(), Set.of(publicKey)));
    verify(doppelgangerDetectionAction, never()).perform(anyList());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();

    secondDetection.complete(cleared());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldNotPerformDoppelgangerActionForDeletedPendingKey() {
    importKeystore();
    keyManager.deleteValidators(List.of(publicKey), slashingProtectionPath);

    detection.complete(new DetectionResult(Set.of(), Set.of(publicKey)));

    verify(doppelgangerDetectionAction, never()).perform(anyList());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
  }

  @Test
  void shouldPerformDoppelgangerActionAndNotActivatePendingDoppelganger() {
    importKeystore();

    detection.complete(new DetectionResult(Set.of(), Set.of(publicKey)));

    verify(doppelgangerDetectionAction).perform(List.of(publicKey));
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isFalse();
    assertThat(keystoreFile).doesNotExist();
  }

  @Test
  void shouldNotLeaveKeyPendingWhenLaterKeystoreInRequestCannotBeParsed() {
    assertThatThrownBy(
            () ->
                keyManager.importValidators(
                    List.of(keystoreJson, "not a keystore"),
                    List.of(PASSWORD, PASSWORD),
                    Optional.empty(),
                    Optional.of(doppelgangerDetector),
                    doppelgangerDetectionAction))
        .isInstanceOf(RuntimeException.class);
    verify(doppelgangerDetector, never()).checkKeyManagerImport(any());

    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);
    detection.complete(cleared());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldNotLeaveKeyPendingWhenDoppelgangerDetectionCannotBeStarted() {
    doThrow(new IllegalStateException("oops"))
        .doReturn(detection)
        .when(doppelgangerDetector)
        .checkKeyManagerImport(any());
    assertThatThrownBy(this::importKeystore).isInstanceOf(IllegalStateException.class);

    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.IMPORTED);
    detection.complete(cleared());
    assertThat(validatorLoader.getOwnedValidators().hasValidator(publicKey)).isTrue();
  }

  @Test
  void shouldPersistUnresolvedImportWithoutMakingItEligibleForDuties() {
    importKeystore();
    detection.complete(new DetectionResult(Set.of(), Set.of()));

    assertThat(keystoreFile).exists();
    assertThat(importKeystore().getImportStatus()).isEqualTo(ImportStatus.DUPLICATE);
    assertThat(
            validatorLoader
                .getOwnedValidators()
                .filteredView(doppelgangerDetector::isCleared)
                .getValidator(publicKey))
        .isEmpty();
  }

  private DetectionResult cleared() {
    return new DetectionResult(Set.of(publicKey), Set.of());
  }

  private PostKeyResult importKeystore() {
    return importKeystore(PASSWORD);
  }

  private PostKeyResult importKeystore(final String password) {
    return keyManager
        .importValidators(
            List.of(keystoreJson),
            List.of(password),
            Optional.empty(),
            Optional.of(doppelgangerDetector),
            doppelgangerDetectionAction)
        .getFirst();
  }

  private void writeSlashingProtectionRecord() throws Exception {
    Files.write(
        slashingProtectionPath.resolve(
            publicKey.toBytesCompressed().toUnprefixedHexString() + ".yml"),
        new ValidatorSigningRecord(
                Optional.empty(), UInt64.valueOf(10), UInt64.valueOf(1), UInt64.valueOf(2))
            .toBytes()
            .toArrayUnsafe());
  }
}
