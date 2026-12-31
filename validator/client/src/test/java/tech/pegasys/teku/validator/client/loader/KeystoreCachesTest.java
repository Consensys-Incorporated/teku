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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.keystore.pq.Erc8517;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/** ERC-8519's test cases for the caches of its pruned validator, whose account seed is 0x11... */
class KeystoreCachesTest {

  private static final PqValidatorSeeds SEEDS = Erc8517.validatorSeeds(Bytes32.repeat((byte) 0x11));
  private static final XmssPublicKey PUBLIC_KEY =
      XmssPublicKey.fromHexString(
          "0xe286c0b665d14c236e86e5bb44eecb2d059c40fb31264802dba2ecbe51cb73385e36bc95a8d91b54");
  private static final Bytes VRF_ROOT =
      Bytes.fromHexString(
          "0x365fafdde7525be731d78ac0bfdafb8cb593515d31a6052319eda46c5613efdb41fd9cb5c8cf4654");
  private static final Bytes XMSS_CACHE =
      Bytes.fromHexString("0x010d0000000003000000de475bc0e98c313618e30e17cb34f32e5701ae3e");
  private static final Bytes VRF_CACHE =
      Bytes.fromHexString(
          "0x010200000000070000001260209ae35a612583aae5a9c8e70c6b928980ccab93c138cc6250df03b00d54f36f5e877f89ddc69c022e58f5ea471f40b8419894546f44f43ff52a889a27db4ed738c88643c3ff125b3fbd5aa4bab5");

  private final KeystoreCaches caches = new KeystoreCaches();
  @TempDir Path directory;
  private PqKeystore keystore;

  @BeforeEach
  void setUp() {
    keystore = keystore(2, 3);
  }

  @Test
  void loadsTheErcsCaches() throws IOException {
    Files.write(directory.resolve("0xe286.xmsscache"), XMSS_CACHE.toArrayUnsafe());
    Files.write(directory.resolve("0xe286.vrfcache"), VRF_CACHE.toArrayUnsafe());

    try (XmssSigningKey key = caches.loadXmssKey(keystore, SEEDS.xmssSeed()).orElseThrow();
        VrfTree tree = caches.loadVrfTree(keystore, SEEDS.vrfSeed()).orElseThrow()) {
      assertThat(key.getPublicKey()).isEqualTo(PUBLIC_KEY);
      assertThat(key.getLastLeafIndex()).isEqualTo(UInt64.valueOf(3));
      final Bytes message = Bytes.repeat((byte) 1, 40);
      assertThat(Xmss.verify(PUBLIC_KEY, message, key.sign(UInt64.valueOf(3), message))).isTrue();
      final UInt64 slot = UInt64.valueOf(7);
      assertThat(Vrf.verify(VRF_ROOT, slot, tree.computeProof(slot))).isTrue();
    }
  }

  @Test
  void loadsNothingWithoutCaches() {
    try (LogCaptor logCaptor = LogCaptor.forClass(KeystoreCaches.class)) {
      assertThat(caches.loadXmssKey(keystore, SEEDS.xmssSeed())).isEmpty();
      assertThat(caches.loadVrfTree(keystore, SEEDS.vrfSeed())).isEmpty();
      assertThat(logCaptor.getWarnLogs()).isEmpty();
    }
  }

  static Stream<Arguments> refusedXmssCaches() {
    return Stream.of(
        Arguments.of(with(XMSS_CACHE, 0, 2), "its version is 2, not 1"),
        Arguments.of(with(XMSS_CACHE, 1, 10), "its level is 10, not 13"),
        // The ERC's changes to the endpoints
        Arguments.of(with(XMSS_CACHE, 2, 1), "it is over 1:3, not 0:3"),
        Arguments.of(with(XMSS_CACHE, 6, 7), "it is over 0:7, not 0:3"),
        Arguments.of(with(XMSS_CACHE, 29, 0), "it is not of the keystore's key"),
        Arguments.of(XMSS_CACHE.slice(0, 29), "its size is 29 bytes, not 30"));
  }

  @ParameterizedTest
  @MethodSource("refusedXmssCaches")
  void refusesOtherXmssCaches(final Bytes cache, final String reason) throws IOException {
    final Path file = directory.resolve("0xe286.xmsscache");
    Files.write(file, cache.toArrayUnsafe());

    try (LogCaptor logCaptor = LogCaptor.forClass(KeystoreCaches.class)) {
      assertThat(caches.loadXmssKey(keystore, SEEDS.xmssSeed())).isEmpty();
      assertThat(caches.loadXmssKey(keystore, SEEDS.xmssSeed())).isEmpty();
      // Once, not for each key
      assertThat(logCaptor.getWarnLogs())
          .containsExactly(
              "Ignoring the key cache "
                  + file
                  + ": "
                  + reason
                  + ". Other such caches are logged at debug");
    }
  }

  static Stream<Arguments> refusedVrfCaches() {
    return Stream.of(
        Arguments.of(with(VRF_CACHE, 2, 1), "it is over 1:7, not 0:7"),
        // The ERC's cache of two level 1 nodes over the slots 0 to 3
        Arguments.of(with(with(VRF_CACHE, 1, 1), 6, 3), "its level is 1, not 2"),
        Arguments.of(with(VRF_CACHE, 10, 0), "it is not of the keystore's key"));
  }

  @ParameterizedTest
  @MethodSource("refusedVrfCaches")
  void refusesOtherVrfCaches(final Bytes cache, final String reason) throws IOException {
    Files.write(directory.resolve("0xe286.vrfcache"), cache.toArrayUnsafe());

    try (LogCaptor logCaptor = LogCaptor.forClass(KeystoreCaches.class)) {
      assertThat(caches.loadVrfTree(keystore, SEEDS.vrfSeed())).isEmpty();
      assertThat(logCaptor.getWarnLogs()).singleElement().asString().contains(reason);
    }
  }

  @Test
  void refusesAVrfCacheThatOnlyHasTheRootOfTheKeystoresSlots() throws IOException {
    // The ERC's cache of one level 4 node, which is the root of the slots 0 to 7, for a keystore
    // that says 0 to 15. Its size and header fit a tree of log lifetime 4 at level 4 only.
    Files.write(
        directory.resolve("0xe286.vrfcache"),
        Bytes.fromHexString(
                "0x0104000000000f000000f76ed4d9658b0b2b6754beca9c7cd7bd9abf1a21a1743672a91e192631dc67dc784a8648280d9689")
            .toArrayUnsafe());

    assertThat(caches.loadVrfTree(keystore(2, 4), SEEDS.vrfSeed())).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2, 3, 10, 13, 14, 16})
  void hasTheFormatOfTheLibrarysCaches(final int logLifetime) {
    final PqKeyRange range = PqKeyRange.ofLogLifetime(logLifetime);
    final PqKeyRanges ranges = new PqKeyRanges(range, range);
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(SEEDS.xmssSeed(), ranges);
        VrfTree tree = PqDerivedKeys.deriveVrfTree(SEEDS.vrfSeed(), ranges)) {
      assertThat(Erc8519CacheFormat.xmss(range).libraryCacheSize())
          .isEqualTo(key.cacheToBytes().size());
      assertThat(Erc8519CacheFormat.vrf(range).libraryCacheSize())
          .isEqualTo(tree.cacheToBytes().size());
    }
  }

  @Test
  void hasTheSizesOfTheErcsFullCaches() {
    final PqKeyRange full = PqKeyRange.ofLogLifetime(32);
    assertThat(Erc8519CacheFormat.xmss(full).size()).isEqualTo(10_485_770);
    assertThat(Erc8519CacheFormat.xmss(full).level()).isEqualTo(13);
    assertThat(Erc8519CacheFormat.vrf(full).size()).isEqualTo(2_621_450);
    assertThat(Erc8519CacheFormat.vrf(full).level()).isEqualTo(16);
    // The ERC's cache of slot 0 only
    assertThat(Erc8519CacheFormat.vrf(PqKeyRange.ofLogLifetime(0)).size()).isEqualTo(50);
  }

  private PqKeystore keystore(final int xmssLogLifetime, final int vrfLogLifetime) {
    return new PqKeystore(
        directory.resolve("0xe286.json"),
        PUBLIC_KEY,
        VRF_ROOT,
        new PqKeyRanges(
            PqKeyRange.ofLogLifetime(xmssLogLifetime), PqKeyRange.ofLogLifetime(vrfLogLifetime)),
        Optional.empty());
  }

  private static Bytes with(final Bytes bytes, final int index, final int value) {
    final MutableBytes changed = bytes.mutableCopy();
    changed.set(index, (byte) value);
    return changed;
  }
}
