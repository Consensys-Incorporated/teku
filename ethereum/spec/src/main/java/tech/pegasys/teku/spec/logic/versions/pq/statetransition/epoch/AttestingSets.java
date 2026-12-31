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
import tech.pegasys.teku.spec.config.SpecConfig;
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
    final IntList core = computeCore(state, epoch);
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

  private IntList computeCore(final MutableBeaconStatePq state, final UInt64 epoch) {
    if (!hasCoreSizeCycle()) {
      return computeCoreIndicesAndUpdateChurn(state, epoch);
    }
    return isFirstEpochOfCoreSize(epoch)
        ? computeRankedCore(state, epoch)
        : getCore(state, epoch.minus(1));
  }

  /**
   * compute_core_indices_and_update_churn: update the core entry balance and return the core of
   * {@code epoch}, in the order of its indices.
   *
   * <p>Core validators stay while active, slashed ones until their exit epoch. The target core is
   * the top CORE_SIZE by rank of the core and the non-exiting candidates. Its validators outside
   * the core enter in rank order while the budget lasts, each taking a free seat or displacing the
   * lowest-ranked staying validator, whose effective balance then counts twice on top of the
   * entrant's. The budget is the carried balance and the core entry churn, and it is carried only
   * while an entrant waits. During an inactivity leak no validator enters a non-empty core and the
   * carried balance is left as it is.
   */
  public IntList computeCoreIndicesAndUpdateChurn(
      final MutableBeaconStatePq state, final UInt64 epoch) {
    final SszList<Validator> validators = state.getValidators();
    final IntList previousCore = getCore(state, epoch.minus(1));

    // Core validators stay while active, slashed ones until their exit epoch
    final IntSet core = new IntOpenHashSet();
    for (final int index : previousCore) {
      if (beaconStateAccessors.isActiveValidator(validators.get(index), epoch)) {
        core.add(index);
      }
    }

    // During an inactivity leak no validator enters a non-empty core
    if (beaconStateAccessors.isInactivityLeak(state) && !core.isEmpty()) {
      return sortByIndex(core);
    }
    UInt64 budget =
        state.getCoreEntryBalance().plus(beaconStateAccessors.getCoreEntryChurnLimit(state));

    // The target core is the top of the core and the non-exiting candidates
    final IntList candidates = beaconStateAccessors.getAttestingCandidates(state, epoch);
    final IntFunction<CoreRank> ranks = beaconStateAccessors.getCoreRanks(state, epoch);
    final IntSet eligible = new IntOpenHashSet(core);
    for (final int index : candidates) {
      if (validators.get(index).getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        eligible.add(index);
      }
    }
    final int[] target = sortByRank(eligible, ranks);
    final int targetSize = Math.min(target.length, specConfig.getCoreSize());
    final IntList entrants = new IntArrayList();
    for (int i = 0; i < targetSize; i++) {
      if (!core.contains(target[i])) {
        entrants.add(target[i]);
      }
    }

    // Target validators outside the core enter in rank order while the budget lasts. Each takes a
    // free seat or displaces the lowest-ranked staying validator, which counts twice.
    final IntList staying = IntArrayList.wrap(sortByRank(core, ranks));
    final IntList admitted = new IntArrayList();
    for (final int index : entrants) {
      UInt64 cost = validators.get(index).getEffectiveBalance();
      final boolean displaces = staying.size() + admitted.size() >= specConfig.getCoreSize();
      if (displaces) {
        cost =
            cost.plus(
                validators.get(staying.getInt(staying.size() - 1)).getEffectiveBalance().times(2));
      }
      if (cost.isGreaterThan(budget)) {
        break;
      }
      if (displaces) {
        staying.removeInt(staying.size() - 1);
      }
      admitted.add(index);
      budget = budget.minus(cost);
    }
    // The leftover budget is kept only while an entrant waits
    state.setCoreEntryBalance(admitted.size() < entrants.size() ? budget : UInt64.ZERO);

    final IntSet newCore = new IntOpenHashSet(staying);
    newCore.addAll(admitted);
    return sortByIndex(newCore);
  }

  /**
   * compute_ranked_core: the top compute_core_size(epoch) non-exiting candidates by rank, in the
   * order of their indices. A size cycle selects a core this way in the first epoch of each size,
   * without entry churn, and keeps it for the other epochs of that size.
   */
  private IntList computeRankedCore(final MutableBeaconStatePq state, final UInt64 epoch) {
    final SszList<Validator> validators = state.getValidators();
    final IntSet eligible = new IntOpenHashSet();
    for (final int index : beaconStateAccessors.getAttestingCandidates(state, epoch)) {
      if (validators.get(index).getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        eligible.add(index);
      }
    }
    final int[] ranked = sortByRank(eligible, beaconStateAccessors.getCoreRanks(state, epoch));
    final int[] core =
        Arrays.copyOf(ranked, Math.min(ranked.length, miscHelpers.computeCoreSize(epoch)));
    Arrays.sort(core);
    return IntList.of(core);
  }

  private boolean hasCoreSizeCycle() {
    return specConfig.getCoreSizeCycleEpochs() > 1;
  }

  private boolean isFirstEpochOfCoreSize(final UInt64 epoch) {
    return epoch.mod(specConfig.getCoreSizeHoldEpochs()).isZero();
  }

  private IntList getCore(final MutableBeaconStatePq state, final UInt64 epoch) {
    return IntArrayList.toList(
        beaconStateAccessors
            .getAttestingSet(state, epoch)
            .getCore()
            .streamUnboxed()
            .mapToInt(UInt64::intValue));
  }

  /**
   * initialize_attesting_sets: an empty attesting set for the epoch before the current one, if any,
   * and the attesting sets of the current epoch and the next. They share a core of the top
   * candidates by rank, unless the next epoch is the first one of another size in a size cycle.
   * Used at genesis and at the upgrade.
   */
  public void initializeAttestingSets(final MutableBeaconStatePq state) {
    final UInt64 epoch = beaconStateAccessors.getCurrentEpoch(state);
    final int attestingSetEpochs = specConfig.getAttestingSetEpochs();
    if (epoch.isGreaterThan(SpecConfig.GENESIS_EPOCH)) {
      final UInt64 previousEpoch = epoch.minus(1);
      state
          .getAttestingSets()
          .set(
              previousEpoch.mod(attestingSetEpochs).intValue(),
              attestingSetSchema.create(previousEpoch, List.of(), List.of(), UInt64.ZERO));
    }
    IntList core = computeRankedCore(state, epoch);
    for (final UInt64 nextEpoch : List.of(epoch, epoch.plus(1))) {
      if (!nextEpoch.equals(epoch) && hasCoreSizeCycle() && isFirstEpochOfCoreSize(nextEpoch)) {
        core = computeRankedCore(state, nextEpoch);
      }
      final IntSet coreIndices = new IntOpenHashSet(core);
      final IntList orbitCandidates = new IntArrayList();
      beaconStateAccessors
          .getAttestingCandidates(state, nextEpoch)
          .forEach(
              index -> {
                if (!coreIndices.contains(index)) {
                  orbitCandidates.add(index);
                }
              });
      state
          .getAttestingSets()
          .set(
              nextEpoch.mod(attestingSetEpochs).intValue(),
              attestingSetSchema.create(
                  nextEpoch,
                  toUInt64List(core),
                  toUInt64List(computeOrbitIndices(state, nextEpoch, orbitCandidates)),
                  UInt64.valueOf(orbitCandidates.size())));
    }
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

  private static IntList sortByIndex(final IntSet indices) {
    return IntList.of(indices.intStream().sorted().toArray());
  }

  private static List<UInt64> toUInt64List(final IntList indices) {
    return indices.intStream().mapToObj(UInt64::valueOf).toList();
  }
}
