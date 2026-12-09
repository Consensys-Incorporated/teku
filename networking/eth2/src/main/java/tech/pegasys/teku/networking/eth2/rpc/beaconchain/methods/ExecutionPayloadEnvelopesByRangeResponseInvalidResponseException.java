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

package tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods;

import tech.pegasys.teku.networking.eth2.rpc.core.InvalidResponseException;
import tech.pegasys.teku.networking.p2p.peer.Peer;

public class ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException
    extends InvalidResponseException {

  public ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException(
      final Peer peer, final InvalidResponseType invalidResponseType) {
    super(
        String.format(
            "Received invalid response from peer %s: %s", peer, invalidResponseType.describe()));
  }

  public enum InvalidResponseType {
    ENVELOPE_SLOT_NOT_IN_RANGE("Envelope slot not in requested range"),
    ENVELOPE_SLOT_NOT_GREATER_THAN_PREVIOUS_ENVELOPE_SLOT(
        "Envelope slot not greater than previous envelope slot"),
    ENVELOPE_NOT_FOR_BLOCK_AT_SLOT("Envelope not for the block returned at its slot"),
    ENVELOPE_SLOT_DOES_NOT_MATCH_BLOCK_SLOT("Envelope slot does not match the slot of its block");

    private final String description;

    InvalidResponseType(final String description) {
      this.description = description;
    }

    public String describe() {
      return description;
    }
  }
}
