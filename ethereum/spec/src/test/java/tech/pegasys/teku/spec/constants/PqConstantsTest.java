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

package tech.pegasys.teku.spec.constants;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.constants.IncentivizationWeights.WEIGHT_DENOMINATOR;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssConstants;

class PqConstantsTest {

  // consensus-specs pq-orbit, specs/_features/pq/beacon-chain.md and validator.md
  @Test
  void valuesAreTheSpecs() {
    assertThat(PqConstants.XMSS_SIGNATURE_SIZE).isEqualTo(2264);
    assertThat(PqConstants.XMSS_PUBKEY_SIZE).isEqualTo(40);
    assertThat(Domain.ORBIT).isEqualTo(Bytes4.fromHexString("0x12000000"));
    assertThat(PqConstants.VRF_TREE_DEPTH).isEqualTo(32);
    assertThat(PqConstants.VRF_LEAF_DOMAIN).isEqualTo(Bytes.fromHexString("0x5652465f4c454146"));
    assertThat(PqConstants.XMSS_DEPOSIT_PREFIX).isEqualTo(Bytes.wrap(new byte[8]));
    assertThat(PqConstants.LEGACY_VRF_ROOT_DOMAIN).isEqualTo(Bytes.fromHexString("0x01"));
    assertThat(PqConstants.LEGACY_DEPOSIT_PUBKEY_DOMAIN).isEqualTo(Bytes.fromHexString("0x02"));
    assertThat(PqConstants.BLS_VALIDATOR_VERSION).isEqualTo(0);
    assertThat(PqConstants.ETH1_VALIDATOR_VERSION).isEqualTo(1);
    assertThat(PqConstants.COMPOUNDING_VALIDATOR_VERSION).isEqualTo(2);
    assertThat(PqConstants.PQ_VALIDATOR_VERSION).isEqualTo(3);
    assertThat(PqConstants.VRF_NODE_SIZE).isEqualTo(40);
    assertThat(PqConstants.ZERO_VRF_ROOT).isEqualTo(Bytes.wrap(new byte[40]));
    assertThat(PqConstants.VRF_SECRET_DOMAIN)
        .isEqualTo(Bytes.fromHexString("0x5652465f534543524554"));
    assertThat(PqConstants.VRF_SECRET_BATCH_SIZE).isEqualTo(1024);
    assertThat(PqConstants.XMSS_KEY_LEAVES).isEqualTo(UInt64.valueOf(4_294_967_296L));
  }

  @Test
  void sizesMatchTheLibrary() {
    assertThat(PqConstants.XMSS_SIGNATURE_SIZE).isEqualTo(XmssConstants.SIGNATURE_SIZE);
    assertThat(PqConstants.XMSS_PUBKEY_SIZE).isEqualTo(XmssConstants.PUBLIC_KEY_SIZE);
  }

  @Test
  void weightsSumToTheDenominatorWithoutTheSyncReward() {
    assertThat(PqConstants.TIMELY_SOURCE_WEIGHT_IZAR).isEqualTo(UInt64.valueOf(15));
    assertThat(PqConstants.TIMELY_HEAD_WEIGHT_IZAR).isEqualTo(UInt64.valueOf(15));
    assertThat(
            PqConstants.PARTICIPATION_FLAG_WEIGHTS_IZAR.stream()
                .reduce(UInt64.ZERO, UInt64::plus)
                .plus(IncentivizationWeights.PROPOSER_WEIGHT))
        .isEqualTo(WEIGHT_DENOMINATOR);
    assertThat(PqConstants.PARTICIPATION_FLAG_WEIGHTS_IZAR.get(1))
        .isEqualTo(IncentivizationWeights.TIMELY_TARGET_WEIGHT);
  }
}
