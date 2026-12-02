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

package tech.pegasys.teku.spec.config;

import java.util.List;
import java.util.Optional;

/**
 * Config for the PQ fork (consensus-specs {@code pq} branch). PQ builds on EIP-8483; on this branch
 * Heze builds on PQ.
 */
public interface SpecConfigPq extends SpecConfigEip8483 {

  static SpecConfigPq required(final SpecConfig specConfig) {
    return specConfig
        .toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected PQ spec config but got: " + specConfig.getClass().getSimpleName()));
  }

  int getMaxCommitteesPerSlotPq();

  int getMinAttestationInclusionDelayPq();

  int getMaxStarkProofSize();

  int getMaxAttestationsPq();

  int getMaxValidatorPreregistrationRequestsPerPayload();

  int getMaxBuilderPreregistrationRequestsPerPayload();

  int getMaxVoluntaryExitRequestsPerPayload();

  int getPreregistrationsLimit();

  /**
   * PREREGISTRATION_EXPIRY_EPOCHS: how many epochs after it is stored a preregistration expires.
   */
  int getPreregistrationExpiryEpochs();

  int getMaxSignedAggregateAndProofSizePq();

  int getMaxAttesterSlashingSizePq();

  int getMaxSignedExecutionPayloadBidSizePq();

  int getUnregisteredValidatorWithdrawabilityDelay();

  int getAttestationSubnetCountPq();

  /** AGGREGATION_CUTOFF_BPS: when the first aggregator of a committee stops collecting. */
  int getAggregationCutoffBps();

  /** AGGREGATE_DUE_BPS_PQ: when the first aggregator of a committee broadcasts. */
  int getAggregateDueBpsPq();

  /** AGGREGATOR_DELAY_BPS: how much later each aggregator in turn collects and broadcasts. */
  int getAggregatorDelayBps();

  /**
   * X_MAX_COMMITTEE_COUNT_PER_SLOT: the most committees per slot, for testing larger committees on
   * a small devnet. Temporary; at most MAX_COMMITTEES_PER_SLOT_PQ.
   */
  int getXMaxCommitteeCountPerSlot();

  /**
   * X_COMMITTEE_COUNTS: the committees per slot of each eight-epoch stage of an experimental
   * rotation from genesis, which wraps to the first stage after the last (consensus-specs #5879).
   * Empty, as by default, for no rotation. Temporary and only for testing.
   */
  List<Integer> getXCommitteeCounts();

  @Override
  Optional<SpecConfigPq> toVersionPq();
}
