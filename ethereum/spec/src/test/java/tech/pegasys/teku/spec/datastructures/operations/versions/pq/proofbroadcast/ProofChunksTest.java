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

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBytes32VectorSchema;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk.ProofChunkSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

class ProofChunksTest {
  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final ProofChunkSchema proofChunkSchema =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions())
          .getPqAttestationSchemas()
          .getProofBroadcastSchemas()
          .getProofChunkSchema();

  @Test
  void aProofIsCutIntoEqualChunks() {
    // The design note's example: 200,000 bytes make 64 chunks of 3,125
    final List<Bytes> chunks = ProofChunks.computeProofChunks(proof(200_000));

    assertThat(chunks).hasSize(TOTAL_PROOF_CHUNKS).allMatch(chunk -> chunk.size() == 3_125);
    assertThat(Bytes.concatenate(chunks)).isEqualTo(proof(200_000));
  }

  @Test
  void theLastChunkIsShorterAndNothingIsPadded() {
    final List<Bytes> chunks = ProofChunks.computeProofChunks(proof(1_000));

    // ceil(1000 / 64) = 16: 62 full chunks, one of 8 bytes, one empty
    assertThat(chunks.subList(0, 62)).allMatch(chunk -> chunk.size() == 16);
    assertThat(chunks.get(62).size()).isEqualTo(8);
    assertThat(chunks.get(63).size()).isZero();
    assertThat(Bytes.concatenate(chunks)).isEqualTo(proof(1_000));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 3, 1_000, 200_000})
  void theLengthOfAChunkIsThatOfItsBytes(final int proofSize) {
    final List<ProofChunk> chunks =
        ProofChunks.createProofChunks(proofChunkSchema, proof(proofSize));

    // Also of the shorter last chunk and of the empty ones
    assertThat(chunks)
        .allSatisfy(chunk -> assertThat(chunk.getChunkLength()).isEqualTo(chunk.getChunk().size()));
    assertThat(chunks.stream().mapToInt(ProofChunk::getChunkLength).sum()).isEqualTo(proofSize);
  }

  @Test
  void theLengthOfADeserializedChunkIsThatOfItsBytes() {
    // ceil(1000 / 64) = 16: 62 full chunks, one of 8 bytes, one empty
    final List<ProofChunk> chunks =
        ProofChunks.createProofChunks(proofChunkSchema, proof(1_000)).stream()
            .map(chunk -> proofChunkSchema.sszDeserialize(chunk.sszSerialize()))
            .toList();

    assertThat(chunks.subList(0, 62)).allMatch(chunk -> chunk.getChunkLength() == 16);
    assertThat(chunks.get(62).getChunkLength()).isEqualTo(8);
    assertThat(chunks.get(63).getChunkLength()).isZero();
  }

  @Test
  void aProofShorterThanTheChunkCountLeavesTrailingChunksEmpty() {
    final List<Bytes> chunks = ProofChunks.computeProofChunks(proof(3));

    assertThat(chunks).hasSize(TOTAL_PROOF_CHUNKS);
    assertThat(chunks.subList(0, 3)).allMatch(chunk -> chunk.size() == 1);
    assertThat(chunks.subList(3, TOTAL_PROOF_CHUNKS)).allMatch(Bytes::isEmpty);
  }

  @Test
  void anEmptyProofHasOnlyEmptyChunks() {
    assertThat(ProofChunks.computeProofChunks(Bytes.EMPTY))
        .hasSize(TOTAL_PROOF_CHUNKS)
        .allMatch(Bytes::isEmpty);
  }

  @Test
  void theLargestProofFillsEveryChunkToItsLimit() {
    final List<Bytes> chunks = ProofChunks.computeProofChunks(Bytes.wrap(new byte[1_048_576]));

    assertThat(chunks).allMatch(chunk -> chunk.size() == 16_384);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 3, 63, 64, 65, 1_000, 200_000})
  void theRootIsTheHashTreeRootOfTheChunkHashes(final int proofLength) {
    final Bytes proof = proof(proofLength);
    final List<Bytes32> leaves =
        ProofChunks.computeProofChunks(proof).stream().map(Hash::sha256).toList();

    assertThat(ProofChunks.computeProofChunksRoot(proof))
        .isEqualTo(SszBytes32VectorSchema.create(TOTAL_PROOF_CHUNKS).of(leaves).hashTreeRoot());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 3, 63, 64, 65, 1_000, 200_000})
  void everyChunkVerifiesAgainstTheRootAndTheProofReassembles(final int proofLength) {
    final Bytes proof = proof(proofLength);
    final Bytes32 root = ProofChunks.computeProofChunksRoot(proof);

    final List<ProofChunk> proofChunks = ProofChunks.createProofChunks(proofChunkSchema, proof);

    assertThat(proofChunks).hasSize(TOTAL_PROOF_CHUNKS);
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final ProofChunk proofChunk = proofChunks.get(i);
      assertThat(proofChunk.getIndex()).isEqualTo(i);
      assertThat(ProofChunks.verifyProofChunkInclusionProof(proofChunk, root)).isTrue();
      assertThat(proofChunkSchema.sszDeserialize(proofChunk.sszSerialize())).isEqualTo(proofChunk);
    }
    assertThat(ProofChunks.reassembleProof(proofChunks.stream().map(ProofChunk::getChunk).toList()))
        .contains(proof);
  }

  @Test
  void aChunkDoesNotVerifyAtAnotherIndexOrWithOtherBytesOrAgainstAnotherRoot() {
    final Bytes proof = proof(1_000);
    final Bytes32 root = ProofChunks.computeProofChunksRoot(proof);
    final ProofChunk chunk = ProofChunks.createProofChunks(proofChunkSchema, proof).get(5);

    final ProofChunk atAnotherIndex =
        proofChunkSchema.create(6, chunk.getChunk(), chunk.getChunkInclusionProof());
    final ProofChunk withOtherBytes =
        proofChunkSchema.create(5, chunk.getChunk().not(), chunk.getChunkInclusionProof());

    assertThat(ProofChunks.verifyProofChunkInclusionProof(chunk, root)).isTrue();
    assertThat(ProofChunks.verifyProofChunkInclusionProof(atAnotherIndex, root)).isFalse();
    assertThat(ProofChunks.verifyProofChunkInclusionProof(withOtherBytes, root)).isFalse();
    assertThat(ProofChunks.verifyProofChunkInclusionProof(chunk, root.not())).isFalse();
  }

  @Test
  void anIndexBeyondTheChunkCountDoesNotVerify() {
    final Bytes proof = proof(1_000);
    final ProofChunk chunk = ProofChunks.createProofChunks(proofChunkSchema, proof).get(0);

    // 64 and 0 walk the same branch, as only the low six bits of the index are used
    final ProofChunk outOfRange =
        proofChunkSchema.create(64, chunk.getChunk(), chunk.getChunkInclusionProof());

    assertThat(outOfRange.getIndex()).isEqualTo(64);
    assertThat(
            ProofChunks.verifyProofChunkInclusionProof(
                outOfRange, ProofChunks.computeProofChunksRoot(proof)))
        .isFalse();
  }

  @Test
  void theIndexIsReadAsAnUnsignedByte() {
    final ProofChunk chunk = proofChunkSchema.create(200, Bytes.EMPTY, emptyBranch());

    assertThat(proofChunkSchema.sszDeserialize(chunk.sszSerialize()).getIndex()).isEqualTo(200);
  }

  @Test
  void chunksOfANonCanonicalSplitDoNotReassemble() {
    // The same 1,000 bytes, split as 15 bytes then 17 where the canonical split has 16 and 16.
    // A faulty aggregator can commit to such a split, and every chunk of it then verifies.
    final List<Bytes> chunks = new ArrayList<>(ProofChunks.computeProofChunks(proof(1_000)));
    final Bytes firstTwo = Bytes.concatenate(chunks.get(0), chunks.get(1));
    chunks.set(0, firstTwo.slice(0, 15));
    chunks.set(1, firstTwo.slice(15));

    assertThat(Bytes.concatenate(chunks)).isEqualTo(proof(1_000));
    assertThat(ProofChunks.reassembleProof(chunks)).isEmpty();
  }

  @Test
  void aWrongNumberOfChunksDoesNotReassemble() {
    final List<Bytes> chunks = ProofChunks.computeProofChunks(proof(1_000));

    assertThat(ProofChunks.reassembleProof(chunks.subList(0, TOTAL_PROOF_CHUNKS - 1))).isEmpty();
  }

  private static Bytes proof(final int length) {
    final byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) (i * 31 + 7);
    }
    return Bytes.wrap(bytes);
  }

  private static List<Bytes32> emptyBranch() {
    return Collections.nCopies(ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH, Bytes32.ZERO);
  }
}
