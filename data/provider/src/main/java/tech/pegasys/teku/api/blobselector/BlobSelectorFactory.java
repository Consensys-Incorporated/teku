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

package tech.pegasys.teku.api.blobselector;

import static tech.pegasys.teku.spec.config.SpecConfig.GENESIS_SLOT;

import com.google.common.annotations.VisibleForTesting;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.api.AbstractSelectorFactory;
import tech.pegasys.teku.api.exceptions.BlobsNotAvailableException;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.KZGCommitment;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.Blob;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.deneb.BeaconBlockBodyDeneb;
import tech.pegasys.teku.spec.datastructures.metadata.BlobsAndMetaData;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.spec.logic.versions.deneb.helpers.MiscHelpersDeneb;
import tech.pegasys.teku.storage.client.BlobReconstructionProvider;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;

public class BlobSelectorFactory extends AbstractSelectorFactory<BlobSelector> {
  private final Spec spec;
  private final BlobReconstructionProvider blobReconstructionProvider;
  private final Function<KZGCommitment, Bytes32> commitmentToVersionedHash;

  public BlobSelectorFactory(
      final Spec spec,
      final CombinedChainDataClient client,
      final BlobReconstructionProvider blobReconstructionProvider) {
    super(client);
    this.spec = spec;
    this.blobReconstructionProvider = blobReconstructionProvider;
    this.commitmentToVersionedHash =
        kzgCommitment -> {
          final MiscHelpersDeneb miscHelpersDeneb =
              MiscHelpersDeneb.required(spec.forMilestone(SpecMilestone.DENEB).miscHelpers());
          return miscHelpersDeneb.kzgCommitmentToVersionedHash(kzgCommitment).get();
        };
  }

  @Override
  public BlobSelector blockRootSelector(final Bytes32 blockRoot) {
    return versionedHashes -> {
      return client
          .getBlockByBlockRoot(blockRoot)
          .thenCompose(maybeSignedBlock -> fetchBlobsFromBlock(maybeSignedBlock, versionedHashes));
    };
  }

  @Override
  public BlobSelector headSelector() {
    return versionedHashes ->
        client
            .getChainHead()
            .map(
                chainHead ->
                    chainHead
                        .getBlock()
                        .thenCompose(
                            maybeSignedBlock ->
                                fetchBlobsFromBlock(maybeSignedBlock, versionedHashes)))
            .orElse(SafeFuture.completedFuture(Optional.empty()));
  }

  @Override
  public BlobSelector finalizedSelector() {
    return versionedHashes -> fetchBlobsFromBlock(client.getFinalizedBlock(), versionedHashes);
  }

  @Override
  public BlobSelector genesisSelector() {
    return versionedHashes ->
        client
            .getBlockAtSlotExact(GENESIS_SLOT)
            .thenCompose(
                maybeSignedBlock -> fetchBlobsFromBlock(maybeSignedBlock, versionedHashes));
  }

  @Override
  public BlobSelector slotSelector(final UInt64 slot) {
    return versionedHashes ->
        client
            .getChainHead()
            .map(
                chainHead ->
                    client
                        .getBlockAtSlotExact(slot, chainHead.getRoot())
                        .thenCompose(
                            maybeSignedBlock ->
                                fetchBlobsFromBlock(maybeSignedBlock, versionedHashes)))
            .orElse(SafeFuture.completedFuture(Optional.empty()));
  }

  private SafeFuture<Optional<BlobsAndMetaData>> fetchBlobsFromBlock(
      final Optional<SignedBeaconBlock> maybeSignedBlock, final List<Bytes32> versionedHashes) {
    final Optional<ChainHead> maybeChainHead = client.getChainHead();
    if (maybeSignedBlock.isEmpty() || maybeChainHead.isEmpty()) {
      return SafeFuture.completedFuture(Optional.empty());
    }
    final List<SlotAndBlockRootAndBlobIndex> identifiers =
        toBlobIdentifiers(versionedHashes, maybeSignedBlock);
    final ChainHead chainHead = maybeChainHead.get();
    final BeaconBlock block = maybeSignedBlock.get().getMessage();
    final boolean isCanonical =
        client.isCanonicalBlock(block.getSlot(), block.getRoot(), chainHead.getRoot());
    final boolean isOptimistic =
        chainHead.isOptimistic() || client.isOptimisticBlock(block.getRoot());
    final boolean isFinalized = client.isFinalized(block.getSlot());
    if (identifiers.isEmpty()) {
      return SafeFuture.completedFuture(
          addMetaData(
              Optional.of(List.of()), block.getSlot(), isOptimistic, isCanonical, isFinalized));
    } else {
      // Each blob once and in block order, as toBlobIdentifiers returns them: the blobs returned
      // are counted against these, and the first one found to be missing is the first in the block.
      final List<UInt64> blobIndices =
          identifiers.stream().map(SlotAndBlockRootAndBlobIndex::getBlobIndex).toList();
      final SafeFuture<List<Blob>> blobsFuture;
      if (spec.atSlot(block.getSlot()).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.FULU)) {
        blobsFuture = reconstructBlobs(block, blobIndices, isCanonical);
      } else {
        blobsFuture = getBlobsFromBlobSidecars(block, blobIndices);
      }
      return blobsFuture.thenApply(
          blobs ->
              addMetaData(
                  Optional.of(blobs), block.getSlot(), isOptimistic, isCanonical, isFinalized));
    }
  }

  @VisibleForTesting
  Map<Bytes32, SlotAndBlockRootAndBlobIndex> blockToVersionedHashBlobs(
      final Optional<SignedBeaconBlock> block) {
    final List<SszKZGCommitment> blobKzgCommitments = getBlobKzgCommitments(block);
    return IntStream.range(0, blobKzgCommitments.size())
        .boxed()
        .collect(
            Collectors.toMap(
                index ->
                    commitmentToVersionedHash.apply(
                        blobKzgCommitments.get(index).getKZGCommitment()),
                index -> toBlobIdentifier(block.orElseThrow(), index),
                // A block may repeat a commitment (common on testnets). Keep its first occurrence:
                // blobs are ordered by the first occurrence of their commitment in the block.
                (first, repeated) -> first));
  }

  /**
   * Returns the identifiers of the blobs to serve, in block order. Without versioned hashes this is
   * every blob in the block, repeated commitments included. Otherwise it is one blob per requested
   * versioned hash found in the block, at the first occurrence of its commitment, however many
   * times the hash is requested.
   */
  @VisibleForTesting
  List<SlotAndBlockRootAndBlobIndex> toBlobIdentifiers(
      final List<Bytes32> versionedHashes, final Optional<SignedBeaconBlock> block) {
    if (versionedHashes.isEmpty()) {
      return IntStream.range(0, getBlobKzgCommitments(block).size())
          .mapToObj(index -> toBlobIdentifier(block.orElseThrow(), index))
          .toList();
    }

    final Map<Bytes32, SlotAndBlockRootAndBlobIndex> blockToVersionedHashBlobs =
        blockToVersionedHashBlobs(block);
    return versionedHashes.stream()
        .map(blockToVersionedHashBlobs::get)
        .filter(Objects::nonNull)
        .distinct()
        .sorted(Comparator.comparing(SlotAndBlockRootAndBlobIndex::getBlobIndex))
        .toList();
  }

  private List<SszKZGCommitment> getBlobKzgCommitments(final Optional<SignedBeaconBlock> block) {
    if (block.isEmpty()
        || spec.atSlot(block.get().getSlot()).getMilestone().isLessThan(SpecMilestone.DENEB)) {
      return List.of();
    }
    return BeaconBlockBodyDeneb.required(block.get().getMessage().getBody())
        .getBlobKzgCommitments()
        .asList();
  }

  private static SlotAndBlockRootAndBlobIndex toBlobIdentifier(
      final SignedBeaconBlock block, final int index) {
    return new SlotAndBlockRootAndBlobIndex(
        block.getSlot(), block.getRoot(), UInt64.valueOf(index));
  }

  private Optional<BlobsAndMetaData> addMetaData(
      final Optional<List<Blob>> maybeBlobList,
      final UInt64 blockSlot,
      final boolean executionOptimistic,
      final boolean canonical,
      final boolean finalized) {
    return maybeBlobList.map(
        blobList ->
            new BlobsAndMetaData(
                blobList,
                spec.atSlot(blockSlot).getMilestone(),
                executionOptimistic,
                canonical,
                finalized));
  }

  private SafeFuture<List<Blob>> getBlobsFromBlobSidecars(
      final BeaconBlock block, final List<UInt64> blobIndices) {
    return client
        .getBlobSidecars(block.getSlotAndBlockRoot(), blobIndices)
        .thenCompose(
            blobSidecars -> {
              if (blobSidecars.size() < blobIndices.size()) {
                // attempt retrieving from archive (when enabled)
                return client
                    .getArchivedBlobSidecars(block.getSlotAndBlockRoot(), blobIndices)
                    .thenApply(
                        archivedBlobSidecars ->
                            withArchivedBlobSidecars(blobSidecars, archivedBlobSidecars));
              }
              return SafeFuture.completedFuture(blobSidecars);
            })
        .thenApply(
            blobSidecars -> {
              if (blobSidecars.size() < blobIndices.size()) {
                final List<UInt64> availableIndices =
                    blobSidecars.stream().map(BlobSidecar::getIndex).toList();
                throw blobsNotAvailable(
                    block,
                    blobIndices.stream()
                        .filter(blobIndex -> !availableIndices.contains(blobIndex))
                        .findFirst()
                        .orElseThrow());
              }
              return blobSidecars.stream().map(BlobSidecar::getBlob).toList();
            });
  }

  /** The stored blob sidecars, and the archived ones at the indices that are not stored. */
  private static List<BlobSidecar> withArchivedBlobSidecars(
      final List<BlobSidecar> storedBlobSidecars, final List<BlobSidecar> archivedBlobSidecars) {
    // by index, so the result is in block order and has each index once
    final Map<UInt64, BlobSidecar> blobSidecarsByIndex = new TreeMap<>();
    archivedBlobSidecars.forEach(
        blobSidecar -> blobSidecarsByIndex.put(blobSidecar.getIndex(), blobSidecar));
    storedBlobSidecars.forEach(
        blobSidecar -> blobSidecarsByIndex.put(blobSidecar.getIndex(), blobSidecar));
    return List.copyOf(blobSidecarsByIndex.values());
  }

  private SafeFuture<List<Blob>> reconstructBlobs(
      final BeaconBlock block, final List<UInt64> blobIndices, final boolean isCanonical) {
    return blobReconstructionProvider
        .reconstructBlobs(block.getSlotAndBlockRoot(), blobIndices, isCanonical)
        .thenPeek(
            blobs -> {
              if (blobs.size() < blobIndices.size()) {
                // Reconstruction yields either every blob or none. Should it ever yield only some,
                // they are the first ones in index order, so the first one missing follows them.
                throw blobsNotAvailable(block, blobIndices.get(blobs.size()));
              }
            });
  }

  /**
   * A list with fewer blobs than requested must not be served: blobs carry no index and are matched
   * to their commitments by position, so the client could not tell which ones are missing.
   */
  private BlobsNotAvailableException blobsNotAvailable(
      final BeaconBlock block, final UInt64 firstMissingBlobIndex) {
    final Bytes32 firstMissingVersionedHash =
        commitmentToVersionedHash.apply(
            BeaconBlockBodyDeneb.required(block.getBody())
                .getBlobKzgCommitments()
                .get(firstMissingBlobIndex.intValue())
                .getKZGCommitment());
    return new BlobsNotAvailableException(
        String.format(
            "Blobs not available for block %s, first missing versioned hash: %s",
            block.getRoot().toHexString(), firstMissingVersionedHash.toHexString()));
  }
}
