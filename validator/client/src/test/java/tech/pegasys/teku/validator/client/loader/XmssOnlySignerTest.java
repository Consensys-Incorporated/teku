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

package tech.pegasys.teku.validator.client.loader;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class XmssOnlySignerTest {

  private static final Bytes32 XMSS_PUBLIC_KEY =
      Bytes32.fromHexString("0x7af1834ab2c0d654f5f7a262e1c7d1422a57718cb03a1a437072a22087d08da1");

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void standInPublicKey_isAValidKeyThatDependsOnlyOnTheXmssKey() {
    final BLSPublicKey standIn = XmssOnlySigner.standInPublicKey(XMSS_PUBLIC_KEY);

    assertThat(XmssOnlySigner.standInPublicKey(XMSS_PUBLIC_KEY)).isEqualTo(standIn);
    assertThat(BLSPublicKey.fromBytesCompressedValidate(standIn.toBytesCompressed()))
        .isEqualTo(standIn);
  }

  @Test
  void standInPublicKey_differsBetweenXmssKeys() {
    final Set<BLSPublicKey> standIns = new HashSet<>();
    IntStream.range(0, 64)
        .forEach(
            i ->
                standIns.add(
                    XmssOnlySigner.standInPublicKey(
                        Bytes32.fromHexStringLenient(Integer.toHexString(i)))));

    assertThat(standIns).hasSize(64);
  }

  @Test
  void blsSigning_fails() {
    final XmssOnlySigner signer = new XmssOnlySigner(XMSS_PUBLIC_KEY);

    assertThatSafeFuture(
            signer.signAttestationData(
                dataStructureUtil.randomAttestationData(), dataStructureUtil.randomForkInfo()))
        .isCompletedExceptionallyWith(UnsupportedOperationException.class)
        .hasMessageContaining(XMSS_PUBLIC_KEY.toHexString());
    assertThatSafeFuture(signer.createRandaoReveal(UInt64.ONE, dataStructureUtil.randomForkInfo()))
        .isCompletedExceptionallyWith(UnsupportedOperationException.class);
    assertThat(signer.isLocal()).isTrue();
  }
}
