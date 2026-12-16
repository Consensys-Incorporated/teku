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
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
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
  private AttesterSlashingValidator attesterSlashingValidator;
  private final BeaconState bestState = dataStructureUtil.randomBeaconState();

  @BeforeEach
  void beforeEach() {
    when(recentChainData.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(bestState)));
    when(mockSpec.getGenesisSpecConfig()).thenReturn(spec.getGenesisSpecConfig());
    attesterSlashingValidator = new AttesterSlashingValidator(recentChainData, mockSpec);
  }

  @Test
  void shouldRecheckPooledSlashingsAtProposalSlotAcrossGloas() {
    final Spec transitionSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(UInt64.ONE);
    final UInt64 activationSlot = transitionSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final UInt64 previousSlot = activationSlot.decrement();
    final DataStructureUtil data = new DataStructureUtil(transitionSpec);
    final AttesterSlashing oversized = data.randomAttesterSlashingAtSlot(previousSlot);
    when(recentChainData.getCurrentSpec()).thenReturn(transitionSpec.atSlot(previousSlot));
    final SimpleOperationPool<AttesterSlashing> pool = createLimitedPool(transitionSpec);

    assertThat(pool.addRemote(oversized, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(pool.getItemsForBlock(data.randomBeaconState(previousSlot), 1))
        .containsExactly(oversized);
    assertThat(pool.getItemsForBlock(data.randomBeaconState(activationSlot), 1)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldIgnoreEitherOversizedAttestationBeforeValidationOrNotification(
      final boolean oversizedFirst) {
    final Spec gloas = TestSpecFactory.createMinimalGloas();
    when(recentChainData.getCurrentSpec()).thenReturn(gloas.getGenesisSpec());
    final DataStructureUtil data = new DataStructureUtil(gloas);
    final IndexedAttestation single = data.randomIndexedAttestation(UInt64.ONE);
    final IndexedAttestation aggregate = data.randomIndexedAttestation(UInt64.ZERO, UInt64.ONE);
    final AttesterSlashing oversized =
        gloas
            .getGenesisSchemaDefinitions()
            .getAttesterSlashingSchema()
            .create(oversizedFirst ? aggregate : single, oversizedFirst ? single : aggregate);
    final AttesterSlashing withinLimit = data.randomAttesterSlashing(UInt64.ONE);
    final SimpleOperationPool<AttesterSlashing> pool = createLimitedPool(gloas);
    final List<AttesterSlashing> notifications = new ArrayList<>();
    pool.subscribeOperationAdded((slashing, result, fromNetwork) -> notifications.add(slashing));

    assertThat(pool.addRemote(oversized, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.IGNORE);
    assertThat(pool.addLocal(oversized)).isCompletedWithValue(InternalValidationResult.IGNORE);
    verify(recentChainData, never()).getBestState();
    assertThat(pool.addRemote(withinLimit, Optional.empty()))
        .isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(notifications).containsExactly(withinLimit);
    assertThat(pool.getAll()).containsExactly(withinLimit);
  }

  private SimpleOperationPool<AttesterSlashing> createLimitedPool(final Spec forkSpec) {
    when(mockSpec.atSlot(any()))
        .thenAnswer(invocation -> forkSpec.atSlot(invocation.getArgument(0)));
    return new SimpleOperationPool<>(
        "slashings",
        new StubMetricsSystem(),
        slot ->
            forkSpec
                .atSlot(slot)
                .getSchemaDefinitions()
                .getBeaconBlockBodySchema()
                .getAttesterSlashingsSchema(),
        new AttesterSlashingValidator(recentChainData, mockSpec, AttesterSlashingLimit.ENABLED));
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
        new AttesterSlashingValidator(recentChainData, mockSpec);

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
