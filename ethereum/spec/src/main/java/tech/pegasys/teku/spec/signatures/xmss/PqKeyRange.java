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

import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.Xmss;

/**
 * The leaves of a leanXMSS key, or the slots of a VRF tree, that a network's keys are built over:
 * {@code first} to {@code last}, both included. A key or tree over a part of its 2^32 leaves or
 * slots has another public key or root than the full one, so the range is part of the key.
 *
 * <p>Written as the key tools write it ({@code eth2-val-tools pq-keys --xmss-leaves}): {@code
 * first:last}, or {@code full} for every leaf or slot.
 */
public record PqKeyRange(UInt64 first, UInt64 last) {

  /** The last leaf of a leanXMSS key, and the last slot of a VRF tree: each has 2^32. */
  public static final UInt64 MAX_INDEX = UInt64.valueOf((1L << 32) - 1);

  public static final String FULL = "full";

  public PqKeyRange(final UInt64 first, final UInt64 last) {
    checkArgument(
        first.isLessThanOrEqualTo(last), "The range %s:%s ends before it starts", first, last);
    checkArgument(
        last.isLessThanOrEqualTo(MAX_INDEX),
        "The range %s:%s ends past the last index %s",
        first,
        last,
        MAX_INDEX);
    this.first = first;
    this.last = last;
  }

  public static PqKeyRange of(final long first, final long last) {
    return new PqKeyRange(UInt64.valueOf(first), UInt64.valueOf(last));
  }

  /** The leaves or slots 0 to 2^{@code logLifetime} - 1, as an ERC-8519 keystore gives them. */
  public static PqKeyRange ofLogLifetime(final int logLifetime) {
    return of(0, (1L << logLifetime) - 1);
  }

  /**
   * @throws IllegalArgumentException unless {@code value} is {@code first:last} or {@code full}
   */
  public static PqKeyRange parse(final String value) {
    if (value.equals(FULL)) {
      return new PqKeyRange(UInt64.ZERO, MAX_INDEX);
    }
    final String[] bounds = value.split(":", -1);
    checkArgument(bounds.length == 2, "Expected first:last or %s but got %s", FULL, value);
    try {
      return new PqKeyRange(UInt64.valueOf(bounds[0]), UInt64.valueOf(bounds[1]));
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("Expected first:last or " + FULL + " but got " + value, e);
    }
  }

  /**
   * Parses the leaves of a leanXMSS key, which are always 0 to 2^n - 1. The slots of a VRF tree can
   * be any range.
   *
   * @throws IllegalArgumentException unless {@code value} is such a range, or {@code full}
   */
  public static PqKeyRange parseXmssLeaves(final String value) {
    final PqKeyRange leaves = parse(value);
    Xmss.checkLeafRange(leaves.first(), leaves.last());
    return leaves;
  }

  @Override
  public String toString() {
    return first + ":" + last;
  }
}
