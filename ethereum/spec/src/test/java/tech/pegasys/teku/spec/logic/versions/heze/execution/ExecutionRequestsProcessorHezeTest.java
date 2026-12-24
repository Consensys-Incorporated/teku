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

package tech.pegasys.teku.spec.logic.versions.heze.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.Arrays;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionRequestsProcessor;
import tech.pegasys.teku.spec.logic.versions.gloas.block.BlockProcessorGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** Registration processing for Heze, including validator self-overwrite. */
class ExecutionRequestsProcessorHezeTest {

  private static final Bytes20 ADDRESS_11 = address(0x11);
  private static final Bytes20 ADDRESS_44 = address(0x44);

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaDefinitionsHeze schemaDefinitions =
      SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions());
  private final ExecutionRequestsProcessor processor =
      spec.getExecutionRequestsProcessor(UInt64.ZERO);

  private BeaconStateHeze state;

  @BeforeEach
  void setUp() {
    state = BeaconStateHeze.required(dataStructureUtil.stateBuilderHeze(8, 2, 0).build());
  }

  // ---- validator PQ registrations ----

  @Test
  void validatorConsolidationStoresTargetAndReleasesKeyInSameBatch() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_11);
    setCompoundingWithdrawalAddress(2, ADDRESS_11);
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> {
                  s.setSlot(UInt64.valueOf(8));
                  s.getValidators().update(1, v -> v.withActivationEpoch(UInt64.ZERO));
                }));
    final Bytes sourceData = repeat(0x22, 80);
    final Bytes targetData = repeat(0x33, 80);
    processValidator(validatorRequest(0, sourceData));
    final Bytes consolidationData =
        Bytes.concatenate(Bytes32.ZERO, validatorPubkey(1).toBytesCompressed());

    state =
        BeaconStateHeze.required(
            state.updated(
                s -> {
                  s.setSlot(UInt64.valueOf(9));
                  processor.processValidatorPqRegistrationRequests(
                      s,
                      List.of(
                          validatorRequest(1, targetData, 0xABCD),
                          validatorRequest(0, consolidationData),
                          validatorRequest(2, sourceData)));
                }));

    final List<ValidatorPqRegistration> registrations =
        state.getValidatorPqRegistrations().asList();
    assertThat(registrations).hasSize(3);
    assertThat(registrations.get(0))
        .isEqualTo(
            schemaDefinitions
                .getValidatorPqRegistrationSchema()
                .create(UInt64.ZERO, repeat(0, 80), UInt64.ONE, 0, state.getSlot()));
    assertThat(registrations.get(1).getSweepThreshold()).isEqualTo(0xABCD);
    assertThat(registrations.get(1).getSlot()).isEqualTo(state.getSlot());
    assertThat(registrations.get(2)).isEqualTo(validatorRegistration(2, sourceData));
    assertThat(state.getPendingConsolidations()).isEmpty();
    assertThat(state.getValidators().get(0).getExitEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void builderOverwriteRecordsLatestWriteSlot() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    state = BeaconStateHeze.required(state.updated(s -> s.setSlot(UInt64.ONE)));
    processBuilder(builderRequest(0, repeat40(0x33)));
    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(builderPubkey(0), repeat40(0x33)));
  }

  @Test
  void parentRequestsSwitchCredentialsBeforeRegisteringAndQueueLegacyDeposit() {
    setWithdrawalCredentials(
        0,
        Bytes.concatenate(Bytes.of(0x01), Bytes.wrap(new byte[11]), ADDRESS_11.getWrappedBytes()));
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> s.getValidators().update(0, v -> v.withActivationEpoch(UInt64.ZERO))));
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .deposits(List.of(dataStructureUtil.randomDepositRequest()))
            .consolidations(
                List.of(
                    schemaDefinitions
                        .getConsolidationRequestSchema()
                        .create(ADDRESS_11, validatorPubkey(0), validatorPubkey(0))))
            .validatorPqRegistrations(() -> List.of(validatorRequest(0, repeat(0x22, 80))))
            .build();
    try (final LogCaptor logs = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      applyParentRequests(requests);
      // Switching credentials also queues the validator's excess balance.
      assertThat(state.getPendingDeposits()).hasSize(2);
      assertThat(state.getValidatorPqRegistrations().asList())
          .containsExactly(validatorRegistration(0, repeat(0x22, 80)));
      assertThat(logs.getErrorLogs()).isEmpty();
    }
  }

  @Test
  void pendingValidatorDepositDoesNotCreateRegistrantInSamePayload() {
    final BLSPublicKey pubkey = dataStructureUtil.randomPublicKey();
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .deposits(
                List.of(
                    schemaDefinitions
                        .getDepositRequestSchema()
                        .create(
                            pubkey,
                            Bytes32.wrap(
                                Bytes.concatenate(
                                    Bytes.of(2),
                                    Bytes.wrap(new byte[11]),
                                    ADDRESS_11.getWrappedBytes())),
                            UInt64.valueOf(32_000_000_000L),
                            dataStructureUtil.randomSignature(),
                            UInt64.ZERO)))
            .validatorPqRegistrations(
                () ->
                    List.of(
                        schemaDefinitions
                            .getValidatorPqRegistrationRequestSchema()
                            .create(ADDRESS_11, pubkey, repeat(0x22, 80), 0)))
            .build();
    applyParentRequests(requests);
    assertThat(state.getPendingDeposits()).hasSize(1);
    assertThat(state.getValidators()).hasSize(8);
    assertThat(state.getValidatorPqRegistrations()).isEmpty();
  }

  @Test
  void builderExitKeepsRegistrationAndReservesKey() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    final BuilderPqRegistration registration =
        builderRegistration(builderPubkey(0), repeat40(0x22));
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> {
                  final MutableBeaconStateHeze mutable = MutableBeaconStateHeze.required(s);
                  mutable
                      .getBuilders()
                      .update(
                          0,
                          b ->
                              dataStructureUtil
                                  .builderBuilder()
                                  .publicKey(b.getPublicKey())
                                  .executionAddress(b.getExecutionAddress())
                                  .balance(b.getBalance())
                                  .depositEpoch(UInt64.ZERO)
                                  .withdrawableEpoch(UInt64.MAX_VALUE)
                                  .build());
                  mutable.setSlot(UInt64.valueOf(1024));
                }));
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .builderExits(
                () ->
                    List.of(
                        schemaDefinitions
                            .getBuilderExitRequestSchema()
                            .create(
                                builderRequest(0, repeat40(0x22)).getSourceAddress(),
                                builderPubkey(0))))
            .builderPqRegistrations(
                () -> List.of(builderRequest(0, repeat40(0x33)), builderRequest(1, repeat40(0x22))))
            .build();
    applyParentRequests(requests);
    assertThat(state.getBuilders().get(0).getWithdrawableEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getBuilderPqRegistrations().asList()).containsExactly(registration);
  }

  @Test
  void consolidationKeepsRegistrations() {
    prepareConsolidation();
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(1, repeat(0x33, 80)));

    processConsolidation(consolidationRequest(ADDRESS_11, 0, 1));

    assertThat(state.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getPendingConsolidations()).hasSize(1);
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(
            validatorRegistration(0, repeat(0x22, 80)), validatorRegistration(1, repeat(0x33, 80)));
  }

  @Test
  void rejectedConsolidationKeepsRegistrations() {
    prepareConsolidation();
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(1, repeat(0x33, 80)));

    assertIgnored(() -> processConsolidation(consolidationRequest(ADDRESS_44, 0, 1)));
  }

  @Test
  void selfConsolidationKeepsRegistration() {
    prepareConsolidation();
    processValidator(validatorRequest(0, repeat(0x22, 80)));

    assertIgnored(() -> processConsolidation(consolidationRequest(ADDRESS_11, 0, 0)));
  }

  @Test
  void consolidationSourceKeyStaysReservedForRegistrationRequests() {
    prepareConsolidation();
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(1, repeat(0x33, 80)));
    final ExecutionRequests requests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .consolidations(List.of(consolidationRequest(ADDRESS_11, 0, 1)))
            .validatorPqRegistrations(
                () ->
                    List.of(
                        validatorRequest(0, repeat(0x44, 80)),
                        validatorRequest(2, repeat(0x22, 80))))
            .build();

    applyParentRequests(requests);

    assertThat(state.getPendingConsolidations()).hasSize(1);
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(
            validatorRegistration(0, repeat(0x22, 80)), validatorRegistration(1, repeat(0x33, 80)));
  }

  private void prepareConsolidation() {
    final UInt64 epoch = UInt64.valueOf(1000);
    final UInt64 effectiveBalance =
        spec.getGenesisSpecConfig().toVersionElectra().orElseThrow().getMinActivationBalance();
    // Enough active balance for nonzero consolidation churn in the minimal preset.
    state =
        BeaconStateHeze.required(
            dataStructureUtil
                .stateBuilderHeze(256, 2, 0)
                .slot(spec.computeStartSlotAtEpoch(epoch))
                .build()
                .updated(
                    s -> {
                      for (int i = 0; i < s.getValidators().size(); i++) {
                        s.getValidators()
                            .update(
                                i,
                                v ->
                                    v.withActivationEpoch(UInt64.ZERO)
                                        .withExitEpoch(FAR_FUTURE_EPOCH)
                                        .withEffectiveBalance(effectiveBalance));
                      }
                    }));
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_11);
    setCompoundingWithdrawalAddress(2, ADDRESS_11);
  }

  private ConsolidationRequest consolidationRequest(
      final Bytes20 sourceAddress, final int sourceIndex, final int targetIndex) {
    return schemaDefinitions
        .getConsolidationRequestSchema()
        .create(sourceAddress, validatorPubkey(sourceIndex), validatorPubkey(targetIndex));
  }

  private void processConsolidation(final ConsolidationRequest request) {
    state =
        BeaconStateHeze.required(
            state.updated(s -> processor.processConsolidationRequests(s, List.of(request))));
  }

  private void applyParentRequests(final ExecutionRequests requests) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    ((BlockProcessorGloas) spec.getGenesisSpec().getBlockProcessor())
                        .applyParentExecutionPayload(
                            MutableBeaconStateHeze.required(s),
                            requests,
                            spec.getGenesisSpec()
                                .beaconStateMutators()
                                .createValidatorExitContextSupplier(s))));
  }

  @Test
  void validator_canKeepOwnXmssKeyWhenUpdatingOpaqueData() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    final Bytes newData = Bytes.concatenate(repeat(0x22, 40), repeat(0x33, 40));
    processValidator(validatorRequest(0, newData));
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, newData));
  }

  @Test
  void validator_success() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, repeat(0x22, 80)));
  }

  @Test
  void validator_executionCredentials() {
    // beta.6: 0x01 (Eth1) credentials are now accepted alongside 0x02 (compounding)
    setWithdrawalCredentials(
        0,
        Bytes.concatenate(Bytes.of(0x01), Bytes.wrap(new byte[11]), ADDRESS_11.getWrappedBytes()));
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, repeat(0x22, 80)));
  }

  @Test
  void validator_overwritesRegistration() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(0, repeat(0x33, 80)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, repeat(0x33, 80)));
  }

  @Test
  void validator_registrationsForTwoValidators() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_11);
    processValidator(validatorRequest(1, repeat(0x22, 80)));
    processValidator(validatorRequest(0, repeat(0x33, 80)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .extracting(ValidatorPqRegistration::getValidatorIndex)
        .containsExactly(UInt64.ONE, UInt64.ZERO);
  }

  @Test
  void validator_exitedValidator() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    s.getValidators()
                        .update(
                            0,
                            v ->
                                v.withExitEpoch(UInt64.ONE)
                                    .withWithdrawableEpoch(UInt64.valueOf(2)))));
    assertIgnored(() -> processValidator(validatorRequest(0, repeat(0x22, 80))));
  }

  @Test
  void validator_exitingValidator() {
    // An exit initiated for a future epoch already blocks registration
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    s.getValidators()
                        .update(
                            0,
                            v ->
                                v.withExitEpoch(UInt64.valueOf(1000))
                                    .withWithdrawableEpoch(UInt64.valueOf(1256)))));
    assertIgnored(() -> processValidator(validatorRequest(0, repeat(0x22, 80))));
  }

  @Test
  void validator_unknownPubkey() {
    final ValidatorPqRegistrationRequest request =
        schemaDefinitions
            .getValidatorPqRegistrationRequestSchema()
            .create(ADDRESS_11, dataStructureUtil.randomPublicKey(), repeat(0x22, 80), 0);
    assertIgnored(() -> processValidator(request));
  }

  @Test
  void validator_blsWithdrawalCredentials() {
    setWithdrawalCredentials(
        0, Bytes.concatenate(Bytes.of(0x00), dataStructureUtil.randomBytes32().slice(1)));
    final ValidatorPqRegistrationRequest request =
        schemaDefinitions
            .getValidatorPqRegistrationRequestSchema()
            .create(ADDRESS_11, validatorPubkey(0), repeat(0x22, 80), 0);
    assertIgnored(() -> processValidator(request));
  }

  @Test
  void validator_blsCredentialsMatchingSourceAddress() {
    // The source address matches, so only the credential prefix check applies
    setWithdrawalCredentials(
        0,
        Bytes.concatenate(Bytes.of(0x00), Bytes.wrap(new byte[11]), ADDRESS_11.getWrappedBytes()));
    assertIgnored(() -> processValidator(validatorRequest(0, repeat(0x22, 80))));
  }

  @Test
  void validator_wrongSourceAddress() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    final ValidatorPqRegistrationRequest request =
        schemaDefinitions
            .getValidatorPqRegistrationRequestSchema()
            .create(ADDRESS_44, validatorPubkey(0), repeat(0x22, 80), 0);
    assertIgnored(() -> processValidator(request));
  }

  @Test
  void validator_pqDataAlreadyRegistered() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    assertIgnored(() -> processValidator(validatorRequest(1, repeat(0x22, 80))));
  }

  @Test
  void validator_resubmittedRegistration() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    assertIgnored(() -> processValidator(validatorRequest(0, repeat(0x22, 80))));
  }

  @Test
  void validator_overwrittenPqDataCanBeRegistered() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(0, repeat(0x33, 80)));
    processValidator(validatorRequest(1, repeat(0x22, 80)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(
            validatorRegistration(0, repeat(0x33, 80)), validatorRegistration(1, repeat(0x22, 80)));
  }

  @Test
  void validator_overwrittenPqDataCanBeRegisteredWithinOneBatch() {
    // Same as above, but all three requests arrive in one payload, exercising the batch indexes
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    final List<ValidatorPqRegistrationRequest> requests =
        List.of(
            validatorRequest(0, repeat(0x22, 80)),
            validatorRequest(0, repeat(0x33, 80)),
            validatorRequest(1, repeat(0x22, 80)),
            // duplicate of validator 1's new data: ignored
            validatorRequest(0, repeat(0x22, 80)));
    state =
        BeaconStateHeze.required(
            state.updated(s -> processor.processValidatorPqRegistrationRequests(s, requests)));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(
            validatorRegistration(0, repeat(0x33, 80)), validatorRegistration(1, repeat(0x22, 80)));
  }

  @Test
  void validator_xmssPubkeyAlreadyRegistered() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    // Same XMSS public key, different RANDAO commitment
    assertIgnored(
        () ->
            processValidator(
                validatorRequest(1, Bytes.concatenate(repeat(0x22, 40), repeat(0x33, 40)))));
  }

  @Test
  void validator_rejectedOverwriteDoesNotReleaseOldKeyWithinBatch() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    processValidator(validatorRequest(1, repeat(0x33, 80)));
    final Bytes32 originalRoot = state.hashTreeRoot();
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    processor.processValidatorPqRegistrationRequests(
                        s,
                        List.of(
                            validatorRequest(0, repeat(0x33, 80)),
                            validatorRequest(1, repeat(0x22, 80))))));
    assertThat(state.hashTreeRoot()).isEqualTo(originalRoot);
  }

  @Test
  void validator_lastBytesOfPqDataAlreadyRegistered() {
    // Only the first 40 bytes of the PQ data must be unique
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    processValidator(validatorRequest(0, Bytes.concatenate(repeat(0x22, 40), repeat(0x55, 40))));
    processValidator(validatorRequest(1, Bytes.concatenate(repeat(0x33, 40), repeat(0x55, 40))));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(
            validatorRegistration(0, Bytes.concatenate(repeat(0x22, 40), repeat(0x55, 40))),
            validatorRegistration(1, Bytes.concatenate(repeat(0x33, 40), repeat(0x55, 40))));
  }

  @Test
  void validator_keysDifferingOnlyInLastFourBytesAreDistinct() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_44);
    final Bytes firstData = Bytes.concatenate(repeat(0x22, 36), repeat(0x33, 4), repeat(0x55, 40));
    final Bytes secondData = Bytes.concatenate(repeat(0x22, 36), repeat(0x44, 4), repeat(0x55, 40));

    processValidator(validatorRequest(0, firstData));
    processValidator(validatorRequest(1, secondData));

    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, firstData), validatorRegistration(1, secondData));
  }

  @Test
  void validator_builderPubkey() {
    final Builder builder = state.getBuilders().get(0);
    final ValidatorPqRegistrationRequest request =
        schemaDefinitions
            .getValidatorPqRegistrationRequestSchema()
            .create(
                new Bytes20(builder.getExecutionAddress().getWrappedBytes()),
                builder.getPublicKey(),
                repeat(0x22, 80),
                0);
    assertIgnored(() -> processValidator(request));
  }

  @Test
  void validator_xmssPubkeyRegisteredByBuilder() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    appendBuilderRegistration(builderPubkey(0), repeat(0x22, 40));
    processValidator(validatorRequest(0, Bytes.concatenate(repeat(0x22, 40), repeat(0x33, 40))));

    assertThat(state.getValidatorPqRegistrations().size()).isEqualTo(1);
  }

  // ---- builder PQ registrations ----

  @Test
  void builder_success() {
    processBuilder(builderRequest(0, repeat40(0x22)));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(builderPubkey(0), repeat40(0x22)));
  }

  @Test
  void builder_overwritesRegistration() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    processBuilder(builderRequest(0, repeat40(0x33)));

    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(builderPubkey(0), repeat40(0x33)));
  }

  @Test
  void builder_rejectedOverwriteDoesNotReleaseOldKeyWithinBatch() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    processBuilder(builderRequest(1, repeat40(0x33)));
    final Bytes32 originalRoot = state.hashTreeRoot();
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    processor.processBuilderPqRegistrationRequests(
                        s,
                        List.of(
                            builderRequest(0, repeat40(0x33)),
                            builderRequest(1, repeat40(0x22))))));
    assertThat(state.hashTreeRoot()).isEqualTo(originalRoot);
  }

  @Test
  void builder_registrationsForTwoBuilders() {
    processBuilder(builderRequest(1, repeat40(0x22)));
    processBuilder(builderRequest(0, repeat40(0x33)));

    assertThat(state.getBuilderPqRegistrations().asList())
        .extracting(BuilderPqRegistration::getBuilderPubkey)
        .containsExactly(builderPubkey(1), builderPubkey(0));
  }

  @Test
  void builder_exitedBuilder() {
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> {
                  final MutableBeaconStateHeze mutable = MutableBeaconStateHeze.required(s);
                  mutable
                      .getBuilders()
                      .set(
                          0, mutable.getBuilders().get(0).copyWithNewWithdrawableEpoch(UInt64.ONE));
                }));
    assertIgnored(() -> processBuilder(builderRequest(0, repeat40(0x22))));
  }

  @Test
  void builder_unknownPubkey() {
    final BuilderPqRegistrationRequest request =
        schemaDefinitions
            .getBuilderPqRegistrationRequestSchema()
            .create(ADDRESS_11, validatorPubkey(0), repeat40(0x22));
    assertIgnored(() -> processBuilder(request));
  }

  @Test
  void builder_wrongSourceAddress() {
    final BuilderPqRegistrationRequest request =
        schemaDefinitions
            .getBuilderPqRegistrationRequestSchema()
            .create(address(0x99), builderPubkey(0), repeat40(0x22));
    assertIgnored(() -> processBuilder(request));
  }

  @Test
  void builder_xmssPubkeyRegisteredByBuilder() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    assertIgnored(() -> processBuilder(builderRequest(1, repeat40(0x22))));
  }

  @Test
  void builder_xmssPubkeyRegisteredByValidator() {
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .getValidatorPqRegistrations()
                        .append(
                            validatorRegistration(
                                0, Bytes.concatenate(repeat(0x22, 40), repeat(0x33, 40))))));
    processBuilder(builderRequest(0, repeat40(0x22)));

    assertThat(state.getBuilderPqRegistrations().size()).isEqualTo(1);
  }

  @Test
  void builder_sharesValidatorPubkey() {
    final BLSPublicKey validatorPubkey = validatorPubkey(0);
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> {
                  final MutableBeaconStateHeze mutable = MutableBeaconStateHeze.required(s);
                  final Builder builder = mutable.getBuilders().get(0);
                  mutable
                      .getBuilders()
                      .set(
                          0,
                          dataStructureUtil
                              .builderBuilder()
                              .publicKey(validatorPubkey)
                              .executionAddress(builder.getExecutionAddress())
                              .balance(builder.getBalance())
                              .depositEpoch(builder.getDepositEpoch())
                              .withdrawableEpoch(builder.getWithdrawableEpoch())
                              .build());
                  mutable
                      .getValidatorPqRegistrations()
                      .append(validatorRegistration(0, repeat(0x22, 80)));
                }));
    processBuilder(builderRequest(0, repeat40(0x33)));

    assertThat(state.getValidatorPqRegistrations().size()).isEqualTo(1);
    assertThat(state.getBuilderPqRegistrations().asList())
        .containsExactly(builderRegistration(validatorPubkey, repeat40(0x33)));
  }

  // ---- exits ----

  @Test
  void validatorExitKeepsRegistration() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));

    initiateValidatorExit(0);

    assertThat(state.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
    assertThat(state.getValidatorPqRegistrations().asList())
        .containsExactly(validatorRegistration(0, repeat(0x22, 80)));
    // The key of the exiting validator stays reserved
    assertIgnored(() -> processValidator(validatorRequest(1, repeat(0x22, 80))));
  }

  @Test
  void validator_targetInitiatedExit() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    setCompoundingWithdrawalAddress(1, ADDRESS_11);
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> s.getValidators().update(1, v -> v.withActivationEpoch(UInt64.ZERO))));
    processValidator(validatorRequest(1, repeat(0x33, 80)));
    initiateValidatorExit(1);

    // The target is still active and registered, but it has started to exit
    final Validator target = state.getValidators().get(1);
    assertThat(
            spec.getGenesisSpec()
                .predicates()
                .isActiveValidator(target, spec.getCurrentEpoch(state)))
        .isTrue();
    assertThat(state.getValidatorPqRegistrations()).hasSize(1);
    assertIgnored(
        () ->
            processValidator(
                validatorRequest(
                    0, Bytes.concatenate(Bytes32.ZERO, validatorPubkey(1).toBytesCompressed()))));
  }

  @Test
  void validator_unauthorizedRequestDoesNotReadRegistrations() {
    setCompoundingWithdrawalAddress(0, ADDRESS_11);
    processValidator(validatorRequest(0, repeat(0x22, 80)));
    final ValidatorPqRegistrationRequest unauthorizedRequest =
        schemaDefinitions
            .getValidatorPqRegistrationRequestSchema()
            .create(address(0x99), validatorPubkey(0), repeat(0x33, 80), 0);

    state.updated(
        s -> {
          final MutableBeaconStateHeze spyState = spy(MutableBeaconStateHeze.required(s));
          final SszMutableList<ValidatorPqRegistration> registrations =
              spy(spyState.getValidatorPqRegistrations());
          doReturn(registrations).when(spyState).getValidatorPqRegistrations();

          processor.processValidatorPqRegistrationRequests(spyState, List.of(unauthorizedRequest));
          verify(registrations, never()).get(anyInt());

          processor.processValidatorPqRegistrationRequests(
              spyState, List.of(validatorRequest(0, repeat(0x33, 80))));
          verify(registrations, atLeastOnce()).get(anyInt());
        });
  }

  @Test
  void builder_unauthorizedRequestDoesNotReadRegistrations() {
    processBuilder(builderRequest(0, repeat40(0x22)));
    final BuilderPqRegistrationRequest unauthorizedRequest =
        schemaDefinitions
            .getBuilderPqRegistrationRequestSchema()
            .create(address(0x99), builderPubkey(1), repeat40(0x33));

    state.updated(
        s -> {
          final MutableBeaconStateHeze spyState = spy(MutableBeaconStateHeze.required(s));
          final SszMutableList<BuilderPqRegistration> registrations =
              spy(spyState.getBuilderPqRegistrations());
          doReturn(registrations).when(spyState).getBuilderPqRegistrations();

          processor.processBuilderPqRegistrationRequests(spyState, List.of(unauthorizedRequest));
          verify(registrations, never()).get(anyInt());

          processor.processBuilderPqRegistrationRequests(
              spyState, List.of(builderRequest(1, repeat40(0x33))));
          verify(registrations, atLeastOnce()).get(anyInt());
        });
  }

  // ---- helpers ----

  private void initiateValidatorExit(final int index) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    spec.getGenesisSpec()
                        .beaconStateMutators()
                        .initiateValidatorExit(
                            s,
                            index,
                            spec.getGenesisSpec()
                                .beaconStateMutators()
                                .createValidatorExitContextSupplier(s))));
  }

  private void processValidator(final ValidatorPqRegistrationRequest request) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> processor.processValidatorPqRegistrationRequests(s, List.of(request))));
  }

  private void processBuilder(final BuilderPqRegistrationRequest request) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s -> processor.processBuilderPqRegistrationRequests(s, List.of(request))));
  }

  private void assertIgnored(final Runnable action) {
    final BeaconState preState = state;
    action.run();
    assertThat(state.hashTreeRoot()).isEqualTo(preState.hashTreeRoot());
  }

  private ValidatorPqRegistrationRequest validatorRequest(final int index, final Bytes pqData) {
    return validatorRequest(index, pqData, 0);
  }

  private ValidatorPqRegistrationRequest validatorRequest(
      final int index, final Bytes pqData, final int sweepThreshold) {
    final Validator validator = state.getValidators().get(index);
    return schemaDefinitions
        .getValidatorPqRegistrationRequestSchema()
        .create(
            new Bytes20(validator.getWithdrawalCredentials().slice(12)),
            validator.getPublicKey(),
            pqData,
            sweepThreshold);
  }

  private BuilderPqRegistrationRequest builderRequest(final int index, final Bytes pqData) {
    final Builder builder = state.getBuilders().get(index);
    return schemaDefinitions
        .getBuilderPqRegistrationRequestSchema()
        .create(
            new Bytes20(builder.getExecutionAddress().getWrappedBytes()),
            builder.getPublicKey(),
            pqData);
  }

  private ValidatorPqRegistration validatorRegistration(final int index, final Bytes pqData) {
    return schemaDefinitions
        .getValidatorPqRegistrationSchema()
        .create(UInt64.valueOf(index), pqData, UInt64.valueOf(index), 0, state.getSlot());
  }

  private BuilderPqRegistration builderRegistration(final BLSPublicKey pubkey, final Bytes pqData) {
    return schemaDefinitions
        .getBuilderPqRegistrationSchema()
        .create(pubkey, pqData, state.getSlot());
  }

  private void appendBuilderRegistration(final BLSPublicKey pubkey, final Bytes pqData) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .getBuilderPqRegistrations()
                        .append(builderRegistration(pubkey, pqData))));
  }

  private void setCompoundingWithdrawalAddress(final int index, final Bytes20 address) {
    setWithdrawalCredentials(
        index,
        Bytes.concatenate(Bytes.of(0x02), Bytes.wrap(new byte[11]), address.getWrappedBytes()));
  }

  private void setWithdrawalCredentials(final int index, final Bytes credentials) {
    state =
        BeaconStateHeze.required(
            state.updated(
                s ->
                    s.getValidators()
                        .update(
                            index, v -> v.withWithdrawalCredentials(Bytes32.wrap(credentials)))));
  }

  private BLSPublicKey validatorPubkey(final int index) {
    return state.getValidators().get(index).getPublicKey();
  }

  private BLSPublicKey builderPubkey(final int index) {
    return state.getBuilders().get(index).getPublicKey();
  }

  private static Bytes20 address(final int value) {
    return new Bytes20(repeat(value, Bytes20.SIZE));
  }

  private static Bytes repeat40(final int value) {
    return repeat(value, 40);
  }

  private static Bytes repeat(final int value, final int length) {
    final byte[] bytes = new byte[length];
    Arrays.fill(bytes, (byte) value);
    return Bytes.wrap(bytes);
  }
}
