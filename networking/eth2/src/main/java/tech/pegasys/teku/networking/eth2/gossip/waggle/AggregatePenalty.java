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

import tech.pegasys.teku.networking.p2p.reputation.ReputationAdjustment;

/**
 * Why a peer is penalised on the aggregate topic. The names are Lighthouse's, so that the two
 * clients' logs can be compared.
 *
 * <p>The weight follows Lighthouse's {@code PeerAction}: what it reports as a low tolerance error
 * (the peer sent something no honest peer sends) is a large penalty, what it reports as a mid
 * tolerance error (a peer that lost track of what it sent or holds, which a buggy but honest peer
 * can do) is a small one.
 */
public enum AggregatePenalty {
  MALFORMED_MESSAGE("waggle_malformed_message", ReputationAdjustment.LARGE_PENALTY),
  INELIGIBLE_AGGREGATOR("waggle_ineligible_aggregator", ReputationAdjustment.LARGE_PENALTY),
  CHUNK_INDEX_OUT_OF_BOUNDS("waggle_chunk_index_out_of_bounds", ReputationAdjustment.LARGE_PENALTY),
  DUPLICATE_CHUNK("waggle_duplicate_chunk", ReputationAdjustment.SMALL_PENALTY),
  HEADER_MISMATCH("waggle_header_mismatch", ReputationAdjustment.LARGE_PENALTY),
  INVALID_CHUNK("waggle_invalid_chunk", ReputationAdjustment.LARGE_PENALTY),
  INVALID_HEADER("waggle_invalid_header", ReputationAdjustment.LARGE_PENALTY),
  LOST_CHUNK("waggle_lost_chunk", ReputationAdjustment.SMALL_PENALTY),
  REQUEST_FOR_HELD_CHUNK("waggle_request_for_held_chunk", ReputationAdjustment.SMALL_PENALTY);

  private final String lighthouseName;
  private final ReputationAdjustment reputationAdjustment;

  AggregatePenalty(final String lighthouseName, final ReputationAdjustment reputationAdjustment) {
    this.lighthouseName = lighthouseName;
    this.reputationAdjustment = reputationAdjustment;
  }

  public String getLighthouseName() {
    return lighthouseName;
  }

  public ReputationAdjustment getReputationAdjustment() {
    return reputationAdjustment;
  }

  @Override
  public String toString() {
    return lighthouseName;
  }
}
