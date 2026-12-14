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

import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes32;

/**
 * Which nodes of the state diff DAG are kept when the finalized anchor moves, after the anchor's
 * node has been created when missing and its chain checked. See {@link
 * FinalizedChainMaintenance#onAnchorFinalized}.
 */
public sealed interface FinalizedRetention {

  /**
   * Prune and minimal mode: keep the chains of the anchor and of these hot roots.
   *
   * <p>Every stored node outside those chains is deleted. Each hot root's chain is walked on its
   * own, by metadata, and its walk ends before the first missing or undecodable link: what it
   * walked is kept, what lies below is kept only if another walk reaches it. A hot root without a
   * node keeps nothing.
   *
   * @param hotRoots the roots of the blocks that stay hot after this finalization, the anchor's
   *     excepted
   */
  static FinalizedRetention anchorAndHotChains(final Set<Bytes32> hotRoots) {
    return new AnchorAndHotChains(Set.copyOf(hotRoots));
  }

  /**
   * Archive mode: keep everything, index the finalized nodes, drop the pruned fork nodes.
   *
   * <p>The anchor and each of {@code newlyFinalizedRoots} that has a node get an entry of the slot
   * index, under the slot of the node's state; a root without metadata has no node and gets none,
   * and one whose metadata cannot be decoded aborts the transaction. The node of each of {@code
   * prunedForkRoots}, if any, is deleted, unless the root is also the anchor or newly finalized,
   * which is logged at ERROR and keeps the node. No other node is deleted.
   *
   * @param newlyFinalizedRoots the roots of the blocks this finalization finalizes; most have no
   *     node
   * @param prunedForkRoots the roots of the fork blocks this finalization prunes; most have no node
   */
  static FinalizedRetention history(
      final Collection<Bytes32> newlyFinalizedRoots, final Collection<Bytes32> prunedForkRoots) {
    return new History(List.copyOf(newlyFinalizedRoots), List.copyOf(prunedForkRoots));
  }

  /** See {@link #anchorAndHotChains(Set)}. */
  record AnchorAndHotChains(Set<Bytes32> hotRoots) implements FinalizedRetention {}

  /** See {@link #history(Collection, Collection)}. */
  record History(List<Bytes32> newlyFinalizedRoots, List<Bytes32> prunedForkRoots)
      implements FinalizedRetention {}
}
