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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.logic.common.helpers.MathHelpers.bytesToUInt64;
import static tech.pegasys.teku.spec.logic.common.helpers.MathHelpers.integerSquareRoot;
import static tech.pegasys.teku.spec.logic.common.helpers.MathHelpers.uint64ToBytes;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateAccessors;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * PQ's state accessors. The active validators of an epoch are its attesting set (core and orbit),
 * so committees, total active balance, churn limits and the PTC follow from it; proposers are drawn
 * from all attesting candidates and rewards scale with the stake of all active validators.
 */
public class BeaconStateAccessorsPq extends BeaconStateAccessorsGloas {
  private final SpecConfigPq configPq;

  public static BeaconStateAccessorsPq required(final BeaconStateAccessors beaconStateAccessors) {
    checkArgument(
        beaconStateAccessors instanceof BeaconStateAccessorsPq,
        "Expected %s but it was %s",
        BeaconStateAccessorsPq.class,
        beaconStateAccessors.getClass());
    return (BeaconStateAccessorsPq) beaconStateAccessors;
  }

  public BeaconStateAccessorsPq(
      final SpecConfigPq config,
      final SchemaDefinitionsPq schemaDefinitions,
      final PredicatesPq predicates,
      final MiscHelpersPq miscHelpers) {
    super(config, schemaDefinitions, predicates, miscHelpers);
    this.configPq = config;
  }

  /** get_attesting_set: refuses an epoch whose attesting set the state does not hold. */
  public AttestingSet getAttestingSet(final BeaconState state, final UInt64 epoch) {
    final AttestingSet attestingSet =
        BeaconStatePq.required(state)
            .getAttestingSets()
            .get(epoch.mod(configPq.getAttestingSetEpochs()).intValue());
    checkArgument(
        attestingSet.getEpoch().equals(epoch),
        "The state at slot %s holds no attesting set for epoch %s",
        state.getSlot(),
        epoch);
    return attestingSet;
  }

  /**
   * The last epoch whose active validators the state gives: the next. The state holds the attesting
   * sets of the previous, current and next epochs only, not those up to MAX_SEED_LOOKAHEAD.
   */
  @Override
  public UInt64 getMaxLookaheadEpoch(final BeaconState state) {
    return getCurrentEpoch(state).plus(1);
  }

  /** The orbit of {@code epoch}'s attesting set, as a set of validator indices. */
  public IntSet getOrbitIndices(final BeaconState state, final UInt64 epoch) {
    return new IntOpenHashSet(toIntStream(getAttestingSet(state, epoch).getOrbit()).toArray());
  }

  /**
   * get_active_validator_indices: the attesting set (core and orbit) of {@code epoch}, sorted. An
   * epoch's attesting set never changes once written, so it is cached by epoch.
   */
  @Override
  public IntList getActiveValidatorIndices(final BeaconState state, final UInt64 epoch) {
    return BeaconStateCache.getTransitionCaches(state)
        .getActiveValidators()
        .get(
            epoch,
            e -> {
              final AttestingSet attestingSet = getAttestingSet(state, e);
              return IntList.of(
                  IntStream.concat(
                          toIntStream(attestingSet.getCore()), toIntStream(attestingSet.getOrbit()))
                      .sorted()
                      .toArray());
            });
  }

  /**
   * get_eligible_validator_indices: the previous epoch's attesting set, and the slashed validators
   * that are not yet withdrawable.
   */
  public IntList getEligibleValidatorIndices(final BeaconState state) {
    final UInt64 previousEpoch = getPreviousEpoch(state);
    final IntList attesting = getActiveValidatorIndices(state, previousEpoch);
    final SszList<Validator> validators = state.getValidators();
    final IntList eligible = new IntArrayList();
    for (int index = 0; index < validators.size(); index++) {
      final Validator validator = validators.get(index);
      if (contains(attesting, index)
          || (validator.isSlashed()
              && previousEpoch.plus(1).isLessThan(validator.getWithdrawableEpoch()))) {
        eligible.add(index);
      }
    }
    return eligible;
  }

  /** is_active_validator */
  public boolean isActiveValidator(final Validator validator, final UInt64 epoch) {
    return predicates.isActiveValidator(validator, epoch);
  }

  /** get_attesting_candidates: the active, unslashed validators at {@code epoch}. */
  public IntList getAttestingCandidates(final BeaconState state, final UInt64 epoch) {
    final SszList<Validator> validators = state.getValidators();
    final IntList candidates = new IntArrayList();
    for (int index = 0; index < validators.size(); index++) {
      final Validator validator = validators.get(index);
      if (predicates.isActiveValidator(validator, epoch) && !validator.isSlashed()) {
        candidates.add(index);
      }
    }
    return candidates;
  }

  /** get_total_active_stake: the effective balance of all active validators. */
  public UInt64 getTotalActiveStake(final BeaconState state) {
    final UInt64 epoch = getCurrentEpoch(state);
    final SszList<Validator> validators = state.getValidators();
    final IntList active = new IntArrayList();
    for (int index = 0; index < validators.size(); index++) {
      if (predicates.isActiveValidator(validators.get(index), epoch)) {
        active.add(index);
      }
    }
    return getTotalBalance(state, active);
  }

  /** get_total_core_balance: the effective balance of the current epoch's core. */
  public UInt64 getTotalCoreBalance(final BeaconState state) {
    return getTotalBalance(
        state,
        toIntStream(getAttestingSet(state, getCurrentEpoch(state)).getCore()).boxed().toList());
  }

  /**
   * get_fork_choice_indices: the validators whose latest messages fork choice counts, the core of
   * the state's current epoch.
   */
  public IntList getForkChoiceIndices(final BeaconState state) {
    return IntList.of(
        toIntStream(getAttestingSet(state, getCurrentEpoch(state)).getCore()).toArray());
  }

  /**
   * calculate_committee_fraction: a fraction of a slot's share of the stake of the unslashed core,
   * whose votes fork choice counts. It sets the proposer boost and the re-org thresholds.
   */
  @Override
  public UInt64 calculateCommitteeFraction(final BeaconState state, final int committeePercent) {
    final SszList<Validator> validators = state.getValidators();
    final List<Integer> unslashedVoters = new ArrayList<>();
    for (final int index : getForkChoiceIndices(state)) {
      if (!validators.get(index).isSlashed()) {
        unslashedVoters.add(index);
      }
    }
    final UInt64 committeeWeight =
        getTotalBalance(state, unslashedVoters).dividedBy(config.getSlotsPerEpoch());
    return committeeWeight.times(committeePercent).dividedBy(100);
  }

  /** get_beacon_proposer_indices: proposers are drawn from all attesting candidates. */
  @Override
  public List<Integer> getBeaconProposerIndices(final BeaconState state, final UInt64 epoch) {
    final Bytes32 seed = getSeed(state, epoch, Domain.BEACON_PROPOSER);
    return miscHelpers.computeProposerIndices(
        state, epoch, seed, getAttestingCandidates(state, epoch));
  }

  /**
   * get_core_entry_churn_limit: get_exit_churn_limit, in units of quorum drift (an entrant's
   * effective balance counts once, a displaced core validator's twice).
   *
   * <p>process_attesting_set_update reads it after the effective balance updates of the same epoch
   * transition, so the total active balance is computed from the state, not taken from the
   * per-epoch cache.
   */
  public UInt64 getCoreEntryChurnLimit(final BeaconState state) {
    final UInt64 totalActiveBalance =
        getTotalBalance(state, getActiveValidatorIndices(state, getCurrentEpoch(state)));
    final UInt64 churn =
        configPq
            .getMinPerEpochChurnLimitElectra()
            .max(totalActiveBalance.dividedBy(configPq.getChurnLimitQuotientGloas()));
    return churn.minusMinZero(churn.mod(configPq.getEffectiveBalanceIncrement()));
  }

  /** The rank of a validator for the core of an epoch, lowest first (get_core_rank). */
  public record CoreRank(UInt64 balanceShortfall, UInt64 tieBreaker, int index)
      implements Comparable<CoreRank> {
    @Override
    public int compareTo(final CoreRank other) {
      final int byBalance = balanceShortfall.compareTo(other.balanceShortfall);
      if (byBalance != 0) {
        return byBalance;
      }
      final int byTieBreaker = tieBreaker.compareTo(other.tieBreaker);
      if (byTieBreaker != 0) {
        return byTieBreaker;
      }
      return Integer.compare(index, other.index);
    }
  }

  /** get_core_rank */
  public CoreRank getCoreRank(final BeaconState state, final UInt64 epoch, final int index) {
    return getCoreRanks(state, epoch).apply(index);
  }

  /** get_core_rank for many validators of one epoch, its seed computed once. */
  public IntFunction<CoreRank> getCoreRanks(final BeaconState state, final UInt64 epoch) {
    final Bytes32 seed = getSeed(state, epoch, Domain.ORBIT);
    final SszList<Validator> validators = state.getValidators();
    return index ->
        new CoreRank(
            configPq
                .getMaxEffectiveBalanceElectra()
                .minus(validators.get(index).getEffectiveBalance()),
            bytesToUInt64(Hash.sha256(Bytes.concatenate(seed, uint64ToBytes(index))).slice(0, 8)),
            index);
  }

  /** get_attestation_signature_count */
  public static long getAttestationSignatureCount(final BeaconBlockBodyPq body) {
    long count = 0;
    for (final Attestation attestation : body.getAttestations()) {
      count += attestation.getAggregationBits().getBitCount();
    }
    return count + getAttesterSlashingSignatureCount(body);
  }

  /** get_attester_slashing_signature_count */
  public static long getAttesterSlashingSignatureCount(final BeaconBlockBodyPq body) {
    return getAttesterSlashingSignatureCount(body.getAttesterSlashings());
  }

  /** The signatures that {@code attesterSlashings} carry, in both indexed attestations of each. */
  public static long getAttesterSlashingSignatureCount(
      final Iterable<AttesterSlashing> attesterSlashings) {
    long count = 0;
    for (final AttesterSlashing slashing : attesterSlashings) {
      count +=
          slashing.getAttestation1().getAttestingIndices().size()
              + slashing.getAttestation2().getAttestingIndices().size();
    }
    return count;
  }

  /** has_valid_signature_counts */
  public boolean hasValidSignatureCounts(final BeaconBlockBodyPq body) {
    return getAttestationSignatureCount(body) <= configPq.getMaxAttestationSignaturesPerBlock()
        && getAttesterSlashingSignatureCount(body)
            <= configPq.getMaxAttesterSlashingSignaturesPerBlock();
  }

  /** get_base_reward_per_increment: computed from all active stake, cached per epoch. */
  @Override
  public UInt64 getBaseRewardPerIncrement(final BeaconState state) {
    return BeaconStateCache.getTransitionCaches(state)
        .getBaseRewardPerIncrement()
        .get(
            getCurrentEpoch(state),
            __ ->
                configPq
                    .getEffectiveBalanceIncrement()
                    .times(configPq.getBaseRewardFactor())
                    .dividedBy(integerSquareRoot(getTotalActiveStake(state))));
  }

  /**
   * get_attester_base_reward: the base reward of an attester at {@code epoch}, multiplied for an
   * orbit validator as its flag rewards are.
   */
  public UInt64 getAttesterBaseReward(
      final BeaconState state, final int index, final UInt64 epoch) {
    final UInt64 baseReward = getBaseReward(state, index);
    final AttestingSet attestingSet = getAttestingSet(state, epoch);
    final SszUInt64List orbit = attestingSet.getOrbit();
    if (!isInSortedIndices(orbit, index)) {
      return baseReward;
    }
    return baseReward.times(attestingSet.getOrbitCandidateCount()).dividedBy(orbit.size());
  }

  /** get_validator_preregistration */
  public Optional<ValidatorPreregistration> getValidatorPreregistration(
      final BeaconState state, final XmssPublicKey pubkey) {
    return BeaconStatePq.required(state).getValidatorPreregistrations().stream()
        .filter(preregistration -> preregistration.getXmssPublicKey().equals(pubkey))
        .findFirst();
  }

  /** get_builder_preregistration */
  public Optional<BuilderPreregistration> getBuilderPreregistration(
      final BeaconState state, final XmssPublicKey pubkey) {
    return BeaconStatePq.required(state).getBuilderPreregistrations().stream()
        .filter(preregistration -> preregistration.getXmssPublicKey().equals(pubkey))
        .findFirst();
  }

  /** The index of the validator with XMSS key {@code pubkey}, if any. */
  public Optional<Integer> getValidatorIndex(final BeaconState state, final XmssPublicKey pubkey) {
    return BeaconStateCache.getTransitionCaches(state)
        .getXmssValidatorIndexCache()
        .getValidatorIndex(state, pubkey);
  }

  /**
   * The index of the builder with XMSS key {@code pubkey}, if any. Builder indices are reassigned
   * after a builder leaves, so the registry is scanned rather than cached.
   */
  public Optional<Integer> getBuilderIndex(final BeaconState state, final XmssPublicKey pubkey) {
    final SszList<Builder> builders = BeaconStatePq.required(state).getBuilders();
    for (int index = 0; index < builders.size(); index++) {
      if (builders.get(index).getXmssPublicKey().equals(pubkey)) {
        return Optional.of(index);
      }
    }
    return Optional.empty();
  }

  /** Whether a validator's exit has not been initiated. */
  public static boolean isNotExiting(final Validator validator) {
    return validator.getExitEpoch().equals(FAR_FUTURE_EPOCH);
  }

  /** compute_ptc selects PTC_SIZE_IZAR validators. */
  @Override
  protected int getPayloadTimelinessCommitteeSize() {
    return configPq.getPtcSizeIzar();
  }

  static IntStream toIntStream(final SszUInt64List indices) {
    return indices.streamUnboxed().mapToInt(UInt64::intValue);
  }

  // The attesting set's lists are sorted, as are the active validator indices
  private static boolean contains(final IntList sortedIndices, final int index) {
    int low = 0;
    int high = sortedIndices.size() - 1;
    while (low <= high) {
      final int middle = (low + high) >>> 1;
      final int value = sortedIndices.getInt(middle);
      if (value < index) {
        low = middle + 1;
      } else if (value > index) {
        high = middle - 1;
      } else {
        return true;
      }
    }
    return false;
  }

  private static boolean isInSortedIndices(final SszUInt64List sortedIndices, final int index) {
    int low = 0;
    int high = sortedIndices.size() - 1;
    while (low <= high) {
      final int middle = (low + high) >>> 1;
      final long value = sortedIndices.getElement(middle).longValue();
      if (value < index) {
        low = middle + 1;
      } else if (value > index) {
        high = middle - 1;
      } else {
        return true;
      }
    }
    return false;
  }
}
