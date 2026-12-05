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

package tech.pegasys.teku.networking.eth2.gossip;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.ByteString;
import io.libp2p.core.PeerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pubsub.pb.Rpc;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurementMetrics;
import tech.pegasys.teku.statetransition.pq.measurement.PqTraffic;

class PqAggregateTrafficListenerTest {

  private static final String TOPIC = "/eth2/12345678/beacon_aggregate_and_proof/ssz_snappy";
  private static final String BLOCK_TOPIC = "/eth2/12345678/beacon_block/ssz_snappy";
  private static final PeerId PEER = PeerId.random();

  private final AtomicLong monoNanos = new AtomicLong(1_000_000_000L);
  private final List<TelemetryEvent> records = new ArrayList<>();
  private final PqAggregateTrafficListener listener = new PqAggregateTrafficListener();

  @BeforeEach
  void setUp() {
    PqTraffic.topicSubscribed(TOPIC);
    PqMeasurement.start(
        new PqMeasurement.Context(
            "pq-devnet",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(12),
            "test",
            Optional.empty(),
            Optional.empty(),
            Optional.empty()),
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return family.equals("pq");
          }

          @Override
          public TimePoint now() {
            return new TimePoint(
                "66666666-6666-4666-8666-666666666666", monoNanos.get(), monoNanos.get());
          }

          @Override
          public void publishContext(final TelemetryEvent context) {}

          @Override
          public void emit(final TelemetryEvent event) {
            records.add(event);
          }

          @Override
          public void close() {}
        },
        new PqMeasurementMetrics(new StubMetricsSystem()));
  }

  @AfterEach
  void tearDown() {
    PqMeasurement.stop();
    PqTraffic.topicUnsubscribed(TOPIC);
  }

  @Test
  void shouldCountEachInboundAndOutboundAggregateCopyOnce() {
    final Rpc.RPC first = rpc(publish(TOPIC, 100), publish(BLOCK_TOPIC, 5000));
    listener.notifyRpcReceived(PEER, first);
    // the router dropping a received RPC (list limits) doesn't count it again
    listener.notifyRpcDropped(PEER, first);
    // a gated peer's RPC is dropped without being received first, and is counted
    listener.notifyRpcDropped(PEER, rpc(publish(TOPIC, 30)));
    listener.notifyRpcSent(PEER, rpc(publish(TOPIC, 100), publish(TOPIC, 100)));

    monoNanos.addAndGet(1_000_000_000L);
    PqTraffic.tick();

    assertThat(records).hasSize(1);
    @SuppressWarnings("unchecked")
    final List<Map<String, Object>> buckets =
        (List<Map<String, Object>>) records.getFirst().data().get("buckets");
    assertThat(buckets.getFirst())
        .containsEntry("rx", Map.of("payload_bytes", 130L, "message_copies", 2L))
        .containsEntry("tx", Map.of("payload_bytes", 200L, "message_copies", 2L));
  }

  @Test
  void shouldRecordALocalAggregatesFirstSendAsItsOriginDispatch() {
    final byte[] payload = {1, 2, 3};
    final PqMeasurement.Publication publication =
        PqMeasurement.publication(
            TOPIC,
            Bytes.fromHexString("0xaaaa"),
            new PqMeasurement.Vote(
                UInt64.ONE, Optional.of(UInt64.ZERO), Bytes32.ZERO, 1, 1, Bytes.of(3)),
            new PqMeasurement.Sizes(10, 3, 4),
            PqMeasurement.handoff(),
            Optional.empty(),
            Optional.of(Bytes.wrap(payload)));
    monoNanos.addAndGet(5);
    // a relayed aggregate isn't this one
    listener.notifyRpcSent(PEER, rpc(publish(TOPIC, 3)));
    monoNanos.addAndGet(5);
    listener.notifyRpcSent(
        PEER,
        rpc(
            Rpc.Message.newBuilder()
                .addTopicIDs(TOPIC)
                // a slice of a larger array, as a parsed message's data can be
                .setData(ByteString.copyFrom(new byte[] {9, 1, 2, 3, 9}).substring(1, 4))
                .build()));
    monoNanos.addAndGet(5);
    publication.returned(Optional.empty());

    final Map<String, ?> data = records.getLast().data();
    assertThat(records.getLast().name()).isEqualTo("pq.aggregate_publication");
    assertThat(data.get("origin_dispatch"))
        .isEqualTo(
            Map.of(
                "process_id",
                "66666666-6666-4666-8666-666666666666",
                "unix_ns",
                "1000000010",
                "mono_ns",
                "1000000010"));
  }

  private static Rpc.RPC rpc(final Rpc.Message... messages) {
    return Rpc.RPC.newBuilder().addAllPublish(List.of(messages)).build();
  }

  private static Rpc.Message publish(final String topic, final int size) {
    return Rpc.Message.newBuilder()
        .addTopicIDs(topic)
        .setData(ByteString.copyFrom(new byte[size]))
        .build();
  }
}
