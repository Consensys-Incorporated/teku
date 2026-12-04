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

package tech.pegasys.teku.ethereum.json.types;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionCache;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class EthereumTypesTest {
  private final Spec spec = TestSpecFactory.createMinimalBellatrix();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Spec slotSpec = TestSpecFactory.createMinimalWithElectraForkEpoch(UInt64.ONE);
  private final SchemaDefinitionCache schemaDefinitionCache = new SchemaDefinitionCache(slotSpec);

  @Test
  void shouldDeserializeBLSSignatureFromString() {
    final BLSSignature signature = dataStructureUtil.randomSignature();
    final String serialized = signature.toString();
    assertThat(EthereumTypes.SIGNATURE_TYPE.deserializeFromString(serialized)).isEqualTo(signature);
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0})
  void slotBasedSelector_shouldSelectSchemaAtElectraBoundary(final int offset) throws Exception {
    final UInt64 forkSlot = slotSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 slot = offset < 0 ? forkSlot.minus(1) : forkSlot;
    final String json = "{\"attestation_1\":{\"data\":{\"slot\":\"" + slot + "\"}}}";

    assertThat(
            EthereumTypes.slotBasedSelector(
                json,
                schemaDefinitionCache,
                SchemaDefinitions::getAttesterSlashingSchema,
                "attestation_1",
                "data",
                "slot"))
        .isSameAs(
            slotSpec
                .atSlot(slot)
                .getSchemaDefinitions()
                .getAttesterSlashingSchema()
                .getJsonTypeDefinition());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"message\":{\"slot\":\"0\"}}",
        "{\"signed_block\":{\"message\":{\"slot\":\"0\"}}}"
      })
  void slotBasedSelector_shouldSupportAlternativePaths(final String json) throws Exception {
    assertThat(
            EthereumTypes.slotBasedSelector(
                json,
                schemaDefinitionCache,
                SchemaDefinitions::getSignedBlockContainerSchema,
                List.of(List.of("message", "slot"), List.of("signed_block", "message", "slot"))))
        .isSameAs(
            slotSpec
                .atSlot(UInt64.ZERO)
                .getSchemaDefinitions()
                .getSignedBlockContainerSchema()
                .getJsonTypeDefinition());
  }

  @Test
  void slotBasedSelector_shouldFallBackWhenSlotIsMissingFromFirstObject() throws Exception {
    final UInt64 forkSlot = slotSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final String json =
        "{\"message\":{},\"slot\":\"0\",\"signed_block\":{\"message\":{\"slot\":\""
            + forkSlot
            + "\"}}}";

    assertThat(
            EthereumTypes.slotBasedSelector(
                json,
                schemaDefinitionCache,
                SchemaDefinitions::getSignedBlockContainerSchema,
                List.of(List.of("message", "slot"), List.of("signed_block", "message", "slot"))))
        .isSameAs(
            slotSpec
                .atSlot(forkSlot)
                .getSchemaDefinitions()
                .getSignedBlockContainerSchema()
                .getJsonTypeDefinition());
  }

  @Test
  void slotBasedSelector_shouldPreferFirstMatchingPath() throws Exception {
    final UInt64 forkSlot = slotSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final String json =
        "{\"message\":{\"slot\":\"0\"},\"signed_block\":{\"message\":{\"slot\":\""
            + forkSlot
            + "\"}}}";

    assertThat(
            EthereumTypes.slotBasedSelector(
                json,
                schemaDefinitionCache,
                SchemaDefinitions::getAttesterSlashingSchema,
                List.of(List.of("message", "slot"), List.of("signed_block", "message", "slot"))))
        .isSameAs(
            slotSpec
                .atSlot(UInt64.ZERO)
                .getSchemaDefinitions()
                .getAttesterSlashingSchema()
                .getJsonTypeDefinition());
  }

  @Test
  void slotBasedSelector_shouldRejectMissingSlot() {
    assertThatThrownBy(
            () ->
                EthereumTypes.slotBasedSelector(
                    "{}",
                    schemaDefinitionCache,
                    SchemaDefinitions::getAttesterSlashingSchema,
                    "attestation_1",
                    "data",
                    "slot"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Could not locate slot in JSON data");
  }

  @ParameterizedTest
  @ValueSource(strings = {"{", "[]", "{\"attestation_1\":null}"})
  void slotBasedSelector_shouldRejectMalformedInput(final String json) {
    assertThatThrownBy(
            () ->
                EthereumTypes.slotBasedSelector(
                    json,
                    schemaDefinitionCache,
                    SchemaDefinitions::getAttesterSlashingSchema,
                    "attestation_1",
                    "data",
                    "slot"))
        .isInstanceOf(JsonProcessingException.class);
  }

  @Test
  void slotBasedSelector_shouldNotFallBackFromInvalidSlot() {
    assertThatThrownBy(
            () ->
                EthereumTypes.slotBasedSelector(
                    "{\"message\":{\"slot\":\"invalid\"},\"signed_block\":{\"message\":{\"slot\":\"0\"}}}",
                    schemaDefinitionCache,
                    SchemaDefinitions::getSignedBlockContainerSchema,
                    List.of(
                        List.of("message", "slot"), List.of("signed_block", "message", "slot"))))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
