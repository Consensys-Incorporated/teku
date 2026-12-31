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

package tech.pegasys.teku.xmss;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/** Saving a signing key's tree and loading the key from it. */
class XmssSigningKeyCacheTest {

  private static final XmssSecretKey SECRET_KEY =
      XmssSecretKey.fromBytes(Bytes32.fromHexString("0x" + "07".repeat(32)));
  private static final Bytes MESSAGE =
      Bytes.fromHexString("0x" + "ab".repeat(XmssConstants.MESSAGE_SIZE));
  private static final UInt64 FIRST_LEAF = UInt64.ZERO;
  private static final UInt64 LAST_LEAF =
      UInt64.valueOf(2 * XmssSigningKey.CACHE_BOTTOM_TREE_LEAVES - 1);

  private static XmssSigningKey builtKey;
  private static XmssPublicKey publicKey;
  private static Bytes cache;

  @BeforeAll
  static void buildKey() {
    builtKey = Xmss.loadSigningKey(SECRET_KEY, FIRST_LEAF, LAST_LEAF);
    publicKey = builtKey.getPublicKey();
    cache = builtKey.cacheToBytes();
  }

  @AfterAll
  static void closeKey() {
    builtKey.close();
  }

  @Test
  void keyLoadedFromItsCacheSignsAsTheBuiltKey() {
    try (XmssSigningKey loaded = Xmss.loadSigningKey(SECRET_KEY, publicKey, cache).orElseThrow()) {
      assertThat(loaded.getPublicKey()).isEqualTo(publicKey);
      assertThat(loaded.getFirstLeafIndex()).isEqualTo(FIRST_LEAF);
      assertThat(loaded.getLastLeafIndex()).isEqualTo(LAST_LEAF);
      for (final UInt64 leaf : List.of(FIRST_LEAF, FIRST_LEAF.plus(500), LAST_LEAF)) {
        final XmssSignature signature = loaded.sign(leaf, MESSAGE);
        assertThat(signature).isEqualTo(builtKey.sign(leaf, MESSAGE));
        assertThat(Xmss.verify(publicKey, MESSAGE, signature)).isTrue();
      }
      assertThat(loaded.cacheToBytes()).isEqualTo(cache);
    }
  }

  @Test
  void refusesTheSmallerBottomTreesOfEarlierCaches() {
    // Made with lean-pq 0.25.0, over the roots of bottom trees of 2^10 leaves. The key itself is
    // the same.
    final XmssPublicKey leanVmPublicKey =
        XmssPublicKey.fromHexString(
            "591957a7f64ae94411299c4a8272945053909c48b4a188539d81f604217242a5f2416fa021487790");
    final Bytes leanVmCache =
        Bytes.fromHexString(
            "00000000ff070000ebcdaa8a4acb3a0bdf7095ecbc98c3ebf46b6361df2d1e2800870f3f5cd1c8eae3ac0bc72a4c5cd3");

    assertThat(Xmss.loadSigningKey(SECRET_KEY, leanVmPublicKey, leanVmCache)).isEmpty();
    try (XmssSigningKey key = Xmss.loadSigningKey(SECRET_KEY, FIRST_LEAF, UInt64.valueOf(2047))) {
      assertThat(key.getPublicKey()).isEqualTo(leanVmPublicKey);
      assertThat(Hash.sha256(key.sign(UInt64.valueOf(1500), MESSAGE).toBytes()))
          .isEqualTo(
              Bytes32.fromHexString(
                  "129f4bfd9a75a2dfbbe5c90248d75e8be626d89ff2e9eb4f3bfb29e4841b4a27"));
    }
  }

  @Test
  void cacheOnlyLoadsForItsPublicKeyAndSeed() {
    final XmssPublicKey otherPublicKey = XmssPublicKey.fromBytes(publicKey.toBytes().not());
    assertThat(Xmss.loadSigningKey(SECRET_KEY, otherPublicKey, cache)).isEmpty();

    final XmssSecretKey otherSecretKey = XmssSecretKey.fromBytes(SECRET_KEY.toBytes().not());
    assertThat(Xmss.loadSigningKey(otherSecretKey, publicKey, cache)).isEmpty();
  }

  @Test
  void cacheOfAnotherRangeDoesNotLoad() {
    try (XmssSigningKey other =
        Xmss.loadSigningKey(SECRET_KEY, FIRST_LEAF, LAST_LEAF.plus(LAST_LEAF).plus(1))) {
      assertThat(Xmss.loadSigningKey(SECRET_KEY, publicKey, other.cacheToBytes())).isEmpty();
    }
  }

  @Test
  void tamperedCachesDoNotLoad() {
    for (int i = 0; i < cache.size(); i++) {
      final MutableBytes tampered = cache.mutableCopy();
      tampered.set(i, (byte) (tampered.get(i) ^ 1));
      assertThat(Xmss.loadSigningKey(SECRET_KEY, publicKey, tampered))
          .describedAs("byte %s flipped", i)
          .isEmpty();
    }
  }

  @Test
  void cacheSizeIsTheSizeOfTheCache() {
    final long bottomTree = XmssSigningKey.CACHE_BOTTOM_TREE_LEAVES;
    for (final long leaves :
        List.of(1L, 2L, bottomTree / 2, bottomTree, 2 * bottomTree, 4 * bottomTree, 65536L)) {
      final UInt64 last = UInt64.valueOf(leaves - 1);
      try (XmssSigningKey key = Xmss.loadSigningKey(SECRET_KEY, UInt64.ZERO, last)) {
        assertThat(XmssSigningKey.cacheSize(UInt64.ZERO, last))
            .describedAs("%s leaves", leaves)
            .isEqualTo(key.cacheToBytes().size());
      }
    }
    // The 2^20 leaves of an orb-devnet's keys, whose caches the devnet publishes (not built here)
    assertThat(XmssSigningKey.cacheSize(UInt64.ZERO, UInt64.valueOf((1L << 20) - 1)))
        .isEqualTo(2_568);
  }

  @Test
  void malformedCachesDoNotLoad() {
    final List<Bytes> malformed =
        List.of(
            Bytes.EMPTY,
            cache.slice(0, cache.size() - 1),
            Bytes.concatenate(cache, Bytes.of(0)),
            Bytes.wrap(new byte[cache.size()]),
            Bytes.fromHexString("0x" + "ff".repeat(cache.size())));
    for (final Bytes bytes : malformed) {
      assertThat(Xmss.loadSigningKey(SECRET_KEY, publicKey, bytes)).isEmpty();
    }
  }
}
