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

package tech.pegasys.teku.spec.datastructures.state.versions.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssPublicKey;

class BuilderPqTest {

  private static final XmssPublicKey XMSS_PUBLIC_KEY =
      XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 40));
  private static final Eth1Address EXECUTION_ADDRESS =
      Eth1Address.fromHexString("0x2222222222222222222222222222222222222222");

  private final BuilderPq builder =
      new BuilderPq(
          XMSS_PUBLIC_KEY,
          3,
          EXECUTION_ADDRESS,
          UInt64.valueOf(1_000),
          UInt64.valueOf(5),
          UInt64.valueOf(6));

  @Test
  void isGloasBuilderWithA40ByteKey() {
    assertThat(BuilderPq.SSZ_SCHEMA.getFieldNames())
        .containsExactly(
            "pubkey",
            "version",
            "execution_address",
            "balance",
            "deposit_epoch",
            "withdrawable_epoch");
    assertThat(BuilderPq.SSZ_SCHEMA.getSszFixedPartSize()).isEqualTo(40 + 1 + 20 + 24);
  }

  @Test
  void readsItsFieldsAndRoundTripsThroughSsz() {
    assertThat(builder.getXmssPublicKey()).isEqualTo(XMSS_PUBLIC_KEY);
    assertThat(builder.getVersion()).isEqualTo(3);
    assertThat(builder.getExecutionAddress()).isEqualTo(EXECUTION_ADDRESS);
    assertThat(builder.getBalance()).isEqualTo(UInt64.valueOf(1_000));
    assertThat(builder.getDepositEpoch()).isEqualTo(UInt64.valueOf(5));
    assertThat(builder.getWithdrawableEpoch()).isEqualTo(UInt64.valueOf(6));

    assertThat(BuilderPq.SSZ_SCHEMA.sszDeserialize(builder.sszSerialize())).isEqualTo(builder);
  }

  @Test
  void copiesKeepTheXmssKey() {
    assertThat(builder.copyWithNewBalance(UInt64.ONE))
        .isEqualTo(
            new BuilderPq(
                XMSS_PUBLIC_KEY,
                3,
                EXECUTION_ADDRESS,
                UInt64.ONE,
                UInt64.valueOf(5),
                UInt64.valueOf(6)));
    assertThat(builder.copyWithNewWithdrawableEpoch(UInt64.valueOf(9)))
        .isEqualTo(
            new BuilderPq(
                XMSS_PUBLIC_KEY,
                3,
                EXECUTION_ADDRESS,
                UInt64.valueOf(1_000),
                UInt64.valueOf(5),
                UInt64.valueOf(9)));
  }

  @Test
  void hasNoBlsKey() {
    assertThatThrownBy(builder::getPublicKey).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void blsKeyedBuilderHasNoXmssKey() {
    final Builder blsBuilder =
        new DataStructureUtil(TestSpecFactory.createMinimalGloas()).randomBuilder();

    assertThatThrownBy(blsBuilder::getXmssPublicKey)
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
