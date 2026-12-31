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
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * A validator from an ERC-8519 keystore, as eth2-val-tools {@code pq-keys} writes them for genesis
 * built by eth-beacon-genesis: PQ keys from the keystore's account seed, and no BLS key.
 */
class Erc8519ValidatorLoadingTest {
  private static final String PASSWORD = "testpassword";

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final KeystoreLocker keystoreLocker = mock(KeystoreLocker.class);
  private final KeyStoreFilesLocator keyStoreFilesLocator = mock(KeyStoreFilesLocator.class);
  private final ValidatorSource validatorSource = validatorSource(spec);
  private final Bytes32 accountSeed = dataStructureUtil.randomBytes32();
  private final PqValidatorSeeds seeds = Erc8517.validatorSeeds(accountSeed);
  private final long chainId = spec.getGenesisSpecConfig().getDepositChainId();
  private final Bytes vrfRoot = dataStructureUtil.randomBytes(40);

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
  void theToolsAccountSeedGivesItsXmssKey() {
    // eth2-val-tools' erc8519_test.go: the key of its account seed over the leaves 0:15, made
    // with leanVM 0.25
    final PqValidatorSeeds toolSeeds =
        Erc8517.validatorSeeds(
            Bytes32.fromHexString(
                "78897286a417216b2c8fed7023496767bff03e25ce194c3c8123ab1a93feaed1"));

    assertThat(
            Xmss.derivePublicKey(
                    XmssSecretKey.fromBytes(toolSeeds.xmssSeed()), UInt64.ZERO, UInt64.valueOf(15))
                .toBytes())
        .isEqualTo(
            Bytes.fromHexString(
                "2800e8e0ff40c6fe75454b44d343a50f126e1d06a7bf79c61f70c4fa58f1ada34499a949a72a7b58"));
  }

  @Test
  void loadsAKeystoreAsAPqValidatorWithoutABlsKey() throws Exception {
    final Bytes xmssPublicKey =
        PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT).toBytes();
    final Path keystore = writeKeystore(xmssPublicKey);

    final Validator validator = loadValidator(Optional.of(pqKeyFactory()));

    final BLSPublicKey placeholder = LocalValidatorSource.placeholderBlsPublicKey(xmssPublicKey);
    assertThat(validator.getPublicKey()).isEqualTo(placeholder);
    final PqValidatorKeys pqKeys = validator.getPqKeys().orElseThrow();
    assertThat(pqKeys.xmssSigner().getPublicKey().toBytes()).isEqualTo(xmssPublicKey);
    assertThat(pqKeys.vrfTree().getRoot())
        .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT));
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
  void refusesAKeystoreOverOtherLeaves() throws Exception {
    // The key of the same seed over the tool's default leaves, not the devnet's
    final Bytes otherLeavesKey =
        Xmss.derivePublicKey(
                XmssSecretKey.fromBytes(seeds.xmssSeed()), UInt64.ZERO, UInt64.valueOf(15))
            .toBytes();
    writeKeystore(otherLeavesKey);

    assertThatThrownBy(() -> loadValidator(Optional.of(pqKeyFactory())))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("over the leaves 0:65535, which Teku signs with")
        .hasMessageContaining("Set --xmss-leaves")
        .hasMessageContaining(otherLeavesKey.toHexString());
  }

  @Test
  void loadsAKeystoreOverTheConfiguredRanges() throws Exception {
    // As pq-keys --xmss-leaves 0:15 --vrf-slots 0:15 writes it, the ranges of the tool's test
    final PqKeyRanges toolRanges = new PqKeyRanges(PqKeyRange.of(0, 15), PqKeyRange.of(0, 15));
    final Bytes xmssPublicKey = PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), toolRanges).toBytes();
    writeKeystore(xmssPublicKey);

    final Validator validator = loadValidator(Optional.of(pqKeyFactory(toolRanges)));

    final PqValidatorKeys pqKeys = validator.getPqKeys().orElseThrow();
    assertThat(pqKeys.xmssSigner().getPublicKey().toBytes()).isEqualTo(xmssPublicKey);
    assertThat(pqKeys.vrfTree().getRoot())
        .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), toolRanges));
  }

  @Test
  void namesTheConfiguredLeavesWhenTheKeystoreIsOverOthers() throws Exception {
    final Bytes defaultLeavesKey =
        PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT).toBytes();
    writeKeystore(defaultLeavesKey);
    final PqKeyRanges otherRanges = PqKeyRanges.DEFAULT.withXmssLeaves(PqKeyRange.of(0, 15));

    assertThatThrownBy(() -> loadValidator(Optional.of(pqKeyFactory(otherRanges))))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("over the leaves 0:15, which Teku signs with");
  }

  @Test
  void loadsTheKeyOfTheKeystoresAccountFromThePublishedCaches() throws Exception {
    final PqKeyRanges ranges = new PqKeyRanges(PqKeyRange.of(0, 2047), PqKeyRange.of(0, 15));
    final List<Bytes> records = new ArrayList<>();
    // Accounts 0 and 1 are other keys'
    for (int account = 0; account < 2; account++) {
      try (XmssSigningKey other =
          PqDerivedKeys.buildXmssKey(dataStructureUtil.randomBytes32(), ranges)) {
        records.add(other.cacheToBytes());
      }
    }
    final Bytes xmssPublicKey;
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(seeds.xmssSeed(), ranges)) {
      xmssPublicKey = key.getPublicKey().toBytes();
      records.add(key.cacheToBytes());
    }
    final Path published = publishedDir.resolve("keys.xmss");
    Files.write(published, Bytes.concatenate(records).toArrayUnsafe());
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.toUri(), ranges));
    writeKeystore(xmssPublicKey, "m/5326/3600/5/0/2/0");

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
                    ranges,
                    PqDerivedKeys::buildXmssKey)));

    verify(caches).load(eq(2L), any(), eq(XmssPublicKey.fromBytes(xmssPublicKey)));
    assertThat(validator.getPqKeys().orElseThrow().xmssSigner().getPublicKey().toBytes())
        .isEqualTo(xmssPublicKey);
  }

  @Test
  void refusesAKeystoreOffAPqNetwork() throws Exception {
    final Bytes xmssPublicKey = dataStructureUtil.randomBytes(40);
    writeKeystore(xmssPublicKey);

    assertThatThrownBy(() -> loadValidator(Optional.empty()))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("can only validate on a network with the PQ fork");
  }

  @Test
  void refusesAWrongPassword() throws Exception {
    final Path keystore = writeKeystore(dataStructureUtil.randomBytes(40));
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
    final Path keystore = writeKeystore(dataStructureUtil.randomBytes(40));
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
    writeKeystore(dataStructureUtil.randomBytes(40));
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
    writeKeystore(
        new Keys(
            mainnet, dataStructureUtil.randomBytes(40), 16, Optional.of(new VrfTree(vrfRoot, 20))),
        "");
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
    return pqKeyFactory(PqKeyRanges.DEFAULT);
  }

  private PqKeyFactory pqKeyFactory(final PqKeyRanges ranges) {
    return new PqKeyFactory(
        spec, mock(SlashingProtector.class), leafCounters, cacheDir, SYNC_RUNNER, ranges);
  }

  private Path writeKeystore(final Bytes xmssPublicKey) throws Exception {
    return writeKeystore(xmssPublicKey, "m/5326/3600/5/0/0/0");
  }

  private Path writeKeystore(final Bytes xmssPublicKey, final String path) throws Exception {
    return writeKeystore(
        new Keys(chainId, xmssPublicKey, 16, Optional.of(new VrfTree(vrfRoot, 20))), path);
  }

  // As pq-keys writes them: 0x<pubkey>.json, and its password with a line ending
  private Path writeKeystore(final Keys keys, final String path) throws Exception {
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
