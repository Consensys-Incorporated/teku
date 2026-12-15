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

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.ethereum.leanpq.LeanPq;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

class XmssValueTypesTest {

  @Test
  void sizesShouldBeTheSpecs() {
    // XMSSPubkey is Bytes40, XMSS_SIGNATURE_SIZE is 2264, and xmss_sign signs a Bytes40
    assertThat(XmssConstants.PUBLIC_KEY_SIZE).isEqualTo(40);
    assertThat(XmssConstants.SIGNATURE_SIZE).isEqualTo(2264);
    assertThat(XmssConstants.MESSAGE_SIZE).isEqualTo(40);
    assertThat(XmssConstants.SEED_SIZE).isEqualTo(32);
    // VRFRoot and the parts of a VRFProof are Bytes40
    assertThat(Vrf.NODE_SIZE).isEqualTo(40);
  }

  @Test
  void leanPqShouldBeTheSpecsRelease() {
    // py-lean-pq 0.24.0b1, the spec's pin, reports protocol version 9; 0.23 reported 6
    assertThat(LeanPq.protocolVersion()).isEqualTo(9);
  }

  @Test
  void stubSignatureShouldBeTheSpecsConstant() {
    final XmssSignature stub = XmssSignature.stub();
    assertThat(stub.toBytes().toArrayUnsafe()).containsOnly((byte) 0x11);
    assertThat(stub.toBytes().size()).isEqualTo(XmssConstants.SIGNATURE_SIZE);
  }

  @Test
  void leafIndexShouldBeReadFromTheFirstFourBytes() {
    final Bytes body = Bytes.random(XmssConstants.SIGNATURE_SIZE - XmssConstants.LEAF_INDEX_SIZE);
    final XmssSignature signature =
        XmssSignature.fromBytes(Bytes.concatenate(Bytes.fromHexString("0x01020304"), body));
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.valueOf(0x04030201L));
  }

  @Test
  void leafIndexShouldBeReadAsUnsigned() {
    final XmssSignature signature = signatureAtLeaf("0xffffffff");
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.valueOf(0xFFFFFFFFL));
  }

  @Test
  void emptySignatureShouldBeAllZero() {
    final XmssSignature empty = XmssSignature.empty();
    assertThat(empty.toBytes()).isEqualTo(Bytes.wrap(new byte[XmssConstants.SIGNATURE_SIZE]));
    assertThat(empty.isEmpty()).isTrue();
    assertThat(empty.getLeafIndex()).isEqualTo(UInt64.ZERO);
    assertThat(XmssSignature.stub().isEmpty()).isFalse();
  }

  private static XmssSignature signatureAtLeaf(final String leafBytes) {
    final Bytes body = Bytes.wrap(new byte[XmssConstants.SIGNATURE_SIZE - 4]);
    return XmssSignature.fromBytes(Bytes.concatenate(Bytes.fromHexString(leafBytes), body));
  }

  @Test
  void shouldRejectWrongSizes() {
    for (final int offset : new int[] {-1, 1}) {
      assertThatThrownBy(
              () -> XmssPublicKey.fromBytes(Bytes.random(XmssConstants.PUBLIC_KEY_SIZE + offset)))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(
              () -> XmssSecretKey.fromBytes(Bytes.random(XmssConstants.SEED_SIZE + offset)))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(
              () -> XmssSignature.fromBytes(Bytes.random(XmssConstants.SIGNATURE_SIZE + offset)))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void shouldRoundTripBytes() {
    final Bytes publicKey = Bytes.random(XmssConstants.PUBLIC_KEY_SIZE);
    assertThat(XmssPublicKey.fromBytes(publicKey).toBytes()).isEqualTo(publicKey);
    assertThat(XmssPublicKey.fromHexString(publicKey.toHexString()).toBytes()).isEqualTo(publicKey);

    final Bytes seed = Bytes.random(XmssConstants.SEED_SIZE);
    assertThat(XmssSecretKey.fromBytes(seed).toBytes()).isEqualTo(seed);

    final Bytes signature = Bytes.random(XmssConstants.SIGNATURE_SIZE);
    assertThat(XmssSignature.fromBytes(signature).toBytes()).isEqualTo(signature);
    assertThat(XmssSignature.fromHexString(signature.toHexString()).toBytes()).isEqualTo(signature);
  }

  @Test
  void secretKeyShouldNotPrintItsSeed() {
    final Bytes seed = Bytes.random(XmssConstants.SEED_SIZE);
    assertThat(XmssSecretKey.fromBytes(seed).toString())
        .doesNotContain(seed.toUnprefixedHexString());
  }

  @Test
  void signatureShouldNotAliasCallerBytes() {
    final byte[] raw = new byte[XmssConstants.SIGNATURE_SIZE];
    final XmssSignature signature = XmssSignature.fromBytes(Bytes.wrap(raw));
    raw[0] = 7;
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.ZERO);
  }

  @Test
  void keysShouldNotAliasCallerBytes() {
    final byte[] rawPublicKey = new byte[XmssConstants.PUBLIC_KEY_SIZE];
    final byte[] rawSeed = new byte[XmssConstants.SEED_SIZE];
    final XmssPublicKey publicKey = XmssPublicKey.fromBytes(Bytes.wrap(rawPublicKey));
    final XmssSecretKey secretKey = XmssSecretKey.fromBytes(Bytes.wrap(rawSeed));
    rawPublicKey[0] = 7;
    rawSeed[0] = 7;
    assertThat(publicKey.toBytes()).isEqualTo(Bytes.wrap(new byte[XmssConstants.PUBLIC_KEY_SIZE]));
    assertThat(secretKey.toBytes()).isEqualTo(Bytes32.ZERO);
  }

  @Test
  void publicKeyShouldHaveValueSemantics() {
    final Bytes bytes = Bytes.fromHexString("0x" + "01".repeat(XmssConstants.PUBLIC_KEY_SIZE));
    final XmssPublicKey publicKey = XmssPublicKey.fromBytes(bytes);
    assertValueSemantics(
        publicKey,
        XmssPublicKey.fromBytes(bytes),
        XmssPublicKey.fromBytes(Bytes.wrap(new byte[XmssConstants.PUBLIC_KEY_SIZE])));
    assertThat(publicKey).hasToString(bytes.toHexString());
  }

  @Test
  void signatureShouldHaveValueSemantics() {
    final XmssSignature signature = signatureAtLeaf("0x05000000");
    assertValueSemantics(signature, signatureAtLeaf("0x05000000"), signatureAtLeaf("0x06000000"));
    assertThat(signature.toString()).contains("leafIndex=5");
  }

  @Test
  void secretKeyShouldHaveValueSemantics() {
    final Bytes32 seed = Bytes32.fromHexString("0x" + "02".repeat(32));
    assertValueSemantics(
        XmssSecretKey.fromBytes(seed),
        XmssSecretKey.fromBytes(seed),
        XmssSecretKey.fromBytes(Bytes32.ZERO));
  }

  private static void assertValueSemantics(
      final Object value, final Object equalValue, final Object differentValue) {
    final Object sameInstance = value;
    assertThat(value.equals(sameInstance)).isTrue();
    assertThat(value.equals(equalValue)).isTrue();
    assertThat(value.hashCode()).isEqualTo(equalValue.hashCode());
    assertThat(value.equals(differentValue)).isFalse();
    assertThat(value.equals(new Object())).isFalse();
  }
}
