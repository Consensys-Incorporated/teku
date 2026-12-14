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
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * The keys a Teku PQ devnet builds from each validator's seeds: an XMSS key over the leaves {@link
 * #FIRST_XMSS_LEAF} to {@link #LAST_XMSS_LEAF} and a VRF tree over the slots {@link
 * #FIRST_VRF_SLOT} to {@link #LAST_VRF_SLOT}. Its genesis registers their public key and root, and
 * its validator clients build the same keys, so both must use these ranges.
 *
 * <p>A full XMSS key takes about 20 hours to build, and a full VRF tree about 16 minutes, for each
 * validator. The pruned ones take about a second and a quarter of a second. Their public key and
 * root are not those of the full key and tree of the same seeds, so other clients must prune the
 * same way to share such a devnet.
 */
public final class PqDerivedKeys {

  /** 2^16 leaves: at a few signatures a minute, weeks of a devnet. */
  public static final UInt64 FIRST_XMSS_LEAF = UInt64.ZERO;

  public static final UInt64 LAST_XMSS_LEAF = UInt64.valueOf((1L << 16) - 1);

  /** 2^20 slots: 72 days of 6-second slots. */
  public static final long FIRST_VRF_SLOT = 0;

  public static final long LAST_VRF_SLOT = (1L << 20) - 1;

  private PqDerivedKeys() {}

  /** Builds the XMSS key of {@code xmssSeed}, which takes about a second. The caller closes it. */
  public static XmssSigningKey buildXmssKey(final Bytes32 xmssSeed) {
    return Xmss.loadSigningKey(XmssSecretKey.fromBytes(xmssSeed), FIRST_XMSS_LEAF, LAST_XMSS_LEAF);
  }

  /** Whether {@code key} is over this devnet's leaves. */
  public static boolean hasDevnetRange(final XmssSigningKey key) {
    return key.getFirstLeafIndex().equals(FIRST_XMSS_LEAF)
        && key.getLastLeafIndex().equals(LAST_XMSS_LEAF);
  }

  public static XmssPublicKey xmssPublicKey(final Bytes32 xmssSeed) {
    return Xmss.derivePublicKey(XmssSecretKey.fromBytes(xmssSeed), FIRST_XMSS_LEAF, LAST_XMSS_LEAF);
  }

  /** Derives the VRF tree of {@code vrfSeed}. The caller closes it. */
  public static VrfTree deriveVrfTree(final Bytes32 vrfSeed) {
    return VrfTree.derive(vrfSeed, FIRST_VRF_SLOT, LAST_VRF_SLOT);
  }

  public static Bytes vrfRoot(final Bytes32 vrfSeed) {
    try (VrfTree vrfTree = deriveVrfTree(vrfSeed)) {
      return vrfTree.getRoot();
    }
  }
}
