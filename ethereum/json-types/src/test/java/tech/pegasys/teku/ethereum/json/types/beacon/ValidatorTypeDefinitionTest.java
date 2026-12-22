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

package tech.pegasys.teku.ethereum.json.types.beacon;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.ethereum.json.types.beacon.ValidatorTypeDefinition.VALIDATOR_TYPE;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.ValidatorPhase0;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ValidatorTypeDefinitionTest {

  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalPq());
  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  void writesAPqValidatorAsTheSpecsContainer() throws Exception {
    final ValidatorPq validator = randomValidatorPq();

    final JsonNode json = objectMapper.readTree(JsonUtil.serialize(validator, VALIDATOR_TYPE));

    assertThat(fieldNames(json))
        .containsExactly(
            "version",
            "pubkey",
            "vrf_root",
            "execution_address",
            "max_effective_balance",
            "effective_balance",
            "slashed",
            "activation_eligibility_epoch",
            "activation_epoch",
            "exit_epoch",
            "withdrawable_epoch");
    assertThat(json.get("pubkey").asText())
        .isEqualTo(validator.getXmssPublicKey().toBytes().toHexString());
    assertThat(json.get("vrf_root").asText()).isEqualTo(validator.getVrfRoot().toHexString());
    assertThat(json.get("execution_address").asText())
        .isEqualTo(validator.getExecutionAddress().getWrappedBytes().toHexString());
    // The SSZ container's own JSON, field for field
    assertThat(json)
        .isEqualTo(
            objectMapper.readTree(
                JsonUtil.serialize(validator, ValidatorPq.SSZ_SCHEMA.getJsonTypeDefinition())));
  }

  @Test
  void readsAPqValidatorBack() throws Exception {
    final ValidatorPq validator = randomValidatorPq();

    final Validator parsed =
        JsonUtil.parse(JsonUtil.serialize(validator, VALIDATOR_TYPE), VALIDATOR_TYPE);

    assertThat(parsed).isInstanceOf(ValidatorPq.class).isEqualTo(validator);
  }

  @Test
  void writesAndReadsABlsValidatorAsBefore() throws Exception {
    final Validator validator =
        new DataStructureUtil(TestSpecFactory.createMinimalGloas()).randomValidator();
    final String json = JsonUtil.serialize(validator, VALIDATOR_TYPE);

    assertThat(objectMapper.readTree(json))
        .isEqualTo(
            objectMapper.readTree(
                JsonUtil.serialize(
                    (ValidatorPhase0) validator,
                    ValidatorPhase0.SSZ_SCHEMA.getJsonTypeDefinition())));
    assertThat(JsonUtil.parse(json, VALIDATOR_TYPE))
        .isInstanceOf(ValidatorPhase0.class)
        .isEqualTo(validator);
  }

  private ValidatorPq randomValidatorPq() {
    return new ValidatorPq(
        0,
        dataStructureUtil.randomXmssPublicKey(),
        dataStructureUtil.randomVrfRoot(),
        dataStructureUtil.randomEth1Address(),
        UInt64.valueOf(32_000_000_000L),
        UInt64.valueOf(32_000_000_000L),
        false,
        UInt64.ZERO,
        UInt64.ONE,
        UInt64.MAX_VALUE,
        UInt64.MAX_VALUE);
  }

  private static Iterable<String> fieldNames(final JsonNode json) {
    return json::fieldNames;
  }
}
