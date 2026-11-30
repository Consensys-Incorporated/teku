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

package tech.pegasys.teku.spec.logic.versions.heze.execution;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.SpecMilestone.HEZE;

import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaimSchema;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionPayloadVerificationException;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(milestone = HEZE)
class ExecutionPayloadVerifierHezeTest {
  private Spec spec;
  private DataStructureUtil dataStructureUtil;
  private SignedBlockAndState block;
  private SignedExecutionPayloadEnvelope signedEnvelope;
  private SchemaDefinitionsHeze schemas;

  @BeforeEach
  void setUp(final SpecContext context) {
    spec = context.getSpec();
    dataStructureUtil = context.getDataStructureUtil();
    schemas = SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions());
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();
    block = chainBuilder.generateBlockAtSlot(8);
    signedEnvelope = chainBuilder.getExecutionPayloadAtSlot(block.getSlot()).orElseThrow();
  }

  @TestTemplate
  void shouldAcceptEnvelopeWithCommittedEmptyClaims() {
    assertThatCode(
            () ->
                spec.getExecutionPayloadVerifier(block.getSlot())
                    .verifyExecutionPayloadEnvelope(
                        signedEnvelope,
                        block.getState(),
                        BLSSignatureVerifier.NOOP,
                        Optional.empty()))
        .doesNotThrowAnyException();
  }

  @TestTemplate
  void shouldRejectUncommittedClaimsOutsideGossip() {
    final SignedExecutionPayloadEnvelope mismatchedEnvelope = withUncommittedClaims();

    assertThatThrownBy(
            () ->
                spec.getExecutionPayloadVerifier(block.getSlot())
                    .verifyExecutionPayloadEnvelope(
                        mismatchedEnvelope,
                        block.getState(),
                        BLSSignatureVerifier.NOOP,
                        Optional.empty()))
        .isInstanceOf(ExecutionPayloadVerificationException.class)
        .hasMessageContaining("Omission claims root");
  }

  @TestTemplate
  void shouldRejectUncommittedClaimsForStateOnlyCheckpoint() {
    final SignedExecutionPayloadEnvelope mismatchedEnvelope = withUncommittedClaims();

    assertThatThrownBy(
            () ->
                spec.getExecutionPayloadVerifier(block.getSlot())
                    .verifyCheckpointAnchorExecutionPayloadEnvelope(
                        mismatchedEnvelope,
                        AnchorPoint.fromInitialState(spec, block.getState()),
                        BLSSignatureVerifier.NOOP,
                        Optional.empty()))
        .isInstanceOf(ExecutionPayloadVerificationException.class)
        .hasMessageContaining("Omission claims root");
  }

  private SignedExecutionPayloadEnvelope withUncommittedClaims() {
    final ExecutionPayloadEnvelope envelope = signedEnvelope.getMessage();
    final var claims =
        schemas
            .getOmissionClaimsSchema()
            .of(new OmissionClaimSchema().create(dataStructureUtil.randomBytes32(), UInt64.ONE));
    return schemas
        .getSignedExecutionPayloadEnvelopeSchema()
        .create(
            schemas
                .getExecutionPayloadEnvelopeSchema()
                .create(
                    envelope.getPayload(),
                    envelope.getExecutionRequests(),
                    envelope.getBuilderIndex(),
                    envelope.getBeaconBlockRoot(),
                    envelope.getParentBeaconBlockRoot(),
                    claims),
            signedEnvelope.getSignature());
  }
}
