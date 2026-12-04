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

import com.google.common.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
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
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;

/**
 * The state diff DAG: beacon states of checkpoint blocks stored as diffs against coarser ancestor
 * states, down to a snapshot (a diff against the default state tree).
 *
 * <p>Writes go through a {@link StateDiffDagTransaction} bound to one {@link
 * KvStoreCombinedDao.HotUpdater}. Reads follow each node's parent pointer to its snapshot, or to
 * the nearest ancestor whose state is in the base cache, and apply the payloads above it in order;
 * they never consult the level configuration.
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

  /** The number of nodes {@link #deleteNodesExcept} deletes in one transaction. */
  static final int DELETION_BATCH_NODES = 64;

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
   * @return empty when there is no node for {@code blockRoot}
   * @throws StateDiffVerificationException when the chain is broken, a node record or payload is
   *     corrupt, a referenced supernode is absent, or the reconstructed state root differs from the
   *     recorded one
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
              baseCache.put(LevelBaseCache.cacheLevel(node.record()), blockRoot, node.state());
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
   * Checks the stored DAG: recounts the supernode references of every stored node against the
   * stored counts and supernodes, checks that the content of every referenced supernode hashes to
   * the hash it is stored under, checks that the parent of every node other than a snapshot is
   * stored, reconstructs the state of the finalized checkpoint, and lists the decodable nodes
   * outside the reconstruction chains of the nodes {@code retentionSeeds} selects. Reads every node
   * and supernode, so it is meant for offline use.
   *
   * @param retentionSeeds selects, from the roots of the decodable stored nodes, those the
   *     finalized retention keeps for themselves; empty when the retained nodes are not defined
   */
  public StateDiffVerificationReport verify(
      final KvStoreCombinedDao dao,
      final Function<Set<Bytes32>, Optional<Set<Bytes32>>> retentionSeeds) {
    final Map<Bytes32, Long> referencingNodes = new HashMap<>();
    // One referencing entry per hash, with the slot of its node: what hashing the content needs
    final Map<Bytes32, SupernodeReference> supernodeReferences = new HashMap<>();
    final Map<Bytes32, Bytes32> parentRoots = new HashMap<>();
    final Set<Bytes32> nodeRoots = new HashSet<>();
    final Set<Bytes32> decodedRoots = new HashSet<>();
    final List<CorruptNode> corruptNodes = new ArrayList<>();
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodes()) {
      nodes.forEach(
          entry -> {
            nodeRoots.add(entry.getKey());
            final StateDiffNodeRecord record;
            final List<SupernodeEntry> supernodes;
            try {
              record = StateDiffNodeRecordCodec.decode(entry.getValue());
              supernodes = TreeDiffCodec.supernodeEntries(record.payload());
            } catch (final IllegalArgumentException e) {
              corruptNodes.add(new CorruptNode(entry.getKey(), e.getMessage()));
              return;
            }
            decodedRoots.add(entry.getKey());
            if (!record.snapshot()) {
              parentRoots.put(entry.getKey(), record.parentNodeRoot());
            }
            final Set<Bytes32> hashes = new HashSet<>();
            for (final SupernodeEntry supernode : supernodes) {
              if (hashes.add(supernode.hash())) {
                referencingNodes.merge(supernode.hash(), 1L, Long::sum);
                supernodeReferences.putIfAbsent(
                    supernode.hash(), new SupernodeReference(record.blockSlot(), supernode));
              }
            }
          });
    }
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
            .map(seeds -> findUnretainedNodes(seeds, decodedRoots, parentRoots)));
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
          .applierFor(reference.blockSlot())
          .computeSupernodeRoot(reference.entry(), content)
          .equals(reference.entry().hash());
    } catch (final IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * The roots of the nodes in the reconstruction chains of {@code seeds}: each seed's node, then
   * each parent up to and including the snapshot. Seeds without a node are ignored.
   *
   * @throws StateDiffVerificationException when a node of a chain is missing or cannot be decoded,
   *     or parent pointers form a cycle
   */
  public Set<Bytes32> chainRoots(final KvStoreCombinedDao dao, final Collection<Bytes32> seeds) {
    final NodeReader reader = new CommittedNodeReader(dao);
    // Roots whose chains are known to reach a snapshot
    final Set<Bytes32> roots = new HashSet<>();
    for (final Bytes32 seed : seeds) {
      if (roots.contains(seed)) {
        // On the chain of an earlier seed: its chain is collected already
        continue;
      }
      Optional<StateDiffNodeRecord> node = reader.getNode(seed);
      if (node.isEmpty()) {
        continue;
      }
      // The current seed's chain, complete once it reaches a snapshot or a collected root
      final Set<Bytes32> path = new HashSet<>();
      Bytes32 root = seed;
      path.add(root);
      while (!node.get().snapshot()) {
        final Bytes32 childRoot = root;
        root = node.get().parentNodeRoot();
        if (roots.contains(root)) {
          break;
        }
        if (!path.add(root)) {
          throw new StateDiffVerificationException(
              "Parent node "
                  + root
                  + " of node "
                  + childRoot
                  + " is already in the reconstruction chain of node "
                  + seed
                  + ": the parent pointers form a cycle");
        }
        node = reader.getNode(root);
        if (node.isEmpty()) {
          throw new StateDiffVerificationException(
              "Missing parent node "
                  + root
                  + " of node "
                  + childRoot
                  + " in the reconstruction chain of node "
                  + seed);
        }
      }
      roots.addAll(path);
    }
    return roots;
  }

  /**
   * Deletes every stored node whose root is not in {@code retainedRoots}, releasing its supernode
   * references, in one pass over the stored nodes: each record is read once, by the pass, and
   * deleted from it. The deletions are committed in transactions of {@value #DELETION_BATCH_NODES}
   * nodes, so an interrupted run has deleted whole nodes with their references and can be run
   * again. Reads every node, so it is meant for offline use.
   *
   * @param hotUpdaters opens the transaction of each batch
   * @param progress told the running totals after each batch
   * @return the totals
   */
  public StateDiffPruneReport deleteNodesExcept(
      final KvStoreCombinedDao dao,
      final KvStoreCombinedDao.HotUpdaterSource hotUpdaters,
      final Set<Bytes32> retainedRoots,
      final Consumer<StateDiffPruneReport> progress) {
    long nodeCount = 0;
    long deletedNodes = 0;
    long deletedNodeBytes = 0;
    try (final Stream<ColumnEntry<Bytes32, Bytes>> nodes = dao.streamStateDiffNodes()) {
      final Iterator<ColumnEntry<Bytes32, Bytes>> iterator = nodes.iterator();
      while (iterator.hasNext()) {
        try (final KvStoreCombinedDao.HotUpdater updater = hotUpdaters.hotUpdater()) {
          final StateDiffDagTransaction transaction = begin(dao, updater);
          int batchNodes = 0;
          while (batchNodes < DELETION_BATCH_NODES && iterator.hasNext()) {
            final ColumnEntry<Bytes32, Bytes> node = iterator.next();
            nodeCount++;
            if (retainedRoots.contains(node.getKey())) {
              continue;
            }
            transaction.deleteNode(node.getKey(), node.getValue());
            batchNodes++;
            deletedNodes++;
            deletedNodeBytes += node.getValue().size();
          }
          transaction.flushToUpdater();
          updater.commit();
          transaction.publishAfterCommit();
        }
        progress.accept(new StateDiffPruneReport(nodeCount, deletedNodes, deletedNodeBytes));
      }
    }
    return new StateDiffPruneReport(nodeCount, deletedNodes, deletedNodeBytes);
  }

  public StateDiffDagTransaction begin(
      final KvStoreCombinedDao dao, final KvStoreCombinedDao.HotUpdater updater) {
    return new StateDiffDagTransaction(this, dao, updater);
  }

  /** Publishes the window start of a database opened with one, which transactions then update. */
  public void recordWindowStart(final UInt64 epoch) {
    metrics.onWindowStart(epoch);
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
   * transaction, when its node is in the chain. Codec errors in a node record or payload and a
   * missing supernode are reported as a {@link StateDiffVerificationException} naming the node, so
   * that one type carries every reason the DAG cannot serve a state.
   */
  Optional<BeaconState> reconstruct(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final Function<Bytes32, Optional<TreeNode>> knownTrees) {
    return reconstructChain(reader, blockRoot, knownTrees).map(ReconstructedNode::state);
  }

  /**
   * Loads the chain of {@code blockRoot} down to its snapshot or to the first link below the node
   * whose state tree is known, from {@code knownTrees} or the base cache, and applies the payloads
   * above it. The node's own payload is always applied, so a read never skips the record it asks
   * for. The state root of the result is checked against the node's record either way. Any failure
   * is counted as a verification failure.
   */
  private Optional<ReconstructedNode> reconstructChain(
      final NodeReader reader,
      final Bytes32 blockRoot,
      final Function<Bytes32, Optional<TreeNode>> knownTrees) {
    final long start = System.nanoTime();
    try {
      // Set by the link that ends the chain when its state tree is known
      final AtomicReference<TreeNode> knownStartTree = new AtomicReference<>();
      final List<ChainLink> chain =
          loadChain(
              reader,
              blockRoot,
              link -> {
                final Optional<TreeNode> tree =
                    knownTrees.apply(link.root()).or(() -> baseCache.find(link.root()));
                // A cached tree of another state than the record's never starts a chain
                final boolean usable =
                    tree.map(known -> known.hashTreeRoot().equals(link.record().stateRoot()))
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
    } catch (final StateDiffVerificationException e) {
      metrics.onVerificationFailure();
      throw e;
    }
  }

  /**
   * Applies the payloads of {@code chain}, the loaded chain of {@code blockRoot} (node first), on
   * {@code startTree}, the state tree of its last link, or when empty on the default tree of the
   * last link, its snapshot. Checks the state root of the result against the node's record.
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
    final StateDiffNodeRecord bottom = last.record();
    final TreeDiffApplier.ChainApplication application =
        support
            .applierFor(bottom.blockSlot())
            .startChain(
                startTree.orElseGet(() -> support.schemaFor(bottom.blockSlot()).getDefaultTree()),
                reader);
    for (int i = appliedLinks - 1; i >= 0; i--) {
      final StateDiffNodeRecord record = chain.get(i).record();
      if (!support.sameMilestone(record.blockSlot(), bottom.blockSlot())) {
        throw new StateDiffVerificationException(
            "Node "
                + chain.get(i).root()
                + " at slot "
                + record.blockSlot()
                + " is from another milestone than node "
                + last.root()
                + " at slot "
                + bottom.blockSlot()
                + " below it"
                + describeChainSuffix(chain));
      }
      try {
        application.apply(TreeDiffCodec.deserialize(record.payload()));
      } catch (final IllegalArgumentException e) {
        throw corruptPayload(chain.get(i).root(), blockRoot, chain, e);
      } catch (final MissingSupernodeException e) {
        throw new StateDiffVerificationException(
            "Missing supernode "
                + e.getHash()
                + " referenced by node "
                + chain.get(i).root()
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
    final StateDiffNodeRecord head = chain.getFirst().record();
    final BeaconState state = support.schemaFor(head.blockSlot()).createFromBackingNode(tree);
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

  /** Loads the chain from {@code blockRoot} to its snapshot, node first. */
  List<ChainLink> loadChain(final NodeReader reader, final Bytes32 blockRoot) {
    return loadChain(reader, blockRoot, link -> false);
  }

  /**
   * Loads the chain from {@code blockRoot} towards its snapshot, node first, ending at the snapshot
   * or at the first link after the node that {@code isLast} accepts.
   */
  private List<ChainLink> loadChain(
      final NodeReader reader, final Bytes32 blockRoot, final Predicate<ChainLink> isLast) {
    final Optional<StateDiffNodeRecord> head = reader.getNode(blockRoot);
    if (head.isEmpty()) {
      return List.of();
    }
    final List<ChainLink> chain = new ArrayList<>();
    ChainLink link = new ChainLink(blockRoot, head.get());
    chain.add(link);
    while (!link.record().snapshot()) {
      if (chain.size() >= MAX_WALK_LENGTH) {
        throw new StateDiffVerificationException(
            "Reconstruction chain of node " + blockRoot + " exceeds " + MAX_WALK_LENGTH + " nodes");
      }
      final Bytes32 parentRoot = link.record().parentNodeRoot();
      final Optional<StateDiffNodeRecord> parent = reader.getNode(parentRoot);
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
   * Loads as much of the chain from {@code blockRoot} towards its snapshot as can be read: stops
   * before a missing or undecodable node instead of failing. For the retention of an archive
   * window, which deletes what it can of a previous chain that is broken.
   */
  List<ChainLink> loadChainPrefix(final NodeReader reader, final Bytes32 blockRoot) {
    final List<ChainLink> chain = new ArrayList<>();
    Bytes32 root = blockRoot;
    while (chain.size() < MAX_WALK_LENGTH) {
      final Optional<StateDiffNodeRecord> record;
      try {
        record = reader.getNode(root);
      } catch (final StateDiffVerificationException e) {
        break;
      }
      if (record.isEmpty()) {
        break;
      }
      chain.add(new ChainLink(root, record.get()));
      if (record.get().snapshot()) {
        break;
      }
      root = record.get().parentNodeRoot();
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

  record ChainLink(Bytes32 root, StateDiffNodeRecord record) {}

  private record ReconstructedNode(StateDiffNodeRecord record, BeaconState state) {}

  /** A supernode entry of a stored node, with the slot of that node's block. */
  private record SupernodeReference(UInt64 blockSlot, SupernodeEntry entry) {}

  /**
   * Read access to nodes and supernodes, either committed or as seen inside a transaction. A reader
   * is the {@link SupernodeSource} of the reconstructions it serves.
   */
  interface NodeReader extends SupernodeSource {

    Optional<Bytes> getEncodedNode(Bytes32 blockRoot);

    /**
     * Reads and decodes the node of {@code blockRoot}.
     *
     * @throws StateDiffVerificationException when the stored record cannot be decoded
     */
    default Optional<StateDiffNodeRecord> getNode(final Bytes32 blockRoot) {
      return getEncodedNode(blockRoot).map(encoded -> decode(blockRoot, encoded));
    }

    static StateDiffNodeRecord decode(final Bytes32 blockRoot, final Bytes encoded) {
      try {
        return StateDiffNodeRecordCodec.decode(encoded);
      } catch (final IllegalArgumentException e) {
        throw new StateDiffVerificationException(
            "Corrupt state diff node record " + blockRoot + ": " + e.getMessage(), e);
      }
    }
  }

  private record CommittedNodeReader(KvStoreCombinedDao dao) implements NodeReader {

    @Override
    public Optional<Bytes> getEncodedNode(final Bytes32 blockRoot) {
      return dao.getStateDiffNode(blockRoot);
    }

    @Override
    public Map<Bytes32, Bytes> loadAll(final Collection<Bytes32> hashes) {
      return dao.getStateSupernodes(hashes);
    }
  }
}
