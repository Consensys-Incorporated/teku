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

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.gloas.BeaconBlockBodyGloas;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;

/**
 * The PQ block body. A VRF proof replaces the RANDAO signature (EIP-8530). The eth1 data and
 * deposits (EIP-8015) are gone and their getters throw, since only replaced block processing reads
 * them. Voluntary exits (EIP-8531), BLS changes, payload attestations and the sync aggregate
 * (EIP-8530) are gone too: their lists report none, so code that walks a block's operations sees
 * none, and the sync aggregate is absent.
 */
public interface BeaconBlockBodyPq extends BeaconBlockBodyGloas {

  static BeaconBlockBodyPq required(final BeaconBlockBody body) {
    return body.toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected PQ block body but got " + body.getClass().getSimpleName()));
  }

  @Override
  BeaconBlockBodySchemaPq getSchema();

  /** The spec's {@code VRFProof}: the slot's VRF secret, then its sibling at each tree level. */
  SszVector<SszByteVector> getVrfRandaoRevealSsz();

  default List<Bytes> getVrfRandaoReveal() {
    return getVrfRandaoRevealSsz().stream().map(SszByteVector::getBytes).toList();
  }

  @Override
  default Optional<BeaconBlockBodyPq> toVersionPq() {
    return Optional.of(this);
  }

  @Override
  default BLSSignature getRandaoReveal() {
    throw new UnsupportedOperationException("A PQ block has a VRF proof, not a RANDAO signature");
  }

  @Override
  default SszSignature getRandaoRevealSsz() {
    throw new UnsupportedOperationException("A PQ block has a VRF proof, not a RANDAO signature");
  }

  @Override
  default Eth1Data getEth1Data() {
    throw new UnsupportedOperationException("A PQ block has no eth1_data");
  }

  @Override
  default SszList<Deposit> getDeposits() {
    throw new UnsupportedOperationException("A PQ block has no deposits");
  }

  @Override
  default SszList<SignedVoluntaryExit> getVoluntaryExits() {
    return getSchema().getNoVoluntaryExitsSchema().of();
  }

  @Override
  default SszList<SignedBlsToExecutionChange> getBlsToExecutionChanges() {
    return getSchema().getNoBlsToExecutionChangesSchema().of();
  }

  @Override
  default Optional<SszList<SignedBlsToExecutionChange>> getOptionalBlsToExecutionChanges() {
    return Optional.empty();
  }

  @Override
  default SszList<PayloadAttestation> getPayloadAttestations() {
    return getSchema().getNoPayloadAttestationsSchema().of();
  }

  @Override
  default Optional<SszList<PayloadAttestation>> getOptionalPayloadAttestations() {
    return Optional.empty();
  }

  @Override
  default SyncAggregate getSyncAggregate() {
    throw new UnsupportedOperationException("A PQ block has no sync aggregate");
  }

  @Override
  default Optional<SyncAggregate> getOptionalSyncAggregate() {
    return Optional.empty();
  }
}
