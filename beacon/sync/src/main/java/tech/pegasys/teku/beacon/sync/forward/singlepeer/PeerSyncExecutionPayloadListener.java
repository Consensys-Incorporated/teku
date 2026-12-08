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

package tech.pegasys.teku.beacon.sync.forward.singlepeer;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

public class PeerSyncExecutionPayloadListener
    implements RpcResponseListener<SignedExecutionPayloadEnvelope> {

  private final Map<UInt64, SignedExecutionPayloadEnvelope> executionPayloadsBySlot =
      new HashMap<>();
  private final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot =
      new HashMap<>();

  // Relies on Eth2Peer.requestExecutionPayloadEnvelopesByRange to keep envelopes outside the
  // requested slots, or out of slot order, from getting here, so that there is at most one envelope
  // per slot. DefaultEth2Peer does so by wrapping this listener in
  // ExecutionPayloadEnvelopesByRangeListenerValidatingProxy, which fails the request so PeerSync
  // disconnects the peer. Other Eth2Peer implementations, such as test fixtures, may not: then a
  // later envelope at the same slot, or for the same block, replaces the earlier one.
  @Override
  public SafeFuture<?> onResponse(final SignedExecutionPayloadEnvelope executionPayload) {
    executionPayloadsBySlot.put(executionPayload.getSlot(), executionPayload);
    executionPayloadsByBlockRoot.put(executionPayload.getBeaconBlockRoot(), executionPayload);
    return SafeFuture.COMPLETE;
  }

  public Optional<SignedExecutionPayloadEnvelope> getReceivedExecutionPayload(final UInt64 slot) {
    return Optional.ofNullable(executionPayloadsBySlot.get(slot));
  }

  public Optional<SignedExecutionPayloadEnvelope> getReceivedExecutionPayloadForBlock(
      final Bytes32 blockRoot) {
    return Optional.ofNullable(executionPayloadsByBlockRoot.get(blockRoot));
  }

  public void clearReceivedExecutionPayloads() {
    executionPayloadsBySlot.clear();
    executionPayloadsByBlockRoot.clear();
  }
}
