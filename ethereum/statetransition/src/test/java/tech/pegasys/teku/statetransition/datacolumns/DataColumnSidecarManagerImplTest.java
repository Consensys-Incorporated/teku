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

package tech.pegasys.teku.statetransition.datacolumns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.SAVE_FOR_FUTURE;

import io.libp2p.core.PeerId;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SyncAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.datacolumns.log.gossip.DasGossipLogger;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.DataColumnSidecarGossipValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

class DataColumnSidecarManagerImplTest {
  private static final UInt64 SLOT = UInt64.valueOf(10);
  private static final InternalValidationResult REJECT = InternalValidationResult.reject("bad");

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SignedBeaconBlock block =
      dataStructureUtil.randomSignedBeaconBlockWithCommitments(SLOT, 1);
  private final DataColumnSidecar sidecar = sidecar(SLOT);

  private final DataColumnSidecarGossipValidator validator =
      mock(DataColumnSidecarGossipValidator.class);
  private final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
  private final BlobKzgCommitmentsProvider blobKzgCommitmentsProvider =
      mock(BlobKzgCommitmentsProvider.class);
  private final DasGossipLogger dasGossipLogger = mock(DasGossipLogger.class);
  private final ValidDataColumnSidecarsListener listener =
      mock(ValidDataColumnSidecarsListener.class);
  private PendingDataColumnSidecarPool pendingSidecars = createPool(Long.MAX_VALUE);
  private DataColumnSidecarManagerImpl manager;

  @BeforeEach
  void setUp() {
    when(gossipValidationHelper.getMaxCurrentSlot()).thenReturn(SLOT);
    when(blobKzgCommitmentsProvider.getBlockSlot(any())).thenReturn(Optional.empty());
    whenValidated(SAVE_FOR_FUTURE);
    whenValidatedBeforeImport(SAVE_FOR_FUTURE);
    createManager();
  }

  @Test
  void shouldNotWaitWhenResultIsFinal() {
    whenValidated(ACCEPT);

    assertThat(receive(sidecar)).isCompletedWithValue(ACCEPT);
    verify(validator, never()).validateBeforeBlockImport(any());
    verify(listener).onNewValidSidecar(sidecar, RemoteOrigin.GOSSIP);
  }

  @Test
  void shouldAcceptOnceBlockIsImported() {
    final SafeFuture<InternalValidationResult> result = receive(sidecar);

    whenValidatedBeforeImport(ACCEPT);
    manager.onBlockValidated(block);
    assertThat(result).isNotDone();
    verifyNoInteractions(listener, dasGossipLogger);

    whenValidated(ACCEPT);
    manager.onBlockImported(block, false);
    assertThat(result).isCompletedWithValue(ACCEPT);
    verify(listener).onNewValidSidecar(sidecar, RemoteOrigin.GOSSIP);
    verify(dasGossipLogger).onReceive(sidecar, ACCEPT);
  }

  @Test
  void shouldMakeBlockAvailableBeforeReleasingItsSidecars() {
    final SafeFuture<InternalValidationResult> result = receive(sidecar);
    when(validator.validateBeforeBlockImport(sidecar))
        .thenAnswer(
            __ -> {
              verify(blobKzgCommitmentsProvider).onNewBlock(block);
              return SafeFuture.completedFuture(REJECT);
            });

    manager.onBlockValidated(block);
    assertThat(result).isCompletedWithValue(REJECT);
  }

  @Test
  void shouldRejectBeforeImportWhenSidecarDoesNotMatchBlock() {
    whenValidatedBeforeImport(REJECT);

    assertThat(receive(sidecar)).isCompletedWithValue(REJECT);
    verifyNoInteractions(listener);
  }

  @Test
  void shouldNotMissBlockValidatedWhileAddingSidecar() {
    when(blobKzgCommitmentsProvider.getBlockSlot(block.getRoot())).thenReturn(Optional.of(SLOT));
    when(validator.validateBeforeBlockImport(sidecar))
        .thenReturn(SafeFuture.completedFuture(SAVE_FOR_FUTURE))
        .thenReturn(SafeFuture.completedFuture(REJECT));

    assertThat(receive(sidecar)).isCompletedWithValue(REJECT);
  }

  @Test
  void shouldNotMissBlockImportedWhileAddingSidecar() {
    when(gossipValidationHelper.isBlockAvailable(block.getRoot())).thenReturn(true);
    whenValidatedBeforeImport(ACCEPT);
    when(validator.revalidate(sidecar)).thenReturn(SafeFuture.completedFuture(ACCEPT));

    assertThat(receive(sidecar)).isCompletedWithValue(ACCEPT);
  }

  @Test
  void shouldValidateOneLastTimeWhenExpired() {
    final SafeFuture<InternalValidationResult> result = receive(sidecar);
    whenValidated(REJECT);

    pendingSidecars.onSlot(SLOT.plus(1));
    assertThat(result).isNotDone();
    pendingSidecars.onSlot(SLOT.plus(2));
    assertThat(result).isCompletedWithValue(REJECT);
  }

  @Test
  void shouldNotWaitAgainWhenBlockIsStillMissingAtExpiry() {
    final SafeFuture<InternalValidationResult> result = receive(sidecar);

    pendingSidecars.onSlot(SLOT.plus(2));
    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);
    verify(validator).validate(sidecar);
    verify(validator).revalidate(sidecar);
  }

  @Test
  void shouldIgnoreWhenEvicted() {
    pendingSidecars = createPool(1);
    createManager();

    assertThat(receive(sidecar)).isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    verify(validator, never()).revalidate(any());
  }

  @Test
  void shouldOnlyWaitForBlocksFromPreviousToNextSlot() {
    assertThat(receive(sidecar(SLOT.minus(2)))).isCompletedWithValue(SAVE_FOR_FUTURE);
    assertThat(receive(sidecar(SLOT.minus(1)))).isNotDone();
    assertThat(receive(sidecar(SLOT.plus(1)))).isNotDone();
    assertThat(receive(sidecar(SLOT.plus(2)))).isCompletedWithValue(SAVE_FOR_FUTURE);
  }

  @Test
  void shouldNotWaitForBlockWhenSidecarHasMoreCellsThanMaxBlobsPerBlock() {
    final int maxBlobsPerBlock = spec.getMaxBlobsPerBlockAtSlot(SLOT).orElseThrow();

    assertThat(receive(sidecarWithCells(maxBlobsPerBlock))).isNotDone();
    assertThat(receive(sidecarWithCells(maxBlobsPerBlock + 1)))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }

  @Test
  void shouldIgnoreOversizedSidecarWithoutCheckingItAgainstReceivedBlock() {
    final int maxBlobsPerBlock = spec.getMaxBlobsPerBlockAtSlot(SLOT).orElseThrow();
    whenValidatedBeforeImport(REJECT);

    assertThat(receive(sidecarWithCells(maxBlobsPerBlock + 1)))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    verify(validator, never()).validateBeforeBlockImport(any());
  }

  @Test
  void shouldNotWaitForBlockBeforeGloas() {
    final DataColumnSidecar fuluSidecar =
        new DataStructureUtil(TestSpecFactory.createMinimalFulu()).randomDataColumnSidecar();
    when(gossipValidationHelper.getMaxCurrentSlot()).thenReturn(fuluSidecar.getSlot());

    assertThat(receive(fuluSidecar)).isCompletedWithValue(SAVE_FOR_FUTURE);
    verify(validator, never()).validateBeforeBlockImport(any());
  }

  @Test
  void shouldIgnoreSidecarsOverPeerLimitInsteadOfWaiting() {
    final PeerId peer = PeerId.random();
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();

    assertThat(receiveFrom(peer, sidecarForColumn(0)))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);

    assertThat(receiveFrom(peer, sidecarForColumn(1))).isNotDone();
    assertThat(receiveFrom(PeerId.random(), sidecarForColumn(0))).isNotDone();
  }

  @Test
  void shouldStillValidateSidecarsFromPeerOverLimit() {
    final PeerId peer = PeerId.random();
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();

    final DataColumnSidecar validSidecar = sidecarForColumn(0);
    whenValidated(ACCEPT);
    assertThat(receiveFrom(peer, validSidecar)).isCompletedWithValue(ACCEPT);
    verify(listener).onNewValidSidecar(validSidecar, RemoteOrigin.GOSSIP);

    whenValidated(REJECT);
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isCompletedWithValue(REJECT);
  }

  @Test
  void shouldCountSidecarTowardsPeerLimitUntilItsResultIsFinal() {
    final PeerId peer = PeerId.random();
    final SafeFuture<InternalValidationResult> first = receiveFrom(peer, sidecarForColumn(0));
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();

    // Moves to the verified pool, so it's still waiting
    whenValidatedBeforeImport(ACCEPT);
    manager.onBlockValidated(block);
    assertThat(first).isNotDone();
    assertThat(receiveFrom(peer, sidecarForColumn(0)))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);

    whenValidated(ACCEPT);
    manager.onBlockImported(block, false);
    assertThat(first).isCompletedWithValue(ACCEPT);

    whenValidated(SAVE_FOR_FUTURE);
    assertThat(receiveFrom(peer, sidecarForColumn(0))).isNotDone();
  }

  @Test
  void shouldFreePeerLimitWhenValidationFails() {
    final PeerId peer = PeerId.random();
    when(validator.validateBeforeBlockImport(any())).thenThrow(new IllegalStateException("failed"));
    for (int i = 0; i < 3; i++) {
      assertThat(receiveFrom(peer, sidecarForColumn(0))).isCompletedExceptionally();
    }
  }

  @Test
  void shouldNotLimitSidecarsWithoutSender() {
    for (int i = 0; i < 5; i++) {
      assertThat(receive(sidecarForColumn(0))).isNotDone();
    }
  }

  private PendingDataColumnSidecarPool createPool(final long maxBytesPerPool) {
    final PendingDataColumnSidecarPool pool =
        new PoolFactory(new StubMetricsSystem())
            .createPendingDataColumnSidecarPool(spec, maxBytesPerPool);
    pool.onSlot(SLOT);
    return pool;
  }

  private void createManager() {
    manager =
        new DataColumnSidecarManagerImpl(
            spec,
            validator,
            gossipValidationHelper,
            () -> blobKzgCommitmentsProvider,
            pendingSidecars,
            SyncAsyncRunner.SYNC_RUNNER,
            dasGossipLogger,
            new StubMetricsSystem(),
            StubTimeProvider.withTimeInMillis(0));
    manager.subscribeToValidDataColumnSidecars(listener);
  }

  private SafeFuture<InternalValidationResult> receive(final DataColumnSidecar sidecar) {
    return manager.onDataColumnSidecarGossip(sidecar, Optional.empty(), Optional.empty());
  }

  private SafeFuture<InternalValidationResult> receiveFrom(
      final PeerId peer, final DataColumnSidecar sidecar) {
    return manager.onDataColumnSidecarGossip(sidecar, Optional.empty(), Optional.of(peer));
  }

  private DataColumnSidecar sidecarForColumn(final int column) {
    return dataStructureUtil.new RandomDataColumnSidecarBuilder()
        .slot(SLOT)
        .beaconBlockRoot(block.getRoot())
        .index(UInt64.valueOf(column))
        .build();
  }

  private void whenValidated(final InternalValidationResult result) {
    when(validator.validate(any())).thenReturn(SafeFuture.completedFuture(result));
    when(validator.revalidate(any())).thenReturn(SafeFuture.completedFuture(result));
  }

  private void whenValidatedBeforeImport(final InternalValidationResult result) {
    when(validator.validateBeforeBlockImport(any())).thenReturn(SafeFuture.completedFuture(result));
  }

  private DataColumnSidecar sidecarWithCells(final int cells) {
    return dataStructureUtil.new RandomDataColumnSidecarBuilder()
        .slot(SLOT)
        .beaconBlockRoot(block.getRoot())
        .kzgProofs(dataStructureUtil.randomKZGProofs(cells))
        .build();
  }

  private DataColumnSidecar sidecar(final UInt64 slot) {
    return dataStructureUtil.new RandomDataColumnSidecarBuilder()
        .slot(slot)
        .beaconBlockRoot(block.getRoot())
        .build();
  }
}
