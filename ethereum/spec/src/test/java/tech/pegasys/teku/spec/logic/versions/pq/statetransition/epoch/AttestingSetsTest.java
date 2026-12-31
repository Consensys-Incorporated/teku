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
import java.util.Optional;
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
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.MathHelpers;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Known answers from the spec at the pinned commit, for a crafted state of 64 validators with a
 * core of 48 and an orbit of 6 (see BeaconStateAccessorsPqTest for the state). The vectors
 * epoch_processing/attesting_set_update cover the rest; their cases without states are here.
 */
class AttestingSetsTest {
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
  private final AttestingSets attestingSets =
      new AttestingSets(config, miscHelpers, accessors, schemaDefinitions);

  @Test
  void entrantWaitsAndTheBudgetCarries() {
    final BeaconStatePq state = createState(3, UInt64.ZERO, Optional.empty());
    assertThat(state.hashTreeRoot())
        .isEqualTo(root("0xee4e94d09da67f384b122a318a5230c12df7e772087c2ecdd09d262a5d68900e"));
    assertThat(accessors.isInactivityLeak(state)).isFalse();

    final BeaconStatePq post = update(state);

    assertAttestingSet(
        post,
        5,
        List.of(
            1, 2, 3, 6, 10, 11, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 25, 26, 27, 29, 30, 31, 33,
            34, 35, 37, 38, 39, 41, 42, 43, 45, 46, 47, 49, 50, 51, 53, 54, 55, 57, 58, 59, 61, 62,
            63),
        List.of(0, 8, 20, 28, 36, 56),
        15);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(141 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0xfc1690dfa440fd12202933e58d24c5c7b2f938ecf8c28ce5f9b340c56da05375"));
  }

  @Test
  void everyEntrantAdmittedResetsTheBudget() {
    final BeaconStatePq state = createState(3, UInt64.valueOf(10_000 * ETH), Optional.empty());

    final BeaconStatePq post = update(state);

    assertAttestingSet(
        post,
        5,
        List.of(
            1, 2, 3, 4, 6, 8, 11, 12, 13, 16, 17, 18, 19, 21, 22, 23, 24, 25, 26, 27, 28, 31, 32,
            33, 34, 35, 36, 37, 38, 39, 41, 42, 43, 46, 47, 48, 49, 51, 52, 53, 54, 55, 56, 57, 58,
            61, 62, 63),
        List.of(0, 15, 20, 30, 59, 60),
        13);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.ZERO);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0xe4a16462da34cece44707f5bb73997743b0254625faf096760b8473bc02b548c"));
  }

  @Test
  void leakKeepsTheCoreAndTheCarriedBalance() {
    final BeaconStatePq state = createState(9, UInt64.valueOf(100 * ETH), Optional.empty());
    assertThat(accessors.isInactivityLeak(state)).isTrue();

    final BeaconStatePq post = update(state);

    // Validators 7 and 11 leave, having exited; no candidate enters
    assertAttestingSet(
        post,
        11,
        List.of(
            0, 1, 3, 4, 8, 12, 13, 15, 16, 17, 19, 20, 21, 23, 24, 25, 27, 28, 29, 31, 32, 33, 35,
            36, 37, 39, 40, 41, 43, 44, 45, 47, 48, 49, 51, 52, 53, 55, 56, 57, 59, 60, 61, 63),
        List.of(6, 10, 14, 26, 42, 46),
        16);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(100 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0xe94166e880aa5e89998ddeec5ea1f0157970058a3dddc4b8ba3debab633b8fe4"));
  }

  @Test
  void leakRefillsAnEmptiedCore() {
    final BeaconStatePq state = createState(9, UInt64.valueOf(600 * ETH), Optional.of(11));
    assertThat(accessors.isInactivityLeak(state)).isTrue();

    final BeaconStatePq post = update(state);

    assertAttestingSet(post, 11, List.of(31, 46, 61), List.of(10, 13, 17, 24, 27, 51), 57);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(210 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x966760daca73c891fa84317a4195b4a19ff5273ddaf30d1f7a4ef43016f6f42c"));
  }

  @Test
  void aSizeCycleRanksTheFirstCoreOfASizeAnewAndLeavesTheEntryBalance() {
    // 16, 24, 32, 40 and again from 16: epoch 5 is at its second size
    final AttestingSets cyclingSets = cyclingAttestingSets(1);

    final BeaconStatePq post =
        createState(3, UInt64.valueOf(100 * ETH), Optional.empty())
            .updatedPq(cyclingSets::processAttestingSetUpdate);

    assertAttestingSet(
        post,
        5,
        List.of(
            1, 2, 3, 4, 6, 16, 17, 18, 19, 21, 31, 32, 33, 34, 35, 36, 46, 47, 48, 49, 51, 61, 62,
            63),
        List.of(14, 20, 22, 23, 43, 57),
        37);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(100 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x319ce63768200fffb5848b3de49fb9864359f7a792a873399b83e2e818bc1ef5"));
  }

  @Test
  void aSizeCycleGoesOnDuringAnInactivityLeak() {
    final BeaconStatePq state = createState(9, UInt64.valueOf(100 * ETH), Optional.empty());
    assertThat(accessors.isInactivityLeak(state)).isTrue();

    final BeaconStatePq post = state.updatedPq(cyclingAttestingSets(1)::processAttestingSetUpdate);

    assertAttestingSet(
        post,
        11,
        List.of(
            1, 2, 3, 4, 6, 8, 16, 17, 18, 19, 21, 22, 23, 24, 25, 26, 31, 32, 33, 34, 35, 36, 37,
            38, 39, 41, 46, 47, 48, 49, 51, 52, 53, 54, 55, 56, 57, 61, 62, 63),
        List.of(14, 28, 29, 30, 42, 60),
        20);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x6dfad2375dae73a6ba58ef18ae55d7618b609464eec2d8580a9cd516599e1689"));
  }

  @Test
  void theSecondOfTheFirstTwoEpochsHasItsOwnCoreIfItStartsAnotherSize() {
    final BeaconStatePq post =
        createState(3, UInt64.ZERO, Optional.empty())
            .updatedPq(cyclingAttestingSets(1)::initializeAttestingSets);

    assertAttestingSet(
        post,
        3,
        List.of(
            1, 2, 3, 4, 6, 8, 16, 17, 18, 19, 21, 22, 23, 24, 25, 26, 31, 32, 33, 34, 35, 36, 37,
            38, 39, 41, 46, 47, 48, 49, 51, 52, 53, 54, 55, 56, 57, 61, 62, 63),
        List.of(13, 15, 20, 30, 42, 44),
        21);
    assertAttestingSet(
        post,
        4,
        List.of(1, 2, 3, 16, 17, 18, 31, 32, 33, 46, 47, 48, 49, 61, 62, 63),
        List.of(15, 27, 35, 39, 45, 58),
        45);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x0d70efcd98704d5dda774b5382c8bc339caa610a88022fb66bd986900121166a"));
  }

  @Test
  void theOtherEpochsOfASizeCopyTheCoreExactlyAndDrawTheirOwnOrbit() {
    // Epochs 4 and 5 have the same size
    final BeaconStatePq post =
        createState(3, UInt64.valueOf(100 * ETH), Optional.empty())
            .updatedPq(cyclingAttestingSets(2)::processAttestingSetUpdate);

    // Validator 7 exited in epoch 3, and the core of epoch 4 has more validators than its size: it
    // is what the test's state has, not a core this rule made
    final List<Integer> coreOfEpoch4 = pool().stream().filter(i -> i % 4 != 0).toList();
    assertThat(coreOfEpoch4).contains(7);
    assertAttestingSet(post, 5, coreOfEpoch4, List.of(8, 16, 24, 32, 52, 56), 16);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(100 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x7990b12052a771614d3c992220c576ee02371916b3fa44cc363bb65ba64b01e6"));
  }

  @Test
  void theFirstEpochOfTheNextSizeRanksItsCoreAnew() {
    // Epoch 10 is the first at 24 validators
    final BeaconStatePq post =
        createState(8, UInt64.valueOf(100 * ETH), Optional.empty())
            .updatedPq(cyclingAttestingSets(2)::processAttestingSetUpdate);

    assertAttestingSet(
        post,
        10,
        List.of(
            1, 2, 3, 4, 6, 16, 17, 18, 19, 21, 31, 32, 33, 34, 35, 36, 46, 47, 48, 49, 51, 61, 62,
            63),
        List.of(13, 23, 24, 27, 40, 59),
        36);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0xa3da980d9f1a9886bbe1306e9d136b2c1af61b971aae71d6c7919076e6c1a620"));
  }

  @Test
  void theFirstTwoEpochsShareTheirCoreIfTheyHaveTheSameSize() {
    final BeaconStatePq post =
        createState(2, UInt64.ZERO, Optional.empty())
            .updatedPq(cyclingAttestingSets(2)::initializeAttestingSets);

    final List<Integer> core =
        List.of(
            1, 2, 3, 4, 6, 16, 17, 18, 19, 21, 31, 32, 33, 34, 35, 36, 46, 47, 48, 49, 51, 61, 62,
            63);
    assertAttestingSet(post, 2, core, List.of(7, 8, 22, 25, 30, 43), 38);
    assertAttestingSet(post, 3, core, List.of(22, 25, 41, 54, 55, 58), 37);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0xf78bd663cfeea677412c76fce4329085cdd1f5675ed9640b898ca35fb82fc583"));
  }

  @Test
  void anUpgradeWithinASizeRanksItsFirstCoreAnyway() {
    // Epoch 3 is the second at 24 validators, epoch 4 the first at 32
    final BeaconStatePq post =
        createState(3, UInt64.ZERO, Optional.empty())
            .updatedPq(cyclingAttestingSets(2)::initializeAttestingSets);

    assertThat(accessors.getAttestingSet(post, UInt64.valueOf(3)).getCore()).hasSize(24);
    assertThat(accessors.getAttestingSet(post, UInt64.valueOf(4)).getCore()).hasSize(32);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x036ebbd9da024e20874eca214fde94330ed63dc7e4149f9b11bebaec75002251"));
  }

  /**
   * Cores of 16, 24, 32 and 40 validators in turn, each for {@code holdEpochs} epochs, and the same
   * orbit of 6.
   */
  private AttestingSets cyclingAttestingSets(final int holdEpochs) {
    final SpecConfigPq cyclingConfig =
        SpecConfigPq.required(
            TestSpecFactory.createMinimalPq(
                    builder ->
                        builder.pqBuilder(
                            pq ->
                                pq.coreSize(16)
                                    .coreSizeMax(40)
                                    .coreSizeCycleEpochs(4)
                                    .coreSizeHoldEpochs(holdEpochs)
                                    .orbitSize(6)))
                .forMilestone(SpecMilestone.IZAR)
                .getConfig());
    final MiscHelpersPq cyclingMiscHelpers =
        new MiscHelpersPq(cyclingConfig, predicates, schemaDefinitions);
    return new AttestingSets(
        cyclingConfig,
        cyclingMiscHelpers,
        new BeaconStateAccessorsPq(
            cyclingConfig, schemaDefinitions, predicates, cyclingMiscHelpers),
        schemaDefinitions);
  }

  private BeaconStatePq update(final BeaconStatePq state) {
    return state.updatedPq(attestingSets::processAttestingSetUpdate);
  }

  private void assertAttestingSet(
      final BeaconStatePq state,
      final int epoch,
      final List<Integer> core,
      final List<Integer> orbit,
      final int orbitCandidateCount) {
    final AttestingSet attestingSet = accessors.getAttestingSet(state, UInt64.valueOf(epoch));
    assertThat(attestingSet.getCore().asListUnboxed())
        .extracting(UInt64::intValue)
        .containsExactlyElementsOf(core);
    assertThat(attestingSet.getOrbit().asListUnboxed())
        .extracting(UInt64::intValue)
        .containsExactlyElementsOf(orbit);
    assertThat(attestingSet.getOrbitCandidateCount())
        .isEqualTo(UInt64.valueOf(orbitCandidateCount));
  }

  /**
   * The state at the third slot of {@code epoch}, finalized at genesis, holding the attesting sets
   * of the epochs around it; {@code previousCore} replaces the core of the epoch after it.
   */
  private BeaconStatePq createState(
      final int epoch, final UInt64 coreEntryBalance, final Optional<Integer> previousCore) {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            mutable -> {
              mutable.setSlot(UInt64.valueOf((long) epoch * config.getSlotsPerEpoch() + 2));
              for (int i = 0; i < VALIDATOR_COUNT; i++) {
                mutable.getValidators().append(validator(i));
                mutable.getBalances().appendElement(effectiveBalance(i));
              }
              for (int i = 0; i < config.getEpochsPerHistoricalVector(); i++) {
                mutable.getRandaoMixes().setElement(i, Hash.sha256(MathHelpers.uint64ToBytes(i)));
              }
              for (int e = epoch - 1; e <= epoch + 1; e++) {
                final int setEpoch = e;
                final List<Integer> core =
                    setEpoch == epoch + 1 && previousCore.isPresent()
                        ? List.of(previousCore.get())
                        : pool().stream().filter(i -> i % 4 != setEpoch % 4).toList();
                mutable
                    .getAttestingSets()
                    .set(
                        setEpoch % config.getAttestingSetEpochs(),
                        attestingSet(schema, setEpoch, core));
              }
              mutable.setFinalizedCheckpoint(new Checkpoint(UInt64.ZERO, Bytes32.ZERO));
              mutable.setCoreEntryBalance(coreEntryBalance);
            });
  }

  private static List<Integer> pool() {
    return IntStream.range(0, VALIDATOR_COUNT).filter(i -> i != 5 && i != 9).boxed().toList();
  }

  private static AttestingSet attestingSet(
      final BeaconStateSchemaPq schema, final int epoch, final List<Integer> core) {
    final List<UInt64> orbit =
        pool().stream().filter(i -> i % 4 == epoch % 4).limit(5).map(UInt64::valueOf).toList();
    return schema
        .getAttestingSetsSchema()
        .getAttestingSetSchema()
        .create(
            UInt64.valueOf(epoch),
            core.stream().map(UInt64::valueOf).toList(),
            orbit,
            UInt64.valueOf(15));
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

  private static XmssPublicKey key(final int index) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40));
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
