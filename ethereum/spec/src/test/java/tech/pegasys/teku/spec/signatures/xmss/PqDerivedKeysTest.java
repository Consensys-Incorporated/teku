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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.XmssSigningKey;

/** A devnet's genesis and its validator clients get the same keys from the same seeds. */
class PqDerivedKeysTest {
  private static final Bytes32 XMSS_SEED = Bytes32.repeat((byte) 0x11);
  private static final Bytes32 VRF_SEED = Bytes32.repeat((byte) 0x22);

  @Test
  void buildsTheXmssKeyWhosePublicKeyGenesisRegisters() {
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(XMSS_SEED)) {
      assertThat(key.getPublicKey()).isEqualTo(PqDerivedKeys.xmssPublicKey(XMSS_SEED));
      assertThat(PqDerivedKeys.hasDevnetRange(key)).isTrue();
      assertThat(key.getLastLeafIndex()).isEqualTo(UInt64.valueOf(65_535));
    }
  }

  @Test
  void derivesTheVrfTreeWhoseRootGenesisRegisters() {
    final Bytes root = PqDerivedKeys.vrfRoot(VRF_SEED);
    try (VrfTree tree = PqDerivedKeys.deriveVrfTree(VRF_SEED)) {
      assertThat(tree.getRoot()).isEqualTo(root);
      for (final UInt64 slot :
          new UInt64[] {UInt64.ZERO, UInt64.valueOf(PqDerivedKeys.LAST_VRF_SLOT)}) {
        assertThat(Vrf.verify(root, slot, tree.computeProof(slot))).isTrue();
      }
      assertThatThrownBy(() -> tree.computeProof(UInt64.valueOf(PqDerivedKeys.LAST_VRF_SLOT + 1)))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void prunedVrfRootIsNotTheFullTreesRoot() {
    // Other clients must prune the same way to share a devnet: the root depends on the range
    try (VrfTree smaller = VrfTree.derive(VRF_SEED, 0, (1L << 16) - 1)) {
      assertThat(smaller.getRoot()).isNotEqualTo(PqDerivedKeys.vrfRoot(VRF_SEED));
    }
  }
}
