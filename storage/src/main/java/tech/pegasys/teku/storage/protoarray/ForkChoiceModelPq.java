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

package tech.pegasys.teku.storage.protoarray;

import tech.pegasys.teku.spec.config.SpecConfigPq;

/**
 * PQ's fork-choice tree: Gloas's, with {@code PTC_SIZE_IZAR} votes per block.
 *
 * <ul>
 *   <li>The timeliness and data-availability thresholds are half of the vote list
 *       (payload_timeliness, payload_data_availability), so half of {@code PTC_SIZE_IZAR}.
 *   <li>Blocks carry no PTC votes, so a PTC member could equivocate to overrule a proposer that
 *       built on the empty payload. The PTC overrules it only when its votes in favor exceed those
 *       against by more than {@code PROPOSER_SCORE_BOOST} percent of {@code PTC_SIZE_IZAR}
 *       (has_payload_vote_margin, should_extend_payload).
 * </ul>
 */
class ForkChoiceModelPq extends ForkChoiceModelGloas {
  private static final int PAYLOAD_TIMELY_THRESHOLD_DENOMINATOR = 2;
  private static final int DATA_AVAILABILITY_THRESHOLD_DENOMINATOR = 2;

  private final int payloadVoteMargin;

  ForkChoiceModelPq(final SpecConfigPq specConfig) {
    super(
        specConfig,
        specConfig.getPtcSizeIzar() / PAYLOAD_TIMELY_THRESHOLD_DENOMINATOR,
        specConfig.getPtcSizeIzar() / DATA_AVAILABILITY_THRESHOLD_DENOMINATOR,
        new PayloadTimelinessCommitteeVoteTracker());
    this.payloadVoteMargin = specConfig.getPtcSizeIzar() * specConfig.getProposerScoreBoost() / 100;
  }

  @Override
  protected boolean hasPayloadVoteMargin(final int votesInFavor, final int votesAgainst) {
    return votesInFavor - votesAgainst > payloadVoteMargin;
  }
}
