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

package tech.pegasys.teku.networking.p2p.rpc;

import java.util.Optional;
import tech.pegasys.teku.infrastructure.async.SafeFuture;

public interface RpcStreamController<TOutgoingHandler extends RpcRequestHandler> {
  RpcStream getRpcStream();

  /**
   * Never completes exceptionally.
   *
   * @return A future completing when nothing more will be read from the stream, because the remote
   *     closed its side or because the stream was closed for any reason. Data already read may
   *     still be being processed at that point.
   */
  SafeFuture<Void> getReadCompleteFuture();

  Optional<TOutgoingHandler> getOutgoingRequestHandler();

  default TOutgoingHandler getRequiredOutgoingRequestHandler() {
    return getOutgoingRequestHandler()
        .orElseThrow(
            () -> new IllegalStateException("Expected outgoing request handler to be set"));
  }
}
