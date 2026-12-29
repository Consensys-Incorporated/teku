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

package tech.pegasys.teku.spec.signatures.xmss;

import java.io.IOException;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Hands out each leaf of an XMSS key once, across restarts and crashes (PQ validator.md, Protection
 * best practices): two different messages signed at one leaf let anyone forge signatures there.
 */
public interface XmssLeafCounters {

  /**
   * Notes that {@code publicKey} is now loaded here, so that every leaf used elsewhere was used by
   * now, and checks its record. It must be called before the key signs.
   *
   * @return whether the key has a record. Without one, it starts past every leaf it can have used
   * @throws IOException if the record cannot be read
   */
  boolean openCounter(XmssPublicKey publicKey) throws IOException;

  /**
   * Takes the next unused leaf of {@code publicKey}, whose signing key holds the leaves {@code
   * firstLeafIndex} to {@code lastLeafIndex}, and records it as used before completing.
   *
   * <p>Fails, and hands out no leaf, if the record cannot be read or written, or with {@link
   * XmssLeavesUsedUpException} once the key's leaves are used up.
   */
  SafeFuture<UInt64> takeNextLeaf(
      XmssPublicKey publicKey, UInt64 firstLeafIndex, UInt64 lastLeafIndex);
}
