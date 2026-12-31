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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodySchemaPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.MathHelpers;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq.CoreRank;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * Checks the accessors against the executable spec (consensus-specs v1.7.2, minimal) on a state
 * built the same way on both sides: 64 validators with tied and varied balances, one slashed, one
 * exiting, one inactive, and attesting sets with an orbit.
 */
class BeaconStateAccessorsPqTest {
  private static final long ETH = 1_000_000_000L;
  private static final int VALIDATOR_COUNT = 64;
  private static final AttestationData DATA =
      new AttestationData(
          UInt64.ONE,
          UInt64.ZERO,
          Bytes32.ZERO,
          new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
          new Checkpoint(UInt64.ZERO, Bytes32.ZERO));

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final PredicatesPq predicates = new PredicatesPq(config);
  private final MiscHelpersPq miscHelpers =
      new MiscHelpersPq(config, predicates, schemaDefinitions);
  private final BeaconStateAccessorsPq accessors =
      new BeaconStateAccessorsPq(config, schemaDefinitions, predicates, miscHelpers);

  private final BeaconStatePq state = createState();

  @Test
  void stateMatchesTheSpecs() {
    assertThat(state.hashTreeRoot())
        .isEqualTo(
            Bytes32.fromHexString(
                "0xe21c31f08e6a0288ef2806c4834800c1360ef3893ee6904c502171965bc9bed3"));
  }

  @Test
  void buildersHaveNoBlsKey() {
    final BeaconStatePq withBuilder =
        state.updatedPq(
            mutable ->
                mutable.getBuilders().append(new DataStructureUtil(spec).builderBuilder().build()));

    assertThat(accessors.getBuilderPubKey(withBuilder, UInt64.ZERO)).isEmpty();
  }

  @Test
  void maxLookaheadEpochIsTheLastEpochWhoseAttestingSetTheStateHolds() {
    // The state is in epoch 3 and holds the attesting sets of epochs 2 to 4
    assertThat(accessors.getMaxLookaheadEpoch(state)).isEqualTo(UInt64.valueOf(4));
    assertThat(list(accessors.getActiveValidatorIndices(state, UInt64.valueOf(4)))).isNotEmpty();
    assertThatThrownBy(() -> accessors.getActiveValidatorIndices(state, UInt64.valueOf(5)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("holds no attesting set for epoch 5");
  }

  @Test
  void activeValidatorsAreTheAttestingSet() {
    assertThat(list(accessors.getActiveValidatorIndices(state, UInt64.valueOf(2))))
        .containsExactly(
            0, 1, 2, 3, 4, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 23, 24, 25, 27,
            28, 29, 31, 32, 33, 35, 36, 37, 39, 40, 41, 43, 44, 45, 47, 48, 49, 51, 52, 53, 55, 56,
            57, 59, 60, 61, 63);
    assertThat(list(accessors.getActiveValidatorIndices(state, UInt64.valueOf(3))))
        .containsExactly(
            0, 1, 2, 3, 4, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 24, 25, 26,
            28, 29, 30, 32, 33, 34, 36, 37, 38, 40, 41, 42, 44, 45, 46, 48, 49, 50, 52, 53, 54, 56,
            57, 58, 60, 61, 62);
    assertThat(list(accessors.getActiveValidatorIndices(state, UInt64.valueOf(4))))
        .containsExactly(
            0, 1, 2, 3, 4, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 25, 26, 27,
            29, 30, 31, 33, 34, 35, 37, 38, 39, 41, 42, 43, 45, 46, 47, 49, 50, 51, 53, 54, 55, 57,
            58, 59, 61, 62, 63);
  }

  @Test
  void forkChoiceCountsTheCurrentCore() {
    assertThat(list(accessors.getForkChoiceIndices(state)))
        .containsExactly(
            0, 1, 2, 4, 6, 8, 10, 12, 13, 14, 16, 17, 18, 20, 21, 22, 24, 25, 26, 28, 29, 30, 32,
            33, 34, 36, 37, 38, 40, 41, 42, 44, 45, 46, 48, 49, 50, 52, 53, 54, 56, 57, 58, 60, 61,
            62);
  }

  @Test
  void committeeFractionsAreOfTheUnslashedCore() {
    assertThat(accessors.getProposerBoostAmount(state)).isEqualTo(UInt64.valueOf(330_400_000_000L));
    assertThat(accessors.calculateCommitteeFraction(state, config.getReorgHeadWeightThreshold()))
        .isEqualTo(UInt64.valueOf(165_200_000_000L));
    assertThat(accessors.calculateCommitteeFraction(state, config.getReorgParentWeightThreshold()))
        .isEqualTo(UInt64.valueOf(1_321_600_000_000L));

    final BeaconState slashedCoreMember =
        state.updated(
            mutable ->
                mutable.getValidators().set(1, mutable.getValidators().get(1).withSlashed(true)));
    assertThat(accessors.getProposerBoostAmount(slashedCoreMember))
        .isEqualTo(UInt64.valueOf(316_850_000_000L));
  }

  @Test
  void anEpochWithoutItsAttestingSetIsRefused() {
    assertThatThrownBy(() -> accessors.getActiveValidatorIndices(state, UInt64.valueOf(5)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no attesting set for epoch 5");
    assertThatThrownBy(() -> accessors.getAttestingSet(state, UInt64.valueOf(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void eligibleValidatorsAreThePreviousAttestingSetAndTheSlashed() {
    assertThat(list(accessors.getEligibleValidatorIndices(state)))
        .containsExactly(
            0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 23, 24, 25,
            27, 28, 29, 31, 32, 33, 35, 36, 37, 39, 40, 41, 43, 44, 45, 47, 48, 49, 51, 52, 53, 55,
            56, 57, 59, 60, 61, 63);
  }

  @Test
  void candidatesAreActiveAndUnslashed() {
    final IntList all = IntList.of(IntStream.range(0, VALIDATOR_COUNT).toArray());
    assertThat(list(accessors.getAttestingCandidates(state, UInt64.valueOf(3))))
        .containsExactlyElementsOf(without(all, 5, 7, 9));
    assertThat(list(accessors.getAttestingCandidates(state, UInt64.valueOf(11))))
        .containsExactlyElementsOf(without(all, 5, 7, 9, 11));
  }

  @Test
  void totalsMatchTheSpec() {
    assertThat(accessors.getTotalActiveStake(state)).isEqualTo(UInt64.valueOf(9_186L * ETH));
    assertThat(accessors.getTotalCoreBalance(state)).isEqualTo(UInt64.valueOf(6_608L * ETH));
    assertThat(accessors.getTotalActiveBalance(state)).isEqualTo(UInt64.valueOf(7_369L * ETH));
    assertThat(accessors.getBaseRewardPerIncrement(state)).isEqualTo(UInt64.valueOf(21_116));
  }

  // The core has 6,608 ETH. Minimal's quotients are 8 for activations, 16 for exits and core
  // entry, and 32 for consolidations
  @Test
  void churnLimitsAreSharesOfTheCoresStake() {
    final BeaconStatePq moreStakeInTheOrbit =
        withEffectiveBalances(
            state,
            accessors.getAttestingSet(state, UInt64.valueOf(3)).getOrbit().asListUnboxed(),
            2_048L * ETH);
    assertThat(accessors.getTotalActiveBalance(moreStakeInTheOrbit))
        .isEqualTo(UInt64.valueOf(16_848L * ETH));

    for (final BeaconStatePq each : List.of(state, moreStakeInTheOrbit)) {
      // Above the maximum of Gloas, 128 ETH in minimal
      assertThat(accessors.getActivationChurnLimit(each)).isEqualTo(UInt64.valueOf(826L * ETH));
      assertThat(accessors.getExitChurnLimit(each)).isEqualTo(UInt64.valueOf(413L * ETH));
      assertThat(accessors.getCoreEntryChurnLimit(each)).isEqualTo(UInt64.valueOf(413L * ETH));
      assertThat(accessors.getConsolidationChurnLimit(each)).isEqualTo(UInt64.valueOf(206L * ETH));
    }
  }

  @Test
  void onlyCoreEntryCountsTheEffectiveBalanceUpdatesOfItsEpochTransition() {
    assertThat(accessors.getExitChurnLimit(state)).isEqualTo(UInt64.valueOf(413L * ETH));

    // Validator 1 is in the core. With 32 ETH less the core has 6,576 ETH, and a 16th is 411 ETH
    final BeaconStatePq updated =
        withEffectiveBalances(
            state,
            List.of(UInt64.ONE),
            state.getValidators().get(1).getEffectiveBalance().longValue() - 32 * ETH);

    assertThat(accessors.getCoreEntryChurnLimit(updated)).isEqualTo(UInt64.valueOf(411L * ETH));
    assertThat(accessors.getExitChurnLimit(updated)).isEqualTo(UInt64.valueOf(413L * ETH));
  }

  private static BeaconStatePq withEffectiveBalances(
      final BeaconStatePq state, final List<UInt64> indices, final long effectiveBalance) {
    return state.updatedPq(
        mutable -> {
          for (final UInt64 index : indices) {
            mutable
                .getValidators()
                .update(
                    index.intValue(),
                    validator -> validator.withEffectiveBalance(UInt64.valueOf(effectiveBalance)));
          }
        });
  }

  @Test
  void coreEntryChurnHasItsOwnQuotient() {
    final SpecConfigPq coreEntryQuotient =
        SpecConfigPq.required(
            TestSpecFactory.createMinimalPq(
                    builder ->
                        builder.pqBuilder(pq -> pq.coreEntryChurnLimitQuotient(UInt64.valueOf(7))))
                .forMilestone(SpecMilestone.IZAR)
                .getConfig());
    final BeaconStateAccessorsPq coreEntryAccessors =
        new BeaconStateAccessorsPq(coreEntryQuotient, schemaDefinitions, predicates, miscHelpers);

    // A 7th of 6,608 ETH
    assertThat(coreEntryAccessors.getCoreEntryChurnLimit(state))
        .isEqualTo(UInt64.valueOf(944L * ETH));
    assertThat(coreEntryAccessors.getExitChurnLimit(state)).isEqualTo(UInt64.valueOf(413L * ETH));
  }

  @Test
  void onlyConsolidationsHaveNoMinimumChurn() {
    final SpecConfigPq mainnetQuotients =
        SpecConfigPq.required(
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
                                        .coreEntryChurnLimitQuotient(UInt64.valueOf(32768))))
                .forMilestone(SpecMilestone.IZAR)
                .getConfig());
    final BeaconStateAccessorsPq mainnetAccessors =
        new BeaconStateAccessorsPq(mainnetQuotients, schemaDefinitions, predicates, miscHelpers);
    final UInt64 minimum = UInt64.valueOf(64L * ETH);

    assertThat(mainnetAccessors.getActivationChurnLimit(state)).isEqualTo(minimum);
    assertThat(mainnetAccessors.getExitChurnLimit(state)).isEqualTo(minimum);
    assertThat(mainnetAccessors.getCoreEntryChurnLimit(state)).isEqualTo(minimum);
    assertThat(mainnetAccessors.getConsolidationChurnLimit(state)).isEqualTo(UInt64.ZERO);
  }

  @Test
  void proposersAreDrawnFromAllCandidates() {
    assertThat(accessors.getBeaconProposerIndices(state, UInt64.valueOf(3)))
        .containsExactly(32, 1, 50, 32, 12, 47, 25, 35);
    assertThat(accessors.getBeaconProposerIndices(state, UInt64.valueOf(4)))
        .containsExactly(2, 51, 58, 49, 32, 27, 38, 32);
  }

  @Test
  void coreRanksBreakTiesByTheEpochHash() {
    final UInt64 epoch = UInt64.valueOf(4);
    assertThat(accessors.getCoreRank(state, epoch, 0))
        .isEqualTo(rank(8_160L * ETH, "2719794252674384101", 0));
    assertThat(accessors.getCoreRank(state, epoch, 10))
        .isEqualTo(rank(8_160L * ETH, "15303714615647208998", 10));
    assertThat(accessors.getCoreRank(state, epoch, 20))
        .isEqualTo(rank(8_160L * ETH, "5402917455515335135", 20));
    assertThat(accessors.getCoreRank(state, epoch, 30))
        .isEqualTo(rank(8_160L * ETH, "16737787184598407521", 30));
    assertThat(accessors.getCoreRank(state, epoch, 1))
        .isEqualTo(rank(7_921L * ETH, "1756776544317056446", 1));

    final IntFunction<CoreRank> ranks = accessors.getCoreRanks(state, epoch);
    final List<Integer> byRank =
        accessors
            .getAttestingCandidates(state, epoch)
            .intStream()
            .boxed()
            .sorted(Comparator.comparing(ranks::apply))
            .toList();
    assertThat(byRank)
        .containsExactly(
            61, 46, 31, 16, 1, 62, 47, 32, 17, 2, 63, 48, 33, 18, 3, 49, 34, 19, 4, 35, 51, 36, 21,
            6, 52, 37, 22, 53, 38, 23, 8, 54, 39, 24, 55, 25, 56, 41, 26, 11, 57, 42, 27, 12, 58,
            43, 28, 13, 59, 44, 29, 14, 45, 15, 50, 0, 20, 60, 10, 30, 40);
  }

  @Test
  void committeesAndPtcComeFromTheAttestingSet() {
    assertThat(list(accessors.getBeaconCommittee(state, UInt64.valueOf(26), UInt64.ZERO)))
        .containsExactly(38, 0, 61, 6, 14, 18, 2);
    assertThat(accessors.computePtc(state, UInt64.valueOf(26)).asListUnboxed())
        .extracting(UInt64::intValue)
        .containsExactly(61, 38, 6, 6, 38, 2, 6, 18);
    assertThat(accessors.computePtc(state, UInt64.valueOf(31)).asListUnboxed())
        .extracting(UInt64::intValue)
        .containsExactly(16, 50, 11, 52, 11, 16, 52, 16);
  }

  @Test
  void orbitAttestersEarnScaledBaseRewards() {
    // Validator 3 is in epoch 3's orbit, validator 1 in its core, validator 2 in epoch 2's orbit
    assertThat(accessors.getAttesterBaseReward(state, 3, UInt64.valueOf(3)))
        .isEqualTo(UInt64.valueOf(15_013_476));
    assertThat(accessors.getAttesterBaseReward(state, 1, UInt64.valueOf(3)))
        .isEqualTo(UInt64.valueOf(5_722_436));
    assertThat(accessors.getAttesterBaseReward(state, 2, UInt64.valueOf(2)))
        .isEqualTo(UInt64.valueOf(16_090_392));
  }

  @Test
  void signatureCountsCoverAttestationsOnly() {
    // Minimal: MAX_ATTESTATION_SIGNATURES_PER_BLOCK 128
    final BeaconBlockBodyPq body =
        body(List.of(attestation(3), attestation(2)), List.of(slashing(2, 1)));
    assertThat(BeaconStateAccessorsPq.getAttestationSignatureCount(body)).isEqualTo(5);
    assertThat(accessors.hasValidSignatureCounts(body)).isTrue();

    final BeaconBlockBodyPq atTheLimit =
        body(List.of(attestation(100), attestation(28)), List.of(slashing(20, 9)));
    assertThat(BeaconStateAccessorsPq.getAttestationSignatureCount(atTheLimit)).isEqualTo(128);
    assertThat(accessors.hasValidSignatureCounts(atTheLimit)).isTrue();

    final BeaconBlockBodyPq tooManySignatures =
        body(List.of(attestation(100), attestation(29)), List.of());
    assertThat(accessors.hasValidSignatureCounts(tooManySignatures)).isFalse();
  }

  private BeaconBlockBodyPq body(
      final List<Attestation> attestations, final List<AttesterSlashing> slashings) {
    final BeaconBlockBodySchemaPq bodySchema =
        (BeaconBlockBodySchemaPq) schemaDefinitions.getBeaconBlockBodySchema();
    final BeaconBlockBodyPq body = mock(BeaconBlockBodyPq.class);
    when(body.getAttestations())
        .thenReturn(bodySchema.getAttestationsSchema().createFromElements(attestations));
    when(body.getAttesterSlashings())
        .thenReturn(bodySchema.getAttesterSlashingsSchema().createFromElements(slashings));
    return body;
  }

  private Attestation attestation(final int signers) {
    final AttestationPqSchema schema =
        (AttestationPqSchema) (AttestationSchema<?>) schemaDefinitions.getAttestationSchema();
    return schema.create(
        schema.getAggregationBitsSchema().ofBits(128, IntStream.range(0, signers).toArray()),
        DATA,
        Collections.nCopies(signers, XmssSignature.empty()),
        schema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
  }

  private AttesterSlashing slashing(final int signers1, final int signers2) {
    return schemaDefinitions
        .getAttesterSlashingSchema()
        .create(indexedAttestation(signers1), indexedAttestation(signers2));
  }

  private IndexedAttestation indexedAttestation(final int signers) {
    final IndexedAttestationSchema schema = schemaDefinitions.getIndexedAttestationSchema();
    return schema.create(
        schema
            .getAttestingIndicesSchema()
            .of(IntStream.range(0, signers).mapToObj(UInt64::valueOf).toList()),
        DATA,
        Collections.nCopies(signers, XmssSignature.empty()));
  }

  @Test
  void validatorsAreFoundByXmssKey() {
    assertThat(accessors.getValidatorIndex(state, key(17))).contains(17);
    assertThat(accessors.getValidatorIndex(state, key(0))).contains(0);
    assertThat(accessors.getValidatorIndex(state, key(VALIDATOR_COUNT))).isEmpty();
  }

  private BeaconStatePq createState() {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            mutable -> {
              mutable.setSlot(UInt64.valueOf(3L * config.getSlotsPerEpoch() + 2));
              for (int i = 0; i < VALIDATOR_COUNT; i++) {
                mutable.getValidators().append(validator(i));
                mutable.getBalances().appendElement(effectiveBalance(i));
              }
              for (int i = 0; i < config.getEpochsPerHistoricalVector(); i++) {
                mutable.getRandaoMixes().setElement(i, Hash.sha256(MathHelpers.uint64ToBytes(i)));
              }
              for (int epoch = 2; epoch <= 4; epoch++) {
                mutable
                    .getAttestingSets()
                    .set(epoch % config.getAttestingSetEpochs(), attestingSet(schema, epoch));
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
        .create(UInt64.valueOf(epoch), core, orbit, UInt64.valueOf(15));
  }

  private static ValidatorPq validator(final int index) {
    return new ValidatorPq(
        0,
        key(index),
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

  private static XmssPublicKey key(final int index) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40));
  }

  private static CoreRank rank(final long shortfall, final String tieBreaker, final int index) {
    return new CoreRank(UInt64.valueOf(shortfall), UInt64.valueOf(tieBreaker), index);
  }

  private static List<Integer> list(final IntList values) {
    return values.intStream().boxed().toList();
  }

  private static List<Integer> without(final IntList all, final int... excluded) {
    final IntList excludedList = IntList.of(excluded);
    return all.intStream().filter(i -> !excludedList.contains(i)).boxed().toList();
  }
}
