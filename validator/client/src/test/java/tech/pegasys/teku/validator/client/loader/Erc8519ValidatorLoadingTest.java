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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2Param;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2PseudoRandomFunction;
import tech.pegasys.teku.bls.keystore.pq.Erc8517;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore.Keys;
import tech.pegasys.teku.bls.keystore.pq.Erc8519Keystore.VrfTree;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.signatures.xmss.LocalXmssLeafCounters;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafLimit;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.KeyStoreFilesLocator;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.loader.ValidatorSource.ValidatorProvider;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * A validator from an ERC-8519 keystore, as eth2-val-tools {@code pq-keys} writes them for genesis
 * built by eth-beacon-genesis: PQ keys from the keystore's account seed, and no BLS key.
 */
class Erc8519ValidatorLoadingTest {
  private static final String PASSWORD = "testpassword";
  // Chain ID 5 is the minimal configuration's
  private static final String PATH = "m/5326/3600/5/0/0/0";

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final KeystoreLocker keystoreLocker = mock(KeystoreLocker.class);
  private final KeyStoreFilesLocator keyStoreFilesLocator = mock(KeyStoreFilesLocator.class);
  private final ValidatorSource validatorSource = validatorSource(spec);
  private final Bytes32 accountSeed = dataStructureUtil.randomBytes32();
  private final PqValidatorSeeds seeds = Erc8517.validatorSeeds(accountSeed);
  private final long chainId = spec.getGenesisSpecConfig().getDepositChainId();
  // Not the ranges --xmss-leaves and --vrf-slots have by default
  private static final PqKeyRanges RANGES =
      new PqKeyRanges(PqKeyRange.ofLogLifetime(11), PqKeyRange.ofLogLifetime(4));
  private final Bytes xmssPublicKey =
      PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), RANGES).toBytes();
  private final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), RANGES);
  private final Keys keys =
      new Keys(chainId, xmssPublicKey, 11, Optional.of(new VrfTree(vrfRoot, 4)));

  @TempDir Path keysDir;
  @TempDir Path cacheDir;
  @TempDir Path slashingProtectionDir;
  @TempDir Path publishedDir;

  private LocalXmssLeafCounters leafCounters;

  @BeforeEach
  void openLeafCounters() {
    leafCounters =
        new LocalXmssLeafCounters(
            SyncDataAccessor.create(slashingProtectionDir),
            slashingProtectionDir,
            new XmssLeafLimit(
                spec,
                StubTimeProvider.withTimeInSeconds(0),
                () -> SafeFuture.completedFuture(UInt64.ONE)));
  }

  @AfterEach
  void closeLeafCounters() throws IOException {
    leafCounters.close();
  }

  @Test
  void loadsAKeystoreAsAPqValidatorWithoutABlsKey() throws Exception {
    final Path keystore = writeKeystore(keys, PATH);

    final Validator validator = loadValidator(Optional.of(pqKeyFactory()));

    final BLSPublicKey placeholder = LocalValidatorSource.placeholderBlsPublicKey(xmssPublicKey);
    assertThat(validator.getPublicKey()).isEqualTo(placeholder);
    final PqValidatorKeys pqKeys = validator.getPqKeys().orElseThrow();
    assertThat(pqKeys.xmssSigner().getPublicKey().toBytes()).isEqualTo(xmssPublicKey);
    assertThat(pqKeys.vrfTree().getRoot()).isEqualTo(vrfRoot);
    assertThat(validator.getSigner().isLocal()).isTrue();
    assertThatSafeFuture(
            validator
                .getSigner()
                .createRandaoReveal(UInt64.ONE, dataStructureUtil.randomForkInfo()))
        .isCompletedExceptionallyWith(UnsupportedOperationException.class)
        .hasMessage(
            "Validator 0x"
                + xmssPublicKey.toUnprefixedHexString()
                + " has no BLS key to sign a RANDAO reveal with");
    verify(keystoreLocker).lockKeystore(keystore);
  }

  @Test
  void keepsAValidatorUnderTheSamePlaceholderKey() {
    final Bytes xmssPublicKey = dataStructureUtil.randomBytes(40);

    assertThat(LocalValidatorSource.placeholderBlsPublicKey(xmssPublicKey))
        .isEqualTo(LocalValidatorSource.placeholderBlsPublicKey(xmssPublicKey.copy()))
        .isNotEqualTo(
            LocalValidatorSource.placeholderBlsPublicKey(dataStructureUtil.randomBytes(40)));
  }

  @Test
  void loadsTheErcsPrunedValidator() throws Exception {
    // ERC-8519's test case: the account seed 0x11.., over the leaves 0 to 3 and the slots 0 to 7
    final long devnet = 12345;
    final Spec devnetSpec =
        TestSpecFactory.createMinimalPq(builder -> builder.depositChainId(devnet));
    final Keys ercKeys =
        new Keys(
            devnet,
            Bytes.fromHexString(
                "0xe286c0b665d14c236e86e5bb44eecb2d059c40fb31264802dba2ecbe51cb73385e36bc95a8d91b54"),
            2,
            Optional.of(
                new VrfTree(
                    Bytes.fromHexString(
                        "0x365fafdde7525be731d78ac0bfdafb8cb593515d31a6052319eda46c5613efdb41fd9cb5c8cf4654"),
                    3)));
    writeKeystore(Bytes32.repeat((byte) 0x11), ercKeys, "");

    final PqValidatorKeys pqKeys =
        loadValidator(validatorSource(devnetSpec), Optional.of(pqKeyFactory()))
            .getPqKeys()
            .orElseThrow();

    assertThat(pqKeys.xmssSigner().getPublicKey().toBytes()).isEqualTo(ercKeys.publicKey());
    assertThat(pqKeys.vrfTree().getRoot()).isEqualTo(ercKeys.vrfTree().orElseThrow().root());
  }

  @Test
  void refusesAPublicParameterThatIsNotItsSeeds() throws Exception {
    // The leaves are part of the public parameter
    final Path keystore = writeKeystore(new Keys(chainId, xmssPublicKey, 12, keys.vrfTree()), PATH);
    final ValidatorProvider provider = validatorSource.getAvailableValidators().getFirst();

    assertThatThrownBy(provider::createSigner)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessage(
            "Failed to load keystore "
                + keystore
                + ": The public parameter of the ERC-8519 keystore's pubkey does not match its"
                + " seed");
    verify(keystoreLocker).unlockKeystore(keystore);
  }

  @Test
  void refusesAPublicKeyWhoseRootIsNotItsSeeds() throws Exception {
    final MutableBytes otherRoot = xmssPublicKey.mutableCopy();
    otherRoot.set(39, (byte) (otherRoot.get(39) ^ 1));
    writeKeystore(new Keys(chainId, otherRoot, 11, keys.vrfTree()), PATH);

    assertThatThrownBy(() -> loadValidator(Optional.of(pqKeyFactory())))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("gives the leanXMSS public key " + xmssPublicKey)
        .hasMessageContaining("not its pubkey " + otherRoot);
  }

  @Test
  void refusesAVrfRootThatIsNotItsSeeds() throws Exception {
    // The root of the slots 0 to 15, in a keystore of the slots 0 to 31
    writeKeystore(new Keys(chainId, xmssPublicKey, 11, Optional.of(new VrfTree(vrfRoot, 5))), PATH);

    assertThatThrownBy(() -> loadValidator(Optional.of(pqKeyFactory())))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("and the VRF root ")
        .hasMessageEndingWith("and vrf_root " + vrfRoot);
  }

  @Test
  void refusesABuildersKeystore() throws Exception {
    final Path keystore = writeKeystore(new Keys(chainId, xmssPublicKey, 11, Optional.empty()), "");

    assertThatThrownBy(validatorSource::getAvailableValidators)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessage(
            "Invalid keystore: " + keystore + ": its key is a builder's, not a validator's");
  }

  @Test
  void loadsTheKeyOfTheKeystoresAccountFromThePublishedCaches() throws Exception {
    final List<Bytes> records = new ArrayList<>();
    // Accounts 0 and 1 are other keys'
    for (int account = 0; account < 2; account++) {
      try (XmssSigningKey other =
          PqDerivedKeys.buildXmssKey(dataStructureUtil.randomBytes32(), RANGES)) {
        records.add(Bytes.concatenate(Bytes.of(1, 13), other.cacheToBytes()));
      }
    }
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(seeds.xmssSeed(), RANGES)) {
      records.add(Bytes.concatenate(Bytes.of(1, 13), key.cacheToBytes()));
    }
    final Path published = publishedDir.resolve("keys.xmss");
    Files.write(published, Bytes.concatenate(records).toArrayUnsafe());
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.toUri()));
    writeKeystore(keys, "m/5326/3600/5/0/2/0");

    final Validator validator =
        loadValidator(
            Optional.of(
                new PqKeyFactory(
                    spec,
                    mock(SlashingProtector.class),
                    leafCounters,
                    cacheDir,
                    SYNC_RUNNER,
                    Optional.of(caches),
                    PqKeyRanges.DEFAULT,
                    PqDerivedKeys::buildXmssKey)));

    verify(caches)
        .load(eq(2L), any(), eq(XmssPublicKey.fromBytes(xmssPublicKey)), eq(RANGES.xmssLeaves()));
    assertThat(validator.getPqKeys().orElseThrow().xmssSigner().getPublicKey().toBytes())
        .isEqualTo(xmssPublicKey);
  }

  @Test
  void refusesAKeystoreOffAPqNetwork() throws Exception {
    writeKeystore(keys, PATH);

    assertThatThrownBy(() -> loadValidator(Optional.empty()))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("can only validate on a network with the PQ fork");
  }

  @Test
  void refusesAWrongPassword() throws Exception {
    final Path keystore = writeKeystore(keys, PATH);
    Files.writeString(passwordFile(keystore), "wrongpassword");
    final ValidatorProvider provider = validatorSource.getAvailableValidators().getFirst();

    assertThatThrownBy(provider::createSigner)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessage(
            "Failed to load keystore "
                + keystore
                + ": The password of the ERC-8519 keystore is wrong, or the keystore was modified");
    verify(keystoreLocker).unlockKeystore(keystore);
  }

  @Test
  void refusesAKeystoreItCannotDecrypt() throws Exception {
    final Path keystore = writeKeystore(keys, PATH);
    Files.writeString(
        keystore, Files.readString(keystore).replace("aes-256-ctr", "aes-128-ctr"), UTF_8);

    assertThatThrownBy(validatorSource::getAvailableValidators)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessage(
            "Invalid keystore: "
                + keystore
                + ": Invalid ERC-8519 keystore: cipher function \"aes-128-ctr\" is not"
                + " aes-256-ctr");
  }

  @Test
  void refusesAKeystoreOfAnotherNetwork() throws Exception {
    writeKeystore(keys, PATH);
    final long otherChainId = chainId + 1;
    final ValidatorProvider provider =
        validatorSource(
                TestSpecFactory.createMinimalPq(builder -> builder.depositChainId(otherChainId)))
            .getAvailableValidators()
            .getFirst();

    assertThatThrownBy(provider::createSigner)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageEndingWith(
            "its key is of the network with chain ID %s, not %s", chainId, otherChainId);
  }

  @Test
  void refusesPrunedKeysOnAPublicNetwork() throws Exception {
    final long mainnet = 1;
    writeKeystore(new Keys(mainnet, xmssPublicKey, 11, keys.vrfTree()), "");
    final ValidatorProvider provider =
        validatorSource(TestSpecFactory.createMinimalPq(builder -> builder.depositChainId(mainnet)))
            .getAvailableValidators()
            .getFirst();

    assertThatThrownBy(provider::createSigner)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageEndingWith("its keys are pruned, which only a development network allows");
  }

  // Wrapped as ValidatorSourceFactory wraps it, since the loader only sees what the wrapper
  // forwards
  private ValidatorSource validatorSource(final Spec spec) {
    return new SlashingProtectedValidatorSource(
        new LocalValidatorSource(
            spec, true, keystoreLocker, keyStoreFilesLocator, SYNC_RUNNER, true, Optional.empty()),
        mock(SlashingProtector.class));
  }

  private Validator loadValidator(final Optional<PqKeyFactory> pqKeyFactory) {
    return loadValidator(validatorSource, pqKeyFactory);
  }

  private static Validator loadValidator(
      final ValidatorSource validatorSource, final Optional<PqKeyFactory> pqKeyFactory) {
    final ValidatorProvider provider = validatorSource.getAvailableValidators().getFirst();
    final OwnedValidators ownedValidators = new OwnedValidators();
    MultithreadedValidatorLoader.loadValidators(
        ownedValidators,
        Map.of(provider.getPublicKey(), provider),
        Optional::empty,
        publicKey -> Optional.empty(),
        Optional.empty(),
        pqKeyFactory,
        false);
    return ownedValidators.getValidator(provider.getPublicKey()).orElseThrow();
  }

  private PqKeyFactory pqKeyFactory() {
    return new PqKeyFactory(
        spec,
        mock(SlashingProtector.class),
        leafCounters,
        cacheDir,
        SYNC_RUNNER,
        PqKeyRanges.DEFAULT);
  }

  private Path writeKeystore(final Keys keys, final String path) throws Exception {
    return writeKeystore(accountSeed, keys, path);
  }

  // As pq-keys writes them: 0x<pubkey>.json, and its password with a line ending
  private Path writeKeystore(final Bytes32 accountSeed, final Keys keys, final String path)
      throws Exception {
    final Path keystore = keysDir.resolve(keys.publicKey().toHexString() + ".json");
    Files.writeString(
        keystore,
        Erc8519Keystore.encrypt(
            accountSeed,
            PASSWORD,
            new Pbkdf2Param(
                64, 1, Pbkdf2PseudoRandomFunction.HMAC_SHA256, dataStructureUtil.randomBytes32()),
            dataStructureUtil.randomBytes(16),
            keys,
            path,
            UUID.randomUUID(),
            ""),
        UTF_8);
    Files.writeString(passwordFile(keystore), PASSWORD + "\n", UTF_8);
    when(keyStoreFilesLocator.parse())
        .thenReturn(List.of(Pair.of(keystore, passwordFile(keystore))));
    return keystore;
  }

  private Path passwordFile(final Path keystore) {
    return keystore.resolveSibling(keystore.getFileName().toString().replace(".json", ".txt"));
  }
}
