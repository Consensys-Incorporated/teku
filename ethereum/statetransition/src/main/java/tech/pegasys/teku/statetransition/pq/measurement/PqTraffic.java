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

package tech.pegasys.teku.statetransition.pq.measurement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement.Session;

/**
 * The PQ aggregate topic traffic of eth.telemetry/0.5, {@code pq.aggregate_traffic}: for each
 * aggregate topic and each second, the compressed payload copies received and sent in ten 100 ms
 * buckets.
 *
 * <p>Copies are counted at jvm-libp2p's gossip router events: every publish entry of an inbound RPC
 * when it reaches the router, duplicates and RPCs from gated peers included, and every publish
 * entry of an outbound RPC as it leaves the peer's queue for writing. Windows follow from one
 * monotonic origin per process, and are emitted once closed: on the next copy, or the next slot.
 */
public final class PqTraffic {

  static final String AGGREGATE_TRAFFIC = "pq.aggregate_traffic";

  static final long BUCKET_NANOS = 100_000_000L;
  static final int BUCKETS = 10;
  static final long WINDOW_NANOS = BUCKET_NANOS * BUCKETS;

  /** The most closed windows emitted at once; older ones are skipped, unknown, and counted. */
  static final int MAX_CATCH_UP_WINDOWS = 64;

  static final String RX_CODE_LOCATION =
      "jvm-libp2p 1.4 GossipRouterEventListener.notifyRpcReceived, and notifyRpcDropped for an"
          + " RPC not received first (a gated peer), on the gossip event thread: each publish entry"
          + " of an inbound RPC decoded from its stream, before the seen cache, validation or the"
          + " subscription filter. Frames rejected before decoding (size and count limits) aren't"
          + " seen.";

  static final String TX_CODE_LOCATION =
      "jvm-libp2p 1.4 GossipRouterEventListener.notifyRpcSent, on the gossip event thread: each"
          + " publish entry of an outbound RPC batch as it leaves the peer's RPC parts queue for"
          + " the stream write, after the router queued it for that peer. Copies still queued when"
          + " a peer disconnects aren't counted, and a copy is timed when its batch is taken, not"
          + " when it was queued.";

  /** The aggregate topics this node is subscribed to, measured or not. */
  private static final Set<String> TOPICS = ConcurrentHashMap.newKeySet();

  private PqTraffic() {}

  /** This node subscribed to the aggregate topic {@code topic}. */
  public static void topicSubscribed(final String topic) {
    if (TOPICS.add(topic)) {
      final Session session = PqMeasurement.currentSession();
      if (session != null) {
        session.traffic().addTopic(session, topic, session.now().monoNanos());
      }
    }
  }

  /** This node left the aggregate topic {@code topic}. Its unfinished window is unknown. */
  public static void topicUnsubscribed(final String topic) {
    if (TOPICS.remove(topic)) {
      final Session session = PqMeasurement.currentSession();
      if (session != null) {
        session.traffic().removeTopic(session, topic);
      }
    }
  }

  /** Whether copies on {@code topic} are counted now. */
  public static boolean isMeasured(final String topic) {
    return PqMeasurement.currentSession() != null && TOPICS.contains(topic);
  }

  /** A payload copy of {@code payloadBytes} on {@code topic} was received. */
  public static void received(final String topic, final int payloadBytes) {
    observe(topic, true, payloadBytes);
  }

  /** A payload copy of {@code payloadBytes} on {@code topic} was handed for sending to a peer. */
  public static void sent(final String topic, final int payloadBytes) {
    observe(topic, false, payloadBytes);
  }

  /** Emits the windows closed since the last copy, so idle seconds are recorded too. */
  public static void tick() {
    final Session session = PqMeasurement.currentSession();
    if (session != null) {
      session.traffic().advance(session, session.now().monoNanos());
    }
  }

  private static void observe(final String topic, final boolean rx, final int payloadBytes) {
    final Session session = PqMeasurement.currentSession();
    if (session != null && TOPICS.contains(topic)) {
      session.traffic().observe(session, topic, rx, payloadBytes, session.now().monoNanos());
    }
  }

  /** The topics subscribed before measuring started, in a stable order. */
  static Set<String> subscribedTopics() {
    return new TreeSet<>(TOPICS);
  }

  /** Forgets the subscribed topics; for tests. */
  static void clearTopics() {
    TOPICS.clear();
  }

  /** One topic's counts in the current window. */
  private static final class TopicWindow {
    // rx bytes, rx copies, tx bytes, tx copies, for each bucket
    private final long[] counts = new long[BUCKETS * 4];
    // buckets starting before this monotonic time weren't fully observed
    private final long observedFromNanos;

    private TopicWindow(final long observedFromNanos) {
      this.observedFromNanos = observedFromNanos;
    }
  }

  /** The traffic windows of one measurement session. Callers come from several threads. */
  static final class Windows {
    private final PqMeasurementMetrics metrics;
    private final long anchorUnixNanos;
    private final long anchorMonoNanos;
    private long windowStartNanos;
    private final Map<String, TopicWindow> topics = new LinkedHashMap<>();

    Windows(final PqMeasurementMetrics metrics, final TimePoint anchor, final Set<String> topics) {
      this.metrics = metrics;
      this.anchorUnixNanos = anchor.unixNanos();
      this.anchorMonoNanos = anchor.monoNanos();
      this.windowStartNanos = anchor.monoNanos();
      topics.forEach(topic -> this.topics.put(topic, new TopicWindow(anchor.monoNanos())));
    }

    /**
     * Adds a topic from now. Windows closed before it are closed first, so they aren't recorded for
     * it, and only its first window's buckets before now are unobserved.
     */
    void addTopic(final Session session, final String topic, final long nowMonoNanos) {
      final List<TelemetryEvent> closed;
      synchronized (this) {
        closed = closeWindows(session, nowMonoNanos);
        topics.putIfAbsent(topic, new TopicWindow(nowMonoNanos));
      }
      closed.forEach(session::emit);
    }

    void removeTopic(final Session session, final String topic) {
      final List<TelemetryEvent> closed;
      synchronized (this) {
        closed = closeWindows(session, session.now().monoNanos());
        topics.remove(topic);
      }
      closed.forEach(session::emit);
    }

    void observe(
        final Session session,
        final String topic,
        final boolean rx,
        final int payloadBytes,
        final long nowMonoNanos) {
      final List<TelemetryEvent> closed;
      synchronized (this) {
        closed = closeWindows(session, nowMonoNanos);
        final TopicWindow window = topics.get(topic);
        if (window != null) {
          final int bucket = (int) ((nowMonoNanos - windowStartNanos) / BUCKET_NANOS);
          final int offset = bucket * 4 + (rx ? 0 : 2);
          window.counts[offset] += payloadBytes;
          window.counts[offset + 1]++;
        }
      }
      closed.forEach(session::emit);
    }

    void advance(final Session session, final long nowMonoNanos) {
      final List<TelemetryEvent> closed;
      synchronized (this) {
        closed = closeWindows(session, nowMonoNanos);
      }
      closed.forEach(session::emit);
    }

    /**
     * Closes the windows ending by {@code nowMonoNanos}, giving their records. Only the current
     * window can have copies: windows after it, up to now, saw none.
     */
    private List<TelemetryEvent> closeWindows(final Session session, final long nowMonoNanos) {
      final List<TelemetryEvent> records = new ArrayList<>();
      final long closedWindows = (nowMonoNanos - windowStartNanos) / WINDOW_NANOS;
      if (closedWindows <= 0) {
        return records;
      }
      // the current window, with its copies
      records.addAll(windowRecords(session));
      resetWindows();
      windowStartNanos += WINDOW_NANOS;
      // then the idle windows after it, the latest of them if there are too many
      long idleWindows = closedWindows - 1;
      if (idleWindows > MAX_CATCH_UP_WINDOWS) {
        final long skipped = idleWindows - MAX_CATCH_UP_WINDOWS;
        for (long i = 0; i < skipped * topics.size(); i++) {
          metrics.summaryEvicted(AGGREGATE_TRAFFIC);
        }
        windowStartNanos += skipped * WINDOW_NANOS;
        idleWindows = MAX_CATCH_UP_WINDOWS;
      }
      for (long i = 0; i < idleWindows; i++) {
        records.addAll(windowRecords(session));
        windowStartNanos += WINDOW_NANOS;
      }
      return records;
    }

    private void resetWindows() {
      topics.replaceAll((topic, window) -> new TopicWindow(window.observedFromNanos));
    }

    /** The current window's record for each topic. */
    private List<TelemetryEvent> windowRecords(final Session session) {
      final List<TelemetryEvent> records = new ArrayList<>();
      final long windowEndNanos = windowStartNanos + WINDOW_NANOS;
      topics.forEach(
          (topic, window) -> {
            final Map<String, Object> data = new LinkedHashMap<>();
            data.put("topic", topic);
            data.put("window_start", session.point(unixAt(windowStartNanos), windowStartNanos));
            data.put("bucket_ns", Long.toString(BUCKET_NANOS));
            data.put("rx_scope", scope(RX_CODE_LOCATION, "all_received_copies"));
            data.put("tx_scope", scope(TX_CODE_LOCATION, "per_recipient"));
            final List<Map<String, Object>> buckets = new ArrayList<>();
            for (int bucket = 0; bucket < BUCKETS; bucket++) {
              final boolean observed =
                  windowStartNanos + bucket * BUCKET_NANOS >= window.observedFromNanos;
              final Map<String, Object> counts = new LinkedHashMap<>();
              counts.put("rx", counts(window, bucket, 0, observed));
              counts.put("tx", counts(window, bucket, 2, observed));
              buckets.add(counts);
            }
            data.put("buckets", buckets);
            records.add(
                new TelemetryEvent(
                    AGGREGATE_TRAFFIC, unixAt(windowEndNanos), data, Optional.empty()));
          });
      return records;
    }

    /** The UTC label of a monotonic window boundary, from the session's one anchor. */
    private long unixAt(final long monoNanos) {
      return anchorUnixNanos + (monoNanos - anchorMonoNanos);
    }

    private static Map<String, Object> counts(
        final TopicWindow window, final int bucket, final int offset, final boolean observed) {
      final Map<String, Object> counts = new LinkedHashMap<>();
      if (!observed) {
        counts.put("missing", "not_observed");
        return counts;
      }
      counts.put("payload_bytes", window.counts[bucket * 4 + offset]);
      counts.put("message_copies", window.counts[bucket * 4 + offset + 1]);
      return counts;
    }

    private static Map<String, Object> scope(final String codeLocation, final String copyBasis) {
      final Map<String, Object> scope = new LinkedHashMap<>();
      scope.put("code_location", codeLocation);
      scope.put("payload_encoding", "compressed");
      scope.put("copy_basis", copyBasis);
      return scope;
    }
  }
}
