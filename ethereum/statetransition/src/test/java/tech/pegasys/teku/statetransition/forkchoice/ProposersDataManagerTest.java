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

package tech.pegasys.teku.statetransition.forkchoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.logging.log4j.Level;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.InlineEventThread;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.validator.BeaconPreparableProposer;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.executionlayer.ForkChoiceState;
import tech.pegasys.teku.spec.executionlayer.PayloadBuildingAttributes;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.execution.ProposerPreferencesManager;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;

@TestSpecContext(allMilestones = true)
class ProposersDataManagerTest {

  private final UInt64 currentForkEpoch = UInt64.valueOf(1);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final ExecutionLayerChannel channel = ExecutionLayerChannel.NOOP;
  private final MetricsSystem metricsSystem = new NoOpMetricsSystem();
  private List<BeaconPreparableProposer> proposers;

  private final ChainHead chainHead = mock(ChainHead.class);

  private Spec spec;
  private ProposerPreferencesManager proposerPreferencesManager;
  private DataStructureUtil dataStructureUtil;
  private InlineEventThread eventThread;
  private ProposersDataManager manager;
  private Eth1Address defaultAddress;

  @BeforeEach
  public void setUp(final TestSpecInvocationContextProvider.SpecContext specContext) {
    spec =
        spy(
            switch (specContext.getSpecMilestone()) {
              case PHASE0 -> TestSpecFactory.createMinimalPhase0();
              case ALTAIR -> TestSpecFactory.createMinimalWithAltairForkEpoch(currentForkEpoch);
              case BELLATRIX ->
                  TestSpecFactory.createMinimalWithBellatrixForkEpoch(currentForkEpoch);
              case CAPELLA -> TestSpecFactory.createMinimalWithCapellaForkEpoch(currentForkEpoch);
              case DENEB -> TestSpecFactory.createMinimalWithDenebForkEpoch(currentForkEpoch);
              case ELECTRA -> TestSpecFactory.createMinimalWithElectraForkEpoch(currentForkEpoch);
              case FULU -> TestSpecFactory.createMinimalWithFuluForkEpoch(currentForkEpoch);
              case GLOAS -> TestSpecFactory.createMinimalWithGloasForkEpoch(currentForkEpoch);
              case HEZE -> TestSpecFactory.createMinimalWithHezeForkEpoch(currentForkEpoch);
              // TODO: handle PQ once it runs its own logic
              case IZAR -> throw new IllegalArgumentException("PQ is an unsupported milestone");
            });
    dataStructureUtil = specContext.getDataStructureUtil();
    eventThread = new InlineEventThread();
    defaultAddress = dataStructureUtil.randomEth1Address();
    proposerPreferencesManager = mock(ProposerPreferencesManager.class);
    when(proposerPreferencesManager.getProposerPreferences(any(), any()))
        .thenReturn(Optional.empty());
    manager =
        new ProposersDataManager(
            eventThread,
            spec,
            metricsSystem,
            channel,
            recentChainData,
            Optional.of(defaultAddress),
            false,
            proposerPreferencesManager);
    proposers =
        List.of(
            new BeaconPreparableProposer(UInt64.ONE, dataStructureUtil.randomEth1Address()),
            new BeaconPreparableProposer(UInt64.ZERO, defaultAddress));

    when(chainHead.getSlot()).thenReturn(UInt64.ONE);
    when(chainHead.getState()).thenReturn(SafeFuture.completedFuture(mock(BeaconState.class)));

    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(mock(BeaconState.class))));
    when(recentChainData.getChainHead()).thenReturn(Optional.of(chainHead));
  }

  @TestTemplate
  void isValidatorConnected_notFound_withEmptyPreparedList() {
    assertThat(manager.isValidatorConnected(0, UInt64.ZERO)).isFalse();
  }

  @TestTemplate
  void isValidatorConnected_found_withPreparedProposer() {
    prepareProposers();
    assertThat(manager.isValidatorConnected(1, UInt64.valueOf(1))).isTrue();
  }

  @TestTemplate
  void isValidatorConnected_notFound_withDifferentPreparedProposer() {
    prepareProposers();
    assertThat(manager.isValidatorConnected(2, UInt64.valueOf(2))).isFalse();
  }

  @TestTemplate
  void isValidatorConnected_notFound_withExpiredPreparedProposer() {
    prepareProposers();
    assertThat(manager.isValidatorConnected(1, UInt64.valueOf(26))).isFalse();
  }

  @TestTemplate
  void getValidatorIndicesForCustody_shouldIncludePreparedProposersAndSubscribedValidators() {
    prepareProposers();
    manager.onBeaconCommitteeSubscription(UInt64.valueOf(5), UInt64.ONE);

    assertThat(manager.getValidatorIndicesForCustody())
        .containsExactlyInAnyOrder(UInt64.ZERO, UInt64.ONE, UInt64.valueOf(5));
  }

  @TestTemplate
  void getValidatorIndicesForCustody_shouldKeepSubscribedValidatorsAfterPreparationsExpire() {
    prepareProposers();
    final int slotsPerEpoch = spec.getSlotsPerEpoch(UInt64.ONE);
    final UInt64 cleanupSlot = UInt64.valueOf(slotsPerEpoch * 4L + slotsPerEpoch / 2 - 1);
    manager.onBeaconCommitteeSubscription(UInt64.valueOf(5), cleanupSlot);

    manager.onSlot(cleanupSlot);

    assertThat(manager.getPreparedProposerInfo()).isEmpty();
    assertThat(manager.getValidatorIndicesForCustody()).containsExactly(UInt64.valueOf(5));
  }

  @TestTemplate
  void onSlot_shouldOnlyWarnAboutExpiredPreparedProposersBeforeGloas() {
    prepareProposers();
    final int slotsPerEpoch = spec.getSlotsPerEpoch(UInt64.ONE);
    final UInt64 cleanupSlot = UInt64.valueOf(slotsPerEpoch * 4L + slotsPerEpoch / 2 - 1);

    try (final LogCaptor logCaptor = LogCaptor.forLoggerName("teku-validator-log", Level.WARN)) {
      manager.onSlot(cleanupSlot);

      assertThat(manager.getPreparedProposerInfo()).isEmpty();
      final boolean warned =
          logCaptor.getWarnLogs().stream()
              .anyMatch(log -> log.contains("prepared beacon proposer(s) expired"));
      // from Gloas validator clients no longer prepare proposers, so expiry is expected
      assertThat(warned)
          .isEqualTo(
              !spec.areProposerAndBuilderPreferencesRequiredAtEpoch(
                  spec.computeEpochAtSlot(cleanupSlot)));
    }
  }

  @TestTemplate
  void getValidatorIndicesForCustody_shouldNotCountValidatorsThatSubscribedEpochsApart() {
    final int slotsPerEpoch = spec.getSlotsPerEpoch(UInt64.ONE);
    // expired subscriptions are removed in the middle of an epoch
    final UInt64 firstCleanupSlot = UInt64.valueOf(slotsPerEpoch / 2 - 1);
    final UInt64 laterCleanupSlot = firstCleanupSlot.plus(slotsPerEpoch * 5L);
    final Set<UInt64> firstValidators = Set.of(UInt64.valueOf(1), UInt64.valueOf(2));
    final Set<UInt64> laterValidators = Set.of(UInt64.valueOf(3), UInt64.valueOf(4));

    firstValidators.forEach(index -> manager.onBeaconCommitteeSubscription(index, UInt64.ONE));
    manager.onSlot(firstCleanupSlot);
    assertThat(manager.getValidatorIndicesForCustody())
        .containsExactlyInAnyOrderElementsOf(firstValidators);

    // the first validators moved to another node, other validators attached several epochs later
    laterValidators.forEach(
        index -> manager.onBeaconCommitteeSubscription(index, laterCleanupSlot));
    manager.onSlot(laterCleanupSlot);

    assertThat(manager.getValidatorIndicesForCustody())
        .containsExactlyInAnyOrderElementsOf(laterValidators);
  }

  @TestTemplate
  void getValidatorIndicesForCustody_shouldKeepValidatorUntilItsLatestDutyExpires() {
    final int slotsPerEpoch = spec.getSlotsPerEpoch(UInt64.ONE);
    final UInt64 cleanupSlot = UInt64.valueOf(slotsPerEpoch * 3L + slotsPerEpoch / 2 - 1);
    // a subscription for an earlier duty must not shorten the expiry of a later one
    manager.onBeaconCommitteeSubscription(UInt64.valueOf(5), UInt64.valueOf(slotsPerEpoch * 2L));
    manager.onBeaconCommitteeSubscription(UInt64.valueOf(5), UInt64.ONE);

    manager.onSlot(cleanupSlot);

    assertThat(manager.getValidatorIndicesForCustody()).containsExactly(UInt64.valueOf(5));
  }

  @TestTemplate
  void isBlockProposerConnected_notFound_currentEpoch() {
    doReturn(2).when(spec).getBeaconProposerIndex(any(), any());
    prepareProposers();

    assertThat(manager.isBlockProposerConnected(UInt64.ONE)).isCompletedWithValue(false);
    verify(recentChainData, never()).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void isBlockProposerConnected_found_currentEpoch() {
    doReturn(1).when(spec).getBeaconProposerIndex(any(), any());
    prepareProposers();

    assertThat(manager.isBlockProposerConnected(UInt64.ONE)).isCompletedWithValue(true);
    verify(recentChainData, never()).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void isBlockProposerConnected_notFound_nextEpoch() {
    doReturn(2).when(spec).getBeaconProposerIndex(any(), any());
    prepareProposers();

    assertThat(manager.isBlockProposerConnected(UInt64.valueOf(10))).isCompletedWithValue(false);
    verify(recentChainData).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void isBlockProposerConnected_found_nextEpoch() {
    doReturn(1).when(spec).getBeaconProposerIndex(any(), any());
    prepareProposers();

    assertThat(manager.isBlockProposerConnected(UInt64.valueOf(10))).isCompletedWithValue(true);
    verify(recentChainData).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldRetrieveStateFromForkChoiceUpdateHead() {
    prepareProposers();
    final UInt64 blockSlot = UInt64.valueOf(2);
    final Bytes32 forkChoiceHeadRoot = dataStructureUtil.randomBytes32();
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateData(forkChoiceHeadRoot);

    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(new SlotAndBlockRoot(blockSlot, forkChoiceHeadRoot)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(manager, blockSlot, forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData).retrieveBlockState(new SlotAndBlockRoot(blockSlot, forkChoiceHeadRoot));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldNotAdvanceStateWhenNoProposersArePrepared() {
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(
                manager, UInt64.valueOf(2), forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData, never()).retrieveBlockState(any(SlotAndBlockRoot.class));
    verify(recentChainData, never()).getChainHead();
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldNotAdvanceStateWhenHeadStateShowsOtherProposer() {
    prepareProposers();
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    doReturn(true).when(spec).canCalculateProposerIndexAtSlot(any(), any());
    doReturn(2).when(spec).getBeaconProposerIndex(any(), any());

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(
                manager, UInt64.valueOf(2), forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData, never()).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldCompleteOnEventThreadWhenHeadStateLoadsLater() {
    prepareProposers();
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    final SafeFuture<BeaconState> headState = new SafeFuture<>();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(chainHead.getState()).thenReturn(headState);
    doReturn(true).when(spec).canCalculateProposerIndexAtSlot(any(), any());
    doReturn(2).when(spec).getBeaconProposerIndex(any(), any());

    final SafeFuture<Optional<PayloadBuildingAttributes>> result =
        calculatePayloadBuildingAttributes(manager, UInt64.valueOf(2), forkChoiceUpdateData, false);
    // callers act on the result in a dependent stage, which must run on the event thread
    final SafeFuture<Void> callerContinuation = result.thenRun(eventThread::checkOnEventThread);
    assertThatSafeFuture(result).isNotCompleted();

    // the head state finishes loading on a thread other than the event thread
    headState.complete(mock(BeaconState.class));

    assertThatSafeFuture(result).isCompletedWithEmptyOptional();
    assertThatSafeFuture(callerContinuation).isCompleted();
    verify(recentChainData, never()).retrieveBlockState(any(SlotAndBlockRoot.class));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldAdvanceStateWhenHeadStateShowsPreparedProposer() {
    prepareProposers();
    final UInt64 blockSlot = UInt64.valueOf(2);
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    doReturn(true).when(spec).canCalculateProposerIndexAtSlot(any(), any());
    doReturn(1).when(spec).getBeaconProposerIndex(any(), any());

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(manager, blockSlot, forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData)
        .retrieveBlockState(new SlotAndBlockRoot(blockSlot, chainHead.getRoot()));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldAdvanceStateWhenHeadStateCannotShowProposer() {
    prepareProposers();
    final UInt64 blockSlot = UInt64.valueOf(2);
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    doReturn(false).when(spec).canCalculateProposerIndexAtSlot(any(), any());

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(manager, blockSlot, forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData)
        .retrieveBlockState(new SlotAndBlockRoot(blockSlot, chainHead.getRoot()));
    verify(spec, never()).getBeaconProposerIndex(any(), any());
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldAdvanceStateWhenHeadStateLookupFails() {
    prepareProposers();
    final UInt64 blockSlot = UInt64.valueOf(2);
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(chainHead.getState())
        .thenReturn(SafeFuture.failedFuture(new IllegalStateException("no state")));

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(manager, blockSlot, forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData)
        .retrieveBlockState(new SlotAndBlockRoot(blockSlot, chainHead.getRoot()));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldAdvanceStateWhenMandatory() {
    final UInt64 blockSlot = UInt64.valueOf(2);
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(manager, blockSlot, forkChoiceUpdateData, true))
        .isCompletedWithEmptyOptional();

    verify(recentChainData)
        .retrieveBlockState(new SlotAndBlockRoot(blockSlot, chainHead.getRoot()));
  }

  @TestTemplate
  void calculatePayloadBuildingAttributes_shouldAdvanceStateWhenAlwaysSendingPayloadAttributes() {
    final ProposersDataManager alwaysSendManager =
        new ProposersDataManager(
            eventThread,
            spec,
            metricsSystem,
            channel,
            recentChainData,
            Optional.of(defaultAddress),
            true,
            proposerPreferencesManager);
    final UInt64 blockSlot = UInt64.valueOf(2);
    final ForkChoiceUpdateData forkChoiceUpdateData = forkChoiceUpdateDataAtChainHead();
    when(recentChainData.isJustifiedCheckpointFullyValidated()).thenReturn(true);
    when(recentChainData.retrieveBlockState(any(SlotAndBlockRoot.class)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThatSafeFuture(
            calculatePayloadBuildingAttributes(
                alwaysSendManager, blockSlot, forkChoiceUpdateData, false))
        .isCompletedWithEmptyOptional();

    verify(recentChainData)
        .retrieveBlockState(new SlotAndBlockRoot(blockSlot, chainHead.getRoot()));
  }

  private SafeFuture<Optional<PayloadBuildingAttributes>> calculatePayloadBuildingAttributes(
      final ProposersDataManager proposersDataManager,
      final UInt64 blockSlot,
      final ForkChoiceUpdateData forkChoiceUpdateData,
      final boolean mandatory) {
    return eventThread.executeFuture(
        () ->
            proposersDataManager.calculatePayloadBuildingAttributes(
                blockSlot, true, forkChoiceUpdateData, mandatory));
  }

  private ForkChoiceUpdateData forkChoiceUpdateDataAtChainHead() {
    final Bytes32 headRoot = dataStructureUtil.randomBytes32();
    when(chainHead.getRoot()).thenReturn(headRoot);
    return forkChoiceUpdateData(headRoot);
  }

  private ForkChoiceUpdateData forkChoiceUpdateData(final Bytes32 headRoot) {
    final ForkChoiceState forkChoiceState =
        new ForkChoiceState(
            ForkChoiceNode.createBase(headRoot),
            UInt64.ONE,
            UInt64.ONE,
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            false);
    return new ForkChoiceUpdateData(forkChoiceState, Optional.empty(), Optional.empty());
  }

  /**
   * Seeds the prepared proposer cache the way the validator client does for the milestone under
   * test: prepare_beacon_proposer pre-Gloas, accepted signed proposer preferences from Gloas on.
   */
  private void prepareProposers() {
    if (!spec.areProposerAndBuilderPreferencesRequiredAtEpoch(
        spec.computeEpochAtSlot(UInt64.ONE))) {
      manager.updatePreparedProposersFromPrepareBeaconProposer(proposers, UInt64.ONE);
      return;
    }
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(UInt64.ONE).getSchemaDefinitions());
    proposers.forEach(
        proposer -> {
          final Bytes32 dependentRoot = dataStructureUtil.randomBytes32();
          final ProposerPreferences preferences =
              schemaDefinitions
                  .getProposerPreferencesSchema()
                  .create(
                      dependentRoot,
                      UInt64.ONE,
                      proposer.validatorIndex(),
                      proposer.feeRecipient(),
                      dataStructureUtil.randomUInt64());
          when(proposerPreferencesManager.getProposerPreferences(UInt64.ONE, dependentRoot))
              .thenReturn(Optional.of(preferences));
          manager.updatePreparedProposersFromProposerPreferences(
              List.of(
                  schemaDefinitions
                      .getSignedProposerPreferencesSchema()
                      .create(preferences, dataStructureUtil.randomSignature())),
              UInt64.ONE);
        });
  }
}
