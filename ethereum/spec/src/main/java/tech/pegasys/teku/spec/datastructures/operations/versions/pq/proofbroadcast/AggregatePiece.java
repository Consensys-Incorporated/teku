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

import java.util.List;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.containers.Container2;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema2;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk.ProofChunkSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader.SignedAggregateHeaderSchema;

/**
 * What travels in a Waggle message's {@code pieces}: one chunk, and the aggregate's signed header
 * when the receiver may not hold it yet. A chunk is of no use without the header, and no other
 * message brings it.
 */
public class AggregatePiece
    extends Container2<AggregatePiece, SszList<SignedAggregateHeader>, ProofChunk> {

  public static class AggregatePieceSchema
      extends ContainerSchema2<AggregatePiece, SszList<SignedAggregateHeader>, ProofChunk> {

    public AggregatePieceSchema(
        final SignedAggregateHeaderSchema signedAggregateHeaderSchema,
        final ProofChunkSchema proofChunkSchema) {
      super(
          "AggregatePiece",
          namedSchema("signed_header", SszListSchema.create(signedAggregateHeaderSchema, 1)),
          namedSchema("chunk", proofChunkSchema));
    }

    @SuppressWarnings("unchecked")
    public AggregatePiece create(
        final Optional<SignedAggregateHeader> signedHeader, final ProofChunk chunk) {
      final SszListSchema<SignedAggregateHeader, SszList<SignedAggregateHeader>> listSchema =
          (SszListSchema<SignedAggregateHeader, SszList<SignedAggregateHeader>>) getFieldSchema0();
      return new AggregatePiece(
          this, listSchema.createFromElements(signedHeader.map(List::of).orElse(List.of())), chunk);
    }

    @Override
    public AggregatePiece createFromBackingNode(final TreeNode node) {
      return new AggregatePiece(this, node);
    }
  }

  private AggregatePiece(final AggregatePieceSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private AggregatePiece(
      final AggregatePieceSchema schema,
      final SszList<SignedAggregateHeader> signedHeader,
      final ProofChunk chunk) {
    super(schema, signedHeader, chunk);
  }

  public Optional<SignedAggregateHeader> getSignedHeader() {
    return getField0().isEmpty() ? Optional.empty() : Optional.of(getField0().get(0));
  }

  public ProofChunk getChunk() {
    return getField1();
  }

  @Override
  public AggregatePieceSchema getSchema() {
    return (AggregatePieceSchema) super.getSchema();
  }
}
