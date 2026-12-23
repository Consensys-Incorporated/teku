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
        .isEqualTo(root("0xe21c31f08e6a0288ef2806c4834800c1360ef3893ee6904c502171965bc9bed3"));
    assertThat(accessors.isInactivityLeak(state)).isFalse();

    final BeaconStatePq post = update(state);

    assertAttestingSet(
        post,
        5,
        List.of(
            61, 46, 31, 16, 1, 62, 47, 17, 2, 63, 33, 18, 3, 49, 34, 19, 35, 51, 21, 6, 37, 22, 53,
            38, 23, 54, 39, 55, 25, 41, 26, 11, 57, 42, 27, 58, 43, 13, 59, 29, 14, 45, 15, 10, 30,
            50),
        List.of(0, 8, 20, 28, 36, 56),
        15);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(188 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x98d8062be6bfbe27aa31da7c390aab907c8d4299b321a6a4652299c9da57a23d"));
  }

  @Test
  void everyEntrantAdmittedResetsTheBudget() {
    final BeaconStatePq state = createState(3, UInt64.valueOf(10_000 * ETH), Optional.empty());

    final BeaconStatePq post = update(state);

    assertAttestingSet(
        post,
        5,
        List.of(
            61, 46, 31, 16, 1, 62, 47, 32, 17, 2, 63, 48, 33, 18, 3, 49, 34, 19, 4, 35, 51, 36, 21,
            6, 52, 37, 22, 53, 38, 23, 8, 54, 39, 24, 55, 25, 56, 41, 26, 11, 57, 42, 27, 12, 58,
            43, 28, 13),
        List.of(0, 15, 20, 30, 59, 60),
        13);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.ZERO);
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x6486a8f9a23c197f456478bb82ea25d4c6e8b40137633dc3258c918db388425e"));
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
        .isEqualTo(root("0x170dfec59e45ccfb4fda07b3d6f21a95a1c71e8931e8d75eaf2f8940b55f0308"));
  }

  @Test
  void leakRefillsAnEmptiedCore() {
    final BeaconStatePq state = createState(9, UInt64.valueOf(600 * ETH), Optional.of(11));
    assertThat(accessors.isInactivityLeak(state)).isTrue();

    final BeaconStatePq post = update(state);

    assertAttestingSet(post, 11, List.of(61, 46, 31), List.of(10, 13, 17, 24, 27, 51), 57);
    assertThat(post.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(266 * ETH));
    assertThat(post.hashTreeRoot())
        .isEqualTo(root("0x926fbd34efefc3e56fd43556b0d28823360e97ef0112406c484c8364f92b35f8"));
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
