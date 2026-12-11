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
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.bit;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackedAggregate.fromSsz;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.PROOF_CHUNK_INCLUSION_PROOF_DEPTH;
import static tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks.TOTAL_PROOF_CHUNKS;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.DecodingException;
import tech.pegasys.teku.networking.eth2.gossip.waggle.FakeWaggleHub.Frame;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregatePiece;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunk;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunkMetadata;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** Aggregates to disseminate, the frames about them, and the checks over a run's frames. */
class ProofBroadcastTestUtil {

  record TestAggregate(
      SignedAggregateHeader signedHeader, Bytes proof, List<ProofChunk> chunks, AggregateId id) {
    ProofChunk chunk(final int index) {
      return chunks.get(index);
    }
  }

  /** A frame as a peer sees it. */
  record Decoded(
      AggregateId id,
      Optional<Long> have,
      Optional<Long> request,
      OptionalInt chunkIndex,
      boolean withHeader) {}

  private final DataStructureUtil dataStructureUtil;
  private final AttestationPqSchema attestationSchema;
  private final ProofBroadcastSchemas schemas;
  private final AggregatePieceCodec codec;

  ProofBroadcastTestUtil(final Spec spec) {
    this.dataStructureUtil = new DataStructureUtil(spec);
    final PqAttestationSchemas attestationSchemas =
        SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions())
            .getPqAttestationSchemas();
    this.attestationSchema = attestationSchemas.getAttestationSchema();
    this.schemas = attestationSchemas.getProofBroadcastSchemas();
    this.codec = new AggregatePieceCodec(schemas);
  }

  ProofBroadcastSchemas getSchemas() {
    return schemas;
  }

  static long bits(final int... indices) {
    long bits = 0;
    for (final int index : indices) {
      bits |= bit(index);
    }
    return bits;
  }

  static long allChunks() {
    return -1L;
  }

  /** An aggregate with a random proof of {@code proofSize} bytes; {@code seed} tells them apart. */
  TestAggregate aggregate(
      final UInt64 slot, final UInt64 aggregatorIndex, final int proofSize, final int seed) {
    final byte[] proof = new byte[proofSize];
    new Random(seed).nextBytes(proof);
    final Bytes proofBytes = Bytes.wrap(proof);
    final SignedAggregateHeader signedHeader =
        header(slot, aggregatorIndex, ProofChunks.computeProofChunksRoot(proofBytes), seed);
    return new TestAggregate(
        signedHeader,
        proofBytes,
        ProofChunks.createProofChunks(schemas.getProofChunkSchema(), proofBytes),
        schemas.getAggregateIdSchema().of(signedHeader.getMessage()));
  }

  /**
   * An aggregate of the attesters at {@code attesters} in committee 0, voting for {@code data}, so
   * that aggregates of the same data can cover one another; as {@link #aggregate} otherwise.
   */
  TestAggregate aggregate(
      final UInt64 aggregatorIndex,
      final int proofSize,
      final int seed,
      final AttestationData data,
      final int... attesters) {
    final byte[] proof = new byte[proofSize];
    new Random(seed).nextBytes(proof);
    final Bytes proofBytes = Bytes.wrap(proof);
    final SignedAggregateHeader signedHeader =
        header(
            aggregatorIndex,
            attestation(data, attesters),
            ProofChunks.computeProofChunksRoot(proofBytes));
    return new TestAggregate(
        signedHeader,
        proofBytes,
        ProofChunks.createProofChunks(schemas.getProofChunkSchema(), proofBytes),
        schemas.getAggregateIdSchema().of(signedHeader.getMessage()));
  }

  AttestationData attestationData(final UInt64 slot) {
    return dataStructureUtil.randomAttestationData(slot);
  }

  /**
   * An aggregate whose aggregator committed to chunks that are not the canonical split of their
   * concatenation: every chunk verifies against the root, and the proof does not reassemble.
   */
  TestAggregate nonCanonicalAggregate(final UInt64 slot, final UInt64 aggregatorIndex) {
    final List<Bytes> pieces = new ArrayList<>();
    pieces.add(Bytes.of(1, 2, 3));
    for (int i = 1; i < TOTAL_PROOF_CHUNKS; i++) {
      pieces.add(Bytes.of(i));
    }
    final Bytes32[][] tree = merkleTree(pieces);
    final List<ProofChunk> chunks = new ArrayList<>();
    for (int i = 0; i < TOTAL_PROOF_CHUNKS; i++) {
      final List<Bytes32> branch = new ArrayList<>();
      for (int depth = 0, index = i; depth < PROOF_CHUNK_INCLUSION_PROOF_DEPTH; depth++) {
        branch.add(tree[depth][index ^ 1]);
        index >>= 1;
      }
      chunks.add(schemas.getProofChunkSchema().create(i, pieces.get(i), branch));
    }
    final SignedAggregateHeader signedHeader =
        header(slot, aggregatorIndex, tree[PROOF_CHUNK_INCLUSION_PROOF_DEPTH][0], 1);
    return new TestAggregate(
        signedHeader,
        Bytes.concatenate(pieces),
        chunks,
        schemas.getAggregateIdSchema().of(signedHeader.getMessage()));
  }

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

  private SignedAggregateHeader header(
      final UInt64 slot,
      final UInt64 aggregatorIndex,
      final Bytes32 proofChunksRoot,
      final int seed) {
    // Aggregates of one slot and aggregator differ in their attesters
    final int attester = 1 + Math.floorMod(seed, 15);
    return header(
        aggregatorIndex,
        attestation(dataStructureUtil.randomAttestationData(slot), 0, attester),
        proofChunksRoot);
  }

  private AttestationPq attestation(final AttestationData data, final int... attesters) {
    return attestationSchema.create(
        attestationSchema.getAggregationBitsSchema().ofBits(16, attesters),
        data,
        attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
  }

  private SignedAggregateHeader header(
      final UInt64 aggregatorIndex, final AttestationPq aggregate, final Bytes32 proofChunksRoot) {
    final AggregateHeader header =
        schemas.getAggregateHeaderSchema().create(aggregatorIndex, aggregate, proofChunksRoot);
    return schemas
        .getSignedAggregateHeaderSchema()
        .create(header, Bytes.wrap(new byte[SszXmssSignatureSchema.XMSS_SIGNATURE_SIZE]));
  }

  /** A chunk whose bytes were altered, so that its inclusion proof no longer verifies. */
  ProofChunk corrupted(final ProofChunk chunk) {
    final byte[] bytes = chunk.getChunk().toArray();
    bytes[0] ^= 1;
    return schemas
        .getProofChunkSchema()
        .create(chunk.getIndex(), Bytes.wrap(bytes), chunk.getChunkInclusionProof());
  }

  ProofChunk withIndex(final ProofChunk chunk, final int index) {
    return schemas
        .getProofChunkSchema()
        .create(index, chunk.getChunk(), chunk.getChunkInclusionProof());
  }

  Bytes piece(final ProofChunk chunk, final Optional<SignedAggregateHeader> signedHeader) {
    return codec.encode(schemas.getAggregatePieceSchema().create(signedHeader, chunk));
  }

  Bytes piece(final TestAggregate aggregate, final int index, final boolean withHeader) {
    return piece(
        aggregate.chunk(index),
        withHeader ? Optional.of(aggregate.signedHeader()) : Optional.empty());
  }

  Bytes metadata(final long have, final long request) {
    final var bitsSchema = schemas.getProofChunkMetadataSchema().getBitsSchema();
    return schemas
        .getProofChunkMetadataSchema()
        .create(
            bitsSchema.wrapBitSet(TOTAL_PROOF_CHUNKS, BitSet.valueOf(new long[] {have})),
            bitsSchema.wrapBitSet(TOTAL_PROOF_CHUNKS, BitSet.valueOf(new long[] {request})))
        .sszSerialize();
  }

  Decoded decode(final Frame frame) {
    final Optional<ProofChunkMetadata> metadata =
        frame.metadata().map(schemas.getProofChunkMetadataSchema()::sszDeserialize);
    final Optional<AggregatePiece> piece =
        frame
            .pieces()
            .map(
                pieces -> {
                  try {
                    return codec.decode(pieces);
                  } catch (final DecodingException e) {
                    throw new AssertionError("A tracker sent a malformed piece", e);
                  }
                });
    return new Decoded(
        schemas.getAggregateIdSchema().sszDeserialize(frame.objectId()),
        metadata.map(m -> fromSsz(m.getHave())),
        metadata.map(m -> fromSsz(m.getRequest())).filter(request -> request != 0),
        piece.map(p -> OptionalInt.of(p.getChunk().getIndex())).orElse(OptionalInt.empty()),
        piece.flatMap(AggregatePiece::getSignedHeader).isPresent());
  }

  private record Direction(NodeId from, NodeId to, AggregateId id) {}

  private record Receiver(NodeId node, AggregateId id) {}

  /**
   * The obligations Lighthouse penalises, over every frame a run carried: no sender sent a peer the
   * same chunk of an aggregate twice, let its announced {@code have} shrink, or requested a chunk
   * it announced or sent to that peer. {@code publishers} names the node that published each
   * aggregate: it holds the header without being sent it. Only the frames of {@code checked}
   * senders are checked, though every frame counts for who holds the header.
   */
  void assertSendersKeptTheirObligations(
      final Map<AggregateId, NodeId> publishers,
      final List<Frame> frames,
      final Predicate<NodeId> checked) {
    final Map<Direction, Long> chunksSent = new HashMap<>();
    final Map<Direction, Long> dropped = new HashMap<>();
    // Who holds the header: who published it, and who was sent it by anyone
    final Set<Receiver> sentHeader = new HashSet<>();
    publishers.forEach((id, publisher) -> sentHeader.add(new Receiver(publisher, id)));
    final Map<Direction, Long> announced = new HashMap<>();
    for (final Frame frame : frames) {
      final Decoded decoded = decode(frame);
      final Receiver receiver = new Receiver(frame.to(), decoded.id());
      if (!checked.test(frame.from())) {
        if (decoded.withHeader()) {
          sentHeader.add(receiver);
        }
        continue;
      }
      final Direction direction = new Direction(frame.from(), frame.to(), decoded.id());
      final long sentBefore = chunksSent.getOrDefault(direction, 0L);
      if (decoded.chunkIndex().isPresent()) {
        final int index = decoded.chunkIndex().getAsInt();
        // A chunk sent without the header to a node that does not hold it was dropped, and
        // nothing of a dropped message counts: it may be sent again
        final long droppedBefore = dropped.getOrDefault(direction, 0L);
        assertThat(sentBefore & ~droppedBefore & bit(index))
            .describedAs("%s sent chunk %s to %s twice", frame.from(), index, frame.to())
            .isZero();
        chunksSent.put(direction, sentBefore | bit(index));
        if (decoded.withHeader()) {
          sentHeader.add(receiver);
        }
        dropped.put(
            direction,
            decoded.withHeader() || sentHeader.contains(receiver)
                ? droppedBefore & ~bit(index)
                : droppedBefore | bit(index));
      }
      if (decoded.have().isPresent()) {
        final long have = decoded.have().get();
        final long before = announced.getOrDefault(direction, 0L);
        assertThat(before & ~have)
            .describedAs("The have %s announced to %s shrank", frame.from(), frame.to())
            .isZero();
        announced.put(direction, have);
        assertThat(decoded.request().orElse(0L) & (have | sentBefore))
            .describedAs(
                "%s requested from %s a chunk it announced or sent", frame.from(), frame.to())
            .isZero();
      }
    }
  }
}
