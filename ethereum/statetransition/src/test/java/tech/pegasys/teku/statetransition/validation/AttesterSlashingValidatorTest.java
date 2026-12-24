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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.Constants.VALID_VALIDATOR_INDEX_SET_SIZE;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.AttesterSlashingValidator.AttesterSlashingInvalidReason;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.SimpleOperationPool;
import tech.pegasys.teku.storage.client.RecentChainData;

public class AttesterSlashingValidatorTest {
  private final Spec spec = TestSpecFactory.createDefault();
  private final Spec mockSpec = mock(Spec.class);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
  private AttesterSlashingValidator attesterSlashingValidator;
  private final BeaconState bestState = dataStructureUtil.randomBeaconState();

  @BeforeEach
  void beforeEach() {
    when(recentChainData.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestState)));
    when(gossipValidationHelper.getMaxCurrentSlot()).thenReturn(UInt64.ZERO);
    when(mockSpec.atSlot(any())).thenReturn(spec.getGenesisSpec());
    when(mockSpec.getGenesisSpecConfig()).thenReturn(spec.getGenesisSpecConfig());
    attesterSlashingValidator =
        new AttesterSlashingValidator(
            recentChainData, mockSpec, gossipValidationHelper, AttesterSlashingRejection.ENABLED);
  }

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldIgnoreAttesterSlashingFromDisabledEpochBeforeOtherChecks(
      final SpecMilestone milestone) {
    final Spec disabledSpec = createSpecDisablingSlashingsFrom(milestone, UInt64.ZERO);
    final AttesterSlashing slashing = new DataStructureUtil(disabledSpec).randomAttesterSlashing();
    final SimpleOperationPool<AttesterSlashing> pool =
        createPool(disabledSpec, AttesterSlashingRejection.ENABLED);
    final List<AttesterSlashing> added = new ArrayList<>();
    pool.subscribeOperationAdded((operation, result, fromNetwork) -> added.add(operation));

    final InternalValidationResult ignored =
        InternalValidationResult.ignore(AttesterSlashingRejection.SLASHING_IGNORED);
    assertThat(pool.addRemote(slashing, Optional.empty())).isCompletedWithValue(ignored);
    assertThat(pool.addLocal(slashing)).isCompletedWithValue(ignored);

    verify(recentChainData, never()).getBestState();
    verify(mockSpec, never()).validateAttesterSlashing(any(), any());
    assertThat(added).isEmpty();
    assertThat(pool.getAll()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldIgnoreAttesterSlashingWithinClockDisparityOfDisabledEpoch(
      final SpecMilestone milestone) {
    final Spec transitionSpec = createSpecDisablingSlashingsFrom(milestone, UInt64.ONE);
    final UInt64 firstDisabledSlot = transitionSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 disparityStartMillis =
        transitionSpec
            .computeTimeMillisAtSlot(firstDisabledSlot, UInt64.ZERO)
            .minus(transitionSpec.getNetworkingConfig().getMaximumGossipClockDisparity());
    final StubTimeProvider timeProvider =
        StubTimeProvider.withTimeInMillis(disparityStartMillis.decrement());
    when(recentChainData.getGenesisTimeMillis()).thenReturn(UInt64.ZERO);
    when(mockSpec.atSlot(any()))
        .thenAnswer(invocation -> transitionSpec.atSlot(invocation.getArgument(0)));
    when(mockSpec.validateAttesterSlashing(any(), any())).thenReturn(Optional.empty());
    final AttesterSlashingValidator validator =
        new AttesterSlashingValidator(
            recentChainData,
            mockSpec,
            new GossipValidationHelper(
                transitionSpec, timeProvider, recentChainData, new StubMetricsSystem()),
            AttesterSlashingRejection.ENABLED);
    final DataStructureUtil transitionDataStructureUtil = new DataStructureUtil(transitionSpec);

    assertThat(
            validator.validateForGossip(
                transitionDataStructureUtil.randomAttesterSlashingAtSlot(UInt64.ZERO)))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);

    timeProvider.advanceTimeByMillis(1);
    assertThat(
            validator.validateForGossip(
                transitionDataStructureUtil.randomAttesterSlashingAtSlot(UInt64.ZERO)))
        .isCompletedWithValue(
            InternalValidationResult.ignore(AttesterSlashingRejection.SLASHING_IGNORED));
  }

  @Test
  void shouldAcceptAttesterSlashingFromDisabledEpochWhenRejectionIsDisabled() {
    shouldAcceptGloasAttesterSlashing(
        createSpecDisablingSlashingsFrom(SpecMilestone.GLOAS, UInt64.ZERO),
        AttesterSlashingRejection.DISABLED);
  }

  @Test
  void shouldAcceptAttesterSlashingFromGloasWhenDisabledEpochIsNotConfigured() {
    shouldAcceptGloasAttesterSlashing(
        TestSpecFactory.createMinimalGloas(), AttesterSlashingRejection.ENABLED);
  }

  private void shouldAcceptGloasAttesterSlashing(
      final Spec gloasSpec, final AttesterSlashingRejection attesterSlashingRejection) {
    final DataStructureUtil gloasDataStructureUtil = new DataStructureUtil(gloasSpec);
    final AttesterSlashing slashing = gloasDataStructureUtil.randomAttesterSlashing();
    final SimpleOperationPool<AttesterSlashing> pool =
        createPool(gloasSpec, attesterSlashingRejection);

    assertThat(pool.addRemote(slashing, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(pool.getItemsForBlock(gloasDataStructureUtil.randomBeaconState(), 1))
        .containsExactly(slashing);
  }

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldExcludePooledAttesterSlashingFromBlocksFromDisabledEpoch(
      final SpecMilestone milestone) {
    final Spec transitionSpec = createSpecDisablingSlashingsFrom(milestone, UInt64.ONE);
    final UInt64 firstDisabledSlot = transitionSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 lastEnabledSlot = firstDisabledSlot.decrement();
    final DataStructureUtil transitionDataStructureUtil = new DataStructureUtil(transitionSpec);
    final AttesterSlashing slashing =
        transitionDataStructureUtil.randomAttesterSlashingAtSlot(lastEnabledSlot);
    when(gossipValidationHelper.getMaxCurrentSlot()).thenReturn(lastEnabledSlot);
    final SimpleOperationPool<AttesterSlashing> pool =
        createPool(transitionSpec, AttesterSlashingRejection.ENABLED);

    assertThat(pool.addRemote(slashing, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(
            pool.getItemsForBlock(
                transitionDataStructureUtil.randomBeaconState(lastEnabledSlot), 1))
        .containsExactly(slashing);
    assertThat(
            pool.getItemsForBlock(
                transitionDataStructureUtil.randomBeaconState(firstDisabledSlot), 1))
        .isEmpty();
    assertThat(pool.getAll()).isEmpty();
  }

  private static Spec createSpecDisablingSlashingsFrom(
      final SpecMilestone milestone, final UInt64 epoch) {
    return TestSpecFactory.createMinimalWithAttesterSlashingsDisabledEpoch(milestone, epoch);
  }

  private SimpleOperationPool<AttesterSlashing> createPool(
      final Spec forkSpec, final AttesterSlashingRejection attesterSlashingRejection) {
    when(mockSpec.atSlot(any()))
        .thenAnswer(invocation -> forkSpec.atSlot(invocation.getArgument(0)));
    return new SimpleOperationPool<>(
        "AttesterSlashingPool",
        new StubMetricsSystem(),
        slot ->
            forkSpec
                .atSlot(slot)
                .getSchemaDefinitions()
                .getBeaconBlockBodySchema()
                .getAttesterSlashingsSchema(),
        new AttesterSlashingValidator(
            recentChainData, mockSpec, gossipValidationHelper, attesterSlashingRejection));
  }

  @Test
  public void shouldAcceptValidAttesterSlashing() {
    AttesterSlashing slashing = dataStructureUtil.randomAttesterSlashing();
    when(mockSpec.validateAttesterSlashing(bestState, slashing)).thenReturn(Optional.empty());
    assertThat(attesterSlashingValidator.validateForGossip(slashing))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
  }

  @Test
  public void shouldRejectInvalidAttesterSlashing() {
    AttesterSlashing slashing = dataStructureUtil.randomAttesterSlashing();
    when(mockSpec.validateAttesterSlashing(bestState, slashing))
        .thenReturn(Optional.of(AttesterSlashingInvalidReason.ATTESTATIONS_NOT_SLASHABLE));
    assertThat(attesterSlashingValidator.validateForGossip(slashing))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
  }

  @Test
  public void shouldIgnoreAttesterSlashingForTheSameAttesters() {
    AttesterSlashing slashing1 = dataStructureUtil.randomAttesterSlashing();
    AttesterSlashing slashing2 =
        slashing1.getSchema().create(slashing1.getAttestation1(), slashing1.getAttestation2());
    when(mockSpec.validateAttesterSlashing(eq(bestState), any())).thenReturn(Optional.empty());
    assertThat(attesterSlashingValidator.validateForGossip(slashing1))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
    assertThat(attesterSlashingValidator.validateForGossip(slashing2))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }

  @Test
  public void shouldIgnoreLargeAttesterSlashingForTheSameAttesters() {
    final Spec electraSpec = TestSpecFactory.createMainnetElectra();
    final DataStructureUtil electraDataStructureUtil = new DataStructureUtil(electraSpec);
    when(mockSpec.getGenesisSpecConfig()).thenReturn(electraSpec.getGenesisSpecConfig());
    final AttesterSlashingValidator validator =
        new AttesterSlashingValidator(
            recentChainData, mockSpec, gossipValidationHelper, AttesterSlashingRejection.ENABLED);

    // More attesters than the default size of a seen validator index set
    final UInt64[] attestingIndices =
        IntStream.rangeClosed(0, VALID_VALIDATOR_INDEX_SET_SIZE)
            .mapToObj(UInt64::valueOf)
            .toArray(UInt64[]::new);
    final AttesterSlashing slashing1 =
        electraDataStructureUtil.randomAttesterSlashing(attestingIndices);
    final AttesterSlashing slashing2 =
        slashing1.getSchema().create(slashing1.getAttestation1(), slashing1.getAttestation2());
    when(mockSpec.validateAttesterSlashing(eq(bestState), any())).thenReturn(Optional.empty());
    assertThat(validator.validateForGossip(slashing1))
        .isCompletedWithValueMatching(InternalValidationResult::isAccept);
    assertThat(validator.validateForGossip(slashing2))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
  }
}
