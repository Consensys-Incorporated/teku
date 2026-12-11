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

package tech.pegasys.teku.spec.logic.versions.heze.helpers;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateMutatorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;

/** Removes PQ registrations when validators or builders exit. */
public class BeaconStateMutatorsHeze extends BeaconStateMutatorsGloas {

  public BeaconStateMutatorsHeze(
      final SpecConfigHeze specConfig,
      final MiscHelpersGloas miscHelpers,
      final BeaconStateAccessorsGloas beaconStateAccessors,
      final SchemaDefinitionsHeze schemaDefinitions) {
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
    final MutableBeaconStateHeze stateHeze = MutableBeaconStateHeze.required(state);
    final Optional<Integer> position =
        BeaconStateCache.getTransitionCaches(state)
            .getValidatorPqRegistrationPositionCache()
            .getPosition(state, validatorIndex);
    if (position.isEmpty()) {
      return;
    }
    final SszList<ValidatorPqRegistration> registrations = stateHeze.getValidatorPqRegistrations();
    final List<ValidatorPqRegistration> remaining = new ArrayList<>(registrations.asList());
    remaining.set(position.orElseThrow(), remaining.getLast());
    remaining.removeLast();
    stateHeze.setValidatorPqRegistrations(registrations.getSchema().createFromElements(remaining));
    BeaconStateCache.getTransitionCaches(state)
        .getValidatorPqRegistrationPositionCache()
        .invalidate();
  }

  /** remove_builder_pq_registration */
  public void removeBuilderPqRegistration(
      final MutableBeaconState state, final BLSPublicKey builderPubkey) {
    final MutableBeaconStateHeze stateHeze = MutableBeaconStateHeze.required(state);
    final Optional<Integer> position =
        BeaconStateCache.getTransitionCaches(state)
            .getBuilderPqRegistrationPositionCache()
            .getPosition(state, builderPubkey);
    if (position.isEmpty()) {
      return;
    }
    final SszList<BuilderPqRegistration> registrations = stateHeze.getBuilderPqRegistrations();
    final List<BuilderPqRegistration> remaining = new ArrayList<>(registrations.asList());
    remaining.set(position.orElseThrow(), remaining.getLast());
    remaining.removeLast();
    stateHeze.setBuilderPqRegistrations(registrations.getSchema().createFromElements(remaining));
    BeaconStateCache.getTransitionCaches(state)
        .getBuilderPqRegistrationPositionCache()
        .invalidate();
  }
}
