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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/** PQ's beacon_block topic checks the proposer's XMSS signature and the block signature limits. */
class BlockGossipValidatorPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private StorageSystem storageSystem;
  private RecentChainData recentChainData;
  private GossipValidationHelper gossipValidationHelper;
  private BlockGossipValidator blockGossipValidator;

  @BeforeEach
  void setUp() {
    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem.chainUpdater().initializeGenesis(false);
    recentChainData = storageSystem.recentChainData();
    gossipValidationHelper =
        spy(
            new GossipValidationHelper(
                spec,
                storeTimeProvider(recentChainData),
                recentChainData,
                storageSystem.getMetricsSystem()));
    blockGossipValidator =
        new BlockGossipValidator(
            spec,
            gossipValidationHelper,
            mock(ReceivedBlockEventsChannel.class),
            AttesterSlashingRejection.ENABLED);
  }

  @Test
  void acceptsABlockSignedWithItsProposersXmssKey() {
    final SignedBeaconBlock block = nextBlock();
    assertThat(block.isXmssSigned()).isTrue();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
  }

  @Test
  void rejectsABlockSignedWithAnotherKey() {
    final SignedBeaconBlock block = signedByAnotherKey(nextBlock());
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @Test
  void checksTheXmssSignatureOfABlockFromTheFuture() {
    final SignedBeaconBlock block = nextBlock();

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
    assertThat(blockGossipValidator.validate(signedByAnotherKey(block), true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @Test
  void validateProposerSignatureChecksTheXmssSignature() {
    final SignedBeaconBlock block = nextBlock();

    assertThat(blockGossipValidator.validateProposerSignature(block))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(blockGossipValidator.validateProposerSignature(signedByAnotherKey(block)))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @Test
  void rejectsABlockOverTheSignatureLimits() {
    final SignedBeaconBlock block = nextBlock();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
    doReturn(false).when(gossipValidationHelper).hasValidSignatureCounts(any());

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block has too many signatures"));
  }

  @Test
  void rejectsABlockWithoutOneSignaturePerAttester() {
    final SignedBeaconBlock block = nextBlock();
    storageSystem.chainUpdater().setCurrentSlot(block.getSlot());
    doReturn(false).when(gossipValidationHelper).hasOneSignaturePerAttester(any());

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(
            InternalValidationResult.reject(
                "Block has the wrong number of attestation signatures"));
  }

  private SignedBeaconBlock nextBlock() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    return storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
  }

  private SignedBeaconBlock signedByAnotherKey(final SignedBeaconBlock block) {
    final BeaconBlock message = block.getMessage();
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignBlock(
                message,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo());
    final int otherValidator = message.getProposerIndex().intValue() + 1;
    return spec.atSlot(message.getSlot())
        .getSchemaDefinitions()
        .getSignedBeaconBlockSchema()
        .create(message, PqTestKeys.sign(otherValidator, signingRoot));
  }
}
