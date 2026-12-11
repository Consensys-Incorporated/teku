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
import java.util.Optional;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.ChainLink;

/**
 * Anchor recovery and finalized retention of one {@link StateDiffDagTransaction}: creating the
 * anchor node late, checking the anchor's chain by metadata and repairing the anchor when that
 * chain is broken, then applying the {@link FinalizedRetention} of the database's mode. It reads
 * and changes nodes only through the transaction, so it sees the transaction's own writes and its
 * deletions release supernode references like any other.
 */
class FinalizedChainMaintenance {

  private static final Logger LOG = LogManager.getLogger();

  private static final String ENSURE_FAILURE =
      "its stored node cannot be decoded, or its missing node cannot be created because an ancestor"
          + " node or its diff base cannot be read";
  private static final String CHAIN_FAILURE =
      "its chain cannot be loaded: a node of it is missing or its metadata cannot be decoded";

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
   *   <li>creates the anchor's node late when it has none (see {@link #ensureNode}), counted as
   *       {@code anchor_created_late};
   *   <li>checks the anchor's chain by metadata alone, down to its snapshot: no payload is read;
   *   <li>when either step fails, repairs the anchor instead of failing the transaction, which
   *       would fail every retry and every restart: logs at ERROR, counts {@code anchor_repaired},
   *       and rewrites the anchor's node as a snapshot of {@code anchorState} (see {@link
   *       #repairAnchor}). The anchor's chain is then the anchor alone. A stored anchor node that
   *       fails the delete rule, its metadata undecodable or its reference list unusable, is not
   *       rewritten: the release of its references aborts the transaction;
   *   <li>applies {@code retention}, after a repair too:
   *       <ul>
   *         <li>{@link FinalizedRetention.AnchorAndHotChains}, prune and minimal mode: scans every
   *             stored node, as this transaction would leave them, and deletes each one outside the
   *             anchor's chain and the chains of the hot roots. A hot chain's walk stops before a
   *             missing node, keeping what it walked, and before a node whose metadata cannot be
   *             decoded, which is then not retained: its delete fails the delete rule and aborts
   *             the transaction. After a repair that deletes what no walk from the anchor or a hot
   *             root reaches: the nodes below the hole go, and a hot node whose chain passed
   *             through it keeps only what its own walk reached and stays unreadable.
   *         <li>{@link FinalizedRetention.History}, archive mode: deletes nothing but the nodes of
   *             the pruned fork roots, each found by one read of its metadata. Puts the anchor and
   *             each newly finalized root that has a node in the slot index, by the slot of its
   *             state. A newly finalized root whose metadata cannot be decoded is logged at ERROR
   *             and gets no entry. After a repair the nodes below the hole stay: they still serve
   *             the history below it.
   *       </ul>
   * </ol>
   *
   * <p>A payload missing under intact metadata on the anchor's chain is neither seen nor repaired
   * here: a read through it fails naming the node.
   *
   * <p>Every deletion goes through the delete rule of the transaction: a node whose metadata cannot
   * be decoded, or whose reference list is missing, malformed or fails the checksum of its
   * metadata, aborts the transaction with a {@code DatabaseInconsistencyException}.
   *
   * @param anchorEpoch the epoch served by the anchor node when it has to be written
   * @param finalizedAncestorRoots the anchor's ancestors finalized by this move, nearest first,
   *     followed by the previous anchor: the ancestors a node created late is chained through
   * @throws IllegalStateException when the anchor's node cannot be written, as when this
   *     transaction deleted it
   */
  void onAnchorFinalized(
      final Bytes32 anchorRoot,
      final BeaconState anchorState,
      final UInt64 anchorEpoch,
      final List<Bytes32> finalizedAncestorRoots,
      final FinalizedRetention retention) {
    checkAnchorChain(anchorRoot, anchorState, anchorEpoch, finalizedAncestorRoots);
    switch (retention) {
      case FinalizedRetention.AnchorAndHotChains prune ->
          retainAnchorAndHotChains(anchorRoot, prune.hotRoots());
      case FinalizedRetention.History archive ->
          retainHistory(anchorRoot, archive.newlyFinalizedRoots(), archive.prunedForkRoots());
    }
  }

  /**
   * Makes sure the anchor has a node whose chain loads by metadata: creates the node late or
   * repairs it as needed. After a repair the anchor's chain is the anchor alone.
   */
  private void checkAnchorChain(
      final Bytes32 anchorRoot,
      final BeaconState anchorState,
      final UInt64 anchorEpoch,
      final List<Bytes32> finalizedAncestorRoots) {
    String failure = ENSURE_FAILURE;
    try {
      if (ensureNode(anchorRoot, anchorState, anchorEpoch, finalizedAncestorRoots)) {
        transaction.recordAnchorCreatedLate();
      }
      failure = CHAIN_FAILURE;
      final List<ChainLink> chain = dag.loadChain(transaction.reader(), anchorRoot);
      // Without the anchor's node, prune retention would delete every stored node
      checkState(!chain.isEmpty(), "No state diff node for the finalized anchor %s", anchorRoot);
    } catch (final StateDiffVerificationException e) {
      LOG.error(
          "Repairing the state diff node of the finalized anchor {} at epoch {}: {}; writing the"
              + " anchor node as a snapshot",
          anchorRoot,
          anchorEpoch,
          failure,
          e);
      transaction.recordAnchorRepaired();
      repairAnchor(anchorRoot, anchorState, anchorEpoch);
    }
  }

  /**
   * Deletes every stored node outside the retained set of {@link StateDiffDag#retainedRoots}: the
   * chain of {@code anchorRoot} and the chains of {@code hotRoots}. The stored nodes and their
   * metadata come from one scan, and the chains are walked over that scan: no metadata is read
   * again, by key, for a node it returned, nor for a hot root without a node. Each node is deleted
   * with the metadata the scan gave ({@link StateDiffDagTransaction#deleteNodeWithMeta}), by the
   * delete rule, which reads its reference list and no payload.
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
   * Puts the anchor and each of {@code newlyFinalizedRoots} that has a node in the slot index, then
   * deletes the nodes of {@code prunedForkRoots} by the delete rule: one read of the metadata of
   * each tells whether it has a node; a root without metadata has none, and nothing else is read.
   *
   * <p>A pruned fork root that is also the anchor or a newly finalized root is a contradiction in
   * the inputs: its node is left stored, and indexed unless its metadata cannot be decoded, and the
   * root is logged at ERROR, rather than deleting the anchor's node or leaving an index entry that
   * names no node.
   */
  private void retainHistory(
      final Bytes32 anchorRoot,
      final Collection<Bytes32> newlyFinalizedRoots,
      final Collection<Bytes32> prunedForkRoots) {
    final boolean anchorIndexed = transaction.indexFinalizedNode(anchorRoot);
    checkState(anchorIndexed, "No state diff node for the finalized anchor %s", anchorRoot);
    for (final Bytes32 root : newlyFinalizedRoots) {
      if (root.equals(anchorRoot)) {
        continue;
      }
      try {
        transaction.indexFinalizedNode(root);
      } catch (final StateDiffVerificationException e) {
        LOG.error(
            "Not indexing the state diff node of the finalized block {}: its metadata cannot be"
                + " decoded, so its state slot is unknown and no read by slot is served from it",
            root,
            e);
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
   * Rewrites the node of the finalized anchor {@code anchorRoot} as a snapshot of {@code state}, at
   * the level of the node it replaces when that node's metadata can be decoded, and otherwise at
   * the level {@link StateDiffDagTransaction#writeNode(Bytes32, BeaconState, UInt64, UInt64, List,
   * boolean)} computes for {@code anchorEpoch}. The old node's supernode references are released by
   * the delete rule, and its three values put over. An old node that fails the delete rule aborts
   * the transaction, so the level of the anchor's epoch serves only an anchor whose node this
   * transaction could not create.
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
   * is repaired from the state at hand. Nothing else of the node is checked here: neither its
   * payload nor its parent chain is read.
   *
   * <p>A node written here is written late, after nodes of later epochs may already have been
   * written against its ancestors. It is written at the finest level whatever its epoch, so that
   * its parent is its previous node, the nearest stored node of its ancestors, and its diff stays
   * small. Coarse nodes written later walk past it through parent pointers. Retention does not
   * depend on it: each hot node keeps its own chain.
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
}
