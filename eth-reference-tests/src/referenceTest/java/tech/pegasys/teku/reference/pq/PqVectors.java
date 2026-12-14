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

import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.opentest4j.TestAbortedException;
import tech.pegasys.teku.ethtests.TestFork;
import tech.pegasys.teku.ethtests.finder.ReferenceTestRoot;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.reference.phase0.ssz_static.SszTestExecutor;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockSchema;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockSchema;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodySchemaPq;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.BuilderPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsSchemaPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ValidatorPreregistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashingSchema;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.IndexedAttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetSchema;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;

/**
 * The rules for the PQ vectors, which come from consensus-specs branch {@code pq-orbit} and are
 * generated locally (see {@code eth-reference-tests/PQ.md}).
 *
 * <ul>
 *   <li>The vectors must come from the pinned commit: every PQ test fails when the vectors'
 *       directory names no commit or another one.
 *   <li>A suite Teku does not implement yet is ignored until the step that implements it.
 *   <li>A known failure is ignored with its reason.
 * </ul>
 */
public class PqVectors {

  static final String SPEC_COMMIT_RESOURCE = "pq-spec-commit";
  public static final String VECTORS_COMMIT_FILE = "consensus-specs-commit";

  /** Suites Teku runs for PQ: a test type starting with one of these runs. */
  private static final List<String> RUNNING_SUITES = List.of("ssz_static/");

  /**
   * Executors for PQ that replace the common ones. Until the PQ schemas are switched on (D9), a new
   * container is checked here against its {@code ssz_static} vectors with its own schema.
   */
  public static final ImmutableMap<String, TestExecutor> TEST_TYPES =
      ImmutableMap.<String, TestExecutor>builder()
          .put("ssz_static/Validator", new SszTestExecutor<>(schemas -> ValidatorPq.SSZ_SCHEMA))
          .put("ssz_static/Builder", new SszTestExecutor<>(schemas -> BuilderPq.SSZ_SCHEMA))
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
              new SszTestExecutor<>(schemas -> ValidatorPqRegistrationRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/ValidatorPQRegistrationRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getValidatorPqRegistrationRequestsSchema()))
          .put(
              "ssz_static/BuilderPQRegistrationRequest",
              new SszTestExecutor<>(schemas -> BuilderPqRegistrationRequest.SSZ_SCHEMA))
          .put(
              "ssz_static/BuilderPQRegistrationRequests",
              new SszTestExecutor<>(
                  schemas -> executionRequests(schemas).getBuilderPqRegistrationRequestsSchema()))
          .put("ssz_static/ExecutionRequests", new SszTestExecutor<>(PqVectors::executionRequests))
          .put("ssz_static/Attestation", new SszTestExecutor<>(PqVectors::attestation))
          .put(
              "ssz_static/Attestations",
              new SszTestExecutor<>(
                  schemas ->
                      SszProgressiveListSchema.create(
                          attestation(schemas), config(schemas).getMaxAttestationsPq())))
          .put(
              "ssz_static/IndexedAttestation", new SszTestExecutor<>(PqVectors::indexedAttestation))
          .put("ssz_static/AttesterSlashing", new SszTestExecutor<>(PqVectors::attesterSlashing))
          .put(
              "ssz_static/AttesterSlashings",
              new SszTestExecutor<>(
                  schemas ->
                      SszProgressiveListSchema.create(
                          attesterSlashing(schemas), config(schemas).getMaxAttesterSlashingsPq())))
          .put(
              "ssz_static/SingleAttestation",
              new SszTestExecutor<>(
                  schemas ->
                      new SingleAttestationSchema(
                          "SingleAttestationPq", SszXmssSignatureSchema.INSTANCE)))
          .put(
              "ssz_static/XMSSSignatures",
              new SszTestExecutor<>(
                  schemas -> AttestationPqSchema.xmssSignaturesSchema(config(schemas))))
          .put(
              "ssz_static/AttestingSet",
              new SszTestExecutor<>(schemas -> new AttestingSetSchema(config(schemas))))
          .put(
              "ssz_static/AttestingSetIndices",
              new SszTestExecutor<>(
                  schemas -> new AttestingSetSchema(config(schemas)).getIndicesSchema()))
          .put(
              "ssz_static/BeaconState",
              new SszTestExecutor<>(
                  schemas ->
                      BeaconStateSchemaPq.create(config(schemas), schemas.getSchemaRegistry())))
          .put("ssz_static/BeaconBlockBody", new SszTestExecutor<>(PqVectors::blockBody))
          .put("ssz_static/BeaconBlock", new SszTestExecutor<>(PqVectors::block))
          .put("ssz_static/SignedBeaconBlock", new SszTestExecutor<>(PqVectors::signedBlock))
          .put(
              "ssz_static/SignedBeaconBlockHeader",
              new SszTestExecutor<>(schemas -> SignedBeaconBlockHeader.SSZ_SCHEMA_PQ))
          .put(
              "ssz_static/ProposerSlashing",
              new SszTestExecutor<>(schemas -> ProposerSlashing.SSZ_SCHEMA_PQ))
          .put(
              "ssz_static/ProposerSlashings",
              new SszTestExecutor<>(schemas -> blockBody(schemas).getProposerSlashingsSchema()))
          .build();

  /**
   * The {@code ssz_static} types whose PQ container Teku does not have yet, each removed by the
   * step of docs/pq-fast/pq-fast-plan.md that adds it.
   */
  static final Set<String> PENDING_SSZ_TYPES =
      Stream.of(
              // D9: their XMSS-signed schemas exist (C3, C4) and are switched on with the rest
              "ExecutionPayloadEnvelope",
              "SignedExecutionPayloadEnvelope",
              "SignedExecutionPayloadBid",
              "SignedProposerPreferences",
              "PayloadAttestationMessage")
          .map(type -> "ssz_static/" + type)
          .collect(Collectors.toUnmodifiableSet());

  /** PQ tests that fail for reasons outside PQ, each with its reason. */
  private static final Map<String, String> KNOWN_FAILURES = Map.of();

  private static final Map<Path, String> VECTORS_COMMITS = new ConcurrentHashMap<>();

  private PqVectors() {}

  private static ExecutionRequestsSchemaPq executionRequests(final SchemaDefinitions schemas) {
    return new ExecutionRequestsSchemaPq(schemas.getSchemaRegistry(), "ExecutionRequestsPq");
  }

  private static SpecConfigPq config(final SchemaDefinitions schemas) {
    return SpecConfigPq.required(schemas.getSchemaRegistry().getSpecConfig());
  }

  private static AttestationPqSchema attestation(final SchemaDefinitions schemas) {
    return new AttestationPqSchema(schemas.getSchemaRegistry(), config(schemas));
  }

  private static IndexedAttestationPqSchema indexedAttestation(final SchemaDefinitions schemas) {
    return new IndexedAttestationPqSchema(
        "IndexedAttestationPq", schemas.getSchemaRegistry(), config(schemas));
  }

  private static AttesterSlashingSchema attesterSlashing(final SchemaDefinitions schemas) {
    return new AttesterSlashingSchema("AttesterSlashingPq", indexedAttestation(schemas));
  }

  private static BeaconBlockBodySchemaPq blockBody(final SchemaDefinitions schemas) {
    return new BeaconBlockBodySchemaPq(
        "BeaconBlockBodyPq",
        config(schemas),
        attestation(schemas),
        attesterSlashing(schemas),
        new SignedExecutionPayloadBidSchema(
            schemas.getSchemaRegistry(),
            "SignedExecutionPayloadBidPq",
            SszXmssSignatureSchema.INSTANCE),
        executionRequests(schemas),
        schemas.getSchemaRegistry());
  }

  private static BeaconBlockSchema block(final SchemaDefinitions schemas) {
    return new BeaconBlockSchema(blockBody(schemas), "BeaconBlockPq");
  }

  private static SignedBeaconBlockSchema signedBlock(final SchemaDefinitions schemas) {
    return new SignedBeaconBlockSchema(
        block(schemas),
        "SignedBeaconBlockPq",
        SszXmssSignatureSchema.INSTANCE,
        OptionalLong.empty());
  }

  public static boolean isPq(final TestDefinition testDefinition) {
    return testDefinition.getFork().equals(TestFork.PQ);
  }

  /**
   * Checks the vectors' commit, then aborts a test of a suite Teku does not run yet or a known
   * failure.
   */
  public static void checkRunnable(final TestDefinition testDefinition) {
    checkVectorsCommit(testDefinition);
    final String testType = testDefinition.getTestType();
    if (!TEST_TYPES.containsKey(testType)
        && (RUNNING_SUITES.stream().noneMatch(testType::startsWith)
            || PENDING_SSZ_TYPES.contains(testType))) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " is not run for PQ yet");
    }
    final String knownFailure = KNOWN_FAILURES.get(testDefinition.getDisplayName());
    if (knownFailure != null) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " is a known failure: " + knownFailure);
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
