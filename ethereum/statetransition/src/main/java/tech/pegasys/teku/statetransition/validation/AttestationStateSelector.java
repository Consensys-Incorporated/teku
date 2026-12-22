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

import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;

import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.hyperledger.besu.plugin.services.metrics.Counter;
import org.hyperledger.besu.plugin.services.metrics.LabelledMetric;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.forkchoice.ProtoNodeData;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;

public class AttestationStateSelector {
  private static final Logger LOG = LogManager.getLogger();
  private final Spec spec;
  private final RecentChainData recentChainData;

  private final LabelledMetric<Counter> appliedSelectorRule;

  public AttestationStateSelector(
      final Spec spec, final RecentChainData recentChainData, final MetricsSystem metricsSystem) {
    this.spec = spec;
    this.recentChainData = recentChainData;

    appliedSelectorRule =
        metricsSystem.createLabelledCounter(
            TekuMetricCategory.NETWORK,
            "attestation_state_selector_total",
            "Counter of the rules applied successfully to find a state against which to validate a gossipped attestation",
            "rule_applied");
  }

  /**
   * The state fork choice validates an attestation against. On PQ it is the state of the target
   * checkpoint (get_checkpoint_state in validate_on_attestation): a committee depends on its
   * branch's attesting set, so the head state, which gossip reads, may give another branch's
   * committee. Before PQ, any state with the target's shuffling gives the same committees.
   */
  public SafeFuture<Optional<BeaconState>> getStateForForkChoice(
      final AttestationData attestationData) {
    final Checkpoint target = attestationData.getTarget();
    if (spec.atEpoch(target.getEpoch()).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR)) {
      appliedSelectorRule.labels("pq_target_checkpoint_state").inc();
      return recentChainData.retrieveCheckpointState(target);
    }
    return getStateToValidate(attestationData);
  }

  public SafeFuture<Optional<BeaconState>> getStateToValidate(
      final AttestationData attestationData) {
    final Optional<ChainHead> maybeChainHead = recentChainData.getChainHead();
    if (maybeChainHead.isEmpty()) {
      return completedFuture(Optional.empty());
    }
    final ChainHead chainHead = maybeChainHead.get();

    final Bytes32 targetBlockRoot = attestationData.getBeaconBlockRoot();
    final UInt64 attestationEpoch = attestationData.getTarget().getEpoch();

    if (spec.atEpoch(attestationEpoch).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR)) {
      return getHeadStateAtTargetEpoch(chainHead, attestationEpoch);
    }

    // If targetBlockRoot is the current chain head, use the chain head
    if (chainHead.getRoot().equals(targetBlockRoot)) {
      appliedSelectorRule.labels("chain_head_is_target").inc();
      return chainHead
          .getState()
          .thenCompose(state -> resolveStateForAttestation(attestationData, state));
    }

    final UInt64 headEpoch = spec.computeEpochAtSlot(chainHead.getSlot());
    final boolean isWithinHistoricalEpochs =
        attestationEpoch
            .plus(spec.getSpecConfig(headEpoch).getEpochsPerHistoricalVector())
            .isGreaterThan(headEpoch);
    final UInt64 earliestSlot =
        spec.getEarliestQueryableSlotForBeaconCommitteeInTargetEpoch(attestationEpoch);
    if (isWithinHistoricalEpochs
        && isAncestorOfChainHead(chainHead.getRoot(), targetBlockRoot)
        && hasSameShuffling(chainHead.getRoot(), targetBlockRoot, earliestSlot)) {
      appliedSelectorRule.labels("ancestor_of_head").inc();
      return chainHead.getState().thenApply(Optional::of);
    }

    // If the attestation is within the lookahead period for the finalized state, use that
    // If the target block doesn't descend from finalized the attestation is invalid
    final BeaconState finalizedState = recentChainData.getStore().getLatestFinalized().getState();
    if (finalizedState.getSlot().isGreaterThanOrEqualTo(earliestSlot)) {
      appliedSelectorRule.labels("attestation_within_lookahead").inc();
      return completedFuture(Optional.of(finalizedState));
    }

    final Optional<UInt64> targetBlockSlot = recentChainData.getSlotForBlockRoot(targetBlockRoot);
    if (targetBlockSlot.isEmpty()) {
      // Block became unknown, so ignore it
      appliedSelectorRule.labels("block_became_unknown").inc();
      return completedFuture(Optional.empty());
    }

    // We generally have the chain head states, so attempt to locate which chain head is a
    // descendent and use that
    if (isWithinHistoricalEpochs) {
      // if it's an ancestor of any chain head within historic slots, use that chain head.
      final Optional<BeaconState> maybeChainHeadData =
          recentChainData.getChainHeads().stream()
              .filter(
                  head ->
                      isAncestorOfChainHead(head.getRoot(), targetBlockRoot, targetBlockSlot.get())
                          && hasSameShuffling(
                              head.getRoot(), targetBlockRoot, targetBlockSlot.get(), earliestSlot))
              .findFirst()
              .flatMap(
                  protoNodeData -> {
                    LOG.trace(
                        "Found chain for target {}, chain head {}",
                        () -> attestationData.getTarget().getRoot(),
                        protoNodeData::getStateRoot);
                    return recentChainData
                        .getStore()
                        .getBlockStateIfAvailable(protoNodeData.getRoot());
                  });
      if (maybeChainHeadData.isPresent()) {
        appliedSelectorRule.labels("ancestor_of_fork").inc();
        return completedFuture(maybeChainHeadData);
      }
    }

    // Check if the attestations head block state is already available in cache and usable
    if (targetBlockSlot.get().isGreaterThanOrEqualTo(earliestSlot)) {
      final Optional<BeaconState> maybeState =
          recentChainData.getStore().getBlockStateIfAvailable(targetBlockRoot);
      if (maybeState.isPresent()) {
        LOG.debug(
            "Found state in cache for attestationData target {}, source {}, head {} , slot {}",
            attestationData.getTarget().getRoot(),
            attestationData.getSource().getRoot(),
            attestationData.getBeaconBlockRoot(),
            attestationData.getSlot());
        appliedSelectorRule.labels("state_in_cache").inc();
        return SafeFuture.completedFuture(maybeState);
      }
    }

    if (isJustificationTooOld(targetBlockRoot, targetBlockSlot.get())) {
      // we already justified a more recent slot on all compatible heads
      LOG.debug(
          "Ignored attestation gossip: attestationData target {}, source {}, head {} , slot {}",
          attestationData.getTarget().getRoot(),
          attestationData.getSource().getRoot(),
          attestationData.getBeaconBlockRoot(),
          attestationData.getSlot());
      appliedSelectorRule.labels("justified_more_recent_slot").inc();
      return completedFuture(Optional.empty());
    }

    final Checkpoint requiredCheckpoint;
    if (targetBlockSlot.get().isLessThan(earliestSlot)) {
      // Target block is from before the earliest slot so just roll it forward.
      requiredCheckpoint = new Checkpoint(spec.computeEpochAtSlot(earliestSlot), targetBlockRoot);
    } else {
      final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
          recentChainData.getForkChoiceStrategy().orElseThrow();
      final Optional<Bytes32> maybeAncestorRoot =
          forkChoiceStrategy.getAncestor(targetBlockRoot, earliestSlot);
      if (maybeAncestorRoot.isEmpty()) {
        // The target block has become unknown or doesn't extend from finalized anymore
        // so we can now ignore it.
        appliedSelectorRule.labels("target_block_now_unknown").inc();
        return completedFuture(Optional.empty());
      }
      requiredCheckpoint =
          new Checkpoint(spec.computeEpochAtSlot(earliestSlot), maybeAncestorRoot.get());
    }
    LOG.trace(
        "Retrieving checkpoint state for attestationData target {}, source {}, head {} , slot {}; required checkpoint block root {}",
        attestationData.getTarget().getRoot(),
        attestationData.getSource().getRoot(),
        attestationData.getBeaconBlockRoot(),
        attestationData.getSlot(),
        requiredCheckpoint.getRoot());
    appliedSelectorRule.labels("retrieve_checkpoint_state").inc();
    return recentChainData.retrieveCheckpointState(requiredCheckpoint);
  }

  private Boolean isAncestorOfChainHead(final Bytes32 headRoot, final Bytes32 blockRoot) {
    return recentChainData
        .getSlotForBlockRoot(blockRoot)
        .map(blockSlot -> isAncestorOfChainHead(headRoot, blockRoot, blockSlot))
        .orElse(false);
  }

  private Boolean isAncestorOfChainHead(
      final Bytes32 headRoot, final Bytes32 blockRoot, final UInt64 blockSlot) {
    return recentChainData
        .getForkChoiceStrategy()
        .orElseThrow()
        .getAncestor(headRoot, blockSlot)
        .map(canonicalRoot -> canonicalRoot.equals(blockRoot))
        .orElse(false);
  }

  private boolean hasSameShuffling(
      final Bytes32 headRoot, final Bytes32 blockRoot, final UInt64 earliestSlot) {
    return recentChainData
        .getSlotForBlockRoot(blockRoot)
        .map(blockSlot -> hasSameShuffling(headRoot, blockRoot, blockSlot, earliestSlot))
        .orElse(false);
  }

  /**
   * The committees of the target epoch are decided by the chain up to the slot before {@code
   * earliestSlot}. A state of a descendant of {@code blockRoot} has the same committees as {@code
   * blockRoot} only if the descendant's chain has no block after {@code blockRoot} up to that slot.
   * Otherwise its RANDAO mix, and so its shuffling, can differ.
   */
  private boolean hasSameShuffling(
      final Bytes32 headRoot,
      final Bytes32 blockRoot,
      final UInt64 blockSlot,
      final UInt64 earliestSlot) {
    if (blockSlot.isGreaterThanOrEqualTo(earliestSlot)) {
      return true;
    }
    return recentChainData
        .getForkChoiceStrategy()
        .orElseThrow()
        .getAncestor(headRoot, earliestSlot.minusMinZero(1))
        .map(decisionRoot -> decisionRoot.equals(blockRoot))
        .orElse(false);
  }

  private Boolean isJustifiedCheckpointOfHeadOlderOrEqualToAttestationJustifiedSlot(
      final ProtoNodeData head, final UInt64 justifiedBlockSlot) {
    final Checkpoint justifiedCheckpoint = head.getCheckpoints().getJustifiedCheckpoint();
    final Optional<UInt64> maybeHeadJustifiedSlot =
        recentChainData.getSlotForBlockRoot(justifiedCheckpoint.getRoot());
    return maybeHeadJustifiedSlot
        .map(slot -> slot.isLessThanOrEqualTo(justifiedBlockSlot))
        .orElse(false);
  }

  private boolean isJustificationTooOld(
      final Bytes32 justifiedRoot, final UInt64 justifiedBlockSlot) {

    return recentChainData.getChainHeads().stream()
        // must be attesting to a viable chain
        .filter(head -> isAncestorOfChainHead(head.getRoot(), justifiedRoot, justifiedBlockSlot))
        // must be attesting to something that progresses justification
        .filter(
            head ->
                isJustifiedCheckpointOfHeadOlderOrEqualToAttestationJustifiedSlot(
                    head, justifiedBlockSlot))
        .findFirst()
        .isEmpty();
  }

  /**
   * PQ reads committees from the head state processed to the target epoch, since a state holds only
   * three epochs of attesting sets (validate_beacon_attestation_gossip). Empty, so the attestation
   * is ignored, when the target is older than the head state's previous epoch: the clock disparity
   * admits a target two epochs before it.
   */
  private SafeFuture<Optional<BeaconState>> getHeadStateAtTargetEpoch(
      final ChainHead chainHead, final UInt64 targetEpoch) {
    final UInt64 headEpoch = spec.computeEpochAtSlot(chainHead.getSlot());
    if (targetEpoch.plus(1).isLessThan(headEpoch)) {
      appliedSelectorRule.labels("pq_target_older_than_head_state").inc();
      return completedFuture(Optional.empty());
    }
    if (headEpoch.isLessThan(targetEpoch)) {
      appliedSelectorRule.labels("pq_head_state_processed_to_target").inc();
      return chainHead
          .getState()
          .thenCompose(
              headState ->
                  recentChainData
                      .getStore()
                      .retrieveCheckpointState(
                          new Checkpoint(targetEpoch, chainHead.getRoot()), headState));
    }
    appliedSelectorRule.labels("pq_head_state").inc();
    return chainHead.getState().thenApply(Optional::of);
  }

  /**
   * Committee information is only guaranteed to be stable up to 1 epoch ahead, if block attested to
   * is too old, we need to roll the corresponding state forward to process the attestation
   *
   * @param attestationData The attestation data to be processed
   * @param blockState The state corresponding to the block being attested to
   * @return The state to use for validation of this attestation
   */
  private SafeFuture<Optional<BeaconState>> resolveStateForAttestation(
      final AttestationData attestationData, final BeaconState blockState) {
    final Bytes32 blockRoot = attestationData.getBeaconBlockRoot();
    final Checkpoint targetEpoch = attestationData.getTarget();
    final UInt64 earliestSlot =
        spec.getEarliestQueryableSlotForBeaconCommitteeInTargetEpoch(targetEpoch.getEpoch());
    final UInt64 earliestEpoch = spec.computeEpochAtSlot(earliestSlot);
    if (blockState.getSlot().isLessThan(earliestSlot)) {
      final Checkpoint checkpoint = new Checkpoint(earliestEpoch, blockRoot);
      return recentChainData.getStore().retrieveCheckpointState(checkpoint, blockState);
    } else {
      return completedFuture(Optional.of(blockState));
    }
  }
}
