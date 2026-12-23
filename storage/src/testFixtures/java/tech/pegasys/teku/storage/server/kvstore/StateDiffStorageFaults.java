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

package tech.pegasys.teku.storage.server.kvstore;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffNodeMeta;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffNodeMetaCodec;

/**
 * Damages the state diff storage of a {@link KvStoreDatabase} as a fault on disk would, and reads
 * the stored nodes a test of such damage needs, for tests outside this package.
 */
public final class StateDiffStorageFaults {

  private StateDiffStorageFaults() {}

  /** The roots of the stored nodes, in the order a scan of their metadata returns them. */
  public static List<Bytes32> storedNodeRoots(final Database database) {
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes =
        dao(database).streamStateDiffNodeMeta()) {
      return nodes.map(ColumnEntry::getKey).toList();
    }
  }

  /**
   * The nodes prune and minimal mode keep, found apart from the retention code: the parent pointers
   * walked from the finalized checkpoint's root and from every root of the stored hot block index,
   * each walk ending at a snapshot or before a node that is not stored.
   */
  public static Set<Bytes32> chainsOfTheAnchorAndTheHotBlocks(final Database database) {
    final KvStoreCombinedDao dao = dao(database);
    final Set<Bytes32> walkStarts = new HashSet<>();
    dao.getFinalizedCheckpoint().map(Checkpoint::getRoot).ifPresent(walkStarts::add);
    try (final Stream<Map.Entry<Bytes32, BlockCheckpoints>> hotBlocks =
        dao.streamBlockCheckpoints()) {
      hotBlocks.forEach(hotBlock -> walkStarts.add(hotBlock.getKey()));
    }
    final Set<Bytes32> chains = new HashSet<>();
    for (final Bytes32 walkStart : walkStarts) {
      Bytes32 current = walkStart;
      Optional<Bytes> meta = dao.getStateDiffNodeMeta(current);
      while (meta.isPresent() && chains.add(current)) {
        final StateDiffNodeMeta decoded = StateDiffNodeMetaCodec.decode(meta.get());
        if (decoded.snapshot()) {
          break;
        }
        current = decoded.parentNodeRoot();
        meta = dao.getStateDiffNodeMeta(current);
      }
    }
    return chains;
  }

  /**
   * The stored nodes outside {@link #chainsOfTheAnchorAndTheHotBlocks}: the nodes {@code
   * prune-state-diffs} deletes.
   */
  public static List<Bytes32> unretainedNodes(final Database database) {
    final Set<Bytes32> retained = chainsOfTheAnchorAndTheHotBlocks(database);
    return storedNodeRoots(database).stream().filter(root -> !retained.contains(root)).toList();
  }

  /** The root of the parent node of the node of {@code root}. */
  public static Bytes32 parentNodeRoot(final Database database, final Bytes32 root) {
    return StateDiffNodeMetaCodec.decode(dao(database).getStateDiffNodeMeta(root).orElseThrow())
        .parentNodeRoot();
  }

  /**
   * Replaces the metadata of the node of {@code root} with a value that cannot be decoded, and
   * keeps its payload and reference list.
   */
  public static void makeMetadataUndecodable(final Database database, final Bytes32 root) {
    final KvStoreCombinedDao dao = dao(database);
    try (final HotUpdater updater = dao.hotUpdater()) {
      updater.putStateDiffNode(
          root,
          Bytes.of(3),
          dao.getStateDiffNodePayload(root).orElseThrow(),
          dao.getStateDiffNodeRefs(root).orElseThrow());
      updater.commit();
    }
  }

  /** Deletes the three values of the node of {@code root}. */
  public static void deleteNode(final Database database, final Bytes32 root) {
    try (final HotUpdater updater = dao(database).hotUpdater()) {
      updater.deleteStateDiffNode(root);
      updater.commit();
    }
  }

  /** Sets the draining marker, as an interrupted {@code prune-state-diffs} leaves it. */
  public static void setDraining(final Database database) {
    try (final HotUpdater updater = dao(database).hotUpdater()) {
      updater.setStateDiffDraining();
      updater.commit();
    }
  }

  /** Whether the draining marker of an unfinished {@code prune-state-diffs} is set. */
  public static boolean isDraining(final Database database) {
    return dao(database).isStateDiffDraining();
  }

  private static KvStoreCombinedDao dao(final Database database) {
    return ((KvStoreDatabase) database).dao;
  }
}
