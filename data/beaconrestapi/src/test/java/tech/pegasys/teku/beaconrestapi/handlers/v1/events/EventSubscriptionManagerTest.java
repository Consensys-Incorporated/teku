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

package tech.pegasys.teku.beaconrestapi.handlers.v1.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.javalin.http.Context;
import io.javalin.http.sse.SseClient;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.api.ChainDataProvider;
import tech.pegasys.teku.api.ConfigProvider;
import tech.pegasys.teku.api.NodeDataProvider;
import tech.pegasys.teku.api.SyncDataProvider;
import tech.pegasys.teku.beacon.sync.events.SyncState;
import tech.pegasys.teku.beaconrestapi.handlers.v1.events.PayloadAttributesEvent.Data;
import tech.pegasys.teku.beaconrestapi.handlers.v1.events.PayloadAttributesEvent.PayloadAttributes;
import tech.pegasys.teku.beaconrestapi.handlers.v1.events.PayloadAttributesEvent.PayloadAttributesData;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoicePayloadStatus;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientFinalityUpdate;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientOptimisticUpdate;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.SignedContributionAndProof;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.executionlayer.ForkChoiceState;
import tech.pegasys.teku.spec.executionlayer.PayloadBuildingAttributes;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoiceUpdatedResultSubscriber.ForkChoiceUpdatedResultNotification;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.api.ReorgContext;

public class EventSubscriptionManagerTest {
  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final SpecConfig specConfig = spec.getGenesisSpecConfig();
  private final DataStructureUtil data = new DataStructureUtil(spec);
  protected final NodeDataProvider nodeDataProvider = mock(NodeDataProvider.class);
  protected final ChainDataProvider chainDataProvider = mock(ChainDataProvider.class);
  protected final SyncDataProvider syncDataProvider = mock(SyncDataProvider.class);
  private final ConfigProvider configProvider = new ConfigProvider(spec);
  // chain reorg fields
  private final UInt64 slot = UInt64.valueOf("1024100");
  private final UInt64 epoch = spec.computeEpochAtSlot(slot);
  private final UInt64 depth = UInt64.valueOf(100);
  private final ChainReorgEvent chainReorgEvent =
      new ChainReorgEvent(
          slot,
          depth,
          data.randomBytes32(),
          data.randomBytes32(),
          data.randomBytes32(),
          data.randomBytes32(),
          epoch,
          false);

  private final HeadEvent headEvent =
      new HeadEvent(
          slot,
          data.randomBytes32(),
          data.randomBytes32(),
          false,
          true,
          data.randomBytes32(),
          data.randomBytes32());
  private final HeadV2Event headV2Event =
      HeadV2Event.create(
          SpecMilestone.GLOAS,
          slot,
          headEvent.getData().getBlock(),
          headEvent.getData().getState(),
          false,
          true,
          headEvent.getData().getPreviousDutyDependentRoot(),
          headEvent.getData().getCurrentDutyDependentRoot(),
          ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL);
  private final SignedContributionAndProof contributionAndProof =
      data.randomSignedContributionAndProof(0L);

  private final FinalizedCheckpointEvent sampleCheckpointEvent =
      new FinalizedCheckpointEvent(data.randomBytes32(), data.randomBytes32(), epoch, false);

  private final FastConfirmationEvent sampleFastConfirmationEvent =
      new FastConfirmationEvent(data.randomBytes32(), data.randomUInt64(), data.randomUInt64());

  private final SyncState sampleSyncState = SyncState.IN_SYNC;
  private final SignedBeaconBlock sampleBlock = data.randomSignedBeaconBlock(0);
  private final BlobSidecar sampleBlobSidecar = data.randomBlobSidecar();
  private final DataColumnSidecar sampleDataColumnSidecar = data.randomDataColumnSidecar();
  private final Attestation sampleAttestation = data.randomAttestation(0);
  private final SingleAttestation singleAttestation = data.randomSingleAttestation();

  private final AttesterSlashing sampleAttesterSlashing =
      spec.getGenesisSchemaDefinitions()
          .getAttesterSlashingSchema()
          .create(data.randomIndexedAttestation(), data.randomIndexedAttestation());

  private final ProposerSlashing sampleProposerSlashing =
      new ProposerSlashing(
          data.randomSignedBeaconBlockHeader(), data.randomSignedBeaconBlockHeader());
  private final SignedVoluntaryExit sampleVoluntaryExit = data.randomSignedVoluntaryExit();
  private final SignedBlsToExecutionChange sampleBlsToExecutionChange =
      data.randomSignedBlsToExecutionChange();
  final PayloadBuildingAttributes samplePayloadAttributes =
      data.randomPayloadBuildingAttributes(true);
  final PayloadAttributesData samplePayloadAttributesData =
      new PayloadAttributesData(
          SpecMilestone.GLOAS,
          new Data(
              samplePayloadAttributes.proposalSlot(),
              samplePayloadAttributes.parentBeaconBlock().blockRoot(),
              Optional.empty(),
              data.randomBytes32(),
              Optional.empty(),
              Optional.empty(),
              samplePayloadAttributes.proposerIndex(),
              new PayloadAttributes(
                  samplePayloadAttributes.timestamp(),
                  samplePayloadAttributes.prevRandao(),
                  samplePayloadAttributes.feeRecipient(),
                  samplePayloadAttributes.withdrawals(),
                  Optional.of(samplePayloadAttributes.parentBeaconBlock().blockRoot()),
                  Optional.of(samplePayloadAttributes.proposalSlot()),
                  Optional.of(samplePayloadAttributes.targetGasLimit()))));
  final ForkChoiceUpdatedResultNotification forkChoiceUpdatedResultNotification =
      new ForkChoiceUpdatedResultNotification(
          new ForkChoiceState(
              ForkChoiceNode.createBase(data.randomBytes32()),
              data.randomSlot(),
              data.randomUInt64(),
              samplePayloadAttributesData.data().parentExecutionBlockHash(),
              data.randomBytes32(),
              data.randomBytes32(),
              false),
          Optional.of(samplePayloadAttributes),
          false,
          new SafeFuture<>());
  private final SignedExecutionPayloadEnvelope sampleExecutionPayload =
      data.randomSignedExecutionPayloadEnvelope(0);
  private final SignedExecutionPayloadBid sampleExecutionPayloadBid =
      data.randomSignedExecutionPayloadBid();
  private final PayloadAttestationMessage samplePayloadAttestationMessage =
      data.randomPayloadAttestationMessage();
  private final SignedProposerPreferences sampleProposerPreferences =
      data.randomSignedProposerPreferences();

  private final AsyncContext async = mock(AsyncContext.class);
  private final EventChannels channels = mock(EventChannels.class);
  private final HttpServletRequest req = mock(HttpServletRequest.class);
  private final HttpServletResponse res = mock(HttpServletResponse.class);
  private final TestServletOutputStream outputStream = new TestServletOutputStream();
  private final Context ctx = new StubContext(req, res);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();
  private SseClient client1;

  private EventSubscriptionManager manager;

  @BeforeEach
  void setup() throws IOException {
    when(req.getAsyncContext()).thenReturn(async);
    when(async.getResponse()).thenReturn(res);
    when(res.getOutputStream()).thenReturn(outputStream);
    manager =
        new EventSubscriptionManager(
            spec,
            nodeDataProvider,
            chainDataProvider,
            syncDataProvider,
            configProvider,
            asyncRunner,
            channels,
            StubTimeProvider.withTimeInMillis(1000),
            10);
    client1 = new SseClient(ctx);
  }

  @Test
  void shouldPropagateReorgMessages() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=chain_reorg");
    manager.registerClient(client1);

    triggerReorgEvent();
    checkEvent("chain_reorg", chainReorgEvent);
  }

  @Test
  void shouldPropagateHeadEvent() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerHeadEvent();
    checkEvent("head", headEvent);
  }

  @Test
  void shouldPropagateHeadV2Event() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=head_v2");
    manager.registerClient(client1);

    triggerHeadV2Event();
    checkEvent("head_v2", headV2Event);
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
    assertThat(outputStream.getString()).contains("\"payload_status\":\"full\"");
    assertThat(outputStream.getString()).contains("\"current_epoch_dependent_root\"");
    assertThat(outputStream.getString()).contains("\"next_epoch_dependent_root\"");
  }

  @Test
  void shouldPropagateHeadV2EventAsFullBeforeGloas() throws IOException {
    // fork choice reports every pre-Gloas head as a pending node, but a pre-Gloas block always
    // carries its execution payload, so the event has to report it as full
    manager =
        new EventSubscriptionManager(
            TestSpecFactory.createMinimalPhase0(),
            nodeDataProvider,
            chainDataProvider,
            syncDataProvider,
            configProvider,
            asyncRunner,
            channels,
            StubTimeProvider.withTimeInMillis(1000),
            10);
    when(req.getQueryString()).thenReturn("&topics=head_v2");
    manager.registerClient(client1);

    manager.chainHeadUpdated(
        headV2Event.getData().data().slot(),
        headV2Event.getData().data().state(),
        headV2Event.getData().data().block(),
        false,
        true,
        headV2Event.getData().data().currentEpochDependentRoot(),
        headV2Event.getData().data().nextEpochDependentRoot(),
        Optional.of(ForkChoicePayloadStatus.PAYLOAD_STATUS_PENDING),
        Optional.empty());
    asyncRunner.executeQueuedActions();

    assertThat(outputStream.getString()).contains("\"version\":\"phase0\"");
    assertThat(outputStream.getString()).contains("\"payload_status\":\"full\"");
  }

  @Test
  void shouldPropagateContributions() {
    when(req.getQueryString()).thenReturn("&topics=contribution_and_proof");
    manager.registerClient(client1);

    triggerContributionEvent();
    final String eventString = outputStream.getString();
    assertThat(eventString).contains("event: contribution_and_proof\n");
  }

  @Test
  void shouldNotPropagateChainReorgForPayloadReorg() {
    when(req.getQueryString()).thenReturn("&topics=chain_reorg,head");
    manager.registerClient(client1);

    manager.chainHeadUpdated(
        headEvent.getData().getSlot(),
        headEvent.getData().getState(),
        headEvent.getData().getBlock(),
        false,
        false,
        headEvent.getData().getPreviousDutyDependentRoot(),
        headEvent.getData().getCurrentDutyDependentRoot(),
        Optional.of(ForkChoicePayloadStatus.PAYLOAD_STATUS_EMPTY),
        Optional.of(
            ReorgContext.payloadReorg(
                headEvent.getData().getBlock(),
                headEvent.getData().getSlot(),
                headEvent.getData().getState(),
                Bytes32.random(),
                Bytes32.random())));
    asyncRunner.executeQueuedActions();

    final List<String> events = outputStream.getEvents();
    assertThat(events).hasSize(1);
    assertThat(events.get(0)).contains("event: head\n");
  }

  @Test
  void shouldPropagateHeadAndReorg() {
    when(req.getQueryString()).thenReturn("&topics=chain_reorg,head");
    manager.registerClient(client1);

    triggerReorgEvent();
    final List<String> events = outputStream.getEvents();
    assertThat(events.get(0)).contains("event: chain_reorg\n");
    assertThat(events.get(1)).contains("event: head\n");
  }

  @Test
  void shouldPropagateMultipleMessagesIfSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=chain_reorg,finalized_checkpoint");
    manager.registerClient(client1);

    triggerFinalizedCheckpointEvent();
    triggerReorgEvent();
    assertThat(outputStream.countEvents()).isEqualTo(2);
  }

  @Test
  void shouldPropagateFinalizedCheckpointMessages() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=finalized_checkpoint");
    manager.registerClient(client1);
    when(chainDataProvider.getStateRootFromBlockRoot(sampleCheckpointEvent.getData().block))
        .thenReturn(Optional.of(sampleCheckpointEvent.getData().state));

    triggerFinalizedCheckpointEvent();
    checkEvent("finalized_checkpoint", sampleCheckpointEvent);
  }

  @Test
  void shouldPropagateFastConfirmationMessages() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=fast_confirmation");
    manager.registerClient(client1);

    triggerFastConfirmationEvent();
    checkEvent("fast_confirmation", sampleFastConfirmationEvent);
  }

  @Test
  void shouldPropagateSyncState() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=sync_state");
    manager.registerClient(client1);

    triggerSyncStateEvent();
    checkEvent("sync_state", new SyncStateChangeEvent(sampleSyncState.name()));
  }

  @Test
  void shouldPropagateBlock() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=block");
    manager.registerClient(client1);

    triggerBlockEvent();
    checkEvent("block", new BlockEvent(sampleBlock, false));
  }

  @Test
  void shouldPropagateBlockGossip() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=block_gossip");
    manager.registerClient(client1);

    triggerBlockGossipEvent();
    checkEvent("block_gossip", new BlockGossipEvent(sampleBlock));
  }

  @Test
  void shouldPropagateBlobSidecar() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=blob_sidecar");
    manager.registerClient(client1);

    triggerBlobSidecarEvent();
    checkEvent("blob_sidecar", BlobSidecarEvent.create(spec, sampleBlobSidecar));
  }

  @Test
  void shouldPropagateDataColumnSidecar() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=data_column_sidecar");
    manager.registerClient(client1);

    triggerDataColumnSidecarEvent();

    checkEvent("data_column_sidecar", DataColumnSidecarEvent.create(sampleDataColumnSidecar));
  }

  @Test
  void shouldPropagatePayloadAttributes() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=payload_attributes");
    manager.registerClient(client1);

    triggerPayloadAttributesEvent();
    checkEvent(
        "payload_attributes",
        PayloadAttributesEvent.create(
            samplePayloadAttributesData.milestone(),
            samplePayloadAttributes,
            forkChoiceUpdatedResultNotification.forkChoiceState()));
  }

  @Test
  void shouldIncludeGloasFieldsInPayloadAttributesEventForGloas() throws JsonProcessingException {
    final Bytes32 safeExecutionBlockHash = data.randomBytes32();
    final Bytes32 finalizedExecutionBlockHash = data.randomBytes32();

    final String result =
        serialize(
            PayloadAttributesEvent.create(
                SpecMilestone.GLOAS,
                samplePayloadAttributes,
                forkChoiceState(safeExecutionBlockHash, finalizedExecutionBlockHash)));

    assertThat(result)
        .contains(String.format("\"safe_block_hash\":\"%s\"", safeExecutionBlockHash))
        .contains(String.format("\"finalized_block_hash\":\"%s\"", finalizedExecutionBlockHash))
        .contains(String.format("\"slot_number\":\"%s\"", samplePayloadAttributes.proposalSlot()))
        .contains(
            String.format("\"target_gas_limit\":\"%s\"", samplePayloadAttributes.targetGasLimit()));
  }

  @Test
  void shouldNotIncludeGloasFieldsInPayloadAttributesEventForDeneb()
      throws JsonProcessingException {
    final String result =
        serialize(
            PayloadAttributesEvent.create(
                SpecMilestone.DENEB,
                samplePayloadAttributes,
                forkChoiceState(data.randomBytes32(), data.randomBytes32())));

    assertThat(result)
        .doesNotContain("safe_block_hash")
        .doesNotContain("finalized_block_hash")
        .doesNotContain("slot_number")
        .doesNotContain("target_gas_limit");
  }

  @Test
  void shouldIncludeBuilderBidIdentityInBlockEventForGloas() throws JsonProcessingException {
    final ExecutionPayloadBid bid =
        sampleBlock
            .getMessage()
            .getBody()
            .getOptionalSignedExecutionPayloadBid()
            .orElseThrow()
            .getMessage();

    final String result = serialize(new BlockEvent(sampleBlock, false));

    assertThat(result)
        .contains(String.format("\"builder_index\":\"%s\"", bid.getBuilderIndex()))
        .contains(String.format("\"block_hash\":\"%s\"", bid.getBlockHash()));
  }

  @Test
  void shouldIncludeSelfBuildBuilderIndexInBlockEvent() throws JsonProcessingException {
    final UInt64 slot = UInt64.ONE;
    final ExecutionPayloadBid selfBuiltBid =
        data.randomExecutionPayloadBid(slot, BUILDER_INDEX_SELF_BUILD);
    final SignedExecutionPayloadBid signedSelfBuiltBid =
        SchemaDefinitionsGloas.required(spec.getGenesisSchemaDefinitions())
            .getSignedExecutionPayloadBidSchema()
            .create(selfBuiltBid, data.randomSignature());
    final SignedBeaconBlock selfBuiltBlock =
        data.signedBlock(
            data.randomBeaconBlock(
                slot,
                data.randomBeaconBlockBody(
                    slot, builder -> builder.signedExecutionPayloadBid(signedSelfBuiltBid))));

    final String result = serialize(new BlockEvent(selfBuiltBlock, false));

    assertThat(result)
        .contains(String.format("\"builder_index\":\"%s\"", BUILDER_INDEX_SELF_BUILD))
        .contains(String.format("\"block_hash\":\"%s\"", selfBuiltBid.getBlockHash()));
  }

  @Test
  void shouldNotIncludeBuilderBidIdentityInBlockEventBeforeGloas() throws JsonProcessingException {
    final SignedBeaconBlock denebBlock =
        new DataStructureUtil(TestSpecFactory.createMinimalDeneb()).randomSignedBeaconBlock(1);

    final String result = serialize(new BlockEvent(denebBlock, false));

    assertThat(result).doesNotContain("builder_index").doesNotContain("block_hash");
  }

  @Test
  void shouldIncludeParentBlockNumberInPayloadAttributesEventForDeneb()
      throws JsonProcessingException {
    final UInt64 denebHeadExecutionBlockNumber = UInt64.valueOf(123_456L);
    final ForkChoiceState denebForkChoiceState =
        new ForkChoiceState(
            ForkChoiceNode.createBase(data.randomBytes32()),
            data.randomSlot(),
            denebHeadExecutionBlockNumber,
            samplePayloadAttributesData.data().parentExecutionBlockHash(),
            data.randomBytes32(),
            data.randomBytes32(),
            false);

    final PayloadAttributesEvent denebPayloadAttributesEvent =
        PayloadAttributesEvent.create(
            SpecMilestone.DENEB, samplePayloadAttributes, denebForkChoiceState);

    final String result =
        JsonUtil.serialize(
            denebPayloadAttributesEvent.getData(),
            denebPayloadAttributesEvent.getJsonTypeDefinition());

    assertThat(result)
        .contains(String.format("\"parent_block_number\":\"%s\"", denebHeadExecutionBlockNumber));
  }

  @Test
  void shouldNotIncludeParentBlockNumberInPayloadAttributesEventForGloas()
      throws JsonProcessingException {
    final UInt64 headExecutionBlockNumber = UInt64.valueOf(123_456L);
    final ForkChoiceState gloasForkChoiceState =
        new ForkChoiceState(
            ForkChoiceNode.createBase(data.randomBytes32()),
            data.randomSlot(),
            headExecutionBlockNumber,
            samplePayloadAttributesData.data().parentExecutionBlockHash(),
            data.randomBytes32(),
            data.randomBytes32(),
            false);

    final PayloadAttributesEvent gloasPayloadAttributesEvent =
        PayloadAttributesEvent.create(
            SpecMilestone.GLOAS, samplePayloadAttributes, gloasForkChoiceState);

    final String result =
        JsonUtil.serialize(
            gloasPayloadAttributesEvent.getData(),
            gloasPayloadAttributesEvent.getJsonTypeDefinition());

    assertThat(result)
        .doesNotContain(String.format("\"parent_block_number\":\"%s\"", headExecutionBlockNumber));
  }

  @Test
  void shouldPropagateAttestation() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=attestation");
    manager.registerClient(client1);

    triggerAttestationEvent();
    checkEvent("attestation", new AttestationEvent(sampleAttestation));
  }

  @Test
  void shouldPropagateSingleAttestation() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=single_attestation");
    manager.registerClient(client1);

    triggerSingleAttestationEvent();
    checkEvent("single_attestation", new SingleAttestationEvent(singleAttestation));
  }

  @Test
  void shouldPropagateAttesterSlashing() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=attester_slashing");
    manager.registerClient(client1);
    triggerAttesterSlashingEvent();
    checkEvent("attester_slashing", new AttesterSlashingEvent(sampleAttesterSlashing));
  }

  @Test
  void shouldNotGetAttesterSlashingIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerAttesterSlashingEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldPropagateProposerSlashing() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=proposer_slashing");
    manager.registerClient(client1);
    triggerProposerSlashingEvent();
    checkEvent("proposer_slashing", new ProposerSlashingEvent(sampleProposerSlashing));
  }

  @Test
  void shouldNotGetProposerSlashingIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerProposerSlashingEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldPropagateVoluntaryExit() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=voluntary_exit");
    manager.registerClient(client1);

    triggerVoluntaryExitEvent();
    checkEvent("voluntary_exit", new VoluntaryExitEvent(sampleVoluntaryExit));
  }

  @Test
  void shouldNotGetFinalizedCheckpointIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);
    triggerFinalizedCheckpointEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetReorgIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=finalized_checkpoint");
    manager.registerClient(client1);

    triggerReorgEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetHeadIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=finalized_checkpoint");
    manager.registerClient(client1);

    triggerHeadEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetBlockIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerBlockEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetBlobSidecarIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerBlobSidecarEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetAttestationIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerAttestationEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldNotGetVoluntaryExitIfNotSubscribed() {
    when(req.getQueryString()).thenReturn("&topics=head");
    manager.registerClient(client1);

    triggerVoluntaryExitEvent();
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldPropagateBlsToExecutionChanges() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=bls_to_execution_change");
    manager.registerClient(client1);

    triggerBlsToExecutionChangeEvent(InternalValidationResult.ACCEPT);
    checkEvent(
        "bls_to_execution_change", new BlsToExecutionChangeEvent(sampleBlsToExecutionChange));
  }

  @Test
  void shouldNotPropagateInvalidBlsToExecutionChanges() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=bls_to_execution_change");
    manager.registerClient(client1);

    triggerBlsToExecutionChangeEvent(InternalValidationResult.reject("invalid"));
    assertThat(outputStream.countEvents()).isEqualTo(0);
  }

  @Test
  void shouldPropagateExecutionPayload() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=execution_payload");
    manager.registerClient(client1);

    triggerExecutionPayloadEvent();
    checkEvent("execution_payload", new ExecutionPayloadEvent(sampleExecutionPayload, false));
  }

  @Test
  void shouldPropagateExecutionPayloadGossip() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=execution_payload_gossip");
    manager.registerClient(client1);

    triggerExecutionPayloadGossipEvent();
    checkEvent("execution_payload_gossip", new ExecutionPayloadGossipEvent(sampleExecutionPayload));
  }

  @Test
  void shouldPropagateExecutionPayloadAvailable() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=execution_payload_available");
    manager.registerClient(client1);

    triggerExecutionPayloadAvailableEvent();
    checkEvent(
        "execution_payload_available",
        new ExecutionPayloadAvailableEvent(
            sampleExecutionPayload.getSlot(), sampleExecutionPayload.getBeaconBlockRoot()));
  }

  @Test
  void shouldPropagateExecutionPayloadBid() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=execution_payload_bid");
    manager.registerClient(client1);

    triggerExecutionPayloadBidEvent();
    checkEvent(
        "execution_payload_bid",
        new ExecutionPayloadBidEvent(SpecMilestone.GLOAS, sampleExecutionPayloadBid));
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
  }

  @Test
  void shouldPropagateLightClientFinalityUpdate() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=light_client_finality_update");
    manager.registerClient(client1);
    final LightClientFinalityUpdate finalityUpdate =
        data.randomLightClientFinalityUpdate(UInt64.valueOf(9), UInt64.valueOf(8));
    final ArgumentCaptor<Consumer<LightClientFinalityUpdate>> subscriber = ArgumentCaptor.captor();
    verify(chainDataProvider).subscribeToNewLightClientFinalityUpdates(subscriber.capture());

    subscriber.getValue().accept(finalityUpdate);
    asyncRunner.executeQueuedActions();

    checkEvent(
        "light_client_finality_update",
        new LightClientFinalityUpdateEvent(SpecMilestone.GLOAS, finalityUpdate));
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
  }

  @Test
  void shouldPropagateLightClientOptimisticUpdate() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=light_client_optimistic_update");
    manager.registerClient(client1);
    final LightClientOptimisticUpdate optimisticUpdate =
        data.randomLightClientOptimisticUpdate(UInt64.valueOf(9));
    final ArgumentCaptor<Consumer<LightClientOptimisticUpdate>> subscriber =
        ArgumentCaptor.captor();
    verify(chainDataProvider).subscribeToNewLightClientOptimisticUpdates(subscriber.capture());

    subscriber.getValue().accept(optimisticUpdate);
    asyncRunner.executeQueuedActions();

    checkEvent(
        "light_client_optimistic_update",
        new LightClientOptimisticUpdateEvent(SpecMilestone.GLOAS, optimisticUpdate));
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
  }

  @Test
  void shouldPropagatePayloadAttestationMessage() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=payload_attestation_message");
    manager.registerClient(client1);

    triggerPayloadAttestationMessageEvent();
    checkEvent(
        "payload_attestation_message",
        new PayloadAttestationMessageEvent(SpecMilestone.GLOAS, samplePayloadAttestationMessage));
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
  }

  @Test
  void shouldPropagateProposerPreferences() throws IOException {
    when(req.getQueryString()).thenReturn("&topics=proposer_preferences");
    manager.registerClient(client1);

    triggerProposerPreferencesEvent();
    checkEvent(
        "proposer_preferences",
        new ProposerPreferencesEvent(SpecMilestone.GLOAS, sampleProposerPreferences));
    assertThat(outputStream.getString()).contains("\"version\":\"gloas\"");
  }

  @Test
  void shouldNameTheForkOfTheSlotOfEpbsMessages() throws IOException {
    final Spec hezeSpec = TestSpecFactory.createMinimalHeze();
    final DataStructureUtil hezeData = new DataStructureUtil(hezeSpec);
    manager =
        new EventSubscriptionManager(
            hezeSpec,
            nodeDataProvider,
            chainDataProvider,
            syncDataProvider,
            configProvider,
            asyncRunner,
            channels,
            StubTimeProvider.withTimeInMillis(1000),
            10);
    when(req.getQueryString())
        .thenReturn(
            "&topics=execution_payload_bid,payload_attestation_message,proposer_preferences");
    manager.registerClient(client1);

    manager.onExecutionPayloadBid(hezeData.randomSignedExecutionPayloadBid());
    manager.onNewPayloadAttestationMessage(
        hezeData.randomPayloadAttestationMessage(), InternalValidationResult.ACCEPT, true);
    manager.onNewProposerPreferences(
        hezeData.randomSignedProposerPreferences(), InternalValidationResult.ACCEPT, true);
    asyncRunner.executeQueuedActions();

    final String events = outputStream.getString();
    assertThat(events)
        .contains(
            "event: execution_payload_bid",
            "event: payload_attestation_message",
            "event: proposer_preferences");
    assertThat(events.split("\"version\":\"heze\"", -1)).hasSize(4);
    assertThat(events).doesNotContain("\"version\":\"gloas\"");
  }

  private void triggerVoluntaryExitEvent() {
    manager.onNewVoluntaryExit(sampleVoluntaryExit, InternalValidationResult.ACCEPT, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerBlsToExecutionChangeEvent(final InternalValidationResult validationResult) {
    manager.onNewBlsToExecutionChange(sampleBlsToExecutionChange, validationResult, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerAttestationEvent() {
    manager.onNewAttestation(ValidatableAttestation.from(spec, sampleAttestation));
    asyncRunner.executeQueuedActions();
  }

  private void triggerSingleAttestationEvent() {
    manager.onNewAttestation(ValidatableAttestation.from(spec, singleAttestation));
    asyncRunner.executeQueuedActions();
  }

  private void triggerAttesterSlashingEvent() {
    manager.onNewAttesterSlashing(sampleAttesterSlashing, InternalValidationResult.ACCEPT, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerProposerSlashingEvent() {
    manager.onNewProposerSlashing(sampleProposerSlashing, InternalValidationResult.ACCEPT, false);
    asyncRunner.executeQueuedActions();
  }

  private ForkChoiceState forkChoiceState(
      final Bytes32 safeExecutionBlockHash, final Bytes32 finalizedExecutionBlockHash) {
    return new ForkChoiceState(
        ForkChoiceNode.createBase(data.randomBytes32()),
        data.randomSlot(),
        data.randomUInt64(),
        samplePayloadAttributesData.data().parentExecutionBlockHash(),
        safeExecutionBlockHash,
        finalizedExecutionBlockHash,
        false);
  }

  private static <T> String serialize(final Event<T> event) throws JsonProcessingException {
    return JsonUtil.serialize(event.getData(), event.getJsonTypeDefinition());
  }

  private void triggerBlockEvent() {
    manager.onNewBlock(sampleBlock, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerBlockGossipEvent() {
    manager.onNewBlockGossip(sampleBlock);
    asyncRunner.executeQueuedActions();
  }

  private void triggerBlobSidecarEvent() {
    manager.onNewBlobSidecar(sampleBlobSidecar);
    asyncRunner.executeQueuedActions();
  }

  private void triggerDataColumnSidecarEvent() {
    manager.onNewDataColumnSidecar(sampleDataColumnSidecar);
    asyncRunner.executeQueuedActions();
  }

  private void triggerPayloadAttributesEvent() {
    manager.onForkChoiceUpdatedResult(forkChoiceUpdatedResultNotification);
    asyncRunner.executeQueuedActions();
  }

  private void triggerSyncStateEvent() {
    manager.onSyncStateChange(sampleSyncState);
    asyncRunner.executeQueuedActions();
  }

  private void triggerFinalizedCheckpointEvent() {
    manager.onNewFinalizedCheckpoint(
        new Checkpoint(
            sampleCheckpointEvent.getData().epoch, sampleCheckpointEvent.getData().block),
        false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerFastConfirmationEvent() {
    manager.onFastConfirmation(
        sampleFastConfirmationEvent.getData().block,
        sampleFastConfirmationEvent.getData().slot,
        sampleFastConfirmationEvent.getData().currentSlot);
    asyncRunner.executeQueuedActions();
  }

  private void triggerReorgEvent() {
    manager.chainHeadUpdated(
        chainReorgEvent.getData().getSlot(),
        chainReorgEvent.getData().getNewHeadState(),
        chainReorgEvent.getData().getNewHeadBlock(),
        chainReorgEvent.getData().getSlot().mod(specConfig.getSlotsPerEpoch()).equals(UInt64.ZERO),
        false,
        headEvent.getData().getPreviousDutyDependentRoot(),
        headEvent.getData().getCurrentDutyDependentRoot(),
        Optional.empty(),
        Optional.of(
            new ReorgContext(
                chainReorgEvent.getData().getOldHeadBlock(),
                UInt64.ZERO,
                chainReorgEvent.getData().getOldHeadState(),
                chainReorgEvent.getData().getSlot().minus(depth),
                Bytes32.ZERO)));
    asyncRunner.executeQueuedActions();
  }

  private void triggerHeadEvent() {
    manager.chainHeadUpdated(
        headEvent.getData().getSlot(),
        headEvent.getData().getState(),
        headEvent.getData().getBlock(),
        false,
        true,
        headEvent.getData().getPreviousDutyDependentRoot(),
        headEvent.getData().getCurrentDutyDependentRoot(),
        Optional.empty(),
        Optional.empty());
    asyncRunner.executeQueuedActions();
  }

  private void triggerHeadV2Event() {
    manager.chainHeadUpdated(
        headV2Event.getData().data().slot(),
        headV2Event.getData().data().state(),
        headV2Event.getData().data().block(),
        false,
        true,
        headV2Event.getData().data().currentEpochDependentRoot(),
        headV2Event.getData().data().nextEpochDependentRoot(),
        Optional.of(ForkChoicePayloadStatus.PAYLOAD_STATUS_FULL),
        Optional.empty());
    asyncRunner.executeQueuedActions();
  }

  private void triggerContributionEvent() {
    manager.onSyncCommitteeContribution(
        contributionAndProof, InternalValidationResult.ACCEPT, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerExecutionPayloadEvent() {
    manager.onExecutionPayloadImported(sampleExecutionPayload, false);
    asyncRunner.executeQueuedActions();
  }

  private void triggerExecutionPayloadGossipEvent() {
    manager.onExecutionPayloadValidated(sampleExecutionPayload);
    asyncRunner.executeQueuedActions();
  }

  private void triggerExecutionPayloadAvailableEvent() {
    manager.onExecutionPayloadAvailable(sampleExecutionPayload);
    asyncRunner.executeQueuedActions();
  }

  private void triggerExecutionPayloadBidEvent() {
    manager.onExecutionPayloadBidValidated(sampleExecutionPayloadBid);
    asyncRunner.executeQueuedActions();
  }

  private void triggerPayloadAttestationMessageEvent() {
    manager.onNewPayloadAttestationMessage(
        samplePayloadAttestationMessage, InternalValidationResult.ACCEPT, true);
    asyncRunner.executeQueuedActions();
  }

  private void triggerProposerPreferencesEvent() {
    manager.onNewProposerPreferences(
        sampleProposerPreferences, InternalValidationResult.ACCEPT, true);
    asyncRunner.executeQueuedActions();
  }

  private <T, E extends Event<T>> void checkEvent(final String eventType, final E event)
      throws JsonProcessingException {
    final String eventString = outputStream.getString();
    assertThat(eventString).contains(String.format("event: %s\n", eventType));

    final String expected =
        eventString.substring(eventString.indexOf("{"), eventString.lastIndexOf("}") + 1);
    final String result = JsonUtil.serialize(event.getData(), event.getJsonTypeDefinition());
    assertThat(result).isEqualTo(expected);
  }
}
