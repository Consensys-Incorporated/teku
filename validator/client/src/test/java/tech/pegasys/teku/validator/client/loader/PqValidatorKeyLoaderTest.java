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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSecretKey;
import tech.pegasys.teku.bls.BLSTestUtil;
import tech.pegasys.teku.bls.keystore.model.Cipher;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2Param;
import tech.pegasys.teku.bls.keystore.model.Pbkdf2PseudoRandomFunction;
import tech.pegasys.teku.bls.keystore.pq.Erc8517;
import tech.pegasys.teku.bls.keystore.pq.Erc8517Seed;
import tech.pegasys.teku.bls.keystore.pq.Erc8519KeyStore;
import tech.pegasys.teku.bls.keystore.pq.Erc8519KeyStoreData;
import tech.pegasys.teku.bls.keystore.pq.PqKeyStore;
import tech.pegasys.teku.bls.keystore.pq.PqKeyStoreSecrets;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.signatures.xmss.LocalXmssLeafProtector;
import tech.pegasys.teku.spec.signatures.xmss.VrfTree;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.client.loader.DevnetXmssCacheSource.RegisteredKey;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSigningKey;

class PqValidatorKeyLoaderTest {

  // A small VRF tree: deriving the real one hashes about 2^32 leaves
  private static final int VRF_DEPTH = 8;
  private static final int VRF_CACHED_HEIGHT = 4;
  private static final String PASSWORD = "testpassword";
  private static final PqKeyStoreSecrets SECRETS =
      new PqKeyStoreSecrets(
          Bytes32.fromHexString(
              "0x0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"),
          Bytes32.fromHexStringLenient("0x5eed"));
  private static final VrfTree VRF_TREE =
      VrfTree.derive(SECRETS.vrfSeed(), VRF_DEPTH, VRF_CACHED_HEIGHT);

  // Validator 0 of a PQ genesis made by ethpandaops/eth-beacon-genesis (pq branch) for the mnemonic
  // "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long crawl
  // hungry vocal artwork sniff fantasy very lucky have athlete": its BLS secret key at
  // m/12381/3600/0/0/0 (EIP-2333), and the XMSS public key and VRF seed the tool derived from it.
  // The genesis tool's own VRF test pins the same VRF seed.
  private static final Bytes32 GENESIS_VALIDATOR_0_BLS_SECRET_KEY =
      Bytes32.fromHexString("0x0dce41fa73ae9f6bdfd51df4d422d75eee174553dba5fd450c4437e4ed3fc903");
  private static final BLSPublicKey GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY =
      BLSSecretKey.fromBytes(GENESIS_VALIDATOR_0_BLS_SECRET_KEY).toPublicKey();
  private static final XmssPublicKey GENESIS_VALIDATOR_0_XMSS_PUBLIC_KEY =
      XmssPublicKey.fromBytes(
          Bytes32.fromHexString(
              "0xd7792e263b94cf0b7a9f70d8374c6d34a600b4247057d4079f810caff711c632"));
  private static final Bytes32 GENESIS_VALIDATOR_0_VRF_SEED =
      Bytes32.fromHexString("0x543fc5a4d86e79a434e9741770f7ee17c25bdc31be8d61436d7f9836538b03df");

  // The pq-devnet-2 spec's ERC-8517 check values: the same mnemonic, chain ID 3151908
  private static final String DEVNET_MNEMONIC =
      "giant issue aisle success illegal bike spike question tent bar rely arctic volcano long"
          + " crawl hungry vocal artwork sniff fantasy very lucky have athlete";
  private static final long DEVNET_CHAIN_ID = 3151908;
  private static final Bytes32 DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY =
      Bytes32.fromHexString("0x7af1834ab2c0d654f5f7a262e1c7d1422a57718cb03a1a437072a22087d08da1");
  private static final Bytes32 DEVNET_ACCOUNT_0_VRF_SEED =
      Bytes32.fromHexString("0x8f08bcd86f555c7254b14cb2f9b35afaea02a09eb79e7c60b59d11ec9f5ca9fa");

  // Loading a key builds its top tree, so derive the public key once
  private static XmssPublicKey xmssPublicKey;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BLSPublicKey blsPublicKey = dataStructureUtil.randomPublicKey();

  @TempDir Path tempDir;
  private Path blsKeystorePath;
  private Path slashingProtectionDir;
  private PqValidatorKeyLoader loader;

  @BeforeAll
  static void deriveXmssPublicKey() {
    xmssPublicKey = Xmss.derivePublicKey(XmssSecretKey.fromBytes(SECRETS.xmssSeed()));
  }

  @BeforeEach
  void setUp() throws IOException {
    blsKeystorePath = tempDir.resolve("validator_1.json");
    slashingProtectionDir = Files.createDirectory(tempDir.resolve("slashprotection"));
    loader =
        new PqValidatorKeyLoader(
            spec,
            new LocalXmssLeafProtector(
                SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
            SYNC_RUNNER,
            VRF_DEPTH,
            VRF_CACHED_HEIGHT);
  }

  @Test
  void load_returnsEmptyWithoutPqKeystore() {
    assertThat(loader.load(blsKeystorePath, PASSWORD, blsPublicKey)).isEmpty();
  }

  @Test
  void load_buildsSignerFromKeystoreAndVrfCache() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    final XmssSigner signer = loader.load(blsKeystorePath, PASSWORD, blsPublicKey).orElseThrow();

    assertThat(signer.getPublicKey()).isEqualTo(xmssPublicKey);
    final UInt64 slot = UInt64.valueOf(77);
    final List<Bytes32> proof = safeJoin(signer.computeVrfProof(slot));
    assertThat(VrfTree.computeRootFromProof(proof, slot)).isEqualTo(VRF_TREE.getRoot());

    // Signs with the keystore's key and records the leaf in the slashing protection directory
    final Bytes32 signingRoot = Bytes32.fromHexStringLenient("0x1234");
    final XmssSignature signature = safeJoin(signer.signAtReservedLeaf(signingRoot));
    assertThat(Xmss.verify(xmssPublicKey, signature.getLeafIndex(), signingRoot, signature))
        .isTrue();
    assertThat(
            slashingProtectionDir.resolve(
                xmssPublicKey.toBytes().toUnprefixedHexString() + ".xmss-leaves"))
        .exists();
    signer.delete();
  }

  @Test
  void load_acceptsKeystoreWithoutBlsPubkey() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.empty());
    writeVrfCache(VRF_TREE.getCachedNodes());

    final XmssSigner signer = loader.load(blsKeystorePath, PASSWORD, blsPublicKey).orElseThrow();

    assertThat(signer.getPublicKey()).isEqualTo(xmssPublicKey);
    signer.delete();
  }

  @Test
  void load_rebuildsMissingVrfCache() throws IOException {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));

    final XmssSigner signer = loader.load(blsKeystorePath, PASSWORD, blsPublicKey).orElseThrow();

    assertThat(Bytes.wrap(Files.readAllBytes(PqKeyFiles.vrfCachePath(blsKeystorePath))))
        .isEqualTo(VRF_TREE.getCachedNodes());
    signer.delete();
  }

  @Test
  void load_rejectsKeystoreOfAnotherBlsKey() {
    writeKeystore(
        xmssPublicKey.toBytes(),
        VRF_TREE.getRoot(),
        Optional.of(dataStructureUtil.randomPublicKey()));
    writeVrfCache(VRF_TREE.getCachedNodes());

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("belongs to BLS key");
  }

  @Test
  void load_rejectsWrongPassword() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    assertThatThrownBy(() -> loader.load(blsKeystorePath, "wrong", blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("Failed to decrypt PQ keystore");
  }

  @Test
  void load_rejectsInvalidKeystore() throws IOException {
    Files.writeString(PqKeyFiles.keystorePath(blsKeystorePath), "{}");

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("Invalid PQ keystore");
  }

  @Test
  void load_rejectsVrfCacheOfAnotherSeed() {
    final VrfTree otherTree =
        VrfTree.derive(Bytes32.fromHexStringLenient("0x07e5"), VRF_DEPTH, VRF_CACHED_HEIGHT);
    // The keystore and cache agree with each other, but not with the keystore's VRF seed
    writeKeystore(xmssPublicKey.toBytes(), otherTree.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(otherTree.getCachedNodes());

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("was not derived from its keystore's VRF seed");
  }

  @Test
  void load_rejectsVrfRootThatDoesNotMatchTheCache() {
    writeKeystore(
        xmssPublicKey.toBytes(), Bytes32.fromHexStringLenient("0xbad"), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("declares VRF root");
  }

  @Test
  void load_rejectsTruncatedVrfCache() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes().slice(0, Bytes32.SIZE));

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("Invalid VRF cache");
  }

  @Test
  void load_rejectsXmssPubkeyThatDoesNotMatchTheSeed() {
    writeKeystore(
        Bytes32.fromHexStringLenient("0xbad"), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    assertThatThrownBy(() -> loader.load(blsKeystorePath, PASSWORD, blsPublicKey))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("declares XMSS public key");
  }

  @Test
  void load_derivesKeysFromBlsKeyLikeTheDevnetGenesisTool() {
    final PqValidatorKeyLoader derivingLoader = derivingLoader();

    final XmssSigner signer =
        derivingLoader
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    // The XMSS public key the genesis tool registered for this validator
    assertThat(signer.getPublicKey()).isEqualTo(GENESIS_VALIDATOR_0_XMSS_PUBLIC_KEY);
    final VrfTree expectedVrfTree =
        VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT);
    final UInt64 slot = UInt64.valueOf(201);
    assertThat(VrfTree.computeRootFromProof(safeJoin(signer.computeVrfProof(slot)), slot))
        .isEqualTo(expectedVrfTree.getRoot());
    assertThat(derivedVrfCachePath())
        .hasBinaryContent(expectedVrfTree.getCachedNodes().toArrayUnsafe());
  }

  @Test
  void load_derivedKeysSaveTheirTreesAndLoadThemNextTime() throws IOException {
    final Path treeCache =
        PqValidatorKeyLoader.derivedXmssCachePath(
            derivedVrfCacheDir(), GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY);

    final XmssSigner first =
        derivingLoader()
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();
    assertThat(treeCache).exists();
    final byte[] savedTrees = Files.readAllBytes(treeCache);
    first.delete();

    final XmssSigner second =
        derivingLoader()
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();
    assertThat(second.getPublicKey()).isEqualTo(GENESIS_VALIDATOR_0_XMSS_PUBLIC_KEY);
    // loaded, not rebuilt and saved again
    assertThat(treeCache).hasBinaryContent(savedTrees);
    second.delete();
  }

  @Test
  void load_replacesATreeCacheThatDoesNotLoad() throws IOException {
    final Path treeCache =
        PqValidatorKeyLoader.derivedXmssCachePath(
            derivedVrfCacheDir(), GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY);
    writeFile(treeCache, Bytes.of(1, 2, 3));

    derivingLoader()
        .load(
            blsKeystorePath,
            PASSWORD,
            GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
            () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
        .orElseThrow()
        .delete();

    assertThat(Files.size(treeCache)).isGreaterThan(XmssSigningKey.CACHE_TOP_TREE_SIZE);
  }

  @Test
  void load_keystoreKeysSaveTheirTreesNextToTheVrfCache() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.empty());
    writeVrfCache(VRF_TREE.getCachedNodes());

    loader.load(blsKeystorePath, PASSWORD, blsPublicKey).orElseThrow().delete();

    assertThat(PqKeyFiles.xmssCachePath(PqKeyFiles.vrfCachePath(blsKeystorePath))).exists();
    assertThat(PqKeyFiles.xmssCachePath(PqKeyFiles.vrfCachePath(blsKeystorePath)).getFileName())
        .hasToString("validator_1.xmss-cache");
  }

  @Test
  void load_derivedKeysRebuildAStaleVrfCache() {
    // A cache that isn't the seed's, as one saved before the VRF leaves changed, is derived again
    writeFile(derivedVrfCachePath(), VRF_TREE.getCachedNodes());

    final XmssSigner signer =
        derivingLoader()
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    final VrfTree expectedVrfTree =
        VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT);
    assertThat(safeJoin(signer.computeVrfProof(UInt64.valueOf(9))))
        .isEqualTo(expectedVrfTree.computeProof(UInt64.valueOf(9)));
    assertThat(derivedVrfCachePath())
        .hasBinaryContent(expectedVrfTree.getCachedNodes().toArrayUnsafe());
  }

  @Test
  void load_derivedKeysIgnoreAStaleVrfState() {
    writeFile(derivedVrfStatePath(), vrfStateOf(SECRETS.vrfSeed()));

    final XmssSigner signer =
        derivingLoader()
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    assertThat(safeJoin(signer.computeVrfProof(UInt64.valueOf(9))))
        .isEqualTo(
            VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT)
                .computeProof(UInt64.valueOf(9)));
    assertThat(derivedVrfCachePath()).exists();
  }

  @Test
  void load_prefersPqKeystoreOverDerivedKeys() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    final XmssSigner signer =
        derivingLoader()
            .load(blsKeystorePath, PASSWORD, blsPublicKey, PqValidatorKeyLoaderTest::noSecretKey)
            .orElseThrow();

    assertThat(signer.getPublicKey()).isEqualTo(xmssPublicKey);
  }

  @Test
  void load_doesNotDecryptBlsKeyWhenDerivingIsDisabled() {
    assertThat(
            loader.load(
                blsKeystorePath, PASSWORD, blsPublicKey, PqValidatorKeyLoaderTest::noSecretKey))
        .isEmpty();
  }

  @Test
  void load_derivedKeysTakeTheirVrfStateFromTheStateUrl() {
    // Another key's state first, as in a file holding many validators' states
    final Path statesFile = tempDir.resolve("states.vrf");
    writeFile(
        statesFile,
        Bytes.concatenate(vrfStateOf(SECRETS.vrfSeed()), vrfStateOf(GENESIS_VALIDATOR_0_VRF_SEED)));

    final XmssSigner signer =
        derivingLoader(Optional.of(statesFile.toUri()))
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    final VrfTree expectedVrfTree =
        VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT);
    final UInt64 slot = UInt64.valueOf(201);
    assertThat(safeJoin(signer.computeVrfProof(slot)))
        .isEqualTo(expectedVrfTree.computeProof(slot));
    // The state is saved, and the tree isn't derived in full
    assertThat(derivedVrfStatePath())
        .hasBinaryContent(vrfStateOf(GENESIS_VALIDATOR_0_VRF_SEED).toArrayUnsafe());
    assertThat(derivedVrfCachePath()).doesNotExist();
  }

  @Test
  void load_derivedKeysTakeTheirVrfStateFromAPlainPath() {
    final Path statesFile = tempDir.resolve("states.vrf");
    writeFile(statesFile, vrfStateOf(GENESIS_VALIDATOR_0_VRF_SEED));

    // A path with no scheme, as --Xvalidators-pq-vrf-state-url=/pq-keys/<id>.vrf gives
    final XmssSigner signer =
        derivingLoader(Optional.of(URI.create(statesFile.toString())))
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    final UInt64 slot = UInt64.valueOf(201);
    assertThat(safeJoin(signer.computeVrfProof(slot)))
        .isEqualTo(
            VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT)
                .computeProof(slot));
    assertThat(derivedVrfStatePath())
        .hasBinaryContent(vrfStateOf(GENESIS_VALIDATOR_0_VRF_SEED).toArrayUnsafe());
    assertThat(derivedVrfCachePath()).doesNotExist();
  }

  @Test
  void load_derivedKeysLoadedInParallelAllSaveTheirVrfStates() {
    // Keys load in parallel, and each saves its state as soon as it is found
    final List<Bytes32> blsSecretKeys =
        IntStream.range(0, 4)
            .mapToObj(seed -> BLSTestUtil.randomKeyPair(seed).getSecretKey().toBytes())
            .toList();
    final Path statesFile = tempDir.resolve("states.vrf");
    writeFile(
        statesFile,
        Bytes.concatenate(
            blsSecretKeys.stream()
                .map(sk -> vrfStateOf(PqKeyStoreSecrets.deriveFromBlsSecretKey(sk).vrfSeed()))
                .toArray(Bytes[]::new)));
    final PqValidatorKeyLoader loader = derivingLoader(Optional.of(statesFile.toUri()));
    final ExecutorService executor = Executors.newFixedThreadPool(blsSecretKeys.size());
    try {
      final List<SafeFuture<Optional<XmssSigner>>> loads =
          blsSecretKeys.stream()
              .map(
                  sk ->
                      SafeFuture.of(
                          CompletableFuture.supplyAsync(
                              () ->
                                  loader.load(
                                      blsKeystorePath,
                                      PASSWORD,
                                      BLSSecretKey.fromBytes(sk).toPublicKey(),
                                      () -> sk),
                              executor)))
              .toList();

      assertThat(SafeFuture.collectAll(loads.stream()))
          .succeedsWithin(Duration.ofMinutes(2))
          .asInstanceOf(InstanceOfAssertFactories.LIST)
          .allMatch(signer -> ((Optional<?>) signer).isPresent());
    } finally {
      executor.shutdownNow();
    }
    for (final Bytes32 sk : blsSecretKeys) {
      assertThat(
              PqValidatorKeyLoader.derivedVrfStatePath(
                  derivedVrfCacheDir(), BLSSecretKey.fromBytes(sk).toPublicKey()))
          .exists();
    }
  }

  @Test
  void load_derivedKeysReadTheirSavedVrfState() {
    writeFile(derivedVrfStatePath(), vrfStateOf(GENESIS_VALIDATOR_0_VRF_SEED));

    // No state URL: the saved state alone saves deriving the tree
    final XmssSigner signer =
        derivingLoader()
            .load(
                blsKeystorePath,
                PASSWORD,
                GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY)
            .orElseThrow();

    final UInt64 slot = UInt64.valueOf(77);
    assertThat(safeJoin(signer.computeVrfProof(slot)))
        .isEqualTo(
            VrfTree.derive(GENESIS_VALIDATOR_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT)
                .computeProof(slot));
    assertThat(derivedVrfCachePath()).doesNotExist();
  }

  @Test
  void load_derivesTheVrfTreeWhenTheStateUrlHasNoStateForTheKey() {
    final Path statesFile = tempDir.resolve("states.vrf");
    writeFile(statesFile, vrfStateOf(SECRETS.vrfSeed()));

    assertThat(
            derivingLoader(Optional.of(statesFile.toUri()))
                .load(
                    blsKeystorePath,
                    PASSWORD,
                    GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                    () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY))
        .isPresent();

    assertThat(derivedVrfCachePath()).exists();
    assertThat(derivedVrfStatePath()).doesNotExist();
  }

  @Test
  void load_derivesTheVrfTreeWhenTheStateUrlCannotBeRead() {
    assertThat(
            derivingLoader(Optional.of(tempDir.resolve("missing.vrf").toUri()))
                .load(
                    blsKeystorePath,
                    PASSWORD,
                    GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY,
                    () -> GENESIS_VALIDATOR_0_BLS_SECRET_KEY))
        .isPresent();

    assertThat(derivedVrfCachePath()).exists();
  }

  /** The serialized slot-0 VRF state of the test-depth tree of {@code seed}. */
  private static Bytes vrfStateOf(final Bytes32 seed) {
    final VrfTree tree = VrfTree.derive(seed, VRF_DEPTH, VRF_CACHED_HEIGHT);
    final List<Bytes> siblings = new ArrayList<>();
    for (int height = 0; height < VRF_DEPTH; height++) {
      siblings.add(VrfTree.computeNode(seed, height, 1));
    }
    return Bytes.concatenate(
        tree.getRoot(), Bytes.wrap(new byte[Integer.BYTES]), Bytes.concatenate(siblings));
  }

  private Path derivedVrfStatePath() {
    return PqValidatorKeyLoader.derivedVrfStatePath(
        derivedVrfCacheDir(), GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY);
  }

  @ParameterizedTest(name = "account {0}")
  @CsvSource({
    "0, 0x7af1834ab2c0d654f5f7a262e1c7d1422a57718cb03a1a437072a22087d08da1,"
        + " 0x8f08bcd86f555c7254b14cb2f9b35afaea02a09eb79e7c60b59d11ec9f5ca9fa",
    "1, 0xdbd6d5a5e0ac91de2d96f48d3b0a4811dc549e671386e6854f6d8ca73e912ba4,"
        + " 0x7982f43ebd688c15a05996ac701abbf8968821a2753ec5d66f30b68971d2292d"
  })
  void load_derivesErc8517KeysAtTheKeystoresAccountLikeThePqDevnet2Spec(
      final int account, final String xmssPublicKey, final String vrfSeed) {
    final XmssSigner signer =
        erc8517Loader(TestSpecFactory.createMinimalPq(b -> b.depositChainId(DEVNET_CHAIN_ID)))
            .load(
                blsKeystorePath,
                PASSWORD,
                blsPublicKey,
                PqValidatorKeyLoaderTest::noSecretKey,
                Optional.of("m/12381/3600/" + account + "/0/0"))
            .orElseThrow();

    // The leanXMSS public key the spec lists for this account
    assertThat(signer.getPublicKey())
        .isEqualTo(XmssPublicKey.fromBytes(Bytes32.fromHexString(xmssPublicKey)));
    final VrfTree expectedVrfTree =
        VrfTree.derive(Bytes32.fromHexString(vrfSeed), VRF_DEPTH, VRF_CACHED_HEIGHT);
    final UInt64 slot = UInt64.valueOf(201);
    assertThat(VrfTree.computeRootFromProof(safeJoin(signer.computeVrfProof(slot)), slot))
        .isEqualTo(expectedVrfTree.getRoot());
    // Saved under the BLS public key, like keys derived from it
    assertThat(PqValidatorKeyLoader.derivedVrfCachePath(derivedVrfCacheDir(), blsPublicKey))
        .hasBinaryContent(expectedVrfTree.getCachedNodes().toArrayUnsafe());
    signer.delete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "m/12381/3600/1/0", "m/12381/3600/1/0/1", "m/12381/60/1/0/0"})
  void load_erc8517RejectsKeystoreWithoutAnEip2334SigningKeyPath(final String path) {
    final PqValidatorKeyLoader erc8517Loader = erc8517Loader(spec);
    final Optional<String> signingKeyPath = Optional.of(path).filter(p -> !p.isEmpty());

    assertThatThrownBy(
            () ->
                erc8517Loader.load(
                    blsKeystorePath,
                    PASSWORD,
                    blsPublicKey,
                    PqValidatorKeyLoaderTest::noSecretKey,
                    signingKeyPath))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(blsKeystorePath.toString())
        .hasMessageContaining("EIP-2334");
  }

  @Test
  void load_prefersPqKeystoreOverErc8517Keys() {
    writeKeystore(xmssPublicKey.toBytes(), VRF_TREE.getRoot(), Optional.of(blsPublicKey));
    writeVrfCache(VRF_TREE.getCachedNodes());

    final XmssSigner signer =
        erc8517Loader(spec)
            .load(
                blsKeystorePath,
                PASSWORD,
                blsPublicKey,
                PqValidatorKeyLoaderTest::noSecretKey,
                Optional.empty())
            .orElseThrow();

    assertThat(signer.getPublicKey()).isEqualTo(xmssPublicKey);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 1L << 31})
  void create_rejectsErc8517SeedOnANetworkWhoseChainIdItCantUse(final long chainId) {
    final Spec badChainSpec = TestSpecFactory.createMinimalPq(b -> b.depositChainId(chainId));

    assertThatThrownBy(() -> erc8517Loader(badChainSpec))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("DEPOSIT_CHAIN_ID")
        .hasMessageContaining(Long.toString(chainId));
  }

  @Test
  void create_acceptsAnyChainIdWithoutErc8517Seed() {
    final Spec badChainSpec = TestSpecFactory.createMinimalPq(b -> b.depositChainId(0L));

    assertThat(
            new PqValidatorKeyLoader(
                badChainSpec,
                new PqKeyLoadingConfig(
                    new LocalXmssLeafProtector(
                        SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
                    Optional.of(derivedVrfCacheDir()),
                    Optional.empty()),
                SYNC_RUNNER,
                VRF_DEPTH,
                VRF_CACHED_HEIGHT))
        .isNotNull();
  }

  @Test
  void loadErc8519_loadsTheKeysOfThePqDevnet2CheckValues() {
    final Path keystorePath =
        writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "m/5326/3600/3151908/0/0");
    final BLSPublicKey identity = XmssOnlySigner.standInPublicKey(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY);

    final XmssSigner signer =
        erc8519Loader(devnetSpec())
            .loadErc8519(
                keystorePath, Erc8519KeyStore.loadFromFile(keystorePath), PASSWORD, identity);

    assertThat(signer.getPublicKey().toBytes()).isEqualTo(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY);
    final VrfTree expectedVrfTree =
        VrfTree.derive(DEVNET_ACCOUNT_0_VRF_SEED, VRF_DEPTH, VRF_CACHED_HEIGHT);
    final UInt64 slot = UInt64.valueOf(201);
    assertThat(VrfTree.computeRootFromProof(safeJoin(signer.computeVrfProof(slot)), slot))
        .isEqualTo(expectedVrfTree.getRoot());
    // Saved under the stand-in identity, like keys derived from a BLS key are under theirs
    assertThat(PqValidatorKeyLoader.derivedVrfCachePath(erc8519CacheDir(), identity))
        .hasBinaryContent(expectedVrfTree.getCachedNodes().toArrayUnsafe());
    signer.delete();
  }

  @Test
  void loadErc8519_acceptsAKeystoreWithoutAPath() {
    final Path keystorePath = writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "");

    final XmssSigner signer =
        erc8519Loader(devnetSpec())
            .loadErc8519(
                keystorePath,
                Erc8519KeyStore.loadFromFile(keystorePath),
                PASSWORD,
                XmssOnlySigner.standInPublicKey(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY));

    assertThat(signer.getPublicKey().toBytes()).isEqualTo(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY);
    signer.delete();
  }

  @Test
  void loadErc8519_rejectsAKeystoreDeclaringAnotherPublicKey() {
    // Account 0's seed, but account 1's public key
    final Path keystorePath =
        writeErc8519Keystore(
            Bytes32.fromHexString(
                "0xdbd6d5a5e0ac91de2d96f48d3b0a4811dc549e671386e6854f6d8ca73e912ba4"),
            "m/5326/3600/3151908/0/0");

    assertThatThrownBy(() -> loadErc8519(erc8519Loader(devnetSpec()), keystorePath, PASSWORD))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(keystorePath.toString())
        .hasMessageContaining(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY.toHexString());
  }

  @Test
  void loadErc8519_rejectsABuilderKeystore() {
    final Path keystorePath =
        writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "m/5326/3600/3151908/1/0");

    assertThatThrownBy(() -> loadErc8519(erc8519Loader(devnetSpec()), keystorePath, PASSWORD))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("builder");
  }

  @Test
  void loadErc8519_rejectsAKeystoreOfAnotherNetwork() {
    final Path keystorePath =
        writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "m/5326/3600/1/0/0");

    assertThatThrownBy(() -> loadErc8519(erc8519Loader(devnetSpec()), keystorePath, PASSWORD))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("chain 1")
        .hasMessageContaining(Long.toString(DEVNET_CHAIN_ID));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // Builder role on chain 0, which ERC-8517 refuses
        "m/5326/3600/0/1/0",
        "m/5326/3600/3151908/2/0",
        "m/5326/3600/3151908/0/2147483648",
        "m/12381/3600/0/0/0",
        "m/5326/3600/3151908/0"
      })
  void loadErc8519_rejectsAPathThatIsNotAValidErc8517Path(final String path) {
    final Path keystorePath = writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, path);

    assertThatThrownBy(() -> loadErc8519(erc8519Loader(devnetSpec()), keystorePath, PASSWORD))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining(path)
        .hasMessageContaining("not a valid ERC-8517 path");
  }

  @Test
  void loadErc8519_rejectsAWrongPassword() {
    final Path keystorePath =
        writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "m/5326/3600/3151908/0/0");

    assertThatThrownBy(() -> loadErc8519(erc8519Loader(devnetSpec()), keystorePath, "wrong"))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("password");
  }

  @Test
  void loadErc8519_needsAKeyCacheDirectory() {
    final Path keystorePath =
        writeErc8519Keystore(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY, "m/5326/3600/3151908/0/0");

    assertThatThrownBy(() -> loadErc8519(loader, keystorePath, PASSWORD))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("no PQ key cache");
  }

  private XmssSigner loadErc8519(
      final PqValidatorKeyLoader erc8519Loader, final Path keystorePath, final String password) {
    return erc8519Loader.loadErc8519(
        keystorePath,
        Erc8519KeyStore.loadFromFile(keystorePath),
        password,
        XmssOnlySigner.standInPublicKey(DEVNET_ACCOUNT_0_XMSS_PUBLIC_KEY));
  }

  /** Writes an ERC-8519 keystore of the pq-devnet-2 check values' account 0 seed. */
  private Path writeErc8519Keystore(final Bytes32 declaredPubkey, final String path) {
    final Path keystorePath = tempDir.resolve("erc8519-" + declaredPubkey.toUnprefixedHexString());
    final Bytes32 accountSeed =
        Erc8517.deriveAccountSeed(
            Erc8517.mnemonicToSeed(DEVNET_MNEMONIC, ""),
            DEVNET_CHAIN_ID,
            Erc8517.ROLE_VALIDATOR,
            0);
    final Erc8519KeyStoreData keyStore =
        Erc8519KeyStore.encrypt(
            accountSeed,
            declaredPubkey,
            path,
            PASSWORD,
            new Pbkdf2Param(64, 1, Pbkdf2PseudoRandomFunction.HMAC_SHA256, Bytes32.ZERO),
            Bytes.fromHexString("0x264daa3f303d7259501c93d997d84fe6"));
    try {
      Files.writeString(keystorePath, Erc8519KeyStore.toJson(keyStore));
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
    return keystorePath;
  }

  private static Spec devnetSpec() {
    return TestSpecFactory.createMinimalPq(b -> b.depositChainId(DEVNET_CHAIN_ID));
  }

  private Path erc8519CacheDir() {
    return tempDir.resolve("pq-erc8519-cache");
  }

  private PqValidatorKeyLoader erc8519Loader(final Spec loaderSpec) {
    return new PqValidatorKeyLoader(
        loaderSpec,
        new PqKeyLoadingConfig(
            new LocalXmssLeafProtector(
                SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of(erc8519CacheDir())),
        SYNC_RUNNER,
        VRF_DEPTH,
        VRF_CACHED_HEIGHT);
  }

  private PqValidatorKeyLoader erc8517Loader(final Spec loaderSpec) {
    return new PqValidatorKeyLoader(
        loaderSpec,
        new PqKeyLoadingConfig(
            new LocalXmssLeafProtector(
                SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
            Optional.of(derivedVrfCacheDir()),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of(Erc8517Seed.fromMnemonic(DEVNET_MNEMONIC))),
        SYNC_RUNNER,
        VRF_DEPTH,
        VRF_CACHED_HEIGHT);
  }

  private PqValidatorKeyLoader derivingLoader() {
    return derivingLoader(Optional.empty());
  }

  private PqValidatorKeyLoader derivingLoader(final Optional<URI> vrfStateUrl) {
    return new PqValidatorKeyLoader(
        spec,
        new PqKeyLoadingConfig(
            new LocalXmssLeafProtector(
                SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
            Optional.of(derivedVrfCacheDir()),
            vrfStateUrl),
        SYNC_RUNNER,
        VRF_DEPTH,
        VRF_CACHED_HEIGHT);
  }

  private Path derivedVrfCacheDir() {
    return tempDir.resolve("pq-derived-vrf-cache");
  }

  private Path derivedVrfCachePath() {
    return PqValidatorKeyLoader.derivedVrfCachePath(
        derivedVrfCacheDir(), GENESIS_VALIDATOR_0_BLS_PUBLIC_KEY);
  }

  private static Bytes32 noSecretKey() {
    throw new AssertionError("The BLS secret key should not be needed");
  }

  @Test
  void readRegisteredKeys_readsTheGenesisValidatorsPqKeys() throws IOException {
    final BeaconState genesis = dataStructureUtil.randomBeaconState(4);
    final Path genesisFile = tempDir.resolve("genesis.ssz");
    Files.write(genesisFile, genesis.sszSerialize().toArrayUnsafe());

    assertThat(PqValidatorKeyLoader.readRegisteredKeys(spec, genesisFile.toString()))
        .contains(
            genesis.getValidators().stream()
                .map(ValidatorPq.class::cast)
                .map(
                    validator ->
                        new RegisteredKey(
                            XmssPublicKey.fromBytes(validator.getXmssPublicKey()),
                            validator.getVrfRoot()))
                .toList());
  }

  @Test
  void readRegisteredKeys_isEmptyForAMissingOrPrePqGenesisState() throws IOException {
    assertThat(PqValidatorKeyLoader.readRegisteredKeys(spec, tempDir.resolve("missing").toString()))
        .isEmpty();

    final Spec altair = TestSpecFactory.createMinimalAltair();
    final Path genesisFile = tempDir.resolve("altair-genesis.ssz");
    Files.write(
        genesisFile,
        new DataStructureUtil(altair).randomBeaconState(4).sszSerialize().toArrayUnsafe());
    assertThat(PqValidatorKeyLoader.readRegisteredKeys(altair, genesisFile.toString())).isEmpty();
  }

  private void writeKeystore(
      final Bytes32 declaredXmssPubkey,
      final Bytes32 declaredVrfRoot,
      final Optional<BLSPublicKey> declaredBlsKey) {
    try {
      PqKeyStore.saveToNewFile(
          PqKeyFiles.keystorePath(blsKeystorePath),
          PqKeyStore.encrypt(
              SECRETS,
              declaredXmssPubkey,
              declaredVrfRoot,
              declaredBlsKey.map(BLSPublicKey::toBytesCompressed),
              PASSWORD,
              new Pbkdf2Param(32, 2, Pbkdf2PseudoRandomFunction.HMAC_SHA256, Bytes32.ZERO),
              new Cipher(Bytes.fromHexString("264daa3f303d7259501c93d997d84fe6"))));
    } catch (final IOException e) {
      throw new RuntimeException(e);
    }
  }

  private void writeVrfCache(final Bytes nodes) {
    writeFile(PqKeyFiles.vrfCachePath(blsKeystorePath), nodes);
  }

  private static void writeFile(final Path path, final Bytes content) {
    try {
      Files.createDirectories(path.getParent());
      Files.write(path, content.toArrayUnsafe());
    } catch (final IOException e) {
      throw new RuntimeException(e);
    }
  }
}
