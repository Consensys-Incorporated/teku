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
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ExecutionRequestsPqTest {
  private static final UInt64 HEZE_SLOT = UInt64.ZERO;
  private static final UInt64 IZAR_SLOT = UInt64.valueOf(8);

  private final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ExecutionRequestsSchemaPq schema =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions())
          .getExecutionRequestsSchemaPq();
  private final ExecutionRequestsPq requests =
      ExecutionRequestsPq.required(dataStructureUtil.randomExecutionRequests(IZAR_SLOT));
  private final Bytes validatorDeposits =
      Bytes.concatenate(
          ValidatorDepositRequest.REQUEST_TYPE_PREFIX,
          requests.getValidatorDeposits().get(0).sszSerialize());
  private final Bytes builderDeposits =
      Bytes.concatenate(
          BuilderDepositRequestPq.REQUEST_TYPE_PREFIX,
          requests.getBuilderDepositsPq().get(0).sszSerialize());

  @Test
  void hasTheNineRequestListsInTypeOrder() {
    assertThat(schema.getFieldNames())
        .containsExactly(
            "deposits",
            "withdrawals",
            "consolidations",
            "legacy_builder_deposits",
            "builder_exits",
            "validator_pq_registrations",
            "builder_pq_registrations",
            "validator_deposits",
            "builder_deposits");
    assertThat(ValidatorDepositRequest.REQUEST_TYPE).isEqualTo((byte) 7);
    assertThat(BuilderDepositRequestPq.REQUEST_TYPE).isEqualTo((byte) 8);
  }

  @Test
  void theCodecEncodesEachListWithItsTypeAndDecodesItBack() {
    final ExecutionRequestsDataCodec codec = new ExecutionRequestsDataCodec(schema);

    final List<Bytes> encoded = codec.encode(requests);

    assertThat(encoded).hasSize(9);
    for (int requestType = 0; requestType < 9; requestType++) {
      assertThat(encoded.get(requestType).get(0)).isEqualTo((byte) requestType);
    }
    assertThat(encoded.get(7)).isEqualTo(validatorDeposits);
    assertThat(encoded.get(8)).isEqualTo(builderDeposits);
    assertThat(codec.decode(encoded)).isEqualTo(requests);
  }

  @Test
  void leavesEmptyListsOut() {
    final ExecutionRequestsPq onlyBuilderDeposits =
        schema.createBuilder().builderDepositsPq(requests.getBuilderDepositsPq()).build();

    assertThat(schema.encodeRequests(onlyBuilderDeposits)).containsExactly(builderDeposits);
    assertThat(schema.decodeRequests(List.of(builderDeposits))).isEqualTo(onlyBuilderDeposits);
    assertThat(schema.encodeRequests(schema.empty())).isEmpty();
    assertThat(schema.decodeRequests(List.of())).isEqualTo(schema.empty());
  }

  @Test
  void rejectsAnUnknownType() {
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.of(9, 1))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid execution request type");
  }

  @Test
  void rejectsEmptyData() {
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.of(8))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Empty data");
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.EMPTY)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsTypesOutOfStrictlyAscendingOrder() {
    assertThat(schema.decodeRequests(List.of(validatorDeposits, builderDeposits)))
        .extracting(ExecutionRequestsPq::getValidatorDeposits)
        .isEqualTo(requests.getValidatorDeposits());
    assertThatThrownBy(() -> schema.decodeRequests(List.of(builderDeposits, validatorDeposits)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
    assertThatThrownBy(() -> schema.decodeRequests(List.of(validatorDeposits, validatorDeposits)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
  }

  @Test
  void hezesRequestsKeepTheirRootAsThePreForkRoot() {
    final ExecutionRequests hezeRequests = dataStructureUtil.randomExecutionRequests(HEZE_SLOT);

    final ExecutionRequestsPq converted = schema.fromPreFork(hezeRequests);

    assertThat(converted.getDeposits()).isEqualTo(hezeRequests.getDeposits());
    assertThat(converted.getWithdrawals()).isEqualTo(hezeRequests.getWithdrawals());
    assertThat(converted.getConsolidations()).isEqualTo(hezeRequests.getConsolidations());
    assertThat(converted.getBuilderDeposits()).isEqualTo(hezeRequests.getBuilderDeposits());
    assertThat(converted.getBuilderExits()).isEqualTo(hezeRequests.getBuilderExits());
    assertThat(converted.getValidatorPqRegistrations())
        .isEqualTo(hezeRequests.getValidatorPqRegistrations());
    assertThat(converted.getBuilderPqRegistrations())
        .isEqualTo(hezeRequests.getBuilderPqRegistrations());
    assertThat(converted.getValidatorDeposits()).isEmpty();
    assertThat(converted.getBuilderDepositsPq()).isEmpty();
    assertThat(schema.computePreForkRoot(converted)).isEqualTo(hezeRequests.hashTreeRoot());
    assertThat(converted.hashTreeRoot()).isNotEqualTo(hezeRequests.hashTreeRoot());
  }
}
