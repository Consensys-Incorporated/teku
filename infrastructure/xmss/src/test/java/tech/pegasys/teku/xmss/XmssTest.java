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
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * Covers {@link Xmss} with two known answers. {@code xmss_kat.json} is copied from consensus-specs
 * ({@code tests/core/pyspec/eth_consensus_specs/utils/}, CC0-1.0); the spec only verifies it, and
 * so does this test. {@code xmss_pruned_kat.json} is a key as the spec's test helpers build it,
 * written by {@code gen_xmss_pruned_kat.py}.
 */
class XmssTest {

  private static XmssSecretKey secretKey;
  private static XmssPublicKey publicKey;
  private static UInt64 firstLeaf;
  private static UInt64 lastLeaf;
  private static UInt64 leafIndex;
  private static Bytes message;
  private static XmssSignature signature;
  // Shared by the tests
  private static XmssSigningKey signingKey;

  @BeforeAll
  static void loadKnownAnswer() throws Exception {
    final JsonNode kat = readJson("xmss_pruned_kat.json");
    secretKey = XmssSecretKey.fromBytes(Bytes.fromHexString(kat.get("seed").asText()));
    publicKey = XmssPublicKey.fromHexString(kat.get("pubkey").asText());
    firstLeaf = UInt64.valueOf(kat.get("first_leaf_index").asLong());
    lastLeaf = UInt64.valueOf(kat.get("last_leaf_index").asLong());
    leafIndex = UInt64.valueOf(kat.get("leaf_index").asLong());
    message = Bytes.fromHexString(kat.get("message").asText());
    signature = XmssSignature.fromHexString(kat.get("signature").asText());
    signingKey = Xmss.loadSigningKey(secretKey, firstLeaf, lastLeaf);
  }

  @AfterAll
  static void closeSigningKey() {
    signingKey.close();
  }

  @Test
  void shouldVerifySpecKnownAnswer() throws Exception {
    final JsonNode kat = readJson("xmss_kat.json");
    final XmssPublicKey specPublicKey = XmssPublicKey.fromHexString(kat.get("pubkey").asText());
    final Bytes specMessage = Bytes.fromHexString(kat.get("message").asText());
    final XmssSignature specSignature = XmssSignature.fromHexString(kat.get("signature").asText());

    assertThat(specSignature.getLeafIndex())
        .isEqualTo(UInt64.valueOf(kat.get("leaf_index").asLong()));
    assertThat(Xmss.verify(specPublicKey, specMessage, specSignature)).isTrue();
    assertThat(
            Xmss.verify(
                specPublicKey, Bytes.wrap(new byte[XmssConstants.MESSAGE_SIZE]), specSignature))
        .isFalse();
  }

  @Test
  void shouldBuildAndSignAsTheSpecTestKeys() {
    assertThat(signingKey.getPublicKey()).isEqualTo(publicKey);
    assertThat(Xmss.derivePublicKey(secretKey, firstLeaf, lastLeaf)).isEqualTo(publicKey);
    assertThat(signingKey.sign(leafIndex, message)).isEqualTo(signature);
    assertThat(signature.getLeafIndex()).isEqualTo(leafIndex);
    assertThat(Xmss.verify(publicKey, message, signature)).isTrue();
  }

  @Test
  void shouldRejectWrongMessage() {
    final Bytes otherMessage = message.not();
    assertThat(Xmss.verify(publicKey, otherMessage, signature)).isFalse();
  }

  @Test
  void shouldRejectAnotherPublicKey() {
    final XmssPublicKey otherPublicKey = XmssPublicKey.fromBytes(publicKey.toBytes().not());
    assertThat(Xmss.verify(otherPublicKey, message, signature)).isFalse();
  }

  @Test
  void shouldRejectStubAndEmptySignatures() {
    assertThat(Xmss.verify(publicKey, message, XmssSignature.stub())).isFalse();
    assertThat(Xmss.verify(publicKey, message, XmssSignature.empty())).isFalse();
  }

  @Test
  void shouldRefuseMessagesThatAreNot40Bytes() {
    // A 32-byte root must be padded as compute_signing_root pads it
    final Bytes root = message.slice(0, 32);
    for (final Bytes wrongSize : List.of(root, Bytes.concatenate(message, Bytes.of(0)))) {
      assertThatThrownBy(() -> signingKey.sign(leafIndex, wrongSize))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> Xmss.verify(publicKey, wrongSize, signature))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(Xmss.verify(publicKey, Bytes.concatenate(root, Bytes.wrap(new byte[8])), signature))
        .isTrue();
  }

  @Test
  void leanXmssVerifierShouldVerify() {
    final XmssSignatureVerifier verifier = XmssSignatureVerifier.LEAN_XMSS;
    assertThat(verifier.verify(publicKey, message, signature)).isTrue();
    assertThat(verifier.verify(publicKey, message.not(), signature)).isFalse();
  }

  @Test
  void noopVerifierShouldAcceptAnything() {
    final XmssSignatureVerifier verifier = XmssSignatureVerifier.NOOP;
    assertThat(verifier.verify(publicKey, message, XmssSignature.empty())).isTrue();
  }

  @Test
  void shouldSignAtBothEndsOfItsLeaves() {
    assertThat(signingKey.getFirstLeafIndex()).isEqualTo(firstLeaf);
    assertThat(signingKey.getLastLeafIndex()).isEqualTo(lastLeaf);
    for (final UInt64 leaf : List.of(firstLeaf, lastLeaf)) {
      final XmssSignature signed = signingKey.sign(leaf, message);
      assertThat(signed.getLeafIndex()).isEqualTo(leaf);
      assertThat(Xmss.verify(publicKey, message, signed)).isTrue();
    }
  }

  @Test
  void shouldRefuseALeafOutsideItsLeaves() {
    final UInt64 last = UInt64.valueOf(31);
    try (XmssSigningKey key = Xmss.loadSigningKey(secretKey, UInt64.ZERO, last)) {
      assertThat(Xmss.verify(key.getPublicKey(), message, key.sign(UInt64.ZERO, message))).isTrue();
      assertThat(Xmss.verify(key.getPublicKey(), message, key.sign(last, message))).isTrue();
      assertThatThrownBy(() -> key.sign(last.plus(1), message))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void publicKeyDependsOnTheLeavesTheKeyIsBuiltOver() {
    // Why a validator's range is fixed before its key is registered
    try (XmssSigningKey shorter = Xmss.loadSigningKey(secretKey, firstLeaf, UInt64.valueOf(511))) {
      assertThat(shorter.getPublicKey()).isNotEqualTo(publicKey);
      assertThat(Xmss.verify(publicKey, message, shorter.sign(leafIndex, message))).isFalse();
    }
  }

  @Test
  void derivesThePublicParameterOfTheErc8519TestKey() {
    assertThat(
            Xmss.derivePublicParameter(
                XmssSecretKey.fromBytes(
                    Bytes32.fromHexString(
                        "0xba3b36677abd2e43ea745ce0e5edb213f30ed7d9e57d12af13108bfca66f4143")),
                UInt64.ZERO,
                XmssConstants.MAX_LEAF_INDEX))
        .isEqualTo(Bytes.fromHexString("0xa0269a5e0a6e89aa7d01e5b71fa2d2b1796734a0"));
  }

  @Test
  void thePublicParameterStartsThePublicKeyOverTheSameLeaves() {
    for (final long lastLeaf : List.of(0L, 1L, 31L)) {
      final UInt64 last = UInt64.valueOf(lastLeaf);
      assertThat(Xmss.derivePublicParameter(secretKey, UInt64.ZERO, last))
          .isEqualTo(
              Xmss.derivePublicKey(secretKey, UInt64.ZERO, last)
                  .toBytes()
                  .slice(0, XmssConstants.PUBLIC_PARAMETER_SIZE));
    }
  }

  @Test
  void shouldSignTheSameFromSeveralThreads() throws Exception {
    final List<UInt64> leaves = List.of(firstLeaf.plus(7), firstLeaf.plus(8), firstLeaf.plus(9));
    final List<XmssSignature> expected = signAt(leaves);

    final Queue<List<XmssSignature>> signed = new ConcurrentLinkedQueue<>();
    final List<Thread> threads = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      threads.add(new Thread(() -> signed.add(signAt(leaves))));
    }
    threads.forEach(Thread::start);
    for (final Thread thread : threads) {
      thread.join();
    }

    assertThat(signed)
        .hasSize(4)
        .allSatisfy(signatures -> assertThat(signatures).isEqualTo(expected));
  }

  @Test
  void shouldRejectLeafIndexAboveUint32() {
    final UInt64 tooHigh = XmssConstants.MAX_LEAF_INDEX.plus(1);
    assertThatThrownBy(() -> signingKey.sign(tooHigh, message))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Xmss.loadSigningKey(secretKey, firstLeaf, tooHigh))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Xmss.loadSigningKey(secretKey, UInt64.MAX_VALUE, UInt64.MAX_VALUE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldRejectLeavesInTheWrongOrder() {
    assertThatThrownBy(() -> Xmss.loadSigningKey(secretKey, lastLeaf, firstLeaf))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldOnlyBuildKeysOverTheirFirstLeavesAndAPowerOfTwoOfThem() {
    for (final List<Long> range :
        List.of(List.of(1L, 1L), List.of(16L, 31L), List.of(0L, 2L), List.of(0L, 1024L))) {
      final UInt64 first = UInt64.valueOf(range.get(0));
      final UInt64 last = UInt64.valueOf(range.get(1));
      assertThatThrownBy(() -> Xmss.loadSigningKey(secretKey, first, last))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "A leanXMSS key is built over the leaves 0 to 2^n - 1, such as 0:1048575, not over"
                  + " %s:%s",
              first, last);
      assertThatThrownBy(() -> Xmss.checkLeafRange(first, last))
          .isInstanceOf(IllegalArgumentException.class);
    }
    // A key of one leaf, and a full one
    Xmss.checkLeafRange(UInt64.ZERO, UInt64.ZERO);
    Xmss.checkLeafRange(UInt64.ZERO, XmssConstants.MAX_LEAF_INDEX);
  }

  @Test
  void shouldRefuseToSignOnceClosed() {
    final XmssSigningKey key = Xmss.loadSigningKey(secretKey, firstLeaf, firstLeaf.plus(15));
    key.close();
    assertThatThrownBy(() -> key.sign(leafIndex, message))
        .isInstanceOf(IllegalStateException.class);
    // Closing again is harmless
    key.close();
  }

  private static JsonNode readJson(final String resource) throws Exception {
    try (InputStream in = XmssTest.class.getResourceAsStream(resource)) {
      return new ObjectMapper().readTree(in);
    }
  }

  private static List<XmssSignature> signAt(final List<UInt64> leaves) {
    return leaves.stream().map(leaf -> signingKey.sign(leaf, message)).toList();
  }
}
