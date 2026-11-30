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

package tech.pegasys.teku.statetransition.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.config.Constants.HIGHEST_BID_SET_SIZE;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.PAYLOAD_BUILDER_VERSION;
import static tech.pegasys.teku.statetransition.execution.DefaultExecutionPayloadBidManager.MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.IGNORE;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.SAVE_FOR_FUTURE;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestTemplate;
import org.mockito.InOrder;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderConfig;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidHeze;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.forkchoice.InclusionListStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.OperationAddedSubscriber;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager.BidForBlock;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager.RemoteBid;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager.RemoteBidOrigin;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidGossipValidator;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidGossipValidator.ValidationResult;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.ValidatorIsConnectedProvider;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;

@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
public class DefaultExecutionPayloadBidManagerTest {
  private static final UInt64 CURRENT_TIME = UInt64.valueOf(10_000);

  @SuppressWarnings("unchecked")
  private final Supplier<Optional<ReadOnlyForkChoiceStrategy>> forkChoiceStrategySupplier =
      mock(Supplier.class);

  private Spec spec;
  private DataStructureUtil dataStructureUtil;
  private final InclusionListStore inclusionListStore = new InclusionListStore(16);
  private final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
      mock(ReadOnlyForkChoiceStrategy.class);
  private final Bytes32 dependentRoot = Bytes32.fromHexStringLenient("0x1234");

  private final BlockProductionPerformance blockProductionPerformance =
      mock(BlockProductionPerformance.class);

  private final ExecutionPayloadBidGossipValidator executionPayloadBidGossipValidator =
      mock(ExecutionPayloadBidGossipValidator.class);
  private final ExecutionPayloadBidValidator localBidValidator =
      mock(ExecutionPayloadBidValidator.class);
  private final ExecutionPayloadBidCircuitBreaker executionPayloadBidCircuitBreaker =
      mock(ExecutionPayloadBidCircuitBreaker.class);
  private final BuilderBidFetcher builderBidFetcher = mock(BuilderBidFetcher.class);
  private final ExecutionPayloadBidSelector bidSelector = mock(ExecutionPayloadBidSelector.class);

  private final ReceivedExecutionPayloadBidEventsChannel
      receivedExecutionPayloadBidEventsChannelPublisher =
          mock(ReceivedExecutionPayloadBidEventsChannel.class);
  private PendingPool<PendingExecutionPayloadBid> pendingExecutionPayloadBids;

  @SuppressWarnings("unchecked")
  private final OperationAddedSubscriber<SignedExecutionPayloadBid> operationAddedSubscriber =
      mock(OperationAddedSubscriber.class);

  private DefaultExecutionPayloadBidManager executionPayloadBidManager;
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(CURRENT_TIME);

  @BeforeEach
  public void setup(final SpecContext specContext) {
    spec = specContext.getSpec();
    dataStructureUtil = specContext.getDataStructureUtil();
    pendingExecutionPayloadBids =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(spec);
    executionPayloadBidManager =
        new DefaultExecutionPayloadBidManager(
            spec,
            executionPayloadBidGossipValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            executionPayloadBidCircuitBreaker,
            receivedExecutionPayloadBidEventsChannelPublisher,
            pendingExecutionPayloadBids,
            builderBidFetcher,
            bidSelector,
            inclusionListStore,
            forkChoiceStrategySupplier,
            true,
            timeProvider);
    when(forkChoiceStrategySupplier.get()).thenReturn(Optional.of(forkChoiceStrategy));
    when(forkChoiceStrategy.getAncestor(any(), any())).thenReturn(Optional.of(dependentRoot));
    when(executionPayloadBidCircuitBreaker.isEngaged(any(), any())).thenReturn(false);
    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(Collections.emptyList()));
    executionPayloadBidManager.subscribeOperationAdded(operationAddedSubscriber);
  }

  @TestTemplate
  void selfBuiltBidIncludesLateListsObservedWhileWaitingForPayload() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    when(forkChoiceStrategy.getAncestor(parentRoot, UInt64.valueOf(47)))
        .thenReturn(Optional.of(dependentRoot));
    when(forkChoiceStrategy.getAncestor(parentRoot, UInt64.valueOf(55)))
        .thenReturn(Optional.of(Bytes32.ZERO));
    final SafeFuture<GetPayloadResponse> payloadFuture = new SafeFuture<>();
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            spec,
            executionPayloadBidGossipValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            executionPayloadBidCircuitBreaker,
            receivedExecutionPayloadBidEventsChannelPublisher,
            pendingExecutionPayloadBids,
            builderBidFetcher,
            new ExecutionPayloadBidSelector(false, executionPayloadBidCircuitBreaker),
            inclusionListStore,
            forkChoiceStrategySupplier,
            true,
            timeProvider);
    final SafeFuture<BidForBlock> result =
        manager.getBidForBlock(
            parentRoot,
            parentHash,
            state,
            payloadFuture,
            BuilderConfig.NO_OP,
            blockProductionPerformance);
    final int validatorIndex =
        spec.atSlot(slot)
            .getInclusionListUtil()
            .orElseThrow()
            .getInclusionListCommittee(state, slot.decrement())
            .getInt(0);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(slot).getSchemaDefinitions());
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schemas
                    .getInclusionListSchema()
                    .create(
                        slot.decrement(),
                        UInt64.valueOf(validatorIndex),
                        dependentRoot,
                        List.of(
                            schemas
                                .getInclusionListSchema()
                                .getTransactionSchema()
                                .fromBytes(Bytes.of(1)))),
                BLSSignature.empty()),
        false);
    final GetPayloadResponse response = randomGetPayloadResponse(slot, parentHash);
    payloadFuture.complete(response);

    final BidForBlock selected = SafeFutureAssert.safeJoin(result);
    assertThat(
            ((ExecutionPayloadBidHeze) selected.bid().getMessage())
                .getInclusionListBits()
                .getBit(0))
        .isTrue();
    assertThat(((ExecutionPayloadBidHeze) selected.bid().getMessage()).getOmissionClaimsRoot())
        .isEqualTo(response.getOmissionClaims().orElseThrow().hashTreeRoot());
    verify(forkChoiceStrategy).getAncestor(parentRoot, UInt64.valueOf(47));
  }

  @TestTemplate
  void ignoresUntimelyInclusionListsWhenSelectingHighestRemoteBid() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid missingBits =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200));
    final SignedExecutionPayloadBid inclusiveBid =
        withAllInclusionListBits(createBid(slot, parentRoot, parentHash, UInt64.valueOf(100)));
    when(executionPayloadBidCircuitBreaker.isBuilderAllowed(any(), any())).thenReturn(true);
    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(List.of(toRemoteBid(missingBits))));
    addLateInclusionList(state);
    final DefaultExecutionPayloadBidManager manager = realSelectorManager();
    addAcceptedBid(manager, missingBits);
    addAcceptedBid(manager, inclusiveBid);

    final BidForBlock selected =
        SafeFutureAssert.safeJoin(
            manager.getBidForBlock(
                parentRoot,
                parentHash,
                state,
                SafeFuture.completedFuture(
                    getPayloadResponse(slot, parentHash, UInt256.ZERO, false)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(selected.bid()).isEqualTo(missingBits);
  }

  @TestTemplate
  void selectsRemoteBidWhenItOnlyOmitsUntimelyLists() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid missingBits =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200));
    when(executionPayloadBidCircuitBreaker.isBuilderAllowed(any(), any())).thenReturn(true);
    final SafeFuture<List<RemoteBid>> builderFuture = new SafeFuture<>();
    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(builderFuture);
    final DefaultExecutionPayloadBidManager manager = realSelectorManager();
    addAcceptedBid(manager, missingBits);
    final SafeFuture<BidForBlock> result =
        manager.getBidForBlock(
            parentRoot,
            parentHash,
            state,
            SafeFuture.completedFuture(getPayloadResponse(slot, parentHash, UInt256.ZERO, false)),
            BuilderConfig.NO_OP,
            blockProductionPerformance);
    addLateInclusionList(state);
    builderFuture.complete(List.of(toRemoteBid(missingBits)));

    assertThat(SafeFutureAssert.safeJoin(result).bid()).isEqualTo(missingBits);
  }

  @TestTemplate
  void selectsInclusiveBuilderBidWhenLocalPayloadIsUnavailable() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid missingBits =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200));
    final SignedExecutionPayloadBid inclusiveBid =
        withAllInclusionListBits(createBid(slot, parentRoot, parentHash, UInt64.valueOf(100)));
    when(executionPayloadBidCircuitBreaker.isBuilderAllowed(any(), any())).thenReturn(true);
    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                List.of(toRemoteBid(missingBits), toRemoteBid(inclusiveBid))));
    addInclusionList(state, true);

    final BidForBlock selected =
        SafeFutureAssert.safeJoin(
            realSelectorManager()
                .getBidForBlock(
                    parentRoot,
                    parentHash,
                    state,
                    SafeFuture.failedFuture(new IllegalStateException("EL unavailable")),
                    BuilderConfig.NO_OP,
                    blockProductionPerformance));

    assertThat(selected.bid()).isEqualTo(inclusiveBid);
  }

  @TestTemplate
  void rechecksHigherBidRevisionAgainstTimelyListsReceivedWhileWaitingForPayload() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid firstBid =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200), UInt64.ZERO);
    final SignedExecutionPayloadBid higherBid =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(300), UInt64.ZERO);
    final SignedExecutionPayloadBid inclusiveBid =
        withAllInclusionListBits(
            createBid(slot, parentRoot, parentHash, UInt64.valueOf(100), UInt64.ONE));
    when(executionPayloadBidCircuitBreaker.isBuilderAllowed(any(), any())).thenReturn(true);
    final DefaultExecutionPayloadBidManager manager = realSelectorManager();
    addAcceptedBid(manager, firstBid);
    addAcceptedBid(manager, higherBid);
    addAcceptedBid(manager, inclusiveBid);
    assertThat(manager.getP2PBidsForSlot(slot))
        .containsExactlyInAnyOrder(toRemoteBid(higherBid), toRemoteBid(inclusiveBid));
    final SafeFuture<GetPayloadResponse> payloadFuture = new SafeFuture<>();
    final SafeFuture<BidForBlock> result =
        manager.getBidForBlock(
            parentRoot,
            parentHash,
            state,
            payloadFuture,
            BuilderConfig.NO_OP,
            blockProductionPerformance);

    addInclusionList(state, true);
    payloadFuture.complete(getPayloadResponse(slot, parentHash, UInt256.ZERO, false));

    assertThat(SafeFutureAssert.safeJoin(result).bid()).isEqualTo(inclusiveBid);
  }

  @TestTemplate
  void retainsInclusiveEarlierRevisionWhenTimelyListArrivesWhileWaitingForPayload() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final BeaconStateGloas state = stateAtSlot(slot);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid inclusiveBid =
        withAllInclusionListBits(
            createBid(slot, parentRoot, parentHash, UInt64.valueOf(200), UInt64.ZERO));
    final SignedExecutionPayloadBid higherBid =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(300), UInt64.ZERO);
    when(executionPayloadBidCircuitBreaker.isBuilderAllowed(any(), any())).thenReturn(true);
    final DefaultExecutionPayloadBidManager manager = realSelectorManager();
    addAcceptedBid(manager, inclusiveBid);
    addAcceptedBid(manager, higherBid);
    final SafeFuture<GetPayloadResponse> payloadFuture = new SafeFuture<>();
    final SafeFuture<BidForBlock> result =
        manager.getBidForBlock(
            parentRoot,
            parentHash,
            state,
            payloadFuture,
            BuilderConfig.NO_OP,
            blockProductionPerformance);

    addInclusionList(state, true);
    payloadFuture.completeExceptionally(new IllegalStateException("EL unavailable"));

    assertThat(SafeFutureAssert.safeJoin(result).bid()).isEqualTo(inclusiveBid);
  }

  @TestTemplate
  void buildsHezeBidUsingHistoricalRootWhenAncestorIsFinalized() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final UInt64 slot = UInt64.valueOf(64);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    when(forkChoiceStrategy.getAncestor(any(), any())).thenReturn(Optional.empty());
    final BeaconStateGloas state =
        BeaconStateGloas.required(
            stateAtSlot(slot)
                .updated(
                    mutableState -> mutableState.getBlockRoots().setElement(47, dependentRoot)));
    addLateInclusionList(state);

    final SafeFuture<BidForBlock> result =
        realSelectorManager()
            .getBidForBlock(
                parentRoot,
                parentHash,
                state,
                SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance);

    assertThat(
            ((ExecutionPayloadBidHeze) SafeFutureAssert.safeJoin(result).bid().getMessage())
                .getInclusionListBits()
                .getBit(0))
        .isTrue();
  }

  @TestTemplate
  void buildsBidWithRealFinalizedAnchorAndHistoricalDependentRoot() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    final var storage = InMemoryStorageSystemBuilder.buildDefault(spec);
    final var parent = dataStructureUtil.createAnchorFromState(stateAtSlot(UInt64.valueOf(48)));
    storage.recentChainData().initializeFromAnchorPoint(parent, UInt64.ZERO);
    final ReadOnlyForkChoiceStrategy strategy =
        storage.recentChainData().getForkChoiceStrategy().orElseThrow();
    assertThat(strategy.getAncestor(parent.getRoot(), UInt64.valueOf(47))).isEmpty();
    final BeaconStateGloas state =
        BeaconStateGloas.required(
            parent.getState().updated(mutableState -> mutableState.setSlot(UInt64.valueOf(64))));
    final Bytes32 historicalRoot = spec.getBlockRootAtSlot(state, UInt64.valueOf(47));
    final int validatorIndex =
        spec.atSlot(state.getSlot())
            .getInclusionListUtil()
            .orElseThrow()
            .getInclusionListCommittee(state, UInt64.valueOf(63))
            .getInt(0);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(state.getSlot()).getSchemaDefinitions());
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schemas
                    .getInclusionListSchema()
                    .create(
                        UInt64.valueOf(63),
                        UInt64.valueOf(validatorIndex),
                        historicalRoot,
                        List.of(
                            schemas
                                .getInclusionListSchema()
                                .getTransactionSchema()
                                .fromBytes(Bytes.of(1)))),
                BLSSignature.empty()),
        true);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            spec,
            executionPayloadBidGossipValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            executionPayloadBidCircuitBreaker,
            receivedExecutionPayloadBidEventsChannelPublisher,
            pendingExecutionPayloadBids,
            builderBidFetcher,
            new ExecutionPayloadBidSelector(false, executionPayloadBidCircuitBreaker),
            inclusionListStore,
            storage.recentChainData()::getForkChoiceStrategy,
            true,
            timeProvider);
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();

    final BidForBlock result =
        SafeFutureAssert.safeJoin(
            manager.getBidForBlock(
                parent.getRoot(),
                parentHash,
                state,
                SafeFuture.completedFuture(randomGetPayloadResponse(state.getSlot(), parentHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(
            ((ExecutionPayloadBidHeze) result.bid().getMessage()).getInclusionListBits().getBit(0))
        .isTrue();
  }

  private DefaultExecutionPayloadBidManager realSelectorManager() {
    return new DefaultExecutionPayloadBidManager(
        spec,
        executionPayloadBidGossipValidator,
        localBidValidator,
        ValidatorIsConnectedProvider.NEVER,
        executionPayloadBidCircuitBreaker,
        receivedExecutionPayloadBidEventsChannelPublisher,
        pendingExecutionPayloadBids,
        builderBidFetcher,
        new ExecutionPayloadBidSelector(false, executionPayloadBidCircuitBreaker),
        inclusionListStore,
        forkChoiceStrategySupplier,
        true,
        timeProvider);
  }

  @TestTemplate
  void buildsFirstHezeBidWhenPreviousSlotUsesGloas() {
    assumeTrue(spec.isMilestoneSupported(SpecMilestone.HEZE));
    spec = TestSpecFactory.createMinimalWithHezeForkEpoch(UInt64.ONE);
    dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 slot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final BeaconStateGloas state = stateAtSlot(slot);
    assertThat(spec.atSlot(slot.decrement()).getInclusionListUtil()).isEmpty();

    final BidForBlock result =
        SafeFutureAssert.safeJoin(
            realSelectorManager()
                .getBidForBlock(
                    parentRoot,
                    parentHash,
                    state,
                    SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentHash)),
                    BuilderConfig.NO_OP,
                    blockProductionPerformance));

    assertThat(result.bid().getMessage()).isInstanceOf(ExecutionPayloadBidHeze.class);
    assertThat(
            ((ExecutionPayloadBidHeze) result.bid().getMessage())
                .getInclusionListBits()
                .getBitCount())
        .isZero();
  }

  private void addLateInclusionList(final BeaconStateGloas state) {
    addInclusionList(state, false);
  }

  private void addInclusionList(final BeaconStateGloas state, final boolean timely) {
    final UInt64 slot = state.getSlot();
    final int validatorIndex =
        spec.atSlot(slot)
            .getInclusionListUtil()
            .orElseThrow()
            .getInclusionListCommittee(state, slot.decrement())
            .getInt(0);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(slot).getSchemaDefinitions());
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schemas
                    .getInclusionListSchema()
                    .create(
                        slot.decrement(),
                        UInt64.valueOf(validatorIndex),
                        dependentRoot,
                        List.of(
                            schemas
                                .getInclusionListSchema()
                                .getTransactionSchema()
                                .fromBytes(Bytes.of(1)))),
                BLSSignature.empty()),
        timely);
  }

  private SignedExecutionPayloadBid withAllInclusionListBits(
      final SignedExecutionPayloadBid signedBid) {
    final ExecutionPayloadBid bid = signedBid.getMessage();
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(bid.getSlot()).getSchemaDefinitions());
    final var schema = schemas.getExecutionPayloadBidSchema();
    final var bits = schema.getInclusionListBitsSchema();
    return schemas
        .getSignedExecutionPayloadBidSchema()
        .create(
            schema.create(
                bid.getParentBlockHash(),
                bid.getParentBlockRoot(),
                bid.getBlockHash(),
                bid.getPrevRandao(),
                bid.getFeeRecipient(),
                bid.getGasLimit(),
                bid.getBuilderIndex(),
                bid.getSlot(),
                bid.getValue(),
                bid.getExecutionPayment(),
                bid.getBlobKzgCommitments(),
                bid.getExecutionRequestsRoot(),
                bits.ofBits(IntStream.range(0, bits.getLength()).toArray())),
            signedBid.getSignature());
  }

  @TestTemplate
  void resolvesDependentRootOnlyAfterDeferredValidationCompletes() {
    final SignedExecutionPayloadBid signedExecutionPayloadBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.ONE);
    executionPayloadBidManager.onSlot(signedExecutionPayloadBid.getMessage().getSlot());
    final SafeFuture<ValidationResult> validation = new SafeFuture<>();
    when(executionPayloadBidGossipValidator.validateForGossip(
            signedExecutionPayloadBid, CURRENT_TIME))
        .thenReturn(validation);
    final ReadOnlyForkChoiceStrategy forkChoiceStrategy = mock(ReadOnlyForkChoiceStrategy.class);
    final Bytes32 root = dataStructureUtil.randomBytes32();
    when(forkChoiceStrategySupplier.get()).thenReturn(Optional.of(forkChoiceStrategy));
    when(forkChoiceStrategy.getAncestor(
            signedExecutionPayloadBid.getMessage().getParentBlockRoot(), UInt64.ZERO))
        .thenReturn(Optional.of(root));

    final SafeFuture<InternalValidationResult> result =
        executionPayloadBidManager.validateAndAddBid(
            signedExecutionPayloadBid, RemoteBidOrigin.P2P);
    verifyNoInteractions(forkChoiceStrategySupplier, forkChoiceStrategy);
    assertThat(pendingExecutionPayloadBids.size()).isZero();
    validation.complete(bidValidationResult(SAVE_FOR_FUTURE));

    assertThat(result).isCompletedWithValue(SAVE_FOR_FUTURE);
    assertThat(pendingExecutionPayloadBids.get(signedExecutionPayloadBid.hashTreeRoot()))
        .contains(
            new PendingExecutionPayloadBid(
                signedExecutionPayloadBid, Optional.of(root), CURRENT_TIME));
    verify(forkChoiceStrategy)
        .getAncestor(signedExecutionPayloadBid.getMessage().getParentBlockRoot(), UInt64.ZERO);
  }

  @TestTemplate
  void doesNotResolveDependentRootForProcessableOrDiscardedBids() {
    for (final InternalValidationResult result :
        List.of(
            ACCEPT, InternalValidationResult.IGNORE, InternalValidationResult.reject("invalid"))) {
      final SignedExecutionPayloadBid signedBid =
          createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.ONE);
      when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
          .thenReturn(SafeFuture.completedFuture(bidValidationResult(result)));
      assertThat(executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P))
          .isCompletedWithValue(result);
    }
    verifyNoInteractions(forkChoiceStrategySupplier);
  }

  @TestTemplate
  public void fallsBackToLocalSelfBuiltBidWhenCircuitBreakerIsEngaged() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final BeaconStateGloas state = stateAtSlot(slot);
    final SignedExecutionPayloadBid localBid =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(100));
    final BidForBlock localBidForBlock = new BidForBlock(localBid, UInt256.ONE, Optional.empty());

    when(executionPayloadBidCircuitBreaker.isEngaged(parentRoot, state)).thenReturn(true);
    when(bidSelector.selectBestBidForBlock(
            argThat(Optional::isPresent), eq(Optional.empty()), any(), eq(slot)))
        .thenReturn(localBidForBlock);

    final BidForBlock result =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                state,
                SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentBlockHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(result).isEqualTo(localBidForBlock);
    verify(bidSelector, never()).selectBestRemoteBid(any(), any(), any(), any(), any(), any());
  }

  @TestTemplate
  public void fallsBackToLocalSelfBuiltBidWhenNoRemoteBidIsReturned() {
    final BeaconStateGloas state = stateAtSlot(UInt64.valueOf(10));
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();

    final SignedExecutionPayloadBid localBid =
        createBid(state.getSlot(), parentRoot, parentBlockHash, UInt64.valueOf(100));
    final BidForBlock localBidForBlock = new BidForBlock(localBid, UInt256.ONE, Optional.empty());
    final SignedExecutionPayloadBid remoteBid =
        createBid(state.getSlot(), parentRoot, parentBlockHash, UInt64.valueOf(100));
    addAcceptedBid(remoteBid);

    when(bidSelector.selectBestRemoteBid(
            eq(Set.of(toRemoteBid(remoteBid))),
            eq(Collections.emptyList()),
            eq(parentRoot),
            eq(parentBlockHash),
            any(),
            any()))
        .thenReturn(Optional.empty());
    when(bidSelector.selectBestBidForBlock(
            argThat(Optional::isPresent), eq(Optional.empty()), any(), eq(state.getSlot())))
        .thenReturn(localBidForBlock);

    final BidForBlock result =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                state,
                SafeFuture.completedFuture(
                    randomGetPayloadResponse(state.getSlot(), parentBlockHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(result).isEqualTo(localBidForBlock);
  }

  @TestTemplate
  public void fallsBackToLocalSelfBuiltBidWhenRemoteBidFutureFails() {
    final BeaconStateGloas state = stateAtSlot(UInt64.valueOf(10));
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();

    final SignedExecutionPayloadBid localBid =
        createBid(state.getSlot(), parentRoot, parentBlockHash, UInt64.valueOf(100));
    final BidForBlock localBidForBlock = new BidForBlock(localBid, UInt256.ONE, Optional.empty());
    final SignedExecutionPayloadBid remoteBid =
        createBid(state.getSlot(), parentRoot, parentBlockHash, UInt64.valueOf(100));
    addAcceptedBid(remoteBid);

    when(bidSelector.selectBestRemoteBid(
            eq(Set.of(toRemoteBid(remoteBid))),
            eq(Collections.emptyList()),
            eq(parentRoot),
            eq(parentBlockHash),
            any(),
            any()))
        .thenThrow(new IllegalStateException("oopsy, bad builder"));
    when(bidSelector.selectBestBidForBlock(
            argThat(Optional::isPresent), eq(Optional.empty()), any(), eq(state.getSlot())))
        .thenReturn(localBidForBlock);

    final BidForBlock result =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                state,
                SafeFuture.completedFuture(
                    randomGetPayloadResponse(state.getSlot(), parentBlockHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(result).isEqualTo(localBidForBlock);
  }

  @TestTemplate
  public void retrievedBuilderBidsArePassedToBidSelector() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final BeaconStateGloas state = stateAtSlot(slot);
    final SignedExecutionPayloadBid builderBidRaw =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(200));
    final RemoteBid builderBid = toRemoteBid(builderBidRaw);
    final List<RemoteBid> builderBids = List.of(builderBid);
    final BidForBlock builderBidForBlock =
        new BidForBlock(builderBidRaw, UInt256.ONE, Optional.empty());

    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(builderBids));
    when(bidSelector.selectBestRemoteBid(any(), eq(builderBids), any(), any(), any(), any()))
        .thenReturn(Optional.of(builderBid));
    when(bidSelector.selectBestBidForBlock(any(), eq(Optional.of(builderBid)), any(), eq(slot)))
        .thenReturn(builderBidForBlock);

    final BidForBlock selectedBid =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                state,
                SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentBlockHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(selectedBid).isEqualTo(builderBidForBlock);
    verify(bidSelector).selectBestRemoteBid(any(), eq(builderBids), any(), any(), any(), any());
  }

  @TestTemplate
  public void p2pBidsAreNotConsideredWhenDisabled() {
    final DefaultExecutionPayloadBidManager executionPayloadBidManager =
        new DefaultExecutionPayloadBidManager(
            spec,
            executionPayloadBidGossipValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            executionPayloadBidCircuitBreaker,
            receivedExecutionPayloadBidEventsChannelPublisher,
            pendingExecutionPayloadBids,
            builderBidFetcher,
            bidSelector,
            inclusionListStore,
            forkChoiceStrategySupplier,
            false,
            timeProvider);
    executionPayloadBidManager.subscribeOperationAdded(operationAddedSubscriber);

    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final BeaconStateGloas state = stateAtSlot(slot);

    final SignedExecutionPayloadBid p2pBid =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(300));
    when(executionPayloadBidGossipValidator.validateForGossip(p2pBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));
    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(p2pBid, RemoteBidOrigin.P2P));

    // the bid is still accepted and published, but not kept for block proposal
    verify(operationAddedSubscriber).onOperationAdded(p2pBid, ACCEPT, true);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(p2pBid);
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot)).isEmpty();

    final SignedExecutionPayloadBid localCandidate =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(400));
    when(executionPayloadBidGossipValidator.validateForGossip(localCandidate, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(new ValidationResult(IGNORE, true)));
    assertThat(executionPayloadBidManager.validateAndAddBid(localCandidate, RemoteBidOrigin.P2P))
        .isCompletedWithValue(IGNORE);
    verifyNoInteractions(localBidValidator);
    verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
        .onExecutionPayloadBidValidated(localCandidate);

    final SignedExecutionPayloadBid builderBidRaw =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(200));
    final RemoteBid builderBid = toRemoteBid(builderBidRaw);
    final List<RemoteBid> builderBids = List.of(builderBid);
    final BidForBlock builderBidForBlock =
        new BidForBlock(builderBidRaw, UInt256.ONE, Optional.empty());
    when(builderBidFetcher.getBuilderBids(any(), any(), any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(builderBids));
    when(bidSelector.selectBestRemoteBid(any(), eq(builderBids), any(), any(), any(), any()))
        .thenReturn(Optional.of(builderBid));
    when(bidSelector.selectBestBidForBlock(any(), eq(Optional.of(builderBid)), any(), eq(slot)))
        .thenReturn(builderBidForBlock);

    final BidForBlock selectedBid =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                state,
                SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentBlockHash)),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(selectedBid).isEqualTo(builderBidForBlock);
    // only the builder bids are passed to the selector
    verify(bidSelector)
        .selectBestRemoteBid(eq(Set.of()), eq(builderBids), any(), any(), any(), any());
  }

  @TestTemplate
  public void selectsRemoteBidWhenLocalPayloadHasWrongParentHash() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid remoteBidRaw =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(100));
    addAcceptedBid(remoteBidRaw);
    final RemoteBid remoteBid = toRemoteBid(remoteBidRaw);
    final BidForBlock remoteBidForBlock =
        new BidForBlock(remoteBidRaw, UInt256.ONE, Optional.empty());

    when(bidSelector.selectBestRemoteBid(
            eq(Set.of(remoteBid)),
            eq(Collections.emptyList()),
            eq(parentRoot),
            eq(parentBlockHash),
            any(),
            any()))
        .thenReturn(Optional.of(remoteBid));
    when(bidSelector.selectBestBidForBlock(
            eq(Optional.empty()), eq(Optional.of(remoteBid)), any(), eq(slot)))
        .thenReturn(remoteBidForBlock);

    final BidForBlock selectedBid =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                stateAtSlot(slot),
                SafeFuture.completedFuture(
                    randomGetPayloadResponse(slot, dataStructureUtil.randomBytes32())),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(selectedBid).isEqualTo(remoteBidForBlock);
  }

  @TestTemplate
  void selectsRemoteBidWhenLocalPayloadFutureFails() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid remoteBidRaw =
        createBid(slot, parentRoot, parentBlockHash, UInt64.valueOf(100));
    addAcceptedBid(remoteBidRaw);
    final RemoteBid remoteBid = toRemoteBid(remoteBidRaw);
    final BidForBlock remoteBidForBlock =
        new BidForBlock(remoteBidRaw, UInt256.ONE, Optional.empty());

    when(bidSelector.selectBestRemoteBid(
            eq(Set.of(remoteBid)),
            eq(Collections.emptyList()),
            eq(parentRoot),
            eq(parentBlockHash),
            any(),
            any()))
        .thenReturn(Optional.of(remoteBid));
    when(bidSelector.selectBestBidForBlock(
            eq(Optional.empty()), eq(Optional.of(remoteBid)), any(), eq(slot)))
        .thenReturn(remoteBidForBlock);

    final BidForBlock selectedBid =
        SafeFutureAssert.safeJoin(
            executionPayloadBidManager.getBidForBlock(
                parentRoot,
                parentBlockHash,
                stateAtSlot(slot),
                SafeFuture.failedFuture(new RuntimeException("engine unavailable")),
                BuilderConfig.NO_OP,
                blockProductionPerformance));

    assertThat(selectedBid).isEqualTo(remoteBidForBlock);
  }

  @TestTemplate
  void selectsRemoteBidWhenLocalPayloadCannotBeConvertedToBid() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid remoteBidRaw =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(100));
    final RemoteBid remoteBid = toRemoteBid(remoteBidRaw);
    final BidForBlock remoteBidForBlock =
        new BidForBlock(remoteBidRaw, UInt256.ONE, Optional.empty());
    addAcceptedBid(remoteBidRaw);
    when(bidSelector.selectBestRemoteBid(any(), any(), any(), any(), any(), any()))
        .thenReturn(Optional.of(remoteBid));
    when(bidSelector.selectBestBidForBlock(
            eq(Optional.empty()), eq(Optional.of(remoteBid)), any(), eq(slot)))
        .thenReturn(remoteBidForBlock);
    final GetPayloadResponse payloadWithoutBlobs =
        new GetPayloadResponse(
            dataStructureUtil.randomExecutionPayload(
                slot, builder -> builder.parentHash(parentHash)),
            UInt256.ONE);

    final SafeFuture<BidForBlock> result =
        executionPayloadBidManager.getBidForBlock(
            parentRoot,
            parentHash,
            stateAtSlot(slot),
            SafeFuture.completedFuture(payloadWithoutBlobs),
            BuilderConfig.NO_OP,
            blockProductionPerformance);

    assertThat(result).isCompletedWithValue(remoteBidForBlock);
  }

  @TestTemplate
  void ordinaryGossipResultsDoNotRunLocalValidation() {
    for (final InternalValidationResult result :
        List.of(ACCEPT, IGNORE, InternalValidationResult.reject("invalid"), SAVE_FOR_FUTURE)) {
      final SignedExecutionPayloadBid signedBid =
          createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
      when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
          .thenReturn(SafeFuture.completedFuture(bidValidationResult(result)));
      assertThat(executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P))
          .isCompletedWithValue(result);
    }
    verifyNoInteractions(localBidValidator);
  }

  @TestTemplate
  public void validatesGossipBidAtItsArrivalTimestamp() {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    final UInt64 receivedAtMillis = UInt64.valueOf(1_234);

    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, receivedAtMillis))
        .thenReturn(
            SafeFuture.completedFuture(bidValidationResult(InternalValidationResult.IGNORE)));

    assertThat(
            executionPayloadBidManager.validateAndAddBid(
                signedBid, RemoteBidOrigin.P2P, Optional.of(receivedAtMillis)))
        .isCompletedWithValue(InternalValidationResult.IGNORE);
    verify(executionPayloadBidGossipValidator).validateForGossip(signedBid, receivedAtMillis);
  }

  @TestTemplate
  public void validatesBidWithoutArrivalTimestampAtTheCurrentTime() {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));

    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    assertThat(executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER))
        .isCompletedWithValue(ACCEPT);
    verify(executionPayloadBidGossipValidator).validateForGossip(signedBid, CURRENT_TIME);
  }

  @TestTemplate
  public void retriesBidSavedForFutureWithItsOriginalReceiptTime() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    final UInt64 receivedAtMillis = UInt64.valueOf(1_234);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, receivedAtMillis))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));
    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(
            signedBid, RemoteBidOrigin.P2P, Optional.of(receivedAtMillis)));

    timeProvider.advanceTimeByMillis(50);
    executionPayloadBidManager.onSlot(slot);

    verify(executionPayloadBidGossipValidator, times(2))
        .validateForGossip(signedBid, receivedAtMillis);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  public void doesNotStoreBidWhenValidationDoesNotAccept() {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));

    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(
            SafeFuture.completedFuture(
                bidValidationResult(InternalValidationResult.reject("nope"))));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));

    verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
        .onExecutionPayloadBidValidated(signedBid);
    verifyNoInteractions(operationAddedSubscriber);
  }

  @TestTemplate
  public void acceptedBuilderBidNotifiesSubscriberAsLocal() {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER));

    verify(operationAddedSubscriber).onOperationAdded(signedBid, ACCEPT, false);
  }

  @TestTemplate
  public void acceptedP2pBidNotifiesSubscriberAsFromNetwork() {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));

    verify(operationAddedSubscriber).onOperationAdded(signedBid, ACCEPT, true);
  }

  @TestTemplate
  public void validationFutureCompletesAfterAcceptanceIsProcessed() throws InterruptedException {
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    final SafeFuture<ValidationResult> validationFuture = new SafeFuture<>();
    final CountDownLatch processingStarted = new CountDownLatch(1);
    final CountDownLatch continueProcessing = new CountDownLatch(1);
    executionPayloadBidManager.subscribeOperationAdded(
        (operation, validationStatus, fromNetwork) -> {
          processingStarted.countDown();
          try {
            continueProcessing.await();
          } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
          }
        });
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(validationFuture);

    final SafeFuture<InternalValidationResult> result =
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER);
    final Thread validationThread =
        new Thread(() -> validationFuture.complete(bidValidationResult(ACCEPT)));
    validationThread.start();

    try {
      assertThat(processingStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(result).isNotDone();
    } finally {
      continueProcessing.countDown();
      validationThread.join();
    }
    assertThat(result).isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  public void onSlotRetriesBidSavedForFuture() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER));
    assertThat(
            pendingExecutionPayloadBids
                .get(signedBid.hashTreeRoot())
                .map(PendingExecutionPayloadBid::signedBid))
        .contains(signedBid);
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot)).isEmpty();
    verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
        .onExecutionPayloadBidValidated(signedBid);

    executionPayloadBidManager.onSlot(slot);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
    verify(operationAddedSubscriber).onOperationAdded(signedBid, ACCEPT, false);
  }

  @TestTemplate
  public void onSlotKeepsBidPendingWhenRetryIsStillForFuture() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onSlot(slot);
    executionPayloadBidManager.onSlot(slot);

    verify(executionPayloadBidGossipValidator, times(3)).validateForGossip(signedBid, CURRENT_TIME);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
    verify(operationAddedSubscriber).onOperationAdded(signedBid, ACCEPT, false);
    verify(operationAddedSubscriber, never()).onOperationAdded(signedBid, ACCEPT, true);
  }

  @TestTemplate
  public void retriesPendingBidsFromHighestToLowestValue() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentBlockRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final UInt64 builderIndex = UInt64.ONE;
    final SignedExecutionPayloadBid lowBid =
        createBid(slot, parentBlockRoot, parentBlockHash, UInt64.valueOf(100), builderIndex);
    final SignedExecutionPayloadBid midBid =
        createBid(slot, parentBlockRoot, parentBlockHash, UInt64.valueOf(200), builderIndex);
    final SignedExecutionPayloadBid highBid =
        createBid(slot, parentBlockRoot, parentBlockHash, UInt64.valueOf(300), builderIndex);
    executionPayloadBidManager.onSlot(slot);

    // Queue the bids in an order that is neither the expected retry order nor its reverse
    for (final SignedExecutionPayloadBid signedBid : List.of(midBid, lowBid, highBid)) {
      when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
          .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
          .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));
      SafeFutureAssert.safeJoin(
          executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    }
    assertThat(pendingExecutionPayloadBids.size()).isEqualTo(3);
    clearInvocations(executionPayloadBidGossipValidator);

    executionPayloadBidManager.onSlot(slot);

    final InOrder inOrder = inOrder(executionPayloadBidGossipValidator);
    inOrder.verify(executionPayloadBidGossipValidator).validateForGossip(highBid, CURRENT_TIME);
    inOrder.verify(executionPayloadBidGossipValidator).validateForGossip(midBid, CURRENT_TIME);
    inOrder.verify(executionPayloadBidGossipValidator).validateForGossip(lowBid, CURRENT_TIME);
    inOrder.verifyNoMoreInteractions();
  }

  @TestTemplate
  public void builderSubmittedPendingP2pBidIsPublishedWhenAccepted() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER));
    executionPayloadBidManager.onSlot(slot);

    verify(operationAddedSubscriber).onOperationAdded(signedBid, ACCEPT, false);
    verify(operationAddedSubscriber, never()).onOperationAdded(signedBid, ACCEPT, true);
  }

  @TestTemplate
  public void onSlotDropsPendingBidsForPriorSlots() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onSlot(slot.plus(1));

    verify(executionPayloadBidGossipValidator).validateForGossip(signedBid, CURRENT_TIME);
    verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  public void ignoredRetryIsNotRetained() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(
            SafeFuture.completedFuture(bidValidationResult(InternalValidationResult.IGNORE)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onSlot(slot);
    executionPayloadBidManager.onSlot(slot);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot)).isEmpty();
    verifyNoInteractions(
        operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
  }

  @TestTemplate
  public void rejectedRetryIsNotRetained() {
    final UInt64 slot = UInt64.valueOf(10);
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(
            SafeFuture.completedFuture(
                bidValidationResult(InternalValidationResult.reject("invalid"))));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER));
    executionPayloadBidManager.onSlot(slot);
    executionPayloadBidManager.onSlot(slot);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
  }

  @TestTemplate
  public void proposerPreferencesRetryBidsForMatchingSlotAndDependentRoot() {
    final SignedProposerPreferences randomPreferences =
        dataStructureUtil.randomSignedProposerPreferences();
    final SignedProposerPreferences preferences =
        randomPreferences
            .getSchema()
            .create(
                randomPreferences
                    .getMessage()
                    .getSchema()
                    .create(
                        dependentRoot,
                        randomPreferences.getMessage().getProposalSlot(),
                        randomPreferences.getMessage().getValidatorIndex(),
                        randomPreferences.getMessage().getFeeRecipient(),
                        randomPreferences.getMessage().getTargetGasLimit()),
                randomPreferences.getSignature());
    final UInt64 slot = preferences.getMessage().getProposalSlot();
    final SignedExecutionPayloadBid signedBid =
        createBid(slot, dataStructureUtil.randomBytes32(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(slot);
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.BUILDER));
    executionPayloadBidManager.onOperationAdded(preferences, ACCEPT, true);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  public void importedParentBlockRetriesMatchingBid() {
    final SignedBeaconBlock parentBlock = dataStructureUtil.randomSignedBeaconBlock(9);
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), parentBlock.getRoot(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(signedBid.getMessage().getSlot());
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onBlockImported(parentBlock, false);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    verify(executionPayloadBidCircuitBreaker).observeImportedBlock(parentBlock);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  public void importedParentExecutionPayloadRetriesMatchingBid() {
    final SignedBeaconBlock parentBlock = dataStructureUtil.randomSignedBeaconBlock(9);
    final SignedExecutionPayloadEnvelope executionPayload =
        dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(parentBlock);
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), parentBlock.getRoot(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(signedBid.getMessage().getSlot());
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onExecutionPayloadImported(executionPayload, false);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  public void overlappingDependencyEventsDoNotRetryOnePendingBidTwice() {
    final SignedBeaconBlock parentBlock = dataStructureUtil.randomSignedBeaconBlock(9);
    final SignedExecutionPayloadEnvelope executionPayload =
        dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(parentBlock);
    final SignedExecutionPayloadBid signedBid =
        createBid(UInt64.valueOf(10), parentBlock.getRoot(), UInt64.valueOf(100));
    executionPayloadBidManager.onSlot(signedBid.getMessage().getSlot());
    final SafeFuture<ValidationResult> retryResult = new SafeFuture<>();
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(SAVE_FOR_FUTURE)))
        .thenReturn(retryResult);

    SafeFutureAssert.safeJoin(
        executionPayloadBidManager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
    executionPayloadBidManager.onBlockImported(parentBlock, false);
    executionPayloadBidManager.onExecutionPayloadImported(executionPayload, false);

    verify(executionPayloadBidGossipValidator, times(2)).validateForGossip(signedBid, CURRENT_TIME);
    retryResult.complete(bidValidationResult(ACCEPT));
    verify(receivedExecutionPayloadBidEventsChannelPublisher)
        .onExecutionPayloadBidValidated(signedBid);
  }

  @TestTemplate
  void higherBidReplacesEarlierRevision() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid first =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(100), UInt64.ONE);
    final SignedExecutionPayloadBid higher =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200), UInt64.ONE);
    addAcceptedBid(first);
    addAcceptedBid(higher);

    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot))
        .containsExactly(toRemoteBid(higher));
    verify(operationAddedSubscriber).onOperationAdded(first, ACCEPT, true);
    verify(operationAddedSubscriber).onOperationAdded(higher, ACCEPT, true);
  }

  @TestTemplate
  void keepsHighestBidsSeparatelyForEachBuilderSlotAndParent() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid original =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(100), UInt64.ONE);
    final SignedExecutionPayloadBid otherBuilder =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200), UInt64.valueOf(2));
    final SignedExecutionPayloadBid otherParentRoot =
        createBid(
            slot, dataStructureUtil.randomBytes32(), parentHash, UInt64.valueOf(300), UInt64.ONE);
    final SignedExecutionPayloadBid otherParentHash =
        createBid(
            slot, parentRoot, dataStructureUtil.randomBytes32(), UInt64.valueOf(400), UInt64.ONE);
    final SignedExecutionPayloadBid nextSlot =
        createBid(slot.plus(1), parentRoot, parentHash, UInt64.valueOf(500), UInt64.ONE);
    final SignedExecutionPayloadBid replacement =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(600), UInt64.ONE);

    for (final SignedExecutionPayloadBid bid :
        List.of(original, otherBuilder, otherParentRoot, otherParentHash, nextSlot, replacement)) {
      addAcceptedBid(bid);
    }

    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot))
        .containsExactlyInAnyOrder(
            toRemoteBid(replacement),
            toRemoteBid(otherBuilder),
            toRemoteBid(otherParentRoot),
            toRemoteBid(otherParentHash));
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot.plus(1)))
        .containsExactly(toRemoteBid(nextSlot));

    executionPayloadBidManager.onSlot(slot.plus(1));
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot)).isEmpty();
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot.plus(1)))
        .containsExactly(toRemoteBid(nextSlot));
  }

  @TestTemplate
  void lowerBidCompletingValidationLaterDoesNotReplaceHigherBid() {
    final UInt64 slot = UInt64.valueOf(10);
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentHash = dataStructureUtil.randomBytes32();
    final SignedExecutionPayloadBid lower =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(100), UInt64.ONE);
    final SignedExecutionPayloadBid higher =
        createBid(slot, parentRoot, parentHash, UInt64.valueOf(200), UInt64.ONE);
    final SafeFuture<ValidationResult> lowerValidation = new SafeFuture<>();
    final SafeFuture<ValidationResult> higherValidation = new SafeFuture<>();
    when(executionPayloadBidGossipValidator.validateForGossip(lower, CURRENT_TIME))
        .thenReturn(lowerValidation);
    when(executionPayloadBidGossipValidator.validateForGossip(higher, CURRENT_TIME))
        .thenReturn(higherValidation);
    final SafeFuture<InternalValidationResult> lowerResult =
        executionPayloadBidManager.validateAndAddBid(lower, RemoteBidOrigin.P2P);
    final SafeFuture<InternalValidationResult> higherResult =
        executionPayloadBidManager.validateAndAddBid(higher, RemoteBidOrigin.P2P);
    assertThat(lowerResult).isNotDone();
    assertThat(higherResult).isNotDone();

    higherValidation.complete(bidValidationResult(ACCEPT));
    assertThat(higherResult).isCompletedWithValue(ACCEPT);
    lowerValidation.complete(bidValidationResult(ACCEPT));
    assertThat(lowerResult).isCompletedWithValue(ACCEPT);

    assertThat(executionPayloadBidManager.getP2PBidsForSlot(slot))
        .containsExactly(toRemoteBid(higher));
    verify(operationAddedSubscriber).onOperationAdded(lower, ACCEPT, true);
    verify(operationAddedSubscriber).onOperationAdded(higher, ACCEPT, true);
  }

  @TestTemplate
  public void onSlotPrunesP2PBidsForPriorSlots() {
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentBlockHash = dataStructureUtil.randomBytes32();
    final UInt64 currentSlot = UInt64.valueOf(10);

    final SignedExecutionPayloadBid staleBid =
        createBid(currentSlot.minus(1), parentRoot, parentBlockHash, UInt64.valueOf(500));
    final SignedExecutionPayloadBid currentSlotBid =
        createBid(currentSlot, parentRoot, parentBlockHash, UInt64.valueOf(200));
    final SignedExecutionPayloadBid nextSlotBid =
        createBid(currentSlot.plus(1), parentRoot, parentBlockHash, UInt64.valueOf(300));

    addAcceptedBid(staleBid);
    addAcceptedBid(currentSlotBid);
    addAcceptedBid(nextSlotBid);

    assertThat(executionPayloadBidManager.getP2PBidsForSlot(staleBid.getMessage().getSlot()))
        .containsExactly(toRemoteBid(staleBid));

    executionPayloadBidManager.onSlot(currentSlot);

    assertThat(executionPayloadBidManager.getP2PBidsForSlot(staleBid.getMessage().getSlot()))
        .isEmpty();
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(currentSlotBid.getMessage().getSlot()))
        .containsExactly(toRemoteBid(currentSlotBid));
    assertThat(executionPayloadBidManager.getP2PBidsForSlot(nextSlotBid.getMessage().getSlot()))
        .containsExactly(toRemoteBid(nextSlotBid));
  }

  @TestTemplate
  public void observeImportedBlocksForCircuitBreakerBuilderTracking() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(10);

    executionPayloadBidManager.onBlockImported(block, false);

    verify(executionPayloadBidCircuitBreaker).observeImportedBlock(block);
  }

  @Nested
  @TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
  class ConnectedProposer {
    private final UInt64 slot = UInt64.valueOf(10);
    private final UInt64 gasLimit = UInt64.valueOf(60_000_000);
    private SignedBeaconBlock parentBlock;
    private Bytes32 parentRoot;
    private Bytes32 parentHash;
    private Bytes32 randao;
    private final GossipValidationHelper helper = mock(GossipValidationHelper.class);
    private final ProposerPreferencesManager preferencesManager =
        mock(ProposerPreferencesManager.class);
    private final ValidatorIsConnectedProvider connectedProvider =
        mock(ValidatorIsConnectedProvider.class);
    private ExecutionPayloadBidValidator localValidator;
    private ExecutionPayloadBidGossipValidator gossipValidator;
    private DefaultExecutionPayloadBidManager manager;
    private ProposerPreferences preferences;

    private Optional<BeaconState> parentState;

    @BeforeEach
    void setupValidator() {
      parentBlock = dataStructureUtil.randomSignedBeaconBlock(9);
      parentRoot = parentBlock.getRoot();
      parentHash = dataStructureUtil.randomBytes32();
      randao = dataStructureUtil.randomBytes32();
      localValidator =
          spy(
              new ExecutionPayloadBidValidator(
                  spec, helper, preferencesManager, inclusionListStore));
      gossipValidator =
          spy(
              new ExecutionPayloadBidGossipValidator(
                  helper, preferencesManager, localValidator, 1, inclusionListStore));
      manager =
          new DefaultExecutionPayloadBidManager(
              spec,
              gossipValidator,
              localValidator,
              connectedProvider,
              executionPayloadBidCircuitBreaker,
              receivedExecutionPayloadBidEventsChannelPublisher,
              pendingExecutionPayloadBids,
              builderBidFetcher,
              bidSelector,
              inclusionListStore,
              forkChoiceStrategySupplier,
              true,
              timeProvider);
      preferences =
          SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions())
              .getProposerPreferencesSchema()
              .create(
                  dataStructureUtil.randomBytes32(),
                  slot,
                  UInt64.valueOf(5),
                  dataStructureUtil.randomEth1Address(),
                  gasLimit);
      final BeaconStateGloas state =
          BeaconStateGloas.required(
              stateAtSlot(slot.decrement())
                  .updated(
                      mutableState -> {
                        final MutableBeaconStateGloas gloas =
                            MutableBeaconStateGloas.required(mutableState);
                        gloas.getBuilders().clear();
                        for (int i = 0; i < 2; i++) {
                          gloas
                              .getBuilders()
                              .append(
                                  dataStructureUtil
                                      .builderBuilder()
                                      .version(PAYLOAD_BUILDER_VERSION)
                                      .build());
                        }
                      }));
      when(helper.isSlotCurrentOrNext(slot)).thenReturn(true);
      when(helper.isPreviousSlotPayloadAttestationDeadlineReached(any(), any())).thenReturn(true);
      when(helper.getSlotForBlockRoot(parentRoot)).thenReturn(Optional.of(slot.decrement()));
      when(helper.isWithinParentProposerLookahead(slot, slot.decrement())).thenReturn(true);
      when(helper.getShufflingDependentRoot(parentRoot, slot))
          .thenReturn(Optional.of(preferences.getDependentRoot()));
      when(preferencesManager.getProposerPreferences(slot, preferences.getDependentRoot()))
          .thenReturn(Optional.of(preferences));
      when(connectedProvider.isValidatorConnected(5, slot)).thenReturn(true);
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.of(gasLimit));
      when(helper.isBidCompatibleWithHead(any())).thenReturn(true);
      parentState = Optional.of(state);
      when(helper.getInclusionListKey(any(), any(), any()))
          .thenAnswer(
              invocation ->
                  new SlotAndBlockRoot(
                      invocation.<UInt64>getArgument(2).decrement(),
                      preferences.getDependentRoot()));
      when(helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot))
          .thenReturn(SafeFuture.completedFuture(parentState));
      when(helper.getRandaoMixForCurrentEpoch(state, slot)).thenReturn(randao);
      when(helper.isActiveBuilder(any(), eq(state), eq(slot))).thenReturn(true);
      when(helper.getBuilderBidLimit(any(), eq(state), eq(slot))).thenReturn(UInt64.ONE);
      when(helper.builderHasEnoughBalanceForBid(any(), any(), eq(state), eq(slot)))
          .thenReturn(true);
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), eq(state)))
          .thenReturn(true);
      manager.subscribeOperationAdded(operationAddedSubscriber);
      manager.onSlot(slot);
    }

    @TestTemplate
    void disconnectedProposerSkipsLocalValidation() {
      final SignedExecutionPayloadBid first = validBid(100, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      when(connectedProvider.isValidatorConnected(5, slot)).thenReturn(false);
      when(connectedProvider.isValidatorConnected(0, slot)).thenReturn(true);
      when(connectedProvider.isValidatorConnected(5, slot.plus(1))).thenReturn(true);
      clearInvocations(
          helper, operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);

      assertThat(manager.validateAndAddBid(validBid(200, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
      verify(helper, never()).isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
    }

    @TestTemplate
    void localValidationDoesNotRetainBidOvertakenByGossip() {
      final SignedExecutionPayloadBid first = validBid(100, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SafeFuture<Optional<BeaconState>> parentState =
          helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot);
      final SafeFuture<Optional<BeaconState>> localState = new SafeFuture<>();
      when(helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot))
          .thenReturn(parentState)
          .thenReturn(localState);
      final SignedExecutionPayloadBid candidate = validBid(200, 0);
      final SafeFuture<InternalValidationResult> result =
          manager.validateAndAddBid(candidate, RemoteBidOrigin.P2P);
      assertThat(result).isNotDone();
      when(helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot))
          .thenReturn(parentState);
      final SignedExecutionPayloadBid higher = validBid(300, 1);
      assertThat(manager.validateAndAddBid(higher, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);

      assertThat(parentState.thenAccept(localState::complete)).isCompleted();

      assertThat(result).isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot))
          .containsExactlyInAnyOrder(toRemoteBid(first), toRemoteBid(higher));
      verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
          .onExecutionPayloadBidValidated(candidate);
      verify(operationAddedSubscriber, never())
          .onOperationAdded(eq(candidate), any(), anyBoolean());
    }

    @TestTemplate
    void subIncrementLocalDeferralRetriesWithoutAnnouncing() {
      when(helper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.valueOf(2));
      final SignedExecutionPayloadBid first = validBid(1000, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      final SignedExecutionPayloadBid candidate = validBid(1001, 0);
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.empty());

      assertThat(manager.validateAndAddBid(candidate, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(pendingExecutionPayloadBids.size()).isEqualTo(1);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.of(gasLimit));

      manager.onSlot(slot);

      assertThat(pendingExecutionPayloadBids.size()).isZero();
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(candidate));
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      assertThat(manager.validateAndAddBid(validBid(1010, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
    }

    @TestTemplate
    void localDeferralsPreserveReceiptTimeAndIsolationAcrossRetryEvents() {
      when(helper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.valueOf(2));
      final SignedExecutionPayloadBid first = validBid(1000, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      final SignedExecutionPayloadBid candidate = validBid(1001, 0);
      final UInt64 receivedAtMillis = UInt64.valueOf(1_234);
      final ReadOnlyForkChoiceStrategy forkChoiceStrategy = mock(ReadOnlyForkChoiceStrategy.class);
      when(forkChoiceStrategySupplier.get()).thenReturn(Optional.of(forkChoiceStrategy));
      when(forkChoiceStrategy.getAncestor(parentRoot, UInt64.ZERO))
          .thenReturn(Optional.of(preferences.getDependentRoot()));
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.empty());
      final PendingExecutionPayloadBid expectedPending =
          new PendingExecutionPayloadBid(
              candidate, Optional.of(preferences.getDependentRoot()), receivedAtMillis, true);

      assertThat(
              manager.validateAndAddBid(
                  candidate, RemoteBidOrigin.P2P, Optional.of(receivedAtMillis)))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(pendingExecutionPayloadBids.get(candidate.hashTreeRoot()))
          .contains(expectedPending);
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);

      final SchemaDefinitionsGloas schemas =
          SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
      final SignedProposerPreferences signedPreferences =
          schemas
              .getSignedProposerPreferencesSchema()
              .create(preferences, dataStructureUtil.randomSignature());
      final SignedExecutionPayloadEnvelope parentPayload =
          dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(parentBlock);
      final List<Runnable> retryEvents =
          List.of(
              () -> manager.onSlot(slot),
              () -> manager.onOperationAdded(signedPreferences, ACCEPT, true),
              () -> manager.onBlockImported(parentBlock, false),
              () -> manager.onExecutionPayloadImported(parentPayload, false));

      for (final Runnable retry : retryEvents) {
        clearInvocations(gossipValidator, localValidator);
        timeProvider.advanceTimeByMillis(50);
        retry.run();

        assertThat(pendingExecutionPayloadBids.size()).isEqualTo(1);
        assertThat(pendingExecutionPayloadBids.get(candidate.hashTreeRoot()))
            .contains(expectedPending);
        assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
        verify(localValidator).validate(candidate, receivedAtMillis);
        verify(gossipValidator, never()).validateForGossip(any(), any());
        verify(gossipValidator, never()).validate(any(), any());
        verifyNoInteractions(
            operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      }

      clearInvocations(gossipValidator, localValidator);
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.of(gasLimit));
      timeProvider.advanceTimeByMillis(50);
      manager.onExecutionPayloadImported(parentPayload, false);

      assertThat(pendingExecutionPayloadBids.size()).isZero();
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(candidate));
      verify(localValidator).validate(candidate, receivedAtMillis);
      verify(gossipValidator, never()).validateForGossip(any(), any());
      verify(gossipValidator, never()).validate(any(), any());
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      assertThat(manager.validateAndAddBid(validBid(1010, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
    }

    @TestTemplate
    void localDeferralDoesNotReenterGossipAfterHighestBidEviction() {
      when(helper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.valueOf(2));
      final SignedExecutionPayloadBid first = validBid(1000, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid candidate = validBid(1001, 0);
      final UInt64 receivedAtMillis = UInt64.valueOf(1_234);
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.empty());
      assertThat(
              manager.validateAndAddBid(
                  candidate, RemoteBidOrigin.P2P, Optional.of(receivedAtMillis)))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(pendingExecutionPayloadBids.size()).isEqualTo(1);
      assertThat(pendingExecutionPayloadBids.get(candidate.hashTreeRoot()))
          .hasValueSatisfying(
              pending -> {
                assertThat(pending.receivedAtMillis()).isEqualTo(receivedAtMillis);
                assertThat(pending.localOnly()).isTrue();
              });
      verify(gossipValidator).validateForGossip(candidate, receivedAtMillis);
      verify(localValidator).validate(candidate, receivedAtMillis);

      final SafeFuture<Optional<BeaconState>> parentState =
          helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot);
      for (int i = 0; i < HIGHEST_BID_SET_SIZE; i++) {
        final Bytes32 otherRoot = dataStructureUtil.randomBytes32();
        final Bytes32 otherHash = dataStructureUtil.randomBytes32();
        when(helper.getSlotForBlockRoot(otherRoot)).thenReturn(Optional.of(slot.decrement()));
        when(helper.getShufflingDependentRoot(otherRoot, slot))
            .thenReturn(Optional.of(preferences.getDependentRoot()));
        when(helper.getGasLimitForExecutionPayload(otherRoot, otherHash))
            .thenReturn(Optional.of(gasLimit));
        when(helper.getParentStateInBlockEpoch(slot.decrement(), otherRoot, slot))
            .thenReturn(parentState);
        assertThat(
                manager.validateAndAddBid(
                    validBid(2000, 0, otherHash, otherRoot), RemoteBidOrigin.P2P))
            .isCompletedWithValue(ACCEPT);
      }
      clearInvocations(
          gossipValidator,
          localValidator,
          operationAddedSubscriber,
          receivedExecutionPayloadBidEventsChannelPublisher);
      when(helper.getGasLimitForExecutionPayload(parentRoot, parentHash))
          .thenReturn(Optional.of(gasLimit));

      timeProvider.advanceTimeByMillis(50);
      manager.onSlot(slot);

      assertThat(pendingExecutionPayloadBids.size()).isZero();
      assertThat(manager.getP2PBidsForSlot(slot)).contains(toRemoteBid(candidate));
      verify(localValidator).validate(candidate, receivedAtMillis);
      verify(gossipValidator, never()).validateForGossip(any(), any());
      verify(gossipValidator, never()).validate(any(), any());
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      assertThat(manager.validateAndAddBid(validBid(1010, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
    }

    @TestTemplate
    void localValidationFailureDoesNotFailGossip() {
      final SignedExecutionPayloadBid first = validBid(100, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      final SafeFuture<Optional<BeaconState>> parentState =
          helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot);
      when(helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot))
          .thenReturn(parentState)
          .thenReturn(
              SafeFuture.failedFuture(new IllegalStateException("local state lookup failed")));

      assertThat(manager.validateAndAddBid(validBid(200, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
    }

    @TestTemplate
    void retainsOverLimitBidWithoutGossiping() {
      final SignedExecutionPayloadBid first = validBid(100, 0);
      final SignedExecutionPayloadBid localOnly = validBid(200, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);

      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(result -> result.code() == IGNORE.code());
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(localOnly));
      verifyNoInteractions(operationAddedSubscriber);
      verifyNoInteractions(receivedExecutionPayloadBidEventsChannelPublisher);

      final RemoteBid remoteBid = toRemoteBid(localOnly);
      final BidForBlock selected = new BidForBlock(localOnly, UInt256.ONE, Optional.empty());
      when(bidSelector.selectBestRemoteBid(any(), any(), any(), any(), any(), any()))
          .thenReturn(Optional.of(remoteBid));
      when(bidSelector.selectBestBidForBlock(any(), eq(Optional.of(remoteBid)), any(), eq(slot)))
          .thenReturn(selected);
      assertThat(
              manager.getBidForBlock(
                  parentRoot,
                  parentHash,
                  stateAtSlot(slot),
                  SafeFuture.completedFuture(randomGetPayloadResponse(slot, parentHash)),
                  BuilderConfig.NO_OP,
                  blockProductionPerformance))
          .isCompletedWithValue(selected);
      verify(bidSelector)
          .selectBestRemoteBid(
              argThat(bids -> bids.contains(remoteBid)),
              any(),
              eq(parentRoot),
              eq(parentHash),
              any(),
              any());
    }

    @TestTemplate
    void localOnlyBidDoesNotSuppressAnotherBuildersGossipBid() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid localOnly = validBid(200, 0);
      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P)).isCompleted();
      final SignedExecutionPayloadBid otherBuilder = validBid(150, 1);

      assertThat(manager.validateAndAddBid(otherBuilder, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      assertThat(manager.getP2PBidsForSlot(slot))
          .containsExactlyInAnyOrder(toRemoteBid(localOnly), toRemoteBid(otherBuilder));
      verify(operationAddedSubscriber).onOperationAdded(otherBuilder, ACCEPT, true);
    }

    @TestTemplate
    void lowerOrEqualLocalOnlyRevisionDoesNotReplaceHighestBid() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid highest = validBid(300, 0);
      assertThat(manager.validateAndAddBid(highest, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);

      for (final long value : new long[] {200, 300}) {
        final SignedExecutionPayloadBid revision = validBid(value, 0);
        assertThat(manager.validateAndAddBid(revision, RemoteBidOrigin.P2P))
            .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
        assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(highest));
      }
      verifyNoInteractions(operationAddedSubscriber);
    }

    @TestTemplate
    void subIncrementBidDoesNotConsumeGossipAllowance() {
      when(helper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.valueOf(2));
      assertThat(manager.validateAndAddBid(validBid(1000, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid localOnly = validBid(1001, 0);
      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(result -> result.code() == IGNORE.code());
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(localOnly));
      verify(operationAddedSubscriber, never())
          .onOperationAdded(eq(localOnly), any(), anyBoolean());
      verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
          .onExecutionPayloadBidValidated(localOnly);

      final SignedExecutionPayloadBid gossipEligible = validBid(1010, 0);
      assertThat(manager.validateAndAddBid(gossipEligible, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(gossipEligible));
    }

    @TestTemplate
    void localOnlyRetryIsNotPublished() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid localOnly = validBid(200, 0);
      when(preferencesManager.getProposerPreferences(slot, preferences.getDependentRoot()))
          .thenReturn(Optional.empty());
      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(result -> result.code() == SAVE_FOR_FUTURE.code());
      assertThat(manager.getP2PBidsForSlot(slot)).doesNotContain(toRemoteBid(localOnly));
      verify(receivedExecutionPayloadBidEventsChannelPublisher, never())
          .onExecutionPayloadBidValidated(localOnly);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      when(preferencesManager.getProposerPreferences(slot, preferences.getDependentRoot()))
          .thenReturn(Optional.of(preferences));

      manager.onSlot(slot);

      assertThat(pendingExecutionPayloadBids.size()).isZero();
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(localOnly));
      verifyNoInteractions(operationAddedSubscriber);
      verifyNoInteractions(receivedExecutionPayloadBidEventsChannelPublisher);
      manager.onSlot(slot.plus(1));
      assertThat(manager.getP2PBidsForSlot(slot)).isEmpty();
    }

    @TestTemplate
    void invalidOverLimitBidIsRejectedAndNotStored() {
      final SignedExecutionPayloadBid first = validBid(100, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any()))
          .thenReturn(false);
      final SignedExecutionPayloadBid invalid = validBid(200, 0);

      assertThat(manager.validateAndAddBid(invalid, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isReject);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
    }

    @TestTemplate
    void invalidSubIncrementBidIsRejectedAndNotStored() {
      when(helper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.valueOf(2));
      final SignedExecutionPayloadBid first = validBid(1000, 0);
      assertThat(manager.validateAndAddBid(first, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      clearInvocations(operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
      when(helper.getRandaoMixForCurrentEpoch(any(), eq(slot)))
          .thenReturn(dataStructureUtil.randomBytes32());
      final SignedExecutionPayloadBid invalid = validBid(1001, 0);

      assertThat(manager.validateAndAddBid(invalid, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isReject);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(first));
      verifyNoInteractions(
          operationAddedSubscriber, receivedExecutionPayloadBidEventsChannelPublisher);
    }

    @TestTemplate
    void locallyIgnoredBidKeepsGossipIgnore() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      when(helper.builderHasEnoughBalanceForBid(any(), any(), any(), any())).thenReturn(false);

      assertThat(manager.validateAndAddBid(validBid(200, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    }

    @TestTemplate
    void stopsLocalValidationOnceLocalOnlyBidLimitIsReached() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      SignedExecutionPayloadBid lastRetained = null;
      for (int i = 1; i <= MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT; i++) {
        lastRetained = validBid(200 + i, 0);
        assertThat(manager.validateAndAddBid(lastRetained, RemoteBidOrigin.P2P))
            .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      }
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(lastRetained));
      clearInvocations(helper);

      assertThat(manager.validateAndAddBid(validBid(1000, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(lastRetained));
      verify(helper, never()).isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());

      // the limit is per builder and parent
      final SignedExecutionPayloadBid otherBuilder = validBid(150, 1);
      assertThat(manager.validateAndAddBid(otherBuilder, RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SignedExecutionPayloadBid otherBuilderLocalOnly = validBid(2000, 1);
      assertThat(manager.validateAndAddBid(otherBuilderLocalOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot))
          .containsExactlyInAnyOrder(toRemoteBid(lastRetained), toRemoteBid(otherBuilderLocalOnly));
    }

    @TestTemplate
    void rejectedBidsDoNotConsumeLocalOnlyBidLimit() {
      assertThat(manager.validateAndAddBid(validBid(100, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any()))
          .thenReturn(false);
      for (int i = 1; i <= MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT; i++) {
        assertThat(manager.validateAndAddBid(validBid(200 + i, 0), RemoteBidOrigin.P2P))
            .isCompletedWithValueMatching(InternalValidationResult::isReject);
      }
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any()))
          .thenReturn(true);
      final SignedExecutionPayloadBid localOnly = validBid(1000, 0);

      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(localOnly));
    }

    @TestTemplate
    void localOnlyBidLimitCoversBidsStillBeingValidated() {
      assertThat(manager.validateAndAddBid(validBid(10_000, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SafeFuture<Optional<BeaconState>> stateFuture = pendingParentState();
      clearInvocations(helper);

      // below the minimum increment, so each bid goes straight to local validation
      final List<SafeFuture<InternalValidationResult>> results = new ArrayList<>();
      for (int i = 1; i <= MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT + 5; i++) {
        results.add(manager.validateAndAddBid(validBid(10_000 + i, 0), RemoteBidOrigin.P2P));
      }
      stateFuture.complete(parentState);

      assertThat(results)
          .allSatisfy(
              result ->
                  assertThat(result)
                      .isCompletedWithValueMatching(InternalValidationResult::isIgnore));
      verify(helper, times(MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT))
          .isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
    }

    @TestTemplate
    void bidsFailingLocalValidationReleaseTheirLocalOnlyBidAllowance() {
      assertThat(manager.validateAndAddBid(validBid(10_000, 0), RemoteBidOrigin.P2P))
          .isCompletedWithValue(ACCEPT);
      final SafeFuture<Optional<BeaconState>> stateFuture = pendingParentState();
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any()))
          .thenReturn(false);
      final List<SafeFuture<InternalValidationResult>> results = new ArrayList<>();
      for (int i = 1; i <= MAX_LOCAL_ONLY_BIDS_PER_BUILDER_AND_PARENT; i++) {
        results.add(manager.validateAndAddBid(validBid(10_000 + i, 0), RemoteBidOrigin.P2P));
      }
      stateFuture.complete(parentState);
      assertThat(results)
          .allSatisfy(
              result ->
                  assertThat(result)
                      .isCompletedWithValueMatching(InternalValidationResult::isReject));
      when(helper.isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any()))
          .thenReturn(true);
      final SignedExecutionPayloadBid localOnly = validBid(10_050, 0);

      assertThat(manager.validateAndAddBid(localOnly, RemoteBidOrigin.P2P))
          .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
      assertThat(manager.getP2PBidsForSlot(slot)).containsExactly(toRemoteBid(localOnly));
    }

    private SafeFuture<Optional<BeaconState>> pendingParentState() {
      final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
      when(helper.getParentStateInBlockEpoch(slot.decrement(), parentRoot, slot))
          .thenReturn(stateFuture);
      return stateFuture;
    }

    private SignedExecutionPayloadBid validBid(final long value, final long builderIndex) {
      return validBid(value, builderIndex, parentHash, parentRoot);
    }

    private SignedExecutionPayloadBid validBid(
        final long value,
        final long builderIndex,
        final Bytes32 parentHash,
        final Bytes32 parentRoot) {
      final SchemaDefinitionsGloas schemas =
          SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
      return schemas
          .getSignedExecutionPayloadBidSchema()
          .create(
              schemas
                  .getExecutionPayloadBidSchema()
                  .create(
                      parentHash,
                      parentRoot,
                      dataStructureUtil.randomBytes32(),
                      randao,
                      preferences.getFeeRecipient(),
                      gasLimit,
                      UInt64.valueOf(builderIndex),
                      slot,
                      UInt64.valueOf(value),
                      UInt64.ZERO,
                      schemas
                          .getExecutionPayloadBidSchema()
                          .getBlobKzgCommitmentsSchema()
                          .getDefault(),
                      dataStructureUtil.randomBytes32()),
              dataStructureUtil.randomSignature());
    }
  }

  private GetPayloadResponse randomGetPayloadResponse(
      final UInt64 slot, final Bytes32 parentBlockHash) {
    return getPayloadResponse(slot, parentBlockHash, UInt256.valueOf(1_000_000_000_000L), false);
  }

  private GetPayloadResponse getPayloadResponse(
      final UInt64 slot,
      final Bytes32 parentBlockHash,
      final UInt256 value,
      final boolean shouldOverrideBuilder) {
    if (spec.atSlot(slot).getSchemaDefinitions() instanceof SchemaDefinitionsHeze) {
      return new GetPayloadResponse(
          dataStructureUtil.randomExecutionPayload(
              slot, builder -> builder.parentHash(parentBlockHash)),
          value,
          dataStructureUtil.randomBlobsBundle(3),
          shouldOverrideBuilder,
          dataStructureUtil.randomExecutionRequests(slot),
          dataStructureUtil.randomOmissionClaims(slot));
    }
    return new GetPayloadResponse(
        dataStructureUtil.randomExecutionPayload(
            slot, builder -> builder.parentHash(parentBlockHash)),
        value,
        dataStructureUtil.randomBlobsBundle(3),
        shouldOverrideBuilder,
        dataStructureUtil.randomExecutionRequests(slot));
  }

  private SignedExecutionPayloadBid createBid(
      final UInt64 slot, final Bytes32 parentBlockRoot, final UInt64 value) {
    return createBid(slot, parentBlockRoot, dataStructureUtil.randomBytes32(), value);
  }

  private SignedExecutionPayloadBid createBid(
      final UInt64 slot,
      final Bytes32 parentBlockRoot,
      final Bytes32 parentBlockHash,
      final UInt64 value) {
    return createBid(
        slot, parentBlockRoot, parentBlockHash, value, dataStructureUtil.randomUInt64());
  }

  private SignedExecutionPayloadBid createBid(
      final UInt64 slot,
      final Bytes32 parentBlockRoot,
      final Bytes32 parentBlockHash,
      final UInt64 value,
      final UInt64 builderIndex) {
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());
    final ExecutionPayloadBidSchema<? extends ExecutionPayloadBid> schema =
        schemaDefinitions.getExecutionPayloadBidSchema();
    final ExecutionPayloadBid bid =
        schema.create(
            parentBlockHash,
            parentBlockRoot,
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomEth1Address(),
            dataStructureUtil.randomUInt64(),
            builderIndex,
            slot,
            value,
            UInt64.ZERO,
            schema
                .getBlobKzgCommitmentsSchema()
                .createFromElements(dataStructureUtil.randomBlobKzgCommitments().asList()),
            dataStructureUtil.randomBytes32());
    return schemaDefinitions
        .getSignedExecutionPayloadBidSchema()
        .create(bid, dataStructureUtil.randomSignature());
  }

  private RemoteBid toRemoteBid(final SignedExecutionPayloadBid bid) {
    return new RemoteBid(bid, bid.getMessage().getValue(), Optional.empty());
  }

  private ValidationResult bidValidationResult(final InternalValidationResult result) {
    return new ValidationResult(result, false);
  }

  private void addAcceptedBid(final SignedExecutionPayloadBid signedBid) {
    addAcceptedBid(executionPayloadBidManager, signedBid);
  }

  private void addAcceptedBid(
      final DefaultExecutionPayloadBidManager manager, final SignedExecutionPayloadBid signedBid) {
    when(executionPayloadBidGossipValidator.validateForGossip(signedBid, CURRENT_TIME))
        .thenReturn(SafeFuture.completedFuture(bidValidationResult(ACCEPT)));
    SafeFutureAssert.safeJoin(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P));
  }

  private BeaconStateGloas stateAtSlot(final UInt64 slot) {
    return BeaconStateGloas.required(
        dataStructureUtil.randomBeaconStateWithActiveValidators(128, slot));
  }
}
