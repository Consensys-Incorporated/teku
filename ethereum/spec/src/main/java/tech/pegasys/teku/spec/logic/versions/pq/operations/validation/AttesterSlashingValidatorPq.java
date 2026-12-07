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

package tech.pegasys.teku.spec.logic.versions.pq.operations.validation;

import static tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason.check;
import static tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason.firstOf;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateAccessors;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.AttesterSlashingValidator;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;

/**
 * Validates a PQ attester slashing with the cheap checks first.
 *
 * <p>Each indexed attestation carries a STARK proof, which costs far more than any other check. The
 * index checks and the slashable validator check run before either proof. The verdict is the same
 * as in process_attester_slashing; only the reason for an invalid slashing can differ.
 */
public class AttesterSlashingValidatorPq extends AttesterSlashingValidator {

  private final AttestationUtilPq attestationUtil;

  public AttesterSlashingValidatorPq(
      final Predicates predicates,
      final BeaconStateAccessors beaconStateAccessors,
      final AttestationUtilPq attestationUtil) {
    super(predicates, beaconStateAccessors, attestationUtil);
    this.attestationUtil = attestationUtil;
  }

  @Override
  public Optional<OperationInvalidReason> validate(
      final Fork fork,
      final BeaconState state,
      final AttesterSlashing attesterSlashing,
      final SlashedIndicesCaptor slashedIndicesCaptor) {
    final IndexedAttestation attestation1 = attesterSlashing.getAttestation1();
    final IndexedAttestation attestation2 = attesterSlashing.getAttestation2();
    // Captured only once the proofs are valid
    final List<UInt64> slashedIndices = new ArrayList<>();
    final Optional<OperationInvalidReason> invalidReason =
        firstOf(
            () ->
                check(
                    attestationUtil.isSlashableAttestationData(
                        attestation1.getData(), attestation2.getData()),
                    AttesterSlashingInvalidReason.ATTESTATIONS_NOT_SLASHABLE),
            () ->
                check(
                    attestationUtil.validateAttestingIndices(state, attestation1).isSuccessful(),
                    AttesterSlashingInvalidReason.ATTESTATION_1_INVALID),
            () ->
                check(
                    attestationUtil.validateAttestingIndices(state, attestation2).isSuccessful(),
                    AttesterSlashingInvalidReason.ATTESTATION_2_INVALID),
            // Every intersecting index is now a known validator
            () -> checkSlashesAnyone(state, attesterSlashing, slashedIndices::add),
            () ->
                check(
                    attestationUtil
                        .isValidIndexedAttestation(fork, state, attestation1)
                        .isSuccessful(),
                    AttesterSlashingInvalidReason.ATTESTATION_1_INVALID),
            () ->
                check(
                    attestationUtil
                        .isValidIndexedAttestation(fork, state, attestation2)
                        .isSuccessful(),
                    AttesterSlashingInvalidReason.ATTESTATION_2_INVALID));
    if (invalidReason.isEmpty()) {
      slashedIndices.forEach(slashedIndicesCaptor::captureSlashedValidatorIndex);
    }
    return invalidReason;
  }
}
