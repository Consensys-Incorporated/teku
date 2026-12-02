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

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.timing.PqTiming;

/** Describes a decoded PQ gossip message for the PQ timing and measurement exports. */
@FunctionalInterface
public interface PqGossipTiming<MessageT> {

  void received(PqTiming.Receipt receipt, MessageT message, Bytes messageId, int messageBytes);

  /**
   * The message's vote and proof size for the PQ measurement export, which covers aggregates only;
   * empty for other messages.
   */
  default Optional<PqMeasurement.Vote> measuredVote(final MessageT message) {
    return Optional.empty();
  }

  /** The message's proof size, for the PQ measurement export. */
  default int measuredProofBytes(final MessageT message) {
    return 0;
  }

  /** Whether the PQ measurement export covers the topic's messages. */
  default boolean isMeasured() {
    return false;
  }

  /** Single attestations on an attestation subnet. */
  static PqGossipTiming<Attestation> individual(final int subnetId) {
    return (receipt, attestation, messageId, messageBytes) ->
        receipt.received(
            "individual",
            messageId,
            attestation.getData().getSlot(),
            Optional.of(attestation.getFirstCommitteeIndex()),
            Optional.of(subnetId),
            1,
            messageBytes,
            attestation.getData().hashTreeRoot());
  }

  /** Committee aggregates on the aggregate topic. */
  static PqGossipTiming<SignedAggregateAndProofPq> aggregate() {
    return new PqGossipTiming<>() {
      @Override
      public void received(
          final PqTiming.Receipt receipt,
          final SignedAggregateAndProofPq signedAggregate,
          final Bytes messageId,
          final int messageBytes) {
        final AttestationPq aggregate = signedAggregate.getMessage().getAggregate();
        receipt.received(
            "aggregate",
            messageId,
            aggregate.getData().getSlot(),
            Optional.of(aggregate.getFirstCommitteeIndex()),
            Optional.empty(),
            aggregate.getAggregationBits().getBitCount(),
            messageBytes,
            aggregate.getData().hashTreeRoot());
      }

      @Override
      public Optional<PqMeasurement.Vote> measuredVote(
          final SignedAggregateAndProofPq signedAggregate) {
        return Optional.of(vote(signedAggregate));
      }

      @Override
      public int measuredProofBytes(final SignedAggregateAndProofPq signedAggregate) {
        return signedAggregate.getMessage().getProof().size();
      }

      @Override
      public boolean isMeasured() {
        return true;
      }
    };
  }

  /** An aggregate's vote, as the PQ measurement export records it. */
  static PqMeasurement.Vote vote(final SignedAggregateAndProofPq signedAggregate) {
    return PqMeasurement.Vote.of(signedAggregate.getMessage().getAggregate());
  }
}
