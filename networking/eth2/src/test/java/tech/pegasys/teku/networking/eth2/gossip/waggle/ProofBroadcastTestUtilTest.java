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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.bits;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.AGGREGATOR;
import static tech.pegasys.teku.networking.eth2.gossip.waggle.TrackerTestNetwork.SLOT;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.networking.eth2.gossip.waggle.FakeWaggleHub.Frame;
import tech.pegasys.teku.networking.eth2.gossip.waggle.ProofBroadcastTestUtil.TestAggregate;
import tech.pegasys.teku.networking.p2p.mock.MockNodeId;
import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;

/** The scenario tests rely on this check to catch what Lighthouse penalises. */
class ProofBroadcastTestUtilTest {
  private final ProofBroadcastTestUtil util =
      new ProofBroadcastTestUtil(TestSpecFactory.createMainnetPq());
  private final TestAggregate aggregate = util.aggregate(SLOT, AGGREGATOR, 6_400, 1);
  private final NodeId from = new MockNodeId(1);
  private final NodeId to = new MockNodeId(2);
  private static final Map<AggregateId, NodeId> NO_PUBLISHER = Map.of();

  @Test
  void framesThatKeepTheObligationsPass() {
    assertThatCode(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER,
                    List.of(
                        chunk(0, Optional.of(util.metadata(bits(0), 0))),
                        metadata(bits(0, 1), bits(2)),
                        chunk(1, Optional.empty())),
                    __ -> true))
        .doesNotThrowAnyException();
  }

  @Test
  void aChunkSentTwiceIsCaught() {
    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER,
                    List.of(chunk(0, true), chunk(3, false), chunk(3, false)),
                    __ -> true))
        .hasMessageContaining("twice");
  }

  @Test
  void aChunkSentTwiceToItsPublisherIsCaught() {
    // The publisher holds the header without being sent it, so nothing sent to it is dropped
    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    Map.of(aggregate.id(), to),
                    List.of(chunk(3, false), chunk(3, false)),
                    __ -> true))
        .hasMessageContaining("twice");
  }

  @Test
  void aChunkSentTwiceToANodeAnUncheckedSenderGaveTheHeaderIsCaught() {
    final NodeId puppet = new MockNodeId(3);
    final Frame headerFromPuppet =
        new Frame(
            puppet,
            to,
            "topic",
            aggregate.id().sszSerialize(),
            Optional.empty(),
            Optional.of(util.piece(aggregate, 0, true)));

    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER,
                    List.of(headerFromPuppet, chunk(3, false), chunk(3, false)),
                    from::equals))
        .hasMessageContaining("twice");
  }

  @Test
  void aChunkDroppedForWantOfTheHeaderMayBeSentAgain() {
    assertThatCode(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER, List.of(chunk(3, false), chunk(3, true)), __ -> true))
        .doesNotThrowAnyException();
  }

  @Test
  void aShrinkingHaveIsCaught() {
    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER,
                    List.of(metadata(bits(0, 1), 0), metadata(bits(1), 0)),
                    __ -> true))
        .hasMessageContaining("shrank");
  }

  @Test
  void aRequestForAChunkSentToThePeerIsCaught() {
    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER,
                    List.of(chunk(4, Optional.empty()), metadata(0, bits(4))),
                    __ -> true))
        .hasMessageContaining("requested");
  }

  @Test
  void aRequestForAnAnnouncedChunkIsCaught() {
    assertThatThrownBy(
            () ->
                util.assertSendersKeptTheirObligations(
                    NO_PUBLISHER, List.of(metadata(bits(4), bits(4))), __ -> true))
        .hasMessageContaining("requested");
  }

  private Frame chunk(final int index, final Optional<Bytes> metadata) {
    return new Frame(
        from,
        to,
        "topic",
        aggregate.id().sszSerialize(),
        metadata,
        Optional.of(util.piece(aggregate, index, false)));
  }

  private Frame chunk(final int index, final boolean withHeader) {
    return new Frame(
        from,
        to,
        "topic",
        aggregate.id().sszSerialize(),
        Optional.empty(),
        Optional.of(util.piece(aggregate, index, withHeader)));
  }

  private Frame metadata(final long have, final long request) {
    return new Frame(
        from,
        to,
        "topic",
        aggregate.id().sszSerialize(),
        Optional.of(util.metadata(have, request)),
        Optional.empty());
  }
}
