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
import static tech.pegasys.teku.reference.TestDataUtils.loadSsz;
import static tech.pegasys.teku.reference.TestDataUtils.loadStateFromSsz;
import static tech.pegasys.teku.reference.TestDataUtils.loadYaml;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.time.SystemTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers.DataColumnSidecarTopicHandler.TopicSubnetIdAwareOperationProcessor;
import tech.pegasys.teku.reference.BlsSetting;
import tech.pegasys.teku.reference.KzgRetriever;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecarSchema;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.results.BlockImportResult;
import tech.pegasys.teku.spec.logic.versions.deneb.helpers.MiscHelpersDeneb;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsFulu;
import tech.pegasys.teku.statetransition.datacolumns.BlobKzgCommitmentsProvider;
import tech.pegasys.teku.statetransition.validation.BlockBroadcastValidator;
import tech.pegasys.teku.statetransition.validation.DataColumnSidecarGossipValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.store.UpdatableStore;

public class GossipDataColumnSidecarTestExecutor implements TestExecutor {

  private static final int BLOB_KZG_COMMITMENTS_CACHE_SIZE = 16;

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {

    final GossipDataColumnSidecarMetaData metaData =
        loadYaml(testDefinition, "meta.yaml", GossipDataColumnSidecarMetaData.class);
    final boolean signatureVerificationDisabled = metaData.getBlsSetting() == BlsSetting.IGNORED;
    final Spec spec = testDefinition.getSpec(!signatureVerificationDisabled);
    final BeaconState state = loadStateFromSsz(testDefinition, "state.ssz_snappy");
    final DataColumnSidecarSchema<DataColumnSidecar> dataColumnSidecarSchema =
        SchemaDefinitionsFulu.required(spec.atSlot(state.getSlot()).getSchemaDefinitions())
            .getDataColumnSidecarSchema();

    final List<BlockEntryAndBlock> blocks =
        metaData.getBlocks().stream()
            .map(
                blockEntry ->
                    new BlockEntryAndBlock(
                        blockEntry,
                        loadSsz(
                            testDefinition,
                            blockEntry.getBlock() + ".ssz_snappy",
                            spec::deserializeSignedBeaconBlock)))
            .toList();

    final GossipTestContext ctx =
        GossipTestContext.create(
            spec,
            state,
            blocks.stream()
                .filter(blockEntryAndBlock -> !blockEntryAndBlock.blockEntry().isFailed())
                .map(BlockEntryAndBlock::block)
                .toList());

    final Map<Bytes32, BlockImportResult> invalidBlockRoots = new HashMap<>();

    for (final BlockEntryAndBlock blockEntryAndBlock : blocks) {
      final GossipDataColumnSidecarMetaData.BlockEntry blockEntry = blockEntryAndBlock.blockEntry();
      final SignedBeaconBlock block = blockEntryAndBlock.block();
      if (block.getRoot().equals(ctx.anchorPoint.getRoot())) {
        continue;
      }
      ctx.forkChoice.onTick(
          spec.computeTimeMillisAtSlot(block.getSlot(), ctx.recentChainData.getGenesisTimeMillis()),
          Optional.empty());
      final BlockImportResult importResult =
          safeJoin(
              ctx.forkChoice.onBlock(
                  block, Optional.empty(), BlockBroadcastValidator.NOOP, ctx.executionLayer));
      if (blockEntry.isFailed()) {
        // The block has been seen but is recorded as invalid, so sidecars for it (Gloas) or whose
        // parent it is (Fulu) are rejected rather than deferred.
        invalidBlockRoots.put(
            block.getRoot(), BlockImportResult.FAILED_DESCENDANT_OF_INVALID_BLOCK);
      } else {
        assertThat(importResult.isSuccessful())
            .describedAs("Expected setup block %s to import successfully", blockEntry.getBlock())
            .isTrue();
        ctx.recordImportedBlock(block);
      }
    }

    Optional<Checkpoint> customFinalizedCheckpoint = Optional.empty();
    if (metaData.getFinalizedCheckpoint() != null) {
      final GossipTestContext.FinalizedCheckpoint finalizedCheckpoint =
          metaData.getFinalizedCheckpoint();
      if (finalizedCheckpoint.getBlock() != null) {
        final Checkpoint checkpoint = finalizedCheckpoint.toCheckpoint(testDefinition, spec);
        final UpdatableStore.StoreTransaction tx = ctx.recentChainData.startStoreTransaction();
        tx.setFinalizedCheckpoint(checkpoint, false);
        safeJoin(tx.commit());
      } else {
        // A finalized checkpoint given as a raw root is not backed by a block in the store, so it
        // cannot be committed there. It is applied through the test GossipValidationHelper instead.
        customFinalizedCheckpoint =
            Optional.of(finalizedCheckpoint.toCheckpoint(testDefinition, spec));
      }
    }

    // The validator sees each message's current_time_ms, which may be earlier than the store's
    // time: blocks are imported after their slot starts and the store's time only moves forward.
    final UInt64[] validationTimeMs = {UInt64.ZERO};
    final GossipValidationHelper gossipValidationHelper =
        GossipTestContext.createGossipValidationHelper(
            spec,
            ctx.recentChainData,
            ctx.metricsSystem,
            customFinalizedCheckpoint,
            () -> validationTimeMs[0]);

    // The test spec ships with a NoOpKZG that accepts every proof, so load a real trusted setup to
    // exercise the kzg proof rule.
    MiscHelpersDeneb.required(spec.atSlot(state.getSlot()).miscHelpers())
        .setKzg(KzgRetriever.getKzgWithLoadedTrustedSetup(testDefinition.getConfigName()));

    final DataColumnSidecarGossipValidator dataColumnSidecarValidator =
        DataColumnSidecarGossipValidator.create(
            spec,
            invalidBlockRoots,
            gossipValidationHelper,
            new BlobKzgCommitmentsProvider(
                spec, ctx.combinedChainDataClient, BLOB_KZG_COMMITMENTS_CACHE_SIZE),
            ctx.metricsSystem,
            new SystemTimeProvider());
    // The validator does not own the subnet rule: in production it is enforced per gossip topic by
    // DataColumnSidecarTopicHandler.TopicSubnetIdAwareOperationProcessor, so the same component is
    // used here.
    final OperationProcessor<DataColumnSidecar> validatorProcessor =
        (dataColumnSidecar, arrivalTimestamp) ->
            dataColumnSidecarValidator.validate(dataColumnSidecar);

    for (final GossipDataColumnSidecarMetaData.Message message : metaData.getMessages()) {
      final UInt64 messageTimeMs = UInt64.valueOf(message.getCurrentTimeMs());
      validationTimeMs[0] = messageTimeMs;
      ctx.forkChoice.onTick(messageTimeMs, Optional.empty());

      final DataColumnSidecar dataColumnSidecar =
          loadSsz(
              testDefinition,
              message.getMessage() + ".ssz_snappy",
              dataColumnSidecarSchema::sszDeserialize);

      final OperationProcessor<DataColumnSidecar> processor =
          message.getSubnetId() == null
              ? validatorProcessor
              : new TopicSubnetIdAwareOperationProcessor(
                  spec, message.getSubnetId(), validatorProcessor);
      final InternalValidationResult result =
          safeJoin(processor.process(dataColumnSidecar, Optional.empty()));

      GossipTestContext.assertValidationResult(
          "data column sidecar " + message.getMessage(),
          // Sidecars have no block header, and so no parent root, since Gloas
          dataColumnSidecar
              .getMaybeSignedBlockHeader()
              .map(
                  header ->
                      ctx.getExpectedResultForParent(
                          message.getExpected(),
                          message.getReason(),
                          header.getMessage().getParentRoot()))
              .orElse(message.getExpected()),
          result);
    }
  }

  @SuppressWarnings("unused")
  @JsonIgnoreProperties(ignoreUnknown = true)
  private static class GossipDataColumnSidecarMetaData {

    @JsonProperty(value = "topic", required = true)
    private String topic;

    @JsonProperty(value = "blocks", required = true)
    private List<BlockEntry> blocks;

    @JsonProperty(value = "messages", required = true)
    private List<Message> messages;

    @JsonProperty(value = "bls_setting", required = false, defaultValue = "0")
    private int blsSetting;

    @JsonProperty(value = "finalized_checkpoint", required = false)
    private GossipTestContext.FinalizedCheckpoint finalizedCheckpoint;

    public List<BlockEntry> getBlocks() {
      return blocks;
    }

    public List<Message> getMessages() {
      return messages;
    }

    public BlsSetting getBlsSetting() {
      return BlsSetting.forCode(blsSetting);
    }

    public GossipTestContext.FinalizedCheckpoint getFinalizedCheckpoint() {
      return finalizedCheckpoint;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class BlockEntry {

      @JsonProperty(value = "block", required = true)
      private String block;

      @JsonProperty(value = "failed", required = false, defaultValue = "false")
      private boolean failed;

      public String getBlock() {
        return block;
      }

      public boolean isFailed() {
        return failed;
      }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class Message {

      @JsonProperty(value = "subnet_id", required = false)
      private Integer subnetId;

      @JsonProperty(value = "current_time_ms", required = true)
      private long currentTimeMs;

      @JsonProperty(value = "message", required = true)
      private String message;

      @JsonProperty(value = "expected", required = true)
      private String expected;

      @JsonProperty(value = "reason", required = false)
      private String reason;

      public String getReason() {
        return reason;
      }

      public Integer getSubnetId() {
        return subnetId;
      }

      public long getCurrentTimeMs() {
        return currentTimeMs;
      }

      public String getMessage() {
        return message;
      }

      public String getExpected() {
        return expected;
      }
    }
  }

  private record BlockEntryAndBlock(
      GossipDataColumnSidecarMetaData.BlockEntry blockEntry, SignedBeaconBlock block) {}
}
