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
import static tech.pegasys.teku.spec.config.SpecConfigElectra.FULL_EXIT_REQUEST_AMOUNT;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.PAYLOAD_BUILDER_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_NODE_SIZE;
import static tech.pegasys.teku.spec.logic.common.helpers.Predicates.getExecutionAddressUnchecked;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.SetSweepThresholdRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingConsolidation;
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
 * Izar's execution requests (EIP-8148, EIP-8205, EIP-8530, EIP-8531). A request names a validator
 * or builder by 48 bytes: {@code XMSS_DEPOSIT_PREFIX} and an XMSS key, or a legacy BLS key.
 * Deposits may be preregistered, and the preregistrations, voluntary exits and sweep thresholds
 * come as requests too. A validator authorizes requests by its execution address.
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

  // process_deposit_request: a request naming a BLS key is ignored, its amount not credited
  @Override
  public void processDepositRequests(
      final MutableBeaconState state, final List<DepositRequest> depositRequests) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    for (final DepositRequest depositRequest : depositRequests) {
      if (PredicatesPq.isLegacyPubkey(depositRequest.getPubkeyBytes())) {
        continue;
      }
      final XmssPublicKey pubkey =
          MiscHelpersPq.computeDepositPubkey(
              depositRequest.getPubkeyBytes(), depositRequest.getWithdrawalCredentials());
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

  // process_withdrawal_request and process_consolidation_request skip a legacy key and look up the
  // XMSS key after the prefix
  @Override
  protected Optional<Integer> getRequestValidatorIndex(
      final BeaconState state, final BLSPublicKey pubkey) {
    final Bytes48 pubkeyBytes = pubkey.toBytesCompressed();
    if (PredicatesPq.isLegacyPubkey(pubkeyBytes)) {
      return Optional.empty();
    }
    return beaconStateAccessorsPq.getValidatorIndex(
        state, MiscHelpersPq.computeRequestXmssPubkey(pubkeyBytes));
  }

  /**
   * process_withdrawal_request: authorized by the validator's execution address, and a partial
   * withdrawal needs no compounding credentials.
   */
  @Override
  public void processWithdrawalRequests(
      final MutableBeaconState state,
      final List<WithdrawalRequest> withdrawalRequests,
      final Supplier<ValidatorExitContext> validatorExitContextSupplier) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    final UInt64 currentEpoch = beaconStateAccessorsPq.getCurrentEpoch(state);
    final UInt64 minActivationBalance = specConfigPq.getMinActivationBalance();
    for (final WithdrawalRequest request : withdrawalRequests) {
      final boolean isFullExitRequest = request.getAmount().equals(FULL_EXIT_REQUEST_AMOUNT);
      if (statePq.getPendingPartialWithdrawals().size()
              == specConfigPq.getPendingPartialWithdrawalsLimit()
          && !isFullExitRequest) {
        continue;
      }
      final Optional<Integer> maybeIndex =
          getRequestValidatorIndex(state, request.getValidatorPubkey());
      if (maybeIndex.isEmpty()) {
        continue;
      }
      final int index = maybeIndex.get();
      final Validator validator = state.getValidators().get(index);
      if (!isExecutionAddress(validator, request.getSourceAddress())) {
        continue;
      }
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
      final UInt64 pendingBalanceToWithdraw =
          validatorsUtil.getPendingBalanceToWithdraw(state, index);
      if (isFullExitRequest) {
        if (pendingBalanceToWithdraw.isZero()) {
          beaconStateMutatorsPq.initiateValidatorExit(state, index, validatorExitContextSupplier);
        }
        continue;
      }
      final UInt64 balance = state.getBalances().getElement(index);
      if (validator.getEffectiveBalance().isGreaterThanOrEqualTo(minActivationBalance)
          && balance.isGreaterThan(minActivationBalance.plus(pendingBalanceToWithdraw))) {
        final UInt64 toWithdraw =
            balance
                .minus(minActivationBalance)
                .minus(pendingBalanceToWithdraw)
                .min(request.getAmount());
        final UInt64 exitQueueEpoch =
            beaconStateMutatorsPq.computeExitEpochAndUpdateChurn(statePq, toWithdraw);
        statePq
            .getPendingPartialWithdrawals()
            .append(
                schemaDefinitions
                    .getPendingPartialWithdrawalSchema()
                    .create(
                        SszUInt64.of(UInt64.valueOf(index)),
                        SszUInt64.of(toWithdraw),
                        SszUInt64.of(
                            exitQueueEpoch.plus(
                                specConfigPq.getMinValidatorWithdrawabilityDelay()))));
      }
    }
  }

  /**
   * process_consolidation_request: authorized by the source's execution address, with no switch to
   * compounding. The target must stay within one increment of its maximum effective balance.
   */
  @Override
  public void processConsolidationRequests(
      final MutableBeaconState state, final List<ConsolidationRequest> consolidationRequests) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    for (final ConsolidationRequest request : consolidationRequests) {
      if (request.getSourcePubkey().equals(request.getTargetPubkey())) {
        continue;
      }
      if (statePq.getPendingConsolidations().size()
          == specConfigPq.getPendingConsolidationsLimit()) {
        continue;
      }
      if (beaconStateAccessorsPq
          .getConsolidationChurnLimit(statePq)
          .isLessThanOrEqualTo(specConfigPq.getMinActivationBalance())) {
        continue;
      }
      final Optional<Integer> maybeSourceIndex =
          getRequestValidatorIndex(state, request.getSourcePubkey());
      final Optional<Integer> maybeTargetIndex =
          getRequestValidatorIndex(state, request.getTargetPubkey());
      if (maybeSourceIndex.isEmpty() || maybeTargetIndex.isEmpty()) {
        continue;
      }
      final int sourceIndex = maybeSourceIndex.get();
      final int targetIndex = maybeTargetIndex.get();
      final Validator source = state.getValidators().get(sourceIndex);
      final Validator target = state.getValidators().get(targetIndex);
      if (!isExecutionAddress(source, request.getSourceAddress())) {
        continue;
      }
      final UInt64 consolidatedBalance =
          state
              .getBalances()
              .getElement(sourceIndex)
              .plus(state.getBalances().getElement(targetIndex));
      if (consolidatedBalance.isGreaterThan(
          target.getMaxEffectiveBalance().plus(specConfigPq.getEffectiveBalanceIncrement()))) {
        continue;
      }
      final UInt64 currentEpoch = beaconStateAccessorsPq.getCurrentEpoch(state);
      if (!predicatesPq.isActiveValidator(source, currentEpoch)
          || !predicatesPq.isActiveValidator(target, currentEpoch)) {
        continue;
      }
      if (!source.getExitEpoch().equals(FAR_FUTURE_EPOCH)
          || !target.getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        continue;
      }
      if (currentEpoch.isLessThan(
          source.getActivationEpoch().plus(specConfigPq.getShardCommitteePeriod()))) {
        continue;
      }
      if (validatorsUtil.getPendingBalanceToWithdraw(state, sourceIndex).isGreaterThan(0)) {
        continue;
      }
      initiateValidatorConsolidation(statePq, sourceIndex, targetIndex);
    }
  }

  // initiate_validator_consolidation
  private void initiateValidatorConsolidation(
      final MutableBeaconStatePq state, final int sourceIndex, final int targetIndex) {
    final UInt64 exitEpoch =
        beaconStateMutatorsPq.computeConsolidationEpochAndUpdateChurn(
            state, state.getValidators().get(sourceIndex).getEffectiveBalance());
    state
        .getValidators()
        .update(
            sourceIndex,
            validator ->
                validator
                    .withExitEpoch(exitEpoch)
                    .withWithdrawableEpoch(
                        exitEpoch.plus(specConfigPq.getMinValidatorWithdrawabilityDelay())));
    state
        .getPendingConsolidations()
        .append(
            new PendingConsolidation(
                schemaDefinitions.getPendingConsolidationSchema(),
                SszUInt64.of(UInt64.valueOf(sourceIndex)),
                SszUInt64.of(UInt64.valueOf(targetIndex))));
  }

  private static boolean isExecutionAddress(final Validator validator, final Bytes20 address) {
    return validator.getExecutionAddress().getWrappedBytes().equals(address.getWrappedBytes());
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
      final XmssPublicKey pubkey =
          MiscHelpersPq.computeDepositPubkey(pubkeyBytes, request.getWithdrawalCredentials());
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
        // a legacy deposit tops up only a builder with its own address
        if (PredicatesPq.isLegacyPubkey(pubkeyBytes)
            && !builder
                .getExecutionAddress()
                .equals(getExecutionAddressUnchecked(request.getWithdrawalCredentials()))) {
          continue;
        }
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
      final Bytes48 pubkeyBytes = request.getPubkey().toBytesCompressed();
      if (PredicatesPq.isLegacyPubkey(pubkeyBytes)) {
        continue;
      }
      final Optional<Integer> maybeBuilderIndex =
          beaconStateAccessorsPq.getBuilderIndex(
              state, MiscHelpersPq.computeRequestXmssPubkey(pubkeyBytes));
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

  // process_set_sweep_threshold_request
  public void processSetSweepThresholdRequests(
      final MutableBeaconState state, final List<SetSweepThresholdRequest> requests) {
    final UInt64 increment = specConfigPq.getEffectiveBalanceIncrement();
    for (final SetSweepThresholdRequest request : requests) {
      final Optional<Integer> maybeIndex =
          beaconStateAccessorsPq.getValidatorIndex(state, request.getValidatorPubkey());
      if (maybeIndex.isEmpty()) {
        continue;
      }
      final int index = maybeIndex.get();
      final Validator validator = state.getValidators().get(index);
      final UInt64 threshold = request.getThreshold();
      if (!isExecutionAddress(validator, request.getSourceAddress())
          || !validator.getExitEpoch().equals(FAR_FUTURE_EPOCH)
          || validator.getMaxEffectiveBalance().equals(threshold)
          || threshold.isLessThan(state.getBalances().getElement(index))
          || !threshold.mod(increment).isZero()
          || threshold.isLessThan(specConfigPq.getMinActivationBalance())
          || threshold.isGreaterThan(specConfigPq.getMaxEffectiveBalanceIzar())) {
        continue;
      }
      state.getValidators().update(index, v -> v.withMaxEffectiveBalance(threshold));
    }
  }
}
