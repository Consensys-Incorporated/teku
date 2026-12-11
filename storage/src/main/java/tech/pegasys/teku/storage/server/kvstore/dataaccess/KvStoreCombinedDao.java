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

package tech.pegasys.teku.storage.server.kvstore.dataaccess;

import com.google.errorprone.annotations.MustBeClosed;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.pow.api.DepositTreeSnapshot;
import tech.pegasys.teku.ethereum.pow.api.DepositsFromBlockEvent;
import tech.pegasys.teku.ethereum.pow.api.MinGenesisTimeBlockEvent;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.KZGProof;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.BlockAndCheckpoints;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.forkchoice.VoteTracker;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdate;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.storage.server.kvstore.ColumnEntry;

public interface KvStoreCombinedDao extends AutoCloseable {

  Bytes32 MIN_BLOCK_ROOT = Bytes32.ZERO;
  Bytes32 MAX_BLOCK_ROOT = Bytes32.ZERO.not();

  @MustBeClosed
  HotUpdater hotUpdater();

  @MustBeClosed
  FinalizedUpdater finalizedUpdater();

  @MustBeClosed
  CombinedUpdater combinedUpdater();

  Optional<SignedBeaconBlock> getHotBlock(Bytes32 root);

  Optional<Bytes> getHotBlockAsSsz(Bytes32 root);

  @MustBeClosed
  Stream<SignedBeaconBlock> streamHotBlocks();

  Stream<Map.Entry<Bytes, Bytes>> streamHotBlocksAsSsz();

  Optional<SignedBeaconBlock> getFinalizedBlock(final Bytes32 root);

  Optional<SignedBeaconBlock> getFinalizedBlockAtSlot(UInt64 slot);

  Optional<UInt64> getEarliestFinalizedBlockSlot();

  Optional<SignedBeaconBlock> getEarliestFinalizedBlock();

  Optional<UInt64> getEarliestFinalizedStateSlot();

  Optional<SignedBeaconBlock> getLatestFinalizedBlockAtSlot(UInt64 slot);

  List<SignedBeaconBlock> getNonCanonicalBlocksAtSlot(UInt64 slot);

  @MustBeClosed
  Stream<SignedBeaconBlock> streamFinalizedBlocks(UInt64 startSlot, UInt64 endSlot);

  Optional<UInt64> getSlotForFinalizedBlockRoot(Bytes32 blockRoot);

  Optional<UInt64> getSlotForFinalizedStateRoot(Bytes32 stateRoot);

  Optional<Bytes32> getLatestCanonicalBlockRoot();

  Optional<UInt64> getCustodyGroupCount();

  Optional<Bytes32> getFastConfirmedRoot();

  Optional<SignedBeaconBlock> getNonCanonicalBlock(Bytes32 root);

  void ingest(KvStoreCombinedDao dao, int batchSize, Consumer<String> logger);

  Optional<UInt64> getGenesisTime();

  Optional<Checkpoint> getAnchor();

  Optional<Checkpoint> getJustifiedCheckpoint();

  Optional<Checkpoint> getBestJustifiedCheckpoint();

  Optional<Checkpoint> getFinalizedCheckpoint();

  // In hot dao because it must be in sync with the finalized checkpoint
  Optional<BeaconState> getLatestFinalizedState();

  Optional<Checkpoint> getWeakSubjectivityCheckpoint();

  Optional<BlockCheckpoints> getHotBlockCheckpointEpochs(Bytes32 root);

  Optional<BeaconState> getHotState(Bytes32 root);

  // State diff storage requires a V6 database: the defaults below serve the V4 adapter, which
  // never stores state diff data

  /** The metadata of the state diff DAG node stored for {@code blockRoot}. */
  default Optional<Bytes> getStateDiffNodeMeta(final Bytes32 blockRoot) {
    return Optional.empty();
  }

  /** The payload of the state diff DAG node stored for {@code blockRoot}. */
  default Optional<Bytes> getStateDiffNodePayload(final Bytes32 blockRoot) {
    return Optional.empty();
  }

  /**
   * The reference list of the state diff DAG node stored for {@code blockRoot}. A node referencing
   * no supernode has an empty list, which is present.
   */
  default Optional<Bytes> getStateDiffNodeRefs(final Bytes32 blockRoot) {
    return Optional.empty();
  }

  /** The supernode SSZ stored for {@code hash}. */
  default Optional<Bytes> getStateSupernode(final Bytes32 hash) {
    return Optional.empty();
  }

  /**
   * The supernode SSZ stored for each of {@code hashes}, read in one batch where the storage engine
   * supports it. Hashes without a stored supernode are omitted.
   */
  default Map<Bytes32, Bytes> getStateSupernodes(final Collection<Bytes32> hashes) {
    return Map.of();
  }

  /** The number of state diff DAG nodes referencing the supernode {@code hash}. */
  default Optional<UInt64> getStateSupernodeRefCount(final Bytes32 hash) {
    return Optional.empty();
  }

  /**
   * The reference counts of the supernodes {@code hashes}, read in one batch where the storage
   * engine supports it. Hashes without a count are omitted.
   */
  default Map<Bytes32, UInt64> getStateSupernodeRefCounts(final Collection<Bytes32> hashes) {
    return Map.of();
  }

  /** The marker recording that hot states are stored in the state diff DAG. */
  default Optional<Bytes> getStateDiffMode() {
    return Optional.empty();
  }

  /** The metadata of all state diff DAG nodes, by block root. */
  @MustBeClosed
  default Stream<ColumnEntry<Bytes32, Bytes>> streamStateDiffNodeMeta() {
    return Stream.empty();
  }

  /** The payloads of all state diff DAG nodes, by block root. */
  @MustBeClosed
  default Stream<ColumnEntry<Bytes32, Bytes>> streamStateDiffNodePayloads() {
    return Stream.empty();
  }

  /** The reference lists of all state diff DAG nodes, by block root. */
  @MustBeClosed
  default Stream<ColumnEntry<Bytes32, Bytes>> streamStateDiffNodeRefs() {
    return Stream.empty();
  }

  /** The entry of the slot index with the greatest state slot at or before {@code slot}. */
  default Optional<ColumnEntry<UInt64, Bytes32>> getStateDiffFinalizedNodeAtOrBefore(
      final UInt64 slot) {
    return Optional.empty();
  }

  /** The entry of the slot index with the smallest state slot. */
  default Optional<ColumnEntry<UInt64, Bytes32>> getEarliestStateDiffFinalizedNode() {
    return Optional.empty();
  }

  /** All entries of the slot index, block roots by state slot, in slot order. */
  @MustBeClosed
  default Stream<ColumnEntry<UInt64, Bytes32>> streamStateDiffFinalizedNodesBySlot() {
    return Stream.empty();
  }

  /** Whether the marker recording that the state diff DAG is being drained is set. */
  default boolean isStateDiffDraining() {
    return false;
  }

  /** All supernode reference counts, by supernode hash. */
  @MustBeClosed
  default Stream<ColumnEntry<Bytes32, UInt64>> streamStateSupernodeRefCounts() {
    return Stream.empty();
  }

  /** The hashes of all stored supernodes. */
  @MustBeClosed
  default Stream<Bytes32> streamStateSupernodeHashes() {
    return Stream.empty();
  }

  Optional<SignedBlindedExecutionPayloadEnvelope> getBlindedExecutionPayloadEnvelope(Bytes32 root);

  List<Bytes32> getStateRootsBeforeSlot(UInt64 slot);

  Optional<SlotAndBlockRoot> getSlotAndBlockRootFromStateRoot(Bytes32 stateRoot);

  Optional<SlotAndBlockRoot> getSlotAndBlockRootForFinalizedStateRoot(Bytes32 stateRoot);

  Map<UInt64, VoteTracker> getVotes();

  @MustBeClosed
  Stream<DepositsFromBlockEvent> streamDepositsFromBlocks();

  @MustBeClosed
  Stream<Map.Entry<Bytes32, BlockCheckpoints>> streamBlockCheckpoints();

  Optional<MinGenesisTimeBlockEvent> getMinGenesisTimeBlock();

  Optional<BeaconState> getLatestAvailableFinalizedState(UInt64 maxSlot);

  @MustBeClosed
  Stream<Map.Entry<Bytes32, UInt64>> getFinalizedStateRoots();

  @MustBeClosed
  Stream<Map.Entry<Bytes32, UInt64>> getFinalizedBlockRoots();

  Set<Bytes32> getNonCanonicalBlockRootsAtSlot(UInt64 slot);

  Optional<UInt64> getOptimisticTransitionBlockSlot();

  Optional<Bytes> getBlobSidecar(SlotAndBlockRootAndBlobIndex key);

  Optional<Bytes> getNonCanonicalBlobSidecar(SlotAndBlockRootAndBlobIndex key);

  @MustBeClosed
  Stream<SlotAndBlockRootAndBlobIndex> streamBlobSidecarKeys(UInt64 startSlot, UInt64 endSlot);

  @MustBeClosed
  Stream<SlotAndBlockRootAndBlobIndex> streamNonCanonicalBlobSidecarKeys(
      UInt64 startSlot, UInt64 endSlot);

  @MustBeClosed
  Stream<Bytes> streamBlobSidecars(SlotAndBlockRoot slotAndBlockRoot);

  List<SlotAndBlockRootAndBlobIndex> getBlobSidecarKeys(SlotAndBlockRoot slotAndBlockRoot);

  List<SlotAndBlockRootAndBlobIndex> getNonCanonicalBlobSidecarKeys(
      SlotAndBlockRoot slotAndBlockRoot);

  Optional<UInt64> getEarliestBlobSidecarSlot();

  Map<String, Long> getColumnCounts(final Optional<String> maybeColumnFilter);

  Map<String, Optional<String>> getVariables();

  long getBlobSidecarColumnCount();

  long getSidecarColumnCount();

  long getNonCanonicalBlobSidecarColumnCount();

  @MustBeClosed
  Stream<UInt64> streamFinalizedStateSlots(final UInt64 startSlot, final UInt64 endSlot);

  Optional<DepositTreeSnapshot> getFinalizedDepositSnapshot();

  Optional<UInt64> getFirstCustodyIncompleteSlot();

  Optional<Bytes> getSidecar(DataColumnSlotAndIdentifier identifier);

  Optional<Bytes> getNonCanonicalSidecar(DataColumnSlotAndIdentifier identifier);

  @MustBeClosed
  Stream<DataColumnSlotAndIdentifier> streamDataColumnIdentifiers(UInt64 startSlot, UInt64 endSlot);

  @MustBeClosed
  Stream<DataColumnSlotAndIdentifier> streamNonCanonicalDataColumnIdentifiers(
      UInt64 startSlot, UInt64 endSlot);

  List<DataColumnSlotAndIdentifier> getDataColumnIdentifiers(SlotAndBlockRoot slotAndBlockRoot);

  Optional<UInt64> getEarliestAvailableDataColumnSlot();

  Optional<UInt64> getLastDataColumnSidecarPrunedSlot();

  Optional<UInt64> getLastDataColumnSidecarArchivedSlot();

  Optional<List<List<KZGProof>>> getDataColumnSidecarsProofs(UInt64 slot);

  @MustBeClosed
  Stream<ColumnEntry<UInt64, LightClientUpdate>> streamBestLightClientUpdates();

  @MustBeClosed
  Stream<UInt64> streamBestLightClientUpdatePeriods();

  Optional<Bytes32> getBestLightClientUpdateSignatureBlockRoot(UInt64 period);

  Optional<Bytes> getLightClientBootstrap(UInt64 slot);

  Optional<Bytes> getLightClientSyncCommittee(UInt64 period);

  @MustBeClosed
  Stream<UInt64> streamLightClientBootstrapSlots();

  @MustBeClosed
  Stream<UInt64> streamLightClientSyncCommitteePeriods();

  /** Triggers a full, blocking compaction of the underlying storage to reclaim freed space. */
  void compact();

  /**
   * Compacts the slots between startSlot and endSlot (inclusive) of a slot-keyed column, dropping
   * the deletion tombstones that pruning leaves behind there. Blocking and I/O heavy.
   */
  void compactSlotRange(SlotKeyedColumn column, UInt64 startSlot, UInt64 endSlot);

  /**
   * Counts the deletion tombstones not yet dropped by compaction in the data files that hold the
   * slots between startSlot and endSlot (inclusive) of a slot-keyed column, or empty if the
   * database cannot report it.
   */
  OptionalLong countSlotRangeTombstones(SlotKeyedColumn column, UInt64 startSlot, UInt64 endSlot);

  /**
   * Lists the data files that hold the slots between startSlot and endSlot (inclusive) of a
   * slot-keyed column, with the slots and size of each, or empty if the database cannot report
   * them. A range reported empty has nothing waiting to be written to it either.
   */
  Optional<List<SlotRangeDataFile>> getSlotRangeDataFiles(
      SlotKeyedColumn column, UInt64 startSlot, UInt64 endSlot);

  /**
   * A data file of a slot-keyed column.
   *
   * @param firstSlot the slot of the smallest key in the file, which may be a deleted key
   * @param lastSlot the slot of the largest key in the file, which may be a deleted key
   * @param sizeBytes the size of the file
   */
  record SlotRangeDataFile(UInt64 firstSlot, UInt64 lastSlot, long sizeBytes) {}

  /** Columns whose keys start with the slot, so a slot range is a contiguous key range. */
  enum SlotKeyedColumn {
    BLOB_SIDECARS,
    NON_CANONICAL_BLOB_SIDECARS,
    DATA_COLUMN_SIDECARS,
    NON_CANONICAL_DATA_COLUMN_SIDECARS,
    DATA_COLUMN_SIDECARS_PROOFS,
    FINALIZED_BLOCKS
  }

  interface CombinedUpdater extends HotUpdater, FinalizedUpdater {}

  /** Opens the hot updater of each transaction. Whoever opens one closes it. */
  @FunctionalInterface
  interface HotUpdaterSource {
    @MustBeClosed
    HotUpdater hotUpdater();
  }

  interface HotUpdater extends AutoCloseable {
    void addHotBlock(BlockAndCheckpoints blockAndCheckpointEpochs);

    default void addHotBlocks(final Map<Bytes32, BlockAndCheckpoints> blocks) {
      blocks.values().forEach(this::addHotBlock);
    }

    void deleteHotBlock(Bytes32 blockRoot);

    void deleteHotBlockOnly(Bytes32 blockRoot);

    void setGenesisTime(UInt64 genesisTime);

    void setAnchor(Checkpoint anchorPoint);

    void setJustifiedCheckpoint(Checkpoint checkpoint);

    void setBestJustifiedCheckpoint(Checkpoint checkpoint);

    void setFinalizedCheckpoint(Checkpoint checkpoint);

    void setLatestCanonicalBlockRoot(Bytes32 canonicalBlockRoot);

    void setCustodyGroupCount(UInt64 custodyGroupCount);

    void setFastConfirmedRoot(Bytes32 fastConfirmedRoot);

    void addBestLightClientUpdate(
        UInt64 period, LightClientUpdate update, Bytes32 signatureBlockRoot);

    void removeBestLightClientUpdate(UInt64 period);

    void addLightClientBootstrap(UInt64 slot, Bytes bootstrap, UInt64 period, Bytes syncCommittee);

    void removeLightClientBootstrap(UInt64 slot);

    void removeLightClientSyncCommittee(UInt64 period);

    void setWeakSubjectivityCheckpoint(Checkpoint checkpoint);

    void clearWeakSubjectivityCheckpoint();

    void setLatestFinalizedState(BeaconState state);

    void addHotState(Bytes32 blockRoot, BeaconState state);

    default void addHotStates(final Map<Bytes32, BeaconState> states) {
      states.forEach(this::addHotState);
    }

    void addVotes(Map<UInt64, VoteTracker> states);

    void addHotStateRoots(Map<Bytes32, SlotAndBlockRoot> stateRootToSlotAndBlockRootMap);

    void pruneHotStateRoots(List<Bytes32> stateRoots);

    void deleteHotState(Bytes32 blockRoot);

    // State diff storage requires a V6 database: the defaults below serve the V4 adapter

    /**
     * Puts the three values of the state diff DAG node of {@code blockRoot}, its metadata, its
     * payload and its reference list, each over its key, together in this one transaction.
     */
    default void putStateDiffNode(
        final Bytes32 blockRoot, final Bytes meta, final Bytes payload, final Bytes refs) {
      throw stateDiffStorageUnsupported();
    }

    /**
     * Deletes the three values of the state diff DAG node of {@code blockRoot}, its metadata, its
     * payload and its reference list, together in this one transaction.
     */
    default void deleteStateDiffNode(final Bytes32 blockRoot) {
      throw stateDiffStorageUnsupported();
    }

    /**
     * Puts the slot index entry {@code stateSlot} → {@code blockRoot}: the state slot of a
     * finalized node, never its block's slot, to the block root of the node. Replaces an entry of
     * that slot.
     */
    default void putStateDiffFinalizedNodeBySlot(final UInt64 stateSlot, final Bytes32 blockRoot) {
      throw stateDiffStorageUnsupported();
    }

    /** Deletes the slot index entry of the state slot {@code stateSlot}, if any. */
    default void deleteStateDiffFinalizedNodeBySlot(final UInt64 stateSlot) {
      throw stateDiffStorageUnsupported();
    }

    /** Puts the marker recording that the state diff DAG is being drained. */
    default void setStateDiffDraining() {
      throw stateDiffStorageUnsupported();
    }

    /** Deletes the marker recording that the state diff DAG is being drained, if set. */
    default void clearStateDiffDraining() {
      throw stateDiffStorageUnsupported();
    }

    default void putStateSupernode(final Bytes32 hash, final Bytes ssz) {
      throw stateDiffStorageUnsupported();
    }

    default void setStateSupernodeRefCount(final Bytes32 hash, final UInt64 refCount) {
      throw stateDiffStorageUnsupported();
    }

    /** Deletes both the supernode SSZ and its reference count. */
    default void deleteStateSupernode(final Bytes32 hash) {
      throw stateDiffStorageUnsupported();
    }

    default void setStateDiffMode(final Bytes marker) {
      throw stateDiffStorageUnsupported();
    }

    /**
     * Deletes the stored latest finalized state. Only state diff storage does: it serves that state
     * from the node of the finalized anchor, while every other state storage needs the stored one
     * to start, which is why the V4 adapter refuses.
     */
    default void deleteLatestFinalizedState() {
      throw stateDiffStorageUnsupported();
    }

    private static UnsupportedOperationException stateDiffStorageUnsupported() {
      return new UnsupportedOperationException("State diff storage requires a V6 database");
    }

    void setFinalizedDepositSnapshot(DepositTreeSnapshot finalizedDepositSnapshot);

    void commit();

    void cancel();

    @Override
    void close();

    void addMinGenesisTimeBlock(final MinGenesisTimeBlockEvent event);

    void addDepositsFromBlockEvent(final DepositsFromBlockEvent event);

    void removeDepositsFromBlockEvent(UInt64 blockNumber);
  }

  interface FinalizedUpdater extends AutoCloseable {

    void addFinalizedBlock(final SignedBeaconBlock block);

    void addFinalizedBlockRaw(UInt64 slot, Bytes32 blockRoot, Bytes blockBytes);

    void addBlindedExecutionPayloadEnvelope(
        Bytes32 blockRoot,
        SignedBlindedExecutionPayloadEnvelope signedBlindedExecutionPayloadEnvelope);

    void addNonCanonicalBlock(final SignedBeaconBlock block);

    void deleteFinalizedBlock(final UInt64 slot, final Bytes32 blockRoot);

    void deleteBlindedExecutionPayloadEnvelope(final Bytes32 blockRoot);

    void deleteNonCanonicalBlockOnly(final Bytes32 blockRoot);

    void addFinalizedState(final Bytes32 blockRoot, final BeaconState state);

    void deleteFinalizedState(final UInt64 slot);

    void addReconstructedFinalizedState(final Bytes32 blockRoot, final BeaconState state);

    void addFinalizedStateRoot(final Bytes32 stateRoot, final UInt64 slot);

    void deleteFinalizedStateRoot(final Bytes32 stateRoot);

    void setOptimisticTransitionBlockSlot(final Optional<UInt64> transitionBlockSlot);

    void addNonCanonicalRootAtSlot(final UInt64 slot, final Set<Bytes32> blockRoots);

    void addBlobSidecar(BlobSidecar blobSidecar);

    void addNonCanonicalBlobSidecar(BlobSidecar blobSidecar);

    void addNonCanonicalBlobSidecarRaw(Bytes blobSidecarBytes, SlotAndBlockRootAndBlobIndex key);

    void removeBlobSidecar(SlotAndBlockRootAndBlobIndex key);

    void removeNonCanonicalBlobSidecar(SlotAndBlockRootAndBlobIndex key);

    void setEarliestBlobSidecarSlot(UInt64 slot);

    void setEarliestBlockSlot(UInt64 slot);

    void setEarliestAvailableDataColumnSlot(UInt64 slot);

    void setLastDataColumnSidecarPrunedSlot(UInt64 slot);

    void setLastDataColumnSidecarArchivedSlot(UInt64 slot);

    void deleteEarliestBlockSlot();

    void setFirstCustodyIncompleteSlot(UInt64 slot);

    void addSidecar(DataColumnSidecar sidecar);

    void addNonCanonicalSidecar(DataColumnSidecar sidecar);

    void removeSidecar(DataColumnSlotAndIdentifier identifier);

    void removeNonCanonicalSidecar(DataColumnSlotAndIdentifier dataColumnSlotAndIdentifier);

    void addDataColumnSidecarsProofs(UInt64 slot, List<List<KZGProof>> kzgProofs);

    void removeDataColumnSidecarsProofs(UInt64 slot);

    void commit();

    void cancel();

    @Override
    void close();
  }
}
