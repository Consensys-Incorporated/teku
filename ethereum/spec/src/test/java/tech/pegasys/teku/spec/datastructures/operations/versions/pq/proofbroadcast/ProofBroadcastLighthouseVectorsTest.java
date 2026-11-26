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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitvectorSchema;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * Reproduces, byte for byte, what Lighthouse's own types give for the same inputs. The vectors in
 * {@code lighthouse-vectors.txt} were printed by a small program on kamilsa/lighthouse at
 * 88690e9320 (branch leanvm-proof-broadcast), mainnet preset, from the inputs built here.
 */
class ProofBroadcastLighthouseVectorsTest {
  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final PqAttestationSchemas attestationSchemas =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions())
          .getPqAttestationSchemas();
  private final ProofBroadcastSchemas schemas = attestationSchemas.getProofBroadcastSchemas();

  @ParameterizedTest
  @ValueSource(ints = {1_000, 200_000})
  void reproducesLighthouse(final int proofLength) throws IOException {
    final Map<String, Bytes> expected = vectors(proofLength);
    final Bytes proof = proof(proofLength);

    // The commitment
    final Bytes32 proofChunksRoot = ProofChunks.computeProofChunksRoot(proof);
    assertThat(proofChunksRoot).isEqualTo(expected.get("proof_chunks_root"));

    // The header, its root, which names the aggregate, and what the aggregator signs
    final AggregateHeader header = header(proofChunksRoot);
    assertThat(header.sszSerialize()).isEqualTo(expected.get("header_ssz"));
    assertThat(header.hashTreeRoot()).isEqualTo(expected.get("header_root"));
    assertThat(
            spec.forMilestone(SpecMilestone.PQ)
                .miscHelpers()
                .computeSigningRoot(header, Bytes32.repeat((byte) 0x09)))
        .isEqualTo(expected.get("signing_root"));
    final SignedAggregateHeader signedHeader =
        schemas.getSignedAggregateHeaderSchema().create(header, signature());
    assertThat(signedHeader.sszSerialize()).isEqualTo(expected.get("signed_header_ssz"));

    // The Waggle object id and metadata
    assertThat(schemas.getAggregateIdSchema().of(header).sszSerialize())
        .isEqualTo(expected.get("aggregate_id"));
    final SszBitvectorSchema<SszBitvector> bits =
        schemas.getProofChunkMetadataSchema().getBitsSchema();
    assertThat(
            schemas
                .getProofChunkMetadataSchema()
                .create(bits.ofBits(0, 9, 63), bits.ofBits(8))
                .sszSerialize())
        .isEqualTo(expected.get("metadata"));

    // The chunks with their inclusion proofs, and the pieces that carry them
    final List<ProofChunk> chunks =
        ProofChunks.createProofChunks(schemas.getProofChunkSchema(), proof);
    for (final int index : new int[] {0, 5, 62, 63}) {
      assertThat(chunks.get(index).sszSerialize()).isEqualTo(expected.get("chunk_" + index));
    }
    assertThat(
            schemas
                .getAggregatePieceSchema()
                .create(Optional.of(signedHeader), chunks.get(5))
                .sszSerialize())
        .isEqualTo(expected.get("piece_with_header_ssz"));
    assertThat(
            schemas
                .getAggregatePieceSchema()
                .create(Optional.empty(), chunks.get(63))
                .sszSerialize())
        .isEqualTo(expected.get("piece_without_header_ssz"));
  }

  @ParameterizedTest
  @ValueSource(ints = {1_000, 200_000})
  void readsWhatLighthouseWrites(final int proofLength) throws IOException {
    final Map<String, Bytes> vectors = vectors(proofLength);
    final Bytes32 proofChunksRoot = Bytes32.wrap(vectors.get("proof_chunks_root"));

    final AggregatePiece piece =
        schemas.getAggregatePieceSchema().sszDeserialize(vectors.get("piece_with_header_ssz"));

    final SignedAggregateHeader signedHeader = piece.getSignedHeader().orElseThrow();
    assertThat(signedHeader.getMessage().getProofChunksRoot()).isEqualTo(proofChunksRoot);
    assertThat(signedHeader.getMessage().getAggregatorIndex()).isEqualTo(UInt64.valueOf(7));
    assertThat(signedHeader.getMessage().getAggregate().getAggregationBits().streamAllSetBits())
        .containsExactly(0, 3, 257, 299);
    assertThat(piece.getChunk().getIndex()).isEqualTo(5);
    assertThat(ProofChunks.verifyProofChunkInclusionProof(piece.getChunk(), proofChunksRoot))
        .isTrue();
    final AggregateId id =
        schemas.getAggregateIdSchema().sszDeserialize(vectors.get("aggregate_id"));
    assertThat(id.getSlot()).isEqualTo(UInt64.valueOf(5));
    assertThat(id.getHeaderRoot()).isEqualTo(signedHeader.getMessage().hashTreeRoot());
  }

  private AggregateHeader header(final Bytes32 proofChunksRoot) {
    final AttestationPqSchema attestationSchema = attestationSchemas.getAttestationSchema();
    return schemas
        .getAggregateHeaderSchema()
        .create(
            UInt64.valueOf(7),
            attestationSchema.create(
                attestationSchema.getAggregationBitsSchema().ofBits(300, 0, 3, 257, 299),
                new AttestationData(
                    UInt64.valueOf(5),
                    UInt64.ONE,
                    Bytes32.repeat((byte) 0x11),
                    new Checkpoint(UInt64.ZERO, Bytes32.repeat((byte) 0x22)),
                    new Checkpoint(UInt64.ZERO, Bytes32.repeat((byte) 0x33))),
                attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(1)),
            proofChunksRoot);
  }

  private static Bytes proof(final int length) {
    final byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) (i % 251);
    }
    return Bytes.wrap(bytes);
  }

  private static Bytes signature() {
    final byte[] bytes = new byte[2404];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) (i % 253);
    }
    return Bytes.wrap(bytes);
  }

  /** The block of the vectors file that starts with {@code proof_len=<proofLength>}. */
  private static Map<String, Bytes> vectors(final int proofLength) throws IOException {
    final Map<String, Bytes> vectors = new HashMap<>();
    boolean inBlock = false;
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                ProofBroadcastLighthouseVectorsTest.class.getResourceAsStream(
                    "lighthouse-vectors.txt"),
                StandardCharsets.UTF_8))) {
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        if (line.startsWith("#")) {
          continue;
        }
        final int separator = line.indexOf('=');
        final String name = line.substring(0, separator);
        final String value = line.substring(separator + 1);
        if (name.equals("proof_len")) {
          inBlock = Integer.parseInt(value) == proofLength;
        } else if (inBlock) {
          vectors.put(name, Bytes.fromHexString(value));
        }
      }
    }
    assertThat(vectors).as("vectors for a proof of %s bytes", proofLength).isNotEmpty();
    return vectors;
  }
}
