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

package tech.pegasys.teku.spec.logic.versions.heze.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.Arrays;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.TransitionCaches;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BeaconStateMutatorsHezeTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsHeze schemaDefinitions =
      SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions());
  private final BeaconStateMutatorsHeze mutators =
      (BeaconStateMutatorsHeze) spec.getGenesisSpec().beaconStateMutators();

  private BeaconStateHeze state;

  @BeforeEach
  void setUp() {
    state = BeaconStateHeze.required(dataStructureUtil.stateBuilderHeze(8, 2, 0).build());
    update(
        s -> {
          final MutableBeaconStateHeze mutable = MutableBeaconStateHeze.required(s);
          mutable.getValidatorPqRegistrations().append(validatorRegistration(0, 0x22));
          mutable.getValidatorPqRegistrations().append(validatorRegistration(1, 0x33));
          mutable.getBuilderPqRegistrations().append(builderRegistration(0, 0x44));
          mutable.getBuilderPqRegistrations().append(builderRegistration(1, 0x55));
        });
  }

  @Test
  void initiateValidatorExit_removesTheValidatorsRegistration() {
    update(
        s ->
            mutators.initiateValidatorExit(
                s, 1, mutators.createValidatorExitContextSupplier(state)));

    assertThat(state.getValidators().get(1).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22));
  }

  @Test
  void initiateValidatorExit_keepsRegistrationsWhenAlreadyExiting() {
    update(
        s ->
            s.getValidators()
                .update(
                    1,
                    v ->
                        v.withExitEpoch(UInt64.valueOf(10))
                            .withWithdrawableEpoch(UInt64.MAX_VALUE)));
    final Bytes32 preStateRoot = state.hashTreeRoot();

    update(
        s ->
            mutators.initiateValidatorExit(
                s, 1, mutators.createValidatorExitContextSupplier(state)));

    assertThat(state.hashTreeRoot()).isEqualTo(preStateRoot);
  }

  @Test
  void slashValidator_removesTheValidatorsRegistration() {
    update(s -> mutators.slashValidator(s, 0, mutators.createValidatorExitContextSupplier(state)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(1, 0x33));
  }

  @Test
  void initiateBuilderExit_removesTheBuildersRegistration() {
    update(s -> mutators.initiateBuilderExit(s, UInt64.ONE));

    assertThat(state.getBuilders().get(1).getWithdrawableEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44));
    assertThat(state.getValidatorPqRegistrations().size()).isEqualTo(2);
  }

  @Test
  void initiateValidatorExit_withoutRegistrationLeavesRegistrationsUnchanged() {
    update(
        s ->
            mutators.initiateValidatorExit(
                s, 5, mutators.createValidatorExitContextSupplier(state)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22), validatorRegistration(1, 0x33));
  }

  @Test
  void removeValidatorPqRegistration_doesNotRescanForRepeatedMisses() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final SszMutableList<ValidatorPqRegistration> registrations =
        spy(mutable.getValidatorPqRegistrations());
    doReturn(registrations).when(mutable).getValidatorPqRegistrations();
    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(5));
    clearInvocations(mutable, (Object) registrations);

    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(6));

    verify(mutable, never()).getValidatorPqRegistrations();
    verify(registrations, never()).get(anyInt());
    verify(registrations, never()).getBackingNode();
    assertThat(mutable.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22), validatorRegistration(1, 0x33));
  }

  @Test
  void removeBuilderPqRegistration_doesNotRescanForRepeatedMisses() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final SszMutableList<BuilderPqRegistration> registrations =
        spy(mutable.getBuilderPqRegistrations());
    doReturn(registrations).when(mutable).getBuilderPqRegistrations();
    mutators.removeBuilderPqRegistration(mutable, dataStructureUtil.randomPublicKey());
    clearInvocations(mutable, (Object) registrations);

    mutators.removeBuilderPqRegistration(mutable, dataStructureUtil.randomPublicKey());

    verify(mutable, never()).getBuilderPqRegistrations();
    verify(registrations, never()).get(anyInt());
    verify(registrations, never()).getBackingNode();
    assertThat(mutable.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44), builderRegistration(1, 0x55));
  }

  @Test
  void initiateValidatorExit_doesNotInvalidateUnchangedRegistrationPositions() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final SszMutableList<ValidatorPqRegistration> registrations =
        spy(mutable.getValidatorPqRegistrations());
    doReturn(registrations).when(mutable).getValidatorPqRegistrations();
    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(5));
    clearInvocations((Object) registrations);

    mutators.initiateValidatorExit(
        mutable, 6, mutators.createValidatorExitContextSupplier(mutable));

    verify(registrations, never()).get(anyInt());
    assertThat(mutable.getValidators().get(6).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void initiateBuilderExit_doesNotInvalidateUnchangedRegistrationPositions() {
    final BLSPublicKey pubkey = state.getBuilders().get(0).getPublicKey();
    update(s -> mutators.removeBuilderPqRegistration(s, pubkey));
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final SszMutableList<BuilderPqRegistration> registrations =
        spy(mutable.getBuilderPqRegistrations());
    doReturn(registrations).when(mutable).getBuilderPqRegistrations();
    mutators.removeBuilderPqRegistration(mutable, pubkey);
    clearInvocations((Object) registrations);

    mutators.initiateBuilderExit(mutable, UInt64.ZERO);

    verify(registrations, never()).get(anyInt());
    assertThat(mutable.getBuilders().get(0).getWithdrawableEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void removeValidatorPqRegistration_swapsLastAndRebuildsPositions() {
    update(
        s ->
            MutableBeaconStateHeze.required(s)
                .getValidatorPqRegistrations()
                .append(validatorRegistration(2, 0x66)));
    update(s -> mutators.removeValidatorPqRegistration(s, UInt64.ONE));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22), validatorRegistration(2, 0x66));

    update(s -> mutators.removeValidatorPqRegistration(s, UInt64.valueOf(2)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22));
  }

  @Test
  void removeValidatorPqRegistration_removeFirstSwapsLastToFront() {
    update(
        s ->
            MutableBeaconStateHeze.required(s)
                .getValidatorPqRegistrations()
                .append(validatorRegistration(2, 0x66)));

    update(s -> mutators.removeValidatorPqRegistration(s, UInt64.ZERO));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(2, 0x66), validatorRegistration(1, 0x33));
  }

  @Test
  void removeBuilderPqRegistration_removeFirstSwapsLastToFront() {
    final BuilderPqRegistration lastRegistration =
        schemaDefinitions
            .getBuilderPqRegistrationSchema()
            .create(dataStructureUtil.randomPublicKey(), repeat(0x66, 40), state.getSlot());
    update(
        s ->
            MutableBeaconStateHeze.required(s)
                .getBuilderPqRegistrations()
                .append(lastRegistration));

    update(s -> mutators.removeBuilderPqRegistration(s, state.getBuilders().get(0).getPublicKey()));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(lastRegistration, builderRegistration(1, 0x55));

    update(s -> mutators.removeBuilderPqRegistration(s, lastRegistration.getBuilderPubkey()));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(1, 0x55));
  }

  @Test
  void removeBuilderPqRegistration_rebuildsShiftedPositions() {
    update(s -> mutators.removeBuilderPqRegistration(s, state.getBuilders().get(0).getPublicKey()));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(1, 0x55));

    update(s -> mutators.removeBuilderPqRegistration(s, state.getBuilders().get(1).getPublicKey()));

    assertThat(state.getBuilderPqRegistrations()).isEmpty();
  }

  @Test
  void removeValidatorPqRegistration_doesNotInvalidateOtherStateBranches() {
    update(s -> mutators.removeValidatorPqRegistration(s, UInt64.valueOf(5)));
    final BeaconStateHeze original = state;

    update(s -> mutators.removeValidatorPqRegistration(s, UInt64.ZERO));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(1, 0x33));
    final BeaconStateHeze originalSpy = spy(original);
    final SszList<ValidatorPqRegistration> originalRegistrations =
        spy(original.getValidatorPqRegistrations());
    doReturn(originalRegistrations).when(originalSpy).getValidatorPqRegistrations();
    assertThat(
            BeaconStateCache.getTransitionCaches(original)
                .getValidatorPqRegistrationPositionCache()
                .getPosition(originalSpy, UInt64.ONE))
        .contains(1);
    verify(originalRegistrations, never()).get(anyInt());

    state =
        BeaconStateHeze.required(
            original.updated(s -> mutators.removeValidatorPqRegistration(s, UInt64.ONE)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22));
    assertThat(original.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22), validatorRegistration(1, 0x33));
  }

  @Test
  void removeBuilderPqRegistration_doesNotInvalidateOtherStateBranches() {
    update(s -> mutators.removeBuilderPqRegistration(s, dataStructureUtil.randomPublicKey()));
    final BeaconStateHeze original = state;
    final BLSPublicKey firstPubkey = state.getBuilders().get(0).getPublicKey();
    final BLSPublicKey secondPubkey = state.getBuilders().get(1).getPublicKey();

    update(s -> mutators.removeBuilderPqRegistration(s, firstPubkey));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(1, 0x55));
    final BeaconStateHeze originalSpy = spy(original);
    final SszList<BuilderPqRegistration> originalRegistrations =
        spy(original.getBuilderPqRegistrations());
    doReturn(originalRegistrations).when(originalSpy).getBuilderPqRegistrations();
    assertThat(
            BeaconStateCache.getTransitionCaches(original)
                .getBuilderPqRegistrationPositionCache()
                .getPosition(originalSpy, secondPubkey))
        .contains(1);
    verify(originalRegistrations, never()).get(anyInt());

    state =
        BeaconStateHeze.required(
            original.updated(s -> mutators.removeBuilderPqRegistration(s, secondPubkey)));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44));
    assertThat(original.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44), builderRegistration(1, 0x55));
  }

  @Test
  void removePqRegistrations_worksWithoutCaching() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    doReturn(TransitionCaches.getNoOp()).when((BeaconStateCache) mutable).getTransitionCaches();

    mutators.removeValidatorPqRegistration(mutable, UInt64.ZERO);
    mutators.removeValidatorPqRegistration(mutable, UInt64.ONE);
    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(5));
    mutators.removeBuilderPqRegistration(mutable, state.getBuilders().get(0).getPublicKey());
    mutators.removeBuilderPqRegistration(mutable, state.getBuilders().get(1).getPublicKey());
    mutators.removeBuilderPqRegistration(mutable, dataStructureUtil.randomPublicKey());

    assertThat(mutable.getValidatorPqRegistrations()).isEmpty();
    assertThat(mutable.getBuilderPqRegistrations()).isEmpty();
  }

  @Test
  void directValidatorRegistrationChanges_requireExplicitInvalidation() {
    final MutableBeaconStateHeze mutable = state.createWritableCopy();
    final TransitionCaches caches = BeaconStateCache.getTransitionCaches(mutable);
    final UInt64 validatorIndex = UInt64.valueOf(5);
    assertThat(
            caches.getValidatorPqRegistrationPositionCache().getPosition(mutable, validatorIndex))
        .isEmpty();

    mutable.getValidatorPqRegistrations().set(0, validatorRegistration(5, 0x66));

    assertThat(
            caches.getValidatorPqRegistrationPositionCache().getPosition(mutable, validatorIndex))
        .isEmpty();
    caches.getValidatorPqRegistrationPositionCache().invalidate();
    mutators.removeValidatorPqRegistration(mutable, validatorIndex);

    assertThat(mutable.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(1, 0x33));
  }

  @Test
  void directBuilderRegistrationChanges_requireExplicitInvalidation() {
    final MutableBeaconStateHeze mutable = state.createWritableCopy();
    final TransitionCaches caches = BeaconStateCache.getTransitionCaches(mutable);
    final BLSPublicKey pubkey = dataStructureUtil.randomPublicKey();
    assertThat(caches.getBuilderPqRegistrationPositionCache().getPosition(mutable, pubkey))
        .isEmpty();

    mutable
        .getBuilderPqRegistrations()
        .set(
            0,
            schemaDefinitions
                .getBuilderPqRegistrationSchema()
                .create(pubkey, Bytes.wrap(new byte[40]), mutable.getSlot()));

    assertThat(caches.getBuilderPqRegistrationPositionCache().getPosition(mutable, pubkey))
        .isEmpty();
    caches.getBuilderPqRegistrationPositionCache().invalidate();
    mutators.removeBuilderPqRegistration(mutable, pubkey);

    assertThat(mutable.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(1, 0x55));
  }

  @Test
  void removeValidatorPqRegistration_keepsBuilderPositionsWarm() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final TransitionCaches caches = BeaconStateCache.getTransitionCaches(mutable);
    final BLSPublicKey pubkey = state.getBuilders().get(1).getPublicKey();
    assertThat(caches.getBuilderPqRegistrationPositionCache().getPosition(mutable, pubkey))
        .contains(1);

    mutators.removeValidatorPqRegistration(mutable, UInt64.ZERO);
    clearInvocations(mutable);

    assertThat(caches.getBuilderPqRegistrationPositionCache().getPosition(mutable, pubkey))
        .contains(1);
    verify(mutable, never()).getBuilderPqRegistrations();
  }

  @Test
  void removeBuilderPqRegistration_keepsValidatorPositionsWarm() {
    final MutableBeaconStateHeze mutable = spy(state.createWritableCopy());
    final TransitionCaches caches = BeaconStateCache.getTransitionCaches(mutable);
    assertThat(caches.getValidatorPqRegistrationPositionCache().getPosition(mutable, UInt64.ONE))
        .contains(1);

    mutators.removeBuilderPqRegistration(mutable, state.getBuilders().get(0).getPublicKey());
    clearInvocations(mutable);

    assertThat(caches.getValidatorPqRegistrationPositionCache().getPosition(mutable, UInt64.ONE))
        .contains(1);
    verify(mutable, never()).getValidatorPqRegistrations();
  }

  @Test
  void removeValidatorPqRegistration_doesNotChangeCommittedSnapshotPositions() {
    final MutableBeaconStateHeze mutable = state.createWritableCopy();
    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(5));
    final BeaconStateHeze snapshot = mutable.commitChanges();

    mutators.removeValidatorPqRegistration(mutable, UInt64.ZERO);
    mutators.removeValidatorPqRegistration(mutable, UInt64.valueOf(5));
    final MutableBeaconStateHeze fork = snapshot.createWritableCopy();
    mutators.removeValidatorPqRegistration(fork, UInt64.ONE);

    assertThat(fork.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22));
    assertThat(snapshot.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, 0x22), validatorRegistration(1, 0x33));
    assertThat(mutable.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(1, 0x33));
  }

  @Test
  void removeBuilderPqRegistration_doesNotChangeCommittedSnapshotPositions() {
    final MutableBeaconStateHeze mutable = state.createWritableCopy();
    final BLSPublicKey firstPubkey = state.getBuilders().get(0).getPublicKey();
    final BLSPublicKey secondPubkey = state.getBuilders().get(1).getPublicKey();
    final BLSPublicKey absentPubkey = dataStructureUtil.randomPublicKey();
    mutators.removeBuilderPqRegistration(mutable, absentPubkey);
    final BeaconStateHeze snapshot = mutable.commitChanges();

    mutators.removeBuilderPqRegistration(mutable, firstPubkey);
    mutators.removeBuilderPqRegistration(mutable, absentPubkey);
    final MutableBeaconStateHeze fork = snapshot.createWritableCopy();
    mutators.removeBuilderPqRegistration(fork, secondPubkey);

    assertThat(fork.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44));
    assertThat(snapshot.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(0, 0x44), builderRegistration(1, 0x55));
    assertThat(mutable.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(1, 0x55));
  }

  private void update(final Consumer<MutableBeaconState> updater) {
    state = BeaconStateHeze.required(state.updated(updater::accept));
  }

  private ValidatorPqRegistration validatorRegistration(final int index, final int pqByte) {
    return schemaDefinitions
        .getValidatorPqRegistrationSchema()
        .create(
            UInt64.valueOf(index), repeat(pqByte, 80), UInt64.valueOf(index), 0, state.getSlot());
  }

  private BuilderPqRegistration builderRegistration(final int index, final int pqByte) {
    return schemaDefinitions
        .getBuilderPqRegistrationSchema()
        .create(state.getBuilders().get(index).getPublicKey(), repeat(pqByte, 40), state.getSlot());
  }

  private static Bytes repeat(final int value, final int length) {
    final byte[] bytes = new byte[length];
    Arrays.fill(bytes, (byte) value);
    return Bytes.wrap(bytes);
  }
}
