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

package tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.MathHelpers;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.RewardAndPenaltyDeltas;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.ValidatorStatuses;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.versions.gloas.util.AttestationUtilGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.util.ValidatorsUtilGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Known answers from the spec at the pinned commit for the state of AttestingSetsTest, at the last
 * slot of an epoch, with participation flags and inactivity scores. The orbit holds 5 of 16
 * candidates, so an orbit validator's scale does not divide evenly. Epoch 9 is in a leak.
 */
class EpochProcessorPqTest {
  private static final long ETH = 1_000_000_000L;
  private static final int VALIDATOR_COUNT = 64;

  private final Spec spec =
      TestSpecFactory.createMinimalPq(
          builder -> builder.pqBuilder(pq -> pq.coreSize(48).orbitSize(6)));
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final PredicatesPq predicates = new PredicatesPq(config);
  private final MiscHelpersPq miscHelpers =
      new MiscHelpersPq(config, predicates, schemaDefinitions);
  private final BeaconStateAccessorsPq accessors =
      new BeaconStateAccessorsPq(config, schemaDefinitions, predicates, miscHelpers);
  private final BeaconStateUtil beaconStateUtil =
      new BeaconStateUtil(config, predicates, miscHelpers, accessors);
  private final ValidatorStatusFactoryPq validatorStatusFactory =
      new ValidatorStatusFactoryPq(
          config,
          beaconStateUtil,
          new AttestationUtilGloas(config, schemaDefinitions, accessors, miscHelpers),
          predicates,
          miscHelpers,
          accessors);
  private final EpochProcessorPq epochProcessor =
      new EpochProcessorPq(
          config,
          miscHelpers,
          accessors,
          new BeaconStateMutatorsPq(config, miscHelpers, accessors, schemaDefinitions),
          new ValidatorsUtilGloas(config, miscHelpers, accessors),
          beaconStateUtil,
          validatorStatusFactory,
          schemaDefinitions,
          StubTimeProvider.withTimeInSeconds(0));

  private final BeaconStatePq normal = createState(3);
  private final BeaconStatePq leak = createState(9);

  @Test
  void statesMatchTheSpecs() {
    assertThat(normal.hashTreeRoot())
        .isEqualTo(root("0xf906404141af84619cb6b11dfa44a0d49f65e42a064fa5b800960096c3ff6585"));
    assertThat(leak.hashTreeRoot())
        .isEqualTo(root("0x425a75db44abedc81088aee7892a9db69d7c6f0320f749e652a57c6f5c9037a3"));
    assertThat(accessors.isInactivityLeak(normal)).isFalse();
    assertThat(accessors.isInactivityLeak(leak)).isTrue();
  }

  @Test
  void eligibleValidatorsAreThePreviousAttestingSetAndTheSlashed() {
    assertThat(eligible(normal))
        .containsExactly(
            0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 23, 24, 25,
            27, 28, 29, 31, 32, 33, 35, 36, 37, 39, 40, 41, 43, 44, 45, 47, 48, 49, 51, 52, 53, 55,
            56, 57, 59, 60, 61, 63);
  }

  @Test
  void justificationWeighsTheCore() {
    final TotalBalancesPq totals =
        (TotalBalancesPq) validatorStatusFactory.createValidatorStatuses(normal).getTotalBalances();
    assertThat(totals.getCurrentEpochCore()).isEqualTo(UInt64.valueOf(6_608L * ETH));
    assertThat(totals.getJustificationTotalBalance()).isEqualTo(totals.getCurrentEpochCore());
  }

  @Test
  void flagDeltasScaleTheOrbitAndInactivityPenaltiesDoNot() {
    assertDeltas(
        normal,
        List.of(
            137050, 4210773, 12629212, 3682484, 3418340, 0, 9248162, 0, 2361762, 0, 1591081,
            1569328, 1305183, 1041039, 685248, 512749, 4226312, 3962167, 11833673, 3433877, 497213,
            0, 0, 2377300, 2113155, 1849011, 0, 1320722, 291231, 792432, 0, 4241850, 3977706,
            3713560, 0, 0, 2921127, 2656981, 0, 2128693, 497213, 1600405, 0, 1072115, 807970,
            543826, 0, 3993243, 3729099, 0, 0, 2936664, 2672520, 2408375, 0, 1880085, 445413,
            1351797, 0, 823509, 497213, 4272925, 0, 0),
        List.of(
            274508, 0, 0, 0, 0, 2791443, 0, 2339020, 0, 0, 0, 0, 0, 0, 1403829, 0, 0, 0, 0, 0, 0,
            2565854, 0, 0, 0, 0, 0, 0, 617780, 0, 0, 0, 0, 0, 0, 2788396, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 3172796, 0, 0, 0, 0, 0, 0, 920045, 0, 0, 0, 0, 0, 0, 3400168));
  }

  @Test
  void leakPaysNoFlagRewards() {
    assertDeltas(
        leak,
        IntStream.range(0, VALIDATOR_COUNT).mapToObj(__ -> 0).toList(),
        List.of(
            878425, 0, 0, 0, 0, 2791443, 0, 2339020, 0, 0, 0, 0, 0, 0, 460210, 0, 0, 0, 0, 0, 0,
            2565854, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2788396, 0, 0, 0, 0, 0, 0, 771058, 0, 0,
            0, 0, 0, 0, 3172796, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3400168));
  }

  @Test
  void stepsMatchTheSpecs() throws Exception {
    assertThat(justify(normal).hashTreeRoot())
        .isEqualTo(root("0x2214af7b414a26043db207f2d8ced30e48d4a84c8f79c7298dc0bba1d1894039"));
    assertThat(updateInactivity(normal).hashTreeRoot())
        .isEqualTo(root("0x882af008ce6ded73a154393bd0efc4abb38784dcd6bdfc62fb90ca32c62c11c1"));
    assertThat(reward(normal).hashTreeRoot())
        .isEqualTo(root("0xde774b6d904156c6b11c8f424cf49e51745e025540661663ee2547157c4ed4a1"));
    assertThat(updateRegistry(normal).hashTreeRoot())
        .isEqualTo(root("0xaeaddd79a3478c4f21cd2c07d011cedefdd5953ae343adb5c6deca762c50e91f"));

    assertThat(justify(leak).hashTreeRoot())
        .isEqualTo(root("0x04e920035eb2240b48705ea4548ad90012b5c49a6ccfa5664f7686dd1a6d68c4"));
    assertThat(updateInactivity(leak).hashTreeRoot())
        .isEqualTo(root("0x26911e3142ef7656491180a726c0c7614c058588badf3b3fb366a164ce8483b8"));
    assertThat(reward(leak).hashTreeRoot())
        .isEqualTo(root("0x1009e8ea94e5b795e254078ce7427d664f00b6af5b1d19a5bd37be8288bd7342"));
    assertThat(updateRegistry(leak).hashTreeRoot())
        .isEqualTo(root("0x8e9e54051c555956c20f651fe2e4f681b943a1dde3f6d9fbe1bfef876f7f07de"));
  }

  private void assertDeltas(
      final BeaconStatePq state, final List<Integer> rewards, final List<Integer> penalties) {
    final RewardAndPenaltyDeltas deltas =
        epochProcessor.getRewardAndPenaltyDeltas(
            state, validatorStatusFactory.createValidatorStatuses(state));
    assertThat(IntStream.range(0, VALIDATOR_COUNT).mapToObj(i -> deltas.getDelta(i).getReward()))
        .containsExactlyElementsOf(rewards.stream().map(UInt64::valueOf).toList());
    assertThat(IntStream.range(0, VALIDATOR_COUNT).mapToObj(i -> deltas.getDelta(i).getPenalty()))
        .containsExactlyElementsOf(penalties.stream().map(UInt64::valueOf).toList());
  }

  private List<Integer> eligible(final BeaconState state) {
    final ValidatorStatuses statuses = validatorStatusFactory.createValidatorStatuses(state);
    return IntStream.range(0, VALIDATOR_COUNT)
        .filter(i -> statuses.getStatuses().get(i).isEligibleValidator())
        .boxed()
        .toList();
  }

  private BeaconState justify(final BeaconState state) throws Exception {
    return state.updated(
        mutable ->
            epochProcessor.processJustificationAndFinalization(
                mutable,
                validatorStatusFactory.createValidatorStatuses(mutable).getTotalBalances()));
  }

  private BeaconState updateInactivity(final BeaconState state) {
    return state.updated(
        mutable ->
            epochProcessor.processInactivityUpdates(
                mutable, validatorStatusFactory.createValidatorStatuses(mutable)));
  }

  private BeaconState reward(final BeaconState state) throws Exception {
    return state.updated(
        mutable ->
            epochProcessor.processRewardsAndPenalties(
                mutable, validatorStatusFactory.createValidatorStatuses(mutable)));
  }

  private BeaconState updateRegistry(final BeaconState state) throws Exception {
    return state.updated(
        mutable ->
            epochProcessor.processRegistryUpdates(
                mutable, validatorStatusFactory.createValidatorStatuses(mutable).getStatuses()));
  }

  /** The state at the last slot of {@code epoch}, holding the attesting sets around it. */
  private BeaconStatePq createState(final int epoch) {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            mutable -> {
              mutable.setSlot(UInt64.valueOf((long) (epoch + 1) * config.getSlotsPerEpoch() - 1));
              for (int i = 0; i < VALIDATOR_COUNT; i++) {
                mutable.getValidators().append(validator(i));
                mutable.getBalances().appendElement(effectiveBalance(i));
                mutable
                    .getPreviousEpochParticipation()
                    .append(SszByte.of(i % 7 != 0 ? 0b111 : i % 14 == 0 ? 0b001 : 0));
                mutable
                    .getCurrentEpochParticipation()
                    .append(SszByte.of(i % 3 != 0 ? 0b111 : 0b010));
                mutable.getInactivityScores().appendElement(UInt64.valueOf(i * 3L % 50));
              }
              for (int i = 0; i < config.getEpochsPerHistoricalVector(); i++) {
                mutable.getRandaoMixes().setElement(i, Hash.sha256(MathHelpers.uint64ToBytes(i)));
              }
              for (int e = epoch - 1; e <= epoch + 1; e++) {
                mutable
                    .getAttestingSets()
                    .set(e % config.getAttestingSetEpochs(), attestingSet(schema, e));
              }
            });
  }

  private static AttestingSet attestingSet(final BeaconStateSchemaPq schema, final int epoch) {
    final List<Integer> pool =
        IntStream.range(0, VALIDATOR_COUNT).filter(i -> i != 5 && i != 9).boxed().toList();
    final List<UInt64> core =
        pool.stream().filter(i -> i % 4 != epoch % 4).map(UInt64::valueOf).toList();
    final List<UInt64> orbit =
        pool.stream().filter(i -> i % 4 == epoch % 4).limit(5).map(UInt64::valueOf).toList();
    return schema
        .getAttestingSetsSchema()
        .getAttestingSetSchema()
        .create(UInt64.valueOf(epoch), core, orbit, UInt64.valueOf(16));
  }

  private static ValidatorPq validator(final int index) {
    return new ValidatorPq(
        0,
        XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40)),
        Bytes.repeat((byte) 0xAA, 40),
        Eth1Address.fromBytes(Bytes.repeat((byte) index, 20)),
        UInt64.valueOf(2_048_000_000_000L),
        effectiveBalance(index),
        index == 5,
        UInt64.ZERO,
        index == 9 ? FAR_FUTURE_EPOCH : UInt64.ZERO,
        index == 7 ? UInt64.valueOf(3) : index == 11 ? UInt64.valueOf(10) : FAR_FUTURE_EPOCH,
        index == 7 ? UInt64.valueOf(3 + 256) : index == 5 ? UInt64.valueOf(20) : FAR_FUTURE_EPOCH);
  }

  private static UInt64 effectiveBalance(final int index) {
    if (index % 10 == 0) {
      return UInt64.valueOf(32 * ETH);
    }
    return UInt64.valueOf(((index * 7919L) % 256 + 32) * ETH);
  }

  private static Bytes32 root(final String hex) {
    return Bytes32.fromHexString(hex);
  }
}
