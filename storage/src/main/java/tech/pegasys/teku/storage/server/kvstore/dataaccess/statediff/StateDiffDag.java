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

import com.google.common.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.DiffLevels;
import tech.pegasys.teku.infrastructure.statediff.MissingSupernodeException;
import tech.pegasys.teku.infrastructure.statediff.ParallelSupernodeHasher;
import tech.pegasys.teku.infrastructure.statediff.SupernodeSource;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff.SupernodeEntry;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffApplier;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.time.Throttler;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;

/**
 * The state diff DAG: beacon states of checkpoint blocks stored as diffs against coarser ancestor
 * states, down to a snapshot (a diff against the default state tree).
 *
 * <p>Writes go through a {@link StateDiffDagTransaction} bound to one {@link
 * KvStoreCombinedDao.HotUpdater}. A node is stored as three values under its block root: its
 * metadata, its payload and its reference list; it exists when its metadata does. Reads follow each
 * node's parent pointer, from its metadata, to its snapshot, or to the nearest ancestor whose state
 * is in the base cache, then read the payloads above it and apply them in order; they never consult
 * the level configuration.
 *
 * <p>The instance holds the per-level diff base cache, so one instance should live as long as the
 * database it writes to. It is meant to be used from the storage thread. A reconstruction that
 * rebuilds many supernodes hashes them on that thread and on part of the common pool, see {@link
 * ParallelSupernodeHasher}.
 */
public class StateDiffDag {

  private static final Logger LOG = LogManager.getLogger();

  /** Upper bound on any pointer walk, so a corrupted pointer cycle fails instead of looping. */
  static final int MAX_WALK_LENGTH = 1 << 16;

  /** The number of nodes {@link #drain} deletes in one transaction. */
  static final int DELETION_BATCH_NODES = 64;

  /** The number of slot index entries {@link #drain} deletes in one transaction. */
  static final int INDEX_DELETION_BATCH_ENTRIES = 1024;

  /** The number of supernodes {@link #verify} loads in one batch to check their content. */
  private static final int VERIFY_SUPERNODE_BATCH_SIZE = 1024;

  private static final Function<Bytes32, Optional<TreeNode>> NO_KNOWN_TREES =
      root -> Optional.empty();

  /**
   * The epoch periods of the diff levels: a snapshot every 256 epochs, then diffs every 64, 16 and
   * 1 epochs, archive databases included (decision 45).
   */
  public static final DiffLevels DEFAULT_LEVELS = DiffLevels.of(List.of(256L, 64L, 16L, 1L));

  private final DiffLevels levels;
  private final BeaconStateDiffSupport support;
  private final LevelBaseCache baseCache;
  private final StateDiffMetrics metrics;

  /**
   * Hashes the supernodes a reconstruction rebuilt, before its root check. One for the DAG, whose
   * reconstructions share its permit.
   */
  private final ParallelSupernodeHasher supernodeHasher;

  /** Reconstruction failures are logged at most once a minute, timed in milliseconds. */
  private final Throttler<Logger> reconstructionFailureLog =
      new Throttler<>(LOG, UInt64.valueOf(60_000));

  /** The reconstruction failures since the last one logged, the one being logged included. */
  private final AtomicLong unloggedReconstructionFailures = new AtomicLong();

  public StateDiffDag(final Spec spec, final DiffLevels levels, final MetricsSystem metricsSystem) {
    this(spec, levels, metricsSystem, ParallelSupernodeHasher.createOnHalfTheCommonPool());
  }

  @VisibleForTesting
  StateDiffDag(
      final Spec spec,
      final DiffLevels levels,
      final MetricsSystem metricsSystem,
      final ParallelSupernodeHasher supernodeHasher) {
    this.levels = levels;
    this.support = new BeaconStateDiffSupport(spec);
    this.baseCache = new LevelBaseCache(levels.levelCount());
    this.metrics = new StateDiffMetrics(metricsSystem);
    this.supernodeHasher = supernodeHasher;
  }

  /**
   * Reconstructs the state of the node stored for {@code blockRoot}.
   *
   * <p>Its reads are not one atomic view of the store: a caller racing a finalization, which may
   * delete or overwrite nodes of the chain between two of them, must check the finalized checkpoint
   * before and after the read.
   *
   * @return empty when there is no node for {@code blockRoot}
   * @throws StateDiffVerificationException when the chain is broken, a node's metadata or payload
   *     is missing or corrupt, a referenced supernode is absent, or the reconstructed state root
   *     differs from the recorded one
   */
  public Optional<BeaconState> reconstruct(final KvStoreCombinedDao dao, final Bytes32 blockRoot) {
    return reconstruct(new CommittedNodeReader(dao), blockRoot, NO_KNOWN_TREES);
  }

  /**
   * Reconstructs the state of the node stored for {@code blockRoot} as {@link
   * #reconstruct(KvStoreCombinedDao, Bytes32)} does, then puts it in the base cache at the node's
   * level: the diff base of the next nodes written above it and the start of the reconstructions
   * whose chain passes through it. For the finalized anchor when the store is loaded.
   */
  public Optional<BeaconState> reconstructAndCache(
      final KvStoreCombinedDao dao, final Bytes32 blockRoot) {
    return reconstructChain(new CommittedNodeReader(dao), blockRoot, NO_KNOWN_TREES)
        .map(
            node -> {
              baseCache.put(LevelBaseCache.cacheLevel(node.meta()), blockRoot, node.state());
              return node.state();
            });
  }

  /**
   * Reconstructs the state of the node stored for {@code blockRoot}, reporting a node that cannot
   * be reconstructed as absent. The failure is logged at ERROR at most once a minute, with the
   * count of the failures not logged since.
   *
   * @return empty when there is no node for {@code blockRoot} or it cannot be reconstructed
   */
  public Optional<BeaconState> reconstructOrEmpty(
      final KvStoreCombinedDao dao, final Bytes32 blockRoot) {
    try {
      return reconstruct(dao, blockRoot);
    } catch (final StateDiffVerificationException e) {
      logReconstructionFailure(blockRoot, e);
      return Optional.empty();
    }
  }

  /**
   * Reconstructs the state of the node stored for {@code blockRoot} as {@link
   * #reconstruct(KvStoreCombinedDao, Bytes32)} does, but neither counts nor logs a failure: the
   * caller reports it with {@link #reportVerificationFailure} or {@link
   * #reportReconstructionFailure} once it knows the failure stands. For a read that drops a failure
   * seen while a finalization changed the nodes under it, which is no fault of the stored DAG.
   *
   * @return empty when there is no node for {@code blockRoot}
   * @throws StateDiffVerificationException as {@link #reconstruct(KvStoreCombinedDao, Bytes32)}
   *     does, uncounted
   */
  public Optional<BeaconState> reconstructUnreported(
      final KvStoreCombinedDao dao, final Bytes32 blockRoot) {
    return reconstructChainUnreported(new CommittedNodeReader(dao), blockRoot, NO_KNOWN_TREES)
        .map(ReconstructedNode::state);
  }

  /**
   * Counts a failure of {@link #reconstructUnreported} that the caller keeps and raises, as {@link
   * #reconstruct(KvStoreCombinedDao, Bytes32)} counts its own.
   */
  public void reportVerificationFailure() {
    metrics.onVerificationFailure();
  }

  /**
   * Counts and logs a failure of {@link #reconstructUnreported} that the caller keeps and answers
   * as no state, as {@link #reconstructOrEmpty} does with its own: logged at ERROR at most once a
   * minute, with the count of the failures not logged since.
   */
  public void reportReconstructionFailure(
      final Bytes32 blockRoot, final StateDiffVerificationException e) {
    metrics.onVerificationFailure();
    logReconstructionFailure(blockRoot, e);
  }

  /** Logs a reconstruction failure at most once per interval, counting the others. */
  private void logReconstructionFailure(
      final Bytes32 blockRoot, final StateDiffVerificationException e) {
    unloggedReconstructionFailures.incrementAndGet();
    reconstructionFailureLog.invoke(
        UInt64.valueOf(System.currentTimeMillis()),
        log ->
            log.error(
                "Cannot reconstruct the state of block {} from state diff storage, regenerating it"
                    + " by replaying blocks instead ({} similar errors not logged since the last"
                    + " one)",
                blockRoot,
                unloggedReconstructionFailures.getAndSet(0) - 1,
                e));
  }

  /**
   * The roots of the nodes needed to reconstruct {@code blockRoot}: the node itself, then each
   * parent up to and including the snapshot. Empty when there is no node for {@code blockRoot}.
   */
  @VisibleForTesting
  List<Bytes32> reconstructionChain(final KvStoreCombinedDao dao, final Bytes32 blockRoot) {
    return loadChain(new CommittedNodeReader(dao), blockRoot).stream()
        .map(ChainLink::root)
        .collect(Collectors.toList());
  }

  /**
   * Checks the stored DAG: the three values of every node, the supernode references of every stored
   * node, recounted from its payload, against the stored counts and supernodes, that the content of
   * every referenced supernode hashes to the hash it is stored under, that the parent of every node
   * other than a snapshot is stored, every entry of the slot index against the node it names, and
   * the draining marker; reconstructs the state of the finalized checkpoint, and lists the nodes
   * outside the reconstruction chains of the nodes {@code retentionSeeds} selects. Reads every node
   * and supernode, so it is meant for offline use.
   *
   * <p>Streams the payload column once, reading the metadata and the reference list of each node by
   * key while it is visited; then the metadata column, visiting the nodes the payload stream did
   * not; then the reference list column, of which only the keys are used; then the counts, the
   * supernode hashes and the slot index, reading the metadata each index entry names by key. Each
   * stream is closed before the next opens. The scan reads each payload from the store once and
   * holds one at a time; the anchor's reconstruction reads the payloads of its chain again. No
   * reference list is held beyond its node's visit or its stream entry.
   *
   * @param retentionSeeds selects, from the roots of the stored nodes that are not corrupt, those
   *     the finalized retention keeps for themselves; empty when the retained nodes are not defined
   */
  public StateDiffVerificationReport verify(
      final KvStoreCombinedDao dao,
      final Function<Set<Bytes32>, Optional<Set<Bytes32>>> retentionSeeds) {
    final NodeScan scan = new NodeScan();
    // The only read of the payloads in the scan: a stream of the keys alone would read them too,
    // from blob files as from the table files
    try (final Stream<ColumnEntry<Bytes32, Bytes>> payloads = dao.streamStateDiffNodePayloads()) {
      payloads.forEach(entry -> scan.visitPayload(dao, entry.getKey(), entry.getValue()));
    }
    final Set<Bytes32> nodeRoots = scan.nodeRoots;
    // The nodes whose metadata has no payload
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodeMeta()) {
      nodes
          .filter(entry -> !nodeRoots.contains(entry.getKey()))
          .forEach(entry -> scan.visit(dao, entry.getKey(), entry.getValue(), Optional.empty()));
    }
    final List<NodeValueProblem> nodeValueProblems = scan.nodeValueProblems;
    // A second read of the reference lists, which are small, for the lists a lost metadata left
    try (final Stream<ColumnEntry<Bytes32, Bytes>> refLists = dao.streamStateDiffNodeRefs()) {
      refLists
          .map(ColumnEntry::getKey)
          .filter(root -> !nodeRoots.contains(root))
          .forEach(
              root ->
                  nodeValueProblems.add(
                      new NodeValueProblem(root, NodeValueProblem.Kind.REFS_WITHOUT_METADATA)));
    }
    nodeValueProblems.sort(
        Comparator.comparing(NodeValueProblem::root).thenComparing(NodeValueProblem::kind));
    final Map<Bytes32, Long> referencingNodes = scan.referencingNodes;
    final Map<Bytes32, SupernodeReference> supernodeReferences = scan.supernodeReferences;
    final Map<Bytes32, Bytes32> parentRoots = scan.parentRoots;
    final Set<Bytes32> decodedRoots = scan.decodedRoots;
    final List<CorruptNode> corruptNodes = scan.corruptNodes;
    corruptNodes.sort(Comparator.comparing(CorruptNode::root));
    final Map<Bytes32, UInt64> storedCounts = new HashMap<>();
    try (final Stream<ColumnEntry<Bytes32, UInt64>> counts = dao.streamStateSupernodeRefCounts()) {
      counts.forEach(entry -> storedCounts.put(entry.getKey(), entry.getValue()));
    }
    final Set<Bytes32> storedSupernodes;
    try (final Stream<Bytes32> hashes = dao.streamStateSupernodeHashes()) {
      storedSupernodes = hashes.collect(Collectors.toSet());
    }

    final Set<Bytes32> countedHashes = new HashSet<>(referencingNodes.keySet());
    countedHashes.addAll(storedCounts.keySet());
    final List<StateDiffVerificationReport.RefCountMismatch> refCountMismatches =
        countedHashes.stream()
            .sorted()
            .flatMap(
                hash -> {
                  final long expected = referencingNodes.getOrDefault(hash, 0L);
                  final Optional<UInt64> stored = Optional.ofNullable(storedCounts.get(hash));
                  // A stored count is never zero: the supernode is deleted instead
                  final boolean matches =
                      stored
                          .map(count -> count.longValue() == expected && expected > 0)
                          .orElse(false);
                  return matches
                      ? Stream.empty()
                      : Stream.of(
                          new StateDiffVerificationReport.RefCountMismatch(hash, expected, stored));
                })
            .toList();
    final List<Bytes32> missingSupernodes =
        referencingNodes.keySet().stream()
            .filter(hash -> !storedSupernodes.contains(hash))
            .sorted()
            .toList();
    final List<Bytes32> unreferencedSupernodes =
        storedSupernodes.stream()
            .filter(hash -> !referencingNodes.containsKey(hash))
            .sorted()
            .toList();
    final List<Bytes32> hashChecked =
        storedSupernodes.stream().filter(supernodeReferences::containsKey).sorted().toList();
    final List<Bytes32> supernodeHashMismatches =
        findSupernodeHashMismatches(dao, hashChecked, supernodeReferences);
    final List<Bytes32> nodesWithMissingParent =
        parentRoots.entrySet().stream()
            .filter(entry -> !nodeRoots.contains(entry.getValue()))
            .map(Map.Entry::getKey)
            .sorted()
            .toList();

    final Optional<Bytes32> anchorRoot = dao.getFinalizedCheckpoint().map(Checkpoint::getRoot);
    int anchorChainLength = 0;
    Optional<String> anchorReconstructionError = Optional.empty();
    final long start = System.nanoTime();
    if (anchorRoot.isEmpty()) {
      anchorReconstructionError = Optional.of("No finalized checkpoint");
    } else {
      try {
        // Loaded once down to the snapshot and applied whole, whatever the base cache holds
        final NodeReader reader = new CommittedNodeReader(dao);
        final List<ChainLink> chain = loadChain(reader, anchorRoot.get());
        anchorChainLength = chain.size();
        if (chain.isEmpty()) {
          anchorReconstructionError =
              Optional.of(
                  "No state diff node for the finalized checkpoint root " + anchorRoot.get());
        } else {
          try {
            applyChain(reader, anchorRoot.get(), chain, Optional.empty(), start);
          } catch (final StateDiffVerificationException e) {
            metrics.onVerificationFailure();
            throw e;
          }
        }
      } catch (final RuntimeException e) {
        anchorReconstructionError = Optional.of(e.toString());
      }
    }
    final long anchorReconstructionMillis = (System.nanoTime() - start) / 1_000_000;

    final List<IndexProblem> indexProblems = new ArrayList<>();
    try (final Stream<ColumnEntry<UInt64, Bytes32>> index =
        dao.streamStateDiffFinalizedNodesBySlot()) {
      index.forEach(entry -> checkIndexEntry(dao, entry).ifPresent(indexProblems::add));
    }

    return new StateDiffVerificationReport(
        nodeRoots.size(),
        storedSupernodes.size(),
        refCountMismatches,
        missingSupernodes,
        unreferencedSupernodes,
        hashChecked.size(),
        supernodeHashMismatches,
        nodesWithMissingParent,
        corruptNodes,
        anchorRoot,
        anchorChainLength,
        anchorReconstructionMillis,
        anchorReconstructionError,
        retentionSeeds
            .apply(decodedRoots)
            .map(seeds -> findUnretainedNodes(seeds, decodedRoots, parentRoots)),
        nodeValueProblems,
        indexProblems,
        dao.isStateDiffDraining());
  }

  /**
   * The problem of the slot index entry {@code entry}, if any: no stored metadata under its root,
   * or decodable metadata of another state slot. An entry naming a node whose metadata cannot be
   * decoded has none of its own: the node is reported as corrupt.
   */
  private static Optional<IndexProblem> checkIndexEntry(
      final KvStoreCombinedDao dao, final ColumnEntry<UInt64, Bytes32> entry) {
    final UInt64 slot = entry.getKey();
    final Bytes32 root = entry.getValue();
    final Optional<Bytes> encodedMeta = dao.getStateDiffNodeMeta(root);
    if (encodedMeta.isEmpty()) {
      return Optional.of(new IndexProblem(slot, root, IndexProblem.Kind.NO_NODE));
    }
    final StateDiffNodeMeta meta;
    try {
      meta = StateDiffNodeMetaCodec.decode(encodedMeta.get());
    } catch (final StateDiffVerificationException e) {
      // Reported as a corrupt node
      return Optional.empty();
    }
    return meta.stateSlot().equals(slot)
        ? Optional.empty()
        : Optional.of(new IndexProblem(slot, root, IndexProblem.Kind.SLOT_MISMATCH));
  }

  /**
   * The nodes of {@code decodedRoots} outside the reconstruction chains of {@code seeds}, sorted. A
   * chain ends at a snapshot, or at a missing or undecodable parent, which verify reports on its
   * own; seeds without a decodable node are ignored.
   */
  private static List<Bytes32> findUnretainedNodes(
      final Set<Bytes32> seeds,
      final Set<Bytes32> decodedRoots,
      final Map<Bytes32, Bytes32> parentRoots) {
    final Set<Bytes32> retained = new HashSet<>();
    for (final Bytes32 seed : seeds) {
      // Stops at a node already retained, whose chain is then retained too, so a cycle ends; a
      // snapshot has no parent root
      Bytes32 current = seed;
      while (current != null && decodedRoots.contains(current) && retained.add(current)) {
        current = parentRoots.get(current);
      }
    }
    return decodedRoots.stream().filter(root -> !retained.contains(root)).sorted().toList();
  }

  /**
   * The supernodes among {@code hashes} whose stored content does not hash to the hash it is stored
   * under, or cannot be the content of the supernode referenced, in the order of {@code hashes}.
   */
  private List<Bytes32> findSupernodeHashMismatches(
      final KvStoreCombinedDao dao,
      final List<Bytes32> hashes,
      final Map<Bytes32, SupernodeReference> references) {
    final List<Bytes32> mismatches = new ArrayList<>();
    for (int start = 0; start < hashes.size(); start += VERIFY_SUPERNODE_BATCH_SIZE) {
      final List<Bytes32> batch =
          hashes.subList(start, Math.min(start + VERIFY_SUPERNODE_BATCH_SIZE, hashes.size()));
      final Map<Bytes32, Bytes> contents = dao.getStateSupernodes(batch);
      for (final Bytes32 hash : batch) {
        final Bytes content = contents.get(hash);
        final SupernodeReference reference = references.get(hash);
        if (content != null && !contentMatches(reference, content)) {
          mismatches.add(hash);
        }
      }
    }
    return mismatches;
  }

  private boolean contentMatches(final SupernodeReference reference, final Bytes content) {
    try {
      return support
          .applierFor(reference.stateSlot())
          .computeSupernodeRoot(reference.entry(), content)
          .equals(reference.entry().hash());
    } catch (final IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * Drains an archive's state diff nodes, offline, so that prune or minimal mode can start on the
   * database: deletes every stored node outside the chain of the finalized anchor {@code
   * anchorRoot} and the chains of {@code hotRoots}, and every entry of the slot index, behind the
   * draining marker. In this order, each step one or more committed transactions:
   *
   * <ol>
   *   <li>Before anything is written, rebuilds the anchor's state from its snapshot up and checks
   *       its state root: reads the metadata and the payload of every link of its chain, whatever
   *       the base cache holds, and caches nothing.
   *   <li>In one transaction: streams the stored metadata, computes the retained set as a
   *       finalization in prune mode does ({@link #retainedRoots}), and puts the draining marker.
   *   <li>Deletes every scanned node outside the retained set by the delete rule, with the metadata
   *       the scan gave, {@value #DELETION_BATCH_NODES} nodes per transaction.
   *   <li>Deletes every entry of the slot index, {@value #INDEX_DELETION_BATCH_ENTRIES} entries per
   *       transaction.
   *   <li>Deletes the draining marker.
   * </ol>
   *
   * <p>Nodes whose metadata decodes are deleted before nodes whose metadata does not, so that an
   * unchecked list never takes a reference a checked release of a later batch needs (see {@link
   * #deletionOrder}).
   *
   * <p>A run interrupted at any commit is run again from the first step, with the marker present or
   * not, which changes nothing it computes, and ends as an uninterrupted run does. A hot chain with
   * a hole does not stop it: the part its walk reached is retained. The keys each step deletes are
   * collected before its first commit, so no store stream is open across a commit. Meant for
   * offline use: nothing may read or write the database meanwhile.
   *
   * @param hotUpdaters opens the transaction of each commit
   * @param progress told the totals so far after each committed batch of node or index deletions
   * @return the totals: the stored nodes the scan saw, the nodes and the index entries deleted
   * @throws StateDiffVerificationException when the anchor's state cannot be rebuilt, naming the
   *     node at fault; nothing is written in that case
   */
  public StateDiffPruneReport drain(
      final KvStoreCombinedDao dao,
      final KvStoreCombinedDao.HotUpdaterSource hotUpdaters,
      final Bytes32 anchorRoot,
      final Set<Bytes32> hotRoots,
      final Consumer<StateDiffPruneReport> progress) {
    rebuildAnchorFromSnapshot(new CommittedNodeReader(dao), anchorRoot);

    final Map<Bytes32, Bytes> nodes;
    final Set<Bytes32> retained;
    try (final KvStoreCombinedDao.HotUpdater updater = hotUpdaters.hotUpdater()) {
      final StateDiffDagTransaction transaction = begin(dao, updater);
      nodes = transaction.scanNodes();
      retained = retainedRoots(nodes, anchorRoot, hotRoots);
      updater.setStateDiffDraining();
      transaction.flushToUpdater();
      updater.commit();
      transaction.publishAfterCommit();
    }

    final List<Map.Entry<Bytes32, Bytes>> deletable = deletionOrder(nodes, retained);
    long deletedNodes = 0;
    for (int start = 0; start < deletable.size(); start += DELETION_BATCH_NODES) {
      final List<Map.Entry<Bytes32, Bytes>> batch =
          deletable.subList(start, Math.min(start + DELETION_BATCH_NODES, deletable.size()));
      try (final KvStoreCombinedDao.HotUpdater updater = hotUpdaters.hotUpdater()) {
        final StateDiffDagTransaction transaction = begin(dao, updater);
        for (final Map.Entry<Bytes32, Bytes> node : batch) {
          if (transaction.deleteNodeWithMeta(node.getKey(), node.getValue())) {
            deletedNodes++;
          }
        }
        transaction.flushToUpdater();
        updater.commit();
        transaction.publishAfterCommit();
      }
      progress.accept(new StateDiffPruneReport(nodes.size(), deletedNodes, 0));
    }

    final List<UInt64> indexSlots;
    try (final Stream<ColumnEntry<UInt64, Bytes32>> index =
        dao.streamStateDiffFinalizedNodesBySlot()) {
      indexSlots = index.map(ColumnEntry::getKey).toList();
    }
    long deletedIndexEntries = 0;
    for (int start = 0; start < indexSlots.size(); start += INDEX_DELETION_BATCH_ENTRIES) {
      final List<UInt64> batch =
          indexSlots.subList(
              start, Math.min(start + INDEX_DELETION_BATCH_ENTRIES, indexSlots.size()));
      try (final KvStoreCombinedDao.HotUpdater updater = hotUpdaters.hotUpdater()) {
        batch.forEach(updater::deleteStateDiffFinalizedNodeBySlot);
        updater.commit();
      }
      deletedIndexEntries += batch.size();
      progress.accept(new StateDiffPruneReport(nodes.size(), deletedNodes, deletedIndexEntries));
    }

    try (final KvStoreCombinedDao.HotUpdater updater = hotUpdaters.hotUpdater()) {
      updater.clearStateDiffDraining();
      updater.commit();
    }
    return new StateDiffPruneReport(nodes.size(), deletedNodes, deletedIndexEntries);
  }

  /**
   * The scanned nodes outside {@code retained}, in the order the drain deletes them: every node
   * whose metadata decodes, then every node whose metadata does not, each group in scan order, so a
   * rerun cuts the same batches. A node whose metadata does not decode releases the references of
   * its list unchecked, and such a list may name a supernode another deleted node holds: with this
   * order, every checked release is committed before, or made in the same transaction as, any
   * unchecked one, so an unchecked hash with no reference left is skipped (see {@link
   * StateDiffDagTransaction#flushToUpdater}) instead of taking the reference a checked release of a
   * later batch needs, whose flush would then fail on every rerun.
   */
  private static List<Map.Entry<Bytes32, Bytes>> deletionOrder(
      final Map<Bytes32, Bytes> nodes, final Set<Bytes32> retained) {
    final List<Map.Entry<Bytes32, Bytes>> decodable = new ArrayList<>();
    final List<Map.Entry<Bytes32, Bytes>> undecodable = new ArrayList<>();
    for (final Map.Entry<Bytes32, Bytes> node : nodes.entrySet()) {
      if (!retained.contains(node.getKey())) {
        (isDecodable(node.getValue()) ? decodable : undecodable).add(node);
      }
    }
    decodable.addAll(undecodable);
    return decodable;
  }

  private static boolean isDecodable(final Bytes encodedMeta) {
    try {
      StateDiffNodeMetaCodec.decode(encodedMeta);
      return true;
    } catch (final StateDiffVerificationException e) {
      return false;
    }
  }

  /**
   * The nodes prune retention keeps, for a finalization in prune or minimal mode and for {@link
   * #drain}: the chain of the anchor {@code anchorRoot}, and the chain of each of {@code hotRoots}
   * as far as its walk reaches, which stops before a node that is missing or whose metadata cannot
   * be decoded and keeps what it walked. A hole on one chain removes nothing another walk reaches.
   * Walks over {@code scannedNodes} alone: a root it does not hold has no node, and no metadata is
   * read by key.
   *
   * @param scannedNodes every stored node root with its encoded metadata
   * @throws StateDiffVerificationException when the anchor's chain cannot be loaded
   * @throws IllegalStateException when the anchor has no node: retention would then delete every
   *     stored node
   */
  Set<Bytes32> retainedRoots(
      final Map<Bytes32, Bytes> scannedNodes,
      final Bytes32 anchorRoot,
      final Collection<Bytes32> hotRoots) {
    final NodeReader scanned = new ScannedNodeReader(scannedNodes);
    final List<ChainLink> anchorChain = loadChain(scanned, anchorRoot);
    checkState(
        !anchorChain.isEmpty(), "No state diff node for the finalized anchor %s", anchorRoot);
    final Set<Bytes32> retained = new HashSet<>();
    anchorChain.forEach(link -> retained.add(link.root()));
    for (final Bytes32 hotRoot : hotRoots) {
      loadChainPrefix(scanned, hotRoot).forEach(link -> retained.add(link.root()));
    }
    return retained;
  }

  /**
   * Rebuilds the state of the finalized anchor {@code anchorRoot} from its snapshot up, whatever
   * the base cache holds: reads the metadata and the payload of every link of its chain and checks
   * the state root. Caches nothing. A failure is counted as a verification failure.
   *
   * @throws StateDiffVerificationException when the anchor has no node or its state cannot be
   *     rebuilt, naming the node at fault, or naming the anchor and keeping the cause when the
   *     failure is of another type
   */
  private void rebuildAnchorFromSnapshot(final NodeReader reader, final Bytes32 anchorRoot) {
    final long start = System.nanoTime();
    try {
      final List<ChainLink> chain = loadChain(reader, anchorRoot);
      if (chain.isEmpty()) {
        throw new StateDiffVerificationException(
            "No state diff node for the finalized anchor " + anchorRoot);
      }
      applyChain(reader, anchorRoot, chain, Optional.empty(), start);
    } catch (final StateDiffVerificationException e) {
      metrics.onVerificationFailure();
      throw e;
    } catch (final RuntimeException e) {
      metrics.onVerificationFailure();
      throw new StateDiffVerificationException(
          "Cannot rebuild the state of the finalized anchor " + anchorRoot + ": " + e, e);
    }
  }

  public StateDiffDagTransaction begin(
      final KvStoreCombinedDao dao, final KvStoreCombinedDao.HotUpdater updater) {
    return new StateDiffDagTransaction(this, dao, updater);
  }

  DiffLevels levels() {
    return levels;
  }

  BeaconStateDiffSupport support() {
    return support;
  }

  LevelBaseCache baseCache() {
    return baseCache;
  }

  StateDiffMetrics metrics() {
    return metrics;
  }

  /**
   * Reconstructs the state of {@code blockRoot}, counting any failure as a verification failure,
   * also starting from a state tree of {@code knownTrees}, such as one written in the running
   * transaction, when its node is in the chain. Codec errors in a node's metadata or payload, a
   * missing payload and a missing supernode are reported as a {@link
   * StateDiffVerificationException} naming the node, so that one type carries every reason the DAG
   * cannot serve a state.
   */
  Optional<BeaconState> reconstruct(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final Function<Bytes32, Optional<TreeNode>> knownTrees) {
    return reconstructChain(reader, blockRoot, knownTrees).map(ReconstructedNode::state);
  }

  /**
   * Loads the chain of {@code blockRoot} down to its snapshot or to the first link below the node
   * whose state tree is known, from {@code knownTrees} or the base cache, by metadata alone, then
   * reads the payloads above it, each once, and applies them. The node's own payload is always
   * applied, so a read never skips the node it asks for. The state root of the result is checked
   * against the node's metadata either way. Any failure is counted as a verification failure.
   */
  private Optional<ReconstructedNode> reconstructChain(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final Function<Bytes32, Optional<TreeNode>> knownTrees) {
    try {
      return reconstructChainUnreported(reader, blockRoot, knownTrees);
    } catch (final StateDiffVerificationException e) {
      metrics.onVerificationFailure();
      throw e;
    }
  }

  /** {@link #reconstructChain}, without counting a failure. */
  private Optional<ReconstructedNode> reconstructChainUnreported(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final Function<Bytes32, Optional<TreeNode>> knownTrees) {
    final long start = System.nanoTime();
    // Set by the link that ends the chain when its state tree is known
    final AtomicReference<TreeNode> knownStartTree = new AtomicReference<>();
    final List<ChainLink> chain =
        loadChain(
            reader,
            blockRoot,
            link -> {
              final Optional<TreeNode> tree =
                  knownTrees.apply(link.root()).or(() -> baseCache.find(link.root()));
              // A cached tree of another state than the metadata's never starts a chain
              final boolean usable =
                  tree.map(known -> known.hashTreeRoot().equals(link.meta().stateRoot()))
                      .orElse(false);
              if (usable) {
                knownStartTree.set(tree.get());
              }
              return usable;
            });
    if (chain.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        applyChain(reader, blockRoot, chain, Optional.ofNullable(knownStartTree.get()), start));
  }

  /**
   * Applies the payloads of {@code chain}, the loaded chain of {@code blockRoot} (node first), on
   * {@code startTree}, the state tree of its last link, or when empty on the default tree of the
   * last link, its snapshot, reading the payload of each link applied as it is applied. Checks the
   * state root of the result against the node's metadata.
   *
   * @param startNanos when the reconstruction started, for the reconstruction time metric
   */
  private ReconstructedNode applyChain(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final List<ChainLink> chain,
      final Optional<TreeNode> startTree,
      final long startNanos) {
    // Every link of a chain has the milestone of its snapshot, since a node whose parent is from
    // another milestone is written as a snapshot; the folded delta fields rely on one schema
    final ChainLink last = chain.getLast();
    final int appliedLinks = startTree.isPresent() ? chain.size() - 1 : chain.size();
    final StateDiffNodeMeta bottom = last.meta();
    final TreeDiffApplier.ChainApplication application =
        support
            .applierFor(bottom.stateSlot())
            .startChain(
                startTree.orElseGet(() -> support.schemaFor(bottom.stateSlot()).getDefaultTree()),
                reader);
    for (int i = appliedLinks - 1; i >= 0; i--) {
      final Bytes32 root = chain.get(i).root();
      final StateDiffNodeMeta meta = chain.get(i).meta();
      if (!support.sameMilestone(meta.stateSlot(), bottom.stateSlot())) {
        throw new StateDiffVerificationException(
            "Node "
                + root
                + " at slot "
                + meta.stateSlot()
                + " is from another milestone than node "
                + last.root()
                + " at slot "
                + bottom.stateSlot()
                + " below it"
                + describeChainSuffix(chain));
      }
      // Read when applied, so that no more than one payload of the chain is held at a time
      final Bytes payload = reader.getPayload(root).orElseThrow(() -> missingPayload(root));
      try {
        application.apply(TreeDiffCodec.deserialize(payload));
      } catch (final IllegalArgumentException e) {
        throw corruptPayload(root, blockRoot, chain, e);
      } catch (final MissingSupernodeException e) {
        throw new StateDiffVerificationException(
            "Missing supernode "
                + e.getHash()
                + " referenced by node "
                + root
                + " in the reconstruction chain of node "
                + blockRoot
                + describeChainSuffix(chain),
            e);
      }
    }
    final TreeNode tree;
    try {
      tree = application.finish();
    } catch (final IllegalArgumentException e) {
      throw corruptPayload(blockRoot, blockRoot, chain, e);
    }
    // The supernodes the chain rebuilt have no root yet and are most of what the root check below
    // hashes: when there are enough of them, they are hashed on several threads first
    supernodeHasher.hash(application.rebuiltSupernodes());
    final StateDiffNodeMeta head = chain.getFirst().meta();
    final BeaconState state = support.schemaFor(head.stateSlot()).createFromBackingNode(tree);
    final Bytes32 actualRoot = state.hashTreeRoot();
    if (!actualRoot.equals(head.stateRoot())) {
      throw new StateDiffVerificationException(
          "Reconstructed state of node "
              + blockRoot
              + " has root "
              + actualRoot
              + " but the node records "
              + head.stateRoot()
              + describeChainSuffix(chain));
    }
    metrics.onReconstruct(System.nanoTime() - startNanos, appliedLinks);
    return new ReconstructedNode(head, state);
  }

  /** The failure of a read that finds a node's metadata and not its payload. */
  static StateDiffVerificationException missingPayload(final Bytes32 blockRoot) {
    return new StateDiffVerificationException(
        "State diff node " + blockRoot + " has metadata and no payload");
  }

  private static StateDiffVerificationException corruptPayload(
      final Bytes32 nodeRoot,
      final Bytes32 blockRoot,
      final List<ChainLink> chain,
      final IllegalArgumentException cause) {
    return new StateDiffVerificationException(
        "Corrupt payload of node "
            + nodeRoot
            + " in the reconstruction chain of node "
            + blockRoot
            + ": "
            + cause.getMessage()
            + describeChainSuffix(chain),
        cause);
  }

  /** Loads the chain from {@code blockRoot} to its snapshot, node first, by metadata alone. */
  List<ChainLink> loadChain(final NodeReader reader, final Bytes32 blockRoot) {
    return loadChain(reader, blockRoot, link -> false);
  }

  /**
   * Loads the chain from {@code blockRoot} towards its snapshot, node first, by metadata alone,
   * ending at the snapshot or at the first link after the node that {@code isLast} accepts.
   */
  private List<ChainLink> loadChain(
      final NodeReader reader, final Bytes32 blockRoot, final Predicate<ChainLink> isLast) {
    final Optional<StateDiffNodeMeta> head = reader.getMeta(blockRoot);
    if (head.isEmpty()) {
      return List.of();
    }
    final List<ChainLink> chain = new ArrayList<>();
    ChainLink link = new ChainLink(blockRoot, head.get());
    chain.add(link);
    while (!link.meta().snapshot()) {
      if (chain.size() >= MAX_WALK_LENGTH) {
        throw new StateDiffVerificationException(
            "Reconstruction chain of node " + blockRoot + " exceeds " + MAX_WALK_LENGTH + " nodes");
      }
      final Bytes32 parentRoot = link.meta().parentNodeRoot();
      final Optional<StateDiffNodeMeta> parent = reader.getMeta(parentRoot);
      if (parent.isEmpty()) {
        throw new StateDiffVerificationException(
            "Missing parent node "
                + parentRoot
                + " in the reconstruction chain of node "
                + blockRoot
                + ": "
                + describe(chain));
      }
      link = new ChainLink(parentRoot, parent.get());
      chain.add(link);
      if (isLast.test(link)) {
        break;
      }
    }
    return chain;
  }

  /**
   * Loads as much of the chain from {@code blockRoot} towards its snapshot as can be read, by
   * metadata alone: stops before a node whose metadata is missing or cannot be decoded instead of
   * failing.
   */
  List<ChainLink> loadChainPrefix(final NodeReader reader, final Bytes32 blockRoot) {
    final List<ChainLink> chain = new ArrayList<>();
    Bytes32 root = blockRoot;
    while (chain.size() < MAX_WALK_LENGTH) {
      final Optional<StateDiffNodeMeta> meta;
      try {
        meta = reader.getMeta(root);
      } catch (final StateDiffVerificationException e) {
        break;
      }
      if (meta.isEmpty()) {
        break;
      }
      chain.add(new ChainLink(root, meta.get()));
      if (meta.get().snapshot()) {
        break;
      }
      root = meta.get().parentNodeRoot();
    }
    return chain;
  }

  /** The suffix of the exception messages of a reconstruction that names its loaded chain. */
  private static String describeChainSuffix(final List<ChainLink> chain) {
    return "; chain from node to snapshot or cached node: " + describe(chain);
  }

  private static String describe(final List<ChainLink> chain) {
    return chain.stream()
        .map(link -> link.root().toHexString())
        .collect(Collectors.joining(" -> ", "[", "]"));
  }

  /**
   * What {@link #verify} gathers from the stored nodes, visiting one node at a time: each node's
   * metadata and reference list are read by key during its visit, and neither they nor its payload
   * are kept.
   */
  private static class NodeScan {
    private final Set<Bytes32> nodeRoots = new HashSet<>();
    // The nodes that are not corrupt: the parents and the retention walks pass through them
    private final Set<Bytes32> decodedRoots = new HashSet<>();
    private final Map<Bytes32, Bytes32> parentRoots = new HashMap<>();
    private final Map<Bytes32, Long> referencingNodes = new HashMap<>();
    // One referencing entry per hash, with the slot of its node: what hashing the content needs
    private final Map<Bytes32, SupernodeReference> supernodeReferences = new HashMap<>();
    private final List<CorruptNode> corruptNodes = new ArrayList<>();
    private final List<NodeValueProblem> nodeValueProblems = new ArrayList<>();

    /**
     * Visits the stored payload {@code payload} of {@code root}: the node it belongs to, or a
     * payload without metadata, whose references are not counted.
     */
    void visitPayload(final KvStoreCombinedDao dao, final Bytes32 root, final Bytes payload) {
      final Optional<Bytes> encodedMeta = dao.getStateDiffNodeMeta(root);
      if (encodedMeta.isEmpty()) {
        nodeValueProblems.add(
            new NodeValueProblem(root, NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA));
        return;
      }
      visit(dao, root, encodedMeta.get(), Optional.of(payload));
    }

    /**
     * Visits the node of {@code root}, whose stored metadata is {@code encodedMeta} and stored
     * payload {@code payload}. A missing payload is a value problem, not a corruption: a node with
     * decodable metadata and no payload still links its parent and its children, and references
     * nothing that can be counted.
     */
    void visit(
        final KvStoreCombinedDao dao,
        final Bytes32 root,
        final Bytes encodedMeta,
        final Optional<Bytes> payload) {
      nodeRoots.add(root);
      final Decoded<StateDiffNodeMeta> meta = decodeMeta(encodedMeta);
      if (payload.isEmpty()) {
        nodeValueProblems.add(new NodeValueProblem(root, NodeValueProblem.Kind.NO_PAYLOAD));
      }
      // Counted from the payload, as a reconstruction reads it; only the entries are kept
      final Decoded<List<SupernodeEntry>> supernodes =
          payload.map(NodeScan::decodeSupernodes).orElseGet(Decoded::absent);
      checkRefs(root, dao.getStateDiffNodeRefs(root), meta.value(), supernodes.value());
      final Optional<String> corruption = meta.error().or(supernodes::error);
      if (corruption.isPresent()) {
        corruptNodes.add(new CorruptNode(root, corruption.get()));
        return;
      }
      final StateDiffNodeMeta decoded = meta.value().orElseThrow();
      decodedRoots.add(root);
      if (!decoded.snapshot()) {
        parentRoots.put(root, decoded.parentNodeRoot());
      }
      supernodes.value().ifPresent(entries -> count(decoded, entries));
    }

    private static Decoded<StateDiffNodeMeta> decodeMeta(final Bytes encodedMeta) {
      try {
        return Decoded.of(StateDiffNodeMetaCodec.decode(encodedMeta));
      } catch (final StateDiffVerificationException e) {
        return Decoded.failed(e);
      }
    }

    private static Decoded<List<SupernodeEntry>> decodeSupernodes(final Bytes payload) {
      try {
        return Decoded.of(TreeDiffCodec.supernodeEntries(payload));
      } catch (final IllegalArgumentException e) {
        return Decoded.failed(e);
      }
    }

    /**
     * Checks the reference list {@code refs} of the node of {@code root} against the checksum of
     * its metadata and against the hashes of its payload, each when it decodes.
     */
    private void checkRefs(
        final Bytes32 root,
        final Optional<Bytes> refs,
        final Optional<StateDiffNodeMeta> meta,
        final Optional<List<SupernodeEntry>> supernodes) {
      if (refs.isEmpty()) {
        nodeValueProblems.add(new NodeValueProblem(root, NodeValueProblem.Kind.NO_REFS));
        return;
      }
      if (meta.isPresent() && StateDiffNodeRefs.checksum(refs.get()) != meta.get().refsChecksum()) {
        nodeValueProblems.add(
            new NodeValueProblem(root, NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH));
      }
      // The canonical list of the payload's hashes, as StateDiffNodeRefs.ofPayload builds it
      if (supernodes.isPresent()
          && !StateDiffNodeRefs.canonical(
                  supernodes.get().stream().map(SupernodeEntry::hash).toList())
              .equals(refs.get())) {
        nodeValueProblems.add(
            new NodeValueProblem(root, NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
      }
    }

    /** Counts one reference to each distinct supernode of {@code entries}. */
    private void count(final StateDiffNodeMeta meta, final List<SupernodeEntry> entries) {
      final Set<Bytes32> hashes = new HashSet<>();
      for (final SupernodeEntry supernode : entries) {
        if (hashes.add(supernode.hash())) {
          referencingNodes.merge(supernode.hash(), 1L, Long::sum);
          supernodeReferences.putIfAbsent(
              supernode.hash(), new SupernodeReference(meta.stateSlot(), supernode));
        }
      }
    }
  }

  /**
   * A value of a node as {@link #verify} decodes it: the decoded value, or why it cannot be
   * decoded, or neither when the value is absent.
   */
  private record Decoded<T>(Optional<T> value, Optional<String> error) {

    static <T> Decoded<T> of(final T value) {
      return new Decoded<>(Optional.of(value), Optional.empty());
    }

    static <T> Decoded<T> failed(final RuntimeException e) {
      // An exception without a message still names its type
      return new Decoded<>(
          Optional.empty(), Optional.of(e.getMessage() != null ? e.getMessage() : e.toString()));
    }

    static <T> Decoded<T> absent() {
      return new Decoded<>(Optional.empty(), Optional.empty());
    }
  }

  /** A link of a chain: the root of a node and its decoded metadata. */
  record ChainLink(Bytes32 root, StateDiffNodeMeta meta) {}

  private record ReconstructedNode(StateDiffNodeMeta meta, BeaconState state) {}

  /** A supernode entry of a stored node, with the slot of that node's state. */
  private record SupernodeReference(UInt64 stateSlot, SupernodeEntry entry) {}

  /**
   * Read access to the three values of nodes and to supernodes, either committed or as seen inside
   * a transaction. A reader is the {@link SupernodeSource} of the reconstructions it serves.
   */
  interface NodeReader extends SupernodeSource {

    /** The encoded metadata of the node of {@code blockRoot}: present exactly when it exists. */
    Optional<Bytes> getEncodedMeta(Bytes32 blockRoot);

    /** The payload of the node of {@code blockRoot}. */
    Optional<Bytes> getPayload(Bytes32 blockRoot);

    /** The reference list of the node of {@code blockRoot}. */
    Optional<Bytes> getRefs(Bytes32 blockRoot);

    /**
     * Reads and decodes the metadata of the node of {@code blockRoot}.
     *
     * @throws StateDiffVerificationException when the stored metadata cannot be decoded
     */
    default Optional<StateDiffNodeMeta> getMeta(final Bytes32 blockRoot) {
      return getEncodedMeta(blockRoot).map(encoded -> decodeMeta(blockRoot, encoded));
    }

    /**
     * Decodes the metadata {@code encoded} of the node of {@code blockRoot}.
     *
     * @throws StateDiffVerificationException naming the node when it cannot be decoded
     */
    static StateDiffNodeMeta decodeMeta(final Bytes32 blockRoot, final Bytes encoded) {
      try {
        return StateDiffNodeMetaCodec.decode(encoded);
      } catch (final StateDiffVerificationException e) {
        throw new StateDiffVerificationException(
            "Corrupt state diff node metadata " + blockRoot + ": " + e.getMessage(), e);
      }
    }
  }

  /**
   * The stored nodes of one scan, for the walks of {@link #retainedRoots}, which read metadata
   * only: a root the scan did not return has no node.
   */
  private record ScannedNodeReader(Map<Bytes32, Bytes> nodes) implements NodeReader {

    @Override
    public Optional<Bytes> getEncodedMeta(final Bytes32 blockRoot) {
      return Optional.ofNullable(nodes.get(blockRoot));
    }

    @Override
    public Optional<Bytes> getPayload(final Bytes32 blockRoot) {
      throw new UnsupportedOperationException("A walk over a scan reads metadata only");
    }

    @Override
    public Optional<Bytes> getRefs(final Bytes32 blockRoot) {
      throw new UnsupportedOperationException("A walk over a scan reads metadata only");
    }

    @Override
    public Map<Bytes32, Bytes> loadAll(final Collection<Bytes32> hashes) {
      throw new UnsupportedOperationException("A walk over a scan reads metadata only");
    }
  }

  private record CommittedNodeReader(KvStoreCombinedDao dao) implements NodeReader {

    @Override
    public Optional<Bytes> getEncodedMeta(final Bytes32 blockRoot) {
      return dao.getStateDiffNodeMeta(blockRoot);
    }

    @Override
    public Optional<Bytes> getPayload(final Bytes32 blockRoot) {
      return dao.getStateDiffNodePayload(blockRoot);
    }

    @Override
    public Optional<Bytes> getRefs(final Bytes32 blockRoot) {
      return dao.getStateDiffNodeRefs(blockRoot);
    }

    @Override
    public Map<Bytes32, Bytes> loadAll(final Collection<Bytes32> hashes) {
      return dao.getStateSupernodes(hashes);
    }
  }
}
