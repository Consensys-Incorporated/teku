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

package tech.pegasys.teku.reference.phase0.ssz_static;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.collect.ImmutableMap;
import java.io.IOException;
import java.nio.file.Files;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.sos.SszDeserializeException;
import tech.pegasys.teku.reference.TestDataUtils;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.BeaconBlockBodySchemaAltair;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.BlobIdentifier;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.DepositData;
import tech.pegasys.teku.spec.datastructures.operations.DepositMessage;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.VoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.ForkData;
import tech.pegasys.teku.spec.datastructures.state.SigningData;
import tech.pegasys.teku.spec.datastructures.state.ValidatorPhase0;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.phase0.BeaconStateSchemaPhase0;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsAltair;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsBellatrix;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsCapella;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsDeneb;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsFulu;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;

public class SszTestExecutor<T extends SszData> implements TestExecutor {

  private final SchemaProvider<T> sszType;

  private static final ContainerSchema ATTESTATION = SchemaDefinitions::getAttestationSchema;
  private static final ContainerSchema INDEXED_ATTESTATION =
      SchemaDefinitions::getIndexedAttestationSchema;
  private static final ContainerSchema BEACON_BLOCK_BODY =
      SchemaDefinitions::getBeaconBlockBodySchema;
  private static final ContainerSchema EXECUTION_PAYLOAD =
      schemas -> SchemaDefinitionsBellatrix.required(schemas).getExecutionPayloadSchema();
  private static final ContainerSchema EXECUTION_REQUESTS =
      schemas -> SchemaDefinitionsElectra.required(schemas).getExecutionRequestsSchema();
  private static final ContainerSchema BEACON_STATE = SchemaDefinitions::getBeaconStateSchema;
  private static final ContainerSchema DATA_COLUMN_SIDECAR =
      schemas -> SchemaDefinitionsFulu.required(schemas).getDataColumnSidecarSchema();
  private static final ContainerSchema EXECUTION_PAYLOAD_BID =
      schemas -> SchemaDefinitionsGloas.required(schemas).getExecutionPayloadBidSchema();

  public static final ImmutableMap<String, TestExecutor> SSZ_TEST_TYPES =
      ImmutableMap.<String, TestExecutor>builder()
          // SSZ Static
          .put(
              "ssz_static/AggregateAndProof",
              new SszTestExecutor<>(SchemaDefinitions::getAggregateAndProofSchema))
          .put(
              "ssz_static/Attestation",
              new SszTestExecutor<>(SchemaDefinitions::getAttestationSchema))
          .put(
              "ssz_static/AttesterSlashing",
              new SszTestExecutor<>(SchemaDefinitions::getAttesterSlashingSchema))
          .put(
              "ssz_static/SignedAggregateAndProof",
              new SszTestExecutor<>(SchemaDefinitions::getSignedAggregateAndProofSchema))
          .put(
              "ssz_static/BeaconState",
              new SszTestExecutor<>(SchemaDefinitions::getBeaconStateSchema))
          .put(
              "ssz_static/SignedBeaconBlock",
              new SszTestExecutor<>(SchemaDefinitions::getSignedBeaconBlockSchema))
          .put(
              "ssz_static/BeaconBlock",
              new SszTestExecutor<>(SchemaDefinitions::getBeaconBlockSchema))
          .put(
              "ssz_static/BeaconBlockBody",
              new SszTestExecutor<>(SchemaDefinitions::getBeaconBlockBodySchema))
          .put(
              "ssz_static/HistoricalBatch",
              new SszTestExecutor<>(SchemaDefinitions::getHistoricalBatchSchema))
          .put(
              "ssz_static/HistoricalSummary",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsCapella.required(schemas).getHistoricalSummarySchema()))
          .put(
              "ssz_static/IndexedAttestation",
              new SszTestExecutor<>(SchemaDefinitions::getIndexedAttestationSchema))
          .put(
              "ssz_static/PendingAttestation",
              new SszTestExecutor<>(
                  schemas -> {
                    assumeThat(schemas.getBeaconStateSchema())
                        .isInstanceOf(BeaconStateSchemaPhase0.class);
                    return BeaconStateSchemaPhase0.required(schemas.getBeaconStateSchema())
                        .getPendingAttestationSchema();
                  }))
          .put(
              "ssz_static/SyncCommittee",
              new SszTestExecutor<>(
                  schemas -> schemas.getBeaconStateSchema().getCurrentSyncCommitteeSchemaOrThrow()))
          .put(
              "ssz_static/SyncAggregate",
              new SszTestExecutor<>(
                  schemas ->
                      BeaconBlockBodySchemaAltair.required(schemas.getBeaconBlockBodySchema())
                          .getSyncAggregateSchema()))
          .put(
              "ssz_static/SyncCommitteeContribution",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas)
                          .getSyncCommitteeContributionSchema()))
          .put(
              "ssz_static/ContributionAndProof",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas).getContributionAndProofSchema()))
          .put(
              "ssz_static/SignedContributionAndProof",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas)
                          .getSignedContributionAndProofSchema()))
          .put(
              "ssz_static/SyncCommitteeMessage",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas).getSyncCommitteeMessageSchema()))
          .put(
              "ssz_static/SyncAggregatorSelectionData",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas)
                          .getSyncAggregatorSelectionDataSchema()))
          .put(
              "ssz_static/LightClientBootstrap",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas).getLightClientBootstrapSchema()))
          .put(
              "ssz_static/LightClientFinalityUpdate",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas)
                          .getLightClientFinalityUpdateSchema()))
          .put(
              "ssz_static/LightClientHeader",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas).getLightClientHeaderSchema()))
          .put(
              "ssz_static/LightClientOptimisticUpdate",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas)
                          .getLightClientOptimisticUpdateSchema()))
          .put("ssz_static/LightClientStore", IGNORE_TESTS)
          .put("ssz_static/LightClientSnapshot", IGNORE_TESTS)
          .put(
              "ssz_static/LightClientUpdate",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsAltair.required(schemas).getLightClientUpdateSchema()))

          // Gloas standalone progressive lists, which only have ssz_limit cases. Each is the
          // schema of a field of a container with its own handler.
          .put("ssz_static/AggregationBits", listField(ATTESTATION, "aggregation_bits"))
          .put("ssz_static/Attestations", listField(BEACON_BLOCK_BODY, "attestations"))
          .put("ssz_static/AttesterSlashings", listField(BEACON_BLOCK_BODY, "attester_slashings"))
          .put("ssz_static/AttestingIndices", listField(INDEXED_ATTESTATION, "attesting_indices"))
          .put(
              "ssz_static/BlobKZGCommitments",
              listField(EXECUTION_PAYLOAD_BID, "blob_kzg_commitments"))
          .put(
              "ssz_static/BLSToExecutionChanges",
              listField(BEACON_BLOCK_BODY, "bls_to_execution_changes"))
          .put(
              "ssz_static/BuilderDepositRequests",
              listField(EXECUTION_REQUESTS, "builder_deposits"))
          .put("ssz_static/BuilderExitRequests", listField(EXECUTION_REQUESTS, "builder_exits"))
          .put("ssz_static/ConsolidationRequests", listField(EXECUTION_REQUESTS, "consolidations"))
          .put("ssz_static/DataColumn", listField(DATA_COLUMN_SIDECAR, "column"))
          .put("ssz_static/Deposits", new SszTestExecutor<>(SchemaDefinitions::getDepositsSchema))
          .put("ssz_static/KZGProofs", listField(DATA_COLUMN_SIDECAR, "kzg_proofs"))
          .put(
              "ssz_static/PayloadAttestations",
              listField(BEACON_BLOCK_BODY, "payload_attestations"))
          .put("ssz_static/ProposerSlashings", listField(BEACON_BLOCK_BODY, "proposer_slashings"))
          .put("ssz_static/Transactions", listField(EXECUTION_PAYLOAD, "transactions"))
          .put("ssz_static/VoluntaryExits", listField(BEACON_BLOCK_BODY, "voluntary_exits"))
          .put("ssz_static/WithdrawalRequests", listField(EXECUTION_REQUESTS, "withdrawals"))
          .put("ssz_static/Withdrawals", listField(EXECUTION_PAYLOAD, "withdrawals"))

          // TODO: Partial messages (not yet implemented)
          .put("ssz_static/CellsBitList", IGNORE_TESTS)
          .put("ssz_static/PartialDataColumnHeader", IGNORE_TESTS)
          .put("ssz_static/PartialDataColumnPartsMetadata", IGNORE_TESTS)
          .put("ssz_static/PartialDataColumnSidecar", IGNORE_TESTS)
          .put("ssz_static/PartialDataColumnGroupID", IGNORE_TESTS)

          // Bellatrix types
          .put(
              "ssz_static/ExecutionPayloadHeader",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsBellatrix.required(schemas)
                          .getExecutionPayloadHeaderSchema()))
          .put(
              "ssz_static/ExecutionPayload",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsBellatrix.required(schemas).getExecutionPayloadSchema()))

          // TODO introduced in reference tests 1.7.0.beta.1
          // to be enabled when migrating to ssz engine api
          .put("ssz_static/NewPayloadRequest", IGNORE_TESTS)
          .put("ssz_static/PowBlock", IGNORE_TESTS)

          // Capella Types
          .put(
              "ssz_static/SignedBLSToExecutionChange",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsCapella.required(schemas)
                          .getSignedBlsToExecutionChangeSchema()))
          .put(
              "ssz_static/BLSToExecutionChange",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsCapella.required(schemas).getBlsToExecutionChangeSchema()))
          .put(
              "ssz_static/Withdrawal",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsCapella.required(schemas).getWithdrawalSchema()))

          // Deneb types
          .put(
              "ssz_static/BlobSidecar",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsDeneb.required(schemas).getBlobSidecarSchema()))
          .put(
              "ssz_static/BlobIdentifier",
              new SszTestExecutor<>(schemas -> BlobIdentifier.SSZ_SCHEMA))

          // Electra types
          .put(
              "ssz_static/ExecutionRequests",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas).getExecutionRequestsSchema()))
          .put(
              "ssz_static/DepositRequest",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsElectra.required(schemas).getDepositRequestSchema()))
          .put(
              "ssz_static/WithdrawalRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas).getWithdrawalRequestSchema()))
          .put(
              "ssz_static/ConsolidationRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas).getConsolidationRequestSchema()))
          .put(
              "ssz_static/PendingDeposit",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsElectra.required(schemas).getPendingDepositSchema()))
          .put(
              "ssz_static/PendingConsolidation",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas).getPendingConsolidationSchema()))
          .put(
              "ssz_static/PendingPartialWithdrawal",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas)
                          .getPendingPartialWithdrawalSchema()))
          .put(
              "ssz_static/SingleAttestation",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsElectra.required(schemas).getSingleAttestationSchema()))

          // Fulu types
          .put(
              "ssz_static/DataColumnsByRootIdentifier",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsFulu.required(schemas)
                          .getDataColumnsByRootIdentifierSchema()))
          .put(
              "ssz_static/DataColumnSidecar",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsFulu.required(schemas).getDataColumnSidecarSchema()))
          .put(
              "ssz_static/MatrixEntry",
              new SszTestExecutor<>(
                  schemas -> SchemaDefinitionsFulu.required(schemas).getMatrixEntrySchema()))

          // Gloas types
          .put("ssz_static/Builder", new SszTestExecutor<>(__ -> BuilderGloas.SSZ_SCHEMA))
          .put(
              "ssz_static/BuilderPendingPayment",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getBuilderPendingPaymentSchema()))
          .put(
              "ssz_static/BuilderPendingWithdrawal",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getBuilderPendingWithdrawalSchema()))
          .put(
              "ssz_static/PayloadAttestationData",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getPayloadAttestationDataSchema()))
          .put(
              "ssz_static/PayloadAttestation",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getPayloadAttestationSchema()))
          .put(
              "ssz_static/PayloadAttestationMessage",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas)
                          .getPayloadAttestationMessageSchema()))
          .put(
              "ssz_static/IndexedPayloadAttestation",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas)
                          .getIndexedPayloadAttestationSchema()))
          .put(
              "ssz_static/ExecutionPayloadBid",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getExecutionPayloadBidSchema()))
          .put(
              "ssz_static/SignedExecutionPayloadBid",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas)
                          .getSignedExecutionPayloadBidSchema()))
          .put(
              "ssz_static/ExecutionPayloadEnvelope",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getExecutionPayloadEnvelopeSchema()))
          .put(
              "ssz_static/SignedExecutionPayloadEnvelope",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas)
                          .getSignedExecutionPayloadEnvelopeSchema()))
          .put(
              "ssz_static/ProposerPreferences",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getProposerPreferencesSchema()))
          .put(
              "ssz_static/SignedProposerPreferences",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas)
                          .getSignedProposerPreferencesSchema()))
          .put(
              "ssz_static/BuilderDepositRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getBuilderDepositRequestSchema()))
          .put(
              "ssz_static/BuilderExitRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsGloas.required(schemas).getBuilderExitRequestSchema()))
          // Heze types
          .put(
              "ssz_static/ValidatorPQRegistrationRequests",
              listField(EXECUTION_REQUESTS, "validator_pq_registrations"))
          .put(
              "ssz_static/BuilderPQRegistrationRequests",
              listField(EXECUTION_REQUESTS, "builder_pq_registrations"))
          .put(
              "ssz_static/ValidatorPQRegistrations",
              listField(BEACON_STATE, "validator_pq_registrations"))
          .put(
              "ssz_static/BuilderPQRegistrations",
              listField(BEACON_STATE, "builder_pq_registrations"))
          .put(
              "ssz_static/ValidatorPQRegistrationRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas)
                          .getValidatorPqRegistrationRequestSchema()))
          .put(
              "ssz_static/BuilderPQRegistrationRequest",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas)
                          .getBuilderPqRegistrationRequestSchema()))
          .put(
              "ssz_static/ValidatorPQRegistration",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas).getValidatorPqRegistrationSchema()))
          .put(
              "ssz_static/BuilderPQRegistration",
              new SszTestExecutor<>(
                  schemas ->
                      SchemaDefinitionsHeze.required(schemas).getBuilderPqRegistrationSchema()))
          .put("ssz_static/ForkChoiceNode", IGNORE_TESTS)

          // Legacy Schemas (Not yet migrated to SchemaDefinitions)
          .put(
              "ssz_static/AttestationData", new SszTestExecutor<>(__ -> AttestationData.SSZ_SCHEMA))
          .put(
              "ssz_static/BeaconBlockHeader",
              new SszTestExecutor<>(__ -> BeaconBlockHeader.SSZ_SCHEMA))
          .put("ssz_static/Checkpoint", new SszTestExecutor<>(__ -> Checkpoint.SSZ_SCHEMA))
          .put("ssz_static/Deposit", new SszTestExecutor<>(__ -> Deposit.SSZ_SCHEMA))
          .put("ssz_static/DepositData", new SszTestExecutor<>(__ -> DepositData.SSZ_SCHEMA))
          .put("ssz_static/DepositMessage", new SszTestExecutor<>(__ -> DepositMessage.SSZ_SCHEMA))
          .put("ssz_static/Eth1Block", IGNORE_TESTS) // We don't have an Eth1Block structure
          .put("ssz_static/Eth1Data", new SszTestExecutor<>(__ -> Eth1Data.SSZ_SCHEMA))
          .put("ssz_static/Fork", new SszTestExecutor<>(__ -> Fork.SSZ_SCHEMA))
          .put("ssz_static/ForkData", new SszTestExecutor<>(__ -> ForkData.SSZ_SCHEMA))
          .put(
              "ssz_static/ProposerSlashing",
              new SszTestExecutor<>(__ -> ProposerSlashing.SSZ_SCHEMA))
          .put(
              "ssz_static/SignedBeaconBlockHeader",
              new SszTestExecutor<>(__ -> SignedBeaconBlockHeader.SSZ_SCHEMA))
          .put(
              "ssz_static/SignedVoluntaryExit",
              new SszTestExecutor<>(__ -> SignedVoluntaryExit.SSZ_SCHEMA))
          .put("ssz_static/SigningData", new SszTestExecutor<>(__ -> SigningData.SSZ_SCHEMA))
          .put("ssz_static/Validator", new SszTestExecutor<>(__ -> ValidatorPhase0.SSZ_SCHEMA))
          .put("ssz_static/VoluntaryExit", new SszTestExecutor<>(__ -> VoluntaryExit.SSZ_SCHEMA))
          .build();

  public SszTestExecutor(final SchemaProvider<T> sszType) {
    this.sszType = sszType;
  }

  @Override
  public void runTest(final TestDefinition testDefinition) throws Exception {
    final Bytes inputData = TestDataUtils.readSszData(testDefinition, "serialized.ssz_snappy");
    final SchemaDefinitions schemaDefinitions =
        testDefinition.getSpec().getGenesisSchemaDefinitions();
    final SszSchema<T> sszSchema = sszType.get(schemaDefinitions);

    // Cases of the ssz_limit suite declare in meta.yaml whether a decoder must accept them
    if (!isValid(testDefinition)) {
      assertThatThrownBy(() -> sszSchema.sszDeserialize(inputData))
          .isInstanceOf(SszDeserializeException.class);
      return;
    }

    final Bytes32 expectedRoot =
        TestDataUtils.loadYaml(testDefinition, "roots.yaml", Roots.class).getRoot();
    final T result = sszSchema.sszDeserialize(inputData);

    // Deserialize
    assertThat(result.hashTreeRoot()).isEqualTo(expectedRoot);

    // Serialize
    assertThat(result.sszSerialize()).isEqualTo(inputData);

    // Check TypeDefinition by parsing from YAML version, which ssz_limit cases don't ship
    if (Files.exists(testDefinition.getTestDirectory().resolve("value.yaml"))) {
      final T yamlResult =
          TestDataUtils.loadYaml(testDefinition, "value.yaml", sszSchema.getJsonTypeDefinition());
      assertThat(yamlResult.hashTreeRoot()).isEqualTo(expectedRoot);
    }
  }

  private static boolean isValid(final TestDefinition testDefinition) throws IOException {
    if (!Files.exists(testDefinition.getTestDirectory().resolve("meta.yaml"))) {
      return true;
    }
    return TestDataUtils.loadYaml(testDefinition, "meta.yaml", Meta.class).valid();
  }

  /** The schema of a named field of a container, e.g. a progressive list with a limit. */
  @SuppressWarnings("unchecked")
  private static <T extends SszData> SszTestExecutor<T> listField(
      final ContainerSchema containerSchema, final String fieldName) {
    return new SszTestExecutor<>(
        schemas -> {
          final SszContainerSchema<?> container =
              (SszContainerSchema<?>) containerSchema.apply(schemas);
          return (SszSchema<T>) container.getChildSchema(container.getFieldIndex(fieldName));
        });
  }

  private interface ContainerSchema extends Function<SchemaDefinitions, SszSchema<?>> {}

  private record Meta(@JsonProperty("valid") boolean valid) {}

  public interface SchemaProvider<T extends SszData> {

    SszSchema<T> get(SchemaDefinitions schemas);
  }
}
