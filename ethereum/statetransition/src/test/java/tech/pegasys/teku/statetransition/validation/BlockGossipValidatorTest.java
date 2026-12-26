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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.spec.config.Constants.VALID_BLOCK_SET_SIZE;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.bls.BLS;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.bls.BLSTestUtil;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyBuilderGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.common.statetransition.blockvalidator.BatchSignatureVerifier;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.block.FutureBlockPool;
import tech.pegasys.teku.statetransition.block.ReceivedBlockEventsChannel;
import tech.pegasys.teku.statetransition.validation.BlockGossipValidator.EquivocationCheckResult;
import tech.pegasys.teku.statetransition.validation.ValidationResultCode.ValidationResultSubCode;
import tech.pegasys.teku.storage.client.ChainUpdater;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

@TestSpecContext(
    milestone = {
      SpecMilestone.ALTAIR,
      SpecMilestone.BELLATRIX,
      SpecMilestone.DENEB,
      SpecMilestone.ELECTRA,
      SpecMilestone.FULU,
      SpecMilestone.GLOAS
    },
    signatureVerifierNoop = true)
public class BlockGossipValidatorTest {
  private Spec spec;
  private RecentChainData recentChainData;
  private StorageSystem storageSystem;
  private final ReceivedBlockEventsChannel receivedBlockEventsChannelPublisher =
      mock(ReceivedBlockEventsChannel.class);

  private BlockGossipValidator blockGossipValidator;

  @BeforeEach
  void setUp(final SpecContext specContext) {
    setUpChain(specContext.getSpec());
  }

  private void useSpecDisablingAttesterSlashings(final SpecMilestone milestone) {
    setUpChain(
        TestSpecFactory.create(
            milestone,
            Eth2Network.MINIMAL,
            builder ->
                builder
                    .blsSignatureVerifier(BLSSignatureVerifier.NOOP)
                    .batchSignatureVerifierSupplier(() -> BatchSignatureVerifier.NOOP),
            Map.of("ATTESTER_SLASHINGS_DISABLED_EPOCH", "0")));
  }

  private void setUpChain(final Spec chainSpec) {
    spec = chainSpec;
    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem.chainUpdater().initializeGenesis(false);
    recentChainData = storageSystem.recentChainData();
    blockGossipValidator = createValidator(storageSystem);
  }

  @TestTemplate
  void shouldReturnValidForValidBlock() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState signedBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock block = signedBlockAndState.getBlock();
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    assertResultIsAccept(block, blockGossipValidator.validate(block, true));
  }

  @TestTemplate
  void shouldRejectBlockWithAttesterSlashingFromDisabledEpoch(final SpecContext specContext) {
    specContext.assumeFuluActive();
    useSpecDisablingAttesterSlashings(specContext.getSpecMilestone());
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    // Gossip validation does not run the state transition, so any attester slashing will do
    final SignedBeaconBlock block =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .addAttesterSlashing(
                        specContext.getDataStructureUtil().randomAttesterSlashingAtSlot(nextSlot)))
            .getBlock();
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(
            InternalValidationResult.reject(AttesterSlashingRejection.BLOCK_REJECTED));
    verify(receivedBlockEventsChannelPublisher, never()).onBlockValidated(block);
    final BlockGossipValidator nonRejectingValidator =
        createValidator(storageSystem, AttesterSlashingRejection.DISABLED);
    assertResultIsAccept(block, nonRejectingValidator.validate(block, true));
  }

  @TestTemplate
  void shouldAcceptBlockWithAttesterSlashingWhenDisabledEpochIsNotConfigured(
      final SpecContext specContext) {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .addAttesterSlashing(
                        specContext.getDataStructureUtil().randomAttesterSlashingAtSlot(nextSlot)))
            .getBlock();
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    assertResultIsAccept(block, blockGossipValidator.validate(block, true));
  }

  @TestTemplate
  void shouldRejectBlockWithAttesterSlashingBeforeFutureSlotAndParentChecks(
      final SpecContext specContext) {
    specContext.assumeFuluActive();
    useSpecDisablingAttesterSlashings(specContext.getSpecMilestone());
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .addAttesterSlashing(
                        specContext.getDataStructureUtil().randomAttesterSlashingAtSlot(nextSlot)))
            .getBlock();
    final SignedBeaconBlock blockWithUnknownParent =
        SignedBeaconBlock.create(
            spec, createBlockWithUnknownParent(block, Optional.empty()), block.getSignature());
    final InternalValidationResult expectedResult =
        InternalValidationResult.reject(AttesterSlashingRejection.BLOCK_REJECTED);

    // the current slot has not advanced, so the block is from the future
    assertThat(blockGossipValidator.validate(block, true)).isCompletedWithValue(expectedResult);

    storageSystem.chainUpdater().setCurrentSlot(nextSlot);
    assertThat(blockGossipValidator.validate(blockWithUnknownParent, true))
        .isCompletedWithValue(expectedResult);
  }

  @TestTemplate
  void shouldIgnoreAlreadyImportedBlock() {
    final SignedBeaconBlock block = storageSystem.chainUpdater().advanceChain().getBlock();

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }

  @TestTemplate
  void shouldIgnoreAlreadySeenBlocks() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState signedBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock block = signedBlockAndState.getBlock();
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    assertResultIsAccept(block, blockGossipValidator.validate(block, true));

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }

  @TestTemplate
  void shouldReturnSavedForFutureForBlockFromFuture() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldAcceptFutureBlockWhenLiveClockAdvancesWhileStoreTimeIsStale() {
    final UInt64 storeTimeMillis = recentChainData.getStore().getTimeInMillis();
    final UInt64 nextSlot = recentChainData.getHeadSlot().increment();
    final SignedBeaconBlock block =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final UInt64 earliestAllowedTimeMillis =
        spec.computeTimeMillisAtSlot(nextSlot, recentChainData.getGenesisTimeMillis())
            .minus(spec.getNetworkingConfig().getMaximumGossipClockDisparity());
    final StubTimeProvider timeProvider =
        StubTimeProvider.withTimeInMillis(earliestAllowedTimeMillis.decrement());
    final BlockGossipValidator validator =
        createValidator(
            spec,
            new GossipValidationHelper(
                spec, timeProvider, recentChainData, storageSystem.getMetricsSystem()));

    assertThat(validator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);

    timeProvider.advanceTimeByMillis(1);
    assertResultIsAccept(block, validator.validate(block, true));
    assertThat(recentChainData.getStore().getTimeInMillis()).isEqualTo(storeTimeMillis);
  }

  @TestTemplate
  void shouldIgnoreBlockBeyondFutureSlotToleranceBeforeComputingItsRoot() {
    final UInt64 farFutureSlot =
        recentChainData
            .getCurrentSlot()
            .orElseThrow()
            .plus(FutureBlockPool.FUTURE_SLOT_TOLERANCE)
            .plus(1);
    final SignedBeaconBlock block = mock(SignedBeaconBlock.class);
    when(block.getSlot()).thenReturn(farFutureSlot);

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.IGNORE);
    verify(block, never()).getRoot();
    verify(block, never()).getMessage();
  }

  @TestTemplate
  void shouldSaveForFutureBlockAtFutureSlotTolerance() {
    final UInt64 futureSlot =
        recentChainData.getCurrentSlot().orElseThrow().plus(FutureBlockPool.FUTURE_SLOT_TOLERANCE);
    final SignedBeaconBlock block =
        storageSystem.chainBuilder().generateBlockAtSlot(futureSlot).getBlock();

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldComputeBlockRootOutsideEquivocationCheckLock() throws Exception {
    final CountDownLatch hashingStarted = new CountDownLatch(1);
    final CountDownLatch finishHashing = new CountDownLatch(1);
    final SignedBeaconBlock block = mock(SignedBeaconBlock.class);
    final BeaconBlock message = mock(BeaconBlock.class);
    when(block.getSlot()).thenReturn(ONE);
    when(block.getMessage()).thenReturn(message);
    when(message.getProposerIndex()).thenReturn(ONE);
    when(block.getRoot())
        .thenAnswer(
            __ -> {
              hashingStarted.countDown();
              finishHashing.await();
              return Bytes32.ZERO;
            });
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      final Future<EquivocationCheckResult> result =
          executor.submit(() -> blockGossipValidator.performBlockEquivocationCheck(true, block));
      assertThat(hashingStarted.await(10, TimeUnit.SECONDS)).isTrue();

      // would wait for the lock if the root was computed while holding it
      final Future<Boolean> isEquivocating =
          executor.submit(() -> blockGossipValidator.isBlockEquivocating(ONE, ONE, Bytes32.ZERO));
      assertThat(isEquivocating.get(10, TimeUnit.SECONDS)).isFalse();

      finishHashing.countDown();
      assertThat(result.get(10, TimeUnit.SECONDS))
          .isEqualTo(EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER);
    } finally {
      finishHashing.countDown();
      executor.shutdownNow();
    }
  }

  @TestTemplate
  void shouldReturnSavedForFutureForBlockWithParentUnavailable() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock signedBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final UInt64 proposerIndex = signedBlock.getMessage().getProposerIndex();
    final BeaconBlock block =
        new BeaconBlock(
            spec.getGenesisSchemaDefinitions().getBeaconBlockSchema(),
            signedBlock.getSlot(),
            proposerIndex,
            Bytes32.ZERO,
            signedBlock.getMessage().getStateRoot(),
            signedBlock.getMessage().getBody());

    BLSSignature blockSignature =
        storageSystem
            .chainBuilder()
            .getSigner(proposerIndex.intValue())
            .signBlock(
                block,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();
    final SignedBeaconBlock blockWithNoParent =
        SignedBeaconBlock.create(spec, block, blockSignature);

    assertThat(blockGossipValidator.validate(blockWithNoParent, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldRejectBlockFromFutureWithInvalidSignature() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock().getMessage(),
            BLSTestUtil.randomSignature(0));

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @TestTemplate
  void validateProposerSignature_shouldAcceptCorrectlySignedBlock() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    assertThat(blockGossipValidator.validateProposerSignature(block))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
  }

  @TestTemplate
  void validateProposerSignature_shouldRejectInvalidSignature() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock().getMessage(),
            BLSTestUtil.randomSignature(0));

    assertThat(blockGossipValidator.validateProposerSignature(block))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @TestTemplate
  void shouldRejectBlockWithParentUnavailableAndInvalidSignature() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);
    final BeaconBlock blockWithUnknownParent =
        createBlockWithUnknownParent(
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock(),
            Optional.empty());

    final SignedBeaconBlock block =
        SignedBeaconBlock.create(spec, blockWithUnknownParent, BLSTestUtil.randomSignature(0));

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @TestTemplate
  void shouldIgnoreBlockWithParentUnavailableAndProposerIndexBeyondHeadState() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);
    final UInt64 unknownProposerIndex = UInt64.valueOf(1_000_000);
    final BeaconBlock blockWithUnknownParent =
        createBlockWithUnknownParent(
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock(),
            Optional.of(unknownProposerIndex));

    final SignedBeaconBlock block =
        SignedBeaconBlock.create(spec, blockWithUnknownParent, BLSTestUtil.randomSignature(0));

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                "Block proposer index %s is not a known validator", unknownProposerIndex));
  }

  @TestTemplate
  void shouldRejectInvalidSignatureWhenProposerIndexIsOnlyInHeadState() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            createBlockWithUnknownParent(
                storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock(),
                Optional.empty()),
            BLSTestUtil.randomSignature(0));

    assertThat(validatorWithoutFinalizedValidators().validate(block, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @TestTemplate
  void shouldSaveForFutureWithValidSignatureWhenProposerIndexIsOnlyInHeadState() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);
    final BeaconBlock blockWithUnknownParent =
        createBlockWithUnknownParent(
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock(),
            Optional.empty());
    final BLSSignature signature =
        storageSystem
            .chainBuilder()
            .getSigner(blockWithUnknownParent.getProposerIndex().intValue())
            .signBlock(
                blockWithUnknownParent,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();
    final SignedBeaconBlock block =
        SignedBeaconBlock.create(spec, blockWithUnknownParent, signature);

    assertThat(validatorWithoutFinalizedValidators().validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  /**
   * A validator whose latest finalized state has no validators, so every proposer is only in the
   * head state.
   */
  private BlockGossipValidator validatorWithoutFinalizedValidators() {
    final GossipValidationHelper gossipValidationHelper =
        spy(createGossipValidationHelper(storageSystem));
    doReturn(new DataStructureUtil(spec).randomBeaconState(0))
        .when(gossipValidationHelper)
        .getLatestFinalizedState();
    return createValidator(spec, gossipValidationHelper);
  }

  @TestTemplate
  void shouldVerifyFutureBlockSignatureWithForkOfBlockEpoch(final SpecContext specContext) {
    specContext.assumeGloasActive();

    final Spec forkTransitionSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(ONE);
    final StorageSystem forkTransitionStorageSystem =
        InMemoryStorageSystemBuilder.buildDefault(forkTransitionSpec);
    forkTransitionStorageSystem.chainUpdater().initializeGenesis();
    final BlockGossipValidator forkTransitionBlockGossipValidator =
        createValidator(forkTransitionStorageSystem);

    final UInt64 firstGloasSlot = forkTransitionSpec.computeStartSlotAtEpoch(ONE);
    final SignedBlockAndState preGloasHead =
        forkTransitionStorageSystem.chainUpdater().advanceChain(firstGloasSlot.minus(ONE));
    final SignedBeaconBlock firstGloasBlock =
        forkTransitionStorageSystem.chainBuilder().generateBlockAtSlot(firstGloasSlot).getBlock();

    // the head state's fork predates Gloas, so its signing domain would not verify the signature
    assertThat(
            BLS.verify(
                forkTransitionSpec
                    .getValidatorPubKey(preGloasHead.getState(), firstGloasBlock.getProposerIndex())
                    .orElseThrow(),
                new SigningRootUtil(forkTransitionSpec)
                    .signingRootForSignBlock(
                        firstGloasBlock.getMessage(), preGloasHead.getState().getForkInfo()),
                firstGloasBlock.getSignature()))
        .isFalse();
    assertThat(forkTransitionBlockGossipValidator.validate(firstGloasBlock, true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldReturnInvalidForBlockOlderThanFinalizedSlot() {
    UInt64 finalizedEpoch = UInt64.valueOf(10);
    UInt64 finalizedSlot = spec.computeStartSlotAtEpoch(finalizedEpoch);
    storageSystem.chainUpdater().advanceChain(finalizedSlot);
    storageSystem.chainUpdater().finalizeEpoch(finalizedEpoch);

    StorageSystem storageSystem2 = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem2.chainUpdater().initializeGenesis(false);
    final SignedBeaconBlock block =
        storageSystem2.chainBuilder().generateBlockAtSlot(finalizedSlot.minus(ONE)).getBlock();

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }

  @TestTemplate
  void shouldReturnInvalidForBlockWithWrongProposerIndex() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock signedBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    final UInt64 invalidProposerIndex =
        signedBlock
            .getMessage()
            .getProposerIndex()
            .plus(ONE)
            .mod(storageSystem.chainBuilder().getValidatorKeys().size());

    final BeaconBlock block =
        new BeaconBlock(
            spec.getGenesisSchemaDefinitions().getBeaconBlockSchema(),
            signedBlock.getSlot(),
            invalidProposerIndex,
            signedBlock.getParentRoot(),
            signedBlock.getMessage().getStateRoot(),
            signedBlock.getMessage().getBody());

    final BLSSignature blockSignature =
        storageSystem
            .chainBuilder()
            .getSigner(invalidProposerIndex.intValue())
            .signBlock(
                block,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();
    final SignedBeaconBlock invalidProposerSignedBlock =
        SignedBeaconBlock.create(spec, block, blockSignature);

    assertThat(blockGossipValidator.validate(invalidProposerSignedBlock, true))
        .isCompletedWithValueMatching(
            internalValidationResult ->
                internalValidationResult.equals(
                    InternalValidationResult.reject(
                        "Block proposed by incorrect proposer (%s)", invalidProposerIndex)));
  }

  @TestTemplate
  void shouldReturnInvalidForBlockWithWrongSignature() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock block =
        SignedBeaconBlock.create(
            spec,
            storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock().getMessage(),
            BLSTestUtil.randomSignature(0));

    assertThat(blockGossipValidator.validate(block, true))
        .isCompletedWithValueMatching(
            internalValidationResult ->
                internalValidationResult.equals(
                    InternalValidationResult.reject("Block signature is invalid")));
  }

  @TestTemplate
  void shouldReturnInvalidForBlockThatDoesNotDescendFromFinalizedCheckpoint() {

    final StorageSystem storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    final RecentChainData localRecentChainData = storageSystem.recentChainData();
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    final ChainUpdater chainUpdater = new ChainUpdater(localRecentChainData, chainBuilder, spec);

    final BlockGossipValidator blockValidator = createValidator(storageSystem);
    chainUpdater.initializeGenesis();

    chainUpdater.updateBestBlock(chainUpdater.advanceChainUntil(1));

    final ChainBuilder chainBuilderFork = chainBuilder.fork();
    final ChainUpdater chainUpdaterFork =
        new ChainUpdater(storageSystem.recentChainData(), chainBuilderFork, spec);

    final UInt64 startSlotOfFinalizedEpoch = spec.computeStartSlotAtEpoch(UInt64.valueOf(4));

    chainUpdaterFork.advanceChain(20);

    chainUpdater.finalizeEpoch(4);

    SignedBlockAndState blockAndState =
        chainBuilderFork.generateBlockAtSlot(startSlotOfFinalizedEpoch.increment());
    chainUpdater.saveBlockTime(blockAndState);
    final SafeFuture<InternalValidationResult> result =
        blockValidator.validate(blockAndState.getBlock(), true);
    assertThat(result)
        .isCompletedWithValueMatching(
            internalValidationResult ->
                internalValidationResult.equals(
                    InternalValidationResult.reject(
                        "Block does not descend from finalized checkpoint")));
  }

  @TestTemplate
  void shouldReturnAcceptOnCorrectExecutionPayloadTimestamp(final SpecContext specContext) {
    specContext.assumeBellatrixActive();

    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem
        .chainUpdater()
        .initializeGenesisWithPayload(
            false, specContext.getDataStructureUtil().randomExecutionPayloadHeader());
    recentChainData = storageSystem.recentChainData();
    blockGossipValidator = createValidator(storageSystem);

    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    SignedBeaconBlock block = storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();

    assertResultIsAccept(block, blockGossipValidator.validate(block, true));
  }

  @TestTemplate
  void shouldReturnInvalidOnWrongExecutionPayloadTimestamp(final SpecContext specContext) {
    // The payload timestamp is checked from Bellatrix to Fulu only
    specContext.assumeMilestonesActive(SpecMilestone.BELLATRIX, SpecMilestone.FULU);

    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem
        .chainUpdater()
        .initializeGenesisWithPayload(
            false, specContext.getDataStructureUtil().randomExecutionPayloadHeader());
    recentChainData = storageSystem.recentChainData();
    blockGossipValidator = createValidator(storageSystem);

    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBlockAndState signedBlockAndState =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .setExecutionPayload(
                        specContext.getDataStructureUtil().randomExecutionPayload()));

    assertThat(blockGossipValidator.validate(signedBlockAndState.getBlock(), true))
        .isCompletedWithValueMatching(
            internalValidationResult ->
                internalValidationResult.equals(
                    InternalValidationResult.reject(
                        "Execution Payload timestamp is not consistent with block slot time")));
  }

  @TestTemplate
  void shouldNotTrackBlocksIfMarkAsReceivedIsFalse() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState signedBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock block = signedBlockAndState.getBlock();
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    assertResultIsAccept(block, blockGossipValidator.validate(block, false));
    assertThat(blockGossipValidator.performBlockEquivocationCheck(true, block))
        .isEqualByComparingTo(EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER);
  }

  @TestTemplate
  void shouldRejectWhenKzgCommitmentsExceedLimit(final SpecContext specContext) {
    // We check kzg commitments between Deneb and Fulu only
    specContext.assumeMilestonesActive(SpecMilestone.DENEB, SpecMilestone.FULU);
    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem
        .chainUpdater()
        .initializeGenesisWithPayload(
            false, specContext.getDataStructureUtil().randomExecutionPayloadHeader());
    recentChainData = storageSystem.recentChainData();
    blockGossipValidator = createValidator(storageSystem);

    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final Integer maxBlobsPerBlock =
        specContext.getSpec().getMaxBlobsPerBlockAtSlot(nextSlot).orElseThrow();

    final SignedBlockAndState signedBlockAndState =
        storageSystem
            .chainBuilder()
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .setExecutionPayload(
                        specContext.getDataStructureUtil().randomExecutionPayload())
                    .setKzgCommitments(
                        specContext
                            .getDataStructureUtil()
                            .randomBlobKzgCommitments(maxBlobsPerBlock + 1)));

    assertThat(blockGossipValidator.validate(signedBlockAndState.getBlock(), true))
        .isCompletedWithValueMatching(
            result ->
                result.equals(
                    InternalValidationResult.reject(
                        "Block has %d kzg commitments, max allowed %d",
                        maxBlobsPerBlock + 1, maxBlobsPerBlock)));
  }

  @TestTemplate
  void shouldRejectBidNotBuildingOnTheParentsExecutionHead(final SpecContext specContext) {
    specContext.assumeGloasActive();
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState signedBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final Bytes32 unrelatedParentBlockHash = Bytes32.random();

    final SignedBeaconBlock invalidBlock =
        createBlockWithModifiedExecutionPayloadBid(
            signedBlockAndState,
            originalExecutionPayloadBid ->
                originalExecutionPayloadBid
                    .getSchema()
                    .create(
                        unrelatedParentBlockHash,
                        originalExecutionPayloadBid.getParentBlockRoot(),
                        originalExecutionPayloadBid.getBlockHash(),
                        originalExecutionPayloadBid.getPrevRandao(),
                        originalExecutionPayloadBid.getFeeRecipient(),
                        originalExecutionPayloadBid.getGasLimit(),
                        originalExecutionPayloadBid.getBuilderIndex(),
                        originalExecutionPayloadBid.getSlot(),
                        originalExecutionPayloadBid.getValue(),
                        originalExecutionPayloadBid.getExecutionPayment(),
                        originalExecutionPayloadBid.getBlobKzgCommitments(),
                        originalExecutionPayloadBid.getExecutionRequestsRoot()));
    assertThat(blockGossipValidator.validate(invalidBlock, true))
        .isCompletedWithValueMatching(
            result ->
                result.equals(
                    InternalValidationResult.reject(
                        "Bid does not build on the parent's execution head")));
  }

  @TestTemplate
  void shouldAcceptFirstGloasBlockWithPreGloasParent(final SpecContext specContext) {
    specContext.assumeGloasActive();

    final Spec forkTransitionSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(ONE);
    final StorageSystem forkTransitionStorageSystem =
        InMemoryStorageSystemBuilder.buildDefault(forkTransitionSpec);
    forkTransitionStorageSystem.chainUpdater().initializeGenesis();
    final GossipValidationHelper forkTransitionGossipValidationHelper =
        createGossipValidationHelper(forkTransitionStorageSystem);
    final BlockGossipValidator forkTransitionBlockGossipValidator =
        createValidator(forkTransitionSpec, forkTransitionGossipValidationHelper);

    final UInt64 firstGloasSlot = forkTransitionSpec.computeStartSlotAtEpoch(ONE);
    final UInt64 preGloasParentSlot = firstGloasSlot.minus(ONE);
    final SignedBlockAndState preGloasParentBlockAndState =
        forkTransitionStorageSystem.chainUpdater().advanceChain(preGloasParentSlot);
    final SignedBlockAndState firstGloasBlockAndState =
        forkTransitionStorageSystem.chainBuilder().generateBlockAtSlot(firstGloasSlot);
    final SignedBeaconBlock firstGloasBlock = firstGloasBlockAndState.getBlock();
    forkTransitionStorageSystem.chainUpdater().setCurrentSlot(firstGloasSlot);

    assertThat(
            forkTransitionSpec
                .atSlot(preGloasParentBlockAndState.getSlot())
                .getMilestone()
                .isLessThan(SpecMilestone.GLOAS))
        .isTrue();
    assertThat(forkTransitionSpec.atSlot(firstGloasBlock.getSlot()).getMilestone())
        .isEqualTo(SpecMilestone.GLOAS);
    assertThat(
            forkTransitionGossipValidationHelper
                .getParentStateInBlockEpoch(
                    preGloasParentSlot, firstGloasBlock.getParentRoot(), firstGloasSlot)
                .join()
                .orElseThrow()
                .toVersionGloas())
        .isPresent();
    assertThat(forkTransitionBlockGossipValidator.validate(firstGloasBlock, true))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
    verify(receivedBlockEventsChannelPublisher).onBlockValidated(firstGloasBlock);
  }

  @TestTemplate
  void shouldSaveForFutureWhenParentFullPayloadIsNotAvailable(final SpecContext specContext) {
    specContext.assumeGloasActive();

    final UInt64 parentSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState parentBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(parentSlot);
    storageSystem.chainUpdater().saveBlock(parentBlockAndState);

    final UInt64 childSlot = parentSlot.plus(ONE);
    final SignedBlockAndState childBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(childSlot);
    storageSystem.chainUpdater().setCurrentSlot(childSlot);

    assertThat(blockGossipValidator.validate(childBlockAndState.getBlock(), true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldRejectInvalidSignatureWhenParentFullPayloadIsNotAvailable(
      final SpecContext specContext) {
    specContext.assumeGloasActive();

    final UInt64 parentSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState parentBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(parentSlot);
    storageSystem.chainUpdater().saveBlock(parentBlockAndState);

    final UInt64 childSlot = parentSlot.plus(ONE);
    final SignedBeaconBlock childBlock =
        SignedBeaconBlock.create(
            spec,
            storageSystem.chainBuilder().generateBlockAtSlot(childSlot).getBlock().getMessage(),
            BLSTestUtil.randomSignature(0));
    storageSystem.chainUpdater().setCurrentSlot(childSlot);

    assertThat(blockGossipValidator.validate(childBlock, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));
  }

  @TestTemplate
  void shouldSaveForFutureWhenParentFullPayloadHashAlsoMatchesLatestBlockHash(
      final SpecContext specContext) {
    specContext.assumeGloasActive();

    final UInt64 parentSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState parentBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(parentSlot);
    final ExecutionPayloadBid parentBid =
        parentBlockAndState
            .getBlock()
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .orElseThrow()
            .getMessage();
    final SignedBlockAndState parentBlockAndStateWithOverlappingPayloadHashes =
        new SignedBlockAndState(
            parentBlockAndState.getBlock(),
            parentBlockAndState
                .getState()
                .updated(
                    state ->
                        MutableBeaconStateGloas.required(state)
                            .setLatestBlockHash(parentBid.getBlockHash())));
    storageSystem.chainUpdater().saveBlock(parentBlockAndStateWithOverlappingPayloadHashes);

    final UInt64 childSlot = parentSlot.plus(ONE);
    final SignedBlockAndState childBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(childSlot);
    final ExecutionPayloadBid childBid =
        childBlockAndState
            .getBlock()
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .orElseThrow()
            .getMessage();
    final ExecutionRequests parentExecutionRequests =
        childBlockAndState
            .getBlock()
            .getMessage()
            .getBody()
            .getOptionalParentExecutionRequests()
            .orElseThrow();
    final ExecutionRequests defaultParentExecutionRequests =
        SchemaDefinitionsGloas.required(spec.atSlot(childSlot).getSchemaDefinitions())
            .getExecutionRequestsSchema()
            .getDefault();
    storageSystem.chainUpdater().setCurrentSlot(childSlot);

    assertThat(childBid.getParentBlockHash()).isEqualTo(parentBid.getBlockHash());
    assertThat(
            BeaconStateGloas.required(parentBlockAndStateWithOverlappingPayloadHashes.getState())
                .getLatestBlockHash())
        .isEqualTo(parentBid.getBlockHash());
    assertThat(parentExecutionRequests.hashTreeRoot())
        .isEqualTo(parentBid.getExecutionRequestsRoot());
    assertThat(parentExecutionRequests).isNotEqualTo(defaultParentExecutionRequests);
    assertThat(blockGossipValidator.validate(childBlockAndState.getBlock(), true))
        .isCompletedWithValueMatching(InternalValidationResult::isSaveForFuture);
  }

  @TestTemplate
  void shouldAcceptGloasBlockBuildingOnEmptyParentWhenParentFullPayloadIsAvailable(
      final SpecContext specContext) {
    specContext.assumeGloasActive();

    final UInt64 parentSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState parentBlockAndState =
        storageSystem.chainUpdater().advanceChain(parentSlot);
    final ExecutionPayloadBid parentBid =
        parentBlockAndState
            .getBlock()
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .orElseThrow()
            .getMessage();
    final Bytes32 parentEmptyExecutionBlockHash =
        BeaconStateGloas.required(parentBlockAndState.getState()).getLatestBlockHash();

    final UInt64 childSlot = parentSlot.plus(ONE);
    final SignedBlockAndState childBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(childSlot);
    final ExecutionRequests defaultParentExecutionRequests =
        SchemaDefinitionsGloas.required(spec.atSlot(childSlot).getSchemaDefinitions())
            .getExecutionRequestsSchema()
            .getDefault();
    final SignedBeaconBlock emptyParentChildBlock =
        createBlockWithModifiedExecutionPayloadBid(
            childBlockAndState,
            originalExecutionPayloadBid ->
                originalExecutionPayloadBid
                    .getSchema()
                    .create(
                        parentEmptyExecutionBlockHash,
                        originalExecutionPayloadBid.getParentBlockRoot(),
                        originalExecutionPayloadBid.getBlockHash(),
                        originalExecutionPayloadBid.getPrevRandao(),
                        originalExecutionPayloadBid.getFeeRecipient(),
                        originalExecutionPayloadBid.getGasLimit(),
                        originalExecutionPayloadBid.getBuilderIndex(),
                        originalExecutionPayloadBid.getSlot(),
                        originalExecutionPayloadBid.getValue(),
                        originalExecutionPayloadBid.getExecutionPayment(),
                        originalExecutionPayloadBid.getBlobKzgCommitments(),
                        defaultParentExecutionRequests.hashTreeRoot()),
            defaultParentExecutionRequests);
    storageSystem.chainUpdater().setCurrentSlot(childSlot);

    assertThat(parentBid.getBlockHash()).isNotEqualTo(parentEmptyExecutionBlockHash);
    assertResultIsAccept(
        emptyParentChildBlock, blockGossipValidator.validate(emptyParentChildBlock, true));
  }

  /**
   * The consensus-spec gossip rules don't require an EMPTY parent to carry default {@code
   * parent_execution_requests} -- that rule only applies during state transition (see {@code
   * BlockProcessorGloas#processParentExecutionPayload}), which is exercised separately. At gossip
   * time, a block building on an EMPTY parent with non-default parent execution requests (as long
   * as they respect {@code verify_execution_requests_limits}) must be accepted.
   */
  @TestTemplate
  void shouldAcceptGloasBlockBuildingOnEmptyParentWithNonDefaultParentExecutionRequests(
      final SpecContext specContext) {
    specContext.assumeGloasActive();

    final UInt64 parentSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState parentBlockAndState =
        storageSystem.chainUpdater().advanceChain(parentSlot);
    final Bytes32 parentEmptyExecutionBlockHash =
        BeaconStateGloas.required(parentBlockAndState.getState()).getLatestBlockHash();

    final UInt64 childSlot = parentSlot.plus(ONE);
    final SignedBlockAndState childBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(childSlot);
    final ExecutionRequests parentExecutionRequests =
        specContext.getDataStructureUtil().randomExecutionRequests(parentSlot);
    final SignedBeaconBlock emptyParentChildBlockWithParentExecutionRequests =
        createBlockWithModifiedExecutionPayloadBid(
            childBlockAndState,
            originalExecutionPayloadBid ->
                originalExecutionPayloadBid
                    .getSchema()
                    .create(
                        parentEmptyExecutionBlockHash,
                        originalExecutionPayloadBid.getParentBlockRoot(),
                        originalExecutionPayloadBid.getBlockHash(),
                        originalExecutionPayloadBid.getPrevRandao(),
                        originalExecutionPayloadBid.getFeeRecipient(),
                        originalExecutionPayloadBid.getGasLimit(),
                        originalExecutionPayloadBid.getBuilderIndex(),
                        originalExecutionPayloadBid.getSlot(),
                        originalExecutionPayloadBid.getValue(),
                        originalExecutionPayloadBid.getExecutionPayment(),
                        originalExecutionPayloadBid.getBlobKzgCommitments(),
                        parentExecutionRequests.hashTreeRoot()),
            parentExecutionRequests);
    storageSystem.chainUpdater().setCurrentSlot(childSlot);

    assertResultIsAccept(
        emptyParentChildBlockWithParentExecutionRequests,
        blockGossipValidator.validate(emptyParentChildBlockWithParentExecutionRequests, true));
  }

  @TestTemplate
  void shouldRejectBlockWithIncorrectExecutionPayloadBidParentRoot(final SpecContext specContext) {
    specContext.assumeGloasActive();
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState signedBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final Bytes32 badParentBlockRoot = Bytes32.random();

    final SignedBeaconBlock invalidBlock =
        createBlockWithModifiedExecutionPayloadBid(
            signedBlockAndState,
            originalExecutionPayloadBid ->
                originalExecutionPayloadBid
                    .getSchema()
                    .create(
                        originalExecutionPayloadBid.getParentBlockHash(),
                        badParentBlockRoot,
                        originalExecutionPayloadBid.getBlockHash(),
                        originalExecutionPayloadBid.getPrevRandao(),
                        originalExecutionPayloadBid.getFeeRecipient(),
                        originalExecutionPayloadBid.getGasLimit(),
                        originalExecutionPayloadBid.getBuilderIndex(),
                        originalExecutionPayloadBid.getSlot(),
                        originalExecutionPayloadBid.getValue(),
                        originalExecutionPayloadBid.getExecutionPayment(),
                        originalExecutionPayloadBid.getBlobKzgCommitments(),
                        originalExecutionPayloadBid.getExecutionRequestsRoot()));

    assertThat(blockGossipValidator.validate(invalidBlock, true))
        .isCompletedWithValueMatching(
            result ->
                result.equals(
                    InternalValidationResult.reject(
                        "Execution payload bid has invalid parent block root %s, expecting %s",
                        badParentBlockRoot, signedBlockAndState.getBlock().getParentRoot())));
  }

  @TestTemplate
  void shouldPersistEquivocationForOriginalAndRivalBlockAfterValidRivalVerification() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock rivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "11".repeat(32)));

    assertResultIsAccept(originalBlock, blockGossipValidator.validate(originalBlock, true));
    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isFalse();

    assertThat(blockGossipValidator.validate(rivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));

    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isTrue();
    assertThat(
            blockGossipValidator.isBlockEquivocating(
                rivalBlock.getSlot(), rivalBlock.getProposerIndex(), rivalBlock.getRoot()))
        .isTrue();
  }

  @TestTemplate
  void shouldNotRecordEquivocationForInvalidSignatureRivalBlock() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final BeaconBlock rivalUnsigned =
        createRivalUnsignedBlock(originalBlock, Bytes32.fromHexString("0x" + "22".repeat(32)));
    final SignedBeaconBlock invalidSignatureRival =
        SignedBeaconBlock.create(spec, rivalUnsigned, BLSTestUtil.randomSignature(0));

    assertResultIsAccept(originalBlock, blockGossipValidator.validate(originalBlock, true));

    assertThat(blockGossipValidator.validate(invalidSignatureRival, true))
        .isCompletedWithValue(InternalValidationResult.reject("Block signature is invalid"));

    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isFalse();
  }

  @TestTemplate
  void shouldNotReverifySignatureWhenEquivocationAlreadyRecorded() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final BlockGossipValidator validatorSpy = spy(blockGossipValidator);
    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock rivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "33".repeat(32)));
    final SignedBeaconBlock thirdRivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "44".repeat(32)));

    assertResultIsAccept(originalBlock, validatorSpy.validate(originalBlock, true));

    assertThat(validatorSpy.validate(rivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));
    verify(validatorSpy, times(1)).validateProposerSignature(rivalBlock);

    assertThat(validatorSpy.validate(rivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));
    assertThat(validatorSpy.validate(thirdRivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));

    verify(validatorSpy, times(1)).validateProposerSignature(any());
  }

  @TestTemplate
  void shouldIgnoreDuplicateBlockBeforeAndAfterEquivocation() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock rivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "55".repeat(32)));

    assertResultIsAccept(originalBlock, blockGossipValidator.validate(originalBlock, true));
    assertThat(blockGossipValidator.validate(originalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_ALREADY_SEEN,
                "Block is not the first with valid signature for its slot. It will be dropped."));

    assertThat(blockGossipValidator.validate(rivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));

    assertThat(blockGossipValidator.validate(originalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_ALREADY_SEEN,
                "Block is not the first with valid signature for its slot. It will be dropped."));
  }

  @TestTemplate
  void shouldNotMutateEquivocationTrackingWhenMarkAsReceivedIsFalseForRivalBlock() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final BlockGossipValidator validatorSpy = spy(blockGossipValidator);
    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock rivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "66".repeat(32)));

    assertResultIsAccept(originalBlock, validatorSpy.validate(originalBlock, true));

    assertThat(validatorSpy.validate(rivalBlock, false))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));

    verify(validatorSpy, never()).validateProposerSignature(any());
    assertThat(
            validatorSpy.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isFalse();
  }

  @TestTemplate
  void shouldEvictEquivocationEntryConsistentlyWhenBoundedMapExceedsCapacity() {
    final UInt64 targetSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(targetSlot);

    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(targetSlot).getBlock();
    final SignedBeaconBlock rivalBlock =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "77".repeat(32)));

    assertResultIsAccept(originalBlock, blockGossipValidator.validate(originalBlock, true));
    assertThat(blockGossipValidator.validate(rivalBlock, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));
    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isTrue();

    for (int i = 1; i <= VALID_BLOCK_SET_SIZE; i++) {
      final SignedBeaconBlock otherBlock = mock(SignedBeaconBlock.class);
      final BeaconBlock otherMessage = mock(BeaconBlock.class);
      when(otherBlock.getSlot()).thenReturn(targetSlot.plus(i));
      when(otherBlock.getMessage()).thenReturn(otherMessage);
      when(otherMessage.getProposerIndex()).thenReturn(originalBlock.getProposerIndex());
      when(otherBlock.getRoot()).thenReturn(Bytes32.random());
      assertThat(blockGossipValidator.performBlockEquivocationCheck(true, otherBlock))
          .isEqualTo(EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER);
    }

    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isFalse();
    assertThat(
            blockGossipValidator.isBlockEquivocating(
                rivalBlock.getSlot(), rivalBlock.getProposerIndex(), rivalBlock.getRoot()))
        .isFalse();
    assertThat(blockGossipValidator.performBlockEquivocationCheck(true, originalBlock))
        .isEqualTo(EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER);
  }

  @TestTemplate
  void shouldRejectRivalBlockWithAttesterSlashingBeforeVerifyingSignature(
      final SpecContext specContext) {
    specContext.assumeFuluActive();
    useSpecDisablingAttesterSlashings(specContext.getSpecMilestone());

    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final BlockGossipValidator validatorSpy = spy(blockGossipValidator);
    final ChainBuilder forkBuilder = storageSystem.chainBuilder().fork();
    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final SignedBeaconBlock rivalWithSlashing =
        forkBuilder
            .generateBlockAtSlot(
                nextSlot,
                BlockOptions.create()
                    .setSkipStateTransition(true)
                    .addAttesterSlashing(
                        specContext.getDataStructureUtil().randomAttesterSlashingAtSlot(nextSlot)))
            .getBlock();

    assertResultIsAccept(originalBlock, validatorSpy.validate(originalBlock, true));

    assertThat(validatorSpy.validate(rivalWithSlashing, true))
        .isCompletedWithValue(
            InternalValidationResult.reject(AttesterSlashingRejection.BLOCK_REJECTED));
    verify(validatorSpy, never()).validateProposerSignature(any());
    assertThat(
            validatorSpy.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isFalse();
  }

  @TestTemplate
  void shouldIgnoreAlreadyImportedRivalBlockBeforeVerifyingSignature() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    final SignedBlockAndState originalBlockAndState =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot);
    final SignedBeaconBlock originalBlock = originalBlockAndState.getBlock();
    final SignedBeaconBlock importedRival =
        createSignedRivalBlock(originalBlock, Bytes32.fromHexString("0x" + "99".repeat(32)));
    storageSystem
        .chainUpdater()
        .saveBlock(new SignedBlockAndState(importedRival, originalBlockAndState.getState()));
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final BlockGossipValidator validatorSpy = spy(blockGossipValidator);
    assertThat(validatorSpy.performBlockEquivocationCheck(true, originalBlock))
        .isEqualTo(EquivocationCheckResult.FIRST_BLOCK_FOR_SLOT_PROPOSER);

    assertThat(validatorSpy.validate(importedRival, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));
    verify(validatorSpy, never()).validateProposerSignature(any());
    assertThat(
            validatorSpy.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isTrue();
    assertThat(
            validatorSpy.isBlockEquivocating(
                importedRival.getSlot(), importedRival.getProposerIndex(), importedRival.getRoot()))
        .isTrue();
  }

  @TestTemplate
  void shouldIgnoreAndRecordEquivocationForValidRivalWithUnknownParent() {
    final UInt64 nextSlot = recentChainData.getHeadSlot().plus(ONE);
    storageSystem.chainUpdater().setCurrentSlot(nextSlot);

    final SignedBeaconBlock originalBlock =
        storageSystem.chainBuilder().generateBlockAtSlot(nextSlot).getBlock();
    final BeaconBlock rivalWithUnknownParentUnsigned =
        createBlockWithUnknownParent(originalBlock, Optional.empty());
    final BLSSignature signature =
        storageSystem
            .chainBuilder()
            .getSigner(originalBlock.getProposerIndex().intValue())
            .signBlock(
                rivalWithUnknownParentUnsigned,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();
    final SignedBeaconBlock rivalWithUnknownParent =
        SignedBeaconBlock.create(spec, rivalWithUnknownParentUnsigned, signature);

    assertResultIsAccept(originalBlock, blockGossipValidator.validate(originalBlock, true));

    assertThat(blockGossipValidator.validate(rivalWithUnknownParent, true))
        .isCompletedWithValue(
            InternalValidationResult.ignore(
                ValidationResultSubCode.IGNORE_EQUIVOCATION_DETECTED,
                "Equivocating block detected. It will be dropped."));
    assertThat(
            blockGossipValidator.isBlockEquivocating(
                originalBlock.getSlot(), originalBlock.getProposerIndex(), originalBlock.getRoot()))
        .isTrue();
  }

  private BeaconBlock createRivalUnsignedBlock(
      final SignedBeaconBlock originalBlock, final Bytes32 stateRoot) {
    return new BeaconBlock(
        spec.getGenesisSchemaDefinitions().getBeaconBlockSchema(),
        originalBlock.getSlot(),
        originalBlock.getMessage().getProposerIndex(),
        originalBlock.getParentRoot(),
        stateRoot,
        originalBlock.getMessage().getBody());
  }

  private SignedBeaconBlock createSignedRivalBlock(
      final SignedBeaconBlock originalBlock, final Bytes32 stateRoot) {
    final BeaconBlock rivalUnsigned = createRivalUnsignedBlock(originalBlock, stateRoot);
    final BLSSignature signature =
        storageSystem
            .chainBuilder()
            .getSigner(originalBlock.getProposerIndex().intValue())
            .signBlock(
                rivalUnsigned,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();
    return SignedBeaconBlock.create(spec, rivalUnsigned, signature);
  }

  private SignedBeaconBlock createBlockWithModifiedExecutionPayloadBid(
      final SignedBlockAndState baseBlockAndState,
      final Function<ExecutionPayloadBid, ExecutionPayloadBid> bidModifier) {
    return createBlockWithModifiedExecutionPayloadBid(
        baseBlockAndState,
        bidModifier,
        baseBlockAndState
            .getBlock()
            .getMessage()
            .getBody()
            .getOptionalParentExecutionRequests()
            .orElseThrow());
  }

  private SignedBeaconBlock createBlockWithModifiedExecutionPayloadBid(
      final SignedBlockAndState baseBlockAndState,
      final Function<ExecutionPayloadBid, ExecutionPayloadBid> bidModifier,
      final ExecutionRequests parentExecutionRequests) {
    final SignedBeaconBlock originalSignedBeaconBlock = baseBlockAndState.getBlock();
    final BeaconBlockBody originalBeaconBlockBody =
        originalSignedBeaconBlock.getMessage().getBody();
    final SignedExecutionPayloadBid originalSignedBid =
        originalBeaconBlockBody.getOptionalSignedExecutionPayloadBid().orElseThrow();
    final ExecutionPayloadBid modifiedBid = bidModifier.apply(originalSignedBid.getMessage());
    final SignedExecutionPayloadBid modifiedSignedBid =
        originalSignedBid.getSchema().create(modifiedBid, originalSignedBid.getSignature());

    final BeaconBlockBodyBuilderGloas builder =
        new BeaconBlockBodyBuilderGloas(
            originalBeaconBlockBody.getSchema().toVersionGloas().orElseThrow());
    final BeaconBlockBody modifiedBody =
        builder
            .randaoReveal(originalBeaconBlockBody.getRandaoReveal())
            .eth1Data(originalBeaconBlockBody.getEth1Data())
            .graffiti(originalBeaconBlockBody.getGraffiti())
            .proposerSlashings(originalBeaconBlockBody.getProposerSlashings())
            .attesterSlashings(originalBeaconBlockBody.getAttesterSlashings())
            .attestations(originalBeaconBlockBody.getAttestations())
            .deposits(originalBeaconBlockBody.getDeposits())
            .voluntaryExits(originalBeaconBlockBody.getVoluntaryExits())
            .syncAggregate(originalBeaconBlockBody.getOptionalSyncAggregate().orElseThrow())
            .blsToExecutionChanges(
                originalBeaconBlockBody.getOptionalBlsToExecutionChanges().orElseThrow())
            .payloadAttestations(
                originalBeaconBlockBody.getOptionalPayloadAttestations().orElseThrow())
            .parentExecutionRequests(parentExecutionRequests)
            .signedExecutionPayloadBid(modifiedSignedBid)
            .build();

    final UInt64 proposerIndex = originalSignedBeaconBlock.getMessage().getProposerIndex();

    final BeaconBlock modifiedUnsignedBlock =
        new BeaconBlock(
            spec.getGenesisSchemaDefinitions().getBeaconBlockSchema(),
            originalSignedBeaconBlock.getSlot(),
            proposerIndex,
            originalSignedBeaconBlock.getParentRoot(),
            originalSignedBeaconBlock.getStateRoot(),
            modifiedBody);

    final BLSSignature newSignature =
        storageSystem
            .chainBuilder()
            .getSigner(proposerIndex.intValue())
            .signBlock(
                modifiedUnsignedBlock,
                storageSystem.chainBuilder().getLatestBlockAndState().getState().getForkInfo())
            .join();

    return SignedBeaconBlock.create(spec, modifiedUnsignedBlock, newSignature);
  }

  private BeaconBlock createBlockWithUnknownParent(
      final SignedBeaconBlock signedBlock, final Optional<UInt64> maybeProposerIndex) {
    return new BeaconBlock(
        spec.getGenesisSchemaDefinitions().getBeaconBlockSchema(),
        signedBlock.getSlot(),
        maybeProposerIndex.orElse(signedBlock.getMessage().getProposerIndex()),
        Bytes32.ZERO,
        signedBlock.getMessage().getStateRoot(),
        signedBlock.getMessage().getBody());
  }

  private BlockGossipValidator createValidator(final StorageSystem storageSystem) {
    return createValidator(storageSystem, AttesterSlashingRejection.ENABLED);
  }

  private BlockGossipValidator createValidator(
      final StorageSystem storageSystem,
      final AttesterSlashingRejection attesterSlashingRejection) {
    return new BlockGossipValidator(
        storageSystem.recentChainData().getSpec(),
        createGossipValidationHelper(storageSystem),
        receivedBlockEventsChannelPublisher,
        attesterSlashingRejection);
  }

  private BlockGossipValidator createValidator(
      final Spec spec, final GossipValidationHelper gossipValidationHelper) {
    return new BlockGossipValidator(
        spec,
        gossipValidationHelper,
        receivedBlockEventsChannelPublisher,
        AttesterSlashingRejection.ENABLED);
  }

  /** A helper over the storage system's chain, using its store time as the clock. */
  private static GossipValidationHelper createGossipValidationHelper(
      final StorageSystem storageSystem) {
    final RecentChainData recentChainData = storageSystem.recentChainData();
    return new GossipValidationHelper(
        recentChainData.getSpec(),
        storeTimeProvider(recentChainData),
        recentChainData,
        storageSystem.getMetricsSystem());
  }

  private void assertResultIsAccept(
      final SignedBeaconBlock block, final SafeFuture<InternalValidationResult> result) {
    assertThat(result).isCompletedWithValueMatching(InternalValidationResult::isAccept);
    verify(receivedBlockEventsChannelPublisher).onBlockValidated(block);
  }
}
