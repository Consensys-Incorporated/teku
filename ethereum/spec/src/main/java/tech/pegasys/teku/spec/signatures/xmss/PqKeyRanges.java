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

/**
 * The ranges a PQ network builds its validators' keys over: the leaves of each leanXMSS key and the
 * slots of each VRF tree. They are parameters of the network, as its key tool takes them ({@code
 * eth2-val-tools pq-keys --xmss-leaves --vrf-slots}): the genesis registers the public keys and
 * roots of these ranges, so every validator client must build its keys over the same ones.
 */
public record PqKeyRanges(PqKeyRange xmssLeaves, PqKeyRange vrfSlots) {

  /**
   * 2^16 leaves, about 9 days of 12-second slots at a signature a slot, and 2^20 slots, about 145
   * days of them. A key of 2^16 leaves takes about 2.3 seconds of CPU time to build, and one of
   * 2^20 leaves about 37 seconds, spread over every core.
   */
  public static final PqKeyRanges DEFAULT =
      new PqKeyRanges(PqKeyRange.of(0, (1L << 16) - 1), PqKeyRange.of(0, (1L << 20) - 1));

  public PqKeyRanges withXmssLeaves(final PqKeyRange xmssLeaves) {
    return new PqKeyRanges(xmssLeaves, vrfSlots);
  }

  public PqKeyRanges withVrfSlots(final PqKeyRange vrfSlots) {
    return new PqKeyRanges(xmssLeaves, vrfSlots);
  }
}
