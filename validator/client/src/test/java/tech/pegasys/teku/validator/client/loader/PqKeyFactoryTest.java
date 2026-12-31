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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.signatures.xmss.LocalXmssLeafCounters;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafCounters;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafLimit;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;
import tech.pegasys.teku.xmss.XmssSigningKey;

/** A validator's PQ keys come from its BLS key, as the devnet's genesis derives them. */
class PqKeyFactoryTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BLSKeyPair blsKeyPair =
      new MockStartValidatorKeyPairFactory().generateKeyPairs(0, 1).getFirst();
  private final BLSPublicKey blsPublicKey = blsKeyPair.getPublicKey();
  private final PqValidatorSeeds seeds =
      PqValidatorSeeds.deriveFromBlsSecretKey(blsKeyPair.getSecretKey().toBytes());
  private final SlashingProtector slashingProtector = mock(SlashingProtector.class);

  @TempDir Path slashingProtectionDir;
  @TempDir Path cacheDir;
  @TempDir Path publishedDir;
  @TempDir Path keystoreDir;

  private static final UInt64 GENESIS_TIME = UInt64.valueOf(1_000);
  // A new network's keys load before its genesis
  private final StubTimeProvider timeProvider =
      StubTimeProvider.withTimeInSeconds(GENESIS_TIME.minus(1));
  // A node's leaf counters. A test's factories share them.
  private LocalXmssLeafCounters leafCounters;

  @BeforeEach
  void openLeafCounters() {
    leafCounters =
        new LocalXmssLeafCounters(
            SyncDataAccessor.create(slashingProtectionDir),
            slashingProtectionDir,
            new XmssLeafLimit(spec, timeProvider, () -> SafeFuture.completedFuture(GENESIS_TIME)));
  }

  @AfterEach
  void closeLeafCounters() throws IOException {
    leafCounters.close();
  }

  @Test
  void aNewKeySignsFromLeafOne() {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqValidatorKeys keys = factory(PUBLISHED_RANGES).create(blsPublicKey, seeds);

    timeProvider.advanceTimeBySeconds(1);

    assertThat(safeJoin(signAttestation(keys)).getLeafIndex()).isEqualTo(UInt64.ONE);
    assertThat(leafCounterFile(keys)).hasContent("next_leaf_index: 2");
  }

  @Test
  void aKeyThatLostItsLeafCounterSignsPastEveryLeafItCanHaveUsed() {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    timeProvider.advanceTimeBySeconds(1);

    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      final PqKeyFactory factory = factory(PUBLISHED_RANGES);
      final PqValidatorKeys keys = factory.create(blsPublicKey, seeds);
      factory.logXmssKeySummary();
      logCaptor.assertInfoLog(
          "1 of these leanXMSS keys have no leaf counter, so they are new or have lost it. They"
              + " start past every leaf they can have used by now");

      timeProvider.advanceTimeBySeconds(spec.getGenesisSpecConfig().getSecondsPerSlot());

      assertThat(safeJoin(signAttestation(keys)).getLeafIndex()).isGreaterThan(UInt64.valueOf(64));
    }
  }

  @Test
  void neverReplacesALeafCounterItCannotRead() throws Exception {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqKeyFactory factory = factory(PUBLISHED_RANGES);
    final Path counter = leafCounterFile(factory.create(blsPublicKey, seeds));
    Files.writeString(counter, "damaged");
    timeProvider.advanceTimeBySeconds(1);

    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      final PqValidatorKeys keys = factory.create(blsPublicKey, seeds);

      assertThatSafeFuture(signAttestation(keys))
          .isCompletedExceptionallyWith(IllegalArgumentException.class);
      assertThat(counter).hasContent("damaged");
      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains("Unable to read the leaf counter of XMSS key");
    }
  }

  private SafeFuture<XmssSignature> signAttestation(final PqValidatorKeys keys) {
    return keys.xmssSigner()
        .signAttestationData(
            dataStructureUtil.randomAttestationData(UInt64.ONE),
            dataStructureUtil.randomForkInfo());
  }

  private Path leafCounterFile(final PqValidatorKeys keys) {
    return slashingProtectionDir.resolve(
        keys.xmssSigner().getPublicKey().toBytes().toUnprefixedHexString() + ".xmss-leaf-counter");
  }

  @Test
  void givesKeysWhosePublicValuesGenesisRegistersAndThatSign() {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqValidatorKeys keys = factory().create(blsPublicKey, seeds);

    assertThat(keys.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT));
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT);
    assertThat(keys.vrfTree().getRoot()).isEqualTo(vrfRoot);
    assertThat(Vrf.verify(vrfRoot, UInt64.valueOf(9), keys.computeVrfProof(UInt64.valueOf(9))))
        .isTrue();

    final AttestationData data = dataStructureUtil.randomAttestationData(UInt64.ONE);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    timeProvider.advanceTimeBySeconds(1);
    final XmssSignature signature = safeJoin(keys.xmssSigner().signAttestationData(data, forkInfo));
    // Leaf 0 belongs to the key's registration
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.ONE);
    assertThat(
            XmssSignatureVerifier.LEAN_XMSS.verify(
                keys.xmssSigner().getPublicKey(),
                new SigningRootUtil(spec).signingRootForSignAttestationData(data, forkInfo),
                signature))
        .isTrue();
  }

  @Test
  void loadsTheXmssKeyFromItsCacheOnLaterStarts() throws Exception {
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Path cache = cacheFile();
    assertThat(cache).exists();

    final PqValidatorKeys second = factory().create(blsPublicKey, seeds);

    assertThat(second.xmssSigner().getPublicKey()).isEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Files.readAllBytes(cache)).hasSizeGreaterThan(36);
  }

  @Test
  void rebuildsTheXmssKeyWhenItsCacheIsOfAnotherKey() throws Exception {
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Bytes cache = Bytes.wrap(Files.readAllBytes(cacheFile()));
    // Another seed's key cannot load from this cache
    final PqValidatorSeeds otherSeeds =
        PqValidatorSeeds.deriveFromBlsSecretKey(dataStructureUtil.randomBytes32());

    final PqValidatorKeys other = factory().create(blsPublicKey, otherSeeds);

    assertThat(other.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(otherSeeds.xmssSeed(), PqKeyRanges.DEFAULT))
        .isNotEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Bytes.wrap(Files.readAllBytes(cacheFile()))).isNotEqualTo(cache);
  }

  @Test
  void buildsTheKeysOverTheConfiguredRangesAndRebuildsTheXmssKeyWhenTheyChange() throws Exception {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Bytes cache = Bytes.wrap(Files.readAllBytes(cacheFile()));
    final PqKeyRanges otherRanges =
        new PqKeyRanges(PqKeyRange.of(0, 4_095), PqKeyRange.of(5_000, 9_095));

    // The cache is of this seed but over the default leaves
    final PqValidatorKeys other = factory(otherRanges).create(blsPublicKey, seeds);

    assertThat(other.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), otherRanges))
        .isNotEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Bytes.wrap(Files.readAllBytes(cacheFile()))).isNotEqualTo(cache);
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), otherRanges);
    assertThat(other.vrfTree().getRoot()).isEqualTo(vrfRoot);
    final UInt64 vrfSlot = UInt64.valueOf(5_000);
    assertThat(Vrf.verify(vrfRoot, vrfSlot, other.computeVrfProof(vrfSlot))).isTrue();

    final AttestationData data = dataStructureUtil.randomAttestationData(UInt64.ONE);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    timeProvider.advanceTimeBySeconds(1);
    final XmssSignature signature =
        safeJoin(other.xmssSigner().signAttestationData(data, forkInfo));
    // The first of the key's leaves belongs to its registration
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.ONE);
    assertThat(
            XmssSignatureVerifier.LEAN_XMSS.verify(
                other.xmssSigner().getPublicKey(),
                new SigningRootUtil(spec).signingRootForSignAttestationData(data, forkInfo),
                signature))
        .isTrue();
  }

  @Test
  void buildsTheKeysOverTheKeystoresRangesRatherThanTheConfiguredOnes() {
    final XmssPublicKey publicKey = PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PUBLISHED_RANGES);

    // Built, then loaded from their local caches
    for (int i = 0; i < 2; i++) {
      final PqValidatorKeys keys = factory().create(blsPublicKey, seeds, keystore(0, publicKey));

      assertThat(keys.xmssSigner().getPublicKey()).isEqualTo(publicKey);
      assertThat(keys.vrfTree().getRoot())
          .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PUBLISHED_RANGES));
    }
  }

  @Test
  void savesTheVrfTreeAndLoadsItOnLaterStarts() throws Exception {
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Path cache = vrfCacheFile();
    final Bytes saved = Bytes.wrap(Files.readAllBytes(cache));
    assertThat(saved.slice(16, Vrf.NODE_SIZE)).isEqualTo(first.vrfTree().getRoot());
    Files.setLastModifiedTime(cache, OLD_TIME);

    final PqValidatorKeys second = factory().create(blsPublicKey, seeds);

    // Loaded, not derived and saved again
    assertThat(Files.getLastModifiedTime(cache)).isEqualTo(OLD_TIME);
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT);
    assertThat(second.vrfTree().getRoot()).isEqualTo(vrfRoot);
    final UInt64 slot = UInt64.valueOf(12_345);
    assertThat(second.computeVrfProof(slot)).isEqualTo(first.computeVrfProof(slot));
    assertThat(Vrf.verify(vrfRoot, slot, second.computeVrfProof(slot))).isTrue();
  }

  @Test
  void derivesTheVrfTreeAgainWhenItsCacheIsOverOtherSlots() throws Exception {
    factory().create(blsPublicKey, seeds);
    Files.setLastModifiedTime(vrfCacheFile(), OLD_TIME);
    final PqKeyRanges otherRanges = PqKeyRanges.DEFAULT.withVrfSlots(PqKeyRange.of(16, 4_111));

    final PqValidatorKeys other = factory(otherRanges).create(blsPublicKey, seeds);

    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), otherRanges);
    assertThat(other.vrfTree().getRoot()).isEqualTo(vrfRoot);
    assertThat(Vrf.verify(vrfRoot, UInt64.valueOf(16), other.computeVrfProof(UInt64.valueOf(16))))
        .isTrue();
    assertThat(Files.getLastModifiedTime(vrfCacheFile())).isNotEqualTo(OLD_TIME);
    assertThat(Bytes.wrap(Files.readAllBytes(vrfCacheFile())).slice(0, 16))
        .isEqualTo(Bytes.fromHexString("0x10000000000000000f10000000000000"));
  }

  @Test
  void derivesTheVrfTreeAgainWhenItsCacheIsOfAnotherSeed() throws Exception {
    factory().create(blsPublicKey, seeds);
    final PqValidatorSeeds otherSeeds =
        PqValidatorSeeds.deriveFromBlsSecretKey(dataStructureUtil.randomBytes32());

    final PqValidatorKeys other = factory().create(blsPublicKey, otherSeeds);

    assertThat(other.vrfTree().getRoot())
        .isEqualTo(PqDerivedKeys.vrfRoot(otherSeeds.vrfSeed(), PqKeyRanges.DEFAULT));
  }

  @Test
  void derivesTheVrfTreeAgainWhenItsCacheIsDamaged() throws Exception {
    factory().create(blsPublicKey, seeds);
    final Bytes saved = Bytes.wrap(Files.readAllBytes(vrfCacheFile()));
    final MutableBytes flipped = saved.mutableCopy();
    flipped.set(saved.size() - 1, (byte) (saved.get(saved.size() - 1) ^ 1));
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT);

    for (final Bytes damaged :
        List.of(saved.slice(0, 50), saved.slice(0, saved.size() - 1), flipped)) {
      Files.write(vrfCacheFile(), damaged.toArrayUnsafe());

      final PqValidatorKeys keys = factory().create(blsPublicKey, seeds);

      assertThat(keys.vrfTree().getRoot()).isEqualTo(vrfRoot);
      assertThat(Bytes.wrap(Files.readAllBytes(vrfCacheFile()))).isEqualTo(saved);
    }
  }

  private static final FileTime OLD_TIME = FileTime.fromMillis(1_000_000_000L);

  private Path vrfCacheFile() {
    return cacheDir.resolve(
        blsPublicKey.toBytesCompressed().toUnprefixedHexString() + PqKeyFactory.VRF_CACHE_SUFFIX);
  }

  @Test
  void loadsTheXmssKeyFromThePublishedCachesOnItsFirstStartAndLocallyAfter() throws Exception {
    final PublishedKeyFile published = publishKeyAt(1);
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.file().toUri()));
    final Optional<PqKeystore> keystore = keystore(1, published.publicKey());

    final PqValidatorKeys first =
        factory(PUBLISHED_RANGES, Optional.of(caches)).create(blsPublicKey, seeds, keystore);

    assertThat(first.xmssSigner().getPublicKey()).isEqualTo(published.publicKey());
    verify(caches)
        .load(eq(1L), any(), eq(published.publicKey()), eq(PUBLISHED_RANGES.xmssLeaves()));
    // Saved locally, as a built key is
    assertThat(Bytes.wrap(Files.readAllBytes(cacheFile())))
        .isEqualTo(Bytes.concatenate(published.publicKey().toBytes(), published.record()));

    final PqValidatorKeys second =
        factory(PUBLISHED_RANGES, Optional.of(caches)).create(blsPublicKey, seeds, keystore);

    assertThat(second.xmssSigner().getPublicKey()).isEqualTo(published.publicKey());
    verify(caches, times(1)).load(anyLong(), any(), any(), any());
  }

  @Test
  void loadsTheKeysFromTheCachesNextToTheirKeystoreBeforeAnyOther() throws Exception {
    final PublishedKeyFile published = publishKeyAt(0);
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.file().toUri()));
    Files.write(
        keystoreDir.resolve("keystore.xmsscache"),
        Bytes.concatenate(VERSION_AND_LEVEL, published.record()).toArrayUnsafe());
    try (VrfTree tree = PqDerivedKeys.deriveVrfTree(seeds.vrfSeed(), PUBLISHED_RANGES)) {
      Files.write(
          keystoreDir.resolve("keystore.vrfcache"),
          Bytes.concatenate(Bytes.of(1, 5), tree.cacheToBytes()).toArrayUnsafe());
    }

    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      final PqKeyFactory factory = factory(PqKeyRanges.DEFAULT, Optional.of(caches));
      final PqValidatorKeys keys =
          factory.create(blsPublicKey, seeds, keystore(0, published.publicKey()));

      assertThat(keys.xmssSigner().getPublicKey()).isEqualTo(published.publicKey());
      assertThat(keys.vrfTree().getRoot())
          .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PUBLISHED_RANGES));
      factory.logXmssKeySummary();
      logCaptor.assertInfoLog(
          "leanXMSS keys loaded so far: 1 from the caches next to their keystores, 0 from the local"
              + " cache, 0 from the published caches, 0 built from their seeds");
    }
    verify(caches, never()).load(anyLong(), any(), any(), any());
    // Not saved a second time
    assertThat(cacheFile()).doesNotExist();
    assertThat(vrfCacheFile()).doesNotExist();
  }

  @Test
  void buildsTheXmssKeyWhenThePublishedCacheIsNotOfIt() throws Exception {
    // The key is at account 1, but the keystore names account 0
    final PublishedKeyFile published = publishKeyAt(1);
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.file().toUri()));

    final PqValidatorKeys keys =
        factory(PUBLISHED_RANGES, Optional.of(caches))
            .create(blsPublicKey, seeds, keystore(0, published.publicKey()));

    verify(caches).load(eq(0L), any(), any(), any());
    assertThat(keys.xmssSigner().getPublicKey())
        .isEqualTo(published.publicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PUBLISHED_RANGES));
    assertThat(cacheFile()).exists();
  }

  @Test
  void ignoresThePublishedCachesForAKeyWithoutAnAccount() throws Exception {
    final PublishedKeyFile published = publishKeyAt(0);
    final PublishedXmssCaches caches = spy(new PublishedXmssCaches(published.file().toUri()));

    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      final PqKeyFactory factory = factory(PUBLISHED_RANGES, Optional.of(caches));
      final PqValidatorKeys keys = factory.create(blsPublicKey, seeds);
      factory.create(dataStructureUtil.randomPublicKey(), seeds);

      verify(caches, never()).load(anyLong(), any(), any(), any());
      assertThat(keys.xmssSigner().getPublicKey()).isEqualTo(published.publicKey());
      // Once, not for each of the node's keys
      assertThat(logCaptor.getWarnLogs())
          .singleElement()
          .asString()
          .contains(blsPublicKey.toString(), "has no keystore account");
    }
  }

  @Test
  void logsWhereTheXmssKeysCameFrom() throws Exception {
    final PublishedKeyFile published = publishKeyAt(0);
    final PqKeyFactory factory =
        factory(PUBLISHED_RANGES, Optional.of(new PublishedXmssCaches(published.file().toUri())));
    // From the published caches, then the local cache twice, then built as it has no account
    for (int i = 0; i < 3; i++) {
      factory.create(blsPublicKey, seeds, keystore(0, published.publicKey()));
    }
    factory.create(dataStructureUtil.randomPublicKey(), seeds);

    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      factory.logXmssKeySummary();

      logCaptor.assertInfoLog(
          "leanXMSS keys loaded so far: 0 from the caches next to their keystores, 2 from the local"
              + " cache, 1 from the published caches, 1 built from their seeds");
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
  }

  @Test
  void doesNotWarnOfAKeyWithoutAnAccountWhenThereAreNoPublishedCaches() {
    try (LogCaptor logCaptor = LogCaptor.forClass(PqKeyFactory.class)) {
      factory(PUBLISHED_RANGES, Optional.empty()).create(blsPublicKey, seeds);

      assertThat(logCaptor.getWarnLogs()).isEmpty();
    }
  }

  @Test
  void buildsOneKeyAtATimeWhenKeysLoadInParallel() throws Exception {
    final int keyCount = 4;
    final AtomicInteger building = new AtomicInteger();
    final AtomicInteger mostAtOnce = new AtomicInteger();
    final PqKeyFactory factory =
        new PqKeyFactory(
            spec,
            slashingProtector,
            mock(XmssLeafCounters.class),
            cacheDir,
            SYNC_RUNNER,
            Optional.empty(),
            PUBLISHED_RANGES,
            (xmssSeed, ranges) -> {
              mostAtOnce.accumulateAndGet(building.incrementAndGet(), Math::max);
              try {
                Thread.sleep(50);
                return PqDerivedKeys.buildXmssKey(xmssSeed, ranges);
              } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
              } finally {
                building.decrementAndGet();
              }
            });
    final List<BLSKeyPair> keyPairs =
        new MockStartValidatorKeyPairFactory().generateKeyPairs(0, keyCount);

    try (ExecutorService executor = Executors.newFixedThreadPool(keyCount)) {
      final List<Future<XmssPublicKey>> publicKeys = new ArrayList<>();
      for (final BLSKeyPair keyPair : keyPairs) {
        publicKeys.add(
            executor.submit(
                () ->
                    factory
                        .create(keyPair.getPublicKey(), seedsOf(keyPair))
                        .xmssSigner()
                        .getPublicKey()));
      }
      for (int i = 0; i < keyCount; i++) {
        assertThat(publicKeys.get(i).get(30, TimeUnit.SECONDS))
            .isEqualTo(
                PqDerivedKeys.xmssPublicKey(seedsOf(keyPairs.get(i)).xmssSeed(), PUBLISHED_RANGES));
      }
    }

    assertThat(mostAtOnce).hasValue(1);
  }

  // Few leaves, so the keys are quick to build
  private static final PqKeyRanges PUBLISHED_RANGES =
      new PqKeyRanges(PqKeyRange.of(0, 2047), PqKeyRange.of(0, 1023));

  private static PqValidatorSeeds seedsOf(final BLSKeyPair keyPair) {
    return PqValidatorSeeds.deriveFromBlsSecretKey(keyPair.getSecretKey().toBytes());
  }

  private Optional<PqKeystore> keystore(final long account, final XmssPublicKey publicKey) {
    return Optional.of(
        new PqKeystore(
            keystoreDir.resolve("keystore.json"),
            publicKey,
            PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PUBLISHED_RANGES),
            PUBLISHED_RANGES,
            Optional.of(account)));
  }

  // What ERC-8519 puts before the library's leanXMSS cache
  private static final Bytes VERSION_AND_LEVEL = Bytes.of(1, 13);

  private record PublishedKeyFile(Path file, XmssPublicKey publicKey, Bytes record) {}

  /** A published caches file with this validator's key at {@code account}, another's before it. */
  private PublishedKeyFile publishKeyAt(final int account) throws Exception {
    final List<Bytes> records = new ArrayList<>();
    for (int i = 0; i < account; i++) {
      try (XmssSigningKey other =
          PqDerivedKeys.buildXmssKey(dataStructureUtil.randomBytes32(), PUBLISHED_RANGES)) {
        records.add(Bytes.concatenate(VERSION_AND_LEVEL, other.cacheToBytes()));
      }
    }
    final XmssPublicKey publicKey;
    final Bytes record;
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(seeds.xmssSeed(), PUBLISHED_RANGES)) {
      publicKey = key.getPublicKey();
      record = key.cacheToBytes();
    }
    records.add(Bytes.concatenate(VERSION_AND_LEVEL, record));
    final Path file = publishedDir.resolve("keys.xmss");
    Files.write(file, Bytes.concatenate(records).toArrayUnsafe());
    return new PublishedKeyFile(file, publicKey, record);
  }

  private PqKeyFactory factory() {
    return factory(PqKeyRanges.DEFAULT);
  }

  private PqKeyFactory factory(
      final PqKeyRanges ranges, final Optional<PublishedXmssCaches> publishedCaches) {
    return new PqKeyFactory(
        spec,
        slashingProtector,
        leafCounters,
        cacheDir,
        SYNC_RUNNER,
        publishedCaches,
        ranges,
        PqDerivedKeys::buildXmssKey);
  }

  private PqKeyFactory factory(final PqKeyRanges ranges) {
    return new PqKeyFactory(spec, slashingProtector, leafCounters, cacheDir, SYNC_RUNNER, ranges);
  }

  private Path cacheFile() {
    return cacheDir.resolve(
        blsPublicKey.toBytesCompressed().toUnprefixedHexString() + PqKeyFactory.XMSS_CACHE_SUFFIX);
  }
}
