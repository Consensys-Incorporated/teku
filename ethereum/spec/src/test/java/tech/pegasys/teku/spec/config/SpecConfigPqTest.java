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

package tech.pegasys.teku.spec.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.config.builder.PqBuilder;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;

class SpecConfigPqTest {

  // Values of consensus-specs' izar.yaml presets and of its config files. Mainnet has the ones of
  // the Orbit measurements: the attesting set and signature limits, and the core size cycle.
  @Test
  void mainnetHasTheSpecValues() {
    final SpecConfigPq config = load("mainnet", __ -> {});

    assertThat(config.getMilestone()).isEqualTo(SpecMilestone.IZAR);
    assertThat(config.getIzarForkVersion()).isEqualTo(Bytes4.fromHexString("0x09000000"));
    assertThat(config.getIzarForkEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(config.getPtcSizeIzar()).isEqualTo(64);
    assertThat(config.getAttestingSetLimit()).isEqualTo(32768);
    assertThat(config.getMaxAttestationSignaturesPerBlock()).isEqualTo(1600);
    assertThat(config.getMaxOrbitAttestationSignaturesPerBlock()).isEqualTo(96);
    assertThat(config.getActivationChurnLimitQuotientIzar()).isEqualTo(UInt64.valueOf(2048));
    assertThat(config.getCoreSize()).isEqualTo(4096);
    assertThat(config.getCoreSizeMax()).isEqualTo(19456);
    assertThat(config.getCoreSizeCycleEpochs()).isEqualTo(16);
    assertThat(config.getCoreSizeHoldEpochs()).isEqualTo(2);
    assertThat(config.getOrbitSize()).isEqualTo(1024);
    assertThat(config.getCoreEntryChurnLimitQuotient()).isEqualTo(UInt64.valueOf(32768));
    assertValuesSharedByThePresets(config);
  }

  @Test
  void minimalHasTheSpecValues() {
    final SpecConfigPq config = load("minimal", __ -> {});

    assertThat(config.getIzarForkVersion()).isEqualTo(Bytes4.fromHexString("0x09000001"));
    assertThat(config.getIzarForkEpoch()).isEqualTo(FAR_FUTURE_EPOCH);
    assertThat(config.getPtcSizeIzar()).isEqualTo(8);
    assertThat(config.getAttestingSetLimit()).isEqualTo(16384);
    assertThat(config.getMaxAttestationSignaturesPerBlock()).isEqualTo(128);
    assertThat(config.getMaxOrbitAttestationSignaturesPerBlock()).isEqualTo(16);
    assertThat(config.getActivationChurnLimitQuotientIzar()).isEqualTo(UInt64.valueOf(8));
    assertThat(config.getCoreSize()).isEqualTo(224);
    assertThat(config.getCoreSizeMax()).isEqualTo(224);
    assertThat(config.getCoreSizeCycleEpochs()).isEqualTo(1);
    assertThat(config.getCoreSizeHoldEpochs()).isEqualTo(2);
    assertThat(config.getOrbitSize()).isEqualTo(32);
    assertThat(config.getCoreEntryChurnLimitQuotient()).isEqualTo(UInt64.valueOf(16));
    assertValuesSharedByThePresets(config);
  }

  @Test
  void gnosisAndSwiftPresetsHaveTheSpecsMainnetValues() {
    final SpecConfigPq mainnetWithoutMeasurements =
        load(
            "mainnet",
            builder ->
                builder.pqBuilder(
                    pq -> pq.attestingSetLimit(16384).maxAttestationSignaturesPerBlock(576)));
    final List<Object> mainnet = presetValues(mainnetWithoutMeasurements);
    for (final String network : List.of("gnosis", "swift")) {
      assertThat(presetValues(load(network, __ -> {}))).describedAs(network).isEqualTo(mainnet);
    }
  }

  @Test
  void schedulingPqPullsEveryEarlierForkToItsEpoch() {
    final SpecConfigPq config = load("minimal", builder -> builder.izarForkEpoch(UInt64.ZERO));

    assertThat(
            List.of(
                config.getAltairForkEpoch(),
                config.getBellatrixForkEpoch(),
                config.getCapellaForkEpoch(),
                config.getDenebForkEpoch(),
                config.getElectraForkEpoch(),
                config.getFuluForkEpoch(),
                config.getGloasForkEpoch(),
                config.getHezeForkEpoch(),
                config.getIzarForkEpoch()))
        .containsOnly(UInt64.ZERO);
  }

  @Test
  void aForkScheduledBeforePqKeepsItsEpoch() {
    final UInt64 pqEpoch = UInt64.valueOf(7);
    final SpecConfigPq config =
        load(
            "minimal",
            builder ->
                builder
                    .altairForkEpoch(UInt64.ZERO)
                    .bellatrixForkEpoch(UInt64.valueOf(3))
                    .izarForkEpoch(pqEpoch));

    assertThat(config.getAltairForkEpoch()).isEqualTo(UInt64.ZERO);
    assertThat(config.getBellatrixForkEpoch()).isEqualTo(UInt64.valueOf(3));
    assertThat(config.getCapellaForkEpoch()).isEqualTo(pqEpoch);
    assertThat(config.getHezeForkEpoch()).isEqualTo(pqEpoch);
    assertThat(config.getIzarForkEpoch()).isEqualTo(pqEpoch);
  }

  @Test
  void forkEpochIsReadFromItsConfigKey() {
    final SpecConfig config =
        SpecConfigLoader.loadConfig("minimal", __ -> {}, Map.of("IZAR_FORK_EPOCH", "0"))
            .specConfig();

    assertThat(config.getIzarForkEpoch()).isEqualTo(UInt64.ZERO);
    assertThat(config.getHezeForkEpoch()).isEqualTo(UInt64.ZERO);
    assertThat(config.getRawConfig().get("IZAR_FORK_EPOCH")).isEqualTo(UInt64.ZERO);
    assertThat(config.getRawConfig().get("HEZE_FORK_EPOCH")).isEqualTo(UInt64.ZERO);
  }

  @Test
  void computeForkVersionIsPqsFromItsEpoch() {
    final UInt64 pqEpoch = UInt64.valueOf(7);
    final SpecConfigPq config =
        load("minimal", builder -> builder.hezeForkEpoch(UInt64.valueOf(5)).izarForkEpoch(pqEpoch));
    final MiscHelpers miscHelpers = new MiscHelpers(config);

    assertThat(miscHelpers.computeForkVersion(pqEpoch.minus(1)))
        .isEqualTo(config.getHezeForkVersion());
    assertThat(miscHelpers.computeForkVersion(pqEpoch)).isEqualTo(config.getIzarForkVersion());
    assertThat(miscHelpers.computeForkVersion(pqEpoch.plus(100)))
        .isEqualTo(config.getIzarForkVersion());
  }

  @Test
  void theAttestingSetMustFitItsLimit() {
    assertScheduledRefused(pq -> pq.coreSize(16000).orbitSize(385), "ATTESTING_SET_LIMIT");
    final SpecConfigPq config = loadScheduled(pq -> pq.coreSize(16000).orbitSize(384));
    assertThat(config.getCoreSize() + config.getOrbitSize()).isEqualTo(16384);
  }

  @Test
  void theLargestCoreOfTheSizeCycleMustFitTheAttestingSetLimit() {
    // Minimal: SLOTS_PER_EPOCH 8, ATTESTING_SET_LIMIT 16384, ORBIT_SIZE 32
    assertScheduledRefused(
        pq -> pq.coreSize(8).coreSizeMax(16360).coreSizeCycleEpochs(4), "ATTESTING_SET_LIMIT");
    assertThat(
            loadScheduled(pq -> pq.coreSize(8).coreSizeMax(16352).coreSizeCycleEpochs(4))
                .getCoreSizeMax())
        .isEqualTo(16352);
  }

  @Test
  void theCoreSizesOfACycleMustBeOrderedMultiplesOfTheSlotsPerEpoch() {
    assertScheduledRefused(
        pq -> pq.coreSize(16).coreSizeMax(8).coreSizeCycleEpochs(2), "CORE_SIZE_MAX (8)");
    assertScheduledRefused(
        pq -> pq.coreSize(9).coreSizeMax(16).coreSizeCycleEpochs(2),
        "multiples of SLOTS_PER_EPOCH");
    assertScheduledRefused(
        pq -> pq.coreSize(8).coreSizeMax(17).coreSizeCycleEpochs(2),
        "multiples of SLOTS_PER_EPOCH");
    assertScheduledRefused(pq -> pq.coreSizeCycleEpochs(0), "CORE_SIZE_CYCLE_EPOCHS (0)");
    assertScheduledRefused(pq -> pq.coreSizeHoldEpochs(0), "CORE_SIZE_HOLD_EPOCHS (0)");
    // Without a cycle CORE_SIZE_MAX has no use, and CORE_SIZE can be anything
    assertThat(
            loadScheduled(pq -> pq.coreSize(9).coreSizeMax(0).coreSizeCycleEpochs(1)).getCoreSize())
        .isEqualTo(9);
  }

  @Test
  void thePqPtcMustNotExceedThePtc() {
    assertScheduledRefused(pq -> pq.ptcSizeIzar(64), "PTC_SIZE_IZAR");
  }

  @Test
  void invariantsAreNotCheckedWhilePqIsUnscheduled() {
    final SpecConfigPq config =
        load("minimal", builder -> builder.pqBuilder(pq -> pq.ptcSizeIzar(64)));
    assertThat(config.getPtcSizeIzar()).isEqualTo(64);
  }

  @Test
  void configsWithTheSameValuesAreEqual() {
    final SpecConfigPq configA = load("mainnet", __ -> {});
    final SpecConfigPq configB = load("mainnet", __ -> {});
    final SpecConfigPq other = load("mainnet", builder -> builder.pqBuilder(pq -> pq.coreSize(1)));
    final SpecConfigPq otherParent =
        load("mainnet", builder -> builder.gloasBuilder(gloas -> gloas.maxRequestPayloads(1)));

    assertThat(configA).isEqualTo(configB);
    assertThat(configA.hashCode()).isEqualTo(configB.hashCode());
    assertThat(configA).isNotEqualTo(other);
    assertThat(configA).isNotEqualTo(otherParent);
    assertThat(configA.toVersionHeze()).contains(configA);
    assertThat(SpecConfigPq.required(configA)).isSameAs(configA);
  }

  private static void assertValuesSharedByThePresets(final SpecConfigPq config) {
    assertThat(config.getAttestingSetEpochs()).isEqualTo(3);
    assertThat(config.getMaxAttestationsIzar()).isEqualTo(16);
    assertThat(config.getMaxLegacyBuilderDepositRequestsPerPayload()).isEqualTo(64);
    assertThat(config.getMaxValidatorDepositRequestsPerPayload()).isEqualTo(64);
    assertThat(config.getMaxPendingDepositsPerEpochIzar()).isEqualTo(128);
    assertThat(config.getMaxValidatorPqRegistrationRequestsPerPayload()).isEqualTo(1024);
    assertThat(config.getMaxBuilderPqRegistrationRequestsPerPayload()).isEqualTo(1024);
    // Configs, the same in both
    assertThat(config.getUnregisteredValidatorWithdrawabilityDelay()).isEqualTo(2048);
    assertThat(config.getAttestationSubnetCountIzar()).isEqualTo(1);
    assertThat(config.getSubnetsPerNodeIzar()).isEqualTo(1);
  }

  private static List<Object> presetValues(final SpecConfigPq config) {
    return List.of(
        config.getPtcSizeIzar(),
        config.getAttestingSetEpochs(),
        config.getAttestingSetLimit(),
        config.getMaxAttestationsIzar(),
        config.getMaxAttestationSignaturesPerBlock(),
        config.getMaxOrbitAttestationSignaturesPerBlock(),
        config.getMaxLegacyBuilderDepositRequestsPerPayload(),
        config.getMaxValidatorDepositRequestsPerPayload(),
        config.getMaxPendingDepositsPerEpochIzar(),
        config.getMaxValidatorPqRegistrationRequestsPerPayload(),
        config.getMaxBuilderPqRegistrationRequestsPerPayload());
  }

  private static void assertScheduledRefused(
      final Consumer<PqBuilder> modifier, final String namedInTheMessage) {
    assertThatThrownBy(() -> loadScheduled(modifier))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(namedInTheMessage);
  }

  // Minimal with PQ from genesis
  private static SpecConfigPq loadScheduled(final Consumer<PqBuilder> modifier) {
    return load("minimal", builder -> builder.izarForkEpoch(UInt64.ZERO).pqBuilder(modifier));
  }

  private static SpecConfigPq load(
      final String network, final Consumer<SpecConfigBuilder> modifier) {
    return SpecConfigPq.required(SpecConfigLoader.loadConfig(network, modifier).specConfig());
  }
}
