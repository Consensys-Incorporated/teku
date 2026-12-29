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

package tech.pegasys.teku.xmss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.MutableBytes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/** Checks the VRF tree and verifier against the spec's values in {@code vrf_kat.json}. */
class VrfTreeTest {

  // A tree this small derives at once. Its leaves and the nodes over them are the full tree's
  private static final long SLOTS = 64;

  private static JsonNode kat;
  private static Bytes32 seed;
  private static VrfTree tree;

  @BeforeAll
  static void loadKnownAnswers() throws Exception {
    try (InputStream in = VrfTreeTest.class.getResourceAsStream("vrf_kat.json")) {
      kat = new ObjectMapper().readTree(in);
    }
    seed = Bytes32.fromHexString(kat.get("derived").get("seed").asText());
    tree = VrfTree.derive(seed, 0, SLOTS - 1);
  }

  @AfterAll
  static void closeTree() {
    tree.close();
  }

  @Test
  void shouldVerifyTheSpecHelpersProof() {
    final JsonNode helper = kat.get("helper_tree");
    final Bytes root = Bytes.fromHexString(helper.get("root").asText());
    final UInt64 slot = UInt64.valueOf(helper.get("slot").asLong());
    final List<Bytes> proof = nodeList(helper.get("proof"));

    assertThat(proof).hasSize(Vrf.PROOF_LENGTH).allSatisfy(node -> assertNodeSize(node));
    assertThat(Vrf.verify(root, slot, proof)).isTrue();
    assertThat(Vrf.verify(root, slot.plus(1), proof)).isFalse();
    assertThat(Vrf.verify(flipLastBit(root), slot, proof)).isFalse();
    for (int i = 0; i < proof.size(); i++) {
      final List<Bytes> tampered = new ArrayList<>(proof);
      tampered.set(i, flipLastBit(proof.get(i)));
      assertThat(Vrf.verify(root, slot, tampered)).isFalse();
    }
  }

  @Test
  void secretAndLowestSiblingsAreTheOnesTheSpecDerives() {
    // A slot near each end of the full tree, the last one being its last slot
    final JsonNode slots = kat.get("derived").get("slots");
    assertThat(slots.get(slots.size() - 1).get("slot").asLong())
        .isEqualTo((1L << Vrf.TREE_DEPTH) - 1);

    for (final JsonNode derived : slots) {
      final UInt64 slot = UInt64.valueOf(derived.get("slot").asLong());
      final List<Bytes> siblings = nodeList(derived.get("siblings"));
      // The siblings that cover only slots of a small tree around the slot
      assertThat(1L << siblings.size()).isEqualTo(SLOTS);
      final long firstSlot = slot.longValue() - slot.longValue() % SLOTS;

      try (VrfTree around = VrfTree.derive(seed, firstSlot, firstSlot + SLOTS - 1)) {
        final List<Bytes> proof = around.computeProof(slot);

        assertThat(proof).hasSize(Vrf.PROOF_LENGTH).allSatisfy(node -> assertNodeSize(node));
        assertThat(proof.getFirst()).isEqualTo(Bytes.fromHexString(derived.get("secret").asText()));
        assertThat(proof.subList(1, 1 + siblings.size())).isEqualTo(siblings);
        assertThat(Vrf.verify(around.getRoot(), slot, proof)).isTrue();
      }
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "TEKU_XMSS_FULL_VRF_TREE", matches = "true")
  void fullTreeHasTheRootTheSpecComputes() {
    // Hashes all 2^32 slots: minutes, so only run on request
    final JsonNode full = kat.get("full_tree");
    assertThat(Bytes32.fromHexString(full.get("seed").asText())).isEqualTo(seed);
    try (VrfTree fullTree = VrfTree.derive(seed)) {
      assertThat(fullTree.getRoot()).isEqualTo(Bytes.fromHexString(full.get("root").asText()));
      for (final JsonNode derived : kat.get("derived").get("slots")) {
        final UInt64 slot = UInt64.valueOf(derived.get("slot").asLong());
        final List<Bytes> proof = fullTree.computeProof(slot);
        final List<Bytes> siblings = nodeList(derived.get("siblings"));
        assertThat(proof.getFirst()).isEqualTo(Bytes.fromHexString(derived.get("secret").asText()));
        assertThat(proof.subList(1, 1 + siblings.size())).isEqualTo(siblings);
        assertThat(Vrf.verify(fullTree.getRoot(), slot, proof)).isTrue();
      }
    }
  }

  @Test
  void proofOpensOnlyItsSlotUnderTheRoot() {
    for (final long slot : new long[] {0, 5, SLOTS - 1}) {
      final List<Bytes> proof = tree.computeProof(UInt64.valueOf(slot));
      assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(slot), proof)).isTrue();
      assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(slot ^ 1), proof)).isFalse();
    }
  }

  @Test
  void verifyRejectsAProofOfAnotherLengthOrASlotBeyondTheTree() {
    final List<Bytes> proof = tree.computeProof(UInt64.valueOf(5));

    assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(5), proof.subList(0, proof.size() - 1)))
        .isFalse();
    assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(5), List.of())).isFalse();
    assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(5 + (1L << Vrf.TREE_DEPTH)), proof))
        .isFalse();
    assertThat(Vrf.verify(tree.getRoot(), UInt64.MAX_VALUE, proof)).isFalse();
  }

  @Test
  void verifyRejectsNodesOfAnotherSize() {
    final List<Bytes> proof = tree.computeProof(UInt64.valueOf(5));

    assertThat(Vrf.verify(tree.getRoot().slice(0, 32), UInt64.valueOf(5), proof)).isFalse();
    // Two wrong sizes that together have the right length
    final List<Bytes> resized = new ArrayList<>(proof);
    resized.set(1, proof.get(1).slice(0, Vrf.NODE_SIZE - 1));
    resized.set(2, Bytes.concatenate(proof.get(2), Bytes.of(0)));
    assertThat(Vrf.verify(tree.getRoot(), UInt64.valueOf(5), resized)).isFalse();
  }

  @Test
  void treeHasNoProofForASlotWithoutALeaf() {
    assertThatThrownBy(() -> tree.computeProof(UInt64.valueOf(SLOTS)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> tree.computeProof(UInt64.MAX_VALUE))
        .isInstanceOf(IllegalArgumentException.class);
    try (VrfTree later = VrfTree.derive(seed, SLOTS, 2 * SLOTS - 1)) {
      assertThatThrownBy(() -> later.computeProof(UInt64.valueOf(SLOTS - 1)))
          .isInstanceOf(IllegalArgumentException.class);
      assertThat(
              Vrf.verify(
                  later.getRoot(),
                  UInt64.valueOf(SLOTS),
                  later.computeProof(UInt64.valueOf(SLOTS))))
          .isTrue();
    }
  }

  @Test
  void treeLoadedFromItsCacheGivesTheSameProofs() {
    final Bytes cache = tree.cacheToBytes();

    try (VrfTree loaded = VrfTree.fromCache(seed, tree.getRoot(), cache).orElseThrow()) {
      assertThat(loaded.getRoot()).isEqualTo(tree.getRoot());
      assertThat(loaded.computeProof(UInt64.valueOf(5)))
          .isEqualTo(tree.computeProof(UInt64.valueOf(5)));
      assertThat(loaded.cacheToBytes()).isEqualTo(cache);
    }
  }

  @Test
  void loadsTheCacheThatLeanVm025Wrote() {
    // Made with lean-pq 0.25.0 from this seed over the slots 0:15
    final Bytes leanVmRoot =
        Bytes.fromHexString(
            "1ca2cd5bcff0d4b3a6e044b7328d7b941474aa1333ec55562e87084b38f280b37b4ae78f061b526b");
    final Bytes leanVmCache =
        Bytes.fromHexString(
            "000000000f00000047883dfcd6dd0bda42aec49354b312d3714d4ed04161f93afd7cca42cfa34b118d0e253de283911d35a07bac8c936a23f184070ff435305998821ffced49f2bd4646da5187fc033d1406986892437e8da2441555b1ed8c9d035bf460446efd8608eb7f5b932918062b5987c581ccd7952150c5916cf340877cbeab93db98abe470819287240795ad6387ea0f991ec6cc1ed1f941829cd95e8aff0cd16f019384");

    try (VrfTree loaded = VrfTree.fromCache(seed, leanVmRoot, leanVmCache).orElseThrow();
        VrfTree derived = VrfTree.derive(seed, 0, 15)) {
      assertThat(derived.getRoot()).isEqualTo(leanVmRoot);
      assertThat(derived.cacheToBytes()).isEqualTo(leanVmCache);
      assertThat(
              Hash.sha256(Bytes.wrap(loaded.computeProof(UInt64.valueOf(5)).toArray(Bytes[]::new))))
          .isEqualTo(
              Bytes32.fromHexString(
                  "156a4cdbe9d624d32da3292fbe2c84d4ffabdedd29dd86bc6b6476ce7c300fa1"));
    }
  }

  @Test
  void cacheOnlyLoadsForItsSeedAndRoot() {
    final Bytes cache = tree.cacheToBytes();

    assertThat(VrfTree.fromCache(Bytes32.wrap(flipLastBit(seed)), tree.getRoot(), cache)).isEmpty();
    assertThat(VrfTree.fromCache(seed, flipLastBit(tree.getRoot()), cache)).isEmpty();
    assertThat(VrfTree.fromCache(seed, tree.getRoot().slice(0, 32), cache)).isEmpty();
    assertThat(VrfTree.fromCache(seed, tree.getRoot(), flipLastBit(cache))).isEmpty();
    assertThat(VrfTree.fromCache(seed, tree.getRoot(), cache.slice(0, cache.size() - 1))).isEmpty();
    assertThat(VrfTree.fromCache(seed, tree.getRoot(), Bytes.EMPTY)).isEmpty();
  }

  @Test
  void rootDependsOnTheSlotsWithALeaf() {
    // Why a validator's tree must cover every slot: fewer leaves give another root
    try (VrfTree smaller = VrfTree.derive(seed, 0, SLOTS / 2 - 1)) {
      assertThat(smaller.getRoot()).isNotEqualTo(tree.getRoot());
      assertThat(smaller.computeProof(UInt64.valueOf(5)).getFirst())
          .isEqualTo(tree.computeProof(UInt64.valueOf(5)).getFirst());
    }
  }

  @Test
  void shouldRefuseARangeInTheWrongOrder() {
    assertThatThrownBy(() -> VrfTree.derive(seed, SLOTS, SLOTS - 1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static void assertNodeSize(final Bytes node) {
    assertThat(node.size()).isEqualTo(Vrf.NODE_SIZE);
  }

  private static List<Bytes> nodeList(final JsonNode array) {
    final List<Bytes> values = new ArrayList<>();
    array.forEach(value -> values.add(Bytes.fromHexString(value.asText())));
    return values;
  }

  private static Bytes flipLastBit(final Bytes bytes) {
    final MutableBytes flipped = bytes.mutableCopy();
    final int last = bytes.size() - 1;
    flipped.set(last, (byte) (flipped.get(last) ^ 1));
    return flipped;
  }
}
