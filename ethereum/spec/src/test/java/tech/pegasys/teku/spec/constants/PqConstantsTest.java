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
    assertThat(PqConstants.XMSS_SIGNATURE_SIZE).isEqualTo(1894);
    assertThat(PqConstants.XMSS_PUBKEY_SIZE).isEqualTo(36);
    assertThat(Domain.ORBIT).isEqualTo(Bytes4.fromHexString("0x12000000"));
    assertThat(PqConstants.VRF_TREE_DEPTH).isEqualTo(32);
    assertThat(PqConstants.VRF_LEAF_DOMAIN).isEqualTo(Bytes.fromHexString("0x5652465f4c454146"));
    assertThat(PqConstants.XMSS_DEPOSIT_PREFIX).isEqualTo(Bytes.wrap(new byte[12]));
    assertThat(PqConstants.LEGACY_XMSS_PUBKEY_DOMAIN).isEqualTo(Bytes.fromHexString("0x00"));
    assertThat(PqConstants.LEGACY_VRF_ROOT_DOMAIN).isEqualTo(Bytes.fromHexString("0x01"));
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
  void weightsSumToTheDenominatorWithNoSyncReward() {
    assertThat(
            PqConstants.TIMELY_SOURCE_WEIGHT
                .plus(PqConstants.TIMELY_TARGET_WEIGHT)
                .plus(PqConstants.TIMELY_HEAD_WEIGHT)
                .plus(PqConstants.SYNC_REWARD_WEIGHT)
                .plus(PqConstants.PROPOSER_WEIGHT))
        .isEqualTo(WEIGHT_DENOMINATOR);
    assertThat(PqConstants.SYNC_REWARD_WEIGHT).isEqualTo(UInt64.ZERO);
    // The proposer's share of what attesters earn is unchanged: 8 / (64 - 8)
    assertThat(WEIGHT_DENOMINATOR.minus(PqConstants.PROPOSER_WEIGHT))
        .isEqualTo(WEIGHT_DENOMINATOR.minus(IncentivizationWeights.PROPOSER_WEIGHT));
  }
}
