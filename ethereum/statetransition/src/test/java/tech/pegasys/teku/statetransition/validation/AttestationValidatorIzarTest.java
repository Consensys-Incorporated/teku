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

package tech.pegasys.teku.statetransition.validation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.HashMap;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class AttestationValidatorIzarTest {
  private final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
  private final AsyncBLSSignatureVerifier signatureVerifier = mock(AsyncBLSSignatureVerifier.class);
  private final AttestationValidator validator =
      new AttestationValidator(spec, signatureVerifier, gossipValidationHelper, new HashMap<>());

  @Test
  void ignoresAnIzarAttestationTargetingAnEpochBeforeTheUpgrade() {
    final AttestationData data =
        new AttestationData(
            UInt64.ONE,
            UInt64.ZERO,
            dataStructureUtil.randomBytes32(),
            new Checkpoint(UInt64.ZERO, dataStructureUtil.randomBytes32()),
            new Checkpoint(UInt64.ZERO, dataStructureUtil.randomBytes32()));
    final SingleAttestation attestation =
        SchemaDefinitionsElectra.required(
                spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions())
            .getSingleAttestationSchema()
            .create(UInt64.ZERO, UInt64.ONE, data, dataStructureUtil.randomXmssSignature());

    assertThatSafeFuture(
            validator.validate(ValidatableAttestation.fromNetwork(spec, attestation, 0)))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    verifyNoInteractions(gossipValidationHelper, signatureVerifier);
  }
}
