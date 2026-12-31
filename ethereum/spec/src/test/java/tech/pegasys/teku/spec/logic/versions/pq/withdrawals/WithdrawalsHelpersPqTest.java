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

package tech.pegasys.teku.spec.logic.versions.pq.withdrawals;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.constants.PqConstants.BUILDER_INDEX_DEPOSIT_REFUND;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.versions.capella.Withdrawal;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingWithdrawal;
import tech.pegasys.teku.spec.logic.common.withdrawals.WithdrawalsHelpers;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;

/** Izar's withdrawals. Minimal: MAX_WITHDRAWALS_PER_PAYLOAD 4, and so 2 for the builders' queue. */
class WithdrawalsHelpersPqTest {
  private static final long ETH = 1_000_000_000L;
  // convert_builder_index_to_validator_index(BUILDER_INDEX_DEPOSIT_REFUND): 2**41 - 1
  private static final UInt64 REFUND_VALIDATOR_INDEX = UInt64.valueOf(2_199_023_255_551L);
  private static final UInt64 FIRST_BUILDER_VALIDATOR_INDEX = UInt64.valueOf(1L << 40);
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static BeaconStatePq genesis;

  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(SPEC);
  private final SpecVersion izar = SPEC.forMilestone(SpecMilestone.IZAR);
  private final WithdrawalsHelpers withdrawalsHelpers = izar.getWithdrawalsHelpers().orElseThrow();
  private BeaconStatePq state;

  @BeforeAll
  static void createGenesis() {
    genesis = BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, 64));
  }

  @BeforeEach
  void setUp() {
    // Withdrawals are only processed after a full parent block
    state =
        genesis.updatedPq(
            mutable ->
                mutable.setLatestBlockHash(mutable.getLatestExecutionPayloadBid().getBlockHash()));
  }

  @Test
  void refundsTakeAtMostHalfThePayloadAndNoBalance() {
    final List<BuilderPendingWithdrawal> refunds =
        IntStream.range(0, 5)
            .mapToObj(i -> pendingWithdrawal(BUILDER_INDEX_DEPOSIT_REFUND, eth(i + 1)))
            .toList();
    final BeaconStatePq pre =
        state.updatedPq(
            mutable -> {
              mutable.getBuilderPendingWithdrawals().appendAll(refunds);
              // Three validators have more than their maximum effective balance
              for (int index = 0; index < 3; index++) {
                mutable
                    .getBalances()
                    .setElement(index, mutable.getBalances().getElement(index).plus(eth(1)));
              }
            });

    final BeaconStatePq post = pre.updatedPq(withdrawalsHelpers::processWithdrawals);

    final List<Withdrawal> withdrawals = post.getPayloadExpectedWithdrawals().asList();
    assertThat(withdrawals)
        .extracting(Withdrawal::getValidatorIndex)
        .containsExactly(REFUND_VALIDATOR_INDEX, REFUND_VALIDATOR_INDEX, UInt64.ZERO, UInt64.ONE);
    for (int i = 0; i < 2; i++) {
      assertThat(withdrawals.get(i).getAddress().getWrappedBytes())
          .isEqualTo(refunds.get(i).getFeeRecipient().getWrappedBytes());
      assertThat(withdrawals.get(i).getAmount()).isEqualTo(refunds.get(i).getAmount());
    }
    assertThat(post.getBuilderPendingWithdrawals())
        .containsExactlyElementsOf(refunds.subList(2, 5));
    assertThat(post.getBuilders()).isEqualTo(pre.getBuilders());
    assertThat(post.getBalances().getElement(0)).isEqualTo(genesis.getBalances().getElement(0));
  }

  @Test
  void theSweepLeavesAnExitedBuilderWhatItsPendingPaymentsNeed() {
    final BeaconStatePq pre =
        withFirstBuilder(
            eth(10),
            UInt64.ZERO,
            // Only the first two fit in the payload
            List.of(eth(1), eth(2), eth(3)));

    final BeaconStatePq post = pre.updatedPq(withdrawalsHelpers::processWithdrawals);

    assertThat(post.getPayloadExpectedWithdrawals().asList())
        .extracting(Withdrawal::getAmount)
        .containsExactly(eth(1), eth(2), eth(4));
    assertThat(post.getPayloadExpectedWithdrawals().asList())
        .extracting(Withdrawal::getValidatorIndex)
        .containsOnly(FIRST_BUILDER_VALIDATOR_INDEX);
    assertThat(post.getBuilders().get(0).getBalance()).isEqualTo(eth(3));
    assertThat(post.getBuilderPendingWithdrawals()).hasSize(1);
  }

  @Test
  void theSweepSkipsABuilderThatIsNotWithdrawableYet() {
    final BeaconStatePq pre = withFirstBuilder(eth(10), UInt64.ONE, List.of());

    final BeaconStatePq post = pre.updatedPq(withdrawalsHelpers::processWithdrawals);

    assertThat(post.getPayloadExpectedWithdrawals()).isEmpty();
    assertThat(post.getBuilders()).isEqualTo(pre.getBuilders());
  }

  private BeaconStatePq withFirstBuilder(
      final UInt64 balance, final UInt64 withdrawableEpoch, final List<UInt64> pendingAmounts) {
    return state.updatedPq(
        mutable -> {
          mutable
              .getBuilders()
              .set(
                  0,
                  mutable
                      .getBuilders()
                      .get(0)
                      .copyWithNewBalance(balance)
                      .copyWithNewWithdrawableEpoch(withdrawableEpoch));
          pendingAmounts.forEach(
              amount ->
                  mutable
                      .getBuilderPendingWithdrawals()
                      .append(pendingWithdrawal(UInt64.ZERO, amount)));
        });
  }

  private BuilderPendingWithdrawal pendingWithdrawal(
      final UInt64 builderIndex, final UInt64 amount) {
    return SchemaDefinitionsPq.required(izar.getSchemaDefinitions())
        .getBuilderPendingWithdrawalSchema()
        .create(dataStructureUtil.randomEth1Address(), amount, builderIndex);
  }

  private static UInt64 eth(final long amount) {
    return UInt64.valueOf(amount * ETH);
  }
}
