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

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.sos.SszLengthBounds;
import tech.pegasys.teku.networking.eth2.gossip.encoding.AircompressorSnappyBlockCompressor;
import tech.pegasys.teku.networking.eth2.gossip.encoding.DecodingException;
import tech.pegasys.teku.networking.eth2.gossip.encoding.SnappyCompressor;
import tech.pegasys.teku.networking.p2p.libp2p.config.LibP2PParamsFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece.AggregatePieceSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;

/**
 * The {@code pieces} field of a Waggle message on the aggregate topic: one {@link AggregatePiece},
 * SSZ serialized and compressed with Snappy block compression, each piece on its own.
 */
public class AggregatePieceCodec {
  // Room for the object id, the metadata and the framing of a Waggle message, beside its pieces
  private static final int WAGGLE_MESSAGE_OVERHEAD = 1024;

  private final SnappyCompressor snappyCompressor = new AircompressorSnappyBlockCompressor();
  private final AggregatePieceSchema schema;
  private final int maxPieceSize;

  public AggregatePieceCodec(final ProofBroadcastSchemas schemas) {
    this.schema = schemas.getAggregatePieceSchema();
    this.maxPieceSize = schemas.getMaxAggregatePieceSize();
  }

  /** The largest Waggle message the topic allows: no node may send, or accept, a longer one. */
  public int getMaxWaggleMessageSize() {
    return LibP2PParamsFactory.maxCompressedLength(maxPieceSize) + WAGGLE_MESSAGE_OVERHEAD;
  }

  public Bytes encode(final AggregatePiece piece) {
    return snappyCompressor.compress(piece.sszSerialize());
  }

  /**
   * Reads a piece. The length the Snappy header declares is checked before anything is
   * decompressed, so a peer cannot make us allocate more than a valid piece needs.
   *
   * @throws DecodingException if the bytes are not a valid piece within the topic's limits
   */
  public AggregatePiece decode(final Bytes pieces) throws DecodingException {
    final Bytes serialized =
        snappyCompressor.uncompress(pieces, SszLengthBounds.ofBytes(0, maxPieceSize), maxPieceSize);
    if (pieces.size() > LibP2PParamsFactory.maxCompressedLength(serialized.size())) {
      throw new DecodingException(
          String.format(
              "%d compressed bytes exceed the longest Snappy encoding of %d bytes",
              pieces.size(), serialized.size()));
    }
    try {
      return schema.sszDeserialize(serialized);
    } catch (final RuntimeException e) {
      throw new DecodingException("Not an AggregatePiece", e);
    }
  }
}
