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

package tech.pegasys.teku.spec.logic.versions.eip8483.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.Arrays;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.eip8483.BeaconStateEip8483;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.eip8483.MutableBeaconStateEip8483;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.MutableBeaconStateElectra;
import tech.pegasys.teku.spec.datastructures.state.versions.eip8483.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.eip8483.ValidatorPqRegistration;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsEip8483;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BeaconStateMutatorsEip8483Test {

  private final Spec spec = TestSpecFactory.createMinimalEip8483();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsEip8483 schemaDefinitions =
      SchemaDefinitionsEip8483.required(spec.getGenesisSchemaDefinitions());
  private final BeaconStateMutatorsEip8483 mutators =
      (BeaconStateMutatorsEip8483) spec.getGenesisSpec().beaconStateMutators();

  private BeaconStateEip8483 state;

  @BeforeEach
  void setUp() {
    state = BeaconStateEip8483.required(dataStructureUtil.stateBuilderGloas(8, 2, 0).build());
    update(
        s -> {
          final MutableBeaconStateEip8483 mutable = MutableBeaconStateEip8483.required(s);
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
  void initiateValidatorConsolidation_removesTheSourcesRegistration() {
    // The small test state has no consolidation churn, so leave some to consume
    update(
        s -> {
          final MutableBeaconStateElectra stateElectra = MutableBeaconStateElectra.required(s);
          stateElectra.setEarliestConsolidationEpoch(spec.getCurrentEpoch(s).plus(100));
          stateElectra.setConsolidationBalanceToConsume(UInt64.valueOf(1L << 50));
        });
    update(
        s -> mutators.initiateValidatorConsolidation(MutableBeaconStateElectra.required(s), 0, 1));

    assertThat(state.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getPendingConsolidations().size()).isEqualTo(1);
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

  private void update(final Consumer<MutableBeaconState> updater) {
    state = BeaconStateEip8483.required(state.updated(updater::accept));
  }

  private ValidatorPqRegistration validatorRegistration(final int index, final int pqByte) {
    return schemaDefinitions
        .getValidatorPqRegistrationSchema()
        .create(UInt64.valueOf(index), repeat(pqByte, 64));
  }

  private BuilderPqRegistration builderRegistration(final int index, final int pqByte) {
    return schemaDefinitions
        .getBuilderPqRegistrationSchema()
        .create(state.getBuilders().get(index).getPublicKey(), Bytes32.wrap(repeat(pqByte, 32)));
  }

  private static Bytes repeat(final int value, final int length) {
    final byte[] bytes = new byte[length];
    Arrays.fill(bytes, (byte) value);
    return Bytes.wrap(bytes);
  }
}
