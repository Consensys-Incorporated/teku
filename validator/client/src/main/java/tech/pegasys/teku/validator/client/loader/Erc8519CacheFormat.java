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

import static com.google.common.base.Preconditions.checkArgument;

import java.nio.ByteOrder;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * ERC-8519's cache of a leanXMSS key or a VRF tree over {@code range}: a version byte, the level of
 * the tree whose nodes it holds, the range's first and last leaves or slots, each a little-endian
 * uint32, then the nodes. All but the first two bytes are eth-xmss-vrf's own cache, which is of one
 * level only: 13 for a leanXMSS key, and half the log lifetime, rounded up, for a VRF tree. The ERC
 * has every tool write these levels by default.
 */
record Erc8519CacheFormat(int level, int libraryCacheSize, PqKeyRange range) {

  private static final int VERSION = 1;
  // The version and the level
  private static final int PREFIX_SIZE = 2;

  static Erc8519CacheFormat xmss(final PqKeyRange leaves) {
    return new Erc8519CacheFormat(
        XmssSigningKey.CACHE_LEVEL,
        XmssSigningKey.cacheSize(leaves.first(), leaves.last()),
        leaves);
  }

  static Erc8519CacheFormat vrf(final PqKeyRange slots) {
    final int logLifetime = Long.numberOfTrailingZeros(slots.last().longValue() + 1);
    final int level = (logLifetime + 1) / 2;
    return new Erc8519CacheFormat(
        level, 2 * Integer.BYTES + (Vrf.NODE_SIZE << (logLifetime - level)), slots);
  }

  int size() {
    return PREFIX_SIZE + libraryCacheSize;
  }

  /**
   * The library's cache in {@code cache}, which hasn't been checked against any key.
   *
   * @throws IllegalArgumentException if {@code cache} is not of this format
   */
  Bytes toLibraryCache(final Bytes cache) {
    checkArgument(cache.size() == size(), "its size is %s bytes, not %s", cache.size(), size());
    checkArgument(cache.get(0) == VERSION, "its version is %s, not %s", cache.get(0), VERSION);
    checkArgument(cache.get(1) == level, "its level is %s, not %s", cache.get(1), level);
    final PqKeyRange cacheRange =
        PqKeyRange.of(
            readUint32(cache, PREFIX_SIZE), readUint32(cache, PREFIX_SIZE + Integer.BYTES));
    checkArgument(cacheRange.equals(range), "it is over %s, not %s", cacheRange, range);
    return cache.slice(PREFIX_SIZE);
  }

  private static long readUint32(final Bytes bytes, final int index) {
    return Integer.toUnsignedLong(bytes.getInt(index, ByteOrder.LITTLE_ENDIAN));
  }
}
