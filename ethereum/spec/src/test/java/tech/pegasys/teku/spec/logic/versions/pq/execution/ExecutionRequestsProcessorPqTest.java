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

package tech.pegasys.teku.spec.logic.versions.pq.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.BUILDER_INDEX_DEPOSIT_REFUND;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderDepositRequestPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorDepositRequest;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingWithdrawal;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** Izar's rules for execution requests. */
class ExecutionRequestsProcessorPqTest {
  private static final long ETH = 1_000_000_000L;
  // Validators may consolidate from genesis
  private static final Spec SPEC =
      TestSpecFactory.createMinimalPq(builder -> builder.shardCommitteePeriod(UInt64.ZERO));
  private static BeaconStatePq genesis;

  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(SPEC);
  private final SpecVersion izar = SPEC.forMilestone(SpecMilestone.IZAR);
  private final ExecutionRequestsProcessorPq processor =
      (ExecutionRequestsProcessorPq) izar.getExecutionRequestsProcessor().orElseThrow();

  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(izar.getSchemaDefinitions());

  @BeforeAll
  static void createGenesis() {
    genesis = BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, 64));
  }

  @Test
  void aConsolidationMayFillTheTargetAboveItsMaximum() {
    // The target's maximum is 32 ETH, and both validators have 32 ETH
    final BeaconStatePq post = consolidate(genesis);

    assertThat(post.getPendingConsolidations()).hasSize(1);
    assertThat(post.getPendingConsolidations().get(0).getSourceIndex()).isZero();
    assertThat(post.getPendingConsolidations().get(0).getTargetIndex()).isEqualTo(1);
    assertThat(post.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);
  }

  @Test
  void validatorDepositsWaitInTheirQueueUnchecked() {
    final ValidatorDepositRequest first = dataStructureUtil.randomValidatorDepositRequest();
    final ValidatorDepositRequest second = dataStructureUtil.randomValidatorDepositRequest();
    final BeaconState state = genesis.updated(mutable -> mutable.setSlot(UInt64.valueOf(5)));

    final BeaconStatePq post =
        BeaconStatePq.required(
            state.updated(
                mutable ->
                    processor.processValidatorDepositRequests(mutable, List.of(first, second))));

    assertThat(post.getPendingValidatorDeposits())
        .containsExactly(pendingDeposit(first, 5), pendingDeposit(second, 5));
    assertThat(post.getValidators()).isEqualTo(genesis.getValidators());
  }

  @Test
  void aBuilderDepositCreatesABuilderAndTheNextOneTopsItUp() {
    final BuilderDepositRequestPq first = dataStructureUtil.randomBuilderDepositRequestPq();
    final BuilderDepositRequestPq topUp =
        new BuilderDepositRequestPq(
            first.getPubkey(), dataStructureUtil.randomEth1Address(), eth(3));
    final int newIndex = genesis.getBuilders().size();

    final BeaconStatePq created = depositToBuilder(genesis, first);
    final BeaconStatePq toppedUp = depositToBuilder(created, topUp);

    assertThat(created.getBuilders()).hasSize(newIndex + 1);
    final Builder builder = created.getBuilders().get(newIndex);
    assertThat(builder.getXmssPublicKey()).isEqualTo(first.getPubkey());
    assertThat(builder.getExecutionAddress()).isEqualTo(first.getExecutionAddress());
    assertThat(builder.getBalance()).isEqualTo(first.getAmount());
    assertThat(builder.getWithdrawableEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(toppedUp.getBuilders()).hasSize(newIndex + 1);
    assertThat(toppedUp.getBuilders().get(newIndex))
        .isEqualTo(builder.copyWithNewBalance(first.getAmount().plus(eth(3))));
  }

  @Test
  void aDepositToAnEmptiedExitedBuilderCanBeWithdrawnOnlyAfterTheDelay() {
    final UInt64 withdrawableEpoch = UInt64.ONE;
    final Builder exited = genesis.getBuilders().get(0).copyWithNewWithdrawableEpoch(UInt64.ONE);
    final BeaconStatePq emptied = withFirstBuilder(exited.copyWithNewBalance(UInt64.ZERO));
    final BuilderDepositRequestPq request =
        new BuilderDepositRequestPq(
            exited.getXmssPublicKey(), exited.getExecutionAddress(), eth(1));

    final Builder refilled = depositToBuilder(emptied, request).getBuilders().get(0);
    final Builder toppedUp =
        depositToBuilder(withFirstBuilder(exited), request).getBuilders().get(0);

    assertThat(refilled.getBalance()).isEqualTo(eth(1));
    assertThat(refilled.getWithdrawableEpoch())
        .isEqualTo(
            UInt64.valueOf(
                SpecConfigPq.required(izar.getConfig()).getMinBuilderWithdrawabilityDelay()));
    assertThat(toppedUp.getWithdrawableEpoch()).isEqualTo(withdrawableEpoch);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0x01", "0x02", "0xb0"})
  void depositsOfTheOldContractsAreRefundedToTheAddressInTheirCredentials(final String prefix) {
    final Bytes32 credentials = credentials(prefix);
    final DepositRequest deposit = legacyDeposit(credentials);
    final BuilderDepositRequest builderDeposit = legacyBuilderDeposit(credentials);

    final BeaconStatePq post =
        genesis.updatedPq(
            mutable -> {
              processor.processDepositRequests(mutable, List.of(deposit));
              processor.processBuilderDepositRequests(mutable, List.of(builderDeposit));
            });

    assertThat(post.getBuilderPendingWithdrawals())
        .containsExactly(refund(credentials, eth(33)), refund(credentials, eth(7)));
    assertThat(post.getPendingValidatorDeposits()).isEmpty();
    assertThat(post.getBuilders()).isEqualTo(genesis.getBuilders());
  }

  @ParameterizedTest
  @ValueSource(strings = {"0x00", "0x03", "0xb1", "0xff"})
  void depositsOfTheOldContractsWithoutAnAddressAreNotRefunded(final String prefix) {
    final Bytes32 credentials = credentials(prefix);

    final BeaconStatePq post =
        genesis.updatedPq(
            mutable -> {
              processor.processDepositRequests(mutable, List.of(legacyDeposit(credentials)));
              processor.processBuilderDepositRequests(
                  mutable, List.of(legacyBuilderDeposit(credentials)));
            });

    assertThat(post).isEqualTo(genesis);
  }

  private Bytes32 credentials(final String prefix) {
    return Bytes32.wrap(
        Bytes.concatenate(Bytes.fromHexString(prefix), dataStructureUtil.randomBytes32().slice(1)));
  }

  private DepositRequest legacyDeposit(final Bytes32 credentials) {
    return schemaDefinitions
        .getDepositRequestSchema()
        .create(
            dataStructureUtil.randomPublicKey(),
            credentials,
            eth(33),
            dataStructureUtil.randomSignature(),
            UInt64.ZERO);
  }

  private BuilderDepositRequest legacyBuilderDeposit(final Bytes32 credentials) {
    return schemaDefinitions
        .getBuilderDepositRequestSchema()
        .create(
            dataStructureUtil.randomPublicKey(),
            credentials,
            eth(7),
            dataStructureUtil.randomSignature());
  }

  private BuilderPendingWithdrawal refund(final Bytes32 credentials, final UInt64 amount) {
    return schemaDefinitions
        .getBuilderPendingWithdrawalSchema()
        .create(Eth1Address.fromBytes(credentials.slice(12)), amount, BUILDER_INDEX_DEPOSIT_REFUND);
  }

  private BeaconStatePq depositToBuilder(
      final BeaconState state, final BuilderDepositRequestPq request) {
    return BeaconStatePq.required(
        state.updated(
            mutable -> processor.processBuilderDepositRequestsPq(mutable, List.of(request))));
  }

  private static BeaconStatePq withFirstBuilder(final Builder builder) {
    return genesis.updatedPq(mutable -> mutable.getBuilders().set(0, builder));
  }

  private static PendingValidatorDeposit pendingDeposit(
      final ValidatorDepositRequest request, final int slot) {
    return new PendingValidatorDeposit(
        request.getPubkey(),
        request.getVrfRoot(),
        request.getExecutionAddress(),
        request.getMaxEffectiveBalance(),
        request.getAmount(),
        UInt64.valueOf(slot));
  }

  private BeaconStatePq consolidate(final BeaconState state) {
    final ConsolidationRequest request =
        schemaDefinitions
            .getConsolidationRequestSchema()
            .create(PqTestGenesis.getExecutionAddress(0), requestKey(0), requestKey(1));
    return BeaconStatePq.required(
        state.updated(
            mutable -> processor.processConsolidationRequests(mutable, List.of(request))));
  }

  private static XmssPublicKey key(final int index) {
    return genesis.getValidators().get(index).getXmssPublicKey();
  }

  private static BLSPublicKey requestKey(final int index) {
    return BLSPublicKey.fromBytesCompressed(
        Bytes48.wrap(Bytes.concatenate(XMSS_DEPOSIT_PREFIX, key(index).toBytes())));
  }

  private static UInt64 eth(final long amount) {
    return UInt64.valueOf(amount * ETH);
  }
}
