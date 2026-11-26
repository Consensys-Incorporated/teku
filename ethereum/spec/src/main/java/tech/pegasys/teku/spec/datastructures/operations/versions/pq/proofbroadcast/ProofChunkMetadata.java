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

import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container2;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema2;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitvectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;

/**
 * What a node tells a peer about one aggregate: the chunks it holds, all of which it validated, and
 * the chunks it asks the peer to send.
 */
public class ProofChunkMetadata extends Container2<ProofChunkMetadata, SszBitvector, SszBitvector> {

  public static class ProofChunkMetadataSchema
      extends ContainerSchema2<ProofChunkMetadata, SszBitvector, SszBitvector> {

    public static final ProofChunkMetadataSchema INSTANCE = new ProofChunkMetadataSchema();

    private ProofChunkMetadataSchema() {
      super(
          "ProofChunkMetadata",
          namedSchema("have", SszBitvectorSchema.create(ProofChunks.TOTAL_PROOF_CHUNKS)),
          namedSchema("request", SszBitvectorSchema.create(ProofChunks.TOTAL_PROOF_CHUNKS)));
    }

    @SuppressWarnings("unchecked")
    public SszBitvectorSchema<SszBitvector> getBitsSchema() {
      return (SszBitvectorSchema<SszBitvector>) getFieldSchema0();
    }

    public ProofChunkMetadata create(final SszBitvector have, final SszBitvector request) {
      return new ProofChunkMetadata(this, have, request);
    }

    @Override
    public ProofChunkMetadata createFromBackingNode(final TreeNode node) {
      return new ProofChunkMetadata(this, node);
    }
  }

  private ProofChunkMetadata(final ProofChunkMetadataSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private ProofChunkMetadata(
      final ProofChunkMetadataSchema schema, final SszBitvector have, final SszBitvector request) {
    super(schema, have, request);
  }

  public SszBitvector getHave() {
    return getField0();
  }

  public SszBitvector getRequest() {
    return getField1();
  }

  @Override
  public ProofChunkMetadataSchema getSchema() {
    return (ProofChunkMetadataSchema) super.getSchema();
  }
}
