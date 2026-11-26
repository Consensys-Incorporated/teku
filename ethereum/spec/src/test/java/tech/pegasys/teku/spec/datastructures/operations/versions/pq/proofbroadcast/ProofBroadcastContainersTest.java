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

import java.util.Collections;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitvectorSchema;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** The sizes asserted here are the ones the design note states for the mainnet preset. */
class ProofBroadcastContainersTest {
  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final PqAttestationSchemas attestationSchemas =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions())
          .getPqAttestationSchemas();
  private final ProofBroadcastSchemas schemas = attestationSchemas.getProofBroadcastSchemas();

  @Test
  void aHeaderHoldsTheChunksRootInPlaceOfTheProof() {
    assertThat(schemas.getAggregateHeaderSchema().getFieldNames())
        .containsExactly("aggregator_index", "aggregate", "proof_chunks_root");
    assertThat(schemas.getSignedAggregateHeaderSchema().getFieldNames())
        .containsExactly("message", "signature");

    final SignedAggregateHeader signedHeader = signedHeader(8);

    assertThat(schemas.getSignedAggregateHeaderSchema().sszDeserialize(signedHeader.sszSerialize()))
        .isEqualTo(signedHeader);
    assertThat(signedHeader.getMessage().getAggregatorIndex()).isEqualTo(UInt64.valueOf(7));
    assertThat(signedHeader.getMessage().getProofChunksRoot()).isEqualTo(Bytes32.repeat((byte) 3));
  }

  @Test
  void aSignedHeaderOfAFullCommitteeIs2843Bytes() {
    // 2,048 validators: the 2,404 bytes of the signature and 439 of the header
    assertThat(signedHeader(2_048).sszSerialize().size()).isEqualTo(2_843);
  }

  @Test
  void theHeaderAndPieceBoundsAreTheNotes() {
    assertThat(schemas.getMaxSignedAggregateHeaderSize()).isEqualTo(6_683);
    assertThat(schemas.getMaxAggregatePieceSize()).isEqualTo(23_276);
  }

  @Test
  void anAggregateIdIs48BytesAndNamesTheHeaderByItsRoot() {
    final AggregateHeader header = signedHeader(8).getMessage();

    final AggregateId id = schemas.getAggregateIdSchema().of(header);

    assertThat(id.sszSerialize().size()).isEqualTo(48);
    assertThat(id.getSlot()).isEqualTo(header.getAggregate().getData().getSlot());
    assertThat(id.getAggregatorIndex()).isEqualTo(UInt64.valueOf(7));
    assertThat(id.getHeaderRoot()).isEqualTo(header.hashTreeRoot());
    assertThat(schemas.getAggregateIdSchema().sszDeserialize(id.sszSerialize())).isEqualTo(id);
    // slot, then aggregator index, both little endian, then the root
    assertThat(id.sszSerialize().slice(8, 8)).isEqualTo(Bytes.fromHexString("0x0700000000000000"));
    assertThat(id.sszSerialize().slice(16)).isEqualTo(header.hashTreeRoot());
  }

  @Test
  void metadataIs16BytesWithChunkZeroInTheLowestBitOfEachHalf() {
    final SszBitvectorSchema<SszBitvector> bits =
        schemas.getProofChunkMetadataSchema().getBitsSchema();

    final ProofChunkMetadata metadata =
        schemas.getProofChunkMetadataSchema().create(bits.ofBits(0, 9, 63), bits.ofBits(8));

    assertThat(metadata.sszSerialize())
        .isEqualTo(Bytes.fromHexString("0x01020000000000800001000000000000"));
    assertThat(schemas.getProofChunkMetadataSchema().sszDeserialize(metadata.sszSerialize()))
        .isEqualTo(metadata);
    assertThat(metadata.getHave().streamAllSetBits()).containsExactly(0, 9, 63);
    assertThat(metadata.getRequest().streamAllSetBits()).containsExactly(8);
  }

  @Test
  void aPieceCarriesItsChunkWithOrWithoutTheHeader() {
    final ProofChunk chunk =
        schemas
            .getProofChunkSchema()
            .create(
                5,
                Bytes.of(1, 2, 3),
                Collections.nCopies(ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH, Bytes32.ZERO));
    final SignedAggregateHeader signedHeader = signedHeader(8);

    final AggregatePiece withHeader =
        schemas.getAggregatePieceSchema().create(Optional.of(signedHeader), chunk);
    final AggregatePiece withoutHeader =
        schemas.getAggregatePieceSchema().create(Optional.empty(), chunk);

    assertThat(roundTrip(withHeader).getSignedHeader()).contains(signedHeader);
    assertThat(roundTrip(withHeader).getChunk()).isEqualTo(chunk);
    assertThat(roundTrip(withoutHeader).getSignedHeader()).isEmpty();
    assertThat(roundTrip(withoutHeader).getChunk()).isEqualTo(chunk);
    // Two offsets, then the chunk: an index, the offset of its bytes, its branch and its bytes
    assertThat(withoutHeader.sszSerialize().size()).isEqualTo(8 + 1 + 4 + 6 * 32 + 3);
    // The header adds itself and its offset in the list
    assertThat(withHeader.sszSerialize().size())
        .isEqualTo(withoutHeader.sszSerialize().size() + 4 + signedHeader.sszSerialize().size());
  }

  @Test
  void theLargestPieceIsAsLongAsTheBound() {
    final Bytes largestChunk = Bytes.wrap(new byte[16_384]);
    final ProofChunk chunk =
        schemas
            .getProofChunkSchema()
            .create(
                63,
                largestChunk,
                Collections.nCopies(ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH, Bytes32.ZERO));

    final AggregatePiece piece = schemas.getAggregatePieceSchema().create(Optional.empty(), chunk);

    // The bound, less the largest header and its offset in the list
    assertThat(piece.sszSerialize().size())
        .isEqualTo(
            schemas.getMaxAggregatePieceSize() - 4 - schemas.getMaxSignedAggregateHeaderSize());
  }

  private AggregatePiece roundTrip(final AggregatePiece piece) {
    return schemas.getAggregatePieceSchema().sszDeserialize(piece.sszSerialize());
  }

  private SignedAggregateHeader signedHeader(final int committeeSize) {
    final AttestationPqSchema attestationSchema = attestationSchemas.getAttestationSchema();
    final AttestationPq aggregate =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(committeeSize, 0, 3, 5),
            dataStructureUtil.randomAttestationData(),
            attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(1));
    final AggregateHeader header =
        schemas
            .getAggregateHeaderSchema()
            .create(UInt64.valueOf(7), aggregate, Bytes32.repeat((byte) 3));
    return schemas
        .getSignedAggregateHeaderSchema()
        .create(header, Bytes.wrap(new byte[SszXmssSignatureSchema.XMSS_SIGNATURE_SIZE]));
  }
}
