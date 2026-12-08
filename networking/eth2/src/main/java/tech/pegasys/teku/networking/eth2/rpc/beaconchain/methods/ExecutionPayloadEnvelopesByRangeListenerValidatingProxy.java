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

import static tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods.ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException.InvalidResponseType.ENVELOPE_SLOT_NOT_GREATER_THAN_PREVIOUS_ENVELOPE_SLOT;
import static tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods.ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException.InvalidResponseType.ENVELOPE_SLOT_NOT_IN_RANGE;

import java.util.Optional;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.p2p.peer.Peer;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

/**
 * Rejects what no honest peer sends in an ExecutionPayloadEnvelopesByRange response: an envelope
 * for a slot outside the requested range, or one whose slot is not after the previous envelope's. A
 * canonical chain has at most one envelope per slot and responses are in slot order, so this also
 * bounds the response to one envelope per requested slot. Whether an envelope belongs to a block of
 * the requested range is checked by the caller, which knows the blocks.
 */
public class ExecutionPayloadEnvelopesByRangeListenerValidatingProxy
    implements RpcResponseListener<SignedExecutionPayloadEnvelope> {

  private final Peer peer;
  private final RpcResponseListener<SignedExecutionPayloadEnvelope> listener;
  private final UInt64 startSlot;
  // exclusive, so that a request for no slots is an empty range
  private final UInt64 endSlotExclusive;

  private volatile Optional<UInt64> maybeSlotOfLastEnvelope = Optional.empty();

  public ExecutionPayloadEnvelopesByRangeListenerValidatingProxy(
      final Peer peer,
      final RpcResponseListener<SignedExecutionPayloadEnvelope> listener,
      final UInt64 startSlot,
      final UInt64 count) {
    this.peer = peer;
    this.listener = listener;
    this.startSlot = startSlot;
    this.endSlotExclusive = startSlot.plus(count);
  }

  @Override
  public SafeFuture<?> onResponse(final SignedExecutionPayloadEnvelope envelope) {
    return SafeFuture.of(
        () -> {
          final UInt64 envelopeSlot = envelope.getSlot();
          if (!envelopeSlotIsInRange(envelopeSlot)) {
            throw new ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException(
                peer, ENVELOPE_SLOT_NOT_IN_RANGE);
          }

          if (!envelopeSlotGreaterThanPreviousEnvelopeSlot(envelopeSlot)) {
            throw new ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException(
                peer, ENVELOPE_SLOT_NOT_GREATER_THAN_PREVIOUS_ENVELOPE_SLOT);
          }

          maybeSlotOfLastEnvelope = Optional.of(envelopeSlot);
          return listener.onResponse(envelope);
        });
  }

  private boolean envelopeSlotIsInRange(final UInt64 envelopeSlot) {
    return envelopeSlot.isGreaterThanOrEqualTo(startSlot)
        && envelopeSlot.isLessThan(endSlotExclusive);
  }

  private boolean envelopeSlotGreaterThanPreviousEnvelopeSlot(final UInt64 envelopeSlot) {
    return maybeSlotOfLastEnvelope.map(envelopeSlot::isGreaterThan).orElse(true);
  }
}
