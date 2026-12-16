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

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.api.exceptions.BadRequestException;
import tech.pegasys.teku.api.exceptions.BlobsNotAvailableException;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.Blob;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.deneb.BeaconBlockBodyDeneb;
import tech.pegasys.teku.spec.datastructures.metadata.BlobsAndMetaData;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.spec.logic.versions.deneb.helpers.MiscHelpersDeneb;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.client.BlobReconstructionProvider;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;

@TestSpecContext(allMilestones = true)
public class BlobSelectorFactoryTest {

  private final CombinedChainDataClient client = mock(CombinedChainDataClient.class);
  private final Spec spec = TestSpecFactory.createMinimalDeneb();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private List<Bytes32> versionedHashes = Collections.emptyList();
  private final List<UInt64> indices = List.of(UInt64.ZERO);
  private final SignedBlockAndState blockAndState =
      dataStructureUtil.randomSignedBlockAndState(100);
  private final SignedBeaconBlock block = blockAndState.getBlock();
  private final List<BlobSidecar> blobSidecars = dataStructureUtil.randomBlobSidecars(1);
  private final List<Blob> blobs = blobSidecars.stream().map(BlobSidecar::getBlob).toList();
  private final BlobReconstructionProvider blobReconstructionProvider =
      mock(BlobReconstructionProvider.class);
  private final BlobSelectorFactory blobSelectorFactory =
      new BlobSelectorFactory(spec, client, blobReconstructionProvider);

  @BeforeEach
  public void setup() {
    final MiscHelpersDeneb miscHelpersDeneb =
        MiscHelpersDeneb.required(spec.forMilestone(SpecMilestone.DENEB).miscHelpers());
    final BeaconBlockBodyDeneb beaconBlockBody =
        BeaconBlockBodyDeneb.required(block.getMessage().getBody());
    this.versionedHashes =
        List.of(
            miscHelpersDeneb
                .kzgCommitmentToVersionedHash(
                    beaconBlockBody.getBlobKzgCommitments().get(0).getKZGCommitment())
                .get());
    when(client.isCanonicalBlock(any(), any(), any())).thenReturn(true);
    when(client.isOptimisticBlock(any())).thenReturn(false);
    when(client.isFinalized(any())).thenReturn(true);
    // nothing is archived, as when archiving is not enabled
    when(client.getArchivedBlobSidecars(any(SlotAndBlockRoot.class), anyList()))
        .thenReturn(SafeFuture.completedFuture(List.of()));
  }

  @Test
  public void headSelector_shouldGetHeadBlobs() throws ExecutionException, InterruptedException {
    when(client.getChainHead()).thenReturn(Optional.of(ChainHead.create(blockAndState)));
    when(client.getBlobSidecars(blockAndState.getSlotAndBlockRoot(), indices))
        .thenReturn(SafeFuture.completedFuture(blobSidecars));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory.headSelector().getBlobs(versionedHashes).get();
    assertThat(result.get().getData()).isEqualTo(blobs);
  }

  @Test
  public void finalizedSelector_shouldGetFinalizedBlobs()
      throws ExecutionException, InterruptedException {
    // chainHead is required for optimistic/canonical checks
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getFinalizedBlock()).thenReturn(Optional.of(block));
    when(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices))
        .thenReturn(SafeFuture.completedFuture(blobSidecars));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory.finalizedSelector().getBlobs(versionedHashes).get();
    assertThat(result.get().getData()).isEqualTo(blobs);
  }

  @Test
  public void genesisSelector_shouldGetGenesisBlobs()
      throws ExecutionException, InterruptedException {
    // chainHead is required for optimistic/canonical checks
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getBlockAtSlotExact(UInt64.ZERO))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
    when(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices))
        .thenReturn(SafeFuture.completedFuture(blobSidecars));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory.genesisSelector().getBlobs(versionedHashes).get();
    assertThat(result.get().getData()).isEqualTo(blobs);
  }

  @Test
  public void blockRootSelector_shouldGetBlobs() throws ExecutionException, InterruptedException {
    // chainHead is required for optimistic/canonical checks
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getBlockByBlockRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
    when(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices))
        .thenReturn(SafeFuture.completedFuture(blobSidecars));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory.blockRootSelector(block.getRoot()).getBlobs(versionedHashes).get();
    assertThat(result.get().getData()).isEqualTo(blobs);
  }

  @Test
  public void slotSelector_shouldGetBlobs() throws ExecutionException, InterruptedException {
    // chainHead is required for optimistic/canonical checks
    final ChainHead chainHead = ChainHead.create(dataStructureUtil.randomBlockAndState(123));
    when(client.getChainHead()).thenReturn(Optional.of(chainHead));
    when(client.getBlockAtSlotExact(block.getSlot(), chainHead.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
    when(client.getBlobSidecars(block.getSlotAndBlockRoot(), indices))
        .thenReturn(SafeFuture.completedFuture(blobSidecars));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory.slotSelector(block.getSlot()).getBlobs(versionedHashes).get();
    assertThat(result.get().getData()).isEqualTo(blobs);
  }

  @Test
  public void createSelectorForBlockId_shouldThrowBadRequestException() {
    assertThrows(
        BadRequestException.class, () -> blobSelectorFactory.createSelectorForBlockId("a"));
  }

  @Test
  public void stateRootSelector_shouldThrowUnsupportedOperationException() {
    assertThrows(
        UnsupportedOperationException.class,
        () -> blobSelectorFactory.stateRootSelector(dataStructureUtil.randomBytes32()));
  }

  @Test
  public void createSelectorForBlockId_shouldThrowBadRequestExceptionOnJustifiedKeyword() {
    assertThrows(
        BadRequestException.class, () -> blobSelectorFactory.createSelectorForBlockId("justified"));
  }

  @Test
  public void justifiedSelector_shouldThrowUnsupportedOperationException() {
    assertThrows(UnsupportedOperationException.class, blobSelectorFactory::justifiedSelector);
  }

  @Test
  public void shouldNotLookForBlobSidecarsWhenNoKzgCommitments()
      throws ExecutionException, InterruptedException {
    // chainHead is required for optimistic/canonical checks
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));

    final SignedBeaconBlock blockWithEmptyCommitments =
        dataStructureUtil.randomSignedBeaconBlockWithEmptyCommitments();
    when(client.getBlockByBlockRoot(blockWithEmptyCommitments.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockWithEmptyCommitments)));

    final Optional<BlobsAndMetaData> result =
        blobSelectorFactory
            .blockRootSelector(blockWithEmptyCommitments.getRoot())
            .getBlobs(versionedHashes)
            .get();
    verify(client, never()).getBlobSidecars(any(SlotAndBlockRoot.class), anyList());
    assertThat(result).isPresent();
    assertThat(result.get().getData()).isEmpty();
  }

  @TestTemplate
  public void shouldLookForBlobSidecarsOnlyAfterDeneb(
      final TestSpecInvocationContextProvider.SpecContext ctx)
      throws ExecutionException, InterruptedException {
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(ctx.getSpec(), client, blobReconstructionProvider);
    // chainHead is required for optimistic/canonical checks
    final ChainHead chainHead = ChainHead.create(dataStructureUtil.randomBlockAndState(123));
    when(client.getChainHead()).thenReturn(Optional.of(chainHead));

    when(client.getBlockAtSlotExact(block.getSlot(), chainHead.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
    when(client.getBlobSidecars(any(SlotAndBlockRoot.class), anyList()))
        .thenReturn(SafeFuture.completedFuture(List.of(dataStructureUtil.randomBlobSidecar())));
    when(blobReconstructionProvider.reconstructBlobs(any(), anyList(), anyBoolean()))
        .thenReturn(SafeFuture.completedFuture(blobs));
    blobSelectorFactory.slotSelector(block.getSlot()).getBlobs(versionedHashes).get();
    if (ctx.getSpec().isMilestoneSupported(SpecMilestone.FULU)) {
      verify(blobReconstructionProvider)
          .reconstructBlobs(any(SlotAndBlockRoot.class), anyList(), anyBoolean());
      verify(client, never()).getBlobSidecars(any(SlotAndBlockRoot.class), anyList());
    } else if (ctx.getSpec().isMilestoneSupported(SpecMilestone.DENEB)) {
      verify(client).getBlobSidecars(any(SlotAndBlockRoot.class), anyList());
    } else {
      verify(client, never()).getBlobSidecars(any(SlotAndBlockRoot.class), anyList());
    }
  }

  @Test
  public void shouldFailWhenBlobSidecarInTheMiddleIsMissing() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(2)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 1).toHexString());
  }

  @Test
  public void shouldFailWhenAllBlobSidecarsAreMissing() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of());

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 0).toHexString());
  }

  @Test
  public void shouldFailWhenBlobSidecarOfRequestedVersionedHashIsMissing() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(1)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 0), versionedHash(blockWithBlobs, 2)));

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 2).toHexString());
  }

  @Test
  public void shouldGetRequestedBlobsWhenOnlyOtherBlobSidecarsAreMissing() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(2)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 0), versionedHash(blockWithBlobs, 2)));

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactly(allBlobSidecars.get(0).getBlob(), allBlobSidecars.get(2).getBlob());
  }

  @Test
  public void shouldGetEmptyListWhenVersionedHashesMatchNoCommitment() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    mockBlockByRoot(blockWithBlobs);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(dataStructureUtil.randomBytes32()));

    assertThat(safeJoin(result).orElseThrow().getData()).isEmpty();
    verify(client, never()).getBlobSidecars(any(SlotAndBlockRoot.class), anyList());
  }

  @Test
  public void shouldFailWhenBlobsCannotBeReconstructed() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();
    final SignedBeaconBlock blockWithBlobs =
        new DataStructureUtil(fuluSpec).randomSignedBeaconBlockWithCommitments(3);
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(fuluSpec, client, blobReconstructionProvider);
    mockBlockByRoot(blockWithBlobs);
    // the provider returns no blobs when it cannot reconstruct them
    when(blobReconstructionProvider.reconstructBlobs(
            eq(blockWithBlobs.getSlotAndBlockRoot()), anyList(), anyBoolean()))
        .thenReturn(SafeFuture.completedFuture(List.of()));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 1), versionedHash(blockWithBlobs, 2)));

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 1).toHexString());
  }

  @Test
  public void shouldFailWhenOnlySomeBlobsAreReconstructed() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil fuluDataStructureUtil = new DataStructureUtil(fuluSpec);
    final SignedBeaconBlock blockWithBlobs =
        fuluDataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(fuluSpec, client, blobReconstructionProvider);
    mockBlockByRoot(blockWithBlobs);
    // not expected from the real provider, which reconstructs every blob or none; if it happened,
    // this would be the blob at index 0, as blobs are reconstructed in index order
    when(blobReconstructionProvider.reconstructBlobs(
            eq(blockWithBlobs.getSlotAndBlockRoot()), anyList(), anyBoolean()))
        .thenReturn(
            SafeFuture.completedFuture(
                fuluDataStructureUtil.randomBlobs(1, blockWithBlobs.getSlot())));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 1).toHexString());
  }

  @Test
  public void shouldGetBlobOnceWhenVersionedHashIsRepeated() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, allBlobSidecars);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 1), versionedHash(blockWithBlobs, 1)));

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactly(allBlobSidecars.get(1).getBlob());
  }

  @Test
  public void shouldGetReconstructedBlobOnceWhenVersionedHashIsRepeated() {
    final Spec fuluSpec = TestSpecFactory.createMinimalFulu();
    final DataStructureUtil fuluDataStructureUtil = new DataStructureUtil(fuluSpec);
    final SignedBeaconBlock blockWithBlobs =
        fuluDataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<Blob> allBlobs = fuluDataStructureUtil.randomBlobs(3, blockWithBlobs.getSlot());
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(fuluSpec, client, blobReconstructionProvider);
    mockBlockByRoot(blockWithBlobs);
    mockReconstructedBlobs(blockWithBlobs, allBlobs);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 1), versionedHash(blockWithBlobs, 1)));

    assertThat(safeJoin(result).orElseThrow().getData()).containsExactly(allBlobs.get(1));
  }

  @Test
  public void shouldGetRequestedBlobsFromArchiveWhenBlobSidecarsAreNoLongerStored() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of());
    mockArchivedBlobSidecars(blockWithBlobs, allBlobSidecars);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory
            .blockRootSelector(blockWithBlobs.getRoot())
            .getBlobs(List.of(versionedHash(blockWithBlobs, 0), versionedHash(blockWithBlobs, 2)));

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactly(allBlobSidecars.get(0).getBlob(), allBlobSidecars.get(2).getBlob());
  }

  @Test
  public void shouldGetBlobsFromArchiveWhenOnlySomeBlobSidecarsAreStored() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0)));
    mockArchivedBlobSidecars(blockWithBlobs, allBlobSidecars);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactlyElementsOf(allBlobSidecars.stream().map(BlobSidecar::getBlob).toList());
  }

  @Test
  public void shouldGetBlobsInBlockOrderWhenStoredAndArchivedBlobSidecarsCompleteEachOther() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(2)));
    mockArchivedBlobSidecars(
        blockWithBlobs, List.of(allBlobSidecars.get(1), allBlobSidecars.get(0)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactlyElementsOf(allBlobSidecars.stream().map(BlobSidecar::getBlob).toList());
  }

  @Test
  public void shouldFailWhenStoredAndArchivedBlobSidecarsTogetherAreNotAllOfThem() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(4);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(3)));
    mockArchivedBlobSidecars(
        blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(1)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 2).toHexString());
  }

  @Test
  public void shouldFailWhenArchiveDoesNotHaveAllBlobSidecarsEither() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, List.of());
    mockArchivedBlobSidecars(
        blockWithBlobs, List.of(allBlobSidecars.get(0), allBlobSidecars.get(2)));

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThatSafeFuture(result)
        .isCompletedExceptionallyWith(BlobsNotAvailableException.class)
        .hasMessageContaining(versionedHash(blockWithBlobs, 1).toHexString());
  }

  @Test
  public void shouldNotLookInArchiveWhenAllRequestedBlobSidecarsAreStored() {
    final SignedBeaconBlock blockWithBlobs =
        dataStructureUtil.randomSignedBeaconBlockWithCommitments(3);
    final List<BlobSidecar> allBlobSidecars =
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithBlobs);
    mockBlockByRoot(blockWithBlobs);
    mockStoredBlobSidecars(blockWithBlobs, allBlobSidecars);

    final SafeFuture<Optional<BlobsAndMetaData>> result =
        blobSelectorFactory.blockRootSelector(blockWithBlobs.getRoot()).getBlobs(List.of());

    assertThat(safeJoin(result).orElseThrow().getData())
        .containsExactlyElementsOf(allBlobSidecars.stream().map(BlobSidecar::getBlob).toList());
    verify(client, never()).getArchivedBlobSidecars(any(SlotAndBlockRoot.class), anyList());
  }

  private void mockBlockByRoot(final SignedBeaconBlock block) {
    // chainHead is required for optimistic/canonical checks
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getBlockByBlockRoot(block.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(block)));
  }

  /** Answers like the real client: the stored blob sidecars of the block at the given indices. */
  private void mockStoredBlobSidecars(
      final SignedBeaconBlock block, final List<BlobSidecar> storedBlobSidecars) {
    when(client.getBlobSidecars(eq(block.getSlotAndBlockRoot()), anyList()))
        .thenAnswer(
            invocation -> {
              final List<UInt64> requestedIndices = invocation.getArgument(1);
              return SafeFuture.completedFuture(
                  storedBlobSidecars.stream()
                      .filter(blobSidecar -> requestedIndices.contains(blobSidecar.getIndex()))
                      .toList());
            });
  }

  /** Answers like the real client: the archived blob sidecars of the block at the given indices. */
  private void mockArchivedBlobSidecars(
      final SignedBeaconBlock block, final List<BlobSidecar> archivedBlobSidecars) {
    when(client.getArchivedBlobSidecars(eq(block.getSlotAndBlockRoot()), anyList()))
        .thenAnswer(
            invocation -> {
              final List<UInt64> requestedIndices = invocation.getArgument(1);
              return SafeFuture.completedFuture(
                  archivedBlobSidecars.stream()
                      .filter(blobSidecar -> requestedIndices.contains(blobSidecar.getIndex()))
                      .toList());
            });
  }

  /** Answers like the real provider: the blobs of the block at the given indices, each once. */
  private void mockReconstructedBlobs(final SignedBeaconBlock block, final List<Blob> allBlobs) {
    when(blobReconstructionProvider.reconstructBlobs(
            eq(block.getSlotAndBlockRoot()), anyList(), anyBoolean()))
        .thenAnswer(
            invocation -> {
              final List<UInt64> requestedIndices = invocation.getArgument(1);
              return SafeFuture.completedFuture(
                  IntStream.range(0, allBlobs.size())
                      .filter(index -> requestedIndices.contains(UInt64.valueOf(index)))
                      .mapToObj(allBlobs::get)
                      .toList());
            });
  }

  private Bytes32 versionedHash(final SignedBeaconBlock block, final int blobIndex) {
    return MiscHelpersDeneb.required(spec.forMilestone(SpecMilestone.DENEB).miscHelpers())
        .kzgCommitmentToVersionedHash(
            BeaconBlockBodyDeneb.required(block.getMessage().getBody())
                .getBlobKzgCommitments()
                .get(blobIndex)
                .getKZGCommitment())
        .get();
  }

  @TestTemplate
  public void blockToVersionedHashBlobs_AllMilestones(
      final TestSpecInvocationContextProvider.SpecContext ctx) {

    final DataStructureUtil dataStructureUtil1 = new DataStructureUtil(ctx.getSpec());
    final SignedBeaconBlock signedBeaconBlock = dataStructureUtil1.randomSignedBeaconBlock();
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(ctx.getSpec(), client, blobReconstructionProvider);
    final Map<Bytes32, SlotAndBlockRootAndBlobIndex> blockToVersionedHashBlobs =
        blobSelectorFactory.blockToVersionedHashBlobs(Optional.of(signedBeaconBlock));
    if (ctx.getSpec().isMilestoneSupported(SpecMilestone.DENEB)) {
      assertThat(blockToVersionedHashBlobs.values())
          .containsExactlyInAnyOrderElementsOf(
              IntStream.range(
                      0,
                      signedBeaconBlock
                          .getMessage()
                          .getBody()
                          .getOptionalBlobKzgCommitments()
                          .map(SszList::size)
                          .orElse(0))
                  .mapToObj(
                      index ->
                          new SlotAndBlockRootAndBlobIndex(
                              signedBeaconBlock.getSlot(),
                              signedBeaconBlock.getRoot(),
                              UInt64.valueOf(index)))
                  .collect(Collectors.toSet()));
    } else {
      assertThat(blockToVersionedHashBlobs).isEmpty();
    }
  }

  @Test
  public void blockToVersionedHashBlobs_NoBlock() {
    final Map<Bytes32, SlotAndBlockRootAndBlobIndex> blockToVersionedHashBlobs =
        blobSelectorFactory.blockToVersionedHashBlobs(Optional.empty());
    assertThat(blockToVersionedHashBlobs).isEmpty();
  }

  @TestTemplate
  public void toBlobIdentifiers_EmptyVersionedHashesAllMilestones(
      final TestSpecInvocationContextProvider.SpecContext ctx) {

    final DataStructureUtil dataStructureUtil1 = new DataStructureUtil(ctx.getSpec());
    final SignedBeaconBlock signedBeaconBlock = dataStructureUtil1.randomSignedBeaconBlock();
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(ctx.getSpec(), client, blobReconstructionProvider);
    final List<SlotAndBlockRootAndBlobIndex> blobIdentifiers =
        blobSelectorFactory.toBlobIdentifiers(List.of(), Optional.of(signedBeaconBlock));
    if (ctx.getSpec().isMilestoneSupported(SpecMilestone.DENEB)) {
      assertThat(blobIdentifiers)
          .containsExactlyElementsOf(
              IntStream.range(
                      0,
                      signedBeaconBlock
                          .getMessage()
                          .getBody()
                          .getOptionalBlobKzgCommitments()
                          .map(SszList::size)
                          .orElse(0))
                  .mapToObj(
                      index ->
                          new SlotAndBlockRootAndBlobIndex(
                              signedBeaconBlock.getSlot(),
                              signedBeaconBlock.getRoot(),
                              UInt64.valueOf(index)))
                  .toList());
    } else {
      assertThat(blobIdentifiers).isEmpty();
    }
  }

  @TestTemplate
  public void toBlobIdentifiers_VersionedHashFilterAllMilestones(
      final TestSpecInvocationContextProvider.SpecContext ctx) {
    assumeThat(ctx.getSpec().isMilestoneSupported(SpecMilestone.DENEB)).isTrue();

    final DataStructureUtil dataStructureUtil1 = new DataStructureUtil(ctx.getSpec());
    final SignedBeaconBlock signedBeaconBlock = dataStructureUtil1.randomSignedBeaconBlock();
    final BlobSelectorFactory blobSelectorFactory =
        new BlobSelectorFactory(ctx.getSpec(), client, blobReconstructionProvider);
    final Map<Bytes32, SlotAndBlockRootAndBlobIndex> blockToVersionedHashBlobs =
        blobSelectorFactory.blockToVersionedHashBlobs(Optional.of(signedBeaconBlock));
    final Map.Entry<Bytes32, SlotAndBlockRootAndBlobIndex> first =
        blockToVersionedHashBlobs.entrySet().stream().findFirst().get();
    final List<SlotAndBlockRootAndBlobIndex> blobIdentifiers =
        blobSelectorFactory.toBlobIdentifiers(
            List.of(first.getKey()), Optional.of(signedBeaconBlock));

    assertThat(blobIdentifiers).containsExactly(first.getValue());
  }

  @Test
  public void blockToVersionedHashBlobs_shouldMapRepeatedCommitmentToFirstOccurrence() {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);

    assertThat(
            blobSelectorFactory.blockToVersionedHashBlobs(Optional.of(blockWithRepeatedCommitment)))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                versionedHash(commitmentA), blobIdentifier(blockWithRepeatedCommitment, 0),
                versionedHash(commitmentB), blobIdentifier(blockWithRepeatedCommitment, 1)));
  }

  @Test
  public void toBlobIdentifiers_shouldReturnAllBlobsIncludingRepeatedCommitments() {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);

    assertThat(
            blobSelectorFactory.toBlobIdentifiers(
                List.of(), Optional.of(blockWithRepeatedCommitment)))
        .containsExactly(
            blobIdentifier(blockWithRepeatedCommitment, 0),
            blobIdentifier(blockWithRepeatedCommitment, 1),
            blobIdentifier(blockWithRepeatedCommitment, 2));
  }

  @Test
  public void toBlobIdentifiers_shouldOrderByFirstOccurrenceOfRepeatedCommitment() {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);
    final List<SlotAndBlockRootAndBlobIndex> expected =
        List.of(
            blobIdentifier(blockWithRepeatedCommitment, 0),
            blobIdentifier(blockWithRepeatedCommitment, 1));

    assertThat(
            blobSelectorFactory.toBlobIdentifiers(
                List.of(versionedHash(commitmentA), versionedHash(commitmentB)),
                Optional.of(blockWithRepeatedCommitment)))
        .containsExactlyElementsOf(expected);
    assertThat(
            blobSelectorFactory.toBlobIdentifiers(
                List.of(versionedHash(commitmentB), versionedHash(commitmentA)),
                Optional.of(blockWithRepeatedCommitment)))
        .containsExactlyElementsOf(expected);
  }

  @Test
  public void toBlobIdentifiers_shouldSkipVersionedHashesNotInBlock() {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);

    assertThat(
            blobSelectorFactory.toBlobIdentifiers(
                List.of(dataStructureUtil.randomBytes32(), versionedHash(commitmentB)),
                Optional.of(blockWithRepeatedCommitment)))
        .containsExactly(blobIdentifier(blockWithRepeatedCommitment, 1));
  }

  @Test
  public void toBlobIdentifiers_shouldReturnOneBlobForVersionedHashRequestedTwice() {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);

    assertThat(
            blobSelectorFactory.toBlobIdentifiers(
                List.of(
                    versionedHash(commitmentB),
                    versionedHash(commitmentA),
                    versionedHash(commitmentB)),
                Optional.of(blockWithRepeatedCommitment)))
        .containsExactly(
            blobIdentifier(blockWithRepeatedCommitment, 0),
            blobIdentifier(blockWithRepeatedCommitment, 1));
  }

  @Test
  public void blockRootSelector_shouldRequestAllIndicesWhenBlockRepeatsCommitment()
      throws ExecutionException, InterruptedException {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getBlockByBlockRoot(blockWithRepeatedCommitment.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockWithRepeatedCommitment)));
    mockStoredBlobSidecars(
        blockWithRepeatedCommitment,
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithRepeatedCommitment));

    blobSelectorFactory
        .blockRootSelector(blockWithRepeatedCommitment.getRoot())
        .getBlobs(List.of())
        .get();

    verify(client)
        .getBlobSidecars(
            blockWithRepeatedCommitment.getSlotAndBlockRoot(),
            List.of(UInt64.ZERO, UInt64.ONE, UInt64.valueOf(2)));
  }

  @Test
  public void blockRootSelector_shouldRequestFirstOccurrenceOfRepeatedCommitment()
      throws ExecutionException, InterruptedException {
    final SszKZGCommitment commitmentA = dataStructureUtil.randomSszKZGCommitment();
    final SszKZGCommitment commitmentB = dataStructureUtil.randomSszKZGCommitment();
    final SignedBeaconBlock blockWithRepeatedCommitment =
        blockWithCommitments(commitmentA, commitmentB, commitmentA);
    when(client.getChainHead())
        .thenReturn(Optional.of(ChainHead.create(dataStructureUtil.randomBlockAndState(123))));
    when(client.getBlockByBlockRoot(blockWithRepeatedCommitment.getRoot()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(blockWithRepeatedCommitment)));
    mockStoredBlobSidecars(
        blockWithRepeatedCommitment,
        dataStructureUtil.randomBlobSidecarsForBlock(blockWithRepeatedCommitment));

    blobSelectorFactory
        .blockRootSelector(blockWithRepeatedCommitment.getRoot())
        .getBlobs(List.of(versionedHash(commitmentA), versionedHash(commitmentB)))
        .get();

    verify(client)
        .getBlobSidecars(
            blockWithRepeatedCommitment.getSlotAndBlockRoot(), List.of(UInt64.ZERO, UInt64.ONE));
  }

  private SignedBeaconBlock blockWithCommitments(final SszKZGCommitment... commitments) {
    return dataStructureUtil.randomSignedBeaconBlockWithCommitments(
        dataStructureUtil.getBlobKzgCommitmentsSchema().of(commitments));
  }

  private Bytes32 versionedHash(final SszKZGCommitment commitment) {
    return MiscHelpersDeneb.required(spec.forMilestone(SpecMilestone.DENEB).miscHelpers())
        .kzgCommitmentToVersionedHash(commitment.getKZGCommitment())
        .get();
  }

  private static SlotAndBlockRootAndBlobIndex blobIdentifier(
      final SignedBeaconBlock block, final int index) {
    return new SlotAndBlockRootAndBlobIndex(
        block.getSlot(), block.getRoot(), UInt64.valueOf(index));
  }
}
