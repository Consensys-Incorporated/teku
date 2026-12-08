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

package tech.pegasys.teku.networking.eth2.gossip.topics.topichandlers;

import static tech.pegasys.teku.infrastructure.logging.P2PLogger.P2P_LOG;

import com.google.common.base.Suppliers;
import io.libp2p.core.pubsub.ValidationResult;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.time.Throttler;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.encoding.DecodingException;
import tech.pegasys.teku.networking.eth2.gossip.encoding.Eth2PreparedGossipMessageFactory;
import tech.pegasys.teku.networking.eth2.gossip.encoding.GossipEncoding;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipSubValidationUtil;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopicName;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationValidator;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessage;
import tech.pegasys.teku.networking.p2p.gossip.PreparedGossipMessage.DecodedMessagePrefix;
import tech.pegasys.teku.networking.p2p.gossip.TopicHandler;
import tech.pegasys.teku.networking.p2p.libp2p.config.LibP2PParamsFactory;
import tech.pegasys.teku.service.serviceutils.ServiceCapacityExceededException;
import tech.pegasys.teku.spec.config.NetworkingSpecConfig;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClVoteMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.timing.PqTiming;
import tech.pegasys.teku.statetransition.util.DebugDataDumper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;

public class Eth2TopicHandler<MessageT extends SszData> implements TopicHandler {
  private static final Logger LOG = LogManager.getLogger();
  private final AsyncRunner asyncRunner;
  private final OperationProcessor<MessageT> processor;
  private final GossipEncoding gossipEncoding;
  private final Bytes4 forkDigest;
  private final SszSchema<MessageT> messageType;
  private final Eth2PreparedGossipMessageFactory preparedGossipMessageFactory;
  private final OperationValidator<MessageT> forkValidator;
  private final NetworkingSpecConfig networkingConfig;
  private final DebugDataDumper debugDataDumper;
  private final String topic;
  private final DecodedPrefixFilter decodedPrefixFilter;
  private final GossipInFlightLimiter inFlightLimiter;
  private final Optional<PqGossipTiming<MessageT>> pqGossipTiming;
  // the CL object telemetry kind of the messages of this topic, if they're measured
  private final Optional<ClMeasurement.ObjectKind> clObjectKind;
  private final Optional<ClVoteMeasurement.VoteTopic> clVoteTopic;
  final TimeProvider timeProvider;

  // every slot of mainnet config
  private final Throttler<Logger> loggerThrottler = new Throttler<>(LOG, UInt64.valueOf(12));

  public Eth2TopicHandler(
      final RecentChainData recentChainData,
      final AsyncRunner asyncRunner,
      final OperationProcessor<MessageT> processor,
      final GossipEncoding gossipEncoding,
      final Bytes4 forkDigest,
      final String topicName,
      final OperationValidator<MessageT> forkValidator,
      final SszSchema<MessageT> messageType,
      final NetworkingSpecConfig networkingConfig,
      final DebugDataDumper debugDataDumper) {
    this(
        recentChainData,
        asyncRunner,
        processor,
        gossipEncoding,
        forkDigest,
        topicName,
        forkValidator,
        messageType,
        networkingConfig,
        debugDataDumper,
        DecodedPrefixFilter.ACCEPT_ALL,
        GossipInFlightLimiter.UNLIMITED);
  }

  /**
   * @param decodedPrefixFilter checked on the gossipsub thread before a message is queued, any
   *     message it doesn't accept is ignored without being decoded
   * @param inFlightLimiter limits the total uncompressed size of the messages that are queued or
   *     being processed, any message over the limit is ignored without being decoded
   */
  public Eth2TopicHandler(
      final RecentChainData recentChainData,
      final AsyncRunner asyncRunner,
      final OperationProcessor<MessageT> processor,
      final GossipEncoding gossipEncoding,
      final Bytes4 forkDigest,
      final String topicName,
      final OperationValidator<MessageT> forkValidator,
      final SszSchema<MessageT> messageType,
      final NetworkingSpecConfig networkingConfig,
      final DebugDataDumper debugDataDumper,
      final DecodedPrefixFilter decodedPrefixFilter,
      final GossipInFlightLimiter inFlightLimiter) {
    this(
        recentChainData,
        asyncRunner,
        processor,
        gossipEncoding,
        forkDigest,
        topicName,
        forkValidator,
        messageType,
        networkingConfig,
        debugDataDumper,
        decodedPrefixFilter,
        inFlightLimiter,
        Optional.empty());
  }

  /**
   * @param pqGossipTiming describes each decoded message for the PQ timing export, when it is on
   */
  public Eth2TopicHandler(
      final RecentChainData recentChainData,
      final AsyncRunner asyncRunner,
      final OperationProcessor<MessageT> processor,
      final GossipEncoding gossipEncoding,
      final Bytes4 forkDigest,
      final String topicName,
      final OperationValidator<MessageT> forkValidator,
      final SszSchema<MessageT> messageType,
      final NetworkingSpecConfig networkingConfig,
      final DebugDataDumper debugDataDumper,
      final DecodedPrefixFilter decodedPrefixFilter,
      final GossipInFlightLimiter inFlightLimiter,
      final Optional<PqGossipTiming<MessageT>> pqGossipTiming) {
    this.decodedPrefixFilter = decodedPrefixFilter;
    this.pqGossipTiming = pqGossipTiming;
    this.inFlightLimiter = inFlightLimiter;
    this.asyncRunner = asyncRunner;
    this.processor = processor;
    this.gossipEncoding = gossipEncoding;
    this.forkDigest = forkDigest;
    this.messageType = messageType;
    this.forkValidator = forkValidator;
    this.networkingConfig = networkingConfig;
    this.preparedGossipMessageFactory =
        gossipEncoding.createPreparedGossipMessageFactory(
            recentChainData::getMilestoneByForkDigest);
    this.debugDataDumper = debugDataDumper;
    this.timeProvider = recentChainData.getStore();
    this.topic = GossipTopics.getTopic(forkDigest, topicName, gossipEncoding);
    this.clObjectKind = ClMeasurement.ObjectKind.forTopicName(topicName);
    this.clVoteTopic = ClVoteMeasurement.VoteTopic.forTopicName(topicName);
  }

  public Eth2TopicHandler(
      final RecentChainData recentChainData,
      final AsyncRunner asyncRunner,
      final OperationProcessor<MessageT> processor,
      final GossipEncoding gossipEncoding,
      final Bytes4 forkDigest,
      final GossipTopicName topicName,
      final OperationValidator<MessageT> forkValidator,
      final SszSchema<MessageT> messageType,
      final NetworkingSpecConfig networkingConfig,
      final DebugDataDumper debugDataDumper) {
    this(
        recentChainData,
        asyncRunner,
        processor,
        gossipEncoding,
        forkDigest,
        topicName.toString(),
        forkValidator,
        messageType,
        networkingConfig,
        debugDataDumper);
  }

  @Override
  public SafeFuture<ValidationResult> handleMessage(final PreparedGossipMessage message) {
    // stamped after the seen cache and before decoding, where the other clients stamp receipts
    final PqTiming.Receipt receipt =
        pqGossipTiming.isPresent() ? PqTiming.receipt() : PqTiming.noReceipt();
    final PqMeasurement.AggregateAttempt attempt =
        pqGossipTiming.isPresent() && pqGossipTiming.get().isMeasured()
            ? PqMeasurement.aggregateReceived(getTopic(), message.getMessageId())
            : PqMeasurement.AggregateAttempt.NOOP;
    final ClMeasurement.Processing processing =
        clObjectKind.isPresent() && ClMeasurement.isEnabled()
            ? ClMeasurement.received(clObjectKind.get(), getTopic(), message.getMessageId())
            : ClMeasurement.Processing.NOOP;
    final ClVoteMeasurement.Receipt voteReceipt =
        clVoteTopic.isPresent()
            ? ClVoteMeasurement.received(
                clVoteTopic.get(), getTopic(), forkDigest, message.getMessageId())
            : ClVoteMeasurement.Receipt.NOOP;
    // kept from computing the message id, so this doesn't uncompress the payload again
    final Optional<DecodedMessagePrefix> decodedMessagePrefix = message.getDecodedMessagePrefix();
    // a message that can't be uncompressed is still queued, so decoding rejects it
    if (decodedMessagePrefix.isPresent()
        && !decodedPrefixFilter.shouldProcess(decodedMessagePrefix.get().prefix())) {
      LOG.trace("Ignoring message for topic {} before decoding it", this::getTopic);
      attempt.endedEarly("precheck", "ignored", "early_gate");
      processing.ended("ignored", "none");
      voteReceipt.notDecoded();
      return SafeFuture.completedFuture(ValidationResult.Ignore);
    }
    final long messageBytes =
        decodedMessagePrefix
            .map(DecodedMessagePrefix::decodedSize)
            .orElseGet(() -> message.getOriginalMessage().size());
    // presented to the in-flight limit ahead of the runner that decodes and validates it
    attempt.submitted();
    processing.submitted();
    if (!inFlightLimiter.tryAcquire(messageBytes)) {
      loggerThrottler.invoke(
          timeProvider.getTimeInSeconds(),
          (log) ->
              log.warn(
                  "Discarded {} gossip messages for topic {} since the last warning because"
                      + " messages already being processed for the topic were over the {} bytes"
                      + " limit",
                  inFlightLimiter.takeDiscardedSinceLastReport(),
                  getTopic(),
                  inFlightLimiter.getMaxInFlightBytes()));
      attempt.refused();
      processing.refused();
      voteReceipt.notDecoded();
      return SafeFuture.completedFuture(ValidationResult.Ignore);
    }
    return queueForProcessing(message, messageBytes, receipt, attempt, processing, voteReceipt)
        .alwaysRun(() -> inFlightLimiter.release(messageBytes));
  }

  private SafeFuture<ValidationResult> queueForProcessing(
      final PreparedGossipMessage message,
      final long messageBytes,
      final PqTiming.Receipt receipt,
      final PqMeasurement.AggregateAttempt attempt,
      final ClMeasurement.Processing processing,
      final ClVoteMeasurement.Receipt voteReceipt) {
    // SSZ decode on the async runner to avoid blocking the single gossipsub event thread
    return asyncRunner
        .runAsync(
            () -> {
              final MessageT deserialized;
              attempt.dispatched();
              processing.decodeStarted();
              try {
                deserialized = deserialize(message);
              } catch (final DecodingException | RuntimeException e) {
                attempt.endedEarly("decode", "rejected", "decode_error");
                processing.decodeFailed();
                voteReceipt.notDecoded();
                throw e;
              }
              processing.decoded(deserialized);
              voteReceipt.decoded(deserialized);
              recordReceipt(receipt, deserialized, message, messageBytes);
              describeMeasuredAggregate(attempt, deserialized, message, messageBytes);
              if (!forkValidator.isValid(deserialized)) {
                attempt.endedEarly("precheck", "rejected", "early_gate");
                processing.ended("rejected", "invalid");
                return SafeFuture.completedFuture(
                    GossipSubValidationUtil.fromInternalValidationResult(
                        InternalValidationResult.reject("Incorrect spec milestone")));
              }
              processing.validationStarted();
              return processor
                  .process(deserialized, message.getArrivalTimestamp())
                  .thenApply(
                      internalValidation -> {
                        receipt.validated(timingOutcome(internalValidation));
                        attempt.validated(PqMeasurement.outcome(internalValidation));
                        processing.validated(internalValidation);
                        processMessage(internalValidation, message);
                        return GossipSubValidationUtil.fromInternalValidationResult(
                            internalValidation);
                      });
            })
        .exceptionally(
            error -> {
              if (ExceptionUtil.hasCause(error, RejectedExecutionException.class)) {
                attempt.refused();
                processing.refused();
                voteReceipt.notDecoded();
              } else {
                attempt.failed();
                processing.ended("error", "other");
              }
              return handleMessageProcessingError(message, error);
            });
  }

  /**
   * Describes a decoded aggregate for the PQ measurement export, whatever its validity, whose
   * validator then records when its expensive phase starts.
   */
  private void describeMeasuredAggregate(
      final PqMeasurement.AggregateAttempt attempt,
      final MessageT deserialized,
      final PreparedGossipMessage message,
      final long messageBytes) {
    if (!attempt.isRecording() || pqGossipTiming.isEmpty()) {
      return;
    }
    final PqGossipTiming<MessageT> timing = pqGossipTiming.get();
    timing
        .measuredVote(deserialized)
        .ifPresent(
            vote ->
                attempt.decoded(
                    deserialized,
                    vote,
                    new PqMeasurement.Sizes(
                        (int) messageBytes,
                        message.getOriginalMessage().size(),
                        timing.measuredProofBytes(deserialized))));
  }

  private void recordReceipt(
      final PqTiming.Receipt receipt,
      final MessageT deserialized,
      final PreparedGossipMessage message,
      final long messageBytes) {
    if (pqGossipTiming.isEmpty() || !PqTiming.isEnabled()) {
      return;
    }
    try {
      pqGossipTiming
          .get()
          .received(receipt, deserialized, message.getMessageId(), (int) messageBytes);
    } catch (final RuntimeException e) {
      // a malformed message is left for validation to reject
      LOG.trace("Could not describe a message for the PQ timing export", e);
    }
  }

  private static String timingOutcome(final InternalValidationResult result) {
    return switch (result.code()) {
      case ACCEPT -> "accepted";
      case REJECT -> "rejected";
      case IGNORE -> "ignored";
      case SAVE_FOR_FUTURE -> "deferred";
    };
  }

  private void processMessage(
      final InternalValidationResult internalValidationResult,
      final PreparedGossipMessage message) {
    switch (internalValidationResult.code()) {
      case REJECT -> {
        // the prepared message doesn't keep the uncompressed payload, so only uncompress it once
        final Supplier<Bytes> decodedMessage =
            Suppliers.memoize(
                () -> message.getDecodedMessage().getDecodedMessage().orElse(Bytes.EMPTY));
        debugDataDumper.saveGossipRejectedMessage(
            getTopic(),
            message.getArrivalTimestamp(),
            decodedMessage,
            internalValidationResult.getDescription());
        P2P_LOG.onGossipRejected(
            getTopic(), decodedMessage, internalValidationResult.getDescription());
      }
      case IGNORE -> LOG.trace("Ignoring message for topic: {}", this::getTopic);
      case SAVE_FOR_FUTURE -> LOG.trace("Deferring message for topic: {}", this::getTopic);
      case ACCEPT -> {}
      default ->
          throw new UnsupportedOperationException(
              "Unexpected validation result: " + internalValidationResult);
    }
  }

  private SszSchema<MessageT> getMessageType() {
    return messageType;
  }

  protected ValidationResult handleMessageProcessingError(
      final PreparedGossipMessage message, final Throwable err) {
    final ValidationResult response;
    if (ExceptionUtil.hasCause(err, DecodingException.class)) {

      debugDataDumper.saveGossipMessageDecodingError(
          getTopic(), message.getArrivalTimestamp(), message::getOriginalMessage, err);
      P2P_LOG.onGossipMessageDecodingError(getTopic(), message.getOriginalMessage(), err);
      response = ValidationResult.Invalid;
    } else if (ExceptionUtil.hasCause(err, RejectedExecutionException.class)) {
      loggerThrottler.invoke(
          timeProvider.getTimeInSeconds(),
          (log) ->
              LOG.warn(
                  "Discarding gossip message for topic {} because the executor queue is full",
                  getTopic()));
      response = ValidationResult.Ignore;
    } else if (ExceptionUtil.hasCause(err, ServiceCapacityExceededException.class)) {
      LOG.warn(
          "Discarding gossip message for topic {} because the signature verification queue is full",
          getTopic());
      response = ValidationResult.Ignore;
    } else {
      LOG.warn("Encountered exception while processing message for topic {}", getTopic(), err);
      response = ValidationResult.Invalid;
    }

    return response;
  }

  @Override
  public PreparedGossipMessage prepareMessage(
      final Bytes payload, final Optional<UInt64> arrivalTimestamp) {
    return preparedGossipMessageFactory.create(
        getTopic(), payload, getMessageType(), networkingConfig, arrivalTimestamp);
  }

  @Override
  public int getMaxMessageSize() {
    // the gate runs on the compressed payload, so allow snappy's worst-case expansion of a
    // MAX_PAYLOAD_SIZE payload. The uncompressed bound is enforced when decompressing.
    return LibP2PParamsFactory.maxCompressedLength(networkingConfig.getMaxPayloadSize());
  }

  protected MessageT deserialize(final PreparedGossipMessage message) throws DecodingException {
    return getGossipEncoding().decodeMessage(message, getMessageType());
  }

  public OperationProcessor<MessageT> getProcessor() {
    return processor;
  }

  public String getTopic() {
    return topic;
  }

  public GossipEncoding getGossipEncoding() {
    return gossipEncoding;
  }

  public Bytes4 getForkDigest() {
    return forkDigest;
  }
}
