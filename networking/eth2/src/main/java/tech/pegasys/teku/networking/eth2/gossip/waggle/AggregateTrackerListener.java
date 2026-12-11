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

import tech.pegasys.teku.networking.p2p.peer.NodeId;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateId;

/**
 * What an {@link AggregateTracker} reports for metrics and logs. The aggregate events are the ones
 * Lighthouse logs as {@code PQ aggregate event}, so that a devnet run can compare the two. Called
 * on the tracker's event thread: must not block.
 */
public interface AggregateTrackerListener {
  AggregateTrackerListener NOOP = new AggregateTrackerListener() {};

  /** An aggregate of a local aggregator started to be disseminated. */
  default void onPublished(final AggregateId id) {}

  /** A peer sent the first chunk of an aggregate, with its header, which is now checked. */
  default void onFirstPiece(final AggregateId id, final NodeId peer) {}

  /** Every chunk of an aggregate is in; {@code peer} sent the last one. */
  default void onReceived(final AggregateId id, final NodeId peer) {}

  /** The complete aggregate was checked: {@code valid}, {@code invalid} or {@code ignored}. */
  default void onVerified(final AggregateId id, final String outcome) {}

  /** A frame with a chunk was written to a peer's stream. */
  default void onChunkSent() {}

  default void onChunkReceived() {}

  /**
   * A frame of a peer was dropped unhandled, as too many waited for the event thread. Unlike the
   * others, called on the thread that delivered the frame.
   */
  default void onFrameShed() {}

  /**
   * A chunk was put in a request frame handed to the network; {@code retry} if its previous request
   * timed out, also if the frame is then refused, see {@link #onChunkRequestsRefused}. Unlike
   * Lighthouse, a chunk whose request was forgotten, as its peer left the topic or answered without
   * the header, is not a retry when requested again.
   */
  default void onChunkRequested(final boolean retry) {}

  /**
   * The network refused a request frame for {@code chunks} chunks, each reported by {@link
   * #onChunkRequested} before. Lighthouse does not count the chunks of a request it could not
   * queue.
   */
  default void onChunkRequestsRefused(final int chunks) {}

  /**
   * A valid aggregate that covers the aggregate came to be known once we held its header, as
   * another aggregate of the slot was accepted or published; its chunks are no longer requested.
   * Lighthouse counts these, see {@link #onSupersededAtHeader}.
   */
  default void onSuperseded(final AggregateId id) {}

  /**
   * A valid aggregate that covers the aggregate was known as its header came to be held; its chunks
   * are never requested. Lighthouse does not count these.
   */
  default void onSupersededAtHeader(final AggregateId id) {}

  /**
   * The aggregate left the tracking window while we held its header and lacked chunks of it, and it
   * was not superseded either way, as Lighthouse counts them.
   */
  default void onIncomplete(final AggregateId id) {}
}
