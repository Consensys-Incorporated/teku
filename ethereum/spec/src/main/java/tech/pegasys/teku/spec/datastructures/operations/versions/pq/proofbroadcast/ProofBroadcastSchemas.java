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

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader.AggregateHeaderSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId.AggregateIdSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece.AggregatePieceSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk.ProofChunkSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunkMetadata.ProofChunkMetadataSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader.SignedAggregateHeaderSchema;

/**
 * The schemas of fast proof broadcast ("Fast leanVM Proof Broadcast", a draft that replaces the
 * {@code beacon_aggregate_and_proof} gossip topic with a Waggle topic). A chunk is limited to
 * {@code MAX_STARK_PROOF_SIZE // TOTAL_PROOF_CHUNKS} bytes.
 */
public class ProofBroadcastSchemas {
  private static final int SSZ_OFFSET_SIZE = 4;

  private final AggregateHeaderSchema aggregateHeaderSchema;
  private final SignedAggregateHeaderSchema signedAggregateHeaderSchema;
  private final ProofChunkSchema proofChunkSchema;
  private final AggregatePieceSchema aggregatePieceSchema;
  private final int maxSignedAggregateHeaderSize;
  private final int maxAggregatePieceSize;

  public ProofBroadcastSchemas(
      final AttestationPqSchema attestationSchema, final SpecConfigPq specConfig) {
    final int maxStarkProofSize = specConfig.getMaxStarkProofSize();
    final int maxProofChunkSize = maxStarkProofSize / ProofChunks.TOTAL_PROOF_CHUNKS;
    this.aggregateHeaderSchema = new AggregateHeaderSchema(attestationSchema);
    this.signedAggregateHeaderSchema = new SignedAggregateHeaderSchema(aggregateHeaderSchema);
    this.proofChunkSchema = new ProofChunkSchema(maxProofChunkSize);
    this.aggregatePieceSchema =
        new AggregatePieceSchema(signedAggregateHeaderSchema, proofChunkSchema);
    // The bound of a SignedAggregateAndProof, less the proof and its offset, plus the root
    this.maxSignedAggregateHeaderSize =
        specConfig.getMaxSignedAggregateAndProofSizePq()
            - (maxStarkProofSize + SSZ_OFFSET_SIZE)
            + Bytes32.SIZE;
    // A chunk is an index, the offset of its bytes, its branch and its bytes; a piece is two
    // offsets, a list whose one header takes an offset too, and the chunk
    final int maxProofChunkLength =
        1
            + SSZ_OFFSET_SIZE
            + ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH * Bytes32.SIZE
            + maxProofChunkSize;
    this.maxAggregatePieceSize =
        2 * SSZ_OFFSET_SIZE + SSZ_OFFSET_SIZE + maxSignedAggregateHeaderSize + maxProofChunkLength;
  }

  public AggregateHeaderSchema getAggregateHeaderSchema() {
    return aggregateHeaderSchema;
  }

  public SignedAggregateHeaderSchema getSignedAggregateHeaderSchema() {
    return signedAggregateHeaderSchema;
  }

  public ProofChunkSchema getProofChunkSchema() {
    return proofChunkSchema;
  }

  public AggregatePieceSchema getAggregatePieceSchema() {
    return aggregatePieceSchema;
  }

  /** {@code MAX_SIGNED_AGGREGATE_HEADER_SIZE}: the longest valid signed header, serialized. */
  public int getMaxSignedAggregateHeaderSize() {
    return maxSignedAggregateHeaderSize;
  }

  /** The length of the largest valid {@link AggregatePiece}, serialized. */
  public int getMaxAggregatePieceSize() {
    return maxAggregatePieceSize;
  }

  public AggregateIdSchema getAggregateIdSchema() {
    return AggregateIdSchema.INSTANCE;
  }

  public ProofChunkMetadataSchema getProofChunkMetadataSchema() {
    return ProofChunkMetadataSchema.INSTANCE;
  }
}
