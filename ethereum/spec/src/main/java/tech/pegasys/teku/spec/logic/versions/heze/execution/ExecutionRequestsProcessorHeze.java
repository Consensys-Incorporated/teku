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

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.logic.versions.gloas.execution.ExecutionRequestsProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.util.ValidatorsUtilGloas;
import tech.pegasys.teku.spec.logic.versions.heze.helpers.BeaconStateMutatorsHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;

/**
 * Processes the PQ registration requests added in Heze.
 *
 * <p>The spec checks each request against every existing registration with linear scans. To avoid
 * an O(requests * registrations) cost per payload, each batch builds lookup sets over the existing
 * registrations once and keeps them up to date as requests are applied. The order and outcome of
 * every check match the spec.
 */
public class ExecutionRequestsProcessorHeze extends ExecutionRequestsProcessorGloas {

  private static final int XMSS_PUBKEY_SIZE = BuilderPqRegistrationRequestSchema.PQ_DATA_SIZE;
  private static final Bytes EMPTY_VALIDATOR_PQ_DATA =
      Bytes.repeat((byte) 0, ValidatorPqRegistrationRequestSchema.PQ_DATA_SIZE);

  private final SchemaDefinitionsHeze schemaDefinitionsHeze;
  private final BeaconStateAccessorsGloas beaconStateAccessorsHeze;
  private final PredicatesGloas predicatesHeze;
  private final BeaconStateMutatorsHeze beaconStateMutatorsHeze;

  public ExecutionRequestsProcessorHeze(
      final SchemaDefinitionsHeze schemaDefinitions,
      final MiscHelpersGloas miscHelpers,
      final SpecConfigHeze specConfig,
      final PredicatesGloas predicates,
      final ValidatorsUtilGloas validatorsUtil,
      final BeaconStateMutatorsHeze beaconStateMutators,
      final BeaconStateAccessorsGloas beaconStateAccessors) {
    super(
        schemaDefinitions,
        miscHelpers,
        specConfig,
        predicates,
        validatorsUtil,
        beaconStateMutators,
        beaconStateAccessors);
    this.schemaDefinitionsHeze = schemaDefinitions;
    this.beaconStateAccessorsHeze = beaconStateAccessors;
    this.predicatesHeze = predicates;
    this.beaconStateMutatorsHeze = beaconStateMutators;
  }

  @Override
  protected void onValidatorConsolidationInitiated(
      final MutableBeaconState state, final int sourceIndex) {
    beaconStateMutatorsHeze.removeValidatorPqRegistration(state, UInt64.valueOf(sourceIndex));
  }

  // process_validator_pq_registration_request
  @Override
  public void processValidatorPqRegistrationRequests(
      final MutableBeaconState state, final List<ValidatorPqRegistrationRequest> requests) {
    if (requests.isEmpty()) {
      return;
    }
    final SszMutableList<ValidatorPqRegistration> registrations =
        MutableBeaconStateHeze.required(state).getValidatorPqRegistrations();

    final Map<Bytes, UInt64> registeredXmssPubkeys = new HashMap<>();
    final Map<UInt64, Integer> registrationPositionByValidator = new HashMap<>();
    for (int i = 0; i < registrations.size(); i++) {
      final ValidatorPqRegistration registration = registrations.get(i);
      if (registration.isSelfRegistration()) {
        registeredXmssPubkeys.put(
            xmssPubkey(registration.getPqData()), registration.getValidatorIndex());
      }
      registrationPositionByValidator.put(registration.getValidatorIndex(), i);
    }

    for (final ValidatorPqRegistrationRequest request : requests) {
      // Verify the validator exists
      final Optional<Integer> maybeValidatorIndex =
          validatorsUtil.getValidatorIndex(state, request.getValidatorPubkey());
      if (maybeValidatorIndex.isEmpty()) {
        continue;
      }
      final UInt64 validatorIndex = UInt64.valueOf(maybeValidatorIndex.get());
      final Validator validator = state.getValidators().get(maybeValidatorIndex.get());

      // Verify the validator has not initiated an exit
      if (!validator.getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        continue;
      }

      // Verify the validator has execution withdrawal credentials
      if (!predicatesHeze.hasExecutionWithdrawalCredential(validator)) {
        continue;
      }

      // Verify the request comes from the validator's withdrawal address
      if (!validator
          .getWithdrawalCredentials()
          .slice(12)
          .equals(request.getSourceAddress().getWrappedBytes())) {
        continue;
      }

      final Bytes requestPqData = request.getPqData();
      final UInt64 targetIndex;
      final Bytes registrationPqData;
      if (requestPqData.slice(0, Bytes32.SIZE).isZero()) {
        final BLSPublicKey targetPubkey =
            BLSPublicKey.fromBytesCompressed(Bytes48.wrap(requestPqData.slice(Bytes32.SIZE)));
        final Optional<Integer> maybeTargetIndex =
            validatorsUtil.getValidatorIndex(state, targetPubkey);
        if (maybeTargetIndex.isEmpty()) {
          continue;
        }
        targetIndex = UInt64.valueOf(maybeTargetIndex.get());
        if (targetIndex.equals(validatorIndex) || request.getSweepThreshold() != 0) {
          continue;
        }
        final Validator target = state.getValidators().get(maybeTargetIndex.get());
        if (!predicatesHeze.isActiveValidator(
            target, beaconStateAccessorsHeze.getCurrentEpoch(state))) {
          continue;
        }
        final Integer targetPosition = registrationPositionByValidator.get(targetIndex);
        if (targetPosition == null || !registrations.get(targetPosition).isSelfRegistration()) {
          continue;
        }
        registrationPqData = EMPTY_VALIDATOR_PQ_DATA;
      } else {
        // A validator may retain its own key while replacing the opaque second half.
        final UInt64 existingOwner = registeredXmssPubkeys.get(xmssPubkey(requestPqData));
        if (existingOwner != null && !existingOwner.equals(validatorIndex)) {
          continue;
        }
        targetIndex = validatorIndex;
        registrationPqData = requestPqData;
      }

      final ValidatorPqRegistration newRegistration =
          schemaDefinitionsHeze
              .getValidatorPqRegistrationSchema()
              .create(
                  validatorIndex,
                  registrationPqData,
                  targetIndex,
                  request.getSweepThreshold(),
                  state.getSlot());
      final Integer existingPosition = registrationPositionByValidator.get(validatorIndex);
      if (existingPosition != null) {
        // Overwrite an existing registration for this validator
        final ValidatorPqRegistration previousRegistration = registrations.get(existingPosition);
        if (previousRegistration.isSelfRegistration()) {
          registeredXmssPubkeys.remove(xmssPubkey(previousRegistration.getPqData()));
        }
        registrations.set(existingPosition, newRegistration);
      } else {
        // Otherwise append a new registration
        registrations.append(newRegistration);
        registrationPositionByValidator.put(validatorIndex, registrations.size() - 1);
      }
      if (newRegistration.isSelfRegistration()) {
        registeredXmssPubkeys.put(xmssPubkey(registrationPqData), validatorIndex);
      }
    }
    BeaconStateCache.getTransitionCaches(state)
        .getValidatorPqRegistrationPositionCache()
        .setPositions(registrationPositionByValidator);
  }

  // process_builder_pq_registration_request
  @Override
  public void processBuilderPqRegistrationRequests(
      final MutableBeaconState state, final List<BuilderPqRegistrationRequest> requests) {
    if (requests.isEmpty()) {
      return;
    }
    final MutableBeaconStateHeze stateHeze = MutableBeaconStateHeze.required(state);
    final SszMutableList<BuilderPqRegistration> registrations =
        stateHeze.getBuilderPqRegistrations();

    final Set<Bytes> registeredXmssPubkeys = new HashSet<>();
    final Map<BLSPublicKey, Integer> registrationPositionByBuilder = new HashMap<>();
    for (int i = 0; i < registrations.size(); i++) {
      final BuilderPqRegistration registration = registrations.get(i);
      registeredXmssPubkeys.add(registration.getPqData());
      registrationPositionByBuilder.put(registration.getBuilderPubkey(), i);
    }

    for (final BuilderPqRegistrationRequest request : requests) {
      // Verify the builder exists
      final BLSPublicKey builderPubkey = request.getBuilderPubkey();
      final Optional<Integer> maybeBuilderIndex =
          beaconStateAccessorsHeze.getBuilderIndex(state, builderPubkey);
      if (maybeBuilderIndex.isEmpty()) {
        continue;
      }
      final Builder builder = stateHeze.getBuilders().get(maybeBuilderIndex.get());

      // Verify the builder has not initiated an exit
      if (!builder.getWithdrawableEpoch().equals(FAR_FUTURE_EPOCH)) {
        continue;
      }

      // Verify the request comes from the builder's execution address
      if (!builder
          .getExecutionAddress()
          .getWrappedBytes()
          .equals(request.getSourceAddress().getWrappedBytes())) {
        continue;
      }

      // Verify the PQ data is not already registered
      final Bytes xmssPubkey = request.getPqData();
      if (registeredXmssPubkeys.contains(xmssPubkey)) {
        continue;
      }

      final BuilderPqRegistration newRegistration =
          schemaDefinitionsHeze
              .getBuilderPqRegistrationSchema()
              .create(builderPubkey, xmssPubkey, state.getSlot());
      final Integer existingPosition = registrationPositionByBuilder.get(builderPubkey);
      if (existingPosition != null) {
        // Overwrite an existing registration for this builder
        registeredXmssPubkeys.remove(registrations.get(existingPosition).getPqData());
        registrations.set(existingPosition, newRegistration);
      } else {
        // Otherwise append a new registration
        registrations.append(newRegistration);
        registrationPositionByBuilder.put(builderPubkey, registrations.size() - 1);
      }
      registeredXmssPubkeys.add(xmssPubkey);
    }
    BeaconStateCache.getTransitionCaches(state)
        .getBuilderPqRegistrationPositionCache()
        .setPositions(registrationPositionByBuilder);
  }

  private static Bytes xmssPubkey(final Bytes pqData) {
    return pqData.slice(0, XMSS_PUBKEY_SIZE);
  }
}
