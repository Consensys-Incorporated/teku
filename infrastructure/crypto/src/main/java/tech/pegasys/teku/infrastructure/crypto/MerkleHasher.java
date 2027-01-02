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
import org.apache.tuweni.bytes.Bytes;

/** Hashes pairs of SSZ roots with one {@link MerkleHashFunction}, reusing a thread's digest. */
public class MerkleHasher {
  private final MessageDigest messageDigest;
  private final int digestSize;

  MerkleHasher(final MessageDigest messageDigest, final int digestSize) {
    this.messageDigest = messageDigest;
    this.digestSize = digestSize;
  }

  /** Returns the digest size in bytes. */
  public int getDigestSize() {
    return digestSize;
  }

  public byte[] digest(final byte[] a, final byte[] b) {
    messageDigest.update(a);
    messageDigest.update(b);
    return messageDigest.digest();
  }

  public byte[] digest(final Bytes a, final Bytes b) {
    a.update(messageDigest);
    b.update(messageDigest);
    return messageDigest.digest();
  }

  public Bytes wrappedDigest(final Bytes a, final Bytes b) {
    return Bytes.wrap(digest(a, b));
  }
}
