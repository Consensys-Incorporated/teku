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

import java.util.Optional;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateAccessors;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.logic.common.operations.validation.AttestationDataValidator;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason;
import tech.pegasys.teku.spec.logic.versions.capella.operations.validation.OperationValidatorCapella;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.AttesterSlashingValidator.SlashedIndicesCaptor;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.VoluntaryExitValidator;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;

/** Operation validation for PQ, which checks an attester slashing's proofs last. */
public class OperationValidatorPq extends OperationValidatorCapella {

  private final AttesterSlashingValidatorPq attesterSlashingValidator;

  public OperationValidatorPq(
      final Predicates predicates,
      final BeaconStateAccessors beaconStateAccessors,
      final AttestationDataValidator attestationDataValidator,
      final AttestationUtilPq attestationUtil,
      final VoluntaryExitValidator voluntaryExitValidator) {
    super(
        predicates,
        beaconStateAccessors,
        attestationDataValidator,
        attestationUtil,
        voluntaryExitValidator);
    this.attesterSlashingValidator =
        new AttesterSlashingValidatorPq(predicates, beaconStateAccessors, attestationUtil);
  }

  @Override
  public Optional<OperationInvalidReason> validateAttesterSlashing(
      final Fork fork, final BeaconState state, final AttesterSlashing attesterSlashing) {
    return attesterSlashingValidator.validate(fork, state, attesterSlashing);
  }

  @Override
  public Optional<OperationInvalidReason> validateAttesterSlashing(
      final Fork fork,
      final BeaconState state,
      final AttesterSlashing attesterSlashing,
      final SlashedIndicesCaptor slashedIndicesCaptor) {
    return attesterSlashingValidator.validate(fork, state, attesterSlashing, slashedIndicesCaptor);
  }
}
