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

package tech.pegasys.teku.storage.server;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * The result of checking the stored state diff DAG: the three values of every node, supernode
 * reference counts recounted from the stored payloads, supernode content against its hash, parent
 * pointers, the slot index, the draining marker, a reconstruction of the finalized anchor state,
 * and the stored nodes that nothing retains.
 *
 * @param nodeCount the number of stored nodes, those with metadata
 * @param supernodeCount the number of stored supernodes (their SSZ)
 * @param refCountMismatches supernodes whose stored reference count differs from the number of
 *     stored nodes whose payload references them, including counts without references and
 *     references without a count
 * @param missingSupernodes supernodes referenced by a stored node whose SSZ is not stored
 * @param unreferencedSupernodes supernodes whose SSZ is stored but that no stored node references
 * @param supernodesHashChecked the number of stored supernodes whose content was hashed and
 *     compared with the hash it is stored under; unreferenced supernodes are not checked, since the
 *     field and depth needed to hash them come from a referencing node
 * @param supernodeHashMismatches checked supernodes whose content does not hash to the hash it is
 *     stored under. Reconstruction hashes a supernode from its content, so the anchor
 *     reconstruction also fails when the anchor's state is built from one of these
 * @param nodesWithMissingParent nodes, other than snapshots, whose parent node is not stored
 * @param corruptNodes nodes whose metadata or payload cannot be decoded, with the reason; their
 *     references and parents are not counted. The references such a node still holds are not
 *     recounted, so each count it holds appears in {@link #refCountMismatches} with the stored
 *     count above the recount, and a supernode only it held appears as unreferenced. A node whose
 *     payload is missing is not among them: see {@link NodeValueProblem.Kind#NO_PAYLOAD}
 * @param anchorRoot the root of the finalized checkpoint, empty when the database has none
 * @param anchorChainLength the number of nodes in the anchor's reconstruction chain, 0 when the
 *     chain cannot be loaded
 * @param anchorReconstructionMillis the time the anchor reconstruction took
 * @param anchorReconstructionError why the anchor could not be reconstructed, empty when it was
 *     reconstructed and matched its recorded state root
 * @param unretainedNodes stored nodes, the corrupt ones excepted, outside the reconstruction chains
 *     of the seeds of the retained set: the finalized anchor, the hot roots and, on an archive
 *     database, every root the slot index names. No read serves them. A node that prune or minimal
 *     mode kept below the anchor of a switch to archive, and that no retained chain reaches,
 *     appears here. Empty when the caller defines no retained set. A warning only, not part of
 *     {@link #hasProblems()}. {@link Database#pruneStateDiffs} deletes such nodes
 * @param nodeValueProblems a value of a node missing, stored without the node's metadata, or a
 *     reference list that does not match its node, by root and then kind
 * @param indexProblems entries of the slot index that name no stored node or another slot than
 *     their node's state slot, in slot order
 * @param draining whether the draining marker is set: {@code prune-state-diffs} did not finish
 */
public record StateDiffVerificationReport(
    long nodeCount,
    long supernodeCount,
    List<RefCountMismatch> refCountMismatches,
    List<Bytes32> missingSupernodes,
    List<Bytes32> unreferencedSupernodes,
    long supernodesHashChecked,
    List<Bytes32> supernodeHashMismatches,
    List<Bytes32> nodesWithMissingParent,
    List<CorruptNode> corruptNodes,
    Optional<Bytes32> anchorRoot,
    int anchorChainLength,
    long anchorReconstructionMillis,
    Optional<String> anchorReconstructionError,
    Optional<List<Bytes32>> unretainedNodes,
    List<NodeValueProblem> nodeValueProblems,
    List<IndexProblem> indexProblems,
    boolean draining) {

  public StateDiffVerificationReport(
      final long nodeCount,
      final long supernodeCount,
      final List<RefCountMismatch> refCountMismatches,
      final List<Bytes32> missingSupernodes,
      final List<Bytes32> unreferencedSupernodes,
      final long supernodesHashChecked,
      final List<Bytes32> supernodeHashMismatches,
      final List<Bytes32> nodesWithMissingParent,
      final List<CorruptNode> corruptNodes,
      final Optional<Bytes32> anchorRoot,
      final int anchorChainLength,
      final long anchorReconstructionMillis,
      final Optional<String> anchorReconstructionError,
      final Optional<List<Bytes32>> unretainedNodes,
      final List<NodeValueProblem> nodeValueProblems,
      final List<IndexProblem> indexProblems,
      final boolean draining) {
    this.nodeCount = nodeCount;
    this.supernodeCount = supernodeCount;
    this.refCountMismatches = List.copyOf(refCountMismatches);
    this.missingSupernodes = List.copyOf(missingSupernodes);
    this.unreferencedSupernodes = List.copyOf(unreferencedSupernodes);
    this.supernodesHashChecked = supernodesHashChecked;
    this.supernodeHashMismatches = List.copyOf(supernodeHashMismatches);
    this.nodesWithMissingParent = List.copyOf(nodesWithMissingParent);
    this.corruptNodes = List.copyOf(corruptNodes);
    this.anchorRoot = anchorRoot;
    this.anchorChainLength = anchorChainLength;
    this.anchorReconstructionMillis = anchorReconstructionMillis;
    this.anchorReconstructionError = anchorReconstructionError;
    this.unretainedNodes = unretainedNodes.map(List::copyOf);
    this.nodeValueProblems = List.copyOf(nodeValueProblems);
    this.indexProblems = List.copyOf(indexProblems);
    this.draining = draining;
  }

  /** Whether the anchor state was reconstructed and matched its recorded state root. */
  public boolean anchorReconstructionOk() {
    return anchorReconstructionError.isEmpty();
  }

  /**
   * Whether any check failed. Unretained nodes are a warning and do not count: see {@link
   * #unretainedNodes()}.
   */
  public boolean hasProblems() {
    return !refCountMismatches.isEmpty()
        || !missingSupernodes.isEmpty()
        || !unreferencedSupernodes.isEmpty()
        || !supernodeHashMismatches.isEmpty()
        || !nodesWithMissingParent.isEmpty()
        || !corruptNodes.isEmpty()
        || !nodeValueProblems.isEmpty()
        || !indexProblems.isEmpty()
        || draining
        || !anchorReconstructionOk();
  }

  /**
   * A stored node whose metadata or payload cannot be decoded.
   *
   * @param root the node's block root
   * @param reason why it cannot be decoded
   */
  public record CorruptNode(Bytes32 root, String reason) {}

  /**
   * A supernode whose stored reference count is not the number of stored nodes referencing it.
   *
   * @param referencingNodes the number of stored nodes referencing the supernode
   * @param storedCount the stored count, empty when there is none
   */
  public record RefCountMismatch(
      Bytes32 hash, long referencingNodes, Optional<UInt64> storedCount) {}

  /**
   * A value of a node that is missing, stored without the node, or does not match the node.
   *
   * @param root the block root the value is stored under
   * @param kind what is wrong
   */
  public record NodeValueProblem(Bytes32 root, NodeValueProblem.Kind kind) {

    public enum Kind {
      /**
       * The node's metadata is stored, decodable or not, and its payload is not. The references the
       * node still holds are not recounted, so each count it holds appears in {@link
       * StateDiffVerificationReport#refCountMismatches} with the stored count above the recount,
       * and a supernode only it held appears as unreferenced.
       */
      NO_PAYLOAD,
      /**
       * The node's metadata is stored and its reference list is not; an empty list value counts as
       * stored.
       */
      NO_REFS,
      /**
       * A payload is stored under a root without metadata. Such a leftover is no node: the
       * references it still holds are not recounted, so each count it holds appears in {@link
       * StateDiffVerificationReport#refCountMismatches} with the stored count above the recount,
       * and a supernode only it held appears as unreferenced.
       */
      PAYLOAD_WITHOUT_METADATA,
      /**
       * A reference list is stored under a root without metadata. Such a leftover is no node: the
       * references it still holds are not recounted, so each count it holds appears in {@link
       * StateDiffVerificationReport#refCountMismatches} with the stored count above the recount,
       * and a supernode only it held appears as unreferenced.
       */
      REFS_WITHOUT_METADATA,
      /** The reference list does not match the checksum its decodable metadata records. */
      REFS_CHECKSUM_MISMATCH,
      /** The reference list is not the canonical list of the hashes its decodable payload holds. */
      REFS_DIFFER_FROM_PAYLOAD
    }
  }

  /**
   * An entry of the slot index that does not match the stored nodes.
   *
   * @param slot the entry's key, a state slot
   * @param root the block root the entry names
   * @param kind what is wrong
   */
  public record IndexProblem(UInt64 slot, Bytes32 root, IndexProblem.Kind kind) {

    public enum Kind {
      /** No node's metadata is stored under the root. */
      NO_NODE,
      /** The node's metadata decodes and records another state slot than the entry's key. */
      SLOT_MISMATCH
    }
  }
}
