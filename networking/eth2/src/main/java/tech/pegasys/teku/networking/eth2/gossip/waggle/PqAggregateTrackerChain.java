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

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.util.AttestationUtil;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * The {@link AggregateTrackerChain} of a running node: the head state for aggregator eligibility,
 * the PQ aggregate validator for headers, and the gossip aggregate processor for completed
 * aggregates.
 *
 * <p>Headers and aggregates are handed to their processors on {@code asyncRunner}, as gossip hands
 * its messages over: the XMSS signature and the STARK proof are verified there, and the tracker's
 * thread goes on with the chunks, requests and timers of the other aggregates.
 */
public class PqAggregateTrackerChain implements AggregateTrackerChain {
  private final Spec spec;
  private final RecentChainData recentChainData;
  private final OperationProcessor<SignedAggregateHeader> headerProcessor;
  private final OperationProcessor<ValidatableAttestation> aggregateProcessor;
  private final AsyncRunner asyncRunner;

  public PqAggregateTrackerChain(
      final Spec spec,
      final RecentChainData recentChainData,
      final OperationProcessor<SignedAggregateHeader> headerProcessor,
      final OperationProcessor<ValidatableAttestation> aggregateProcessor,
      final AsyncRunner asyncRunner) {
    this.spec = spec;
    this.recentChainData = recentChainData;
    this.headerProcessor = headerProcessor;
    this.aggregateProcessor = aggregateProcessor;
    this.asyncRunner = asyncRunner;
  }

  /**
   * Read from the head state when it is in memory: this runs on the tracker's thread for every
   * aggregate it does not track yet, so it never waits for a state. A state too far from the slot
   * to tell its aggregators, as when syncing, answers false.
   */
  @Override
  public boolean isEligibleAggregator(final UInt64 slot, final UInt64 aggregatorIndex) {
    final Optional<BeaconState> maybeState =
        recentChainData
            .getBestState()
            .filter(state -> state.isDone() && !state.isCompletedExceptionally())
            .map(SafeFuture::getImmediately);
    final AttestationUtil attestationUtil = spec.atSlot(slot).getAttestationUtil();
    if (maybeState.isEmpty() || !(attestationUtil instanceof AttestationUtilPq attestationUtilPq)) {
      return false;
    }
    final BeaconState state = maybeState.get();
    try {
      final UInt64 committeeCount =
          spec.getCommitteeCountPerSlot(state, spec.computeEpochAtSlot(slot));
      for (UInt64 committeeIndex = UInt64.ZERO;
          committeeIndex.isLessThan(committeeCount);
          committeeIndex = committeeIndex.increment()) {
        if (attestationUtilPq.isAggregator(state, slot, committeeIndex, aggregatorIndex)) {
          return true;
        }
      }
      return false;
    } catch (final IllegalArgumentException e) {
      // The slot is outside the window of aggregation committees the state holds
      return false;
    }
  }

  @Override
  public Bytes4 getForkDigest(final UInt64 epoch) {
    return recentChainData.getForkDigest(epoch);
  }

  @Override
  public SafeFuture<InternalValidationResult> validateHeader(
      final SignedAggregateHeader signedHeader) {
    return asyncRunner.runAsync(() -> headerProcessor.process(signedHeader, Optional.empty()));
  }

  /**
   * Handed to the processor gossip hands its aggregates to, as the aggregate the header stands for:
   * the header's fields and signature, with the proof in place of its root. It is marked as having
   * its header checked, so the signature is not verified a second time.
   */
  @Override
  public SafeFuture<InternalValidationResult> importAggregate(
      final SignedAggregateHeader signedHeader,
      final Bytes proof,
      final PqMeasurement.WaggleTracking tracking) {
    return asyncRunner.runAsync(() -> processAggregate(signedHeader, proof, tracking));
  }

  private SafeFuture<InternalValidationResult> processAggregate(
      final SignedAggregateHeader signedHeader,
      final Bytes proof,
      final PqMeasurement.WaggleTracking tracking) {
    final AggregateHeader header = signedHeader.getMessage();
    final PqAttestationSchemas schemas =
        SchemaDefinitionsPq.required(
                spec.atSlot(header.getAggregate().getData().getSlot()).getSchemaDefinitions())
            .getPqAttestationSchemas();
    final SignedAggregateAndProofPq signedAggregate =
        schemas
            .getSignedAggregateAndProofSchema()
            .create(
                schemas
                    .getAggregateAndProofSchema()
                    .create(header.getAggregatorIndex(), header.getAggregate(), proof),
                signedHeader.getSignature());
    final PqMeasurement.AggregateAttempt attempt = tracking.received();
    if (!attempt.isRecording()) {
      return process(signedAggregate);
    }
    attempt.unqueued();
    attempt.decoded(
        signedAggregate,
        PqMeasurement.Vote.of(header.getAggregate()),
        PqMeasurement.Sizes.ofWaggle(proof.size()));
    // The validator and the pool report on the aggregate themselves; this is for what they miss
    return process(signedAggregate)
        .thenPeek(result -> attempt.validated(PqMeasurement.outcome(result)))
        .whenException(__ -> attempt.failed());
  }

  private SafeFuture<InternalValidationResult> process(
      final SignedAggregateAndProofPq signedAggregate) {
    return aggregateProcessor.process(
        ValidatableAttestation.pqAggregateFromWaggle(spec, signedAggregate), Optional.empty());
  }
}
