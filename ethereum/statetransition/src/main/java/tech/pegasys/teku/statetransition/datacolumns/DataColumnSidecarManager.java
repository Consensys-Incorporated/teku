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

package tech.pegasys.teku.statetransition.datacolumns;

import io.libp2p.core.PeerId;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

public interface DataColumnSidecarManager {

  DataColumnSidecarManager NOOP =
      new DataColumnSidecarManager() {
        @Override
        public SafeFuture<InternalValidationResult> onDataColumnSidecarGossip(
            final DataColumnSidecar sidecar,
            final Optional<UInt64> arrivalTimestamp,
            final Optional<PeerId> sender) {
          return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
        }

        @Override
        public void subscribeToValidDataColumnSidecars(
            final ValidDataColumnSidecarsListener sidecarsListener) {}
      };

  SafeFuture<InternalValidationResult> onDataColumnSidecarGossip(
      DataColumnSidecar sidecar, Optional<UInt64> arrivalTimestamp, Optional<PeerId> sender);

  void subscribeToValidDataColumnSidecars(ValidDataColumnSidecarsListener sidecarsListener);
}
