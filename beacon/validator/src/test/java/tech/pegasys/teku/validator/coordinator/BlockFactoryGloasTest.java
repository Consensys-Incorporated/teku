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

package tech.pegasys.teku.validator.coordinator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethereum.performance.trackers.BlockPublishingPerformance;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BlockContainer;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.heze.BeaconBlockBodyHezeImpl;
import tech.pegasys.teku.spec.datastructures.blocks.versions.gloas.BlockContentsGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class BlockFactoryGloasTest extends AbstractBlockFactoryTest {

  private final Spec spec =
      TestSpecFactory.createMinimalGloas(
          builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP));
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void shouldCreateBlock() {
    prepareBlobsBundle(spec, 3);

    final BlockContainer blockContainer =
        assertBlockCreated(1, spec, false, state -> prepareValidPayload(spec, state), false, false)
            .blockContainer();

    assertThat(blockContainer).isInstanceOf(BeaconBlock.class);
    assertThat(blockContainer.getBlock().getBody()).isInstanceOf(BeaconBlockBodyGloas.class);
  }

  @Test
  void shouldCreateBlockContentsWhenIncludePayloadIsTrue() {
    prepareBlobsBundle(spec, 3);

    final BlockContainer blockContainer =
        assertBlockCreated(1, spec, false, state -> prepareValidPayload(spec, state), false, true)
            .blockContainer();

    assertThat(blockContainer).isInstanceOf(BlockContentsGloas.class);
    assertThat(blockContainer.getExecutionPayloadEnvelope()).isPresent();
    assertThat(blockContainer.getBlock().getBody()).isInstanceOf(BeaconBlockBodyGloas.class);
  }

  @Test
  void shouldCreateHezeBlockWithoutEth1DataAndDeposits() {
    final Spec hezeSpec =
        TestSpecFactory.createMinimalHeze(
            builder -> builder.blsSignatureVerifier(BLSSignatureVerifier.NOOP));
    prepareBlobsBundle(hezeSpec, 3);

    try (final LogCaptor logCaptor = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      final BlockContainer blockContainer =
          assertBlockCreated(
                  1, hezeSpec, false, state -> prepareValidPayload(hezeSpec, state), false, false)
              .blockContainer();

      assertThat(blockContainer.getBlock().getBody()).isInstanceOf(BeaconBlockBodyHezeImpl.class);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
    verifyNoInteractions(depositProvider, eth1DataCache);
  }

  @Test
  void shouldCreateFirstHezeProposalWithStoredGloasRequestsAcrossSkippedSlots() {
    final Spec forkSpec =
        TestSpecFactory.createMinimalHeze(
            builder ->
                builder
                    .hezeForkEpoch(UInt64.valueOf(2))
                    .blsSignatureVerifier(BLSSignatureVerifier.NOOP));
    final UInt64 forkSlot = forkSpec.computeStartSlotAtEpoch(UInt64.valueOf(2));
    final ExecutionRequests gloasRequests =
        new DataStructureUtil(TestSpecFactory.createMinimalGloas())
            .randomExecutionRequests(UInt64.ZERO);
    storedParentExecutionRequests = Optional.of(gloasRequests);
    final ExecutionPayloadBidSchema bidSchema =
        SchemaDefinitionsGloas.required(forkSpec.atSlot(UInt64.ZERO).getSchemaDefinitions())
            .getExecutionPayloadBidSchema();
    blockSlotStateModifier =
        state ->
            state.updated(
                s ->
                    MutableBeaconStateGloas.required(s)
                        .setLatestExecutionPayloadBid(
                            bidSchema.create(
                                Bytes32.ZERO,
                                Bytes32.ZERO,
                                BeaconStateGloas.required(s).getLatestBlockHash(),
                                Bytes32.ZERO,
                                Bytes20.ZERO,
                                UInt64.valueOf(30_000_000),
                                BUILDER_INDEX_SELF_BUILD,
                                UInt64.ZERO,
                                UInt64.ZERO,
                                UInt64.ZERO,
                                bidSchema.getBlobKzgCommitmentsSchema().getDefault(),
                                gloasRequests.hashTreeRoot())));
    prepareBlobsBundle(forkSpec, 3);

    try (final LogCaptor logs = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      final BlockContainer proposal =
          assertBlockCreated(
                  forkSlot.plus(3).intValue(),
                  forkSpec,
                  false,
                  state -> prepareValidPayload(forkSpec, state),
                  false,
                  false)
              .blockContainer();
      final ExecutionRequests carried =
          proposal.getBlock().getBody().getOptionalParentExecutionRequests().orElseThrow();
      assertThat(carried.getSchema())
          .isEqualTo(
              SchemaDefinitionsHeze.required(forkSpec.atSlot(forkSlot).getSchemaDefinitions())
                  .getExecutionRequestsSchema());
      assertThat(carried.getDeposits()).isEqualTo(gloasRequests.getDeposits());
      assertThat(carried.getWithdrawals()).isEqualTo(gloasRequests.getWithdrawals());
      assertThat(carried.getConsolidations()).isEqualTo(gloasRequests.getConsolidations());
      assertThat(carried.getBuilderDeposits()).isEqualTo(gloasRequests.getBuilderDeposits());
      assertThat(carried.getBuilderExits()).isEqualTo(gloasRequests.getBuilderExits());
      assertThat(carried.getValidatorPqRegistrations()).isEmpty();
      assertThat(carried.getBuilderPqRegistrations()).isEmpty();
      assertThat(logs.getErrorLogs()).isEmpty();
      verifyNoInteractions(depositProvider, eth1DataCache);
    }
  }

  @Test
  void unblindSignedBlock_shouldPassthroughUnblindedBlock() {
    final SignedBeaconBlock signedBlock = dataStructureUtil.randomSignedBeaconBlock();
    final SignedBeaconBlock unblindedSignedBlock = assertBlockUnblinded(signedBlock, spec);
    assertThat(unblindedSignedBlock).isEqualTo(signedBlock);
  }

  // this theoretically will never happen, but testing throwing the exception
  @Test
  void unblindSignedBlock_shouldFailIfBlockIsBlinded() {
    final SignedBeaconBlock signedBlindedBlock = mock(SignedBeaconBlock.class);
    when(signedBlindedBlock.isBlinded()).thenReturn(true);
    final BlockFactory blockFactory = createBlockFactory(spec);
    assertThatThrownBy(
            () ->
                blockFactory
                    .unblindSignedBlockIfBlinded(
                        signedBlindedBlock, BlockPublishingPerformance.NOOP)
                    .join())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Blocks in ePBS should be all unblinded");
  }

  @Override
  public BlockFactory createBlockFactory(final Spec spec) {
    return new BlockFactoryGloas(
        spec,
        new BlockOperationSelectorFactory(
            spec,
            attestationsPool,
            attesterSlashingPool,
            proposerSlashingPool,
            voluntaryExitPool,
            blsToExecutionChangePool,
            syncCommitteeContributionPool,
            payloadAttestationPool,
            depositProvider,
            eth1DataCache,
            graffitiBuilder,
            forkChoiceNotifier,
            executionLayer,
            executionPayloadBidManager,
            executionPayloadManager,
            metricsSystem,
            timeProvider));
  }
}
