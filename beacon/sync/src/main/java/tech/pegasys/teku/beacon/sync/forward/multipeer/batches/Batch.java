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

package tech.pegasys.teku.beacon.sync.forward.multipeer.batches;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.beacon.sync.forward.multipeer.chains.TargetChain;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.SyncSource;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.BlobSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

/** A section of a particular target chain that can be downloaded in parallel. */
public interface Batch {
  UInt64 getFirstSlot();

  UInt64 getLastSlot();

  UInt64 getCount();

  Optional<SignedBeaconBlock> getFirstBlock();

  Optional<SignedBeaconBlock> getLastBlock();

  List<SignedBeaconBlock> getBlocks();

  Map<Bytes32, List<BlobSidecar>> getBlobSidecarsByBlockRoot();

  Map<Bytes32, SignedExecutionPayloadEnvelope> getExecutionPayloadsByBlockRoot();

  /**
   * Keeps the execution payload envelope of the block with the given root, if any, aside because
   * the next block did not build on it. It is neither imported nor served, but can be restored by
   * {@link #restoreExecutionPayload(Bytes32)} if a re-downloaded next block does build on it.
   */
  void dropExecutionPayload(Bytes32 blockRoot);

  /**
   * Restores an execution payload envelope kept aside by {@link #dropExecutionPayload(Bytes32)}.
   *
   * @return whether an envelope for the block is available afterwards
   */
  boolean restoreExecutionPayload(Bytes32 blockRoot);

  Optional<SyncSource> getSource();

  void markComplete();

  boolean isComplete();

  boolean isConfirmed();

  boolean isFirstBlockConfirmed();

  boolean isContested();

  boolean isEmpty();

  boolean isAwaitingBlocks();

  void markFirstBlockConfirmed();

  void markLastBlockConfirmed();

  void markAsContested();

  void discardWithoutPenalty();

  /**
   * Record that this batch was left out of a contested set even though the next batch failed to
   * link to it. Cleared when the batch is reset, because the count is only evidence against the
   * data the batch currently holds.
   */
  void markExonerated();

  int getExonerationCount();

  /**
   * Discard the batch data and report the current sync source for having provided it. Unless the
   * batch is contested, the source is penalized as for any invalid data ({@code LARGE_PENALTY}, a
   * single occurrence of which disconnects and bans the peer), so only call this for failures the
   * peer is responsible for.
   */
  void markAsInvalid();

  void requestMoreBlocks(Runnable callback);

  TargetChain getTargetChain();
}
