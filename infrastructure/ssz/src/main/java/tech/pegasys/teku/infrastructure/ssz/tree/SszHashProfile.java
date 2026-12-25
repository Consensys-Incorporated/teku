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

package tech.pegasys.teku.infrastructure.ssz.tree;

import tech.pegasys.teku.infrastructure.crypto.MerkleHashFunction;
import tech.pegasys.teku.infrastructure.crypto.MerkleHasher;

/**
 * The hash function SSZ merkleizes with, chosen once per JVM by the {@code teku.ssz.hash} system
 * property ({@code sha256}, the default, or {@code keccak384}).
 *
 * <p>The chunk size is the hash function's digest size. A basic type packs {@code floor(chunk bits
 * / element bits)} elements into each chunk, and the rest of the chunk is zero. With SHA-256 every
 * basic type divides the 256-bit chunk, so this is the SSZ specification's packing. With a chunk
 * that a basic type does not divide, such as a 256-bit element in a 384-bit chunk, no element spans
 * two chunks: an experimental rule, not the SSZ specification's.
 */
public final class SszHashProfile {

  /** The system property that chooses the hash function. */
  public static final String PROPERTY = "teku.ssz.hash";

  private static final MerkleHashFunction FUNCTION =
      MerkleHashFunction.fromName(System.getProperty(PROPERTY, "sha256"));

  /** Bytes in one chunk: the digest size. */
  public static final int CHUNK_SIZE = FUNCTION.getDigestSize();

  /** Bits in one chunk. */
  public static final int CHUNK_BITS = CHUNK_SIZE * 8;

  private SszHashProfile() {}

  /** Returns the hash function in use. */
  public static MerkleHashFunction function() {
    return FUNCTION;
  }

  /** Returns a hasher bound to this thread's digest. */
  public static MerkleHasher hasher() {
    return FUNCTION.hasher();
  }

  /**
   * Returns how many elements of a basic type of the given bit size one chunk holds.
   *
   * @param elementBits the element size in bits, at most {@link #CHUNK_BITS}
   * @return the elements per chunk
   */
  public static int elementsPerChunk(final int elementBits) {
    return CHUNK_BITS / elementBits;
  }

  /**
   * Returns how many SSZ bytes of a packed basic type one chunk holds: {@link #CHUNK_SIZE} for
   * types of under 8 bits, otherwise the bytes of {@link #elementsPerChunk(int)} elements.
   *
   * @param elementBits the element size in bits, at most {@link #CHUNK_BITS}
   * @return the SSZ bytes per chunk
   */
  public static int bytesPerChunk(final int elementBits) {
    return elementBits < 8 ? CHUNK_SIZE : elementsPerChunk(elementBits) * elementBits / 8;
  }
}
