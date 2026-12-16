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

  // Neither starts at 0 nor ends at a power of 2, and both are small enough to build fast
  private static final PqKeyRanges OTHER_RANGES =
      new PqKeyRanges(PqKeyRange.of(100, 4_195), PqKeyRange.of(5_000, 9_095));

  @Test
  void buildsTheXmssKeyWhosePublicKeyGenesisRegisters() {
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(XMSS_SEED, PqKeyRanges.DEFAULT)) {
      assertThat(key.getPublicKey())
          .isEqualTo(PqDerivedKeys.xmssPublicKey(XMSS_SEED, PqKeyRanges.DEFAULT));
      assertThat(PqDerivedKeys.isOverXmssLeaves(key, PqKeyRanges.DEFAULT)).isTrue();
      assertThat(key.getFirstLeafIndex()).isEqualTo(UInt64.ZERO);
      assertThat(key.getLastLeafIndex()).isEqualTo(UInt64.valueOf(65_535));
    }
  }

  @Test
  void buildsTheXmssKeyOverTheConfiguredLeaves() {
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(XMSS_SEED, OTHER_RANGES)) {
      assertThat(key.getFirstLeafIndex()).isEqualTo(UInt64.valueOf(100));
      assertThat(key.getLastLeafIndex()).isEqualTo(UInt64.valueOf(4_195));
      assertThat(key.getPublicKey())
          .isEqualTo(PqDerivedKeys.xmssPublicKey(XMSS_SEED, OTHER_RANGES));
      assertThat(PqDerivedKeys.isOverXmssLeaves(key, OTHER_RANGES)).isTrue();
      assertThat(PqDerivedKeys.isOverXmssLeaves(key, PqKeyRanges.DEFAULT)).isFalse();
      // The leaves are part of the key
      assertThat(key.getPublicKey())
          .isNotEqualTo(PqDerivedKeys.xmssPublicKey(XMSS_SEED, PqKeyRanges.DEFAULT));
    }
  }

  @Test
  void isOverXmssLeavesOnlyForTheSameFirstAndLastLeaf() {
    try (XmssSigningKey key = PqDerivedKeys.buildXmssKey(XMSS_SEED, OTHER_RANGES)) {
      assertThat(
              PqDerivedKeys.isOverXmssLeaves(
                  key, OTHER_RANGES.withXmssLeaves(PqKeyRange.of(100, 4_196))))
          .isFalse();
      assertThat(
              PqDerivedKeys.isOverXmssLeaves(
                  key, OTHER_RANGES.withXmssLeaves(PqKeyRange.of(99, 4_195))))
          .isFalse();
      // The VRF slots are not the key's concern
      assertThat(
              PqDerivedKeys.isOverXmssLeaves(
                  key, OTHER_RANGES.withVrfSlots(PqKeyRanges.DEFAULT.vrfSlots())))
          .isTrue();
    }
  }

  @Test
  void derivesTheVrfTreeWhoseRootGenesisRegisters() {
    final Bytes root = PqDerivedKeys.vrfRoot(VRF_SEED, PqKeyRanges.DEFAULT);
    final UInt64 lastSlot = PqKeyRanges.DEFAULT.vrfSlots().last();
    assertThat(lastSlot).isEqualTo(UInt64.valueOf((1L << 20) - 1));
    try (VrfTree tree = PqDerivedKeys.deriveVrfTree(VRF_SEED, PqKeyRanges.DEFAULT)) {
      assertThat(tree.getRoot()).isEqualTo(root);
      for (final UInt64 slot : new UInt64[] {UInt64.ZERO, lastSlot}) {
        assertThat(Vrf.verify(root, slot, tree.computeProof(slot))).isTrue();
      }
      assertThatThrownBy(() -> tree.computeProof(lastSlot.increment()))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void derivesTheVrfTreeOverTheConfiguredSlots() {
    final Bytes root = PqDerivedKeys.vrfRoot(VRF_SEED, OTHER_RANGES);
    try (VrfTree tree = PqDerivedKeys.deriveVrfTree(VRF_SEED, OTHER_RANGES)) {
      assertThat(tree.getRoot()).isEqualTo(root);
      for (final UInt64 slot : new UInt64[] {UInt64.valueOf(5_000), UInt64.valueOf(9_095)}) {
        assertThat(Vrf.verify(root, slot, tree.computeProof(slot))).isTrue();
      }
      for (final UInt64 slot : new UInt64[] {UInt64.valueOf(4_999), UInt64.valueOf(9_096)}) {
        assertThatThrownBy(() -> tree.computeProof(slot))
            .isInstanceOf(IllegalArgumentException.class);
      }
    }
  }

  @Test
  void prunedVrfRootIsNotTheFullTreesRoot() {
    // Other clients must prune the same way to share a devnet: the root depends on the range
    try (VrfTree smaller = VrfTree.derive(VRF_SEED, 0, (1L << 16) - 1)) {
      assertThat(smaller.getRoot())
          .isNotEqualTo(PqDerivedKeys.vrfRoot(VRF_SEED, PqKeyRanges.DEFAULT));
    }
  }
}
