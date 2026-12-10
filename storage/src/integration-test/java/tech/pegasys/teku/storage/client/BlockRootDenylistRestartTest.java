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

package tech.pegasys.teku.storage.client;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.Set;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.util.DataColumnSlotAndIdentifier;
import tech.pegasys.teku.spec.datastructures.util.SlotAndBlockRootAndBlobIndex;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.StoreConfig;

@TestSpecContext(milestone = {SpecMilestone.DENEB, SpecMilestone.GLOAS})
class BlockRootDenylistRestartTest {

  @TestTemplate
  void shouldRemoveDeniedForkFromStorageAndRestartWithoutDenylist(final SpecContext context)
      throws Exception {
    final Spec spec = context.getSpec();
    StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    final ChainBuilder chainBuilder = storageSystem.chainBuilder();
    final ChainUpdater chainUpdater = storageSystem.chainUpdater();
    chainUpdater.initializeGenesis();
    chainUpdater.advanceChain(1);
    final ChainUpdater fork = storageSystem.chainUpdater(chainBuilder.fork());

    // Two forks from the block at slot 1. The denied one starts after the slot the healthy fork
    // later finalizes, so it would be replayed after the finalized anchor if it were left behind.
    final UInt64 finalizedSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final SignedBlockAndState healthyHead = chainUpdater.advanceChainUntil(finalizedSlot.plus(2));
    final SignedBlockAndState denied = fork.advanceChain(finalizedSlot.plus(1));
    final SignedBlockAndState deniedChild = fork.advanceChain(finalizedSlot.plus(2));
    chainUpdater.updateBestBlock(healthyHead);
    assertThat(storageSystem.recentChainData().containsBlock(deniedChild.getRoot())).isTrue();

    // Restart with one fork denied
    storageSystem =
        storageSystem.restarted(
            StoreConfig.builder().blockRootDenylist(Set.of(denied.getRoot())).build());
    assertThat(storageSystem.recentChainData().containsBlock(healthyHead.getRoot())).isTrue();
    assertRemoved(storageSystem, denied.getRoot());
    assertRemoved(storageSystem, deniedChild.getRoot());

    // Finalize the healthy fork past the fork point
    storageSystem.chainUpdater(chainBuilder).finalizeEpoch(1);
    assertThat(storageSystem.recentChainData().getFinalizedEpoch()).isEqualTo(UInt64.ONE);
    assertThatSafeFuture(
            storageSystem.combinedChainDataClient().getBlockByBlockRoot(healthyHead.getRoot()))
        .isCompletedWithNonEmptyOptional();
    assertRemoved(storageSystem, denied.getRoot());
    assertRemoved(storageSystem, deniedChild.getRoot());

    // Restart without the denylist: nothing of the denied fork is left to replay
    storageSystem = storageSystem.restarted(StoreConfig.createDefault());
    assertThat(storageSystem.recentChainData().containsBlock(healthyHead.getRoot())).isTrue();
    assertRemoved(storageSystem, denied.getRoot());
    assertRemoved(storageSystem, deniedChild.getRoot());
    storageSystem.close();
  }

  @TestTemplate
  void shouldRemoveSidecarsOfDeniedBlockWhenNonCanonicalBlocksAreStored(final SpecContext context)
      throws Exception {
    final Spec spec = context.getSpec();
    StorageSystem storageSystem =
        InMemoryStorageSystemBuilder.create()
            .specProvider(spec)
            .storeNonCanonicalBlocks(true)
            .build();
    final ChainUpdater chainUpdater = storageSystem.chainUpdater();
    chainUpdater.initializeGenesis();
    chainUpdater.advanceChain(1);
    final ChainUpdater fork = storageSystem.chainUpdater(storageSystem.chainBuilder().fork());
    final SignedBlockAndState healthyHead = chainUpdater.advanceChain(2);

    final UInt64 deniedSlot = UInt64.valueOf(2);
    final SignedBlockAndState denied =
        fork.advanceChain(deniedSlot, BlockOptions.create().setGenerateRandomBlobs(true));
    assertThat(countSidecars(storageSystem.database(), deniedSlot, denied.getRoot())).isPositive();

    storageSystem =
        storageSystem.restarted(
            StoreConfig.builder().blockRootDenylist(Set.of(denied.getRoot())).build());

    assertThat(storageSystem.recentChainData().containsBlock(healthyHead.getRoot())).isTrue();
    assertRemoved(storageSystem, denied.getRoot());
    // Neither kept nor moved to non-canonical storage, where they would outlive their block
    assertThat(countSidecars(storageSystem.database(), deniedSlot, denied.getRoot())).isZero();
    storageSystem.close();
  }

  /** Counts the blob and data column sidecars of a block, canonical and non-canonical. */
  private long countSidecars(final Database database, final UInt64 slot, final Bytes32 blockRoot) {
    try (Stream<SlotAndBlockRootAndBlobIndex> blobs = database.streamBlobSidecarKeys(slot);
        Stream<SlotAndBlockRootAndBlobIndex> nonCanonicalBlobs =
            database.streamNonCanonicalBlobSidecarKeys(slot);
        Stream<DataColumnSlotAndIdentifier> columns = database.streamDataColumnIdentifiers(slot);
        Stream<DataColumnSlotAndIdentifier> nonCanonicalColumns =
            database.streamNonCanonicalDataColumnIdentifiers(slot)) {
      return Stream.concat(blobs, nonCanonicalBlobs)
              .filter(key -> key.getBlockRoot().equals(blockRoot))
              .count()
          + Stream.concat(columns, nonCanonicalColumns)
              .filter(identifier -> identifier.blockRoot().equals(blockRoot))
              .count();
    }
  }

  private void assertRemoved(final StorageSystem storageSystem, final Bytes32 blockRoot) {
    assertThat(storageSystem.recentChainData().containsBlock(blockRoot)).isFalse();
    // The lookup behind block and header queries by root
    assertThatSafeFuture(storageSystem.combinedChainDataClient().getBlockByBlockRoot(blockRoot))
        .isCompletedWithEmptyOptional();
    assertThat(storageSystem.database().getSignedBlock(blockRoot)).isEmpty();
    assertThat(storageSystem.database().getHotState(blockRoot)).isEmpty();
    assertThat(storageSystem.database().getBlindedExecutionPayloadEnvelope(blockRoot)).isEmpty();
  }
}
