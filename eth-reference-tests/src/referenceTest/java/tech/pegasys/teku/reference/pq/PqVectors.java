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

import static java.nio.charset.StandardCharsets.UTF_8;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.ATTESTING_SET_UPDATE;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.BUILDER_PENDING_PAYMENTS;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.INACTIVITY_UPDATES;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PENDING_CONSOLIDATIONS;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PENDING_DEPOSITS;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PREREGISTRATION_EXPIRY;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_EFFECTIVE_BALANCE_UPDATES;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_HISTORICAL_SUMMARIES_UPDATE;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_JUSTIFICATION_AND_FINALIZATION;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_PARTICIPATION_FLAG_UPDATES;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_RANDAO_MIXES_RESET;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_REGISTRY_UPDATES;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_REWARDS_AND_PENALTIES;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_SLASHINGS;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROCESS_SLASHINGS_RESET;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PROPOSER_LOOKAHEAD;
import static tech.pegasys.teku.reference.common.epoch_processing.EpochOperation.PTC_WINDOW;

import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.opentest4j.TestAbortedException;
import tech.pegasys.teku.ethtests.TestFork;
import tech.pegasys.teku.ethtests.finder.ReferenceTestRoot;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.reference.altair.fork.ForkUpgradeTestExecutor;
import tech.pegasys.teku.reference.altair.fork.TransitionTestExecutor;
import tech.pegasys.teku.reference.common.epoch_processing.EpochOperation;
import tech.pegasys.teku.reference.common.operations.OperationsTestExecutor;
import tech.pegasys.teku.reference.fulu.networking.NetworkingTests;
import tech.pegasys.teku.reference.phase0.forkchoice.ForkChoiceTestExecutor;
import tech.pegasys.teku.reference.phase0.ssz_static.SszTestExecutor;
import tech.pegasys.teku.spec.config.YamlConfigReader;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsSchemaPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.SetSweepThresholdRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * The rules for the PQ vectors, which come from consensus-specs branch {@code pq-orbit} and are
 * generated locally (see {@code eth-reference-tests/PQ.md}).
 *
 * <ul>
 *   <li>The vectors must come from the pinned commit: every PQ test fails when the vectors'
 *       directory names no commit or another one.
 *   <li>A suite Teku does not implement yet is ignored until the step that implements it.
 *   <li>A test that ships no data, only its config and manifest, is ignored: it checks the spec's
 *       own functions, and a Teku unit test checks the same rule.
 *   <li>A known failure is ignored with its reason.
 * </ul>
 */
public class PqVectors {

  static final String SPEC_COMMIT_RESOURCE = "pq-spec-commit";
  public static final String VECTORS_COMMIT_FILE = "consensus-specs-commit";

  /** Suites Teku runs for PQ: a test type starting with one of these runs. */
  private static final List<String> RUNNING_SUITES = List.of("ssz_static/");

  /** The test types outside {@link #RUNNING_SUITES} that run with the common executors. */
  private static final Set<String> RUNNING_TYPES =
      Set.of(
          "operations/attestation",
          "operations/attester_slashing",
          "operations/block_header",
          "operations/builder_deposit_request",
          "operations/builder_exit_request",
          "operations/consolidation_request",
          "operations/deposit_request",
          "operations/execution_payload_bid",
          "operations/parent_execution_payload",
          "operations/proposer_slashing",
          "operations/withdrawal_request",
          "operations/withdrawals",
          "finality/finality",
          "sanity/blocks",
          "sanity/slots",
          "random/random",
          "fork_choice/ex_ante",
          "fork_choice/filter_node_tree_variants",
          "fork_choice/get_head",
          "fork_choice/get_parent_payload_status",
          "fork_choice/on_attestation",
          "fork_choice/on_block",
          "fork_choice/on_execution_payload_envelope",
          "fork_choice/on_payload_attestation_message",
          "fork_choice/payload_data_availability",
          "fork_choice/payload_timeliness",
          "fork_choice/reorg",
          "fork_choice/should_apply_proposer_boost",
          "fork_choice/withholding",
          "networking/gossip_attester_slashing",
          "networking/gossip_beacon_attestation",
          "networking/gossip_beacon_block",
          "networking/gossip_data_column_sidecar",
          "networking/gossip_execution_payload_bid",
          "networking/gossip_execution_payload_envelope",
          "networking/gossip_partial_data_column_sidecar",
          "networking/gossip_payload_attestation_message",
          "networking/gossip_proposer_preferences",
          "networking/gossip_proposer_slashing");

  /**
   * Executors for PQ that replace the common ones: for the containers whose schema is a static
   * constant rather than the registry's, for the PQ-only containers and operations, for PQ's epoch
   * steps and for its rewards. The other types run with the common executors on the PQ spec.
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
              "ssz_static/ValidatorPreregistration",
              new SszTestExecutor<>(schemas -> ValidatorPreregistration.SSZ_SCHEMA))
          .put(
              "ssz_static/BuilderPreregistration",
              new SszTestExecutor<>(schemas -> BuilderPreregistration.SSZ_SCHEMA))
          .put(
              "ssz_static/ValidatorPreregistrationRequest",
              new SszTestExecutor<>(schemas -> ValidatorPreregistrationRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/ValidatorPreregistrationRequests",
              new SszTestExecutor<>(
                  schemas ->
                      executionRequests(schemas).getValidatorPreregistrationRequestsSchema()))
          .put(
              "ssz_static/BuilderPreregistrationRequest",
              new SszTestExecutor<>(schemas -> BuilderPreregistrationRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/BuilderPreregistrationRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getBuilderPreregistrationRequestsSchema()))
          .put(
              "ssz_static/VoluntaryExitRequest",
              new SszTestExecutor<>(schemas -> VoluntaryExitRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/VoluntaryExitRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getVoluntaryExitRequestsSchema()))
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
              "ssz_static/SetSweepThresholdRequest",
              new SszTestExecutor<>(schemas -> SetSweepThresholdRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/SweepThresholdRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getSweepThresholdRequestsSchema()))
          .put(
              "ssz_static/AttestingSet",
              new SszTestExecutor<>(schemas -> pq(schemas).getAttestingSetSchema()))
          .put(
              "ssz_static/AttestingSetIndices",
              new SszTestExecutor<>(
                  schemas -> pq(schemas).getAttestingSetSchema().getIndicesSchema()))
          .put("epoch_processing/attesting_set_update", epoch(ATTESTING_SET_UPDATE))
          .put(
              "epoch_processing/justification_and_finalization",
              epoch(PROCESS_JUSTIFICATION_AND_FINALIZATION))
          .put("epoch_processing/inactivity_updates", epoch(INACTIVITY_UPDATES))
          .put("epoch_processing/rewards_and_penalties", epoch(PROCESS_REWARDS_AND_PENALTIES))
          .put("epoch_processing/registry_updates", epoch(PROCESS_REGISTRY_UPDATES))
          .put("epoch_processing/slashings", epoch(PROCESS_SLASHINGS))
          .put("epoch_processing/pending_consolidations", epoch(PENDING_CONSOLIDATIONS))
          .put("epoch_processing/builder_pending_payments", epoch(BUILDER_PENDING_PAYMENTS))
          .put(
              "epoch_processing/effective_balance_updates",
              epoch(PROCESS_EFFECTIVE_BALANCE_UPDATES))
          .put("epoch_processing/slashings_reset", epoch(PROCESS_SLASHINGS_RESET))
          .put("epoch_processing/randao_mixes_reset", epoch(PROCESS_RANDAO_MIXES_RESET))
          .put(
              "epoch_processing/historical_summaries_update",
              epoch(PROCESS_HISTORICAL_SUMMARIES_UPDATE))
          .put(
              "epoch_processing/participation_flag_updates",
              epoch(PROCESS_PARTICIPATION_FLAG_UPDATES))
          .put("epoch_processing/proposer_lookahead", epoch(PROPOSER_LOOKAHEAD))
          .put("epoch_processing/ptc_window", epoch(PTC_WINDOW))
          .put("epoch_processing/pending_deposits", epoch(PENDING_DEPOSITS))
          .put("epoch_processing/pending_deposits_churn", epoch(PENDING_DEPOSITS))
          .put("epoch_processing/preregistration_expiry", epoch(PREREGISTRATION_EXPIRY))
          .put("operations/randao", OperationsTestExecutor.randao())
          .put(
              "operations/validator_preregistration_request",
              OperationsTestExecutor.validatorPreregistrationRequest())
          .put(
              "operations/builder_preregistration_request",
              OperationsTestExecutor.builderPreregistrationRequest())
          .put("operations/voluntary_exit_request", OperationsTestExecutor.voluntaryExitRequest())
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

  /**
   * The {@code ssz_static} types whose PQ container Teku does not have yet, each removed by the
   * step of docs/pq-fast/pq-fast-plan.md that adds it. Empty since D9.
   */
  static final Set<String> PENDING_SSZ_TYPES = Set.of();

  /** PQ tests that fail for reasons outside PQ, each with its reason. */
  private static final Map<String, String> KNOWN_FAILURES =
      Map.of(
          "pq - minimal - fork_choice/reorg - include_votes_another_empty_chain_with_enough_ffg_votes_previous_epoch",
          "Teku's proposer boost lacks Gloas's early-equivocation check of"
              + " should_apply_proposer_boost (issue 10608), as for the Gloas case of this test;"
              + " the spec without that check picks Teku's head",
          "pq - minimal - networking/gossip_execution_payload_bid - gossip_execution_payload_bid__valid_on_head_parent_proposer_equivocation",
          "Teku's is_bid_compatible_with_head accepts a bid on the head's parent only when the head"
              + " is late: the proposer-equivocation case is Gloas's issue 10608, as for the"
              + " fork_choice/reorg case above");

  private static final Map<Path, String> VECTORS_COMMITS = new ConcurrentHashMap<>();

  private PqVectors() {}

  private static TestExecutor epoch(final EpochOperation operation) {
    return new PqEpochProcessingTestExecutor(operation);
  }

  private static SchemaDefinitionsPq pq(final SchemaDefinitions schemas) {
    return SchemaDefinitionsPq.required(schemas);
  }

  private static ExecutionRequestsSchemaPq executionRequests(final SchemaDefinitions schemas) {
    return pq(schemas).getExecutionRequestsSchemaPq();
  }

  public static boolean isPq(final TestDefinition testDefinition) {
    return testDefinition.getFork().equals(TestFork.PQ);
  }

  /**
   * The constants that a vector's {@code config.yaml} sets, without the fork epochs and versions: a
   * transition test schedules its forks itself.
   */
  public static Map<String, Object> constantOverrides(final TestDefinition testDefinition) {
    final Path config = testDefinition.getTestDirectory().resolve("config.yaml");
    if (!Files.exists(config)) {
      return Map.of();
    }
    try (InputStream in = Files.newInputStream(config)) {
      final Map<String, Object> overrides = new HashMap<>(new YamlConfigReader().readValues(in));
      overrides
          .keySet()
          .removeIf(key -> key.endsWith("_FORK_EPOCH") || key.endsWith("_FORK_VERSION"));
      return overrides;
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** PQ_FORK_VERSION of the pin's configs, which vectors without a config of their own use. */
  public static Bytes4 pqForkVersion(final TestDefinition testDefinition) {
    return Bytes4.fromHexString(
        testDefinition.getConfigName().equals("minimal") ? "0xef000001" : "0xef000000");
  }

  /**
   * Checks the vectors' commit, then aborts a test of a suite Teku does not run yet or a known
   * failure.
   */
  public static void checkRunnable(final TestDefinition testDefinition) {
    checkVectorsCommit(testDefinition);
    final String testType = testDefinition.getTestType();
    if (!TEST_TYPES.containsKey(testType)
        && !RUNNING_TYPES.contains(testType)
        && (RUNNING_SUITES.stream().noneMatch(testType::startsWith)
            || PENDING_SSZ_TYPES.contains(testType))) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " is not run for PQ yet");
    }
    if (shipsNoData(testDefinition)) {
      throw new TestAbortedException(
          "Test "
              + testDefinition.getDisplayName()
              + " ships no data: it checks the spec's own functions, and a Teku unit test checks"
              + " the same rule");
    }
    final String knownFailure = KNOWN_FAILURES.get(testDefinition.getDisplayName());
    if (knownFailure != null) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " is a known failure: " + knownFailure);
    }
  }

  /** A spec test that yields no part writes only its config and manifest. */
  private static boolean shipsNoData(final TestDefinition testDefinition) {
    try (Stream<Path> files = Files.list(testDefinition.getTestDirectory())) {
      return files
          .map(file -> file.getFileName().toString())
          .allMatch(name -> name.equals("config.yaml") || name.equals("manifest.yaml"));
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static void checkVectorsCommit(final TestDefinition testDefinition) {
    final String pinned = pinnedCommit();
    final Path commitFile =
        ReferenceTestRoot.fromSystemProperties()
            .getSpecDirectory(testDefinition.getConfigName())
            .resolveSibling(VECTORS_COMMIT_FILE);
    final String vectorsCommit = VECTORS_COMMITS.computeIfAbsent(commitFile, PqVectors::readCommit);
    if (!vectorsCommit.equals(pinned)) {
      throw new AssertionError(
          "The PQ vectors must come from consensus-specs commit "
              + pinned
              + ", but "
              + commitFile
              + (vectorsCommit.isEmpty() ? " is missing" : " names " + vectorsCommit));
    }
  }

  static String pinnedCommit() {
    try (InputStream in = PqVectors.class.getResourceAsStream(SPEC_COMMIT_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("Resource " + SPEC_COMMIT_RESOURCE + " not found");
      }
      return new String(in.readAllBytes(), UTF_8).trim();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String readCommit(final Path commitFile) {
    if (!Files.isRegularFile(commitFile)) {
      return "";
    }
    try {
      return Files.readString(commitFile, UTF_8).trim();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
