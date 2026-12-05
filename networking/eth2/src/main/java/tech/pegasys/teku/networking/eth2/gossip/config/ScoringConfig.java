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

package tech.pegasys.teku.networking.eth2.gossip.config;

import static tech.pegasys.teku.spec.constants.PqConstants.AGGREGATORS_PER_COMMITTEE;

import com.google.common.base.Suppliers;
import com.google.common.math.LongMath;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfig;

class ScoringConfig {
  private static final double MAX_IN_MESH_SCORE = 10.0;
  private static final double MAX_FIRST_MESSAGE_DELIVERIES_SCORE = 40.0;
  private static final double BEACON_BLOCK_TOPIC_WEIGHT = 0.5;
  private static final double BEACON_AGGREGATE_PROOF_TOPIC_WEIGHT = 0.5;
  private static final double ATTESTATION_SUBNET_CUMULATIVE_TOPIC_WEIGHT = 1.0;
  private static final double VOLUNTARY_EXIT_TOPIC_WEIGHT = 0.05;
  private static final double PROPOSER_SLASHING_TOPIC_WEIGHT = 0.05;
  private static final double ATTESTER_SLASHING_TOPIC_WEIGHT = 0.05;
  // For topics that only score invalid messages, so it is not part of the max positive score
  private static final double INVALID_MESSAGES_ONLY_TOPIC_WEIGHT = 0.05;

  private static final double GOSSIP_THRESHOLD = -4000.0;
  private static final double PUBLISH_THRESHOLD = -8000.0;
  private static final double GRAYLIST_THRESHOLD = -16000.0;
  private static final double ACCEPT_PEER_EXCHANGE_THRESHOLD = 100.0;
  private static final double OPPORTUNISTIC_GRAFT_THRESHOLD = 5.0;

  private static final double DECAY_TO_ZERO = .01;

  private final Supplier<Double> maxScoreCalculator =
      Suppliers.memoize(this::calculateMaxPositiveScore);

  private final Spec spec;
  private final SpecConfig genesisConfig;
  private final Duration slotDuration;
  private final Duration epochDuration;

  // The gossip param D - the desired number of peers in each topic mesh
  private final int d;
  private final Duration decayInterval;
  private final Duration targetScoringDuration;

  private ScoringConfig(final Spec spec, final int d) {
    this.spec = spec;
    this.genesisConfig = spec.getGenesisSpecConfig();
    this.d = d;

    this.slotDuration = Duration.ofSeconds(this.genesisConfig.getSecondsPerSlot());
    this.epochDuration = slotDuration.multipliedBy(this.genesisConfig.getSlotsPerEpoch());
    this.decayInterval = slotDuration;
    this.targetScoringDuration = epochDuration.multipliedBy(100);
  }

  public static ScoringConfig create(final Spec spec, final int gossipDParam) {
    return new ScoringConfig(spec, gossipDParam);
  }

  public double getMaxInMeshScore() {
    return MAX_IN_MESH_SCORE;
  }

  public double getMaxFirstMessageDeliveriesScore() {
    return MAX_FIRST_MESSAGE_DELIVERIES_SCORE;
  }

  public double getBeaconBlockTopicWeight() {
    return BEACON_BLOCK_TOPIC_WEIGHT;
  }

  public double getBeaconAggregateProofTopicWeight() {
    return BEACON_AGGREGATE_PROOF_TOPIC_WEIGHT;
  }

  public double getVoluntaryExitTopicWeight() {
    return VOLUNTARY_EXIT_TOPIC_WEIGHT;
  }

  public double getProposerSlashingTopicWeight() {
    return PROPOSER_SLASHING_TOPIC_WEIGHT;
  }

  public double getAttesterSlashingTopicWeight() {
    return ATTESTER_SLASHING_TOPIC_WEIGHT;
  }

  public double getInvalidMessagesOnlyTopicWeight() {
    return INVALID_MESSAGES_ONLY_TOPIC_WEIGHT;
  }

  public double getGossipThreshold() {
    return GOSSIP_THRESHOLD;
  }

  public double getPublishThreshold() {
    return PUBLISH_THRESHOLD;
  }

  public double getGraylistThreshold() {
    return GRAYLIST_THRESHOLD;
  }

  public double getAcceptPeerExchangeThreshold() {
    return ACCEPT_PEER_EXCHANGE_THRESHOLD;
  }

  public double getOpportunisticGraftThreshold() {
    return OPPORTUNISTIC_GRAFT_THRESHOLD;
  }

  public Duration getDecayInterval() {
    return decayInterval;
  }

  public int getSlotsPerEpoch() {
    return genesisConfig.getSlotsPerEpoch();
  }

  public int convertEpochsToSlots(final int epochs) {
    return getSlotsPerEpoch() * epochs;
  }

  public double getDecayToZero() {
    return DECAY_TO_ZERO;
  }

  public Duration getSlotDuration() {
    return slotDuration;
  }

  public Duration getEpochDuration() {
    return epochDuration;
  }

  /**
   * The aggregates expected in each slot from {@code fromEpoch} to {@code toEpoch}: the fewest of
   * any of those epochs. A scoring update holds for every epoch its counters can cover, and the
   * committee count can change between them when PQ's X_COMMITTEE_COUNTS rotates it, so peers are
   * never expected to deliver more than the quietest of those epochs carries.
   */
  public double getAggregatorsPerSlot(
      final int activeValidatorCount, final UInt64 fromEpoch, final UInt64 toEpoch) {
    return UInt64.rangeClosed(fromEpoch, toEpoch)
        .mapToDouble(epoch -> getAggregatorsPerSlot(activeValidatorCount, epoch))
        .min()
        .orElseThrow();
  }

  /**
   * The aggregates expected in each slot of {@code epoch}. From PQ each committee has an
   * aggregation committee of up to AGGREGATORS_PER_COMMITTEE members instead of aggregators chosen
   * by selection proof.
   */
  double getAggregatorsPerSlot(final int activeValidatorCount, final UInt64 epoch) {
    final SpecVersion specVersion = spec.atEpoch(epoch);
    final int committeesPerEpoch =
        spec.getCommitteeCountPerSlot(activeValidatorCount, epoch)
            .times(genesisConfig.getSlotsPerEpoch())
            .intValue();
    final IntUnaryOperator aggregatorsPerCommittee =
        specVersion.getMilestone().isGreaterThanOrEqualTo(SpecMilestone.PQ)
            ? committeeSize -> Math.min(AGGREGATORS_PER_COMMITTEE, committeeSize)
            : committeeSize ->
                committeeSize / specVersion.getValidatorsUtil().getAggregatorModulo(committeeSize);

    // Committees can vary in size by one - calculate aggregators per slot accounting for this
    // variance
    final int smallCommitteeSize = activeValidatorCount / committeesPerEpoch;
    final int largeCommitteeSize = smallCommitteeSize + 1;
    final int largeCommitteesPerEpoch =
        activeValidatorCount - (smallCommitteeSize * committeesPerEpoch);
    final int smallCommitteesPerEpoch = committeesPerEpoch - largeCommitteesPerEpoch;

    // Calculate aggregators per epoch
    final int smallCommitteeAggregatorPerEpoch =
        aggregatorsPerCommittee.applyAsInt(smallCommitteeSize) * smallCommitteesPerEpoch;
    final int largeCommitteeAggregatorPerEpoch =
        aggregatorsPerCommittee.applyAsInt(largeCommitteeSize) * largeCommitteesPerEpoch;

    return ((double) smallCommitteeAggregatorPerEpoch + largeCommitteeAggregatorPerEpoch)
        / genesisConfig.getSlotsPerEpoch();
  }

  /**
   * The fewest committees in a slot of any epoch from {@code fromEpoch} to {@code toEpoch}, which
   * differ when PQ's X_COMMITTEE_COUNTS rotates the committee count.
   */
  public int getCommitteesPerSlot(
      final int activeValidatorCount, final UInt64 fromEpoch, final UInt64 toEpoch) {
    return UInt64.rangeClosed(fromEpoch, toEpoch)
        .mapToInt(epoch -> spec.getCommitteeCountPerSlot(activeValidatorCount, epoch).intValue())
        .min()
        .orElseThrow();
  }

  /**
   * The epochs a topic's scoring counters can cover while an update made at {@code currentSlot} is
   * in force: back to {@code decaySlots} before it, when older deliveries have decayed away, and on
   * until the next update.
   */
  public UInt64 getScoringWindowStartEpoch(final UInt64 currentSlot, final int decaySlots) {
    return spec.computeEpochAtSlot(currentSlot.minusMinZero(decaySlots));
  }

  /** The last epoch an update made at {@code currentSlot} is in force for. */
  public UInt64 getScoringWindowEndEpoch(final UInt64 currentSlot) {
    final long slotsUntilNextUpdate =
        LongMath.divide(
            GossipConfigurator.DYNAMIC_TOPIC_UPDATE_INTERVAL.toMillis(),
            slotDuration.toMillis(),
            RoundingMode.CEILING);
    return spec.computeEpochAtSlot(currentSlot.plus(slotsUntilNextUpdate));
  }

  /**
   * @return The desired time to decay a single scoring event to zero
   */
  public Duration getTargetScoreRetention() {
    return targetScoringDuration;
  }

  /**
   * @return The decay factor to ensure each scoring event decays according to {@link
   *     #getTargetScoreRetention()}
   */
  public double getTargetScoreDecayFactor() {
    return calculateDecayFactor(getTargetScoreRetention());
  }

  /**
   * @return The target degree (number of peers) in each topic mesh
   */
  public int getD() {
    return d;
  }

  public double getMaxPositiveScore() {
    return maxScoreCalculator.get();
  }

  private double calculateMaxPositiveScore() {
    return (getMaxInMeshScore() + getMaxFirstMessageDeliveriesScore())
        * (getBeaconBlockTopicWeight()
            + getBeaconAggregateProofTopicWeight()
            + ATTESTATION_SUBNET_CUMULATIVE_TOPIC_WEIGHT
            + getVoluntaryExitTopicWeight()
            + getProposerSlashingTopicWeight()
            + getAttesterSlashingTopicWeight());
  }

  public double getAttestationSubnetTopicWeight() {
    return ATTESTATION_SUBNET_CUMULATIVE_TOPIC_WEIGHT / getAttestationSubnetCount();
  }

  public int getAttestationSubnetCount() {
    return spec.getNetworkingConfig().getAttestationSubnetCount();
  }

  /**
   * The attestation subnet weight at {@code slot}. The subnets share the same cumulative weight
   * however many there are, so each of PQ's fewer subnets weighs more.
   */
  public double getAttestationSubnetTopicWeight(final UInt64 slot) {
    return ATTESTATION_SUBNET_CUMULATIVE_TOPIC_WEIGHT / getAttestationSubnetCount(slot);
  }

  /** The number of attestation subnets at {@code slot}, which is smaller from PQ. */
  public int getAttestationSubnetCount(final UInt64 slot) {
    return spec.atSlot(slot).miscHelpers().getAttestationSubnetCount();
  }

  /**
   * Gossip topic parameters are implemented using counters that are updated whenever an event of
   * interest occurs. The counters decay periodically so that their values are not continuously
   * increasing and ensure that a large positive or negative score isn't sticky for the lifetime of
   * the peer.
   *
   * <p>Each decaying parameter can have its own decay factor, which is a configurable parameter
   * that controls how much the parameter will decay during each decay period.
   *
   * <p>The decay factor is a float in the range of [0.0, 1.0] that will be multiplied with the
   * current counter value at each decay interval update.
   *
   * <p>This helper method calculates a decayFactor that will ensure a single event (count of 1)
   * will decay to zero after the provided {@code decayTime}. This method calculates the number of
   * "ticks" (decayIntervals) in the desired decay time. Using the formula decayFactor^ticks <=
   * decayToZero, we solve for the decayFactor: decayToZero ^ (1 / ticks).
   *
   * @param decayTime The desired duration of time required to decay a count of 1.0 to 0.
   * @return The decay factor corresponding to the desired decay time
   * @see <a
   *     href="https://github.com/libp2p/specs/blob/master/pubsub/gossipsub/gossipsub-v1.1.md#topic-parameter-calculation-and-decay">Gossipsub
   *     v1.1 Spec</a>
   */
  public double calculateDecayFactor(final Duration decayTime) {
    final double ticksPerDecayTime =
        (float) decayTime.toMillis() / (float) getDecayInterval().toMillis();
    return Math.pow(getDecayToZero(), 1.0 / ticksPerDecayTime);
  }

  /**
   * Calculates the value we can expect a counter to converge to given a message rate and decay
   * factor. This is just the formula summarizing a geometric series (eventRate + eventRate *
   * decayFactor + eventRate * decayFactor^2 + ...)
   *
   * @param decayFactor The decay factor for a gossip counter
   * @param eventRate The expected event rate for a gossip counter
   * @return The value the gossip counter should converge to over time
   */
  public double calculateDecayConvergence(final double decayFactor, final double eventRate) {
    return eventRate / (1.0 - decayFactor);
  }
}
