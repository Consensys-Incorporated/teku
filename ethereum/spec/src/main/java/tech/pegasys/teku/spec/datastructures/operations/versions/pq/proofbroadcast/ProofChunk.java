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
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBytes32Vector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBytes32VectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;

/**
 * One chunk of an aggregate's proof with its index and the Merkle branch of its leaf, which lets a
 * node verify and forward the chunk before it holds the whole proof.
 */
public class ProofChunk extends Container3<ProofChunk, SszByte, SszByteList, SszBytes32Vector> {

  public static class ProofChunkSchema
      extends ContainerSchema3<ProofChunk, SszByte, SszByteList, SszBytes32Vector> {

    public ProofChunkSchema(final int maxProofChunkSize) {
      super(
          "ProofChunk",
          namedSchema("index", SszPrimitiveSchemas.UINT8_SCHEMA),
          namedSchema("chunk", SszByteListSchema.create(maxProofChunkSize)),
          namedSchema(
              "chunk_inclusion_proof",
              SszBytes32VectorSchema.create(ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH)));
    }

    @SuppressWarnings("unchecked")
    public ProofChunk create(
        final int index, final Bytes chunk, final List<Bytes32> chunkInclusionProof) {
      return new ProofChunk(
          this,
          SszByte.asUInt8(index),
          ((SszByteListSchema<SszByteList>) getFieldSchema1()).fromBytes(chunk),
          ((SszBytes32VectorSchema<SszBytes32Vector>) getFieldSchema2()).of(chunkInclusionProof));
    }

    @Override
    public ProofChunk createFromBackingNode(final TreeNode node) {
      return new ProofChunk(this, node);
    }
  }

  private ProofChunk(final ProofChunkSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private ProofChunk(
      final ProofChunkSchema schema,
      final SszByte index,
      final SszByteList chunk,
      final SszBytes32Vector chunkInclusionProof) {
    super(schema, index, chunk, chunkInclusionProof);
  }

  /** The chunk's index as an unsigned value, 0 to 255. */
  public int getIndex() {
    return Byte.toUnsignedInt(getField0().get());
  }

  /** The bytes of the chunk, serialized from its tree on every call. */
  public Bytes getChunk() {
    return getField1().getBytes();
  }

  /** The length of {@link #getChunk()}, taken from the size of the list without its bytes. */
  public int getChunkLength() {
    return getField1().size();
  }

  public List<Bytes32> getChunkInclusionProof() {
    return getField2().asListUnboxed();
  }

  @Override
  public ProofChunkSchema getSchema() {
    return (ProofChunkSchema) super.getSchema();
  }
}
