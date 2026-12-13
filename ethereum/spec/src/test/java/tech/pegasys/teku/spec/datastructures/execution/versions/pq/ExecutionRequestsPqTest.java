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

package tech.pegasys.teku.spec.datastructures.execution.versions.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssPublicKey;

class ExecutionRequestsPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ExecutionRequestsSchemaPq schema =
      new ExecutionRequestsSchemaPq(
          spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions().getSchemaRegistry(),
          "ExecutionRequestsPq");
  private final XmssPublicKey xmssKey = XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 36));

  @Test
  void hasTheTenRequestListsInTypeOrder() {
    assertThat(schema.getFieldNames())
        .containsExactly(
            "deposits",
            "withdrawals",
            "consolidations",
            "builder_deposits",
            "builder_exits",
            "validator_pq_registrations",
            "builder_pq_registrations",
            "validator_preregistrations",
            "builder_preregistrations",
            "voluntary_exits");
    assertThat(
            List.of(
                ValidatorPqRegistrationRequest.REQUEST_TYPE,
                BuilderPqRegistrationRequest.REQUEST_TYPE,
                ValidatorPreregistrationRequest.REQUEST_TYPE,
                BuilderPreregistrationRequest.REQUEST_TYPE,
                VoluntaryExitRequest.REQUEST_TYPE))
        .containsExactly((byte) 5, (byte) 6, (byte) 7, (byte) 8, (byte) 9);
  }

  @Test
  void encodesEachNonEmptyListWithItsTypeAndDecodesItBack() {
    final ExecutionRequestsPq requests = allTypes();

    final List<Bytes> encoded = schema.encodeRequests(requests);

    assertThat(encoded).hasSize(10);
    for (int requestType = 0; requestType < 10; requestType++) {
      assertThat(encoded.get(requestType).get(0)).isEqualTo((byte) requestType);
    }
    assertThat(encoded.get(9))
        .isEqualTo(Bytes.concatenate(VoluntaryExitRequest.REQUEST_TYPE_PREFIX, xmssKey.toBytes()));
    assertThat(schema.decodeRequests(encoded)).isEqualTo(requests);
  }

  @Test
  void leavesEmptyListsOut() {
    final ExecutionRequestsPq requests =
        schema.createBuilder().voluntaryExits(List.of(new VoluntaryExitRequest(xmssKey))).build();

    assertThat(schema.encodeRequests(requests))
        .containsExactly(
            Bytes.concatenate(VoluntaryExitRequest.REQUEST_TYPE_PREFIX, xmssKey.toBytes()));
    assertThat(schema.encodeRequests(schema.empty())).isEmpty();
    assertThat(schema.decodeRequests(List.of())).isEqualTo(schema.empty());
  }

  @Test
  void theCodecOfThePqSchemaUsesIt() {
    final ExecutionRequestsDataCodec codec = new ExecutionRequestsDataCodec(schema);
    final ExecutionRequestsPq requests = allTypes();

    assertThat(codec.encode(requests)).isEqualTo(schema.encodeRequests(requests));
    assertThat(codec.decode(codec.encode(requests))).isEqualTo(requests);
  }

  @Test
  void rejectsAnUnknownType() {
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.of(10, 1))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid execution request type");
  }

  @Test
  void rejectsEmptyData() {
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.of(9))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Empty data");
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.EMPTY)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsTypesOutOfStrictlyAscendingOrder() {
    final Bytes exit =
        Bytes.concatenate(VoluntaryExitRequest.REQUEST_TYPE_PREFIX, xmssKey.toBytes());
    final Bytes builderPreregistration =
        Bytes.concatenate(
            BuilderPreregistrationRequest.REQUEST_TYPE_PREFIX,
            new BuilderPreregistrationRequest(xmssKey, dataStructureUtil.randomBytes32())
                .sszSerialize());

    assertThat(schema.decodeRequests(List.of(builderPreregistration, exit)).getVoluntaryExits())
        .hasSize(1);
    assertThatThrownBy(() -> schema.decodeRequests(List.of(exit, builderPreregistration)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
    assertThatThrownBy(() -> schema.decodeRequests(List.of(exit, exit)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
  }

  private ExecutionRequestsPq allTypes() {
    return schema
        .createBuilder()
        .deposits(List.of(dataStructureUtil.randomDepositRequest()))
        .withdrawals(List.of(dataStructureUtil.randomWithdrawalRequest()))
        .consolidations(List.of(dataStructureUtil.randomConsolidationRequest()))
        .builderDeposits(() -> List.of(dataStructureUtil.randomBuilderDepositRequest()))
        .builderExits(() -> List.of(dataStructureUtil.randomBuilderExitRequest()))
        .validatorPqRegistrations(
            List.of(
                new ValidatorPqRegistrationRequest(
                    dataStructureUtil.randomBytes20(),
                    dataStructureUtil.randomPublicKey(),
                    Bytes.repeat((byte) 0x22, 72))))
        .builderPqRegistrations(
            List.of(
                new BuilderPqRegistrationRequest(
                    dataStructureUtil.randomBytes20(),
                    dataStructureUtil.randomPublicKey(),
                    Bytes.repeat((byte) 0x33, 36))))
        .validatorPreregistrations(
            List.of(
                new ValidatorPreregistrationRequest(
                    xmssKey, dataStructureUtil.randomBytes32(), Bytes.repeat((byte) 0x44, 36))))
        .builderPreregistrations(
            List.of(new BuilderPreregistrationRequest(xmssKey, dataStructureUtil.randomBytes32())))
        .voluntaryExits(List.of(new VoluntaryExitRequest(xmssKey)))
        .build();
  }
}
