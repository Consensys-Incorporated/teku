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

import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

/**
 * The execution payload envelope a peer returned at a slot it has not finalized is for another
 * block than the one it returned at that slot. An honest peer's head can change between serving the
 * envelopes and the blocks, so this does not show that the peer is faulty.
 */
class InconsistentExecutionPayloadException extends RuntimeException {

  InconsistentExecutionPayloadException(
      final SignedBeaconBlock block, final SignedExecutionPayloadEnvelope executionPayload) {
    super(
        String.format(
            "Execution payload envelope at slot %s is for block %s, not for block %s returned at that slot",
            block.getSlot(), executionPayload.getBeaconBlockRoot(), block.getRoot()));
  }
}
