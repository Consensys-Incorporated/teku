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
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

public class PeerSyncExecutionPayloadListener
    implements RpcResponseListener<SignedExecutionPayloadEnvelope> {

  private final Map<Bytes32, SignedExecutionPayloadEnvelope> executionPayloadsByBlockRoot =
      new HashMap<>();

  // Envelopes outside the requested slots, or out of slot order, never get here: the peer's
  // response is validated by ExecutionPayloadEnvelopesByRangeListenerValidatingProxy, which fails
  // the request so PeerSync disconnects the peer
  @Override
  public SafeFuture<?> onResponse(final SignedExecutionPayloadEnvelope executionPayload) {
    executionPayloadsByBlockRoot.put(executionPayload.getBeaconBlockRoot(), executionPayload);
    return SafeFuture.COMPLETE;
  }

  /**
   * Returns the envelope received for the block with the given root. Envelopes received for any
   * other block, including one at the same slot, are never imported.
   */
  public Optional<SignedExecutionPayloadEnvelope> getReceivedExecutionPayload(
      final Bytes32 blockRoot) {
    return Optional.ofNullable(executionPayloadsByBlockRoot.get(blockRoot));
  }

  public void clearReceivedExecutionPayloads() {
    executionPayloadsByBlockRoot.clear();
  }
}
