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
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/**
 * PQ reads an attestation's committees from the head state processed to the target epoch, and
 * ignores a target older than the head state's previous epoch (validate_beacon_attestation_gossip
 * and the spec's gossip_beacon_attestation tests that ship no vectors). Fork choice reads them from
 * the state of the target checkpoint (validate_on_attestation).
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
  void ignoresATargetTwoEpochsBeforeTheHeadState() {
    // gossip_beacon_attestation__ignore_two_epochs_back_within_clock_disparity
    assertThatSafeFuture(selector.getStateToValidate(attestationData(HEAD_EPOCH.minus(2))))
        .isCompletedWithEmptyOptional();
  }

  @Test
  void ignoresATargetThreeEpochsBeforeTheHeadState() {
    // gossip_beacon_attestation__ignore_target_older_than_head_state_holds: the epoch window
    // ignores it first; the head state no longer holds its attesting set either
    assertThatSafeFuture(selector.getStateToValidate(attestationData(HEAD_EPOCH.minus(3))))
        .isCompletedWithEmptyOptional();
  }

  @Test
  void readsThePreviousAndCurrentEpochsFromTheHeadState() {
    assertThatSafeFuture(selector.getStateToValidate(attestationData(HEAD_EPOCH.minus(1))))
        .isCompletedWithOptionalContaining(head.getState());
    assertThatSafeFuture(selector.getStateToValidate(attestationData(HEAD_EPOCH)))
        .isCompletedWithOptionalContaining(head.getState());
  }

  @Test
  void processesTheHeadStateToALaterTargetEpoch() throws Exception {
    // gossip_beacon_attestation__valid_two_epochs_after_head_state
    final UInt64 targetEpoch = HEAD_EPOCH.plus(2);
    assertThatSafeFuture(selector.getStateToValidate(attestationData(targetEpoch)))
        .isCompletedWithOptionalContaining(
            spec.processSlots(head.getState(), spec.computeStartSlotAtEpoch(targetEpoch)));
  }

  @Test
  void forkChoiceReadsTheTargetCheckpointStateOfAnotherBranch() throws Exception {
    // fork_choice/get_head/filtered_block_tree: votes on a branch that is not the head
    final ChainBuilder otherBranch = storageSystem.chainBuilder().fork();
    chainUpdater.updateBestBlock(chainUpdater.advanceChain(head.getSlot().plus(1)));
    final SignedBlockAndState otherBlock = otherBranch.generateBlockAtSlot(head.getSlot().plus(2));
    chainUpdater.saveBlock(otherBlock);
    final UInt64 targetEpoch = HEAD_EPOCH.plus(1);
    final AttestationData data =
        new AttestationData(
            spec.computeStartSlotAtEpoch(targetEpoch),
            UInt64.ZERO,
            otherBlock.getRoot(),
            new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
            new Checkpoint(targetEpoch, otherBlock.getRoot()));

    final BeaconState checkpointState =
        spec.processSlots(otherBlock.getState(), spec.computeStartSlotAtEpoch(targetEpoch));
    assertThatSafeFuture(selector.getStateForForkChoice(data))
        .isCompletedWithOptionalContaining(checkpointState);
    // gossip reads the head state processed to the target epoch, another branch's
    final BeaconState gossipState = safeJoin(selector.getStateToValidate(data)).orElseThrow();
    assertThat(gossipState.getSlot()).isEqualTo(checkpointState.getSlot());
    assertThat(gossipState.hashTreeRoot()).isNotEqualTo(checkpointState.hashTreeRoot());
  }

  /** An attestation voting for a block that is not the head, so no older rule applies. */
  private AttestationData attestationData(final UInt64 targetEpoch) {
    final Bytes32 blockRoot = Bytes32.fromHexStringLenient("0xb10c");
    return new AttestationData(
        spec.computeStartSlotAtEpoch(targetEpoch).plus(2),
        UInt64.ZERO,
        blockRoot,
        new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
        new Checkpoint(targetEpoch, blockRoot));
  }
}
