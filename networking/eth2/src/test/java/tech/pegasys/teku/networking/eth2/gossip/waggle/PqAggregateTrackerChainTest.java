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

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.topics.OperationProcessor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.MemoryOnlyRecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

class PqAggregateTrackerChainTest {
  private static final UInt64 PQ_FORK_EPOCH = UInt64.ONE;

  // A chain starts before PQ, whose genesis the test chain builder cannot make
  private final Spec spec = TestSpecFactory.createMinimalWithPqForkEpoch(PQ_FORK_EPOCH);
  private final UInt64 slot = spec.computeStartSlotAtEpoch(PQ_FORK_EPOCH).plus(1);
  private RecentChainData recentChainData = MemoryOnlyRecentChainData.create(spec);
  private final List<SignedAggregateHeader> headersChecked = new ArrayList<>();
  private final List<ValidatableAttestation> aggregatesProcessed = new ArrayList<>();
  private final OperationProcessor<SignedAggregateHeader> headerProcessor =
      (signedHeader, __) -> {
        headersChecked.add(signedHeader);
        return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
      };
  private final OperationProcessor<ValidatableAttestation> aggregateProcessor =
      (attestation, __) -> {
        aggregatesProcessed.add(attestation);
        return SafeFuture.completedFuture(InternalValidationResult.IGNORE);
      };
  private final List<AttestationPq> supersets = new ArrayList<>();
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();
  private PqAggregateTrackerChain chain = createChain();
  private StorageSystem storageSystem;

  private PqAggregateTrackerChain createChain() {
    return new PqAggregateTrackerChain(
        spec,
        recentChainData,
        headerProcessor,
        supersets::contains,
        aggregateProcessor,
        asyncRunner);
  }

  @Test
  void anAggregatorOfACommitteeOfTheSlotIsEligible() {
    initializeGenesis();

    assertThat(chain.isEligibleAggregator(slot, aggregators().getFirst())).isTrue();
  }

  @Test
  void aValidatorThatAggregatesForNoCommitteeOfTheSlotIsIneligible() {
    initializeGenesis();
    final List<UInt64> aggregators = aggregators();
    UInt64 notAnAggregator = UInt64.ZERO;
    while (aggregators.contains(notAnAggregator)) {
      notAnAggregator = notAnAggregator.increment();
    }

    assertThat(chain.isEligibleAggregator(slot, notAnAggregator)).isFalse();
  }

  @Test
  void eligibilityCannotBeToldWithoutAHeadState() {
    assertThat(chain.isEligibleAggregator(slot, UInt64.ZERO)).isFalse();
  }

  @Test
  void anAggregatorOfASlotBeyondTheHeadStatesLookaheadIsToldOnceTheAdvancedStateIsMade() {
    final StubAsyncRunner storeRunner = new StubAsyncRunner();
    initializeGenesis(storeRunner);
    // No block for more than an epoch: the head state cannot tell the committees of the slot
    final UInt64 epoch = spec.computeEpochAtSlot(slot).plus(3);
    final UInt64 farSlot = spec.computeStartSlotAtEpoch(epoch).plus(1);
    final int queued = storeRunner.countDelayedActions();

    // Many frames ask meanwhile, as the head moves on: none waits, and none starts making a state
    for (int head = 1; head <= 3; head++) {
      storageSystem
          .chainUpdater()
          .updateBestBlock(storageSystem.chainUpdater().advanceChain(slot.plus(head)));
      for (int i = 0; i < 10; i++) {
        assertThat(chain.isEligibleAggregator(farSlot, UInt64.valueOf(i))).isFalse();
      }
    }
    assertThat(storeRunner.countDelayedActions()).isEqualTo(queued);

    final SafeFuture<Void> prepared = chain.prepareState(epoch);
    assertThat(prepared).isNotDone();
    assertThat(chain.isEligibleAggregator(farSlot, UInt64.ZERO)).isFalse();
    while (!prepared.isDone() && storeRunner.hasDelayedActions()) {
      storeRunner.executeQueuedActions();
    }
    assertThat(prepared).isCompleted();

    final BeaconState advanced =
        recentChainData
            .getStore()
            .getCheckpointStateIfAvailable(
                new Checkpoint(epoch, recentChainData.getChainHead().orElseThrow().getRoot()))
            .orElseThrow();
    final List<UInt64> aggregators = aggregators(advanced, farSlot);
    UInt64 notAnAggregator = UInt64.ZERO;
    while (aggregators.contains(notAnAggregator)) {
      notAnAggregator = notAnAggregator.increment();
    }
    assertThat(chain.isEligibleAggregator(farSlot, aggregators.getFirst())).isTrue();
    assertThat(chain.isEligibleAggregator(farSlot, notAnAggregator)).isFalse();
  }

  @Test
  void preparingAStateTheHeadStateCoversMakesNone() {
    final StubAsyncRunner storeRunner = new StubAsyncRunner();
    initializeGenesis(storeRunner);
    final int queued = storeRunner.countDelayedActions();

    assertThat(chain.prepareState(spec.computeEpochAtSlot(slot))).isCompleted();

    assertThat(storeRunner.countDelayedActions()).isEqualTo(queued);
  }

  @Test
  void theForkDigestIsTheChainsForTheEpoch() {
    initializeGenesis();

    assertThat(chain.getForkDigest(UInt64.ZERO))
        .isEqualTo(recentChainData.getForkDigest(UInt64.ZERO));
  }

  @Test
  void aHeaderIsCheckedByTheHeaderProcessor() {
    final ProofBroadcastTestUtil util = new ProofBroadcastTestUtil(spec);
    final SignedAggregateHeader signedHeader =
        util.aggregate(slot, UInt64.valueOf(3), 640, 1).signedHeader();

    final SafeFuture<InternalValidationResult> result = chain.validateHeader(signedHeader);

    // The tracker's thread goes on with the other aggregates meanwhile
    assertThat(headersChecked).isEmpty();
    assertThat(result).isNotDone();

    asyncRunner.executeQueuedActions();
    assertThat(result).isCompletedWithValue(InternalValidationResult.ACCEPT);
    assertThat(headersChecked).containsExactly(signedHeader);
  }

  @Test
  void whetherASupersetIsKnownIsAnsweredRightAway() {
    final ProofBroadcastTestUtil util = new ProofBroadcastTestUtil(spec);
    final AttestationPq aggregate =
        util.aggregate(slot, UInt64.valueOf(3), 640, 1).signedHeader().getMessage().getAggregate();

    assertThat(chain.isSupersetKnown(aggregate)).isFalse();

    supersets.add(aggregate);

    assertThat(chain.isSupersetKnown(aggregate)).isTrue();
  }

  @Test
  void aCompleteAggregateGoesToTheAggregateProcessorWithItsHeaderChecked() {
    final ProofBroadcastTestUtil.TestAggregate aggregate =
        new ProofBroadcastTestUtil(spec).aggregate(slot, UInt64.valueOf(3), 640, 1);
    final SignedAggregateHeader signedHeader = aggregate.signedHeader();

    final SafeFuture<InternalValidationResult> result =
        chain.importAggregate(signedHeader, aggregate.proof(), PqMeasurement.WaggleTracking.NOOP);

    // The tracker's thread goes on with the other aggregates while the proof is verified
    assertThat(aggregatesProcessed).isEmpty();
    assertThat(result).isNotDone();

    asyncRunner.executeQueuedActions();
    assertThat(result).isCompletedWithValue(InternalValidationResult.IGNORE);
    assertThat(aggregatesProcessed).hasSize(1);
    final ValidatableAttestation processed = aggregatesProcessed.getFirst();
    assertThat(processed.isPqAggregateHeaderVerified()).isTrue();
    final SignedAggregateAndProofPq signedAggregate = processed.getPqAggregate().orElseThrow();
    assertThat(signedAggregate.getMessage().getAggregatorIndex())
        .isEqualTo(signedHeader.getMessage().getAggregatorIndex());
    assertThat(signedAggregate.getMessage().getAggregate())
        .isEqualTo(signedHeader.getMessage().getAggregate());
    assertThat(signedAggregate.getMessage().getProof()).isEqualTo(aggregate.proof());
    assertThat(signedAggregate.getSignature()).isEqualTo(signedHeader.getSignature());
  }

  /** A head in the PQ fork, at the slot the aggregates are of. */
  private void initializeGenesis() {
    initializeGenesis(SYNC_RUNNER);
  }

  /** As {@link #initializeGenesis()}, with the store's states made on {@code storeRunner}. */
  private void initializeGenesis(final AsyncRunner storeRunner) {
    storageSystem =
        InMemoryStorageSystemBuilder.create()
            .specProvider(spec)
            .storeAsyncRunner(storeRunner)
            .build();
    storageSystem.chainUpdater().initializeGenesis();
    storageSystem.chainUpdater().updateBestBlock(storageSystem.chainUpdater().advanceChain(slot));
    recentChainData = storageSystem.recentChainData();
    chain = createChain();
  }

  private List<UInt64> aggregators() {
    return aggregators(recentChainData.getBestState().orElseThrow().getImmediately(), slot);
  }

  /** The aggregators of every committee of {@code slot}, read straight from {@code state}. */
  private List<UInt64> aggregators(final BeaconState state, final UInt64 slot) {
    final BeaconStateAccessorsPq accessors =
        (BeaconStateAccessorsPq) spec.atSlot(slot).beaconStateAccessors();
    final List<UInt64> aggregators = new ArrayList<>();
    final UInt64 committeeCount =
        spec.getCommitteeCountPerSlot(state, spec.computeEpochAtSlot(slot));
    for (int committee = 0; committee < committeeCount.intValue(); committee++) {
      final IntList committeeAggregators =
          accessors.getAggregationCommittee(state, slot, UInt64.valueOf(committee));
      committeeAggregators.forEach(index -> aggregators.add(UInt64.valueOf(index)));
    }
    assertThat(aggregators).isNotEmpty();
    return aggregators;
  }
}
