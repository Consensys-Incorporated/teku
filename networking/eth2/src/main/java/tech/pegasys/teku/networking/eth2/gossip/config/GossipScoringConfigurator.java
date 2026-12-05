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

import java.time.Duration;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.p2p.gossip.config.GossipConfig;
import tech.pegasys.teku.networking.p2p.gossip.config.GossipScoringConfig;
import tech.pegasys.teku.networking.p2p.gossip.config.GossipTopicScoringConfig;
import tech.pegasys.teku.networking.p2p.gossip.config.GossipTopicsScoringConfig;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.config.Constants;
import tech.pegasys.teku.spec.config.SpecConfigDeneb;
import tech.pegasys.teku.spec.constants.NetworkConstants;

/**
 * These calculations have been derived following the gossip scoring implementation from Lighthouse
 * (which is Apache 2.0 licensed). Big thanks to the Lighthouse team!
 *
 * @see <a
 *     href="https://github.com/sigp/lighthouse/blob/f183af20e3fb44773397c9e26540703ee94ec366/beacon_node/eth2_libp2p/src/behaviour/gossipsub_scoring_parameters.rs">Sigma
 *     Prime's Lighthouse gossip scoring logic</a>
 */
class GossipScoringConfigurator implements GossipConfigurator {
  private static final int GOSSIP_D = 8;
  private final Spec spec;
  private final ScoringConfig scoringConfig;

  public GossipScoringConfigurator(final Spec spec) {
    this.spec = spec;
    this.scoringConfig = ScoringConfig.create(spec, GOSSIP_D);
  }

  @Override
  public void configure(
      final GossipConfig.Builder gossipConfigBuilder, final Eth2Context eth2Context) {
    gossipConfigBuilder.d(GOSSIP_D).dLow(6).scoring(b -> configureScoring(b, eth2Context));
  }

  @Override
  public void configureAllTopics(
      final GossipTopicsScoringConfig.Builder topicsConfigBuilder, final Eth2Context eth2Context) {
    final TopicConfigurator topicConfigurator =
        new TopicConfigurator(spec, scoringConfig, eth2Context);
    topicConfigurator.configureAllTopics(topicsConfigBuilder);
  }

  @Override
  public void configureDynamicTopics(
      final GossipTopicsScoringConfig.Builder topicsConfigBuilder, final Eth2Context eth2Context) {
    final TopicConfigurator topicConfigurator =
        new TopicConfigurator(spec, scoringConfig, eth2Context);
    topicConfigurator.configureDynamicTopics(topicsConfigBuilder);
  }

  private void configureScoring(
      final GossipScoringConfig.Builder builder, final Eth2Context eth2Context) {
    final double maxPositiveScore = scoringConfig.getMaxPositiveScore();

    final double behaviorPenaltyThreshold = 6.0;
    final double behaviorPenaltyDecayFactor =
        scoringConfig.calculateDecayFactor(scoringConfig.getEpochDuration().multipliedBy(10));
    final double targetValue =
        scoringConfig.calculateDecayConvergence(
                behaviorPenaltyDecayFactor, 10.0 / scoringConfig.getSlotsPerEpoch())
            - behaviorPenaltyThreshold;
    final double behaviorPenaltyWeight =
        scoringConfig.getGossipThreshold() / (targetValue * targetValue);

    builder
        .gossipThreshold(scoringConfig.getGossipThreshold())
        .publishThreshold(scoringConfig.getPublishThreshold())
        .graylistThreshold(scoringConfig.getGraylistThreshold())
        .acceptPXThreshold(scoringConfig.getAcceptPeerExchangeThreshold())
        .opportunisticGraftThreshold(scoringConfig.getOpportunisticGraftThreshold())
        .peerScoring(
            p ->
                p.decayInterval(scoringConfig.getSlotDuration())
                    .decayToZero(scoringConfig.getDecayToZero())
                    .retainScore(scoringConfig.getTargetScoreRetention())
                    .ipColocationFactorWeight(-0.5 * maxPositiveScore)
                    .ipColocationFactorThreshold(3)
                    .behaviourPenaltyWeight(behaviorPenaltyWeight)
                    .behaviourPenaltyThreshold(behaviorPenaltyThreshold)
                    .behaviourPenaltyDecay(behaviorPenaltyDecayFactor)
                    .topicScoreCap(0.5 * maxPositiveScore));

    // Configure topics
    final TopicConfigurator topicConfigurator =
        new TopicConfigurator(spec, scoringConfig, eth2Context);
    builder.topicScoring(topicConfigurator::configureAllTopics);
  }

  private static class TopicConfigurator {
    private final Spec spec;
    private final ScoringConfig scoringConfig;
    private final Eth2Context eth2Context;
    private final boolean isConfigurable;
    private final Bytes4 forkDigest;

    TopicConfigurator(
        final Spec spec, final ScoringConfig scoringConfig, final Eth2Context eth2Context) {
      this.spec = spec;
      this.scoringConfig = scoringConfig;
      this.eth2Context = eth2Context;
      this.forkDigest = eth2Context.getForkDigest().orElse(null);
      this.isConfigurable = this.forkDigest != null;
    }

    public void configureAllTopics(final GossipTopicsScoringConfig.Builder builder) {
      if (!isConfigurable) {
        return;
      }

      configureVoluntaryExitTopic(builder);
      configureAttesterSlashingTopic(builder);
      configureProposerSlashingTopic(builder);
      configureInvalidMessagesOnlyTopics(builder);
      configureDynamicTopics(builder);
    }

    // Configure topics that rely on changing values (active validators, current slot) and must be
    // updated periodically
    public void configureDynamicTopics(final GossipTopicsScoringConfig.Builder builder) {
      configureBlockTopic(builder);
      configureAggregateTopic(builder);
      configureAttestationSubnetTopics(builder);
    }

    private void configureVoluntaryExitTopic(final GossipTopicsScoringConfig.Builder builder) {
      final String topic =
          GossipTopics.getTopic(
              forkDigest, GossipTopicName.VOLUNTARY_EXIT, eth2Context.getGossipEncoding());
      builder.topicScoring(
          topic,
          b ->
              configureTopic(
                  b,
                  scoringConfig.getVoluntaryExitTopicWeight(),
                  4.0 / scoringConfig.getSlotsPerEpoch(),
                  scoringConfig.getTargetScoreDecayFactor()));
    }

    private void configureAttesterSlashingTopic(final GossipTopicsScoringConfig.Builder builder) {
      final String topic =
          GossipTopics.getTopic(
              forkDigest, GossipTopicName.ATTESTER_SLASHING, eth2Context.getGossipEncoding());
      builder.topicScoring(
          topic,
          b ->
              configureTopic(
                  b,
                  scoringConfig.getAttesterSlashingTopicWeight(),
                  1.0 / 5.0 / scoringConfig.getSlotsPerEpoch(),
                  scoringConfig.getTargetScoreDecayFactor()));
    }

    private void configureProposerSlashingTopic(final GossipTopicsScoringConfig.Builder builder) {
      final String topic =
          GossipTopics.getTopic(
              forkDigest, GossipTopicName.PROPOSER_SLASHING, eth2Context.getGossipEncoding());
      builder.topicScoring(
          topic,
          b ->
              configureTopic(
                  b,
                  scoringConfig.getProposerSlashingTopicWeight(),
                  1.0 / 5.0 / scoringConfig.getSlotsPerEpoch(),
                  scoringConfig.getTargetScoreDecayFactor()));
    }

    /**
     * The remaining topics only score invalid messages, each costing as much as an invalid message
     * on the other topics. They add no positive score, so the max positive score the other topics
     * are scaled by is unchanged.
     *
     * <p>Topics are configured whether or not the fork of the digest has them, as scoring for a
     * topic that isn't subscribed to is never used.
     */
    private void configureInvalidMessagesOnlyTopics(
        final GossipTopicsScoringConfig.Builder builder) {
      final GossipEncoding gossipEncoding = eth2Context.getGossipEncoding();
      Stream.of(
              GossipTopicName.SYNC_COMMITTEE_CONTRIBUTION_AND_PROOF,
              GossipTopicName.BLS_TO_EXECUTION_CHANGE,
              GossipTopicName.EXECUTION_PAYLOAD,
              GossipTopicName.PAYLOAD_ATTESTATION_MESSAGE,
              GossipTopicName.EXECUTION_PAYLOAD_BID,
              GossipTopicName.PROPOSER_PREFERENCES,
              GossipTopicName.LIGHT_CLIENT_FINALITY_UPDATE,
              GossipTopicName.LIGHT_CLIENT_OPTIMISTIC_UPDATE)
          .map(topicName -> GossipTopics.getTopic(forkDigest, topicName, gossipEncoding))
          .forEach(topic -> configureInvalidMessagesOnlyTopic(builder, topic));
      IntStream.range(0, NetworkConstants.SYNC_COMMITTEE_SUBNET_COUNT)
          .mapToObj(
              subnetId ->
                  GossipTopics.getSyncCommitteeSubnetTopic(forkDigest, subnetId, gossipEncoding))
          .forEach(topic -> configureInvalidMessagesOnlyTopic(builder, topic));
      // The highest milestone has the most blob sidecar subnets
      final int blobSidecarSubnetCount =
          spec.forMilestone(spec.getForkSchedule().getHighestSupportedMilestone())
              .getConfig()
              .toVersionDeneb()
              .map(SpecConfigDeneb::getBlobSidecarSubnetCount)
              .orElse(0);
      IntStream.range(0, blobSidecarSubnetCount)
          .mapToObj(
              subnetId ->
                  GossipTopics.getBlobSidecarSubnetTopic(forkDigest, subnetId, gossipEncoding))
          .forEach(topic -> configureInvalidMessagesOnlyTopic(builder, topic));
      GossipTopics.getAllDataColumnSidecarSubnetTopics(gossipEncoding, forkDigest, spec)
          .forEach(topic -> configureInvalidMessagesOnlyTopic(builder, topic));
      IntStream.range(0, (int) Constants.MAX_EXECUTION_PROOF_SUBNETS)
          .mapToObj(
              subnetId ->
                  GossipTopics.getExecutionProofSubnetTopic(forkDigest, subnetId, gossipEncoding))
          .forEach(topic -> configureInvalidMessagesOnlyTopic(builder, topic));
    }

    private void configureInvalidMessagesOnlyTopic(
        final GossipTopicsScoringConfig.Builder builder, final String topic) {
      final double topicWeight = scoringConfig.getInvalidMessagesOnlyTopicWeight();
      builder.topicScoring(
          topic,
          b ->
              b.topicWeight(topicWeight)
                  .invalidMessageDeliveriesWeight(
                      -scoringConfig.getMaxPositiveScore() / topicWeight)
                  .invalidMessageDeliveriesDecay(invalidMessageDeliveriesDecay()));
    }

    private void configureBlockTopic(final GossipTopicsScoringConfig.Builder builder) {
      final String topic =
          GossipTopics.getTopic(
              forkDigest, GossipTopicName.BEACON_BLOCK, eth2Context.getGossipEncoding());
      final MessageDeliveriesOptions msgDeliveryOptions =
          MessageDeliveriesOptions.create(
              scoringConfig.getEpochDuration(), 3.0, scoringConfig.convertEpochsToSlots(5));
      builder.topicScoring(
          topic,
          b ->
              configureTopic(
                  b,
                  scoringConfig.getBeaconBlockTopicWeight(),
                  1.0,
                  scoringConfig.calculateDecayFactor(
                      scoringConfig.getEpochDuration().multipliedBy(20)),
                  Optional.of(msgDeliveryOptions)));
    }

    private void configureAggregateTopic(final GossipTopicsScoringConfig.Builder builder) {
      final String topic =
          GossipTopics.getTopic(
              forkDigest,
              GossipTopicName.BEACON_AGGREGATE_AND_PROOF,
              eth2Context.getGossipEncoding());
      final MessageDeliveriesOptions msgDeliveryOptions =
          MessageDeliveriesOptions.create(
              scoringConfig.getEpochDuration(), 4.0, scoringConfig.convertEpochsToSlots(2));
      builder.topicScoring(
          topic,
          b ->
              configureTopic(
                  b,
                  scoringConfig.getBeaconAggregateProofTopicWeight(),
                  scoringConfig.getAggregatorsPerSlot(
                      eth2Context.getActiveValidatorCount(),
                      scoringConfig.getScoringWindowStartEpoch(
                          eth2Context.getCurrentSlot(), msgDeliveryOptions.getDecaySlots()),
                      scoringConfig.getScoringWindowEndEpoch(eth2Context.getCurrentSlot())),
                  scoringConfig.calculateDecayFactor(scoringConfig.getEpochDuration()),
                  Optional.of(msgDeliveryOptions)));
    }

    private void configureAttestationSubnetTopics(final GossipTopicsScoringConfig.Builder builder) {
      final double slotsPerEpoch = scoringConfig.getSlotsPerEpoch();
      final UInt64 currentSlot = eth2Context.getCurrentSlot();
      final int subnetCount = scoringConfig.getAttestationSubnetCount(currentSlot);
      final double subnetWeight = scoringConfig.getAttestationSubnetTopicWeight(currentSlot);
      final double messageRate =
          (double) eth2Context.getActiveValidatorCount() / subnetCount / slotsPerEpoch;
      // Decided over the longest decay window either choice can use
      final boolean multipleBurstsPerSubnetPerEpoch =
          scoringConfig.getCommitteesPerSlot(
                  eth2Context.getActiveValidatorCount(),
                  scoringConfig.getScoringWindowStartEpoch(
                      currentSlot, scoringConfig.convertEpochsToSlots(16)),
                  scoringConfig.getScoringWindowEndEpoch(currentSlot))
              >= subnetCount * 2.0 / slotsPerEpoch;
      final Duration timeToDecay =
          multipleBurstsPerSubnetPerEpoch
              ? scoringConfig.getEpochDuration()
              : scoringConfig.getEpochDuration().multipliedBy(4);

      final int decaySlots =
          multipleBurstsPerSubnetPerEpoch
              ? scoringConfig.convertEpochsToSlots(4)
              : scoringConfig.convertEpochsToSlots(16);
      final Duration activationWindow =
          multipleBurstsPerSubnetPerEpoch
              ? scoringConfig
                  .getSlotDuration()
                  .multipliedBy(scoringConfig.getSlotsPerEpoch() / 2 + 1)
              : scoringConfig.getEpochDuration().multipliedBy(3);
      final MessageDeliveriesOptions msgDeliveryOptions =
          MessageDeliveriesOptions.create(activationWindow, 16.0, decaySlots);

      for (int i = 0; i < subnetCount; i++) {
        final String subnetName = GossipTopicName.getAttestationSubnetTopicName(i);
        final String topic =
            GossipTopics.getTopic(forkDigest, subnetName, eth2Context.getGossipEncoding());
        builder.topicScoring(
            topic,
            b ->
                configureTopic(
                    b,
                    subnetWeight,
                    messageRate,
                    scoringConfig.calculateDecayFactor(timeToDecay),
                    Optional.of(msgDeliveryOptions)));
      }
    }

    private double invalidMessageDeliveriesDecay() {
      return scoringConfig.calculateDecayFactor(scoringConfig.getEpochDuration().multipliedBy(50));
    }

    private void configureTopic(
        final GossipTopicScoringConfig.Builder builder,
        final double topicWeight,
        final double expectedMessageRate,
        final double firstMessageDeliveryDecay) {
      configureTopic(
          builder, topicWeight, expectedMessageRate, firstMessageDeliveryDecay, Optional.empty());
    }

    private void configureTopic(
        final GossipTopicScoringConfig.Builder builder,
        final double topicWeight,
        final double expectedMessageRate,
        final double firstMessageDeliveryDecay,
        final Optional<MessageDeliveriesOptions> messageDeliveryOptions) {
      final double timeInMeshCap =
          Math.max(1., Duration.ofHours(1).dividedBy(scoringConfig.getSlotDuration()));
      final double firstMessageDeliveriesCap =
          scoringConfig.calculateDecayConvergence(
              firstMessageDeliveryDecay, 2.0 * expectedMessageRate / scoringConfig.getD());

      builder
          .topicWeight(topicWeight)
          .timeInMeshQuantum(scoringConfig.getSlotDuration())
          .timeInMeshCap(timeInMeshCap)
          .timeInMeshWeight(scoringConfig.getMaxInMeshScore() / timeInMeshCap)
          .firstMessageDeliveriesDecay(firstMessageDeliveryDecay)
          .firstMessageDeliveriesCap(firstMessageDeliveriesCap)
          .firstMessageDeliveriesWeight(
              scoringConfig.getMaxFirstMessageDeliveriesScore() / firstMessageDeliveriesCap)
          .invalidMessageDeliveriesWeight(-scoringConfig.getMaxPositiveScore() / topicWeight)
          .invalidMessageDeliveriesDecay(invalidMessageDeliveriesDecay());

      messageDeliveryOptions.ifPresentOrElse(
          options -> {
            final double decayFactor =
                scoringConfig.calculateDecayFactor(
                    scoringConfig.getSlotDuration().multipliedBy(options.getDecaySlots()));
            final double threshold =
                scoringConfig.calculateDecayConvergence(
                        decayFactor, expectedMessageRate * options.getMessageRateFactor())
                    * decayFactor;
            final double cap = Math.max(2.0, options.getCapFactor() * threshold);
            final double weight =
                -scoringConfig.getMaxPositiveScore() / (topicWeight * Math.pow(threshold, 2.0));
            builder
                .meshMessageDeliveriesWeight(weight)
                .meshMessageDeliveriesThreshold(threshold)
                .meshMessageDeliveriesDecay(decayFactor)
                .meshMessageDeliveriesCap(cap)
                .meshMessageDeliveryWindow(options.getDeliveriesWindow())
                .meshMessageDeliveriesActivation(options.getActivationWindow())
                .meshFailurePenaltyDecay(decayFactor)
                .meshFailurePenaltyWeight(weight);

            if (eth2Context.getCurrentSlot().isLessThan(options.getDecaySlots())) {
              // Disable mesh delivery scoring component until after decaySlots have been processed
              // by the chain. This prevents us from de-scoring all of our peers during the period
              // between the genesis block being known and the chain actually starting up at
              // genesisTime.
              builder.meshMessageDeliveriesThreshold(0.0).meshMessageDeliveriesWeight(0.0);
            }
          },
          () -> {
            // Disable mesh delivery options
            builder
                .meshMessageDeliveriesWeight(0.0)
                .meshMessageDeliveriesThreshold(0.0)
                .meshMessageDeliveriesDecay(0.0)
                .meshMessageDeliveriesCap(0.0)
                .meshMessageDeliveryWindow(Duration.ofSeconds(0))
                .meshMessageDeliveriesActivation(Duration.ofSeconds(0))
                .meshFailurePenaltyDecay(0.0)
                .meshFailurePenaltyWeight(0.0);
          });
    }
  }
}
