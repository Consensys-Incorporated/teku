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

package tech.pegasys.teku.spec.datastructures.epbs.versions.gloas;

import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.PAYLOAD_ATTESTATION_DATA_SCHEMA;

import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
import tech.pegasys.teku.spec.datastructures.type.SszSignatureSchema;
import tech.pegasys.teku.spec.datastructures.type.SszSignatures;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.xmss.XmssSignature;

public class PayloadAttestationMessageSchema
    extends ContainerSchema3<
        PayloadAttestationMessage, SszUInt64, PayloadAttestationData, SszByteVector> {

  public PayloadAttestationMessageSchema(final SchemaRegistry schemaRegistry) {
    this(schemaRegistry, "PayloadAttestationMessage", SszSignatureSchema.INSTANCE);
  }

  /** For a fork whose signatures are leanXMSS (PQ): takes the signature schema. */
  public PayloadAttestationMessageSchema(
      final SchemaRegistry schemaRegistry,
      final String containerName,
      final SszByteVectorSchema<?> signatureSchema) {
    super(
        containerName,
        namedSchema("validator_index", SszPrimitiveSchemas.UINT64_SCHEMA),
        namedSchema("data", schemaRegistry.get(PAYLOAD_ATTESTATION_DATA_SCHEMA)),
        namedSchema("signature", SszSignatures.asSignatureFieldSchema(signatureSchema)));
  }

  public PayloadAttestationMessage create(
      final UInt64 validatorIndex,
      final PayloadAttestationData data,
      final BLSSignature signature) {
    checkState(!isXmssSigned(), "%s takes a leanXMSS signature", getContainerName());
    return new PayloadAttestationMessage(this, validatorIndex, data, new SszSignature(signature));
  }

  /** For a schema that takes a leanXMSS signature. */
  public PayloadAttestationMessage create(
      final UInt64 validatorIndex,
      final PayloadAttestationData data,
      final XmssSignature signature) {
    checkState(isXmssSigned(), "%s takes a BLS signature", getContainerName());
    return new PayloadAttestationMessage(
        this, validatorIndex, data, new SszXmssSignature(signature));
  }

  public boolean isXmssSigned() {
    return getChildSchema(2) instanceof SszXmssSignatureSchema;
  }

  @Override
  public PayloadAttestationMessage createFromBackingNode(final TreeNode node) {
    return new PayloadAttestationMessage(this, node);
  }
}
