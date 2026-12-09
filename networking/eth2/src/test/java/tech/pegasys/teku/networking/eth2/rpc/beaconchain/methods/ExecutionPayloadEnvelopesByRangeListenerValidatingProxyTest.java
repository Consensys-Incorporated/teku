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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.Eth2Peer;
import tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods.ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException.InvalidResponseType;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class ExecutionPayloadEnvelopesByRangeListenerValidatingProxyTest {

  private static final UInt64 START_SLOT = UInt64.valueOf(10);
  private static final UInt64 COUNT = UInt64.valueOf(5);

  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalGloas());
  private final Eth2Peer peer = mock(Eth2Peer.class);

  @SuppressWarnings("unchecked")
  private final RpcResponseListener<SignedExecutionPayloadEnvelope> listener =
      mock(RpcResponseListener.class);

  private final ExecutionPayloadEnvelopesByRangeListenerValidatingProxy listenerWrapper =
      new ExecutionPayloadEnvelopesByRangeListenerValidatingProxy(
          peer, listener, START_SLOT, COUNT);

  @BeforeEach
  void setUp() {
    when(listener.onResponse(any())).thenReturn(SafeFuture.completedFuture(null));
  }

  @Test
  void shouldAcceptEnvelopesInRangeWithIncreasingSlots() {
    // slots 11 and 13 have no envelope, which is fine
    final SignedExecutionPayloadEnvelope first = envelopeAtSlot(10);
    final SignedExecutionPayloadEnvelope second = envelopeAtSlot(12);
    final SignedExecutionPayloadEnvelope last = envelopeAtSlot(14);

    assertThat(listenerWrapper.onResponse(first)).isCompleted();
    assertThat(listenerWrapper.onResponse(second)).isCompleted();
    assertThat(listenerWrapper.onResponse(last)).isCompleted();

    verify(listener).onResponse(first);
    verify(listener).onResponse(second);
    verify(listener).onResponse(last);
  }

  @Test
  void shouldRejectEnvelopeBeforeStartSlot() {
    assertRejected(envelopeAtSlot(9), InvalidResponseType.ENVELOPE_SLOT_NOT_IN_RANGE);
  }

  @Test
  void shouldRejectEnvelopeAfterLastSlot() {
    assertRejected(envelopeAtSlot(15), InvalidResponseType.ENVELOPE_SLOT_NOT_IN_RANGE);
  }

  @Test
  void shouldRejectSecondEnvelopeForSameSlot() {
    final SignedExecutionPayloadEnvelope first = envelopeAtSlot(12);
    assertThat(listenerWrapper.onResponse(first)).isCompleted();

    // a different envelope (different beacon block root) claiming the same slot
    assertRejected(
        envelopeAtSlot(12),
        InvalidResponseType.ENVELOPE_SLOT_NOT_GREATER_THAN_PREVIOUS_ENVELOPE_SLOT);
    verify(listener).onResponse(first);
  }

  @Test
  void shouldRejectEnvelopeWithLowerSlotThanPrevious() {
    final SignedExecutionPayloadEnvelope first = envelopeAtSlot(13);
    assertThat(listenerWrapper.onResponse(first)).isCompleted();

    assertRejected(
        envelopeAtSlot(11),
        InvalidResponseType.ENVELOPE_SLOT_NOT_GREATER_THAN_PREVIOUS_ENVELOPE_SLOT);
    verify(listener).onResponse(first);
  }

  @Test
  void shouldRejectAnyEnvelopeWhenNoSlotsWereRequested() {
    final ExecutionPayloadEnvelopesByRangeListenerValidatingProxy emptyRangeListenerWrapper =
        new ExecutionPayloadEnvelopesByRangeListenerValidatingProxy(
            peer, listener, UInt64.ZERO, UInt64.ZERO);
    final SignedExecutionPayloadEnvelope envelope = envelopeAtSlot(0);

    assertThatSafeFuture(emptyRangeListenerWrapper.onResponse(envelope))
        .isCompletedExceptionallyWith(
            ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException.class)
        .hasMessageContaining(InvalidResponseType.ENVELOPE_SLOT_NOT_IN_RANGE.describe());
    verify(listener, never()).onResponse(envelope);
  }

  private void assertRejected(
      final SignedExecutionPayloadEnvelope envelope, final InvalidResponseType expectedType) {
    assertThatSafeFuture(listenerWrapper.onResponse(envelope))
        .isCompletedExceptionallyWith(
            ExecutionPayloadEnvelopesByRangeResponseInvalidResponseException.class)
        .hasMessageContaining(expectedType.describe());
    verify(listener, never()).onResponse(envelope);
  }

  private SignedExecutionPayloadEnvelope envelopeAtSlot(final long slot) {
    return dataStructureUtil.randomSignedExecutionPayloadEnvelope(slot);
  }
}
