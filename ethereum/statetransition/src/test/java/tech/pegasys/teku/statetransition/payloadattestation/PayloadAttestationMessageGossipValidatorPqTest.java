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

package tech.pegasys.teku.statetransition.payloadattestation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.HashMap;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/** PQ's payload attestation messages carry leanXMSS signatures from the PTC member's key. */
class PayloadAttestationMessageGossipValidatorPqTest {
  private static final UInt64 SLOT = UInt64.ZERO;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final BeaconState state = PqTestGenesis.createGenesisState(spec, 64);
  private final Bytes32 blockRoot = Bytes32.fromHexStringLenient("0x1234");
  private final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
  private final AsyncBLSSignatureVerifier blsSignatureVerifier =
      mock(AsyncBLSSignatureVerifier.class);
  private final PayloadAttestationMessageGossipValidator validator =
      new PayloadAttestationMessageGossipValidator(
          spec, gossipValidationHelper, blsSignatureVerifier, new HashMap<>());
  private final SchemaDefinitionsGloas schemaDefinitions =
      SchemaDefinitionsGloas.required(spec.atSlot(SLOT).getSchemaDefinitions());
  private final PayloadAttestationData data =
      schemaDefinitions.getPayloadAttestationDataSchema().create(blockRoot, SLOT, true, true);
  private final int ptcMember = spec.getPtc(state, SLOT).getInt(0);

  PayloadAttestationMessageGossipValidatorPqTest() {
    when(gossipValidationHelper.isSlotCurrent(SLOT)).thenReturn(true);
    when(gossipValidationHelper.isBlockAvailable(blockRoot)).thenReturn(true);
    when(gossipValidationHelper.getSlotForBlockRoot(blockRoot)).thenReturn(Optional.of(SLOT));
    when(gossipValidationHelper.getStateAtBlockRoot(any()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(state)));
  }

  @Test
  void acceptsAMessageSignedWithThePtcMembersXmssKey() {
    assertThatSafeFuture(validator.validate(message(ptcMember, ptcMember)))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    verifyNoInteractions(blsSignatureVerifier);
  }

  @Test
  void rejectsAMessageSignedWithAnotherKey() {
    assertThatSafeFuture(validator.validate(message(ptcMember, ptcMember + 1)))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
  }

  @Test
  void rejectsAnXmssSignedMessageForASlotBeforeIzar() {
    final Spec upgradeSpec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
    final GossipValidationHelper upgradeHelper = mock(GossipValidationHelper.class);
    final PayloadAttestationMessageGossipValidator upgradeValidator =
        new PayloadAttestationMessageGossipValidator(
            upgradeSpec, upgradeHelper, blsSignatureVerifier, new HashMap<>());
    final SchemaDefinitionsGloas izarSchemas =
        SchemaDefinitionsGloas.required(
            upgradeSpec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
    final PayloadAttestationMessage message =
        izarSchemas
            .getPayloadAttestationMessageSchema()
            .create(
                UInt64.ZERO,
                izarSchemas.getPayloadAttestationDataSchema().create(blockRoot, SLOT, true, true),
                new DataStructureUtil(upgradeSpec).randomXmssSignature());

    assertThatSafeFuture(
            upgradeValidator.validate(ValidatablePayloadAttestationMessage.fromNetwork(message)))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
    verifyNoInteractions(upgradeHelper, blsSignatureVerifier);
  }

  private ValidatablePayloadAttestationMessage message(
      final int validatorIndex, final int signerIndex) {
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignPayloadAttestationData(data, state.getForkInfo());
    final PayloadAttestationMessage message =
        schemaDefinitions
            .getPayloadAttestationMessageSchema()
            .create(
                UInt64.valueOf(validatorIndex), data, PqTestKeys.sign(signerIndex, signingRoot));
    return ValidatablePayloadAttestationMessage.fromNetwork(message);
  }
}
