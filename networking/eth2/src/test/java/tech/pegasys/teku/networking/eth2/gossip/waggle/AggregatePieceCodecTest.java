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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.networking.eth2.gossip.encoding.AircompressorSnappyBlockCompressor;
import tech.pegasys.teku.networking.eth2.gossip.encoding.DecodingException;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

class AggregatePieceCodecTest {
  private final Spec spec = TestSpecFactory.createMainnetPq();
  private final ProofBroadcastSchemas schemas =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions())
          .getPqAttestationSchemas()
          .getProofBroadcastSchemas();
  private final AggregatePieceCodec codec = new AggregatePieceCodec(schemas);

  @Test
  void theMessageLimitIsLighthousesOnMainnet() {
    // max_compressed_len(23,276) + 1,024
    assertThat(codec.getMaxWaggleMessageSize()).isEqualTo(28_211);
  }

  @ParameterizedTest
  @ValueSource(strings = {"with_header", "without_header"})
  void readsWhatLighthouseCompressed(final String name) throws Exception {
    final Map<String, Bytes> vectors = lighthouseVectors();
    final Bytes serialized = vectors.get("piece_" + name + "_ssz");

    final AggregatePiece piece = codec.decode(vectors.get("piece_" + name + "_snappy"));

    assertThat(piece.sszSerialize()).isEqualTo(serialized);
    assertThat(piece.getSignedHeader().isPresent()).isEqualTo(name.equals("with_header"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"with_header", "without_header"})
  void whatWeCompressReadsBack(final String name) throws Exception {
    final AggregatePiece piece =
        schemas
            .getAggregatePieceSchema()
            .sszDeserialize(lighthouseVectors().get("piece_" + name + "_ssz"));

    assertThat(codec.decode(codec.encode(piece))).isEqualTo(piece);
  }

  @Test
  void theLargestPieceFitsTheMessageLimit() throws Exception {
    // Bytes that do not compress, so that the encoding is as long as it gets
    final byte[] incompressible = new byte[16_384];
    new Random(1).nextBytes(incompressible);
    final AggregatePiece piece =
        schemas
            .getAggregatePieceSchema()
            .create(
                Optional.empty(),
                schemas
                    .getProofChunkSchema()
                    .create(
                        63,
                        Bytes.wrap(incompressible),
                        Collections.nCopies(
                            ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH, Bytes32.ZERO)));

    final Bytes encoded = codec.encode(piece);

    assertThat(encoded.size()).isLessThan(codec.getMaxWaggleMessageSize() - 1024);
    assertThat(codec.decode(encoded)).isEqualTo(piece);
  }

  @Test
  void aDeclaredLengthOverTheLargestPieceIsRefusedBeforeDecompressing() {
    // One byte more than the largest piece, all zero: a few bytes once compressed
    final Bytes tooLong =
        new AircompressorSnappyBlockCompressor()
            .compress(Bytes.wrap(new byte[schemas.getMaxAggregatePieceSize() + 1]));

    assertThatThrownBy(() -> codec.decode(tooLong))
        .isInstanceOf(DecodingException.class)
        .hasMessageContaining("exceeds max length");
  }

  @Test
  void bytesThatAreNotSnappyAreRefused() {
    assertThatThrownBy(() -> codec.decode(Bytes.fromHexString("0xffffffffffffffffffff")))
        .isInstanceOf(DecodingException.class);
  }

  @Test
  void snappyOfSomethingThatIsNotAPieceIsRefused() {
    final Bytes notAPiece = new AircompressorSnappyBlockCompressor().compress(Bytes.of(1, 2, 3));

    assertThatThrownBy(() -> codec.decode(notAPiece)).isInstanceOf(DecodingException.class);
  }

  @Test
  void moreCompressedBytesThanSnappyCanMakeOfThePieceAreRefused() throws Exception {
    // A valid piece followed by junk the decompressor does not need
    final AggregatePiece piece =
        schemas
            .getAggregatePieceSchema()
            .sszDeserialize(lighthouseVectors().get("piece_without_header_ssz"));
    final Bytes encoded = codec.encode(piece);
    final Bytes padded = Bytes.concatenate(encoded, Bytes.wrap(new byte[encoded.size() + 64]));

    assertThatThrownBy(() -> codec.decode(padded)).isInstanceOf(DecodingException.class);
  }

  private static Map<String, Bytes> lighthouseVectors() throws IOException {
    final Map<String, Bytes> vectors = new HashMap<>();
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                AggregatePieceCodecTest.class.getResourceAsStream("lighthouse-piece-vectors.txt"),
                StandardCharsets.UTF_8))) {
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        if (!line.startsWith("#")) {
          final int separator = line.indexOf('=');
          vectors.put(
              line.substring(0, separator), Bytes.fromHexString(line.substring(separator + 1)));
        }
      }
    }
    return vectors;
  }
}
