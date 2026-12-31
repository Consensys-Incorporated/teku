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

package tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq;

import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.PAYLOAD_ATTESTATION_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.SIGNED_BLS_TO_EXECUTION_CHANGE_SCHEMA;

import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema7;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodyBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.common.BlockBodyFields;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregateSchema;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodySchemaGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadSchema;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsSchemaPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashingSchema;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * {@code BeaconBlockBody} in PQ: a progressive container 13 slots wide with gaps at 1 (eth1 data),
 * 6 (deposits), 7 (voluntary exits), 8 (sync aggregate), 9 (BLS changes) and 11 (payload
 * attestations). The schemas of the removed fields throw.
 */
public class BeaconBlockBodySchemaPq
    extends ContainerSchema7<
        BeaconBlockBodyPqImpl,
        SszVector<SszByteVector>,
        SszBytes32,
        SszList<ProposerSlashing>,
        SszList<AttesterSlashing>,
        SszList<Attestation>,
        SignedExecutionPayloadBid,
        ExecutionRequests>
    implements BeaconBlockBodySchemaGloas<BeaconBlockBodyPqImpl> {

  private static final boolean[] ACTIVE_FIELDS = {
    true, false, true, true, true, true, false, false, false, false, true, false, true
  };

  private final SszListSchema<SignedVoluntaryExit, ?> noVoluntaryExitsSchema;
  private final SszListSchema<SignedBlsToExecutionChange, ?> noBlsToExecutionChangesSchema;
  private final SszListSchema<PayloadAttestation, ?> noPayloadAttestationsSchema;

  @SuppressWarnings("unchecked")
  public BeaconBlockBodySchemaPq(
      final String containerName,
      final SpecConfigPq specConfig,
      final AttestationPqSchema attestationSchema,
      final AttesterSlashingSchema attesterSlashingSchema,
      final SignedExecutionPayloadBidSchema signedExecutionPayloadBidSchema,
      final ExecutionRequestsSchemaPq executionRequestsSchema,
      final SchemaRegistry schemaRegistry) {
    super(
        containerName,
        ACTIVE_FIELDS,
        namedSchema(BlockBodyFields.RANDAO_REVEAL, VrfProofSchema.INSTANCE),
        namedSchema(BlockBodyFields.GRAFFITI, SszPrimitiveSchemas.BYTES32_SCHEMA),
        namedSchema(
            BlockBodyFields.PROPOSER_SLASHINGS,
            SszProgressiveListSchema.create(
                ProposerSlashing.SSZ_SCHEMA_PQ, specConfig.getMaxProposerSlashings())),
        namedSchema(
            BlockBodyFields.ATTESTER_SLASHINGS,
            SszProgressiveListSchema.create(
                attesterSlashingSchema, specConfig.getMaxAttesterSlashingsElectra())),
        namedSchema(
            BlockBodyFields.ATTESTATIONS,
            (SszSchema<SszList<Attestation>>)
                (SszSchema<?>)
                    SszProgressiveListSchema.create(
                        attestationSchema, specConfig.getMaxAttestationsIzar())),
        namedSchema(BlockBodyFields.SIGNED_EXECUTION_PAYLOAD_BID, signedExecutionPayloadBidSchema),
        namedSchema(
            BlockBodyFields.PARENT_EXECUTION_REQUESTS,
            SszSchema.as(ExecutionRequests.class, executionRequestsSchema)));
    checkXmssSigned(signedExecutionPayloadBidSchema);
    this.noVoluntaryExitsSchema =
        SszProgressiveListSchema.create(SignedVoluntaryExit.SSZ_SCHEMA, 0);
    this.noBlsToExecutionChangesSchema =
        SszProgressiveListSchema.create(
            schemaRegistry.get(SIGNED_BLS_TO_EXECUTION_CHANGE_SCHEMA), 0);
    this.noPayloadAttestationsSchema =
        SszProgressiveListSchema.create(schemaRegistry.get(PAYLOAD_ATTESTATION_SCHEMA), 0);
  }

  private static void checkXmssSigned(
      final SignedExecutionPayloadBidSchema signedExecutionPayloadBidSchema) {
    if (!signedExecutionPayloadBidSchema.isXmssSigned()) {
      throw new IllegalArgumentException("A PQ block body holds an XMSS-signed bid");
    }
  }

  @Override
  public SafeFuture<? extends BeaconBlockBody> createBlockBody(
      final Function<BeaconBlockBodyBuilder, SafeFuture<Void>> bodyBuilder) {
    final BeaconBlockBodyBuilderPq builder = new BeaconBlockBodyBuilderPq(this);
    return bodyBuilder.apply(builder).thenApply(__ -> builder.build());
  }

  @Override
  public BeaconBlockBodyPqImpl createEmpty() {
    return new BeaconBlockBodyPqImpl(this);
  }

  /**
   * As in Gloas: an empty body whose unsigned bid is the state's {@code
   * latest_execution_payload_bid}. The empty signature is all-zero XMSS bytes.
   */
  @Override
  public BeaconBlockBody createGenesisBody(final BeaconState genesisState) {
    final ExecutionPayloadBid latestExecutionPayloadBid =
        BeaconStateGloas.required(genesisState).getLatestExecutionPayloadBid();
    final SignedExecutionPayloadBid signedExecutionPayloadBid =
        getSignedExecutionPayloadBidSchema()
            .create(latestExecutionPayloadBid, XmssSignature.empty());
    final BeaconBlockBody emptyBody = createEmpty();
    final List<SszData> fieldValues = new ArrayList<>(emptyBody.size());
    for (int i = 0; i < emptyBody.size(); i++) {
      fieldValues.add(emptyBody.get(i));
    }
    fieldValues.set(
        getFieldIndex(BlockBodyFields.SIGNED_EXECUTION_PAYLOAD_BID), signedExecutionPayloadBid);
    return createFromFieldValues(fieldValues);
  }

  public SignedExecutionPayloadBidSchema getSignedExecutionPayloadBidSchema() {
    return (SignedExecutionPayloadBidSchema)
        getChildSchema(getFieldIndex(BlockBodyFields.SIGNED_EXECUTION_PAYLOAD_BID));
  }

  @Override
  public BeaconBlockBodyPqImpl createFromBackingNode(final TreeNode node) {
    return new BeaconBlockBodyPqImpl(this, node);
  }

  @Override
  public LongList getBlindedNodeGeneralizedIndices() {
    return LongList.of();
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<ProposerSlashing, ?> getProposerSlashingsSchema() {
    return (SszListSchema<ProposerSlashing, ?>)
        getChildSchema(getFieldIndex(BlockBodyFields.PROPOSER_SLASHINGS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<AttesterSlashing, ?> getAttesterSlashingsSchema() {
    return (SszListSchema<AttesterSlashing, ?>)
        getChildSchema(getFieldIndex(BlockBodyFields.ATTESTER_SLASHINGS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<Attestation, ?> getAttestationsSchema() {
    return (SszListSchema<Attestation, ?>)
        getChildSchema(getFieldIndex(BlockBodyFields.ATTESTATIONS));
  }

  @Override
  public ExecutionRequestsSchema<?> getParentExecutionRequestsSchema() {
    return (ExecutionRequestsSchema<?>)
        getChildSchema(getFieldIndex(BlockBodyFields.PARENT_EXECUTION_REQUESTS));
  }

  @Override
  public SszListSchema<SszKZGCommitment, ?> getBlobKzgCommitmentsSchema() {
    return getSignedExecutionPayloadBidSchema().getMessageSchema().getBlobKzgCommitmentsSchema();
  }

  // The empty lists a PQ body reports for the operations it does not have

  SszListSchema<SignedVoluntaryExit, ?> getNoVoluntaryExitsSchema() {
    return noVoluntaryExitsSchema;
  }

  SszListSchema<SignedBlsToExecutionChange, ?> getNoBlsToExecutionChangesSchema() {
    return noBlsToExecutionChangesSchema;
  }

  SszListSchema<PayloadAttestation, ?> getNoPayloadAttestationsSchema() {
    return noPayloadAttestationsSchema;
  }

  // Fields a PQ body does not have

  @Override
  public SszListSchema<Deposit, ?> getDepositsSchema() {
    throw removed("deposits");
  }

  @Override
  public SszListSchema<SignedVoluntaryExit, ?> getVoluntaryExitsSchema() {
    throw removed("voluntary_exits");
  }

  @Override
  public SyncAggregateSchema getSyncAggregateSchema() {
    throw removed("sync_aggregate");
  }

  @Override
  public SszListSchema<SignedBlsToExecutionChange, ?> getBlsToExecutionChangesSchema() {
    throw removed("bls_to_execution_changes");
  }

  @Override
  public SszListSchema<PayloadAttestation, ?> getPayloadAttestationsSchema() {
    throw removed("payload_attestations");
  }

  @Override
  public ExecutionPayloadSchema<?> getExecutionPayloadSchema() {
    throw removed("execution_payload");
  }

  @Override
  public long getBlobKzgCommitmentsGeneralizedIndex() {
    throw removed("blob_kzg_commitments");
  }

  @Override
  public ExecutionRequestsSchema<?> getExecutionRequestsSchema() {
    throw removed("execution_requests");
  }

  private static UnsupportedOperationException removed(final String field) {
    return new UnsupportedOperationException("A PQ block body has no " + field);
  }
}
