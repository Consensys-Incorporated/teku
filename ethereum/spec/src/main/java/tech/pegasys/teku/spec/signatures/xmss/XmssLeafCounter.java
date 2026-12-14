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

import static com.google.common.base.Preconditions.checkArgument;
import static java.nio.charset.StandardCharsets.UTF_8;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssConstants;

/**
 * XMSSLeafCounter (PQ validator.md): the next unused leaf of an XMSS key. Leaves are taken in
 * order, so every leaf below the counter counts as used.
 */
public record XmssLeafCounter(UInt64 nextLeafIndex) {

  /** XMSS_KEY_LEAVES: the leaves of a full key. */
  public static final UInt64 XMSS_KEY_LEAVES = XmssConstants.MAX_LEAF_INDEX.plus(1);

  /**
   * The counter of a key that has signed nothing but its EIP-8483 registration, whose proof of
   * possession takes leaf 0.
   */
  public static final XmssLeafCounter REGISTERED_KEY = new XmssLeafCounter(UInt64.ONE);

  private static final String FIELD = "next_leaf_index: ";

  /**
   * get_next_xmss_leaf_index: the leaf to sign at, and the counter past it.
   *
   * @throws XmssLeavesUsedUpException once every leaf of the key is used: the validator must rotate
   *     its key
   */
  public NextLeaf next() {
    if (nextLeafIndex.isGreaterThanOrEqualTo(XMSS_KEY_LEAVES)) {
      throw new XmssLeavesUsedUpException(
          "Every leaf of the XMSS key is used: the validator must rotate its key");
    }
    return new NextLeaf(nextLeafIndex, new XmssLeafCounter(nextLeafIndex.plus(1)));
  }

  /**
   * This counter, moved up to {@code leafIndex} if it is below it, such as to the first leaf of a
   * pruned key. Skipping leaves never signs one twice.
   */
  public XmssLeafCounter atLeast(final UInt64 leafIndex) {
    return nextLeafIndex.isLessThan(leafIndex) ? new XmssLeafCounter(leafIndex) : this;
  }

  public Bytes toBytes() {
    return Bytes.wrap((FIELD + nextLeafIndex + "\n").getBytes(UTF_8));
  }

  /**
   * Reads a counter written by {@link #toBytes()}.
   *
   * @throws IllegalArgumentException if {@code bytes} hold no counter: a key whose counter is lost
   *     must not sign again from leaf 1
   */
  public static XmssLeafCounter fromBytes(final Bytes bytes) {
    final String text = new String(bytes.toArrayUnsafe(), UTF_8).strip();
    checkArgument(text.startsWith(FIELD), "Not an XMSS leaf counter: %s", text);
    try {
      return new XmssLeafCounter(UInt64.valueOf(text.substring(FIELD.length())));
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("Not an XMSS leaf counter: " + text, e);
    }
  }

  /** A leaf to sign at, and the counter to record before signing at it. */
  public record NextLeaf(UInt64 leafIndex, XmssLeafCounter counter) {}
}
