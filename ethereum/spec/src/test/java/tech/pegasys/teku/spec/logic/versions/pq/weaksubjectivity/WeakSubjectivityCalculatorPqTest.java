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

package tech.pegasys.teku.spec.logic.versions.pq.weaksubjectivity;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.weaksubjectivity.WeakSubjectivityCalculator;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * The spec's {@code test/pq/unittests/test_weak_subjectivity.py} (consensus-specs {@code
 * pq-orbit}), on the minimal preset with mainnet's churn quotients, so that the churn is small next
 * to the stake. Each state has 64 validators, the attesting set of epoch 0 is set as the test sets
 * it, and every churn term is computed here from the balances.
 */
class WeakSubjectivityCalculatorPqTest {
  private static final long ETH = 1_000_000_000L;
  private static final int VALIDATOR_COUNT = 64;

  private final Spec spec =
      TestSpecFactory.createMinimalPq(
          builder ->
              builder
                  .gloasBuilder(
                      gloas ->
                          gloas
                              .churnLimitQuotientGloas(UInt64.valueOf(32768))
                              .consolidationChurnLimitQuotient(UInt64.valueOf(65536)))
                  .pqBuilder(
                      pq ->
                          pq.activationChurnLimitQuotientIzar(UInt64.valueOf(2048))
                              .coreEntryChurnLimitQuotient(UInt64.valueOf(32768))));
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final WeakSubjectivityCalculator calculator =
      spec.forMilestone(SpecMilestone.IZAR).weakSubjectivityCalculator();

  @Test
  void usesThePqCalculator() {
    assertThat(calculator).isInstanceOf(WeakSubjectivityCalculatorPq.class);
  }

  /**
   * test_weak_subjectivity_period_counts_core_stake: the total is the core's stake, not the
   * attesting set's, whose orbit holds most of the stake here.
   *
   * <p>The core (validators 0-5 at 2,048 ETH) holds 12,288 ETH: exits, activations and core entry
   * take the 64 ETH minimum, consolidation rounds down to 0. The period is 256 + 10 * 12,288 / (2 *
   * 85.33 * 100) = 263 epochs; the 32,768 ETH of the attesting set (0-15) would give 275.
   */
  @Test
  void weakSubjectivityPeriodCountsCoreStake() {
    final BeaconState state =
        createState(range(0, 6), range(6, 16), index -> index < 16 ? 2048 : 32);

    assertThat(calculator.computeWeakSubjectivityPeriod(state)).isEqualTo(UInt64.valueOf(263));
  }

  /**
   * test_weak_subjectivity_period_counts_core_entry: exit churn counts at weight 2/3 and core entry
   * churn, equal to it, at weight 1/3.
   *
   * <p>The core (0-31 at 8,192 ETH) holds 262,144 ETH: exits and core entry take the 64 ETH
   * minimum, activations 128 ETH and consolidation 4 ETH. The period is 256 + 10 * 262,144 / (2 *
   * 110.67 * 100) = 374 epochs. Without core entry churn it would be 402, and at full weight 341.
   */
  @Test
  void weakSubjectivityPeriodCountsCoreEntry() {
    final BeaconState state =
        createState(range(0, 32), range(32, 64), index -> index < 32 ? 8192 : 32);

    assertThat(calculator.computeWeakSubjectivityPeriod(state)).isEqualTo(UInt64.valueOf(374));
  }

  /** The churn limits too are shares of the core's stake alone. */
  @Test
  void stakeInTheOrbitDoesNotChangeTheWeakSubjectivityPeriod() {
    final BeaconState state = createState(range(0, 32), range(32, 64), __ -> 8192);

    assertThat(calculator.computeWeakSubjectivityPeriod(state)).isEqualTo(UInt64.valueOf(374));
  }

  private BeaconState createState(
      final List<UInt64> core,
      final List<UInt64> orbit,
      final IntUnaryOperator effectiveBalanceEth) {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            mutable -> {
              for (int i = 0; i < VALIDATOR_COUNT; i++) {
                final UInt64 balance = UInt64.valueOf(effectiveBalanceEth.applyAsInt(i) * ETH);
                mutable.getValidators().append(validator(i, balance));
                mutable.getBalances().appendElement(balance);
              }
              mutable
                  .getAttestingSets()
                  .set(
                      0,
                      schema
                          .getAttestingSetsSchema()
                          .getAttestingSetSchema()
                          .create(UInt64.ZERO, core, orbit, UInt64.valueOf(orbit.size())));
            });
  }

  private static ValidatorPq validator(final int index, final UInt64 effectiveBalance) {
    return new ValidatorPq(
        0,
        XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40)),
        Bytes.repeat((byte) 0xAA, 40),
        Eth1Address.fromBytes(Bytes.repeat((byte) index, 20)),
        UInt64.valueOf(2_048_000_000_000L),
        effectiveBalance,
        false,
        UInt64.ZERO,
        UInt64.ZERO,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH);
  }

  private static List<UInt64> range(final int from, final int to) {
    return IntStream.range(from, to).mapToObj(UInt64::valueOf).toList();
  }
}
