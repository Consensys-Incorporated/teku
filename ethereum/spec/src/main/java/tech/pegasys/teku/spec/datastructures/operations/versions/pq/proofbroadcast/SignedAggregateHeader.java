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

package tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.containers.Container2;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema2;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader.AggregateHeaderSchema;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;

/** An {@link AggregateHeader} with its aggregator's XMSS signature. */
public class SignedAggregateHeader
    extends Container2<SignedAggregateHeader, AggregateHeader, SszXmssSignature> {

  public static class SignedAggregateHeaderSchema
      extends ContainerSchema2<SignedAggregateHeader, AggregateHeader, SszXmssSignature> {

    public SignedAggregateHeaderSchema(final AggregateHeaderSchema aggregateHeaderSchema) {
      super(
          "SignedAggregateHeader",
          namedSchema("message", aggregateHeaderSchema),
          namedSchema("signature", SszXmssSignatureSchema.INSTANCE));
    }

    public SignedAggregateHeader create(final AggregateHeader message, final Bytes signature) {
      return new SignedAggregateHeader(this, message, new SszXmssSignature(signature));
    }

    @Override
    public SignedAggregateHeader createFromBackingNode(final TreeNode node) {
      return new SignedAggregateHeader(this, node);
    }
  }

  private SignedAggregateHeader(
      final SignedAggregateHeaderSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private SignedAggregateHeader(
      final SignedAggregateHeaderSchema schema,
      final AggregateHeader message,
      final SszXmssSignature signature) {
    super(schema, message, signature);
  }

  public AggregateHeader getMessage() {
    return getField0();
  }

  public Bytes getSignature() {
    return getField1().getBytes();
  }

  @Override
  public SignedAggregateHeaderSchema getSchema() {
    return (SignedAggregateHeaderSchema) super.getSchema();
  }
}
