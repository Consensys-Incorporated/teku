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

package tech.pegasys.teku.spec.datastructures.operations;

import java.util.List;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
import tech.pegasys.teku.spec.datastructures.type.SszSignatures;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * An indexed attestation. Its signature is one BLS aggregate up to Heze and, from PQ, the leanXMSS
 * signatures of its attesters in index order, as its schema says.
 */
public class IndexedAttestation
    extends Container3<IndexedAttestation, SszUInt64List, AttestationData, SszData> {

  IndexedAttestation(final IndexedAttestationSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  IndexedAttestation(
      final IndexedAttestationSchema schema,
      final SszUInt64List attestingIndices,
      final AttestationData data,
      final BLSSignature signature) {
    super(schema, attestingIndices, data, new SszSignature(signature));
  }

  IndexedAttestation(
      final IndexedAttestationSchema schema,
      final SszUInt64List attestingIndices,
      final AttestationData data,
      final List<XmssSignature> signatures) {
    super(
        schema,
        attestingIndices,
        data,
        SszSignatures.toSszXmssSignatures(schema.getXmssSignaturesSchema(), signatures));
  }

  @Override
  public IndexedAttestationSchema getSchema() {
    return (IndexedAttestationSchema) super.getSchema();
  }

  public SszUInt64List getAttestingIndices() {
    return getField0();
  }

  public AttestationData getData() {
    return getField1();
  }

  /**
   * @throws UnsupportedOperationException if signed with leanXMSS
   */
  public BLSSignature getSignature() {
    return SszSignatures.blsSignature(getField2());
  }

  /**
   * The leanXMSS signatures of the attesters, in the order of {@link #getAttestingIndices()}.
   *
   * @throws UnsupportedOperationException if signed with BLS
   */
  public List<XmssSignature> getXmssSignatures() {
    return SszSignatures.xmssSignatures(getField2());
  }

  /**
   * @throws UnsupportedOperationException if signed with BLS
   */
  public int getXmssSignatureCount() {
    return SszSignatures.xmssSignatureCount(getField2());
  }

  public boolean isXmssSigned() {
    return getSchema().isXmssSigned();
  }
}
