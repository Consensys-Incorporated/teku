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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.storage.store.UpdatableStore.StoreTransaction;

/**
 * PQ reads an attestation's committees from the attested block's chain, processed to the target
 * epoch, and ignores a target older than the attested block's previous epoch
 * (validate_beacon_attestation_gossip and the spec's gossip_beacon_attestation tests that ship no
 * vectors). Fork choice reads them from the state of the target checkpoint
 * (validate_on_attestation).
 */
class AttestationStateSelectorPqTest {
  private static final UInt64 HEAD_EPOCH = UInt64.valueOf(3);

  private final Spec spec =
      TestSpecFactory.createMinimalPq(
          builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP));
  private final StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(64, spec);
  private final ChainUpdater chainUpdater = storageSystem.chainUpdater();
  private final AttestationStateSelector selector =
      new AttestationStateSelector(spec, storageSystem.recentChainData(), new StubMetricsSystem());
  private SignedBlockAndState head;

  @BeforeEach
  void setUp() {
    chainUpdater.initializeGenesis(false);
    head = chainUpdater.advanceChainUntil(spec.computeStartSlotAtEpoch(HEAD_EPOCH).plus(1));
    chainUpdater.updateBestBlock(head);
  }

  @Test
  void ignoresATargetTwoEpochsBeforeTheAttestedBlock() {
    // gossip_beacon_attestation__ignore_two_epochs_back_within_clock_disparity
    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, HEAD_EPOCH.minus(2))))
        .isCompletedWithEmptyOptional();
  }

  @Test
  void ignoresATargetThreeEpochsBeforeTheAttestedBlock() {
    // gossip_beacon_attestation__ignore_target_older_than_head_state_holds: the epoch window
    // ignores it first; the block's state no longer holds its attesting set either
    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, HEAD_EPOCH.minus(3))))
        .isCompletedWithEmptyOptional();
  }

  @Test
  void ignoresABlockThatBecameUnknown() {
    assertThatSafeFuture(
            selector.getStateToValidate(
                voteFor(Bytes32.fromHexStringLenient("0xb10c"), HEAD_EPOCH)))
        .isCompletedWithEmptyOptional();
  }

  @Test
  void readsThePreviousAndCurrentEpochsFromTheHeadState() {
    // gossip_beacon_attestation__valid_target_one_epoch_before_head_state
    final SignedBlockAndState previousEpochBlock =
        storageSystem
            .chainBuilder()
            .getBlockAndStateAtSlot(spec.computeStartSlotAtEpoch(HEAD_EPOCH).minus(2));
    assertThatSafeFuture(
            selector.getStateToValidate(voteFor(previousEpochBlock, HEAD_EPOCH.minus(1))))
        .isCompletedWithOptionalContaining(head.getState());
    assertThatSafeFuture(selector.getStateToValidate(voteFor(previousEpochBlock, HEAD_EPOCH)))
        .isCompletedWithOptionalContaining(head.getState());
    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, HEAD_EPOCH)))
        .isCompletedWithOptionalContaining(head.getState());
  }

  @Test
  void processesTheHeadStateToALaterTargetEpoch() throws Exception {
    // gossip_beacon_attestation__valid_two_epochs_after_head_state
    final UInt64 targetEpoch = HEAD_EPOCH.plus(2);
    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, targetEpoch)))
        .isCompletedWithOptionalContaining(
            spec.processSlots(head.getState(), spec.computeStartSlotAtEpoch(targetEpoch)));
  }

  @Test
  void readsTheCommitteesOfAnotherBranch() {
    final ChainBuilder otherBranch = storageSystem.chainBuilder().fork();
    final UInt64 targetEpoch = HEAD_EPOCH.plus(2);
    final UInt64 lastSlot = spec.computeStartSlotAtEpoch(targetEpoch).plus(3);
    final SignedBlockAndState newHead = chainUpdater.advanceChainUntil(lastSlot);
    chainUpdater.updateBestBlock(newHead);
    // The other branch has fewer blocks in the epoch whose RANDAO mix decides the committees
    SignedBlockAndState otherHead = null;
    for (UInt64 slot = head.getSlot().plus(3);
        slot.isLessThanOrEqualTo(lastSlot);
        slot = slot.plus(1)) {
      otherHead = otherBranch.generateBlockAtSlot(slot);
      chainUpdater.saveBlock(otherHead);
    }
    final UInt64 slot = spec.computeStartSlotAtEpoch(targetEpoch).plus(2);
    final List<Integer> otherCommittee = firstCommittee(otherHead.getState(), slot);
    assertThat(otherCommittee).isNotEqualTo(firstCommittee(newHead.getState(), slot));

    final BeaconState state =
        safeJoin(selector.getStateToValidate(voteFor(otherHead, targetEpoch))).orElseThrow();

    assertThat(firstCommittee(state, slot)).isEqualTo(otherCommittee);
  }

  @Test
  void readsTheCommitteesOfABlockTheHeadChainBuiltOnBeforeTheyWereFixed() throws Exception {
    final UInt64 targetEpoch = HEAD_EPOCH.plus(2);
    final UInt64 targetSlot = spec.computeStartSlotAtEpoch(targetEpoch);
    // The head chain has blocks after the attested one that change the target epoch's committees
    final SignedBlockAndState newHead = chainUpdater.advanceChainUntil(targetSlot.plus(1));
    chainUpdater.updateBestBlock(newHead);

    final BeaconState expected = spec.processSlots(head.getState(), targetSlot);
    assertThat(firstCommittee(expected, targetSlot))
        .isNotEqualTo(firstCommittee(newHead.getState(), targetSlot));
    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, targetEpoch)))
        .isCompletedWithOptionalContaining(expected);
  }

  @Test
  void doesNotProcessSlotsForABlockOlderThanTheJustifiedOne() {
    final UInt64 targetEpoch = HEAD_EPOCH.plus(3);
    final UInt64 targetSlot = spec.computeStartSlotAtEpoch(targetEpoch);
    chainUpdater.advanceChainUntil(targetSlot);
    final Checkpoint justified =
        new Checkpoint(
            targetEpoch.minus(1), chainUpdater.justifyEpoch(targetEpoch.minus(1)).getRoot());
    final SignedBlockAndState newHead =
        storageSystem.chainBuilder().generateBlockAtSlot(targetSlot.plus(1));
    saveBlockThatJustified(newHead, justified);
    chainUpdater.updateBestBlock(newHead);

    assertThatSafeFuture(selector.getStateToValidate(voteFor(head, targetEpoch)))
        .isCompletedWithEmptyOptional();

    // A block after the justified one still has its state read
    final SignedBlockAndState laterBlock =
        storageSystem.chainBuilder().getBlockAndStateAtSlot(targetSlot.minus(2));
    assertThatSafeFuture(selector.getStateToValidate(voteFor(laterBlock, targetEpoch.plus(1))))
        .isCompletedWithNonEmptyOptional();
  }

  @Test
  void readsTheUpgradeEpochFromTheAttestedChainWhenTheHeadChainHasLaterBlocks() {
    // The upgrade creates its epoch's attesting set, so every block before it matters
    final UInt64 upgradeEpoch = UInt64.valueOf(4);
    final Spec upgradeSpec = TestSpecFactory.createMinimalWithIzarForkEpoch(upgradeEpoch);
    final UInt64 upgradeSlot = upgradeSpec.computeStartSlotAtEpoch(upgradeEpoch);
    final UInt64 attestedSlot = upgradeSlot.minus(2);
    final Bytes32 attestedRoot = Bytes32.fromHexStringLenient("0xa77e");
    final Bytes32 headRoot = Bytes32.fromHexStringLenient("0x4ead");
    final RecentChainData recentChainData = mock(RecentChainData.class);
    final UpdatableStore store = mock(UpdatableStore.class);
    final ChainHead chainHead = mock(ChainHead.class);
    final ReadOnlyForkChoiceStrategy forkChoice = mock(ReadOnlyForkChoiceStrategy.class);
    final BeaconState checkpointState = mock(BeaconState.class);
    final Checkpoint checkpoint = new Checkpoint(upgradeEpoch, attestedRoot);
    when(chainHead.getRoot()).thenReturn(headRoot);
    when(chainHead.getSlot()).thenReturn(upgradeSlot.plus(1));
    when(recentChainData.getChainHead()).thenReturn(Optional.of(chainHead));
    when(recentChainData.getStore()).thenReturn(store);
    when(recentChainData.getForkChoiceStrategy()).thenReturn(Optional.of(forkChoice));
    when(recentChainData.getJustifiedCheckpoint()).thenReturn(Optional.empty());
    when(recentChainData.getSlotForBlockRoot(attestedRoot)).thenReturn(Optional.of(attestedSlot));
    when(forkChoice.getAncestor(headRoot, attestedSlot)).thenReturn(Optional.of(attestedRoot));
    when(forkChoice.getAncestor(headRoot, upgradeSlot.minus(1))).thenReturn(Optional.of(headRoot));
    when(forkChoice.getAncestor(attestedRoot, upgradeSlot)).thenReturn(Optional.of(attestedRoot));
    when(store.getCheckpointStateIfAvailable(checkpoint)).thenReturn(Optional.empty());
    when(recentChainData.retrieveCheckpointState(checkpoint))
        .thenReturn(SafeFuture.completedFuture(Optional.of(checkpointState)));

    final AttestationStateSelector upgradeSelector =
        new AttestationStateSelector(upgradeSpec, recentChainData, new StubMetricsSystem());

    assertThatSafeFuture(upgradeSelector.getStateToValidate(voteFor(attestedRoot, upgradeEpoch)))
        .isCompletedWithOptionalContaining(checkpointState);
  }

  @Test
  void readsTheTargetCheckpointStateOfAnotherBranchLikeForkChoice() throws Exception {
    // fork_choice/get_head/filtered_block_tree: votes on a branch that is not the head
    final ChainBuilder otherBranch = storageSystem.chainBuilder().fork();
    chainUpdater.updateBestBlock(chainUpdater.advanceChain(head.getSlot().plus(1)));
    final SignedBlockAndState otherBlock = otherBranch.generateBlockAtSlot(head.getSlot().plus(2));
    chainUpdater.saveBlock(otherBlock);
    final AttestationData data = voteFor(otherBlock, HEAD_EPOCH.plus(1));

    final BeaconState checkpointState =
        spec.processSlots(otherBlock.getState(), spec.computeStartSlotAtEpoch(HEAD_EPOCH.plus(1)));
    assertThatSafeFuture(selector.getStateForForkChoice(data))
        .isCompletedWithOptionalContaining(checkpointState);
    assertThatSafeFuture(selector.getStateToValidate(data))
        .isCompletedWithOptionalContaining(checkpointState);
  }

  private void saveBlockThatJustified(final SignedBlockAndState block, final Checkpoint justified) {
    final StoreTransaction transaction = storageSystem.recentChainData().startStoreTransaction();
    final Checkpoint finalized = new Checkpoint(UInt64.ZERO, Bytes32.ZERO);
    transaction.putBlockAndState(
        block, new BlockCheckpoints(justified, finalized, justified, finalized));
    assertThatSafeFuture(transaction.commit()).isCompleted();
  }

  private List<Integer> firstCommittee(final BeaconState state, final UInt64 slot) {
    return spec.getBeaconCommittee(state, slot, UInt64.ZERO);
  }

  private AttestationData voteFor(final SignedBlockAndState block, final UInt64 targetEpoch) {
    return voteFor(block.getRoot(), targetEpoch);
  }

  private AttestationData voteFor(final Bytes32 blockRoot, final UInt64 targetEpoch) {
    return new AttestationData(
        spec.computeStartSlotAtEpoch(targetEpoch).plus(2),
        UInt64.ZERO,
        blockRoot,
        new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
        new Checkpoint(targetEpoch, blockRoot));
  }
}
