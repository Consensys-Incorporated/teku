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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.common.annotations.VisibleForTesting;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.api.response.ValidatorStatus;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.KeyStoreLoader;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.KeyStoreData;
import tech.pegasys.teku.data.SlashingProtectionImporter;
import tech.pegasys.teku.data.SlashingProtectionIncrementalExporter;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.validator.api.ValidatorTimingChannel;
import tech.pegasys.teku.validator.client.doppelganger.DoppelgangerDetector;
import tech.pegasys.teku.validator.client.loader.ValidatorLoader;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteKeyResult;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteKeysResponse;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteRemoteKeysResponse;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeletionStatus;
import tech.pegasys.teku.validator.client.restapi.apis.schema.ExternalValidator;
import tech.pegasys.teku.validator.client.restapi.apis.schema.ImportStatus;
import tech.pegasys.teku.validator.client.restapi.apis.schema.PostKeyResult;
import tech.pegasys.teku.validator.client.slashingriskactions.SlashingRiskAction;

public class OwnedKeyManager implements KeyManager {
  private static final String EXPORT_FAILED =
      "{\"metadata\":{\"interchange_format_version\":\"5\"},\"data\":[]}";
  private static final Logger LOG = LogManager.getLogger();
  private final ValidatorLoader validatorLoader;
  private final ValidatorTimingChannel validatorTimingChannel;

  // Keys that returned IMPORTED but are waiting for doppelganger detection before being activated,
  // mapped to a token unique to the import request they came from. A key can be deleted and
  // imported again while an earlier detection is still running, so a detection result only applies
  // to a key that is still pending for the same import request. Guarded by this.
  private final Map<BLSPublicKey, Object> pendingLocalImports = new HashMap<>();
  private final Map<BLSPublicKey, Object> pendingExternalImports = new HashMap<>();

  public OwnedKeyManager(
      final ValidatorLoader validatorLoader, final ValidatorTimingChannel validatorTimingChannel) {
    this.validatorLoader = validatorLoader;
    this.validatorTimingChannel = validatorTimingChannel;
  }

  @Override
  public List<Validator> getLocalValidatorKeys() {
    return validatorLoader.getOwnedValidators().getValidators().stream()
        .filter(validator -> validator.getSigner().isLocal())
        .toList();
  }

  @Override
  public List<ExternalValidator> getRemoteValidatorKeys() {
    return validatorLoader.getOwnedValidators().getValidators().stream()
        .filter(validator -> !validator.getSigner().isLocal())
        .map(ExternalValidator::create)
        .toList();
  }

  @Override
  public Optional<Validator> getValidatorByPublicKey(final BLSPublicKey publicKey) {
    return validatorLoader.getOwnedValidators().getValidator(publicKey);
  }

  /**
   * Delete a collection of validators
   *
   * <p>The response must be symmetric, the list of validators coming in dictates the response
   * order.
   *
   * <p>An individual deletion failure MUST NOT cancel the operation, but rather cause an error for
   * that specific key Validator keys that are reported as deletionStatus.deleted MUST NOT be
   * enabled once the result is returned.
   *
   * <p>Each failure should result in a failure message for that specific key Slashing protection
   * data MUST be returned if we have the information
   *
   * <p>- NOT_FOUND should only be returned if the key was not there, and we didn't have slashing
   * protection information
   *
   * <p>- NOT_ACTIVE indicates the key is not owned, but we had slashing data, should not be
   * confused with {@link ValidatorStatus}
   *
   * <p>- DELETED indicates the key was found, and we have stopped using it and removed it. This
   * includes a key whose import was still waiting for doppelganger detection, the import is
   * cancelled and the key will not be activated.
   *
   * <p>- ERROR indicates we couldn't stop using the key (read-only might be a reason)
   *
   * <p>If an exception is thrown, it will cause a 500 error on the API, so that is an undesirable
   * outcome.
   *
   * @param validators list of validator public keys that should be removed
   * @return The result of each deletion, and slashing protection data
   */
  @Override
  public synchronized DeleteKeysResponse deleteValidators(
      final List<BLSPublicKey> validators, final Path slashingProtectionPath) {
    final SlashingProtectionIncrementalExporter exporter =
        new SlashingProtectionIncrementalExporter(slashingProtectionPath);
    final List<DeleteKeyResult> deletionResults = removeValidators(validators, exporter);
    String exportedData;
    try {
      exportedData = exporter.finalise();
    } catch (JsonProcessingException e) {
      LOG.error("Failed to serialize slashing export data", e);
      exportedData = EXPORT_FAILED;
    }
    return new DeleteKeysResponse(deletionResults, exportedData);
  }

  private List<DeleteKeyResult> removeValidators(
      final List<BLSPublicKey> publicKeys, final SlashingProtectionIncrementalExporter exporter) {
    final List<DeleteKeyResult> deletionResults = new ArrayList<>();
    for (final BLSPublicKey publicKey : publicKeys) {
      if (pendingLocalImports.remove(publicKey) != null) {
        LOG.info("Cancelled pending import of validator: {}", publicKey);
        deletionResults.add(
            exporter
                .addPublicKeyToExport(publicKey, LOG::debug)
                .map(DeleteKeyResult::error)
                .orElseGet(DeleteKeyResult::success));
        continue;
      }
      Optional<Validator> maybeValidator =
          validatorLoader.getOwnedValidators().getValidator(publicKey);

      // read-only check in a non-destructive manner
      if (maybeValidator.isPresent() && maybeValidator.get().isReadOnly()) {
        deletionResults.add(DeleteKeyResult.error("Cannot remove read-only validator"));
        continue;
      }
      // delete validator from owned validators list
      maybeValidator = validatorLoader.getOwnedValidators().removeValidator(publicKey);
      if (maybeValidator.isPresent()) {
        deletionResults.add(deleteLocalValidator(maybeValidator.get(), exporter));
      } else {
        deletionResults.add(attemptToGetSlashingDataForDisabledValidator(publicKey, exporter));
      }
    }
    return deletionResults;
  }

  @Override
  public synchronized DeleteRemoteKeysResponse deleteExternalValidators(
      final List<BLSPublicKey> validators) {
    final List<DeleteKeyResult> deletionResults = new ArrayList<>();
    for (final BLSPublicKey publicKey : validators) {
      if (pendingExternalImports.remove(publicKey) != null) {
        LOG.info("Cancelled pending import of remote validator: {}", publicKey);
        deletionResults.add(DeleteKeyResult.success());
        continue;
      }
      Optional<Validator> maybeValidator =
          validatorLoader.getOwnedValidators().getValidator(publicKey);

      // read-only check in a non-destructive manner
      if (maybeValidator.isPresent() && maybeValidator.get().isReadOnly()) {
        deletionResults.add(DeleteKeyResult.error("Cannot remove read-only validator"));
        continue;
      }
      // delete validator from owned validators list
      maybeValidator = validatorLoader.getOwnedValidators().getValidator(publicKey);
      if (maybeValidator.isPresent()) {
        DeleteKeyResult result = deleteExternalValidator(maybeValidator.get());
        deletionResults.add(result);
        if (result.equals(DeleteKeyResult.success())) {
          validatorLoader.getOwnedValidators().removeValidator(publicKey);
        }
      } else {
        deletionResults.add(DeleteKeyResult.notFound());
      }
    }
    return new DeleteRemoteKeysResponse(deletionResults);
  }

  @VisibleForTesting
  DeleteKeyResult attemptToGetSlashingDataForDisabledValidator(
      final BLSPublicKey publicKey, final SlashingProtectionIncrementalExporter exporter) {
    if (exporter.haveSlashingProtectionData(publicKey)) {
      final Optional<String> error = exporter.addPublicKeyToExport(publicKey, LOG::debug);
      return error.map(DeleteKeyResult::error).orElseGet(DeleteKeyResult::notActive);
    } else {
      return DeleteKeyResult.notFound();
    }
  }

  @VisibleForTesting
  DeleteKeyResult deleteLocalValidator(
      final Validator validator, final SlashingProtectionIncrementalExporter exporter) {
    stopSigners(validator);
    LOG.info("Removed validator: {}", validator.getPublicKey().toString());
    final DeleteKeyResult deleteKeyResult =
        validatorLoader.deleteLocalMutableValidator(validator.getPublicKey());
    if (deleteKeyResult.getStatus() == DeletionStatus.DELETED) {
      Optional<String> error = exporter.addPublicKeyToExport(validator.getPublicKey(), LOG::debug);
      if (error.isPresent()) {
        return DeleteKeyResult.error(error.get());
      }
    }
    return deleteKeyResult;
  }

  DeleteKeyResult deleteExternalValidator(final Validator validator) {
    stopSigners(validator);
    LOG.info("Removed remote validator: {}", validator.getPublicKey().toString());
    return validatorLoader.deleteExternalMutableValidator(validator.getPublicKey());
  }

  private static void stopSigners(final Validator validator) {
    // Both signers share one slashing protection record. The XMSS signer only drains and closes,
    // and the BLS signer evicts the record once both have drained and stopped, so no signing can
    // keep an old copy of the record or load a second one.
    validator.getXmssSigner().ifPresent(XmssSigner::delete);
    validator.getSigner().delete();
  }

  /**
   * Import a collection of validators.
   *
   * <p>The result needs to be symmetric with the input order Must supply a message in case of
   * error.
   *
   * <p>Super important that an individual error doesn't fail the whole process, each should be its
   * own process that can error out.
   *
   * @param keystores strings of keystore files
   * @param passwords strings of passwords
   * @param slashingProtectionImporter slashing protection importer with loaded context
   * @return a list of 1 status per keystore that was attempted to be imported
   */
  @Override
  public synchronized List<PostKeyResult> importValidators(
      final List<String> keystores,
      final List<String> passwords,
      final Optional<SlashingProtectionImporter> slashingProtectionImporter,
      final Optional<DoppelgangerDetector> maybeDoppelgangerDetector,
      final SlashingRiskAction doppelgangerDetectionAction) {
    final List<LocalValidatorImportResult> importResults = new ArrayList<>();
    final Object importRequest = new Object();
    boolean reloadRequired;

    if (maybeDoppelgangerDetector.isPresent()) {
      try {
        reloadRequired =
            importValidators(
                keystores,
                passwords,
                slashingProtectionImporter,
                importResults,
                importRequest,
                false);
        if (reloadRequired) {
          maybeDoppelgangerDetector
              .get()
              .performDoppelgangerDetection(filterImportedPubKeys(importResults))
              .thenAccept(
                  doppelgangers ->
                      handleValidatorsDoppelgangers(
                          doppelgangerDetectionAction, importResults, importRequest, doppelgangers))
              .exceptionally(
                  throwable -> {
                    handleFailedLocalDoppelgangerCheck(importResults, importRequest, throwable);
                    return null;
                  })
              .finishError(LOG);
        }
      } catch (final RuntimeException e) {
        // the request failed before detection was started, so nothing will activate these keys
        cancelPendingImports(pendingLocalImports, importRequest);
        throw e;
      }
    } else {
      reloadRequired =
          importValidators(
              keystores, passwords, slashingProtectionImporter, importResults, importRequest, true);
      if (reloadRequired) {
        validatorTimingChannel.onValidatorsAdded();
      }
    }
    return importResults.stream().map(ValidatorImportResult::getPostKeyResult).toList();
  }

  private synchronized void handleValidatorsDoppelgangers(
      final SlashingRiskAction doppelgangerDetectionAction,
      final List<LocalValidatorImportResult> importResults,
      final Object importRequest,
      final Map<UInt64, BLSPublicKey> doppelgangers) {
    final List<BLSPublicKey> doppelgangerList =
        takePendingDoppelgangers(pendingLocalImports, importResults, importRequest, doppelgangers);
    if (!doppelgangerList.isEmpty()) {
      doppelgangerDetectionAction.perform(doppelgangerList);
    }
    // if this throws, the failed detection handler deals with the keys that are still pending
    importEligibleLocalValidators(importResults, importRequest, doppelgangerList);
    validatorTimingChannel.onValidatorsAdded();
  }

  private synchronized void handleFailedLocalDoppelgangerCheck(
      final List<LocalValidatorImportResult> importResults,
      final Object importRequest,
      final Throwable throwable) {
    logFailedDoppelgangerCheck(filterImportedPubKeys(importResults), throwable);
    try {
      loadLocalValidators(importResults, importRequest);
    } finally {
      // this is the last chance to activate keys from this request, so if a key failed to load
      // don't leave the ones after it pending forever
      cancelPendingImports(pendingLocalImports, importRequest);
      validatorTimingChannel.onValidatorsAdded();
    }
  }

  private void logFailedDoppelgangerCheck(
      final Set<BLSPublicKey> importResults, final Throwable throwable) {
    LOG.error(
        "Failed to perform doppelganger detection for public keys {}",
        importResults.stream()
            .map(BLSPublicKey::toAbbreviatedString)
            .collect(Collectors.joining(", ")),
        throwable);
  }

  private void loadLocalValidators(
      final List<LocalValidatorImportResult> importResults, final Object importRequest) {
    importResults.stream()
        .filter(
            validatorImportResult ->
                validatorImportResult
                        .getPostKeyResult()
                        .getImportStatus()
                        .equals(ImportStatus.IMPORTED)
                    && validatorImportResult.getKeyStoreData().isPresent()
                    && validatorImportResult.getPublicKey().isPresent())
        .forEach(importResult -> importEligibleValidator(importResult, importRequest));
  }

  private void reportValidatorImport(
      final ValidatorImportResult importResult,
      final Optional<BLSPublicKey> validatorImportResult) {
    if (!importResult.getPostKeyResult().getImportStatus().equals(ImportStatus.IMPORTED)) {
      LOG.error(
          "Unable to add validator {}. {}",
          validatorImportResult.get(),
          importResult.getPostKeyResult().getMessage().orElse(""));
    }
  }

  private boolean importValidators(
      final List<String> keystores,
      final List<String> passwords,
      final Optional<SlashingProtectionImporter> slashingProtectionImporter,
      final List<LocalValidatorImportResult> importResults,
      final Object importRequest,
      final boolean addToOwnedValidators) {
    boolean reloadRequired = false;
    for (int i = 0; i < keystores.size(); i++) {
      final Optional<KeyStoreData> maybeKeystoreData =
          getKeyStoreData(importResults, keystores.get(i), passwords.get(i));
      if (maybeKeystoreData.isPresent()) {
        final BLSPublicKey publicKey =
            BLSPublicKey.fromBytesCompressed(Bytes48.wrap(maybeKeystoreData.get().getPubkey()));
        // checked before the loader so that a retry of a pending key reports duplicate without
        // importing slashing protection data or checking the password
        if (isPendingImport(publicKey)) {
          importResults.add(
              new LocalValidatorImportResult.Builder(PostKeyResult.duplicate(), passwords.get(i))
                  .publicKey(Optional.of(publicKey))
                  .keyStoreData(maybeKeystoreData)
                  .build());
          continue;
        }
        final LocalValidatorImportResult localValidatorImportResult =
            validatorLoader.loadLocalMutableValidator(
                maybeKeystoreData.get(),
                passwords.get(i),
                slashingProtectionImporter,
                addToOwnedValidators);
        if (!addToOwnedValidators && isImported(localValidatorImportResult)) {
          pendingLocalImports.put(
              localValidatorImportResult.getPublicKey().orElseThrow(), importRequest);
        }
        importResults.add(localValidatorImportResult);
        if (isImported(localValidatorImportResult)) {
          reloadRequired = true;
        }
      }
    }
    return reloadRequired;
  }

  private boolean isImported(final ValidatorImportResult importResult) {
    return importResult.getPostKeyResult().getImportStatus() == ImportStatus.IMPORTED;
  }

  /**
   * Removes the key from the pending imports if it is still waiting on this import request.
   *
   * @return true if the key was pending for this import request
   */
  private boolean takePending(
      final Map<BLSPublicKey, Object> pendingImports,
      final ValidatorImportResult importResult,
      final Object importRequest) {
    return pendingImports.remove(importResult.getPublicKey().orElseThrow(), importRequest);
  }

  /**
   * Removes the detected doppelgangers that are still pending for this import request, so they
   * can't be activated by a later failure. Doppelgangers that were deleted, or deleted and imported
   * again, since this detection started are not returned.
   */
  private List<BLSPublicKey> takePendingDoppelgangers(
      final Map<BLSPublicKey, Object> pendingImports,
      final List<? extends ValidatorImportResult> importResults,
      final Object importRequest,
      final Map<UInt64, BLSPublicKey> doppelgangers) {
    return importResults.stream()
        .filter(
            importResult ->
                isImported(importResult)
                    && importResult.getPublicKey().isPresent()
                    && doppelgangers.containsValue(importResult.getPublicKey().get()))
        .filter(importResult -> takePending(pendingImports, importResult, importRequest))
        .map(importResult -> importResult.getPublicKey().get())
        .toList();
  }

  private void cancelPendingImports(
      final Map<BLSPublicKey, Object> pendingImports, final Object importRequest) {
    pendingImports.values().removeIf(importRequest::equals);
  }

  private boolean isPendingImport(final BLSPublicKey publicKey) {
    return pendingLocalImports.containsKey(publicKey)
        || pendingExternalImports.containsKey(publicKey);
  }

  private Optional<KeyStoreData> getKeyStoreData(
      final List<LocalValidatorImportResult> importResults,
      final String keystoreString,
      final String password) {
    final KeyStoreData keyStoreData = KeyStoreLoader.loadFromString(keystoreString);
    try {
      keyStoreData.validate();
    } catch (KeyStoreValidationException ex) {
      importResults.add(
          new LocalValidatorImportResult.Builder(PostKeyResult.error(ex.getMessage()), password)
              .build());
      return Optional.empty();
    }
    return Optional.of(keyStoreData);
  }

  private Set<BLSPublicKey> filterImportedPubKeys(
      final List<? extends ValidatorImportResult> validatorImportResults) {
    return validatorImportResults.stream()
        .filter(
            validatorImportResult ->
                validatorImportResult
                        .getPostKeyResult()
                        .getImportStatus()
                        .equals(ImportStatus.IMPORTED)
                    && validatorImportResult.getPublicKey().isPresent())
        .map(validatorImportResult -> validatorImportResult.getPublicKey().get())
        .collect(Collectors.toSet());
  }

  private Set<BLSPublicKey> filterExternallyImportedPubKeys(
      final List<ExternalValidatorImportResult> externalValidatorImportResults) {
    return externalValidatorImportResults.stream()
        .filter(
            externalValidatorImportResult ->
                externalValidatorImportResult.getPublicKey().isPresent()
                    && externalValidatorImportResult
                        .getPostKeyResult()
                        .getImportStatus()
                        .equals(ImportStatus.IMPORTED))
        .map(externalValidatorImportResult -> externalValidatorImportResult.getPublicKey().get())
        .collect(Collectors.toSet());
  }

  @Override
  public synchronized List<PostKeyResult> importExternalValidators(
      final List<ExternalValidator> validators,
      final Optional<DoppelgangerDetector> maybeDoppelgangerDetector,
      final SlashingRiskAction doppelgangerDetectionAction) {
    final List<ExternalValidatorImportResult> importResults = new ArrayList<>();
    final Object importRequest = new Object();
    boolean reloadRequired = false;

    if (maybeDoppelgangerDetector.isPresent()) {
      for (ExternalValidator externalValidator : validators) {
        if (isPendingImport(externalValidator.getPublicKey())) {
          importResults.add(
              new ExternalValidatorImportResult.Builder(
                      PostKeyResult.duplicate(), externalValidator.getUrl())
                  .publicKey(Optional.of(externalValidator.getPublicKey()))
                  .build());
          continue;
        }
        try {
          final ExternalValidatorImportResult importResult =
              validatorLoader.loadExternalMutableValidator(
                  externalValidator.getPublicKey(), externalValidator.getUrl(), false);
          if (isImported(importResult)) {
            pendingExternalImports.put(externalValidator.getPublicKey(), importRequest);
            reloadRequired = true;
          }
          importResults.add(importResult);
        } catch (Exception e) {
          importResults.add(
              new ExternalValidatorImportResult.Builder(
                      PostKeyResult.error(e.getMessage()), externalValidator.getUrl())
                  .publicKey(Optional.of(externalValidator.getPublicKey()))
                  .build());
        }
      }
      if (reloadRequired) {
        try {
          maybeDoppelgangerDetector
              .get()
              .performDoppelgangerDetection(filterExternallyImportedPubKeys(importResults))
              .thenAccept(
                  doppelgangers ->
                      handleExternalValidatorDoppelgangers(
                          doppelgangerDetectionAction, importResults, importRequest, doppelgangers))
              .exceptionally(
                  throwable -> {
                    handleFailedExternalDoppelgangerCheck(importResults, importRequest, throwable);
                    return null;
                  })
              .finishStackTrace();
        } catch (final RuntimeException e) {
          // detection was not started, so nothing will activate these keys
          cancelPendingImports(pendingExternalImports, importRequest);
          throw e;
        }
      }
    } else {
      for (ExternalValidator externalValidator : validators) {
        try {
          importResults.add(
              validatorLoader.loadExternalMutableValidator(
                  externalValidator.getPublicKey(), externalValidator.getUrl(), true));
          if (importResults.getLast().getPostKeyResult().getImportStatus()
              == ImportStatus.IMPORTED) {
            reloadRequired = true;
          }
        } catch (Exception e) {
          importResults.add(
              new ExternalValidatorImportResult.Builder(
                      PostKeyResult.error(e.getMessage()), externalValidator.getUrl())
                  .publicKey(Optional.of(externalValidator.getPublicKey()))
                  .build());
        }
      }
      if (reloadRequired) {
        validatorTimingChannel.onValidatorsAdded();
      }
    }

    return importResults.stream().map(ValidatorImportResult::getPostKeyResult).toList();
  }

  private synchronized void handleExternalValidatorDoppelgangers(
      final SlashingRiskAction doppelgangerDetectionAction,
      final List<ExternalValidatorImportResult> importResults,
      final Object importRequest,
      final Map<UInt64, BLSPublicKey> doppelgangers) {
    final List<BLSPublicKey> doppelgangerList =
        takePendingDoppelgangers(
            pendingExternalImports, importResults, importRequest, doppelgangers);
    if (!doppelgangerList.isEmpty()) {
      doppelgangerDetectionAction.perform(doppelgangerList);
    }
    // if this throws, the failed detection handler deals with the keys that are still pending
    importEligibleExternalValidators(importResults, importRequest, doppelgangerList);
    validatorTimingChannel.onValidatorsAdded();
  }

  private synchronized void handleFailedExternalDoppelgangerCheck(
      final List<ExternalValidatorImportResult> importResults,
      final Object importRequest,
      final Throwable throwable) {
    logFailedDoppelgangerCheck(filterImportedPubKeys(importResults), throwable);
    try {
      loadExternalValidators(importResults, importRequest);
    } finally {
      // this is the last chance to activate keys from this request, so if a key failed to load
      // don't leave the ones after it pending forever
      cancelPendingImports(pendingExternalImports, importRequest);
      validatorTimingChannel.onValidatorsAdded();
    }
  }

  private void importEligibleLocalValidators(
      final List<LocalValidatorImportResult> importResults,
      final Object importRequest,
      final List<BLSPublicKey> doppelgangerList) {
    importResults.stream()
        .filter(
            validatorImportResult ->
                isValidatorNotDoppelganger(doppelgangerList, validatorImportResult))
        .forEach(importResult -> importEligibleValidator(importResult, importRequest));
  }

  private void importEligibleValidator(
      final LocalValidatorImportResult validatorImportResult, final Object importRequest) {
    // only activate keys still pending, a delete request may have cancelled the import
    if (!takePending(pendingLocalImports, validatorImportResult, importRequest)) {
      return;
    }
    final ValidatorImportResult importResult =
        validatorLoader.addValidator(
            validatorImportResult.getKeyStoreData().get(),
            validatorImportResult.getPassword(),
            validatorImportResult.getPublicKey().get());
    reportValidatorImport(importResult, validatorImportResult.getPublicKey());
  }

  private boolean isValidatorNotDoppelganger(
      final List<BLSPublicKey> doppelgangerList,
      final LocalValidatorImportResult validatorImportResult) {
    return validatorImportResult.getKeyStoreData().isPresent()
        && !doppelgangerList.contains(validatorImportResult.getPublicKey().get())
        && validatorImportResult.getPostKeyResult().getImportStatus().equals(ImportStatus.IMPORTED)
        && validatorImportResult.getPublicKey().isPresent();
  }

  private void importEligibleExternalValidators(
      final List<ExternalValidatorImportResult> importResults,
      final Object importRequest,
      final List<BLSPublicKey> doppelgangerList) {
    importResults.stream()
        .filter(
            validatorImportResult ->
                validatorImportResult.getPublicKey().isPresent()
                    && !doppelgangerList.contains(validatorImportResult.getPublicKey().get())
                    && validatorImportResult
                        .getPostKeyResult()
                        .getImportStatus()
                        .equals(ImportStatus.IMPORTED))
        .forEach(importResult -> importEligibleExternalValidator(importResult, importRequest));
  }

  private void loadExternalValidators(
      final List<ExternalValidatorImportResult> importResults, final Object importRequest) {
    importResults.stream()
        .filter(
            validatorImportResult ->
                validatorImportResult
                        .getPostKeyResult()
                        .getImportStatus()
                        .equals(ImportStatus.IMPORTED)
                    && validatorImportResult.getPublicKey().isPresent())
        .forEach(importResult -> importEligibleExternalValidator(importResult, importRequest));
  }

  private void importEligibleExternalValidator(
      final ExternalValidatorImportResult validatorImportResult, final Object importRequest) {
    // only activate keys still pending, a delete request may have cancelled the import
    if (!takePending(pendingExternalImports, validatorImportResult, importRequest)) {
      return;
    }
    final ValidatorImportResult importResult =
        validatorLoader.addExternalValidator(
            validatorImportResult.getSignerUrl(), validatorImportResult.getPublicKey().get());
    reportValidatorImport(importResult, validatorImportResult.getPublicKey());
  }
}
