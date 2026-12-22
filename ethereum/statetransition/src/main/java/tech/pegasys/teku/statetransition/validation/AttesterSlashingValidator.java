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

import java.util.Optional;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedSet;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason;
import tech.pegasys.teku.storage.client.RecentChainData;

public class AttesterSlashingValidator implements OperationValidator<AttesterSlashing> {

  private static final Logger LOG = LogManager.getLogger();

  private final RecentChainData recentChainData;
  private final Set<UInt64> seenIndices;
  private final Spec spec;
  private final GossipValidationHelper gossipValidationHelper;
  private final AttesterSlashingRejection attesterSlashingRejection;

  public AttesterSlashingValidator(
      final RecentChainData recentChainData,
      final Spec spec,
      final GossipValidationHelper gossipValidationHelper,
      final AttesterSlashingRejection attesterSlashingRejection) {
    this.recentChainData = recentChainData;
    this.spec = spec;
    this.gossipValidationHelper = gossipValidationHelper;
    this.attesterSlashingRejection = attesterSlashingRejection;
    // Hold every index of the largest possible slashing, so that accepting it does not evict its
    // own indices. This bound (131,072 on mainnet) is not a realistic slashing size: even 10,000
    // intersecting indices would need a large share of the network double voting in the same
    // slot. It is still safe to use because the backing map only grows as entries are added, so
    // the extra memory is only used if we ever see such a mass slashing event. Peers can't fill it
    // either: indices are only added once the slashing is fully validated, which needs real
    // conflicting signatures from every intersecting validator.
    final SpecConfig specConfig = spec.getGenesisSpecConfig();
    final long maxSlashingIndices =
        (long) specConfig.getMaxValidatorsPerCommittee() * specConfig.getMaxCommitteesPerSlot();
    this.seenIndices =
        LimitedSet.createSynchronizedLRU(
            (int) Math.max(VALID_VALIDATOR_INDEX_SET_SIZE, maxSlashingIndices));
  }

  @Override
  public SafeFuture<InternalValidationResult> validateForGossip(final AttesterSlashing slashing) {
    // Checked first, at the current slot with clock disparity, so that the slashing is neither
    // recorded as seen, verified, added to the pool, broadcast nor applied to fork choice.
    if (attesterSlashingRejection.appliesTo(
        spec.atSlot(gossipValidationHelper.getMaxCurrentSlot()).getMilestone())) {
      return SafeFuture.completedFuture(
          InternalValidationResult.ignore(AttesterSlashingRejection.SLASHING_IGNORED));
    }

    if (exceedsPqSignatureLimit(slashing)) {
      return SafeFuture.completedFuture(
          InternalValidationResult.reject("too many attester slashing signatures"));
    }

    if (!includesUnseenIndexToSlash(slashing.getIntersectingValidatorIndices())) {
      LOG.trace("AttesterSlashingValidator: Slashing is not the first one for any validator.");
      return SafeFuture.completedFuture(InternalValidationResult.IGNORE);
    }

    return getState()
        .thenApply(
            state -> {
              final Optional<OperationInvalidReason> invalidReason =
                  spec.validateAttesterSlashing(state, slashing);
              if (invalidReason.isPresent()) {
                return InternalValidationResult.create(
                    ValidationResultCode.REJECT, invalidReason.get().describe());
              }

              if (seenIndices.addAll(slashing.getIntersectingValidatorIndices())) {
                return InternalValidationResult.ACCEPT;
              } else {
                LOG.trace(
                    "AttesterSlashingValidator: Slashing is not the first one for any validator.");
                return InternalValidationResult.IGNORE;
              }
            });
  }

  @Override
  public Optional<OperationInvalidReason> validateForBlockInclusion(
      final BeaconState stateAtBlockSlot, final AttesterSlashing slashing) {
    // Also drops slashings pooled before activation, from the first block the rule applies to
    if (attesterSlashingRejection.appliesTo(
        spec.atSlot(stateAtBlockSlot.getSlot()).getMilestone())) {
      return Optional.of(() -> AttesterSlashingRejection.SLASHING_IGNORED);
    }
    // The signature *is* verified during the state checks as part of isValidIndexedAttestation
    return spec.validateAttesterSlashing(stateAtBlockSlot, slashing);
  }

  /**
   * From PQ, each attesting index carries its own signature, and the topic rejects an attester
   * slashing with more signatures than a block can carry (validate_attester_slashing_gossip). A
   * validator splits a larger one instead.
   */
  private boolean exceedsPqSignatureLimit(final AttesterSlashing slashing) {
    if (!slashing.getAttestation1().isXmssSigned()) {
      return false;
    }
    final int maxSignatures =
        SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig())
            .getMaxAttesterSlashingSignaturesPerBlock();
    return slashing.getAttestation1().getAttestingIndices().size()
            + slashing.getAttestation2().getAttestingIndices().size()
        > maxSignatures;
  }

  private boolean includesUnseenIndexToSlash(final Set<UInt64> intersectingIndices) {
    return !seenIndices.containsAll(intersectingIndices);
  }

  private SafeFuture<BeaconState> getState() {
    return recentChainData
        .getBestState()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Unable to get best state for attester slashing processing."));
  }
}
