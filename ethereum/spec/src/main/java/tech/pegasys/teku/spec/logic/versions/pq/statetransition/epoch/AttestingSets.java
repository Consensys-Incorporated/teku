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

package tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetSchema;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq.CoreRank;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * The attesting set update of PQ's epoch processing: the core of the epoch after next, with its
 * entry churn, and the orbit drawn from the candidates outside it.
 */
public class AttestingSets {
  private final SpecConfigPq specConfig;
  private final MiscHelpersPq miscHelpers;
  private final BeaconStateAccessorsPq beaconStateAccessors;
  private final AttestingSetSchema attestingSetSchema;

  public AttestingSets(
      final SpecConfigPq specConfig,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final SchemaDefinitionsPq schemaDefinitions) {
    this.specConfig = specConfig;
    this.miscHelpers = miscHelpers;
    this.beaconStateAccessors = beaconStateAccessors;
    this.attestingSetSchema = schemaDefinitions.getAttestingSetSchema();
  }

  /** process_attesting_set_update: fix the attesting set of the epoch after next. */
  public void processAttestingSetUpdate(final MutableBeaconStatePq state) {
    final UInt64 epoch =
        beaconStateAccessors.getCurrentEpoch(state).plus(specConfig.getMinSeedLookahead() + 1);
    final IntList core = computeCoreIndicesAndUpdateChurn(state, epoch);
    final IntSet coreIndices = new IntOpenHashSet(core);
    final IntList orbitCandidates = new IntArrayList();
    beaconStateAccessors
        .getAttestingCandidates(state, epoch)
        .forEach(
            index -> {
              if (!coreIndices.contains(index)) {
                orbitCandidates.add(index);
              }
            });
    state
        .getAttestingSets()
        .set(
            epoch.mod(specConfig.getAttestingSetEpochs()).intValue(),
            attestingSetSchema.create(
                epoch,
                toUInt64List(core),
                toUInt64List(computeOrbitIndices(state, epoch, orbitCandidates)),
                UInt64.valueOf(orbitCandidates.size())));
  }

  /**
   * compute_core_indices_and_update_churn: update the core entry balance and return the core of
   * {@code epoch}, in rank order.
   *
   * <p>The target core is the top CORE_SIZE by rank of the core and the non-exiting candidates. Its
   * validators outside the core enter in rank order while the budget lasts. The budget is the
   * carried balance, the core entry churn and the balance of departed core validators, and it is
   * carried only while an entrant waits. During an inactivity leak no validator enters a non-empty
   * core, and the carried balance grows only by departures, up to MAX_EFFECTIVE_BALANCE_PQ.
   */
  public IntList computeCoreIndicesAndUpdateChurn(
      final MutableBeaconStatePq state, final UInt64 epoch) {
    final SszList<Validator> validators = state.getValidators();
    final IntList candidates = beaconStateAccessors.getAttestingCandidates(state, epoch);
    final IntSet candidateSet = new IntOpenHashSet(candidates);
    final IntList previousCore = new IntArrayList();
    beaconStateAccessors
        .getAttestingSet(state, epoch.minus(1))
        .getCore()
        .streamUnboxed()
        .forEach(index -> previousCore.add(index.intValue()));

    // Core validators that are no longer candidates leave
    final IntList stayingCore = new IntArrayList();
    UInt64 departedBalance = UInt64.ZERO;
    for (final int index : previousCore) {
      if (candidateSet.contains(index)) {
        stayingCore.add(index);
      } else {
        departedBalance = departedBalance.plus(validators.get(index).getEffectiveBalance());
      }
    }
    final IntSet core = new IntOpenHashSet(stayingCore);

    // During an inactivity leak no validator enters a non-empty core
    if (beaconStateAccessors.isInactivityLeak(state) && !core.isEmpty()) {
      state.setCoreEntryBalance(
          state
              .getCoreEntryBalance()
              .plus(departedBalance)
              .min(specConfig.getMaxEffectiveBalancePq()));
      return stayingCore;
    }
    UInt64 budget =
        state
            .getCoreEntryBalance()
            .plus(beaconStateAccessors.getCoreEntryChurnLimit(state))
            .plus(departedBalance);

    // The target core is the top of the core and the non-exiting candidates
    final IntFunction<CoreRank> ranks = beaconStateAccessors.getCoreRanks(state, epoch);
    final IntSet eligible = new IntOpenHashSet(core);
    for (final int index : candidates) {
      if (validators.get(index).getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        eligible.add(index);
      }
    }
    final int[] target = sortByRank(eligible, ranks);
    final int targetSize = Math.min(target.length, specConfig.getCoreSize());

    // Target validators outside the core enter in rank order while the budget lasts
    int entrantCount = 0;
    final IntList admitted = new IntArrayList();
    boolean waiting = false;
    for (int i = 0; i < targetSize; i++) {
      final int index = target[i];
      if (core.contains(index)) {
        continue;
      }
      entrantCount++;
      if (waiting) {
        continue;
      }
      final UInt64 balance = validators.get(index).getEffectiveBalance();
      if (balance.isGreaterThan(budget)) {
        waiting = true;
        continue;
      }
      admitted.add(index);
      budget = budget.minus(balance);
    }
    // The leftover budget is kept only while an entrant waits
    state.setCoreEntryBalance(admitted.size() < entrantCount ? budget : UInt64.ZERO);

    // Each entrant takes a free seat or displaces the lowest-ranked core validator
    final IntSet ranked = new IntOpenHashSet(core);
    ranked.addAll(admitted);
    final int[] newCore = sortByRank(ranked, ranks);
    return IntList.of(Arrays.copyOf(newCore, Math.min(newCore.length, specConfig.getCoreSize())));
  }

  /**
   * compute_orbit_indices: ORBIT_SIZE validators of the candidates outside the core, drawn
   * uniformly without replacement, in the order of their indices.
   */
  public IntList computeOrbitIndices(
      final MutableBeaconStatePq state, final UInt64 epoch, final IntList orbitCandidates) {
    final Bytes32 seed = beaconStateAccessors.getSeed(state, epoch, Domain.ORBIT);
    final int total = orbitCandidates.size();
    final int size = Math.min(specConfig.getOrbitSize(), total);
    final int[] orbit = new int[size];
    for (int i = 0; i < size; i++) {
      orbit[i] = orbitCandidates.getInt(miscHelpers.computeShuffledIndex(i, total, seed));
    }
    Arrays.sort(orbit);
    return IntList.of(orbit);
  }

  private static int[] sortByRank(final IntSet indices, final IntFunction<CoreRank> ranks) {
    return indices
        .intStream()
        .mapToObj(ranks)
        .sorted(Comparator.naturalOrder())
        .mapToInt(CoreRank::index)
        .toArray();
  }

  private static List<UInt64> toUInt64List(final IntList indices) {
    return indices.intStream().mapToObj(UInt64::valueOf).toList();
  }
}
