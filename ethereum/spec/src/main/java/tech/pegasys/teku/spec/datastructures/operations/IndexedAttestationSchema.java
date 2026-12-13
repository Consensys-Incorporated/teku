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

import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.ATTESTING_INDICES_SCHEMA;

import java.util.List;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszSignatureSchema;
import tech.pegasys.teku.spec.datastructures.type.SszSignatures;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.xmss.XmssSignature;

public class IndexedAttestationSchema
    extends ContainerSchema3<IndexedAttestation, SszUInt64List, AttestationData, SszData> {

  public IndexedAttestationSchema(final String containerName, final SchemaRegistry schemaRegistry) {
    super(
        containerName,
        namedSchema("attesting_indices", schemaRegistry.get(ATTESTING_INDICES_SCHEMA)),
        namedSchema("data", AttestationData.SSZ_SCHEMA),
        namedSchema(
            "signature", SszSignatures.asAnySignatureFieldSchema(SszSignatureSchema.INSTANCE)));
  }

  /**
   * @param signatureSchema a BLS signature, or the {@code XMSSSignatures} list of PQ
   */
  protected IndexedAttestationSchema(
      final String containerName,
      final boolean[] activeFields,
      final NamedSchema<SszUInt64List> attestingIndicesSchema,
      final NamedSchema<AttestationData> dataSchema,
      final NamedSchema<? extends SszData> signatureSchema) {
    super(
        containerName,
        activeFields,
        attestingIndicesSchema,
        dataSchema,
        namedSchema(
            signatureSchema.getName(),
            SszSignatures.asAnySignatureFieldSchema(signatureSchema.getSchema())));
  }

  /** True when the signature is PQ's list of leanXMSS signatures. */
  public boolean isXmssSigned() {
    return getChildSchema(2) instanceof SszProgressiveListSchema<?> list
        && list.getElementSchema() instanceof SszXmssSignatureSchema;
  }

  /**
   * @throws IllegalStateException if signed with BLS
   */
  @SuppressWarnings("unchecked")
  SszProgressiveListSchema<SszXmssSignature> getXmssSignaturesSchema() {
    checkState(isXmssSigned(), "%s is signed with BLS", getContainerName());
    return (SszProgressiveListSchema<SszXmssSignature>) getChildSchema(2);
  }

  public SszUInt64ListSchema<?> getAttestingIndicesSchema() {
    return (SszUInt64ListSchema<?>) super.getFieldSchema0();
  }

  @Override
  public IndexedAttestation createFromBackingNode(final TreeNode node) {
    return new IndexedAttestation(this, node);
  }

  public IndexedAttestation create(
      final SszUInt64List attestingIndices,
      final AttestationData data,
      final BLSSignature signature) {
    checkState(!isXmssSigned(), "%s is signed with leanXMSS", getContainerName());
    return new IndexedAttestation(this, attestingIndices, data, signature);
  }

  public IndexedAttestation create(
      final SszUInt64List attestingIndices,
      final AttestationData data,
      final List<XmssSignature> signatures) {
    return new IndexedAttestation(this, attestingIndices, data, signatures);
  }
}
