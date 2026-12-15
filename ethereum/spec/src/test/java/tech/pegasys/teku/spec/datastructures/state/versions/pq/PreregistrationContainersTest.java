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

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.xmss.XmssPublicKey;

class PreregistrationContainersTest {

  private static final XmssPublicKey KEY = XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 40));
  private static final Bytes32 CREDENTIALS = Bytes32.repeat((byte) 0x22);
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x33, 40);
  private static final UInt64 EXPIRY = UInt64.valueOf(7);

  @Test
  void validatorPreregistration() {
    final ValidatorPreregistration preregistration =
        new ValidatorPreregistration(KEY, CREDENTIALS, VRF_ROOT, EXPIRY);

    assertThat(ValidatorPreregistration.SSZ_SCHEMA.getFieldNames())
        .containsExactly("pubkey", "withdrawal_credentials", "vrf_root", "expiry_epoch");
    assertThat(preregistration.getXmssPublicKey()).isEqualTo(KEY);
    assertThat(preregistration.getWithdrawalCredentials()).isEqualTo(CREDENTIALS);
    assertThat(preregistration.getVrfRoot()).isEqualTo(VRF_ROOT);
    assertThat(preregistration.getExpiryEpoch()).isEqualTo(EXPIRY);
    assertThat(ValidatorPreregistration.SSZ_SCHEMA.sszDeserialize(preregistration.sszSerialize()))
        .isEqualTo(preregistration);
  }

  @Test
  void builderPreregistration() {
    final BuilderPreregistration preregistration =
        new BuilderPreregistration(KEY, CREDENTIALS, EXPIRY);

    assertThat(BuilderPreregistration.SSZ_SCHEMA.getFieldNames())
        .containsExactly("pubkey", "withdrawal_credentials", "expiry_epoch");
    assertThat(preregistration.getXmssPublicKey()).isEqualTo(KEY);
    assertThat(preregistration.getWithdrawalCredentials()).isEqualTo(CREDENTIALS);
    assertThat(preregistration.getExpiryEpoch()).isEqualTo(EXPIRY);
    assertThat(BuilderPreregistration.SSZ_SCHEMA.sszDeserialize(preregistration.sszSerialize()))
        .isEqualTo(preregistration);
  }

  @Test
  void validatorPreregistrationRequest() {
    final ValidatorPreregistrationRequest request =
        new ValidatorPreregistrationRequest(KEY, CREDENTIALS, VRF_ROOT);

    assertThat(ValidatorPreregistrationRequest.SSZ_SCHEMA.getFieldNames())
        .containsExactly("pubkey", "withdrawal_credentials", "vrf_root");
    assertThat(request.sszSerialize())
        .isEqualTo(Bytes.concatenate(KEY.toBytes(), CREDENTIALS, VRF_ROOT));
    assertThat(ValidatorPreregistrationRequest.SSZ_SCHEMA.sszDeserialize(request.sszSerialize()))
        .isEqualTo(request);
  }

  @Test
  void builderPreregistrationRequest() {
    final BuilderPreregistrationRequest request =
        new BuilderPreregistrationRequest(KEY, CREDENTIALS);

    assertThat(BuilderPreregistrationRequest.SSZ_SCHEMA.getFieldNames())
        .containsExactly("pubkey", "withdrawal_credentials");
    assertThat(request.sszSerialize()).isEqualTo(Bytes.concatenate(KEY.toBytes(), CREDENTIALS));
    assertThat(BuilderPreregistrationRequest.SSZ_SCHEMA.sszDeserialize(request.sszSerialize()))
        .isEqualTo(request);
  }

  @Test
  void voluntaryExitRequestIsTheKeyAlone() {
    final VoluntaryExitRequest request = new VoluntaryExitRequest(KEY);

    assertThat(VoluntaryExitRequest.SSZ_SCHEMA.getFieldNames()).containsExactly("pubkey");
    assertThat(request.sszSerialize()).isEqualTo(KEY.toBytes());
    assertThat(request.getXmssPublicKey()).isEqualTo(KEY);
  }
}
