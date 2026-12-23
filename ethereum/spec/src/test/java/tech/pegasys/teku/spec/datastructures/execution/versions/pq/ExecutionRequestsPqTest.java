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
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssPublicKey;

class ExecutionRequestsPqTest {

  // One request in each of Heze's seven lists, each field repeating a byte, from consensus-specs
  // v1.7.2
  private static final String PRE_FORK_REQUESTS =
      "0x"
          + "24000000e400000030010000a40100005c020000a002000036030000a2030000a20300000101"
          + "0101010101010101010101010101010101010101010101010101010101010101010101010101"
          + "0101010101010101020202020202020202020202020202020202020202020202020202020202"
          + "0202004059730700000003030303030303030303030303030303030303030303030303030303"
          + "0303030303030303030303030303030303030303030303030303030303030303030303030303"
          + "0303030303030303030303030303030303030303030303030303030303030700000000000000"
          + "0404040404040404040404040404040404040404050505050505050505050505050505050505"
          + "0505050505050505050505050505050505050505050505050505050505050900000000000000"
          + "0606060606060606060606060606060606060606070707070707070707070707070707070707"
          + "0707070707070707070707070707070707070707070707070707070707070808080808080808"
          + "0808080808080808080808080808080808080808080808080808080808080808080808080808"
          + "0808090909090909090909090909090909090909090909090909090909090909090909090909"
          + "0909090909090909090909090a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"
          + "0a0a0a0a0a0a0b000000000000000c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"
          + "0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"
          + "0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0d0d0d0d"
          + "0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e"
          + "0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0f0f0f0f0f0f0f0f0f0f0f0f"
          + "0f0f0f0f0f0f0f0f101010101010101010101010101010101010101010101010101010101010"
          + "1010101010101010101010101010101010101111111111111111111111111111111111111111"
          + "1111111111111111111111111111111111111111111111111111111111111111111111111111"
          + "1111111111111111111111111111111111111111111140001212121212121212121212121212"
          + "1212121212121313131313131313131313131313131313131313131313131313131313131313"
          + "1313131313131313131313131313131314141414141414141414141414141414141414141414"
          + "141414141414141414141414141414141414";

  // The same requests and a voluntary exit
  private static final String PQ_REQUESTS =
      "0x"
          + "24000000e400000030010000a40100005c020000a002000036030000a2030000ca0300000101"
          + "0101010101010101010101010101010101010101010101010101010101010101010101010101"
          + "0101010101010101020202020202020202020202020202020202020202020202020202020202"
          + "0202004059730700000003030303030303030303030303030303030303030303030303030303"
          + "0303030303030303030303030303030303030303030303030303030303030303030303030303"
          + "0303030303030303030303030303030303030303030303030303030303030700000000000000"
          + "0404040404040404040404040404040404040404050505050505050505050505050505050505"
          + "0505050505050505050505050505050505050505050505050505050505050900000000000000"
          + "0606060606060606060606060606060606060606070707070707070707070707070707070707"
          + "0707070707070707070707070707070707070707070707070707070707070808080808080808"
          + "0808080808080808080808080808080808080808080808080808080808080808080808080808"
          + "0808090909090909090909090909090909090909090909090909090909090909090909090909"
          + "0909090909090909090909090a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"
          + "0a0a0a0a0a0a0b000000000000000c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"
          + "0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"
          + "0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0d0d0d0d"
          + "0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e"
          + "0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0e0f0f0f0f0f0f0f0f0f0f0f0f"
          + "0f0f0f0f0f0f0f0f101010101010101010101010101010101010101010101010101010101010"
          + "1010101010101010101010101010101010101111111111111111111111111111111111111111"
          + "1111111111111111111111111111111111111111111111111111111111111111111111111111"
          + "1111111111111111111111111111111111111111111140001212121212121212121212121212"
          + "1212121212121313131313131313131313131313131313131313131313131313131313131313"
          + "1313131313131313131313131313131314141414141414141414141414141414141414141414"
          + "1414141414141414141414141414141414141515151515151515151515151515151515151515"
          + "1515151515151515151515151515151515151515";

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsHeze hezeSchemas =
      SchemaDefinitionsHeze.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final ExecutionRequestsSchemaPq schema =
      new ExecutionRequestsSchemaPq(
          spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry(),
          "ExecutionRequestsPq");
  private final XmssPublicKey xmssKey = XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 40));

  @Test
  void hasTheNineRequestListsInTypeOrder() {
    assertThat(schema.getFieldNames())
        .containsExactly(
            "deposits",
            "withdrawals",
            "consolidations",
            "builder_deposits",
            "builder_exits",
            "validator_pq_registrations",
            "builder_pq_registrations",
            "voluntary_exits",
            "sweep_thresholds");
    assertThat(
            List.of(
                ValidatorPqRegistrationRequest.REQUEST_TYPE,
                BuilderPqRegistrationRequest.REQUEST_TYPE,
                VoluntaryExitRequest.REQUEST_TYPE,
                SetSweepThresholdRequest.REQUEST_TYPE))
        .containsExactly((byte) 5, (byte) 6, (byte) 7, (byte) 8);
  }

  @Test
  void encodesEachNonEmptyListWithItsTypeAndDecodesItBack() {
    final ExecutionRequestsPq requests = allTypes();

    final List<Bytes> encoded = schema.encodeRequests(requests);

    assertThat(encoded).hasSize(9);
    for (int requestType = 0; requestType < 9; requestType++) {
      assertThat(encoded.get(requestType).get(0)).isEqualTo((byte) requestType);
    }
    assertThat(encoded.get(7))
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
    assertThatThrownBy(() -> schema.decodeRequests(List.of(Bytes.of(11, 1))))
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
    final Bytes exit =
        Bytes.concatenate(VoluntaryExitRequest.REQUEST_TYPE_PREFIX, xmssKey.toBytes());
    final Bytes sweepThreshold =
        Bytes.concatenate(
            SetSweepThresholdRequest.REQUEST_TYPE_PREFIX,
            new SetSweepThresholdRequest(
                    dataStructureUtil.randomBytes20(), xmssKey, UInt64.valueOf(64_000_000_000L))
                .sszSerialize());

    assertThat(schema.decodeRequests(List.of(exit, sweepThreshold)).getVoluntaryExits()).hasSize(1);
    assertThatThrownBy(() -> schema.decodeRequests(List.of(sweepThreshold, exit)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
    assertThatThrownBy(() -> schema.decodeRequests(List.of(exit, exit)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("strictly ascending");
  }

  @Test
  void preForkRootIsTheRootOfHezesSevenLists() {
    final ExecutionRequestsPq preFork =
        schema.sszDeserialize(Bytes.fromHexString(PRE_FORK_REQUESTS));
    final ExecutionRequestsPq withExit = schema.sszDeserialize(Bytes.fromHexString(PQ_REQUESTS));
    final Bytes32 preForkRoot =
        Bytes32.fromHexString("0x4e544f648e405b1cec9deaac2d8dab4f0b94de4e1d86eb1e01ed71910ae616da");

    assertThat(schema.computePreForkRoot(preFork)).isEqualTo(preForkRoot);
    assertThat(preFork.hashTreeRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xeae301fe6e1c93baf25e424efce1ed1f2f615cb15e7c59c5df4493c6259195e3"));
    // Heze's type has no voluntary exits, so the pre-fork root leaves them out
    assertThat(schema.computePreForkRoot(withExit)).isEqualTo(preForkRoot);
    assertThat(withExit.hashTreeRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xde8feea428885344f713e0977ca69b48fff7373cfa4d138a792f13a5759c44d2"));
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
            () ->
                List.of(
                    hezeSchemas
                        .getValidatorPqRegistrationRequestSchema()
                        .create(
                            dataStructureUtil.randomBytes20(),
                            dataStructureUtil.randomPublicKey(),
                            Bytes.repeat((byte) 0x22, 80),
                            64)))
        .builderPqRegistrations(
            () ->
                List.of(
                    hezeSchemas
                        .getBuilderPqRegistrationRequestSchema()
                        .create(
                            dataStructureUtil.randomBytes20(),
                            dataStructureUtil.randomPublicKey(),
                            Bytes.repeat((byte) 0x33, 40))))
        .voluntaryExits(List.of(new VoluntaryExitRequest(xmssKey)))
        .sweepThresholds(
            List.of(
                new SetSweepThresholdRequest(
                    dataStructureUtil.randomBytes20(), xmssKey, UInt64.valueOf(64_000_000_000L))))
        .build();
  }
}
