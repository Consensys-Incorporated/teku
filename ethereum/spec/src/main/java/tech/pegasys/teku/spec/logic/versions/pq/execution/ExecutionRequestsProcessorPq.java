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

package tech.pegasys.teku.spec.logic.versions.pq.execution;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.PAYLOAD_BUILDER_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_NODE_SIZE;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;
import static tech.pegasys.teku.spec.logic.common.helpers.Predicates.getExecutionAddressUnchecked;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators.ValidatorExitContext;
import tech.pegasys.teku.spec.logic.versions.gloas.execution.ExecutionRequestsProcessorGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.util.ValidatorsUtilGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * PQ's execution requests (EIP-8205, EIP-8530, EIP-8531). A request names a validator or builder by
 * 48 bytes: {@code XMSS_DEPOSIT_PREFIX} and an XMSS key, or a legacy BLS key. Deposits may be
 * preregistered, and the preregistrations and voluntary exits come as requests too.
 */
public class ExecutionRequestsProcessorPq extends ExecutionRequestsProcessorGloas {

  private final SpecConfigPq specConfigPq;
  private final PredicatesPq predicatesPq;
  private final MiscHelpersPq miscHelpersPq;
  private final BeaconStateMutatorsPq beaconStateMutatorsPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;

  public ExecutionRequestsProcessorPq(
      final SchemaDefinitionsPq schemaDefinitions,
      final MiscHelpersPq miscHelpers,
      final SpecConfigPq specConfig,
      final PredicatesPq predicates,
      final ValidatorsUtilGloas validatorsUtil,
      final BeaconStateMutatorsPq beaconStateMutators,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    super(
        schemaDefinitions,
        miscHelpers,
        specConfig,
        predicates,
        validatorsUtil,
        beaconStateMutators,
        beaconStateAccessors);
    this.specConfigPq = specConfig;
    this.predicatesPq = predicates;
    this.miscHelpersPq = miscHelpers;
    this.beaconStateMutatorsPq = beaconStateMutators;
    this.beaconStateAccessorsPq = beaconStateAccessors;
  }

  /** The XMSS key after the prefix of a request's key: {@code XMSSPubkey(pubkey[12:])}. */
  private static XmssPublicKey requestXmssPubkey(final Bytes48 pubkey) {
    return XmssPublicKey.fromBytes(pubkey.slice(XMSS_DEPOSIT_PREFIX.size()));
  }

  // process_deposit_request
  @Override
  public void processDepositRequests(
      final MutableBeaconState state, final List<DepositRequest> depositRequests) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    for (final DepositRequest depositRequest : depositRequests) {
      final XmssPublicKey pubkey =
          MiscHelpersPq.computeDepositPubkey(depositRequest.getPubkeyBytes());
      final Optional<ValidatorPreregistration> preregistration =
          beaconStateAccessorsPq.getValidatorPreregistration(state, pubkey);
      if (preregistration.isPresent()) {
        if (!depositRequest
            .getWithdrawalCredentials()
            .equals(preregistration.get().getWithdrawalCredentials())) {
          continue;
        }
        if (!depositRequest
            .getSignatureBytes()
            .slice(0, VRF_NODE_SIZE)
            .equals(preregistration.get().getVrfRoot())) {
          continue;
        }
        beaconStateMutatorsPq.removeValidatorPreregistration(state, pubkey);
      }
      statePq
          .getPendingDeposits()
          .append(
              beaconStateMutatorsPq.createPendingDeposit(
                  depositRequest.getPubkeyBytes(),
                  depositRequest.getWithdrawalCredentials(),
                  depositRequest.getAmount(),
                  depositRequest.getSignatureBytes(),
                  state.getSlot()));
    }
  }

  // process_withdrawal_request, is_valid_switch_to_compounding_request and
  // process_consolidation_request skip a legacy key and look up the XMSS key after the prefix
  @Override
  protected Optional<Integer> getRequestValidatorIndex(
      final BeaconState state, final BLSPublicKey pubkey) {
    final Bytes48 pubkeyBytes = pubkey.toBytesCompressed();
    if (PredicatesPq.isLegacyPubkey(pubkeyBytes)) {
      return Optional.empty();
    }
    return beaconStateAccessorsPq.getValidatorIndex(state, requestXmssPubkey(pubkeyBytes));
  }

  // process_builder_deposit_request
  @Override
  public void processBuilderDepositRequests(
      final MutableBeaconState state, final List<BuilderDepositRequest> builderDepositRequests) {
    for (final BuilderDepositRequest request : builderDepositRequests) {
      if (!predicatesPq.isBuilderWithdrawalCredential(request.getWithdrawalCredentials())) {
        continue;
      }
      final Bytes48 pubkeyBytes = request.getPubkey().toBytesCompressed();
      final XmssPublicKey pubkey = MiscHelpersPq.computeDepositPubkey(pubkeyBytes);
      final Optional<BuilderPreregistration> preregistration =
          beaconStateAccessorsPq.getBuilderPreregistration(state, pubkey);
      if (preregistration.isPresent()) {
        if (!request
            .getWithdrawalCredentials()
            .equals(preregistration.get().getWithdrawalCredentials())) {
          continue;
        }
        beaconStateMutatorsPq.removeBuilderPreregistration(state, pubkey);
      }

      final Optional<Integer> existingIndex = beaconStateAccessorsPq.getBuilderIndex(state, pubkey);
      if (existingIndex.isEmpty()) {
        final UInt64 builderIndex = beaconStateAccessorsPq.getIndexForNewBuilder(state);
        beaconStateMutatorsPq.addBuilderToRegistry(
            state,
            pubkey,
            PAYLOAD_BUILDER_VERSION,
            getExecutionAddressUnchecked(request.getWithdrawalCredentials()),
            request.getAmount(),
            state.getSlot());
        if (PredicatesPq.isLegacyPubkey(pubkeyBytes)) {
          beaconStateMutatorsPq.initiateBuilderExit(state, builderIndex);
        }
      } else {
        final SszMutableList<Builder> builders = MutableBeaconStatePq.required(state).getBuilders();
        final Builder builder = builders.get(existingIndex.get());
        Builder modifiedBuilder = builder;
        if (!builder.getWithdrawableEpoch().equals(FAR_FUTURE_EPOCH)
            && builder.getBalance().isZero()) {
          modifiedBuilder =
              modifiedBuilder.copyWithNewWithdrawableEpoch(
                  beaconStateAccessorsPq
                      .getCurrentEpoch(state)
                      .plus(specConfigPq.getMinBuilderWithdrawabilityDelay()));
        }
        modifiedBuilder =
            modifiedBuilder.copyWithNewBalance(
                modifiedBuilder.getBalance().plus(request.getAmount()));
        builders.set(existingIndex.get(), modifiedBuilder);
      }
    }
  }

  // process_builder_exit_request
  @Override
  public void processBuilderExitRequests(
      final MutableBeaconState state, final List<BuilderExitRequest> builderExitRequests) {
    for (final BuilderExitRequest request : builderExitRequests) {
      final Optional<Integer> maybeBuilderIndex =
          beaconStateAccessorsPq.getBuilderIndex(
              state, requestXmssPubkey(request.getPubkey().toBytesCompressed()));
      if (maybeBuilderIndex.isEmpty()) {
        continue;
      }
      final UInt64 builderIndex = UInt64.valueOf(maybeBuilderIndex.get());
      final Builder builder =
          MutableBeaconStatePq.required(state).getBuilders().get(maybeBuilderIndex.get());
      if (!predicatesPq.isActiveBuilder(state, builderIndex)) {
        continue;
      }
      if (!builder
          .getExecutionAddress()
          .getWrappedBytes()
          .equals(request.getSourceAddress().getWrappedBytes())) {
        continue;
      }
      if (!beaconStateAccessorsPq
          .getPendingBalanceToWithdrawForBuilder(state, builderIndex)
          .isZero()) {
        continue;
      }
      beaconStateMutatorsPq.initiateBuilderExit(state, builderIndex);
    }
  }

  // process_validator_preregistration_request
  public void processValidatorPreregistrationRequests(
      final MutableBeaconState state, final List<ValidatorPreregistrationRequest> requests) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    for (final ValidatorPreregistrationRequest request : requests) {
      final XmssPublicKey pubkey = request.getXmssPublicKey();
      if (statePq.getValidatorPreregistrations().size()
          >= specConfigPq.getPreregistrationsLimit()) {
        continue;
      }
      if (beaconStateAccessorsPq.getValidatorPreregistration(state, pubkey).isPresent()) {
        continue;
      }
      if (beaconStateAccessorsPq.getValidatorIndex(state, pubkey).isPresent()) {
        continue;
      }
      if (miscHelpersPq.isPendingValidator(statePq.getPendingDeposits().asList(), pubkey)) {
        continue;
      }
      statePq
          .getValidatorPreregistrations()
          .append(
              new ValidatorPreregistration(
                  pubkey,
                  request.getWithdrawalCredentials(),
                  request.getVrfRoot(),
                  getPreregistrationExpiryEpoch(state)));
    }
  }

  // process_builder_preregistration_request
  public void processBuilderPreregistrationRequests(
      final MutableBeaconState state, final List<BuilderPreregistrationRequest> requests) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    for (final BuilderPreregistrationRequest request : requests) {
      final XmssPublicKey pubkey = request.getXmssPublicKey();
      if (statePq.getBuilderPreregistrations().size() >= specConfigPq.getPreregistrationsLimit()) {
        continue;
      }
      if (beaconStateAccessorsPq.getBuilderPreregistration(state, pubkey).isPresent()) {
        continue;
      }
      if (beaconStateAccessorsPq.getBuilderIndex(state, pubkey).isPresent()) {
        continue;
      }
      statePq
          .getBuilderPreregistrations()
          .append(
              new BuilderPreregistration(
                  pubkey,
                  request.getWithdrawalCredentials(),
                  getPreregistrationExpiryEpoch(state)));
    }
  }

  private UInt64 getPreregistrationExpiryEpoch(final BeaconState state) {
    return beaconStateAccessorsPq
        .getCurrentEpoch(state)
        .plus(specConfigPq.getPreregistrationExpiryEpochs());
  }

  // process_voluntary_exit_request
  public void processVoluntaryExitRequests(
      final MutableBeaconState state,
      final List<VoluntaryExitRequest> requests,
      final Supplier<ValidatorExitContext> validatorExitContextSupplier) {
    for (final VoluntaryExitRequest request : requests) {
      final Optional<Integer> maybeIndex =
          beaconStateAccessorsPq.getValidatorIndex(state, request.getXmssPublicKey());
      if (maybeIndex.isEmpty()) {
        continue;
      }
      final int index = maybeIndex.get();
      final Validator validator = state.getValidators().get(index);
      final UInt64 currentEpoch = beaconStateAccessorsPq.getCurrentEpoch(state);
      if (!predicatesPq.isActiveValidator(validator, currentEpoch)) {
        continue;
      }
      if (!validator.getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        continue;
      }
      if (currentEpoch.isLessThan(
          validator.getActivationEpoch().plus(specConfigPq.getShardCommitteePeriod()))) {
        continue;
      }
      if (!validatorsUtil.getPendingBalanceToWithdraw(state, index).isZero()) {
        continue;
      }
      beaconStateMutatorsPq.initiateValidatorExit(state, index, validatorExitContextSupplier);
    }
  }
}
