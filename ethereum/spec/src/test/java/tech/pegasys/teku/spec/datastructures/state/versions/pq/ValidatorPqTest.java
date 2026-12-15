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
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssPublicKey;

class ValidatorPqTest {

  private static final XmssPublicKey XMSS_PUBLIC_KEY =
      XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 40));
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x22, 40);

  private final ValidatorPq validator =
      new ValidatorPq(
          XMSS_PUBLIC_KEY,
          VRF_ROOT,
          Bytes32.repeat((byte) 0x33),
          UInt64.valueOf(32_000_000_000L),
          false,
          UInt64.valueOf(1),
          UInt64.valueOf(2),
          UInt64.valueOf(3),
          UInt64.valueOf(4));

  @Test
  void hasNineFieldsWithTheVrfRootSecond() {
    assertThat(ValidatorPq.SSZ_SCHEMA.getFieldNames())
        .containsExactly(
            "pubkey",
            "vrf_root",
            "withdrawal_credentials",
            "effective_balance",
            "slashed",
            "activation_eligibility_epoch",
            "activation_epoch",
            "exit_epoch",
            "withdrawable_epoch");
    // 40-byte key and root, then Phase0's fields without its 48-byte key
    assertThat(ValidatorPq.SSZ_SCHEMA.getSszFixedPartSize()).isEqualTo(40 + 40 + 32 + 8 + 1 + 32);
  }

  @Test
  void readsItsFields() {
    assertThat(validator.getXmssPublicKey()).isEqualTo(XMSS_PUBLIC_KEY);
    assertThat(validator.getVrfRoot()).isEqualTo(VRF_ROOT);
    assertThat(validator.getWithdrawalCredentials()).isEqualTo(Bytes32.repeat((byte) 0x33));
    assertThat(validator.getEffectiveBalance()).isEqualTo(UInt64.valueOf(32_000_000_000L));
    assertThat(validator.isSlashed()).isFalse();
    assertThat(validator.getActivationEligibilityEpoch()).isEqualTo(UInt64.valueOf(1));
    assertThat(validator.getActivationEpoch()).isEqualTo(UInt64.valueOf(2));
    assertThat(validator.getExitEpoch()).isEqualTo(UInt64.valueOf(3));
    assertThat(validator.getWithdrawableEpoch()).isEqualTo(UInt64.valueOf(4));
  }

  @Test
  void roundTripsThroughSsz() {
    final Bytes serialized = validator.sszSerialize();

    assertThat(serialized.slice(0, 40)).isEqualTo(XMSS_PUBLIC_KEY.toBytes());
    assertThat(serialized.slice(40, 40)).isEqualTo(VRF_ROOT);
    final ValidatorPq deserialized = ValidatorPq.SSZ_SCHEMA.sszDeserialize(serialized);
    assertThat(deserialized).isEqualTo(validator);
    assertThat(deserialized.getXmssPublicKey()).isEqualTo(XMSS_PUBLIC_KEY);
  }

  @Test
  void hasNoBlsKey() {
    assertThatThrownBy(validator::getPublicKey).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(validator::getPubkeyBytes).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void blsKeyedValidatorHasNoXmssKeyNorVrfRoot() {
    final Validator blsValidator =
        new DataStructureUtil(TestSpecFactory.createMinimalHeze()).randomValidator();

    assertThatThrownBy(blsValidator::getXmssPublicKey)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(blsValidator::getVrfRoot).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void eachWithChangesOnlyItsField() {
    assertThat(validator.withEffectiveBalance(UInt64.ONE))
        .isEqualTo(copyWith(UInt64.ONE, false, 1, 2, 3, 4, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withSlashed(true))
        .isEqualTo(
            copyWith(
                UInt64.valueOf(32_000_000_000L), true, 1, 2, 3, 4, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withActivationEligibilityEpoch(UInt64.valueOf(9)))
        .isEqualTo(
            copyWith(
                UInt64.valueOf(32_000_000_000L), false, 9, 2, 3, 4, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withActivationEpoch(UInt64.valueOf(9)))
        .isEqualTo(
            copyWith(
                UInt64.valueOf(32_000_000_000L), false, 1, 9, 3, 4, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withExitEpoch(UInt64.valueOf(9)))
        .isEqualTo(
            copyWith(
                UInt64.valueOf(32_000_000_000L), false, 1, 2, 9, 4, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withWithdrawableEpoch(UInt64.valueOf(9)))
        .isEqualTo(
            copyWith(
                UInt64.valueOf(32_000_000_000L), false, 1, 2, 3, 9, Bytes32.repeat((byte) 0x33)));
    assertThat(validator.withWithdrawalCredentials(Bytes32.ZERO))
        .isEqualTo(copyWith(UInt64.valueOf(32_000_000_000L), false, 1, 2, 3, 4, Bytes32.ZERO));
  }

  private static ValidatorPq copyWith(
      final UInt64 effectiveBalance,
      final boolean slashed,
      final long activationEligibilityEpoch,
      final long activationEpoch,
      final long exitEpoch,
      final long withdrawableEpoch,
      final Bytes32 withdrawalCredentials) {
    return new ValidatorPq(
        XMSS_PUBLIC_KEY,
        VRF_ROOT,
        withdrawalCredentials,
        effectiveBalance,
        slashed,
        UInt64.valueOf(activationEligibilityEpoch),
        UInt64.valueOf(activationEpoch),
        UInt64.valueOf(exitEpoch),
        UInt64.valueOf(withdrawableEpoch));
  }
}
