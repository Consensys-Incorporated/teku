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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import static com.google.common.base.Preconditions.checkState;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.NodeReader;

/**
 * Anchor recovery and finalized retention of one {@link StateDiffDagTransaction}: creating the
 * anchor node late, repairing it, and deleting the finalized-chain nodes that the anchor no longer
 * needs. It reads and changes nodes only through the transaction, so it sees the transaction's own
 * writes and its deletions release supernode references like any other.
 */
class FinalizedChainMaintenance {

  private static final Logger LOG = LogManager.getLogger();

  private static final String ENSURE_FAILURE =
      "its stored node cannot be decoded, or its missing node cannot be created because an ancestor"
          + " node or its diff base cannot be read";
  private static final String RETAIN_FAILURE =
      "its chain or the previous anchor's cannot be loaded";

  private final StateDiffDag dag;
  private final StateDiffDagTransaction transaction;

  FinalizedChainMaintenance(final StateDiffDag dag, final StateDiffDagTransaction transaction) {
    this.dag = dag;
    this.transaction = transaction;
  }

  /** See {@link StateDiffDagTransaction#onAnchorFinalized}. */
  void onAnchorFinalized(
      final Optional<Bytes32> previousAnchorRoot,
      final Bytes32 anchorRoot,
      final BeaconState anchorState,
      final UInt64 anchorEpoch,
      final List<Bytes32> finalizedAncestorRoots,
      final Collection<Bytes32> newlyFinalizedRoots,
      final FinalizedRetention retention) {
    String failure = ENSURE_FAILURE;
    try {
      if (ensureNode(anchorRoot, anchorState, anchorEpoch, finalizedAncestorRoots)) {
        transaction.recordAnchorCreatedLate();
      }
      failure = RETAIN_FAILURE;
      retainFinalizedChain(previousAnchorRoot, anchorRoot, newlyFinalizedRoots, retention);
    } catch (final StateDiffVerificationException e) {
      LOG.error(
          "Repairing the state diff node of the finalized anchor {} at epoch {} (previous anchor"
              + " {}): {}; writing the anchor node as a snapshot",
          anchorRoot,
          anchorEpoch,
          previousAnchorRoot.map(Bytes32::toHexString).orElse("none"),
          failure,
          e);
      transaction.recordAnchorRepaired();
      repairAnchor(anchorRoot, anchorState, anchorEpoch);
    }
  }

  /**
   * Rewrites the node of the finalized anchor {@code anchorRoot} as a snapshot of {@code state}, at
   * the level of the node it replaces when that node's metadata can be decoded, and otherwise at
   * the level {@link StateDiffDagTransaction#writeNode(Bytes32, BeaconState, UInt64, UInt64, List,
   * boolean)} computes for {@code anchorEpoch}.
   *
   * <p>Retaining the anchor chain, a repair deletes no finalized-chain node. The chain the anchor
   * had before the repair is what told the diff bases of the nodes above the anchor from garbage,
   * and it can no longer be read: deleting the previous anchor's chain and the newly finalized
   * nodes, none of which the snapshot needs, would break the nodes above the anchor that diff
   * against one of them. The nodes kept here are deleted by a later finalization once they are in a
   * later anchor's chain and then leave it.
   *
   * @param anchorEpoch the epoch served by the anchor node, which chooses its level when it has no
   *     readable metadata
   */
  private void repairAnchor(
      final Bytes32 anchorRoot, final BeaconState state, final UInt64 anchorEpoch) {
    final int level =
        existingLevel(anchorRoot, anchorEpoch)
            .orElseGet(() -> dag.levels().maxLevelInRange(anchorEpoch, anchorEpoch));
    transaction.replaceNodeWithSnapshot(anchorRoot, state, level);
  }

  /**
   * The level of the node of {@code anchorRoot}, empty when it has none or it cannot be decoded.
   */
  private Optional<Integer> existingLevel(final Bytes32 anchorRoot, final UInt64 anchorEpoch) {
    try {
      return transaction.reader().getMeta(anchorRoot).map(StateDiffNodeMeta::level);
    } catch (final StateDiffVerificationException e) {
      LOG.debug(
          "Anchor node {} has unreadable metadata, rewriting it at the level of epoch {}",
          anchorRoot,
          anchorEpoch);
      return Optional.empty();
    }
  }

  /**
   * Writes the node of {@code blockRoot} serving only {@code epoch}, unless it already exists.
   *
   * <p>An existing node's metadata is decoded, so that an anchor whose metadata cannot be decoded
   * is repaired from the state at hand even when retention reads no chain, as in an archive
   * database. Nothing else of the node is checked: neither its payload nor its parent chain is
   * read.
   *
   * <p>A node written here is written late, after nodes of later epochs may already diff against
   * its ancestors. It is therefore written at the finest level whatever its epoch: its parent is
   * its previous node, so its reconstruction chain contains the previous node's and retention keeps
   * every node a later node may depend on. Coarse nodes written later walk past it through parent
   * pointers.
   *
   * @return whether the node was written
   * @throws StateDiffVerificationException when the existing node's metadata cannot be decoded, or
   *     the missing node's ancestor node or diff base cannot be read
   */
  boolean ensureNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    if (transaction.reader().getMeta(blockRoot).isPresent()) {
      return false;
    }
    transaction.writeNode(
        blockRoot,
        state,
        Optional.of(epoch + ".." + epoch),
        dag.levels().levelCount() - 1,
        ancestorCheckpointRoots,
        false);
    return true;
  }

  /**
   * Deletes the finalized-chain nodes no longer needed once the finalized anchor moves from {@code
   * previousAnchorRoot} to {@code newAnchorRoot}, as {@code retention} selects. For {@link
   * FinalizedRetention#anchorChain()}: the nodes of the previous anchor's reconstruction chain, of
   * the newly finalized blocks and of the new anchor, except those in the new anchor's
   * reconstruction chain.
   *
   * <p>The newly finalized blocks are given rather than found by following previous-node pointers
   * from the new anchor: a node created late for the anchor points straight at the previous anchor
   * and would hide the nodes written in between.
   *
   * <p>A candidate is deleted by the delete rule of {@link StateDiffDagTransaction#deleteNodes}:
   * one whose reference list and payload are both unusable is deleted without releasing its
   * supernode references (counted as {@code deleted_corrupt} and logged at ERROR), since it is
   * garbage either way and a repair would not recover it. Only the chains of the two anchors must
   * load.
   *
   * @param previousAnchorRoot the previous anchor; when empty there is no previous chain
   * @param newlyFinalizedRoots the roots of the blocks finalized by this anchor move; roots without
   *     a node are ignored
   * @param retention which finalized nodes to keep
   * @throws StateDiffVerificationException when, retaining the anchor chain, the chain of the new
   *     anchor or that of the previous one cannot be loaded; nothing is deleted in that case
   */
  void retainFinalizedChain(
      final Optional<Bytes32> previousAnchorRoot,
      final Bytes32 newAnchorRoot,
      final Collection<Bytes32> newlyFinalizedRoots,
      final FinalizedRetention retention) {
    switch (retention) {
      case FinalizedRetention.AnchorChain.INSTANCE ->
          deleteFinalizedNodesOutsideChain(previousAnchorRoot, newAnchorRoot, newlyFinalizedRoots);
      case FinalizedRetention.All.INSTANCE -> {}
    }
  }

  /**
   * Deletes the nodes of the reconstruction chain of the previous retained node {@code
   * previousRoot} and the nodes of {@code candidateRoots}, except those in the reconstruction chain
   * of the new retained node {@code retainedRoot}, the anchor. Both chains are loaded before
   * anything is deleted.
   *
   * @param candidateRoots roots whose nodes are garbage unless in the retained chain; roots without
   *     a node are ignored
   */
  private void deleteFinalizedNodesOutsideChain(
      final Optional<Bytes32> previousRoot,
      final Bytes32 retainedRoot,
      final Collection<Bytes32> candidateRoots) {
    final NodeReader reader = transaction.reader();
    final Set<Bytes32> candidates = new LinkedHashSet<>();
    previousRoot.ifPresent(
        root -> dag.loadChain(reader, root).forEach(link -> candidates.add(link.root())));
    candidates.addAll(candidateRoots);

    final List<ChainLink> retainedChain = dag.loadChain(reader, retainedRoot);
    // Without the retained node every candidate would be deleted, the previous chain included
    checkState(
        !retainedChain.isEmpty(), "No state diff node for the retained root %s", retainedRoot);
    retainedChain.forEach(link -> candidates.remove(link.root()));
    transaction.deleteNodes(candidates);
  }
}
