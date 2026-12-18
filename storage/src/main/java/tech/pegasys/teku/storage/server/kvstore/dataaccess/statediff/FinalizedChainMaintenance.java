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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;

/**
 * The anchor handling and finalized retention of one {@link StateDiffDagTransaction}. It reads and
 * changes nodes only through the transaction, so it sees the transaction's own writes and its
 * deletions release supernode references like any other.
 *
 * <p>A node is created here, never replaced: an anchor whose node exists and whose chain is broken
 * stops the write, while a missing anchor node whose diff base cannot be had is written as a
 * snapshot, as a hot node write does.
 */
class FinalizedChainMaintenance {

  private static final Logger LOG = LogManager.getLogger();

  private final StateDiffDag dag;
  private final StateDiffDagTransaction transaction;

  FinalizedChainMaintenance(final StateDiffDag dag, final StateDiffDagTransaction transaction) {
    this.dag = dag;
    this.transaction = transaction;
  }

  /**
   * Moves the finalized anchor to {@code anchorRoot}, in this order:
   *
   * <ol>
   *   <li>creates the anchor's node late from {@code anchorState} when it has none (see {@link
   *       #ensureNode});
   *   <li>checks the anchor's chain by metadata, down to its snapshot. A missing or undecodable
   *       link aborts the transaction;
   *   <li>applies {@code retention}, as {@link FinalizedRetention} describes.
   * </ol>
   *
   * <p>No payload is read unless a node is written, so a payload missing under intact metadata is
   * not noticed here: a reconstruction through it fails naming the node.
   *
   * @param anchorEpoch the epoch served by the anchor node when it has to be written
   * @param finalizedAncestorRoots the anchor's ancestors finalized by this move, nearest first,
   *     followed by the previous anchor: the ancestors a node created late is chained through
   * @throws DatabaseInconsistencyException when the anchor's chain is broken, a deletion fails the
   *     delete rule, or a newly finalized root's metadata cannot be decoded in archive mode
   * @throws IllegalStateException when the anchor's node cannot be written, as when this
   *     transaction deleted it
   */
  void onAnchorFinalized(
      final Bytes32 anchorRoot,
      final BeaconState anchorState,
      final UInt64 anchorEpoch,
      final List<Bytes32> finalizedAncestorRoots,
      final FinalizedRetention retention) {
    if (ensureNode(anchorRoot, anchorState, anchorEpoch, finalizedAncestorRoots)) {
      transaction.recordAnchorCreatedLate();
    }
    checkAnchorChain(anchorRoot);
    switch (retention) {
      case FinalizedRetention.AnchorAndHotChains prune ->
          retainAnchorAndHotChains(anchorRoot, prune.hotRoots());
      case FinalizedRetention.History archive ->
          retainHistory(anchorRoot, archive.newlyFinalizedRoots(), archive.prunedForkRoots());
    }
  }

  /**
   * Checks that the chain of the anchor's node loads by metadata, down to its snapshot. Reads
   * through the transaction's reader, which keeps what it reads for the slot index.
   *
   * @throws DatabaseInconsistencyException when a link is missing or cannot be decoded, or the
   *     parents form a cycle
   */
  private void checkAnchorChain(final Bytes32 anchorRoot) {
    final List<ChainLink> chain;
    try {
      chain = dag.loadChain(transaction.reader(), anchorRoot);
    } catch (final StateDiffVerificationException e) {
      throw new DatabaseInconsistencyException(
          "Cannot finalize the state diff node of anchor "
              + anchorRoot
              + ": its chain is broken ("
              + e.getMessage()
              + "). The anchor's state cannot be rebuilt from the store, and its node is not"
              + " replaced. Run verify-state-diffs to inspect the database",
          e);
    }
    // The anchor itself always has a node here: ensureNode wrote it or found it
    checkState(!chain.isEmpty(), "No state diff node for the finalized anchor %s", anchorRoot);
  }

  /**
   * Deletes every stored node outside the retained set of {@link StateDiffDag#retainedRoots}. One
   * scan gives the stored nodes, the chains and the metadata of the deletions, so none is read
   * again by key.
   */
  private void retainAnchorAndHotChains(final Bytes32 anchorRoot, final Set<Bytes32> hotRoots) {
    final Map<Bytes32, Bytes> nodes = transaction.scanNodes();
    final Set<Bytes32> retained = dag.retainedRoots(nodes, anchorRoot, hotRoots);
    nodes.forEach(
        (root, encodedMeta) -> {
          if (!retained.contains(root)) {
            transaction.deleteNodeWithMeta(root, encodedMeta);
          }
        });
  }

  /**
   * Indexes the anchor and each of {@code newlyFinalizedRoots} that has a node, then deletes the
   * nodes of {@code prunedForkRoots}.
   *
   * <p>A pruned fork root that is also the anchor or a newly finalized root is a contradiction in
   * the inputs: its node is kept and the root is logged at ERROR, rather than deleting the anchor's
   * node or leaving an index entry that names no node.
   */
  private void retainHistory(
      final Bytes32 anchorRoot,
      final Collection<Bytes32> newlyFinalizedRoots,
      final Collection<Bytes32> prunedForkRoots) {
    final boolean anchorIndexed = transaction.indexFinalizedNode(anchorRoot);
    checkState(anchorIndexed, "No state diff node for the finalized anchor %s", anchorRoot);
    for (final Bytes32 root : newlyFinalizedRoots) {
      if (!root.equals(anchorRoot)) {
        transaction.indexFinalizedNode(root);
      }
    }
    final Set<Bytes32> finalizedRoots = new HashSet<>(newlyFinalizedRoots);
    finalizedRoots.add(anchorRoot);
    for (final Bytes32 root : prunedForkRoots) {
      if (finalizedRoots.contains(root)) {
        LOG.error(
            "Not deleting the state diff node of block {}: it is given both as a pruned fork block"
                + " and as finalized by the move to anchor {}; keeping it",
            root,
            anchorRoot);
        continue;
      }
      transaction.deleteNodeIfStored(root);
    }
  }

  /**
   * Writes the node of {@code blockRoot} serving only {@code epoch}, unless it already exists.
   *
   * <p>A node written here is written late, after nodes of later epochs may already have been
   * written against its ancestors. It is written at the finest level whatever its epoch, so that
   * its parent is the nearest stored node of its ancestors and its diff stays small. Coarse nodes
   * written later walk past it through parent pointers. It is written as a diff only on a parent
   * whose chain loads by metadata ({@link StateDiffDagTransaction#writeNodeOnLoadableChain}).
   *
   * <p>When an earlier node or the diff base cannot be read, the node is written as a snapshot at
   * the level of {@code epoch} instead, logged at ERROR, as a hot node write does ({@link
   * StateDiffDagTransaction#writeNodeOrSnapshot}).
   *
   * @return whether the node was written
   */
  private boolean ensureNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    if (transaction.hasNode(blockRoot)) {
      return false;
    }
    final String servedEpochs = epoch + ".." + epoch;
    try {
      transaction.writeNodeOnLoadableChain(
          blockRoot, state, servedEpochs, dag.levels().levelCount() - 1, ancestorCheckpointRoots);
    } catch (final StateDiffVerificationException e) {
      LOG.error(
          "Cannot write the state diff node of the finalized anchor {} at slot {} as a diff: an"
              + " earlier node or its diff base cannot be read; writing it as a snapshot",
          blockRoot,
          state.getSlot(),
          e);
      transaction.writeNode(
          blockRoot,
          state,
          servedEpochs,
          dag.levels().maxLevelInRange(epoch, epoch),
          ancestorCheckpointRoots,
          true);
    }
    return true;
  }
}
