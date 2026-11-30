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

package tech.pegasys.teku.spec.datastructures.epbs.versions.heze;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;

import java.nio.ByteOrder;
import java.util.Collections;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelopeInvariants;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaimSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class OmissionClaimsTest {
  private final DataStructureUtil data = new DataStructureUtil(TestSpecFactory.createMinimalHeze());
  private final SchemaDefinitionsHeze schemas =
      SchemaDefinitionsHeze.required(
          TestSpecFactory.createMinimalHeze().atSlot(ZERO).getSchemaDefinitions());
  private final OmissionClaimSchema claimSchema = new OmissionClaimSchema();

  @Test
  void shouldRoundTripClaimWithUnsignedEvaluationIndex() {
    final Bytes32 hash = data.randomBytes32();
    final OmissionClaim claim = claimSchema.create(hash, UInt64.MAX_VALUE);
    final OmissionClaim decoded = claimSchema.sszDeserialize(claim.sszSerialize());

    assertThat(decoded.getTransactionHash()).isEqualTo(hash);
    assertThat(decoded.getEvaluationIndex()).isEqualTo(UInt64.MAX_VALUE);
    assertThat(claim.sszSerialize().size()).isEqualTo(40);
    assertThat(decoded).isEqualTo(claim);
  }

  @Test
  void shouldBoundClaimsAt4096AndPreserveDuplicates() {
    final OmissionClaim claim = claimSchema.create(data.randomBytes32(), UInt64.ONE);
    final SszList<OmissionClaim> claims =
        schemas.getOmissionClaimsSchema().createFromElements(Collections.nCopies(4096, claim));

    assertThat(schemas.getOmissionClaimsSchema().getMaxLength()).isEqualTo(4096);
    assertThat(schemas.getOmissionClaimsSchema().sszDeserialize(claims.sszSerialize()))
        .containsExactlyElementsOf(claims);
    assertThatThrownBy(
            () ->
                schemas
                    .getOmissionClaimsSchema()
                    .createFromElements(Collections.nCopies(4097, claim)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                schemas
                    .getOmissionClaimsSchema()
                    .sszDeserialize(Bytes.concatenate(claims.sszSerialize(), claim.sszSerialize())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(schemas.getOmissionClaimsSchema().getDefault().hashTreeRoot())
        .isNotEqualTo(Bytes32.ZERO);
  }

  @Test
  void shouldGenerateForkAppropriatePayloadFixtures() {
    assertThat(data.randomPayloadBuildingAttributes(false).inclusionLists()).hasSize(16);
    assertThat(data.randomGetPayloadResponse().getOmissionClaims()).isPresent();
    assertThat(data.randomExecutionPayloadEnvelope().getOmissionClaims())
        .hasValueSatisfying(claims -> assertThat(claims).isNotEmpty());

    final DataStructureUtil gloasData = new DataStructureUtil(TestSpecFactory.createMinimalGloas());
    assertThat(gloasData.randomPayloadBuildingAttributes(false).inclusionLists()).isEmpty();
    assertThat(gloasData.randomGetPayloadResponse().getOmissionClaims()).isEmpty();
  }

  @Test
  void shouldPreserveClaimsAndSigningRootThroughBlindedStorage() {
    final SszList<OmissionClaim> claims =
        schemas
            .getOmissionClaimsSchema()
            .of(
                claimSchema.create(data.randomBytes32(), UInt64.ONE),
                claimSchema.create(data.randomBytes32(), UInt64.valueOf(2)));
    final ExecutionPayloadEnvelope envelope =
        schemas
            .getExecutionPayloadEnvelopeSchema()
            .create(
                data.randomExecutionPayload(),
                data.randomExecutionRequests(),
                UInt64.ONE,
                data.randomBytes32(),
                data.randomBytes32(),
                claims);
    final SignedExecutionPayloadEnvelope signed =
        schemas.getSignedExecutionPayloadEnvelopeSchema().create(envelope, data.randomSignature());
    final SignedBlindedExecutionPayloadEnvelope blinded = signed.blind(schemas);
    final SignedBlindedExecutionPayloadEnvelope stored =
        schemas
            .getSignedBlindedExecutionPayloadEnvelopeSchema()
            .sszDeserialize(blinded.sszSerialize());

    assertThat(
            schemas.getSignedExecutionPayloadEnvelopeSchema().sszDeserialize(signed.sszSerialize()))
        .isEqualTo(signed);
    assertThat(stored.getMessage().getOmissionClaims()).contains(claims);
    assertThat(stored.hashTreeRoot()).isEqualTo(signed.hashTreeRoot());
    assertThat(stored.unblind(schemas, envelope.getPayload())).isEqualTo(signed);
    assertThat(
            ExecutionPayloadEnvelopeInvariants.extractSignedExecutionPayloadEnvelopeSlot(
                signed.sszSerialize()))
        .isEqualTo(envelope.getSlot());
    assertThat(
            ExecutionPayloadEnvelopeInvariants.extractSignedBlindedExecutionPayloadEnvelopeSlot(
                stored.sszSerialize()))
        .isEqualTo(envelope.getSlot());
  }

  @Test
  void shouldKeepGloasEnvelopeWireFormat() {
    final DataStructureUtil gloasData = new DataStructureUtil(TestSpecFactory.createMinimalGloas());
    final SchemaDefinitionsGloas gloasSchemas =
        SchemaDefinitionsGloas.required(
            TestSpecFactory.createMinimalGloas().atSlot(ZERO).getSchemaDefinitions());
    final ExecutionPayloadEnvelope envelope = gloasData.randomExecutionPayloadEnvelope();

    assertThat(envelope.getOmissionClaims()).isEmpty();
    assertThat(gloasSchemas.getExecutionPayloadEnvelopeSchema().getFieldNames()).hasSize(5);
    assertThat(envelope.sszSerialize().getInt(0, ByteOrder.LITTLE_ENDIAN)).isEqualTo(80);
    assertThat(envelope.blind(gloasSchemas).unblind(gloasSchemas, envelope.getPayload()))
        .isEqualTo(envelope);
  }
}
