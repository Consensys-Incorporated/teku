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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk.ProofChunkSchema;

/**
 * The chunking of an aggregate's proof under fast proof broadcast, and its commitment: a Merkle
 * tree whose leaves are the SHA-256 hashes of the chunks. Its root is {@code proof_chunks_root},
 * equal to {@code hash_tree_root(Vector[Bytes32, TOTAL_PROOF_CHUNKS])} of those hashes.
 */
public final class ProofChunks {

  public static final int TOTAL_PROOF_CHUNKS = 64;
  public static final int PROOF_CHUNK_INCLUSION_PROOF_DEPTH = 6;

  private ProofChunks() {}

  /**
   * {@code compute_proof_chunks}: {@code TOTAL_PROOF_CHUNKS} contiguous slices of the serialized
   * proof. No padding is added: the last non-empty chunk can be shorter, and trailing chunks can be
   * empty.
   */
  public static List<Bytes> computeProofChunks(final Bytes proof) {
    final int length = proof.size();
    final int chunkSize = (length + TOTAL_PROOF_CHUNKS - 1) / TOTAL_PROOF_CHUNKS;
    final List<Bytes> chunks = new ArrayList<>(TOTAL_PROOF_CHUNKS);
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final int start = Math.min(i * chunkSize, length);
      final int end = Math.min(start + chunkSize, length);
      chunks.add(proof.slice(start, end - start));
    }
    return chunks;
  }

  /** {@code compute_proof_chunks_root}. */
  public static Bytes32 computeProofChunksRoot(final Bytes proof) {
    return merkleTree(computeProofChunks(proof))[PROOF_CHUNK_INCLUSION_PROOF_DEPTH][0];
  }

  /** Every chunk of the proof with its index and the Merkle branch of its leaf. */
  public static List<ProofChunk> createProofChunks(
      final ProofChunkSchema schema, final Bytes proof) {
    final List<Bytes> chunks = computeProofChunks(proof);
    final Bytes32[][] tree = merkleTree(chunks);
    final List<ProofChunk> proofChunks = new ArrayList<>(TOTAL_PROOF_CHUNKS);
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final List<Bytes32> branch = new ArrayList<>(PROOF_CHUNK_INCLUSION_PROOF_DEPTH);
      for (int depth = 0, index = i;
          depth < PROOF_CHUNK_INCLUSION_PROOF_DEPTH;
          depth++, index >>= 1) {
        branch.add(tree[depth][index ^ 1]);
      }
      proofChunks.add(schema.create(i, chunks.get(i), branch));
    }
    return proofChunks;
  }

  /** {@code verify_proof_chunk_inclusion_proof}. An index out of range does not verify. */
  public static boolean verifyProofChunkInclusionProof(
      final ProofChunk proofChunk, final Bytes32 proofChunksRoot) {
    int index = proofChunk.getIndex();
    if (index >= TOTAL_PROOF_CHUNKS) {
      return false;
    }
    final List<Bytes32> branch = proofChunk.getChunkInclusionProof();
    Bytes32 value = Hash.sha256(proofChunk.getChunk());
    for (int depth = 0; depth < PROOF_CHUNK_INCLUSION_PROOF_DEPTH; depth++, index >>= 1) {
      value =
          (index & 1) == 1
              ? Hash.sha256(branch.get(depth), value)
              : Hash.sha256(value, branch.get(depth));
    }
    return value.equals(proofChunksRoot);
  }

  /**
   * Concatenates chunks 0 through {@code TOTAL_PROOF_CHUNKS - 1} into the serialized proof. Empty
   * when the chunks are not the ones {@link #computeProofChunks} gives for that proof, in number or
   * in length: valid inclusion proofs do not rule that out, as a faulty aggregator can commit to
   * any split.
   */
  public static Optional<Bytes> reassembleProof(final List<Bytes> chunks) {
    if (chunks.size() != TOTAL_PROOF_CHUNKS) {
      return Optional.empty();
    }
    final Bytes proof = Bytes.concatenate(chunks);
    final List<Bytes> canonical = computeProofChunks(proof);
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      if (chunks.get(i).size() != canonical.get(i).size()) {
        return Optional.empty();
      }
    }
    return Optional.of(proof);
  }

  /** Level 0 holds the leaves, level {@code PROOF_CHUNK_INCLUSION_PROOF_DEPTH} the root alone. */
  private static Bytes32[][] merkleTree(final List<Bytes> chunks) {
    final Bytes32[][] tree = new Bytes32[PROOF_CHUNK_INCLUSION_PROOF_DEPTH + 1][];
    tree[0] = chunks.stream().map(Hash::sha256).toArray(Bytes32[]::new);
    for (int depth = 1; depth <= PROOF_CHUNK_INCLUSION_PROOF_DEPTH; depth++) {
      final Bytes32[] below = tree[depth - 1];
      tree[depth] = new Bytes32[below.length / 2];
      for (int i = 0; i < tree[depth].length; i++) {
        tree[depth][i] = Hash.sha256(below[2 * i], below[2 * i + 1]);
      }
    }
    return tree;
  }
}
