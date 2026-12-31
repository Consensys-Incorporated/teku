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

package tech.pegasys.teku.reference.phase0.gossip;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.reference.TestDataUtils.createAnchorFromStateAndMatchingBlock;
import static tech.pegasys.teku.reference.TestDataUtils.loadSsz;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.async.eventthread.InlineEventThread;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannelStub;
import tech.pegasys.teku.spec.executionlayer.PayloadStatus;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoiceStateProvider;
import tech.pegasys.teku.statetransition.forkchoice.MergeTransitionBlockValidator;
import tech.pegasys.teku.statetransition.forkchoice.NoopForkChoiceNotifier;
import tech.pegasys.teku.statetransition.forkchoice.TickProcessor;
import tech.pegasys.teku.statetransition.forkchoice.fastconfirmation.FastConfirmationTracker;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.statetransition.validation.ValidationResultCode;
import tech.pegasys.teku.storage.api.LateBlockReorgPreparationHandler;
import tech.pegasys.teku.storage.client.CombinedChainDataClient;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.storage.store.UpdatableStore;

final class GossipTestContext {

  private static final String FINALIZED_CHECKPOINT_NOT_ANCESTOR_REASON =
      "finalized checkpoint is not an ancestor of";

  final Spec spec;
  final AnchorPoint anchorPoint;
  final RecentChainData recentChainData;
  final CombinedChainDataClient combinedChainDataClient;
  final ForkChoice forkChoice;
  final ExecutionLayerChannelStub executionLayer;
  final StubMetricsSystem metricsSystem;
  private final Set<Bytes32> importedBlockRoots = new HashSet<>();

  private GossipTestContext(
      final Spec spec,
      final AnchorPoint anchorPoint,
      final RecentChainData recentChainData,
      final CombinedChainDataClient combinedChainDataClient,
      final ForkChoice forkChoice,
      final ExecutionLayerChannelStub executionLayer,
      final StubMetricsSystem metricsSystem) {
    this.spec = spec;
    this.anchorPoint = anchorPoint;
    this.recentChainData = recentChainData;
    this.combinedChainDataClient = combinedChainDataClient;
    this.forkChoice = forkChoice;
    this.executionLayer = executionLayer;
    this.metricsSystem = metricsSystem;
    this.importedBlockRoots.add(anchorPoint.getRoot());
  }

  static GossipTestContext create(
      final Spec spec, final BeaconState state, final List<SignedBeaconBlock> anchorBlocks) {
    final StubMetricsSystem metricsSystem = new StubMetricsSystem();
    final StorageSystem storageSystem =
        InMemoryStorageSystemBuilder.create()
            .specProvider(spec)
            .storageMode(StateStorageMode.ARCHIVE)
            .build();
    final RecentChainData recentChainData = storageSystem.recentChainData();
    final AnchorPoint anchorPoint =
        createAnchorFromStateAndMatchingBlock(spec, state, anchorBlocks);
    recentChainData.initializeFromAnchorPoint(anchorPoint, UInt64.ZERO);
    final InlineEventThread eventThread = new InlineEventThread();
    final MergeTransitionBlockValidator transitionBlockValidator =
        new MergeTransitionBlockValidator(spec, recentChainData);
    final ForkChoice forkChoice =
        new ForkChoice(
            spec,
            recentChainData.getStore(),
            eventThread,
            recentChainData,
            new NoopForkChoiceNotifier(),
            new ForkChoiceStateProvider(eventThread, recentChainData),
            new TickProcessor(spec, recentChainData),
            transitionBlockValidator,
            FastConfirmationTracker.NOOP,
            true,
            LateBlockReorgPreparationHandler.NOOP,
            DebugDataDumper.NOOP,
            metricsSystem,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.NOOP));
    final ExecutionLayerChannelStub executionLayer = new ExecutionLayerChannelStub(spec, false);
    return new GossipTestContext(
        spec,
        anchorPoint,
        recentChainData,
        storageSystem.combinedChainDataClient(),
        forkChoice,
        executionLayer,
        metricsSystem);
  }

  /**
   * Creates a context anchored on the fixture's state and imports every other fixture block through
   * fork choice, in order, so the head is the last block.
   */
  static GossipTestContext createWithImportedBlocks(
      final TestDefinition testDefinition,
      final Spec spec,
      final BeaconState state,
      final List<BlockEntry> blockEntries) {
    final List<SignedBeaconBlock> blocks = loadBlocks(testDefinition, spec, blockEntries);
    final GossipTestContext ctx = create(spec, state, blocks);
    ctx.importBlocks(blocks);
    return ctx;
  }

  private void importBlocks(final List<SignedBeaconBlock> blocks) {
    for (final SignedBeaconBlock block : blocks) {
      if (block.getRoot().equals(anchorPoint.getRoot())) {
        continue;
      }
      forkChoice.onTick(
          spec.computeTimeMillisAtSlot(block.getSlot(), recentChainData.getGenesisTimeMillis()),
          Optional.empty());
      final BlockImportResult importResult =
          safeJoin(
              forkChoice.onBlock(
                  block, Optional.empty(), BlockBroadcastValidator.NOOP, executionLayer));
      assertThat(importResult.isSuccessful())
          .describedAs("Expected setup block %s to import successfully", block.getRoot())
          .isTrue();
      recordImportedBlock(block);
    }
  }

  void recordImportedBlock(final SignedBeaconBlock block) {
    importedBlockRoots.add(block.getRoot());
  }

  static List<SignedBeaconBlock> loadBlocks(
      final TestDefinition testDefinition, final Spec spec, final List<BlockEntry> blockEntries) {
    return blockEntries.stream()
        .map(
            blockEntry ->
                loadSsz(
                    testDefinition,
                    blockEntry.getBlock() + ".ssz_snappy",
                    spec::deserializeSignedBeaconBlock))
        .toList();
  }

  /**
   * Reveals an execution payload in the store without running full envelope verification, marking
   * its fork choice node FULL.
   *
   * <p>pyspec builds the store state of these fixtures directly and never verifies the revealed
   * payloads, which need not match the gas limit the block's bid committed to (the bid gas limit
   * tests exist precisely to vary the parent payload's gas limit), whereas {@code
   * ForkChoice#onExecutionPayloadEnvelope} rightly refuses such a payload. Verification is the
   * subject of the execution payload envelope message tests, not of the setup, so the store state
   * is set up directly here.
   */
  void applyExecutionPayloadToStore(final SignedExecutionPayloadEnvelope signedEnvelope) {
    final UpdatableStore.StoreTransaction transaction = recentChainData.startStoreTransaction();
    spec.atSlot(signedEnvelope.getSlot())
        .getForkChoiceUtil()
        .applyExecutionPayloadToStore(transaction, signedEnvelope, false);
    safeJoin(transaction.commit());
    recentChainData
        .getStore()
        .getForkChoiceStrategy()
        .onExecutionPayloadResult(signedEnvelope.getBeaconBlockRoot(), PayloadStatus.VALID, false);
    // Recompute the head so it reflects the newly revealed payload; the full envelope import path
    // does this itself, and without it the chain head keeps the payload status it had before.
    safeJoin(forkChoice.processHead());
  }

  /**
   * Creates a {@link GossipValidationHelper} whose clock is the given message time, so a message
   * can be validated at a time earlier than the store's time (which only moves forward), and whose
   * finalized checkpoint rules can use a fixture checkpoint that the store cannot hold.
   */
  static GossipValidationHelper createGossipValidationHelper(
      final Spec spec,
      final RecentChainData recentChainData,
      final StubMetricsSystem metricsSystem,
      final Optional<Checkpoint> finalizedCheckpointOverride,
      final Supplier<UInt64> validationTimeMs) {
    return new GossipValidationHelper(spec, validationTimeMs::get, recentChainData, metricsSystem) {
      // A fixture checkpoint that the store cannot hold has to drive the finalized slot rules too,
      // otherwise they would still read the store's (genesis) checkpoint.
      @Override
      public boolean isSlotFinalized(final UInt64 slot) {
        return finalizedCheckpointOverride
            .map(checkpoint -> slot.isLessThanOrEqualTo(checkpoint.getEpochStartSlot(spec)))
            .orElseGet(() -> super.isSlotFinalized(slot));
      }

      @Override
      public boolean isBeforeFinalizedSlot(final UInt64 slot) {
        return finalizedCheckpointOverride
            .map(checkpoint -> slot.isLessThan(checkpoint.getEpochStartSlot(spec)))
            .orElseGet(() -> super.isBeforeFinalizedSlot(slot));
      }

      @Override
      public boolean currentFinalizedCheckpointIsAncestorOfBlock(
          final UInt64 blockSlot, final Bytes32 blockParentRoot) {
        if (finalizedCheckpointOverride.isEmpty()) {
          return super.currentFinalizedCheckpointIsAncestorOfBlock(blockSlot, blockParentRoot);
        }
        // The production helper reads the finalized checkpoint from Store, but ref-test
        // gives a fake checkpoint that cannot be committed there given that it doesn't
        // have a block root.
        // We preserve the production ancestry rule while substituting the fixture's
        // checkpoint root.
        final Checkpoint finalizedCheckpoint = finalizedCheckpointOverride.get();
        if (blockSlot.isLessThanOrEqualTo(finalizedCheckpoint.getEpochStartSlot(spec))) {
          return false;
        }
        return spec.getAncestor(
                getForkChoiceStrategy(),
                blockParentRoot,
                finalizedCheckpoint.getEpochStartSlot(spec))
            .map(ancestorRoot -> ancestorRoot.equals(finalizedCheckpoint.getRoot()))
            .orElse(false);
      }
    };
  }

  /**
   * Adjusts the expected result of a message for a block whose parent was successfully imported
   * from the fixture and then pruned, because it conflicts with the finalized checkpoint. The spec
   * keeps such blocks and rejects the message, whereas Teku no longer knows the parent and so
   * ignores the message. The fixtures allow for this: see {@code setup_store_with_finalized_fork}
   * in consensus-specs. A rejection expected for any other reason still applies.
   */
  String getExpectedResultForParent(
      final String expected, final String reason, final Bytes32 parentRoot) {
    final boolean isFinalizedAncestryRejection =
        expected.equals("reject")
            && reason != null
            && reason.startsWith(FINALIZED_CHECKPOINT_NOT_ANCESTOR_REASON);
    final boolean isParentPruned =
        importedBlockRoots.contains(parentRoot) && !recentChainData.containsBlock(parentRoot);
    return isFinalizedAncestryRejection && isParentPruned ? "ignore" : expected;
  }

  static void assertValidationResult(
      final String messageDesc, final String expected, final InternalValidationResult result) {
    switch (expected) {
      case "valid" ->
          assertThat(result.code())
              .describedAs(
                  "Expected %s to be valid but got %s: %s",
                  messageDesc, result.code(), result.getDescription().orElse(""))
              .isEqualTo(ValidationResultCode.ACCEPT);
      case "reject" ->
          assertThat(result.code())
              .describedAs(
                  "Expected %s to be rejected but got %s: %s",
                  messageDesc, result.code(), result.getDescription().orElse(""))
              .isEqualTo(ValidationResultCode.REJECT);
      case "ignore" ->
          assertThat(result.code())
              .describedAs(
                  "Expected %s to be ignored but got %s: %s",
                  messageDesc, result.code(), result.getDescription().orElse(""))
              .isIn(ValidationResultCode.IGNORE, ValidationResultCode.SAVE_FOR_FUTURE);
      default ->
          throw new AssertionError(
              "Unexpected expected value: " + expected + " for: " + messageDesc);
    }
  }

  @SuppressWarnings("unused")
  @JsonIgnoreProperties(ignoreUnknown = true)
  static final class FinalizedCheckpoint {

    @JsonProperty(value = "epoch", required = true)
    private long epoch;

    @JsonProperty(value = "root")
    private String root;

    @JsonProperty(value = "block")
    private String block;

    public String getBlock() {
      return block;
    }

    public Checkpoint toCheckpoint(final TestDefinition testDefinition, final Spec spec) {
      final Bytes32 checkpointRoot;
      if (root != null) {
        checkpointRoot = Bytes32.fromHexString(root);
      } else if (block != null) {
        final SignedBeaconBlock signedBlock =
            loadSsz(testDefinition, block + ".ssz_snappy", spec::deserializeSignedBeaconBlock);
        checkpointRoot = signedBlock.getRoot();
      } else {
        throw new IllegalStateException(
            "finalized_checkpoint must specify either 'root' or 'block'");
      }
      return new Checkpoint(UInt64.valueOf(epoch), checkpointRoot);
    }
  }

  @SuppressWarnings("unused")
  static final class BlockEntry {

    @JsonProperty(value = "block", required = true)
    private String block;

    public String getBlock() {
      return block;
    }
  }
}
