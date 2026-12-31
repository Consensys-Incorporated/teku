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

package tech.pegasys.teku.reference.pq;

import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import tech.pegasys.teku.ethtests.TestFork;
import tech.pegasys.teku.ethtests.finder.IzarReleaseConfig;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.reference.altair.fork.ForkUpgradeTestExecutor;
import tech.pegasys.teku.reference.altair.fork.TransitionTestExecutor;
import tech.pegasys.teku.reference.common.epoch_processing.EpochOperation;
import tech.pegasys.teku.reference.common.epoch_processing.EpochProcessingTestExecutor;
import tech.pegasys.teku.reference.common.operations.OperationsTestExecutor;
import tech.pegasys.teku.reference.fulu.networking.NetworkingTests;
import tech.pegasys.teku.reference.phase0.forkchoice.ForkChoiceTestExecutor;
import tech.pegasys.teku.reference.phase0.ssz_static.SszTestExecutor;
import tech.pegasys.teku.spec.config.YamlConfigReader;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderDepositRequestPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsSchemaPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorDepositRequest;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/** The Izar vectors' own executors (see {@code eth-reference-tests/PQ.md}). */
public class PqVectors {

  /**
   * Executors for PQ that replace the common ones: for the containers whose schema is a static
   * constant rather than the registry's, for the PQ-only containers and operations, and for its
   * rewards. The other types run with the common executors on the PQ spec.
   */
  public static final ImmutableMap<String, TestExecutor> TEST_TYPES =
      ImmutableMap.<String, TestExecutor>builder()
          .put("ssz_static/Validator", new SszTestExecutor<>(schemas -> ValidatorPq.SSZ_SCHEMA))
          .put("ssz_static/Builder", new SszTestExecutor<>(schemas -> BuilderPq.SSZ_SCHEMA))
          .put(
              "ssz_static/SignedBeaconBlockHeader",
              new SszTestExecutor<>(schemas -> SignedBeaconBlockHeader.SSZ_SCHEMA_PQ))
          .put(
              "ssz_static/ProposerSlashing",
              new SszTestExecutor<>(schemas -> ProposerSlashing.SSZ_SCHEMA_PQ))
          .put(
              "ssz_static/ValidatorPQRegistrationRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas)
                          .getValidatorPqRegistrationRequestSchema()))
          .put(
              "ssz_static/ValidatorPQRegistrationRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getValidatorPqRegistrationRequestsSchema()))
          .put(
              "ssz_static/BuilderPQRegistrationRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas)
                          .getBuilderPqRegistrationRequestSchema()))
          .put(
              "ssz_static/BuilderPQRegistrationRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getBuilderPqRegistrationRequestsSchema()))
          .put(
              "ssz_static/LegacyBuilderDepositRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas).getBuilderDepositRequestSchema()))
          .put(
              "ssz_static/LegacyBuilderDepositRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getBuilderDepositRequestsSchema()))
          .put(
              "ssz_static/ValidatorDepositRequest",
              new SszTestExecutor<>(schemas -> ValidatorDepositRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/ValidatorDepositRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getValidatorDepositRequestsSchema()))
          .put(
              "ssz_static/BuilderDepositRequest",
              new SszTestExecutor<>(schemas -> BuilderDepositRequestPq.SSZ_SCHEMA))
          .put(
              "ssz_static/PendingValidatorDeposit",
              new SszTestExecutor<>(schemas -> PendingValidatorDeposit.SSZ_SCHEMA))
          .put(
              "ssz_static/AttestingSet",
              new SszTestExecutor<>(schemas -> pq(schemas).getAttestingSetSchema()))
          .put(
              "ssz_static/AttestingSetIndices",
              new SszTestExecutor<>(
                  schemas -> pq(schemas).getAttestingSetSchema().getIndicesSchema()))
          .put("operations/randao", OperationsTestExecutor.randao())
          .put(
              "operations/builder_deposit_request",
              OperationsTestExecutor.builderDepositRequestPq())
          .put(
              "epoch_processing/pending_validator_deposits",
              new EpochProcessingTestExecutor(EpochOperation.PENDING_DEPOSITS))
          .put("rewards/basic", new RewardsTestExecutorPq())
          .put("rewards/leak", new RewardsTestExecutorPq())
          .put("rewards/random", new RewardsTestExecutorPq())
          .put("rewards/inactivity_scores", new RewardsTestExecutorPq())
          .put("fork_choice/payload_boost", new ForkChoiceTestExecutor())
          .put("xmss/verify", new XmssVerifyTestExecutor())
          .putAll(ForkUpgradeTestExecutor.FORK_UPGRADE_TEST_TYPES)
          .putAll(TransitionTestExecutor.TRANSITION_TEST_TYPES)
          .putAll(NetworkingTests.NETWORKING_TEST_TYPES)
          .build();

  private PqVectors() {}

  private static SchemaDefinitionsPq pq(final SchemaDefinitions schemas) {
    return SchemaDefinitionsPq.required(schemas);
  }

  private static ExecutionRequestsSchemaPq executionRequests(final SchemaDefinitions schemas) {
    return pq(schemas).getExecutionRequestsSchemaPq();
  }

  public static boolean isPq(final TestDefinition testDefinition) {
    return testDefinition.getFork().equals(TestFork.IZAR);
  }

  /**
   * The constants that differ from Teku's config in the spec release or in a vector's {@code
   * config.yaml}, without the fork epochs and versions: a transition test schedules its forks
   * itself.
   */
  public static Map<String, Object> constantOverrides(final TestDefinition testDefinition) {
    final Map<String, Object> releaseValues = IzarReleaseConfig.overridesFor(testDefinition);
    final Path config = testDefinition.getTestDirectory().resolve("config.yaml");
    if (!Files.exists(config)) {
      return releaseValues;
    }
    try (InputStream in = Files.newInputStream(config)) {
      final Map<String, Object> overrides = new HashMap<>(releaseValues);
      overrides.putAll(new YamlConfigReader().readValues(in));
      overrides
          .keySet()
          .removeIf(key -> key.endsWith("_FORK_EPOCH") || key.endsWith("_FORK_VERSION"));
      return Collections.unmodifiableMap(overrides);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
