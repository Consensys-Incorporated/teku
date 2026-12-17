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
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/** Saving a signing key's tree and loading the key from it. */
class XmssSigningKeyCacheTest {

  private static final XmssSecretKey SECRET_KEY =
      XmssSecretKey.fromBytes(Bytes32.fromHexString("0x" + "07".repeat(32)));
  private static final Bytes MESSAGE =
      Bytes.fromHexString("0x" + "ab".repeat(XmssConstants.MESSAGE_SIZE));
  private static final UInt64 FIRST_LEAF = UInt64.valueOf(1000);
  private static final UInt64 LAST_LEAF = UInt64.valueOf(1999);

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
  void cacheOnlyLoadsForItsPublicKeyAndSeed() {
    final XmssPublicKey otherPublicKey = XmssPublicKey.fromBytes(publicKey.toBytes().not());
    assertThat(Xmss.loadSigningKey(SECRET_KEY, otherPublicKey, cache)).isEmpty();

    final XmssSecretKey otherSecretKey = XmssSecretKey.fromBytes(SECRET_KEY.toBytes().not());
    assertThat(Xmss.loadSigningKey(otherSecretKey, publicKey, cache)).isEmpty();
  }

  @Test
  void cacheOfAnotherRangeDoesNotLoad() {
    try (XmssSigningKey other = Xmss.loadSigningKey(SECRET_KEY, FIRST_LEAF, LAST_LEAF.plus(1))) {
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
    final List<List<Long>> ranges =
        List.of(
            List.of(0L, 0L),
            List.of(0L, bottomTree - 1),
            List.of(0L, bottomTree),
            List.of(bottomTree - 1, bottomTree),
            List.of(5L, 3000L),
            List.of(bottomTree, 4 * bottomTree - 1),
            List.of(1000L, 1999L),
            List.of(0L, 65535L),
            List.of(0xFFFFFFFFL - 10, 0xFFFFFFFFL));
    for (final List<Long> range : ranges) {
      final UInt64 first = UInt64.valueOf(range.get(0));
      final UInt64 last = UInt64.valueOf(range.get(1));
      try (XmssSigningKey key = Xmss.loadSigningKey(SECRET_KEY, first, last)) {
        assertThat(XmssSigningKey.cacheSize(first, last))
            .describedAs("leaves %s:%s", first, last)
            .isEqualTo(key.cacheToBytes().size());
      }
    }
    // The 2^20 leaves of orb-devnet-0's keys, whose caches its devnet publishes (not built here)
    assertThat(XmssSigningKey.cacheSize(UInt64.ZERO, UInt64.valueOf((1L << 20) - 1)))
        .isEqualTo(20_488);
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
