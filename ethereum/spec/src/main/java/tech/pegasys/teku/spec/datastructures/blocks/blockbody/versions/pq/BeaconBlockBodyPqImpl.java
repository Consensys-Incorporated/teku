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

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container7;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;

public class BeaconBlockBodyPqImpl
    extends Container7<
        BeaconBlockBodyPqImpl,
        SszVector<SszByteVector>,
        SszBytes32,
        SszList<ProposerSlashing>,
        SszList<AttesterSlashing>,
        SszList<Attestation>,
        SignedExecutionPayloadBid,
        ExecutionRequests>
    implements BeaconBlockBodyPq {

  BeaconBlockBodyPqImpl(
      final BeaconBlockBodySchemaPq type,
      final SszVector<SszByteVector> vrfRandaoReveal,
      final SszBytes32 graffiti,
      final SszList<ProposerSlashing> proposerSlashings,
      final SszList<AttesterSlashing> attesterSlashings,
      final SszList<Attestation> attestations,
      final SignedExecutionPayloadBid signedExecutionPayloadBid,
      final ExecutionRequests parentExecutionRequests) {
    super(
        type,
        vrfRandaoReveal,
        graffiti,
        proposerSlashings,
        attesterSlashings,
        attestations,
        signedExecutionPayloadBid,
        parentExecutionRequests);
  }

  BeaconBlockBodyPqImpl(final BeaconBlockBodySchemaPq type) {
    super(type);
  }

  BeaconBlockBodyPqImpl(final BeaconBlockBodySchemaPq type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  @Override
  public SszVector<SszByteVector> getVrfRandaoRevealSsz() {
    return getField0();
  }

  @Override
  public Bytes32 getGraffiti() {
    return getField1().get();
  }

  @Override
  public SszBytes32 getGraffitiSsz() {
    return getField1();
  }

  @Override
  public SszList<ProposerSlashing> getProposerSlashings() {
    return getField2();
  }

  @Override
  public SszList<AttesterSlashing> getAttesterSlashings() {
    return getField3();
  }

  @Override
  public SszList<Attestation> getAttestations() {
    return getField4();
  }

  @Override
  public SignedExecutionPayloadBid getSignedExecutionPayloadBid() {
    return getField5();
  }

  @Override
  public ExecutionRequests getParentExecutionRequests() {
    return getField6();
  }

  @Override
  public BeaconBlockBodySchemaPq getSchema() {
    return (BeaconBlockBodySchemaPq) super.getSchema();
  }
}
