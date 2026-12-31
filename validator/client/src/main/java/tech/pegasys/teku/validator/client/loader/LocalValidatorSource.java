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

package tech.pegasys.teku.validator.client.loader;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.lang3.StringUtils.isEmpty;

import com.google.common.base.MoreObjects;
import com.google.common.base.Throwables;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSecretKey;
import tech.pegasys.teku.bls.keystore.KeyStore;
import tech.pegasys.teku.bls.keystore.KeyStoreLoader;
import tech.pegasys.teku.bls.keystore.KeyStoreValidationException;
import tech.pegasys.teku.bls.keystore.model.KeyStoreData;
import tech.pegasys.teku.bls.keystore.pq.Erc8517;
import tech.pegasys.teku.bls.keystore.pq.Erc8517.AccountPath;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.SecretFiles;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.signatures.LocalSigner;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.validator.api.KeyStoreFilesLocator;
import tech.pegasys.teku.validator.client.ValidatorClientService;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteKeyResult;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeletionStatus;
import tech.pegasys.teku.validator.client.restapi.apis.schema.PostKeyResult;
import tech.pegasys.teku.validator.client.signer.NoBlsKeySigner;

public class LocalValidatorSource extends AbstractValidatorSource implements ValidatorSource {
  private static final Logger LOG = LogManager.getLogger();
  private static final Bytes PLACEHOLDER_KEY_DOMAIN =
      Bytes.wrap("teku-erc8519-placeholder-bls-key".getBytes(UTF_8));
  // Mainnet, Gnosis, LUKSO, Sepolia, Hoodi, Holesky and Chiado: not development networks, so
  // ERC-8519 allows no pruned keys there
  private static final Set<Long> PUBLIC_NETWORK_CHAIN_IDS =
      Set.of(1L, 100L, 42L, 11155111L, 560048L, 17000L, 10200L);

  private final Spec spec;
  private final boolean validatorKeystoreLockingEnabled;
  private final KeystoreLocker keystoreLocker;
  private final AsyncRunner asyncRunner;
  private final KeyStoreFilesLocator keyStoreFilesLocator;
  private final Map<BLSPublicKey, ActiveLocalValidatorSource> localValidatorSourceMap =
      new ConcurrentHashMap<>();

  public LocalValidatorSource(
      final Spec spec,
      final boolean validatorKeystoreLockingEnabled,
      final KeystoreLocker keystoreLocker,
      final KeyStoreFilesLocator keyStoreFilesLocator,
      final AsyncRunner asyncRunner,
      final boolean readOnly,
      final Optional<DataDirLayout> maybeDataDirLayout) {
    super(readOnly, maybeDataDirLayout);
    this.spec = spec;
    this.validatorKeystoreLockingEnabled = validatorKeystoreLockingEnabled;
    this.keystoreLocker = keystoreLocker;
    this.asyncRunner = asyncRunner;
    this.keyStoreFilesLocator = keyStoreFilesLocator;
  }

  @Override
  public List<ValidatorProvider> getAvailableValidators() {
    final List<Pair<Path, Path>> filePairs = keyStoreFilesLocator.parse();
    return filePairs.stream().map(this::createValidatorProvider).toList();
  }

  @Override
  public DeleteKeyResult deleteValidator(final BLSPublicKey publicKey) {
    if (!canUpdateValidators()) {
      return DeleteKeyResult.error(
          "Cannot delete validator from read-only local validator source.");
    }
    final ActiveLocalValidatorSource source = localValidatorSourceMap.remove(publicKey);
    if (source == null) {
      return DeleteKeyResult.error(
          "Could not find " + publicKey.toBytesCompressed().toShortHexString() + " to delete");
    }
    final DeleteKeyResult result = source.delete();
    if (result.getStatus() == DeletionStatus.DELETED) {
      keystoreLocker.unlockKeystore(getKeystorePath(publicKey));
    }
    return result;
  }

  @Override
  public AddValidatorResult addValidator(
      final KeyStoreData keyStoreData, final String password, final BLSPublicKey publicKey) {
    if (!canUpdateValidators()) {
      return new AddValidatorResult(
          PostKeyResult.error("Cannot add validator to a read only source."), Optional.empty());
    }

    final DataDirLayout dataDirLayout = maybeDataDirLayout.orElseThrow();
    final Path passwordPath = getPasswordPath(publicKey);
    final Path keystorePath = getKeystorePath(publicKey);
    try {
      ensureDirectoryExists(
          ValidatorClientService.getManagedLocalKeystorePasswordPath(dataDirLayout));
      ensureDirectoryExists(ValidatorClientService.getManagedLocalKeystorePath(dataDirLayout));

      if (passwordPath.toFile().exists() || keystorePath.toFile().exists()) {
        return new AddValidatorResult(PostKeyResult.duplicate(), Optional.empty());
      }
      SecretFiles.writeStringOwnerOnly(passwordPath, password);
      KeyStoreLoader.saveToFile(keystorePath, keyStoreData);
      final ValidatorProvider provider =
          new LocalValidatorProvider(
              spec, keyStoreData, keystorePath, publicKey, password, readOnly);
      localValidatorSourceMap.put(
          publicKey, new ActiveLocalValidatorSource(keystorePath, passwordPath));
      return new AddValidatorResult(PostKeyResult.success(), Optional.of(provider.createSigner()));
    } catch (InvalidConfigurationException | IOException ex) {
      cleanupIncompleteSave(keystorePath);
      cleanupIncompleteSave(passwordPath);
      keystoreLocker.unlockKeystore(keystorePath);
      return new AddValidatorResult(PostKeyResult.error(ex.getMessage()), Optional.empty());
    }
  }

  @Override
  public AddValidatorResult addValidator(
      final BLSPublicKey publicKey, final Optional<URL> signerUrl) {
    throw new UnsupportedOperationException();
  }

  private Path getKeystorePath(final BLSPublicKey publicKey) {
    final DataDirLayout dataDirLayout = maybeDataDirLayout.orElseThrow();
    final String fileName = publicKey.toBytesCompressed().toUnprefixedHexString();
    return ValidatorClientService.getManagedLocalKeystorePath(dataDirLayout)
        .resolve(fileName + ".json");
  }

  private Path getPasswordPath(final BLSPublicKey publicKey) {
    final DataDirLayout dataDirLayout = maybeDataDirLayout.orElseThrow();
    final String fileName = publicKey.toBytesCompressed().toUnprefixedHexString();
    return ValidatorClientService.getManagedLocalKeystorePasswordPath(dataDirLayout)
        .resolve(fileName + ".txt");
  }

  ValidatorProvider createValidatorProvider(final Pair<Path, Path> keystorePasswordFilePair) {
    final Path keystorePath = keystorePasswordFilePair.getLeft();
    final Path passwordPath = keystorePasswordFilePair.getRight();
    final Optional<Erc8519Keystore> pqKeystore = readErc8519Keystore(keystorePath);
    if (pqKeystore.isPresent()) {
      return createErc8519ValidatorProvider(pqKeystore.get(), keystorePath, passwordPath);
    }
    try {
      final KeyStoreData keyStoreData = KeyStoreLoader.loadFromFile(keystorePath.toUri());
      final BLSPublicKey publicKey =
          BLSPublicKey.fromBytesCompressedValidate(Bytes48.wrap(keyStoreData.getPubkey()));
      final String password = loadPassword(passwordPath);
      localValidatorSourceMap.put(
          publicKey, new ActiveLocalValidatorSource(keystorePath, passwordPath));
      return new LocalValidatorProvider(
          spec, keyStoreData, keystorePath, publicKey, password, readOnly);
    } catch (final KeyStoreValidationException e) {
      if (Throwables.getRootCause(e) instanceof FileNotFoundException) {
        throw new InvalidConfigurationException(e.getMessage(), e);
      }
      throw new InvalidConfigurationException("Invalid keystore: " + keystorePath, e);
    }
  }

  /**
   * Empty if the file is not an ERC-8519 keystore, or cannot be read: the EIP-2335 path says why.
   */
  private Optional<Erc8519Keystore> readErc8519Keystore(final Path keystorePath) {
    final String json;
    try {
      json = Files.readString(keystorePath, UTF_8);
    } catch (final IOException e) {
      return Optional.empty();
    }
    if (!Erc8519Keystore.isErc8519(json)) {
      return Optional.empty();
    }
    try {
      return Optional.of(Erc8519Keystore.parse(json));
    } catch (final KeyStoreValidationException e) {
      throw new InvalidConfigurationException(
          "Invalid keystore: " + keystorePath + ": " + e.getMessage(), e);
    }
  }

  private ValidatorProvider createErc8519ValidatorProvider(
      final Erc8519Keystore keystore, final Path keystorePath, final Path passwordPath) {
    final Bytes xmssPublicKey = keystore.getKeys().publicKey();
    final BLSPublicKey publicKey = placeholderBlsPublicKey(xmssPublicKey);
    final String password = loadPassword(passwordPath);
    LOG.info(
        "Loading PQ validator 0x{} from the ERC-8519 keystore {}; it has no BLS key, and Teku"
            + " refers to it by the placeholder BLS key {}",
        xmssPublicKey.toUnprefixedHexString(),
        keystorePath,
        publicKey);
    localValidatorSourceMap.put(
        publicKey, new ActiveLocalValidatorSource(keystorePath, passwordPath));
    return new Erc8519ValidatorProvider(keystore, keystorePath, publicKey, password, readOnly);
  }

  /**
   * The BLS public key Teku keeps a validator from an ERC-8519 keystore under. The keystore has no
   * BLS key, while this client keys its validators, slashing protection and XMSS caches by one.
   * Derived from the XMSS public key, it stays the same from one start to the next. Its secret key
   * is public, and nothing signs with it: the validator is found on chain by its XMSS key.
   */
  static BLSPublicKey placeholderBlsPublicKey(final Bytes xmssPublicKey) {
    final byte[] secretKey =
        Hash.sha256(Bytes.concatenate(PLACEHOLDER_KEY_DOMAIN, xmssPublicKey)).toArray();
    // Below the curve order, which starts 0x73
    secretKey[0] &= 0x3f;
    return new BLSKeyPair(BLSSecretKey.fromBytes(Bytes32.wrap(secretKey))).getPublicKey();
  }

  private String loadPassword(final Path passwordFile) {
    final String password;
    try {
      password = Files.readString(passwordFile, UTF_8);
      if (isEmpty(password)) {
        throw new InvalidConfigurationException(
            "Keystore password cannot be empty: " + passwordFile);
      }
    } catch (final FileNotFoundException | NoSuchFileException e) {
      throw new InvalidConfigurationException(
          "Keystore password file not found: " + passwordFile, e);
    } catch (final IOException e) {
      final String errorMessage =
          String.format(
              "Unexpected IO error while reading keystore password file [%s]: %s",
              passwordFile, e.getMessage());
      throw new InvalidConfigurationException(errorMessage, e);
    }
    return password;
  }

  private class LocalValidatorProvider implements ValidatorProvider {

    private final Spec spec;
    private final KeyStoreData keyStoreData;
    private final Path keystoreFile;
    private final BLSPublicKey publicKey;
    private final String password;
    private final boolean readOnly;
    private volatile Optional<PqValidatorSeeds> pqSeeds = Optional.empty();

    private LocalValidatorProvider(
        final Spec spec,
        final KeyStoreData keyStoreData,
        final Path keystoreFile,
        final BLSPublicKey publicKey,
        final String password,
        final boolean readOnly) {
      this.spec = spec;
      this.keyStoreData = keyStoreData;
      this.keystoreFile = keystoreFile;
      this.publicKey = publicKey;
      this.password = password;
      this.readOnly = readOnly;
    }

    @Override
    public BLSPublicKey getPublicKey() {
      return publicKey;
    }

    @Override
    public boolean isReadOnly() {
      return readOnly;
    }

    @Override
    public Signer createSigner() {
      final Bytes32 secretKey = loadBLSPrivateKey();
      final BLSKeyPair keyPair = new BLSKeyPair(BLSSecretKey.fromBytes(secretKey));
      if (!keyPair.getPublicKey().equals(getPublicKey())) {
        throw new InvalidConfigurationException(
            String.format(
                "Keystore declares incorrect public key. Was %s but expected %s",
                getPublicKey(), keyPair.getPublicKey()));
      }
      pqSeeds = Optional.of(PqValidatorSeeds.deriveFromBlsSecretKey(secretKey));
      return new LocalSigner(spec, keyPair, asyncRunner);
    }

    @Override
    public Optional<PqValidatorSeeds> getPqSeeds() {
      return pqSeeds;
    }

    private Bytes32 loadBLSPrivateKey() {
      try {
        if (validatorKeystoreLockingEnabled) {
          keystoreLocker.lockKeystore(keystoreFile);
        }
        return Bytes32.wrap(KeyStore.decrypt(password, keyStoreData));
      } catch (final KeyStoreValidationException e) {
        keystoreLocker.unlockKeystore(keystoreFile);
        throw new InvalidConfigurationException(
            "Failed to decrypt keystore " + keystoreFile + ". Check the password is correct.", e);
      }
    }

    @Override
    public String toString() {
      return MoreObjects.toStringHelper(this)
          .add("keystoreFile", keystoreFile)
          .add("publicKey", publicKey)
          .toString();
    }
  }

  /** A PQ validator from an ERC-8519 keystore: its XMSS and VRF seeds, and no BLS key. */
  private class Erc8519ValidatorProvider implements ValidatorProvider {

    private final Erc8519Keystore keystore;
    private final Path keystoreFile;
    private final BLSPublicKey publicKey;
    private final String password;
    private final boolean readOnly;
    private volatile Optional<PqValidatorSeeds> pqSeeds = Optional.empty();

    private Erc8519ValidatorProvider(
        final Erc8519Keystore keystore,
        final Path keystoreFile,
        final BLSPublicKey publicKey,
        final String password,
        final boolean readOnly) {
      this.keystore = keystore;
      this.keystoreFile = keystoreFile;
      this.publicKey = publicKey;
      this.password = password;
      this.readOnly = readOnly;
    }

    @Override
    public BLSPublicKey getPublicKey() {
      return publicKey;
    }

    @Override
    public boolean isReadOnly() {
      return readOnly;
    }

    @Override
    public Signer createSigner() {
      try {
        if (validatorKeystoreLockingEnabled) {
          keystoreLocker.lockKeystore(keystoreFile);
        }
        final long chainId = spec.getGenesisSpecConfig().getDepositChainId();
        pqSeeds =
            Optional.of(
                keystore.decryptValidatorSeeds(
                    password, chainId, !PUBLIC_NETWORK_CHAIN_IDS.contains(chainId)));
      } catch (final KeyStoreValidationException e) {
        keystoreLocker.unlockKeystore(keystoreFile);
        throw new InvalidConfigurationException(
            "Failed to load keystore " + keystoreFile + ": " + e.getMessage(), e);
      }
      return new NoBlsKeySigner("0x" + keystore.getKeys().publicKey().toUnprefixedHexString());
    }

    @Override
    public Optional<PqValidatorSeeds> getPqSeeds() {
      return pqSeeds;
    }

    @Override
    public Optional<Bytes> getXmssPublicKey() {
      return Optional.of(keystore.getKeys().publicKey());
    }

    @Override
    public Optional<Long> getPqAccount() {
      // The published caches hold the first keys of each account
      return Erc8517.parseAccountPath(keystore.getPath())
          .filter(path -> path.generation() == Erc8517.INITIAL_GENERATION)
          .map(AccountPath::account);
    }

    @Override
    public String toString() {
      return MoreObjects.toStringHelper(this)
          .add("keystoreFile", keystoreFile)
          .add("xmssPublicKey", keystore.getKeys().publicKey())
          .add("publicKey", publicKey)
          .toString();
    }
  }
}
