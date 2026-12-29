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

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * The keys a PQ devnet builds from each validator's seeds: an XMSS key over the network's leaves
 * and a VRF tree over its slots ({@link PqKeyRanges}). Its genesis registers their public key and
 * root, and its validator clients build the same keys, so both must use the same ranges.
 *
 * <p>A full XMSS key takes about 42 hours of CPU time to build, and a full VRF tree about 18
 * minutes, for each validator. Pruned ones take seconds. Their public key and root are not those of
 * the full key and tree of the same seeds, so every client must prune the same way to share a
 * devnet.
 */
public final class PqDerivedKeys {

  private PqDerivedKeys() {}

  /** Builds the XMSS key of {@code xmssSeed} over the network's leaves. The caller closes it. */
  public static XmssSigningKey buildXmssKey(final Bytes32 xmssSeed, final PqKeyRanges ranges) {
    return Xmss.loadSigningKey(
        XmssSecretKey.fromBytes(xmssSeed), ranges.xmssLeaves().first(), ranges.xmssLeaves().last());
  }

  /** Whether {@code key} is over the network's leaves. */
  public static boolean isOverXmssLeaves(final XmssSigningKey key, final PqKeyRanges ranges) {
    return key.getFirstLeafIndex().equals(ranges.xmssLeaves().first())
        && key.getLastLeafIndex().equals(ranges.xmssLeaves().last());
  }

  public static XmssPublicKey xmssPublicKey(final Bytes32 xmssSeed, final PqKeyRanges ranges) {
    return Xmss.derivePublicKey(
        XmssSecretKey.fromBytes(xmssSeed), ranges.xmssLeaves().first(), ranges.xmssLeaves().last());
  }

  /** Derives the VRF tree of {@code vrfSeed} over the network's slots. The caller closes it. */
  public static VrfTree deriveVrfTree(final Bytes32 vrfSeed, final PqKeyRanges ranges) {
    return VrfTree.derive(
        vrfSeed, ranges.vrfSlots().first().longValue(), ranges.vrfSlots().last().longValue());
  }

  public static Bytes vrfRoot(final Bytes32 vrfSeed, final PqKeyRanges ranges) {
    try (VrfTree vrfTree = deriveVrfTree(vrfSeed, ranges)) {
      return vrfTree.getRoot();
    }
  }
}
