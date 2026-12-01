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

package tech.pegasys.teku.spec.logic.versions.gloas.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigGloas;
import tech.pegasys.teku.spec.constants.ParticipationFlags;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingWithdrawal;
import tech.pegasys.teku.spec.logic.common.block.AbstractBlockProcessor;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators.ValidatorExitContext;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.versions.altair.block.BlockProcessorAltair.AttestationProcessingResult;
import tech.pegasys.teku.spec.logic.versions.altair.helpers.MiscHelpersAltair;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BlockProcessorGloasTest {

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SpecConfigGloas config = SpecConfigGloas.required(spec.getGenesisSpecConfig());
  private final SchemaDefinitionsGloas schemaDefinitions =
      SchemaDefinitionsGloas.required(spec.getGenesisSchemaDefinitions());
  private final int slotsPerEpoch = spec.getGenesisSpecConfig().getSlotsPerEpoch();

  private BlockProcessorGloas blockProcessor() {
    return (BlockProcessorGloas) spec.getGenesisSpec().getBlockProcessor();
  }

  @Test
  void processExecutionPayloadBid_shouldRejectWhenBlockHashEqualsParentBlockHash() {
    final UInt64 currentSlot = UInt64.valueOf(8);
    final MutableBeaconStateGloas mutableState =
        BeaconStateGloas.required(dataStructureUtil.randomBeaconState(currentSlot))
            .createWritableCopy();
    final Bytes32 parentBlockHash = mutableState.getLatestBlockHash();
    final ExecutionPayloadBid bid =
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .create(
                parentBlockHash,
                spec.getBlockRootAtSlot(mutableState, mutableState.getSlot().minusMinZero(1)),
                parentBlockHash,
                spec.getRandaoMix(mutableState, spec.getCurrentEpoch(mutableState)),
                dataStructureUtil.randomBytes20(),
                UInt64.ZERO,
                SpecConfigGloas.BUILDER_INDEX_SELF_BUILD,
                mutableState.getSlot(),
                UInt64.ZERO,
                UInt64.ZERO,
                schemaDefinitions.getExecutionPayloadBidSchema().getBlobKzgCommitmentsSchema().of(),
                dataStructureUtil.randomBytes32());
    final SignedExecutionPayloadBid signedBid =
        schemaDefinitions.getSignedExecutionPayloadBidSchema().create(bid, BLSSignature.infinity());

    assertThatThrownBy(() -> blockProcessor().processExecutionPayloadBid(mutableState, signedBid))
        .isInstanceOf(BlockProcessingException.class)
        .hasMessage("Bid's block hash is the same as the parent block hash");
  }

  @Test
  void processAttestation_shouldUseExplicitParentSlotForRewards() {
    final MismatchedParentFixture fixture = mismatchedParentFixture();

    final AttestationProcessingResult result =
        blockProcessor()
            .processAttestation(
                fixture.state(),
                fixture.attestation(),
                fixture.indexedAttestationProvider(),
                fixture.parentSlot());

    assertThat(result.proposerReward()).isPresent();
    assertThat(
            miscHelpersAltair()
                .hasFlag(
                    fixture.state().getCurrentEpochParticipation().get(0).get(),
                    ParticipationFlags.TIMELY_HEAD_FLAG_INDEX))
        .isTrue();
  }

  @Test
  void processAttestation_shouldUseLatestBlockHeaderParentSlotForConveniencePath() {
    final MismatchedParentFixture fixture = mismatchedParentFixture();

    final AttestationProcessingResult result =
        blockProcessor()
            .processAttestation(
                fixture.state(), fixture.attestation(), fixture.indexedAttestationProvider());

    assertThat(result.proposerReward()).isPresent();
    assertThat(
            miscHelpersAltair()
                .hasFlag(
                    fixture.state().getCurrentEpochParticipation().get(0).get(),
                    ParticipationFlags.TIMELY_HEAD_FLAG_INDEX))
        .isTrue();
  }

  private MismatchedParentFixture mismatchedParentFixture() {
    final UInt64 parentSlot = UInt64.valueOf(8);
    final UInt64 dataSlot = parentSlot.plus(1);
    final UInt64 stateSlot = dataSlot.plus(1);
    final Bytes32 blockRoot = dataStructureUtil.randomBytes32();
    final UInt64 slotsPerHistoricalRoot = UInt64.valueOf(config.getSlotsPerHistoricalRoot());
    final MutableBeaconStateGloas state =
        BeaconStateGloas.required(dataStructureUtil.randomBeaconState(stateSlot))
            .createWritableCopy();
    state.setLatestBlockHeader(
        new BeaconBlockHeader(parentSlot, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, Bytes32.ZERO));
    state.getBlockRoots().setElement(parentSlot.mod(slotsPerHistoricalRoot).intValue(), blockRoot);
    state.getBlockRoots().setElement(dataSlot.mod(slotsPerHistoricalRoot).intValue(), blockRoot);
    state.setCurrentJustifiedCheckpoint(
        new Checkpoint(spec.computeEpochAtSlot(dataSlot), blockRoot));
    state.getCurrentEpochParticipation().set(0, SszByte.asUInt8(0));
    // Deliberately different from the header slot so the test fails if the bid slot is used
    final UInt64 staleBidSlot = parentSlot.minus(1);
    state.setLatestExecutionPayloadBid(
        dataStructureUtil.randomExecutionPayloadBid(staleBidSlot, UInt64.ZERO));
    state.setExecutionPayloadAvailability(
        schemaDefinitions
            .getExecutionPayloadAvailabilitySchema()
            .ofBits(parentSlot.mod(slotsPerHistoricalRoot).intValue()));

    final AttestationData data =
        new AttestationData(
            dataSlot,
            UInt64.ONE,
            blockRoot,
            new Checkpoint(spec.computeEpochAtSlot(dataSlot), blockRoot),
            new Checkpoint(spec.computeEpochAtSlot(dataSlot), blockRoot));
    final Attestation attestation = dataStructureUtil.randomAttestation(data);
    final IndexedAttestationLight indexedAttestation =
        new IndexedAttestationLight(List.of(UInt64.ZERO), data, BLSSignature.infinity());
    final AbstractBlockProcessor.IndexedAttestationProvider indexedAttestationProvider =
        ignored -> indexedAttestation;
    return new MismatchedParentFixture(state, attestation, indexedAttestationProvider, parentSlot);
  }

  @Test
  void applyParentExecutionPayload_shouldRejectBuilderExitWhenEvictedPaymentIsRequeued() {
    // The parent is older than the previous epoch, so its payment was evicted from
    // builder_pending_payments. The payment must be re-queued before the parent's requests are
    // processed so that the exit guard sees it as pending and rejects the exit.
    final UInt64 value = UInt64.valueOf(50_000_000);
    final ParentPayloadFixture fixture = parentPayloadFixture(value);

    assertThat(fixture.state().getBuilderPendingWithdrawals()).isEmpty();

    blockProcessor()
        .applyParentExecutionPayload(
            fixture.state(), fixture.requests(), exitContextSupplier(fixture.state()));

    final List<BuilderPendingWithdrawal> pendingWithdrawals =
        fixture.state().getBuilderPendingWithdrawals().asList();
    assertThat(pendingWithdrawals).hasSize(1);
    assertThat(pendingWithdrawals.getFirst().getAmount()).isEqualTo(value);
    assertThat(pendingWithdrawals.getFirst().getBuilderIndex()).isEqualTo(UInt64.ZERO);
    assertThat(fixture.state().getBuilders().get(0).getWithdrawableEpoch())
        .isEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void applyParentExecutionPayload_shouldAcceptBuilderExitWhenParentBidHadNoPayment() {
    final ParentPayloadFixture fixture = parentPayloadFixture(UInt64.ZERO);

    blockProcessor()
        .applyParentExecutionPayload(
            fixture.state(), fixture.requests(), exitContextSupplier(fixture.state()));

    assertThat(fixture.state().getBuilderPendingWithdrawals()).isEmpty();
    final UInt64 expectedWithdrawableEpoch =
        spec.getCurrentEpoch(fixture.state()).plus(config.getMinBuilderWithdrawabilityDelay());
    assertThat(fixture.state().getBuilders().get(0).getWithdrawableEpoch())
        .isEqualTo(expectedWithdrawableEpoch);
  }

  @Test
  void getStateForExecutionPayloadBidProcessing_shouldApplyParentPayloadWhenBuildingOnIt() {
    final ParentPayloadFixture fixture = parentPayloadFixture(UInt64.ZERO);
    final BeaconStateGloas preState = fixture.state().commitChanges();
    final Bytes32 parentBidBlockHash = preState.getLatestExecutionPayloadBid().getBlockHash();
    assertThat(predicates().isActiveBuilder(preState, UInt64.ZERO)).isTrue();

    final BeaconState bidState =
        blockProcessor()
            .getStateForExecutionPayloadBidProcessing(
                preState, parentBidBlockHash, fixture.requests());

    // The parent payload's exit request deactivates the builder before the bid is processed
    assertThat(predicates().isActiveBuilder(bidState, UInt64.ZERO)).isFalse();
    assertThat(BeaconStateGloas.required(bidState).getLatestBlockHash())
        .isEqualTo(parentBidBlockHash);
    // The supplied state is left untouched
    assertThat(predicates().isActiveBuilder(preState, UInt64.ZERO)).isTrue();
  }

  @Test
  void getStateForExecutionPayloadBidProcessing_shouldNotApplyParentPayloadWhenBuildingOnEmpty() {
    final ParentPayloadFixture fixture = parentPayloadFixture(UInt64.ZERO);
    final BeaconStateGloas preState = fixture.state().commitChanges();

    final BeaconState bidState =
        blockProcessor()
            .getStateForExecutionPayloadBidProcessing(
                preState, preState.getLatestBlockHash(), fixture.requests());

    assertThat(predicates().isActiveBuilder(bidState, UInt64.ZERO)).isTrue();
    assertThat(BeaconStateGloas.required(bidState).getLatestBlockHash())
        .isEqualTo(preState.getLatestBlockHash());
  }

  private PredicatesGloas predicates() {
    return PredicatesGloas.required(spec.getGenesisSpec().predicates());
  }

  private ParentPayloadFixture parentPayloadFixture(final UInt64 bidValue) {
    // state in epoch 2, parent in epoch 0 (older than the previous epoch)
    final UInt64 stateSlot = UInt64.valueOf(2L * slotsPerEpoch + 1);
    final UInt64 parentSlot = UInt64.valueOf(slotsPerEpoch - 1);
    final UInt64 builderIndex = UInt64.ZERO;
    final Builder builder = dataStructureUtil.builderBuilder().depositEpoch(UInt64.ZERO).build();

    final MutableBeaconStateGloas state =
        BeaconStateGloas.required(dataStructureUtil.randomBeaconState(stateSlot))
            .createWritableCopy();
    final BeaconStateSchemaGloas stateSchema =
        BeaconStateSchemaGloas.required(state.getBeaconStateSchema());
    // builder placement is finalized, so the builder is active
    state.setFinalizedCheckpoint(new Checkpoint(UInt64.ONE, dataStructureUtil.randomBytes32()));
    state.getBuilders().setAll(List.of(builder));
    state.setNextWithdrawalBuilderIndex(UInt64.ZERO);
    state.setBuilderPendingPayments(stateSchema.getBuilderPendingPaymentsSchema().getDefault());
    state.getBuilderPendingWithdrawals().clear();
    state.setLatestBlockHeader(
        new BeaconBlockHeader(parentSlot, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, Bytes32.ZERO));
    state.setLatestExecutionPayloadBid(
        dataStructureUtil.randomExecutionPayloadBid(
            dataStructureUtil.randomBytes32(), parentSlot, builderIndex, bidValue, UInt64.ZERO));

    final BuilderExitRequest exitRequest =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(builder.getExecutionAddress(), builder.getPublicKey());
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .builderExits(() -> List.of(exitRequest))
            .build();

    assertThat(spec.computeEpochAtSlot(parentSlot)).isLessThan(spec.getPreviousEpoch(state));
    return new ParentPayloadFixture(state, requests);
  }

  private Supplier<ValidatorExitContext> exitContextSupplier(final BeaconState state) {
    return spec.getGenesisSpec().beaconStateMutators().createValidatorExitContextSupplier(state);
  }

  private record ParentPayloadFixture(MutableBeaconStateGloas state, ExecutionRequests requests) {}

  private MiscHelpersAltair miscHelpersAltair() {
    return spec.getGenesisSpec().miscHelpers().toVersionAltair().orElseThrow();
  }

  private record MismatchedParentFixture(
      MutableBeaconStateGloas state,
      Attestation attestation,
      AbstractBlockProcessor.IndexedAttestationProvider indexedAttestationProvider,
      UInt64 parentSlot) {}
}
