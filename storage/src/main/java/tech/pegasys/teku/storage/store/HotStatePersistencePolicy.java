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

package tech.pegasys.teku.storage.store;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.blocks.StateAndBlockSummary;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;

/** Selects which hot states to persist and which persisted states to use for regeneration. */
abstract class HotStatePersistencePolicy {

  protected final Spec spec;

  private HotStatePersistencePolicy(final Spec spec) {
    this.spec = spec;
  }

  /** Persists the post-state of the first block of every {@code epochs}-th epoch; 0 for none. */
  static HotStatePersistencePolicy everyNthEpoch(final Spec spec, final int epochs) {
    return new EveryNthEpoch(spec, epochs);
  }

  /** Whether {@code slot} is the first slot of its epoch. */
  final boolean isEpochStartSlot(final UInt64 slot) {
    return spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(slot)).equals(slot);
  }

  /**
   * Whether a block at {@code blockSlot} whose parent is at {@code parentSlot} is the first block
   * of an {@code epochs}-th epoch; false if the parent is unknown.
   *
   * @param epochs the interval in epochs, which must be positive
   */
  protected final boolean isFirstBlockOfNthEpoch(
      final UInt64 blockSlot, final Optional<UInt64> parentSlot, final int epochs) {
    return parentSlot
        .map(
            slot ->
                spec.getGenesisSpec()
                    .miscHelpers()
                    .isSlotAtNthEpochBoundary(blockSlot, slot, epochs))
        .orElse(false);
  }

  /** Registers the metrics of this policy. */
  void startMetrics(final MetricsSystem metricsSystem) {}

  /**
   * The post-state of {@code blockRoot} if it is in memory.
   *
   * @param blockStates the block states cache
   * @param epochStates the epoch states cache, if enabled
   */
  abstract Optional<BeaconState> getBlockStateIfAvailable(
      Bytes32 blockRoot,
      Function<Bytes32, Optional<StateAndBlockSummary>> blockStates,
      Optional<Map<Bytes32, StateAndBlockSummary>> epochStates);

  /** The hot states the transaction makes due for persisting, by block root. */
  abstract Map<Bytes32, BeaconState> selectStatesToPersist(TransactionView transaction);

  /**
   * The block whose persisted state can serve as the regeneration base of the block at {@code
   * slot}, its descendants included, if the block makes one known: walking back from a target
   * block, the first block for which this is present gives the nearest persisted base.
   *
   * @param blockSlot the slot of a block known to the store
   */
  abstract Optional<SlotAndBlockRoot> getPersistedBase(
      UInt64 slot, Bytes32 root, Bytes32 parentRoot, Function<Bytes32, Optional<UInt64>> blockSlot);

  /**
   * How many epochs before the persisted base a closer in-memory state may be, and still be
   * preferred to loading the persisted base.
   */
  abstract int getReplayToleranceInEpochs();

  /** What the policy reads from a store transaction to select the hot states to persist. */
  interface TransactionView {

    /** The blocks the transaction adds that it does not prune. */
    Collection<SignedBlockAndState> blocks();

    /** The slot of a block of the transaction or of the store. */
    Optional<UInt64> blockSlot(Bytes32 root);
  }

  private static class EveryNthEpoch extends HotStatePersistencePolicy {
    private static final Logger LOG = LogManager.getLogger();

    private final int epochs;

    private EveryNthEpoch(final Spec spec, final int epochs) {
      super(spec);
      this.epochs = epochs;
    }

    @Override
    Optional<BeaconState> getBlockStateIfAvailable(
        final Bytes32 blockRoot,
        final Function<Bytes32, Optional<StateAndBlockSummary>> blockStates,
        final Optional<Map<Bytes32, StateAndBlockSummary>> epochStates) {
      return blockStates.apply(blockRoot).map(StateAndBlockSummary::getState);
    }

    @Override
    Map<Bytes32, BeaconState> selectStatesToPersist(final TransactionView transaction) {
      if (epochs <= 0) {
        return Map.of();
      }
      final Map<Bytes32, BeaconState> statesToPersist =
          transaction.blocks().stream()
              .filter(
                  block ->
                      isFirstBlockOfNthEpoch(
                          block.getSlot(), transaction.blockSlot(block.getParentRoot()), epochs))
              .collect(
                  Collectors.toMap(SignedBlockAndState::getRoot, SignedBlockAndState::getState));
      if (!statesToPersist.isEmpty()) {
        LOG.trace("Persist {} hot states", statesToPersist.size());
      }
      return statesToPersist;
    }

    @Override
    Optional<SlotAndBlockRoot> getPersistedBase(
        final UInt64 slot,
        final Bytes32 root,
        final Bytes32 parentRoot,
        final Function<Bytes32, Optional<UInt64>> blockSlot) {
      if (epochs <= 0) {
        return Optional.empty();
      }
      if (isFirstBlockOfNthEpoch(slot, blockSlot.apply(parentRoot), epochs)) {
        return Optional.of(new SlotAndBlockRoot(slot, root));
      }
      return Optional.empty();
    }

    @Override
    int getReplayToleranceInEpochs() {
      return epochs;
    }

    @Override
    public String toString() {
      return "every " + epochs + " epochs";
    }
  }
}
