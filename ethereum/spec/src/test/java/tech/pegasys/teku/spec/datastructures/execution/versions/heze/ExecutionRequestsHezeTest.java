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

package tech.pegasys.teku.spec.datastructures.execution.versions.heze;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ExecutionRequestsHezeTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsHeze schemaDefinitions =
      SchemaDefinitionsHeze.required(spec.forMilestone(SpecMilestone.HEZE).getSchemaDefinitions());
  private final ExecutionRequestsSchema<?> executionRequestsSchema =
      schemaDefinitions.getExecutionRequestsSchema();
  private final ExecutionRequestsDataCodec codec =
      new ExecutionRequestsDataCodec(executionRequestsSchema);

  private final ValidatorPqRegistrationRequest validatorRequest =
      schemaDefinitions
          .getValidatorPqRegistrationRequestSchema()
          .create(
              new Bytes20(Bytes.repeat((byte) 0x11, 20)),
              dataStructureUtil.randomPublicKey(),
              Bytes.repeat((byte) 0x22, 80),
              0xFEDC);
  private final BuilderPqRegistrationRequest builderRequest =
      schemaDefinitions
          .getBuilderPqRegistrationRequestSchema()
          .create(
              new Bytes20(Bytes.repeat((byte) 0x33, 20)),
              dataStructureUtil.randomPublicKey(),
              Bytes.repeat((byte) 0x44, 40));

  @Test
  void validatorMaterialMustBeExactly80Bytes() {
    for (final int size : List.of(72, 79, 81)) {
      assertThatThrownBy(
              () ->
                  schemaDefinitions
                      .getValidatorPqRegistrationRequestSchema()
                      .create(
                          dataStructureUtil.randomEth1Address(),
                          dataStructureUtil.randomPublicKey(),
                          Bytes.repeat((byte) 1, size),
                          0))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void builderMaterialMustBeExactly40Bytes() {
    for (final int size : List.of(36, 39, 41)) {
      assertThatThrownBy(
              () ->
                  schemaDefinitions
                      .getBuilderPqRegistrationRequestSchema()
                      .create(
                          dataStructureUtil.randomEth1Address(),
                          dataStructureUtil.randomPublicKey(),
                          Bytes.repeat((byte) 1, size)))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void codecRoundTripsAllSevenTypesInOrder() {
    final ExecutionRequests requests = dataStructureUtil.randomExecutionRequests(UInt64.ZERO);
    final List<Bytes> encoded = codec.encode(requests);
    assertThat(encoded)
        .extracting(b -> b.get(0))
        .containsExactly((byte) 0, (byte) 1, (byte) 2, (byte) 3, (byte) 4, (byte) 5, (byte) 6);
    assertThat(codec.decode(encoded)).isEqualTo(requests);
  }

  @Test
  void codecRejectsMalformedPqRequests() {
    final Bytes validator =
        Bytes.concatenate(
            ValidatorPqRegistrationRequest.REQUEST_TYPE_PREFIX, validatorRequest.sszSerialize());
    final Bytes builder =
        Bytes.concatenate(
            BuilderPqRegistrationRequest.REQUEST_TYPE_PREFIX, builderRequest.sszSerialize());
    for (final List<Bytes> encoded :
        List.of(
            List.of(validator, validator),
            List.of(builder, validator),
            List.of(validator.slice(0, validator.size() - 1)),
            List.of(builder.slice(0, builder.size() - 1)),
            List.of(Bytes.of(5)),
            List.of(Bytes.of(6)),
            List.of(Bytes.of(7, 1)))) {
      assertThatThrownBy(() -> codec.decode(encoded)).isInstanceOf(RuntimeException.class);
    }
    assertThat(codec.encode(executionRequestsSchema.getDefault())).isEmpty();
  }

  @Test
  void bothPqRequestListsEnforce1024Limit() {
    final ExecutionRequests requests =
        executionRequestsSchema
            .createBuilder()
            .validatorPqRegistrations(() -> Collections.nCopies(1024, validatorRequest))
            .builderPqRegistrations(() -> Collections.nCopies(1024, builderRequest))
            .build();
    assertThat(codec.decode(codec.encode(requests))).isEqualTo(requests);
    assertThatThrownBy(
            () ->
                executionRequestsSchema
                    .createBuilder()
                    .builderPqRegistrations(() -> Collections.nCopies(1025, builderRequest))
                    .build())
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  void requestSszSizesMatchPredeployRecords() {
    final Bytes serializedValidatorRequest = validatorRequest.sszSerialize();
    assertThat(serializedValidatorRequest.size()).isEqualTo(150);
    assertThat(serializedValidatorRequest.slice(148)).isEqualTo(Bytes.of(0xDC, 0xFE));
    assertThat(builderRequest.sszSerialize().size()).isEqualTo(108);
  }

  @Test
  void schemaIsHezeWithSevenFields() {
    assertThat(executionRequestsSchema).isInstanceOf(ExecutionRequestsSchemaHeze.class);
    assertThat(executionRequestsSchema.getFieldsCount()).isEqualTo(7);
  }

  @Test
  void emptyRootDiffersFromGloas() {
    // ExecutionRequests is a ProgressiveContainer, so adding fields changes the root even when
    // the extra lists are empty. This is the fork-boundary issue noted in heze/fork.md.
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final ExecutionRequests gloasEmpty =
        gloasSpec
            .getGenesisSchemaDefinitions()
            .toVersionElectra()
            .orElseThrow()
            .getExecutionRequestsSchema()
            .getDefault();
    final ExecutionRequests hezeEmpty = executionRequestsSchema.getDefault();
    assertThat(hezeEmpty.hashTreeRoot()).isNotEqualTo(gloasEmpty.hashTreeRoot());
  }

  @Test
  void codecRoundTripWithPqRequests() {
    final ExecutionRequests requests =
        executionRequestsSchema
            .createBuilder()
            .validatorPqRegistrations(() -> List.of(validatorRequest))
            .builderPqRegistrations(() -> List.of(builderRequest))
            .build();

    final List<Bytes> encoded = codec.encode(requests);
    assertThat(encoded).hasSize(2);
    assertThat(encoded.get(0).get(0)).isEqualTo(ValidatorPqRegistrationRequest.REQUEST_TYPE);
    assertThat(encoded.get(1).get(0)).isEqualTo(BuilderPqRegistrationRequest.REQUEST_TYPE);

    final ExecutionRequests decoded = codec.decode(encoded);
    assertThat(decoded).isEqualTo(requests);
    assertThat(decoded.getValidatorPqRegistrations()).containsExactly(validatorRequest);
    assertThat(decoded.getBuilderPqRegistrations()).containsExactly(builderRequest);
  }

  @Test
  void decodeRejectsTooManyValidatorPqRegistrations() {
    final int max =
        spec.getGenesisSpecConfig()
            .toVersionHeze()
            .orElseThrow()
            .getMaxValidatorPqRegistrationRequestsPerPayload();
    final Bytes oneRequest = validatorRequest.sszSerialize();
    final Bytes[] tooMany = new Bytes[max + 1];
    Arrays.fill(tooMany, oneRequest);
    final Bytes encoded =
        Bytes.concatenate(
            ValidatorPqRegistrationRequest.REQUEST_TYPE_PREFIX, Bytes.concatenate(tooMany));

    assertThatThrownBy(() -> codec.decode(List.of(encoded))).isInstanceOf(Exception.class);
  }

  @Test
  void gloasCodecRejectsPqRequestTypes() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final ExecutionRequestsDataCodec gloasCodec =
        new ExecutionRequestsDataCodec(
            gloasSpec
                .getGenesisSchemaDefinitions()
                .toVersionElectra()
                .orElseThrow()
                .getExecutionRequestsSchema());
    final Bytes encoded =
        Bytes.concatenate(
            ValidatorPqRegistrationRequest.REQUEST_TYPE_PREFIX, validatorRequest.sszSerialize());
    assertThatThrownBy(() -> gloasCodec.decode(List.of(encoded)))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
