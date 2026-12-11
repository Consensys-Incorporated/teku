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
import tech.pegasys.teku.storage.server.DatabaseInconsistencyException;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffDag.NodeReader;

/**
 * The anchor handling and finalized retention of one {@link StateDiffDagTransaction}: creating the
 * anchor node late when it has none, checking the anchor's chain by metadata, then applying the
 * {@link FinalizedRetention} of the database's mode. It reads and changes nodes only through the
 * transaction, so it sees the transaction's own writes and its deletions release supernode
 * references like any other.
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
   *       #ensureNode}), counted as {@code anchor_created_late}. When the diff base of that node
   *       cannot be had, it is written as a snapshot and logged at ERROR;
   *   <li>checks the anchor's chain by metadata alone, down to its snapshot: no payload is read. A
   *       link of it that is missing or whose metadata cannot be decoded, the anchor's own
   *       included, aborts the transaction with a {@link DatabaseInconsistencyException}: the
   *       anchor's node is not replaced. A node created late in the step before does not fail here,
   *       since it is written on a chain that loads; the node the anchor had already, stored or
   *       written earlier in this transaction, can;
   *   <li>applies {@code retention}:
   *       <ul>
   *         <li>{@link FinalizedRetention.AnchorAndHotChains}, prune and minimal mode: scans every
   *             stored node, as this transaction would leave them, and deletes each one outside the
   *             anchor's chain and the chains of the hot roots. A hot chain's walk stops before a
   *             missing node, keeping what it walked, and before a node whose metadata cannot be
   *             decoded, which is then not retained: its delete fails the delete rule and aborts
   *             the transaction.
   *         <li>{@link FinalizedRetention.History}, archive mode: deletes nothing but the nodes of
   *             the pruned fork roots, each found by one read of its metadata. Puts the anchor and
   *             each newly finalized root that has a node in the slot index, by the slot of its
   *             state. A newly finalized root whose metadata cannot be decoded is logged at ERROR
   *             and gets no entry.
   *       </ul>
   * </ol>
   *
   * <p>A payload missing under intact metadata on the anchor's chain is not looked for here: a
   * reconstruction through it fails naming the node.
   *
   * <p>Every deletion goes through the delete rule of the transaction: a node whose metadata cannot
   * be decoded, or whose reference list is missing, malformed or fails the checksum of its
   * metadata, aborts the transaction with a {@link DatabaseInconsistencyException}.
   *
   * @param anchorEpoch the epoch served by the anchor node when it has to be written
   * @param finalizedAncestorRoots the anchor's ancestors finalized by this move, nearest first,
   *     followed by the previous anchor: the ancestors a node created late is chained through
   * @throws DatabaseInconsistencyException naming the node at fault and {@code verify-state-diffs},
   *     when the anchor's chain is broken or a deletion fails the delete rule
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
   * Walks the chain of the anchor's node by metadata, down to its snapshot, through the
   * transaction's reader, which keeps what it reads: retention and the slot index read none of
   * these metadata again.
   *
   * @throws DatabaseInconsistencyException naming the anchor, the broken link, whether it is
   *     missing or its metadata cannot be decoded, and {@code verify-state-diffs}; or when the
   *     chain is longer than any chain can be, which only a parent cycle gives
   */
  private void checkAnchorChain(final Bytes32 anchorRoot) {
    final NodeReader reader = transaction.reader();
    Bytes32 root = anchorRoot;
    for (int links = 0; links < StateDiffDag.MAX_WALK_LENGTH; links++) {
      final Optional<StateDiffNodeMeta> meta;
      try {
        meta = reader.getMeta(root);
      } catch (final StateDiffVerificationException e) {
        throw brokenAnchorChain(
            anchorRoot, root, "its metadata cannot be decoded (" + e.getMessage() + ")", e);
      }
      // The anchor itself always has a node here: ensureNode wrote it or found it
      checkState(
          meta.isPresent() || !root.equals(anchorRoot),
          "No state diff node for the finalized anchor %s",
          anchorRoot);
      if (meta.isEmpty()) {
        throw brokenAnchorChain(anchorRoot, root, "it is missing", null);
      }
      if (meta.get().snapshot()) {
        return;
      }
      root = meta.get().parentNodeRoot();
    }
    throw new DatabaseInconsistencyException(
        "Cannot finalize the state diff node of anchor "
            + anchorRoot
            + ": its chain does not reach a snapshot within "
            + StateDiffDag.MAX_WALK_LENGTH
            + " nodes, so its parent pointers form a cycle. Its node is not replaced. Run"
            + " verify-state-diffs to inspect the database");
  }

  /** The failure of the anchor chain check of {@code anchorRoot} at the link {@code linkRoot}. */
  private static DatabaseInconsistencyException brokenAnchorChain(
      final Bytes32 anchorRoot,
      final Bytes32 linkRoot,
      final String failure,
      final Throwable cause) {
    return new DatabaseInconsistencyException(
        "Cannot finalize the state diff node of anchor "
            + anchorRoot
            + ": node "
            + linkRoot
            + " of its chain is broken, "
            + failure
            + ". The anchor's state cannot be rebuilt from the store, and its node is not"
            + " replaced. Run verify-state-diffs to inspect the database",
        cause);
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
   * Writes the node of {@code blockRoot} serving only {@code epoch}, unless it already exists, that
   * is unless its metadata exists. Nothing of an existing node is read here: the chain check that
   * follows reads its metadata.
   *
   * <p>A node written here is written late, after nodes of later epochs may already have been
   * written against its ancestors. It is written at the finest level whatever its epoch, so that
   * its parent is its previous node, the nearest stored node of its ancestors, and its diff stays
   * small. Coarse nodes written later walk past it through parent pointers. Retention does not
   * depend on it: each hot node keeps its own chain. It is written as a diff only on a parent whose
   * chain loads by metadata ({@link StateDiffDagTransaction#writeNodeOnLoadableChain}).
   *
   * <p>When an earlier node's metadata cannot be decoded, a link of the parent's chain is missing
   * or cannot be decoded, or the diff base cannot be reconstructed, the node is written as a
   * snapshot of {@code state} at the level of {@code epoch} instead, logged at ERROR, as a hot node
   * write does ({@link StateDiffDagTransaction#writeNodeOrSnapshot}). The failed attempt wrote
   * nothing, and the damaged node is neither read again nor rewritten. A snapshot is a parent
   * candidate at any level, so later nodes chain to it.
   *
   * @return whether the node was written
   */
  boolean ensureNode(
      final Bytes32 blockRoot,
      final BeaconState state,
      final UInt64 epoch,
      final List<Bytes32> ancestorCheckpointRoots) {
    if (transaction.hasNode(blockRoot)) {
      return false;
    }
    final Optional<String> servedEpochs = Optional.of(epoch + ".." + epoch);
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
