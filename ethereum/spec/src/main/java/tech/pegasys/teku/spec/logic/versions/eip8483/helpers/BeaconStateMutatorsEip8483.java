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

package tech.pegasys.teku.spec.logic.versions.eip8483.helpers;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.function.Supplier;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigEip8483;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.eip8483.MutableBeaconStateEip8483;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.MutableBeaconStateElectra;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.eip8483.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.eip8483.ValidatorPqRegistration;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateMutatorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsEip8483;

/**
 * EIP-8483 drops a validator's PQ registration when it exits or consolidates away, and a builder's
 * when it exits.
 */
public class BeaconStateMutatorsEip8483 extends BeaconStateMutatorsGloas {

  public BeaconStateMutatorsEip8483(
      final SpecConfigEip8483 specConfig,
      final MiscHelpersGloas miscHelpers,
      final BeaconStateAccessorsGloas beaconStateAccessors,
      final SchemaDefinitionsEip8483 schemaDefinitions) {
    super(specConfig, miscHelpers, beaconStateAccessors, schemaDefinitions);
  }

  /** initiate_validator_exit */
  @Override
  public void initiateValidatorExit(
      final MutableBeaconState state,
      final int index,
      final Supplier<ValidatorExitContext> validatorExitContextSupplier) {
    // Return if validator already initiated exit
    if (!state.getValidators().get(index).getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
      return;
    }
    super.initiateValidatorExit(state, index, validatorExitContextSupplier);
    removeValidatorPqRegistration(state, UInt64.valueOf(index));
  }

  /** initiate_validator_consolidation */
  @Override
  public void initiateValidatorConsolidation(
      final MutableBeaconStateElectra state, final int sourceIndex, final int targetIndex) {
    super.initiateValidatorConsolidation(state, sourceIndex, targetIndex);
    removeValidatorPqRegistration(state, UInt64.valueOf(sourceIndex));
  }

  /** initiate_builder_exit */
  @Override
  public void initiateBuilderExit(final MutableBeaconState state, final UInt64 builderIndex) {
    super.initiateBuilderExit(state, builderIndex);
    final BLSPublicKey builderPubkey =
        MutableBeaconStateGloas.required(state)
            .getBuilders()
            .get(builderIndex.intValue())
            .getPublicKey();
    removeBuilderPqRegistration(state, builderPubkey);
  }

  /** remove_validator_pq_registration */
  public void removeValidatorPqRegistration(
      final MutableBeaconState state, final UInt64 validatorIndex) {
    final MutableBeaconStateEip8483 stateEip8483 = MutableBeaconStateEip8483.required(state);
    final SszList<ValidatorPqRegistration> registrations =
        stateEip8483.getValidatorPqRegistrations();
    if (registrations.stream()
        .noneMatch(registration -> registration.getValidatorIndex().equals(validatorIndex))) {
      return;
    }
    stateEip8483.setValidatorPqRegistrations(
        registrations
            .getSchema()
            .createFromElements(
                registrations.stream()
                    .filter(
                        registration -> !registration.getValidatorIndex().equals(validatorIndex))
                    .toList()));
  }

  /** remove_builder_pq_registration */
  public void removeBuilderPqRegistration(
      final MutableBeaconState state, final BLSPublicKey builderPubkey) {
    final MutableBeaconStateEip8483 stateEip8483 = MutableBeaconStateEip8483.required(state);
    final SszList<BuilderPqRegistration> registrations = stateEip8483.getBuilderPqRegistrations();
    if (registrations.stream()
        .noneMatch(registration -> registration.getBuilderPubkey().equals(builderPubkey))) {
      return;
    }
    stateEip8483.setBuilderPqRegistrations(
        registrations
            .getSchema()
            .createFromElements(
                registrations.stream()
                    .filter(registration -> !registration.getBuilderPubkey().equals(builderPubkey))
                    .toList()));
  }
}
