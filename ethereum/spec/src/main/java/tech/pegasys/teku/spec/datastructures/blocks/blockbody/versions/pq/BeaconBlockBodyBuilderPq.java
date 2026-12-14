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

import static com.google.common.base.Preconditions.checkNotNull;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodyBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadHeader;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;

/** Builds a PQ body: the fields it does not have are refused rather than dropped. */
public class BeaconBlockBodyBuilderPq implements BeaconBlockBodyBuilder {

  private final BeaconBlockBodySchemaPq schema;

  private SszVector<SszByteVector> vrfRandaoReveal;
  private Bytes32 graffiti;
  private SszList<ProposerSlashing> proposerSlashings;
  private SszList<AttesterSlashing> attesterSlashings;
  private SszList<Attestation> attestations;
  private SignedExecutionPayloadBid signedExecutionPayloadBid;
  private ExecutionRequests parentExecutionRequests;

  public BeaconBlockBodyBuilderPq(final BeaconBlockBodySchemaPq schema) {
    this.schema = schema;
  }

  @Override
  public Boolean supportsVrfRandaoReveal() {
    return true;
  }

  @Override
  public BeaconBlockBodyBuilderPq vrfRandaoReveal(final SszVector<SszByteVector> vrfRandaoReveal) {
    this.vrfRandaoReveal = vrfRandaoReveal;
    return this;
  }

  @Override
  public Boolean supportsEth1DataAndDeposits() {
    return false;
  }

  @Override
  public Boolean supportsVoluntaryExits() {
    return false;
  }

  @Override
  public BeaconBlockBodyBuilderPq graffiti(final Bytes32 graffiti) {
    this.graffiti = graffiti;
    return this;
  }

  @Override
  public BeaconBlockBodyBuilderPq attestations(final SszList<Attestation> attestations) {
    this.attestations = attestations;
    return this;
  }

  @Override
  public BeaconBlockBodyBuilderPq proposerSlashings(
      final SszList<ProposerSlashing> proposerSlashings) {
    this.proposerSlashings = proposerSlashings;
    return this;
  }

  @Override
  public BeaconBlockBodyBuilderPq attesterSlashings(
      final SszList<AttesterSlashing> attesterSlashings) {
    this.attesterSlashings = attesterSlashings;
    return this;
  }

  @Override
  public Boolean supportsSignedExecutionPayloadBid() {
    return true;
  }

  @Override
  public BeaconBlockBodyBuilderPq signedExecutionPayloadBid(
      final SignedExecutionPayloadBid signedExecutionPayloadBid) {
    this.signedExecutionPayloadBid = signedExecutionPayloadBid;
    return this;
  }

  @Override
  public Boolean supportsParentExecutionRequests() {
    return true;
  }

  @Override
  public BeaconBlockBodyBuilderPq parentExecutionRequests(
      final ExecutionRequests parentExecutionRequests) {
    this.parentExecutionRequests = parentExecutionRequests;
    return this;
  }

  @Override
  public BeaconBlockBodyPq build() {
    checkNotNull(vrfRandaoReveal, "vrfRandaoReveal must be specified");
    checkNotNull(graffiti, "graffiti must be specified");
    checkNotNull(proposerSlashings, "proposerSlashings must be specified");
    checkNotNull(attesterSlashings, "attesterSlashings must be specified");
    checkNotNull(attestations, "attestations must be specified");
    checkNotNull(signedExecutionPayloadBid, "signedExecutionPayloadBid must be specified");
    checkNotNull(parentExecutionRequests, "parentExecutionRequests must be specified");
    return new BeaconBlockBodyPqImpl(
        schema,
        vrfRandaoReveal,
        SszBytes32.of(graffiti),
        proposerSlashings,
        attesterSlashings,
        attestations,
        signedExecutionPayloadBid,
        parentExecutionRequests);
  }

  // Fields a PQ body does not have

  @Override
  public BeaconBlockBodyBuilderPq randaoReveal(final BLSSignature randaoReveal) {
    throw new UnsupportedOperationException(
        "A PQ block has a VRF proof, not a RANDAO signature: use vrfRandaoReveal");
  }

  @Override
  public BeaconBlockBodyBuilderPq eth1Data(final Eth1Data eth1Data) {
    throw removed("eth1_data");
  }

  @Override
  public BeaconBlockBodyBuilderPq deposits(final SszList<Deposit> deposits) {
    throw removed("deposits");
  }

  @Override
  public BeaconBlockBodyBuilderPq voluntaryExits(
      final SszList<SignedVoluntaryExit> voluntaryExits) {
    throw removed("voluntary_exits");
  }

  @Override
  public BeaconBlockBodyBuilderPq syncAggregate(final SyncAggregate syncAggregate) {
    throw removed("sync_aggregate");
  }

  @Override
  public BeaconBlockBodyBuilderPq executionPayload(final ExecutionPayload executionPayload) {
    throw removed("execution_payload");
  }

  @Override
  public BeaconBlockBodyBuilderPq executionPayloadHeader(
      final ExecutionPayloadHeader executionPayloadHeader) {
    throw removed("execution_payload_header");
  }

  @Override
  public BeaconBlockBodyBuilderPq blsToExecutionChanges(
      final SszList<SignedBlsToExecutionChange> blsToExecutionChanges) {
    throw removed("bls_to_execution_changes");
  }

  @Override
  public BeaconBlockBodyBuilderPq blobKzgCommitments(
      final SszList<SszKZGCommitment> blobKzgCommitments) {
    throw removed("blob_kzg_commitments");
  }

  @Override
  public BeaconBlockBodyBuilderPq executionRequests(final ExecutionRequests executionRequests) {
    throw removed("execution_requests");
  }

  @Override
  public BeaconBlockBodyBuilderPq payloadAttestations(
      final SszList<PayloadAttestation> payloadAttestations) {
    throw removed("payload_attestations");
  }

  private static UnsupportedOperationException removed(final String field) {
    return new UnsupportedOperationException("A PQ block body has no " + field);
  }
}
