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

package tech.pegasys.teku.infrastructure.crypto;

import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * A hash function for SSZ merkleization. Its digest size is the SSZ chunk size: a leaf holds one
 * chunk, and a branch hashes its two children's roots into one.
 */
public enum MerkleHashFunction {
  SHA256(32, MessageDigestFactory::createSha256),
  KECCAK384(48, MessageDigestFactory::createKeccak384);

  private final int digestSize;
  private final ThreadLocal<MessageDigest> messageDigest;

  MerkleHashFunction(final int digestSize, final Supplier<MessageDigest> factory) {
    this.digestSize = digestSize;
    this.messageDigest = ThreadLocal.withInitial(factory);
  }

  /** Returns the digest size in bytes, which is also the SSZ chunk size. */
  public int getDigestSize() {
    return digestSize;
  }

  /** Returns a hasher bound to this thread's digest, for hashing many nodes in a loop. */
  public MerkleHasher hasher() {
    return new MerkleHasher(messageDigest.get(), digestSize);
  }

  /**
   * Parses a hash function name, case-insensitively.
   *
   * @param name {@code sha256} or {@code keccak384}
   * @return the hash function
   */
  public static MerkleHashFunction fromName(final String name) {
    return valueOf(name.trim().toUpperCase(Locale.ROOT));
  }
}
