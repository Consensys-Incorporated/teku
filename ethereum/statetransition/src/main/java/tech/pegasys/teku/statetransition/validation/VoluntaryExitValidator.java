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

import static tech.pegasys.teku.spec.config.Constants.VALID_VALIDATOR_INDEX_SET_SIZE;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.IGNORE;

import java.util.Map;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedMap;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.VoluntaryExitValidator.ExitInvalidReason;
import tech.pegasys.teku.storage.client.RecentChainData;

public class VoluntaryExitValidator implements OperationValidator<SignedVoluntaryExit> {

  // 117 minutes as millis (MappedOperationPool retries at 2 hrs)
  static final int CACHE_DURATAION_MILLIS = 117 * 60_000;
  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final RecentChainData recentChainData;
  private final GossipValidationHelper gossipValidationHelper;
  private final Map<UInt64, UInt64> receivedValidators =
      LimitedMap.createSynchronizedNatural(VALID_VALIDATOR_INDEX_SET_SIZE);
  private final TimeProvider timeProvider;

  public VoluntaryExitValidator(
      final Spec spec,
      final RecentChainData recentChainData,
      final TimeProvider timeProvider,
      final GossipValidationHelper gossipValidationHelper) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.timeProvider = timeProvider;
    this.gossipValidationHelper = gossipValidationHelper;
  }

  @Override
  public SafeFuture<InternalValidationResult> validateForGossip(final SignedVoluntaryExit exit) {
    // [REJECT] PQ removed voluntary exits as an operation: they are execution layer requests
    if (isPqActive()) {
      return SafeFuture.completedFuture(
          InternalValidationResult.reject(
              "Voluntary exits are execution layer requests from the PQ fork"));
    }
    if (!canAcceptExitForValidator(exit)) {
      LOG.trace(
          "VoluntaryExitValidator: Exit is not the first one for validator {}.",
          exit.getMessage().getValidatorIndex());
      return SafeFuture.completedFuture(
          InternalValidationResult.create(
              IGNORE,
              String.format(
                  "Exit is not the first one for validator %s.",
                  exit.getMessage().getValidatorIndex())));
    }

    // [IGNORE] The voluntary exit epoch is not in the future
    if (gossipValidationHelper.isEpochFromFuture(exit.getMessage().getEpoch())) {
      return SafeFuture.completedFuture(
          InternalValidationResult.create(
              IGNORE,
              String.format(
                  "Voluntary exit for validator %s is from a future epoch.",
                  exit.getMessage().getValidatorIndex())));
    }

    return getState()
        .thenApply(
            state -> {
              if (hasValidatorInitiatedExit(state, exit)) {
                return InternalValidationResult.create(
                    IGNORE,
                    String.format(
                        "Validator %s has already initiated exit.",
                        exit.getMessage().getValidatorIndex()));
              }
              final Optional<OperationInvalidReason> failureReason =
                  spec.validateVoluntaryExitForGossip(state, exit);
              if (failureReason.isPresent()) {
                return rejectInvalidExit(exit, failureReason.get());
              }
              // [IGNORE] The validator has no pending partial withdrawals (Electra and later)
              final Optional<OperationInvalidReason> ignoreReason =
                  spec.validateVoluntaryExitIgnoreConditionsForGossip(state, exit);
              if (ignoreReason.isPresent()) {
                return InternalValidationResult.create(
                    IGNORE,
                    String.format(
                        "Exit for validator %s is ignored: %s",
                        exit.getMessage().getValidatorIndex(), ignoreReason.get().describe()));
              }
              if (!spec.verifyVoluntaryExitSignature(state, exit, BLSSignatureVerifier.SIMPLE)) {
                return rejectInvalidExit(exit, ExitInvalidReason.invalidSignature());
              }
              if (!cacheValidatorSeenEntry(exit)) {
                LOG.trace(
                    "VoluntaryExitValidator: Exit is not the first one for validator {}.",
                    exit.getMessage().getValidatorIndex());
                return InternalValidationResult.create(
                    IGNORE,
                    String.format(
                        "Exit is not the first one for validator %s.",
                        exit.getMessage().getValidatorIndex()));
              }
              return InternalValidationResult.ACCEPT;
            });
  }

  private boolean cacheValidatorSeenEntry(final SignedVoluntaryExit exit) {
    final UInt64 validatorIndex = exit.getMessage().getValidatorIndex();
    final UInt64 currentTimeMillis = timeProvider.getTimeInMillis();
    final UInt64 previousTime = receivedValidators.putIfAbsent(validatorIndex, currentTimeMillis);
    if (previousTime == null) {
      return true;
    } else if (previousTime.plus(CACHE_DURATAION_MILLIS).isLessThan(currentTimeMillis)) {
      // the previous entry was seen too long
      // we also don't care if this is not concurrently perfect so just update it.
      receivedValidators.put(validatorIndex, currentTimeMillis);
      return true;
    }
    return false;
  }

  private boolean isPqActive() {
    return spec.isMilestoneSupported(SpecMilestone.PQ)
        && spec.atTime(recentChainData.getGenesisTime(), timeProvider.getTimeInSeconds())
            .getMilestone()
            .isGreaterThanOrEqualTo(SpecMilestone.PQ);
  }

  @Override
  public Optional<OperationInvalidReason> validateForBlockInclusion(
      final BeaconState stateAtBlockSlot, final SignedVoluntaryExit exit) {
    return getFailureReason(stateAtBlockSlot, exit);
  }

  private boolean hasValidatorInitiatedExit(
      final BeaconState state, final SignedVoluntaryExit exit) {
    final UInt64 validatorIndex = exit.getMessage().getValidatorIndex();
    return validatorIndex.isLessThan(UInt64.valueOf(state.getValidators().size()))
        && !state
            .getValidators()
            .get(validatorIndex.intValue())
            .getExitEpoch()
            .equals(FAR_FUTURE_EPOCH);
  }

  private Optional<OperationInvalidReason> getFailureReason(
      final BeaconState state, final SignedVoluntaryExit exit) {
    final Optional<OperationInvalidReason> invalidReason = spec.validateVoluntaryExit(state, exit);
    return validateSignature(state, exit, invalidReason);
  }

  private InternalValidationResult rejectInvalidExit(
      final SignedVoluntaryExit exit, final OperationInvalidReason reason) {
    return InternalValidationResult.reject(
        "Exit for validator %s is invalid: %s",
        exit.getMessage().getValidatorIndex(), reason.describe());
  }

  private Optional<OperationInvalidReason> validateSignature(
      final BeaconState state,
      final SignedVoluntaryExit exit,
      final Optional<OperationInvalidReason> invalidReason) {
    if (invalidReason.isPresent()) {
      return invalidReason;
    }

    if (!spec.verifyVoluntaryExitSignature(state, exit, BLSSignatureVerifier.SIMPLE)) {
      return Optional.of(ExitInvalidReason.invalidSignature());
    }
    return Optional.empty();
  }

  private boolean canAcceptExitForValidator(final SignedVoluntaryExit exit) {
    final UInt64 currentTimeMillis = timeProvider.getTimeInMillis();
    final UInt64 previousTime = receivedValidators.get(exit.getMessage().getValidatorIndex());
    // if we haven't seen the index or its outside our cache period, then we can just allow here.
    return previousTime == null
        || previousTime.plus(CACHE_DURATAION_MILLIS).isLessThan(currentTimeMillis);
  }

  private SafeFuture<BeaconState> getState() {
    return recentChainData
        .getBestState()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Unable to get best state for voluntary exit processing."));
  }
}
