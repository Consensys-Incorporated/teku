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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.logging.Converter.gweiToEth;
import static tech.pegasys.teku.spec.config.Constants.HIGHEST_BID_SET_SIZE;
import static tech.pegasys.teku.spec.config.Constants.MAX_SLOTS_TO_TRACK_BUILDERS_BIDS;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.PAYLOAD_BUILDER_VERSION;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ignore;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.reject;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.saveForFuture;

import com.google.errorprone.annotations.FormatMethod;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.apache.logging.log4j.Level;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferencesSchema;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidHeze;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionRequestsGloas;
import tech.pegasys.teku.spec.datastructures.forkchoice.InclusionListStore;
import tech.pegasys.teku.spec.datastructures.forkchoice.ReadOnlyForkChoiceStrategy;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.versions.heze.util.InclusionListUtil;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.execution.DefaultExecutionPayloadBidManager;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidCircuitBreaker;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadBidManager.RemoteBidOrigin;
import tech.pegasys.teku.statetransition.execution.PendingExecutionPayloadBid;
import tech.pegasys.teku.statetransition.execution.ProposerPreferencesManager;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadBidGossipValidator.ValidationResult;
import tech.pegasys.teku.storage.client.ValidatorIsConnectedProvider;

@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
public class ExecutionPayloadBidGossipValidatorTest {
  private static final int MIN_BID_INCREMENT_PERCENTAGE = 1;
  private static final UInt64 RECEIVED_AT = UInt64.valueOf(1_500);
  private static final UInt64 DEFAULT_GAS_LIMIT = UInt64.valueOf(60_000_000);
  private static final UInt64 PROPOSER_INDEX = UInt64.valueOf(5);

  private final Spec spec = mock(Spec.class);
  private final ReadOnlyForkChoiceStrategy forkChoiceStrategy =
      mock(ReadOnlyForkChoiceStrategy.class);
  private final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
  private final ProposerPreferencesManager proposerPreferencesManager =
      mock(ProposerPreferencesManager.class);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);
  private ExecutionPayloadBidGossipValidator bidValidator;
  private ExecutionPayloadBidValidator localBidValidator;
  private DataStructureUtil dataStructureUtil;
  private SignedExecutionPayloadBid signedBid;
  private ExecutionPayloadBid bid;
  private UInt64 slot;
  private UInt64 builderIndex;
  private Bytes32 parentBlockRoot;
  private Bytes32 parentBlockHash;
  private Bytes32 dependentRoot;
  private BeaconState postState;
  private SchemaDefinitionsGloas schemaDefinitions;
  private final InclusionListStore inclusionListStore = new InclusionListStore(16);

  @BeforeEach
  void setup(final TestSpecInvocationContextProvider.SpecContext specContext) {
    this.dataStructureUtil = specContext.getDataStructureUtil();
    this.schemaDefinitions = SchemaDefinitionsGloas.required(specContext.getSchemaDefinitions());
    this.localBidValidator =
        new ExecutionPayloadBidValidator(
            spec, gossipValidationHelper, proposerPreferencesManager, inclusionListStore);
    this.bidValidator =
        new ExecutionPayloadBidGossipValidator(
            gossipValidationHelper,
            proposerPreferencesManager,
            localBidValidator,
            MIN_BID_INCREMENT_PERCENTAGE,
            inclusionListStore);

    final ExecutionPayloadBid randomBid =
        dataStructureUtil.randomSignedExecutionPayloadBid(UInt64.ZERO).getMessage();
    bid =
        randomBid
            .getSchema()
            .create(
                randomBid.getParentBlockHash(),
                randomBid.getParentBlockRoot(),
                randomBid.getBlockHash(),
                randomBid.getPrevRandao(),
                randomBid.getFeeRecipient(),
                DEFAULT_GAS_LIMIT,
                UInt64.ZERO,
                randomBid.getSlot(),
                randomBid.getValue(),
                randomBid.getExecutionPayment(),
                randomBid.getBlobKzgCommitments(),
                randomBid.getExecutionRequestsRoot());
    signedBid = dataStructureUtil.randomSignedExecutionPayloadBid(bid);
    slot = bid.getSlot();
    builderIndex = bid.getBuilderIndex();
    parentBlockRoot = bid.getParentBlockRoot();
    parentBlockHash = bid.getParentBlockHash();
    dependentRoot = dataStructureUtil.randomBytes32();
    when(forkChoiceStrategy.getAncestor(eq(parentBlockRoot), any()))
        .thenReturn(Optional.of(dependentRoot));
    // Replace the random builders so that the bid's builder index is in range and every builder
    // carries PAYLOAD_BUILDER_VERSION; randomBuilder() assigns a random version, which the
    // payload-builder-version rule would reject.
    postState =
        dataStructureUtil
            .randomBeaconState()
            .updated(
                mutableState -> {
                  final SszMutableList<Builder> builders =
                      MutableBeaconStateGloas.required(mutableState).getBuilders();
                  builders.clear();
                  for (int i = 0; i < 8; i++) {
                    builders.append(
                        dataStructureUtil
                            .builderBuilder()
                            .version(PAYLOAD_BUILDER_VERSION)
                            .build());
                  }
                });

    final ProposerPreferences proposerPreferences = mock(ProposerPreferences.class);
    when(proposerPreferences.getValidatorIndex()).thenReturn(PROPOSER_INDEX);
    when(proposerPreferences.getFeeRecipient()).thenReturn(bid.getFeeRecipient());
    when(proposerPreferences.getTargetGasLimit()).thenReturn(bid.getGasLimit());
    when(proposerPreferencesManager.getProposerPreferences(bid.getSlot(), dependentRoot))
        .thenReturn(Optional.of(proposerPreferences));

    when(gossipValidationHelper.isSlotCurrentOrNext(slot)).thenReturn(true);
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(any(), any()))
        .thenReturn(true);
    when(gossipValidationHelper.isWithinParentProposerLookahead(any(), any())).thenReturn(true);
    when(gossipValidationHelper.getShufflingDependentRoot(parentBlockRoot, slot))
        .thenReturn(Optional.of(dependentRoot));
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(bid.getGasLimit()));
    when(gossipValidationHelper.isBidCompatibleWithHead(any())).thenReturn(true);
    when(gossipValidationHelper.getSlotForBlockRoot(parentBlockRoot))
        .thenReturn(Optional.of(slot.decrement()));
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(postState)));
    when(gossipValidationHelper.isActiveBuilder(builderIndex, postState, slot)).thenReturn(true);
    // Each builder may submit a single bid per slot and parent by default
    when(gossipValidationHelper.getBuilderBidLimit(any(), any(), any())).thenReturn(UInt64.ONE);
    when(spec.isExecutionPayloadEnvelopeAvailableAtSlot(slot.decrement())).thenReturn(true);
    when(gossipValidationHelper.getRandaoMixForCurrentEpoch(postState, slot))
        .thenReturn(bid.getPrevRandao());
    when(gossipValidationHelper.builderHasEnoughBalanceForBid(
            bid.getValue(), builderIndex, postState, slot))
        .thenReturn(true);
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(true);
    final SpecVersion specVersion = mock(SpecVersion.class);
    final MiscHelpers miscHelpers = mock(MiscHelpers.class);
    final Bytes32 signingRoot = Bytes32.random();
    when(miscHelpers.computeSigningRoot(eq(signedBid.getMessage()), any())).thenReturn(signingRoot);
    when(specVersion.miscHelpers()).thenReturn(miscHelpers);
    when(spec.atSlot(any())).thenReturn(specVersion);
    mockInclusionListContext(bid, specVersion);
    when(spec.getActiveValidatorIndices(postState, slot))
        .thenReturn(IntList.of(builderIndex.intValue()));
  }

  @TestTemplate
  void shouldIgnoreBidMissingTimelyInclusionListBits() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    addInclusionList(true);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValueMatching(result -> result.code() == ValidationResultCode.IGNORE);
  }

  @TestTemplate
  void shouldAcceptBidMissingOnlyUntimelyInclusionListBits() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    addInclusionList(false);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreLocallyValidatedBidMissingTimelyInclusionListBits() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    addInclusionList(true);

    assertThatSafeFuture(localBidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ignoreBid(signedBid, "inclusion list bits are not inclusive"));
  }

  @TestTemplate
  void shouldJudgeHezeTimingByPayloadAttestationDeadlineRegardlessOfInclusionListDeadline() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    final UInt64 earlyArrival = UInt64.valueOf(1_000);
    final UInt64 onTimeArrival = UInt64.valueOf(2_000);
    when(spec.getInclusionListDueMillis(slot)).thenReturn(Optional.of(500));
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(slot, earlyArrival))
        .thenReturn(false);
    final InternalValidationResult earlyResult =
        ignoreBid(
            signedBid, "received before the payload attestation deadline of the previous slot");

    assertThatSafeFuture(bidValidator.validate(signedBid, earlyArrival))
        .isCompletedWithValue(earlyResult);
    assertThatSafeFuture(localBidValidator.validate(signedBid, earlyArrival))
        .isCompletedWithValue(earlyResult);
    when(spec.getInclusionListDueMillis(slot)).thenReturn(Optional.of(3_000));
    assertThatSafeFuture(localBidValidator.validate(signedBid, onTimeArrival))
        .isCompletedWithValue(ACCEPT);
    assertThatSafeFuture(bidValidator.validate(signedBid, onTimeArrival))
        .isCompletedWithValue(ACCEPT);
    verify(gossipValidationHelper, times(2))
        .isPreviousSlotPayloadAttestationDeadlineReached(slot, earlyArrival);
    verify(gossipValidationHelper, times(2))
        .isPreviousSlotPayloadAttestationDeadlineReached(slot, onTimeArrival);
    verify(spec, never()).getInclusionListDueMillis(any());
  }

  @TestTemplate
  void shouldNotLetPreDeadlineHighBidSuppressPostDeadlineLowerBid() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    final UInt64 highBidValue = UInt64.valueOf(20_000);
    final SignedExecutionPayloadBid highBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, highBidValue);
    mockBidValidation(highBid, builderIndex, highBidValue);
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(slot, RECEIVED_AT))
        .thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(highBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                highBid, "received before the payload attestation deadline of the previous slot"));

    final UInt64 lowerBidValue = UInt64.valueOf(10_000);
    final UInt64 differentBuilderIndex = builderIndex.increment();
    final SignedExecutionPayloadBid lowerBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, differentBuilderIndex, lowerBidValue);
    mockBidValidation(lowerBid, differentBuilderIndex, lowerBidValue);
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(slot, RECEIVED_AT))
        .thenReturn(true);

    assertThatSafeFuture(bidValidator.validate(lowerBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldAcceptInclusiveSupersetAfterIgnoringNonInclusiveBid() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    addInclusionList(true);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValueMatching(result -> result.code() == ValidationResultCode.IGNORE);
    final SchemaDefinitionsHeze schemas = SchemaDefinitionsHeze.required(schemaDefinitions);
    final var schema = schemas.getExecutionPayloadBidSchema();
    final ExecutionPayloadBid inclusiveBid =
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
            schema.getInclusionListBitsSchema().ofBits(0, 1));
    final MiscHelpers miscHelpers = spec.atSlot(slot).miscHelpers();
    when(miscHelpers.computeSigningRoot(eq(inclusiveBid), any())).thenReturn(Bytes32.ZERO);

    assertThatSafeFuture(
            bidValidator.validate(
                dataStructureUtil.randomSignedExecutionPayloadBid(inclusiveBid), RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreListsForProposalSlotAndDifferentDependentRoot() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    final SchemaDefinitionsHeze schemas = SchemaDefinitionsHeze.required(schemaDefinitions);
    final var schema = schemas.getInclusionListSchema();
    final var transactions = List.of(schema.getTransactionSchema().fromBytes(Bytes.of(1)));
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schema.create(slot, UInt64.ZERO, dependentRoot, transactions),
                dataStructureUtil.randomSignature()),
        true);
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schema.create(
                    slot.decrement(), UInt64.ZERO, dataStructureUtil.randomBytes32(), transactions),
                dataStructureUtil.randomSignature()),
        true);

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldNotRequireBitsForEquivocatingValidators() {
    assumeTrue(bid instanceof ExecutionPayloadBidHeze);
    addInclusionList(true);
    final SchemaDefinitionsHeze schemas = SchemaDefinitionsHeze.required(schemaDefinitions);
    final var schema = schemas.getInclusionListSchema();
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schema.create(
                    slot.decrement(),
                    UInt64.ZERO,
                    dependentRoot,
                    List.of(schema.getTransactionSchema().fromBytes(Bytes.of(2)))),
                dataStructureUtil.randomSignature()),
        true);

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  private void addInclusionList(final boolean timely) {
    final SchemaDefinitionsHeze schemas = SchemaDefinitionsHeze.required(schemaDefinitions);
    inclusionListStore.processInclusionList(
        schemas
            .getSignedInclusionListSchema()
            .create(
                schemas
                    .getInclusionListSchema()
                    .create(
                        slot.decrement(),
                        UInt64.ZERO,
                        dependentRoot,
                        List.of(
                            schemas
                                .getInclusionListSchema()
                                .getTransactionSchema()
                                .fromBytes(Bytes.of(1)))),
                dataStructureUtil.randomSignature()),
        timely);
  }

  @TestTemplate
  void shouldRetryPendingBidOnlyForMatchingPreferences() {
    final Spec poolSpec = TestSpecFactory.createMainnetGloas();
    final PendingPool<PendingExecutionPayloadBid> pool =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(poolSpec);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            poolSpec,
            bidValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            ExecutionPayloadBidCircuitBreaker.NOOP,
            __ -> {},
            pool,
            null,
            null,
            inclusionListStore,
            () -> Optional.of(forkChoiceStrategy),
            true,
            timeProvider);
    manager.onSlot(slot);
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid, "no proposer preferences available; saving for future processing"));

    final SignedProposerPreferencesSchema preferences =
        schemaDefinitions.getSignedProposerPreferencesSchema();
    final SignedProposerPreferences unrelated =
        preferences.create(
            schemaDefinitions
                .getProposerPreferencesSchema()
                .create(
                    dataStructureUtil.randomBytes32(),
                    slot,
                    UInt64.ZERO,
                    bid.getFeeRecipient(),
                    bid.getGasLimit()),
            dataStructureUtil.randomSignature());
    manager.onOperationAdded(unrelated, ACCEPT, true);

    assertThat(pool.contains(signedBid.hashTreeRoot())).isTrue();
    final SignedProposerPreferences wrongSlot =
        preferences.create(
            schemaDefinitions
                .getProposerPreferencesSchema()
                .create(
                    dependentRoot,
                    slot.plus(1),
                    UInt64.ZERO,
                    bid.getFeeRecipient(),
                    bid.getGasLimit()),
            dataStructureUtil.randomSignature());
    manager.onOperationAdded(wrongSlot, ACCEPT, true);
    verify(gossipValidationHelper).getShufflingDependentRoot(parentBlockRoot, slot);

    final SignedProposerPreferences matching =
        preferences.create(
            schemaDefinitions
                .getProposerPreferencesSchema()
                .create(dependentRoot, slot, UInt64.ZERO, bid.getFeeRecipient(), bid.getGasLimit()),
            dataStructureUtil.randomSignature());
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.of(matching.getMessage()));
    manager.onOperationAdded(matching, ACCEPT, true);
    assertThat(pool.contains(signedBid.hashTreeRoot())).isFalse();
    verify(gossipValidationHelper, times(2)).getShufflingDependentRoot(parentBlockRoot, slot);
  }

  @TestTemplate
  void shouldResolvePendingRootWhenParentBecomesAvailable() {
    final Spec poolSpec = TestSpecFactory.createMainnetGloas();
    final PendingPool<PendingExecutionPayloadBid> pool =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(poolSpec);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            poolSpec,
            bidValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            ExecutionPayloadBidCircuitBreaker.NOOP,
            __ -> {},
            pool,
            null,
            null,
            inclusionListStore,
            () -> Optional.of(forkChoiceStrategy),
            true,
            timeProvider);
    manager.onSlot(slot);
    when(gossipValidationHelper.getSlotForBlockRoot(parentBlockRoot)).thenReturn(Optional.empty());
    when(forkChoiceStrategy.getAncestor(eq(parentBlockRoot), any())).thenReturn(Optional.empty());
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P)).isCompleted();
    assertThat(pool.get(signedBid.hashTreeRoot()).orElseThrow().dependentRoot()).isEmpty();

    final SignedProposerPreferences unrelated =
        schemaDefinitions
            .getSignedProposerPreferencesSchema()
            .create(
                schemaDefinitions
                    .getProposerPreferencesSchema()
                    .create(
                        dataStructureUtil.randomBytes32(),
                        slot,
                        UInt64.ZERO,
                        bid.getFeeRecipient(),
                        bid.getGasLimit()),
                dataStructureUtil.randomSignature());
    when(gossipValidationHelper.getSlotForBlockRoot(parentBlockRoot))
        .thenReturn(Optional.of(slot.decrement()));
    when(forkChoiceStrategy.getAncestor(eq(parentBlockRoot), any()))
        .thenReturn(Optional.of(dependentRoot));
    manager.onOperationAdded(unrelated, ACCEPT, true);
    assertThat(pool.get(signedBid.hashTreeRoot()).orElseThrow().dependentRoot())
        .contains(dependentRoot);
    manager.onOperationAdded(unrelated, ACCEPT, true);
    verify(gossipValidationHelper).getShufflingDependentRoot(parentBlockRoot, slot);

    // The regular slot retry is retained, even for a bid with cached metadata.
    manager.onSlot(slot);
    verify(gossipValidationHelper, times(2)).getShufflingDependentRoot(parentBlockRoot, slot);
    manager.onSlot(slot.plus(1));
    assertThat(pool.size()).isZero();
  }

  @TestTemplate
  void shouldDeriveRootBeforeParentStateIsAvailable() {
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);

    final SafeFuture<InternalValidationResult> result =
        bidValidator.validate(signedBid, RECEIVED_AT);

    assertThat(result).isNotDone();
    verify(gossipValidationHelper).getShufflingDependentRoot(parentBlockRoot, slot);
    verify(proposerPreferencesManager).getProposerPreferences(slot, dependentRoot);
    stateFuture.complete(Optional.empty());
    assertThatSafeFuture(result)
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid,
                "state for parent block root %s at slot %s is unavailable; saving for future processing",
                parentBlockRoot,
                slot.decrement()));
    verify(gossipValidationHelper).getShufflingDependentRoot(parentBlockRoot, slot);
    verify(proposerPreferencesManager).getProposerPreferences(slot, dependentRoot);
  }

  @TestTemplate
  void shouldFilterPreferencesRetriesWhileParentStateIsUnavailable() {
    final Spec poolSpec = TestSpecFactory.createMainnetGloas();
    final PendingPool<PendingExecutionPayloadBid> pool =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(poolSpec);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            poolSpec,
            bidValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            ExecutionPayloadBidCircuitBreaker.NOOP,
            __ -> {},
            pool,
            null,
            null,
            inclusionListStore,
            () -> Optional.of(forkChoiceStrategy),
            true,
            timeProvider);
    manager.onSlot(slot);
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    assertThatSafeFuture(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P)).isCompleted();
    assertThat(pool.get(signedBid.hashTreeRoot()).orElseThrow().dependentRoot())
        .contains(dependentRoot);

    final SignedProposerPreferences unrelated =
        schemaDefinitions
            .getSignedProposerPreferencesSchema()
            .create(
                schemaDefinitions
                    .getProposerPreferencesSchema()
                    .create(
                        dataStructureUtil.randomBytes32(),
                        slot,
                        UInt64.ZERO,
                        bid.getFeeRecipient(),
                        bid.getGasLimit()),
                dataStructureUtil.randomSignature());
    manager.onOperationAdded(unrelated, ACCEPT, true);
    verify(gossipValidationHelper)
        .getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot);
    verify(gossipValidationHelper).getShufflingDependentRoot(parentBlockRoot, slot);
    verify(forkChoiceStrategy).getAncestor(eq(parentBlockRoot), any());
    assertThat(pool.size()).isEqualTo(1);

    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(postState)));
    manager.onSlot(slot);
    assertThat(pool.size()).isZero();
    verify(gossipValidationHelper, times(2)).getShufflingDependentRoot(parentBlockRoot, slot);
  }

  @TestTemplate
  void shouldNotRetryPendingBidTwiceWhileMatchingPreferencesValidationIsInFlight() {
    final Spec poolSpec = TestSpecFactory.createMainnetGloas();
    final PendingPool<PendingExecutionPayloadBid> pool =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(poolSpec);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            poolSpec,
            bidValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            ExecutionPayloadBidCircuitBreaker.NOOP,
            __ -> {},
            pool,
            null,
            null,
            inclusionListStore,
            () -> Optional.of(forkChoiceStrategy),
            true,
            timeProvider);
    manager.onSlot(slot);
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P)).isCompleted();
    final SignedProposerPreferences matching =
        schemaDefinitions
            .getSignedProposerPreferencesSchema()
            .create(
                schemaDefinitions
                    .getProposerPreferencesSchema()
                    .create(
                        dependentRoot, slot, UInt64.ZERO, bid.getFeeRecipient(), bid.getGasLimit()),
                dataStructureUtil.randomSignature());
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.of(matching.getMessage()));
    manager.onOperationAdded(matching, ACCEPT, true);
    manager.onOperationAdded(matching, ACCEPT, true);
    manager.onSlot(slot);
    assertThat(pool.size()).isZero();
    verify(gossipValidationHelper)
        .getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot);
    stateFuture.complete(Optional.of(postState));
    assertThat(pool.size()).isZero();
    verify(gossipValidationHelper, times(2)).getShufflingDependentRoot(parentBlockRoot, slot);
  }

  @TestTemplate
  void shouldRetryKnownRootOnBlockAndPayloadImports() {
    final Spec poolSpec = TestSpecFactory.createMainnetGloas();
    final PendingPool<PendingExecutionPayloadBid> pool =
        new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloadBids(poolSpec);
    final DefaultExecutionPayloadBidManager manager =
        new DefaultExecutionPayloadBidManager(
            poolSpec,
            bidValidator,
            localBidValidator,
            ValidatorIsConnectedProvider.NEVER,
            ExecutionPayloadBidCircuitBreaker.NOOP,
            __ -> {},
            pool,
            null,
            null,
            inclusionListStore,
            () -> Optional.of(forkChoiceStrategy),
            true,
            timeProvider);
    manager.onSlot(slot);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(manager.validateAndAddBid(signedBid, RemoteBidOrigin.P2P)).isCompleted();
    assertThat(pool.get(signedBid.hashTreeRoot()).orElseThrow().dependentRoot())
        .contains(dependentRoot);

    final SignedBeaconBlock parentBlock = mock(SignedBeaconBlock.class);
    when(parentBlock.getRoot()).thenReturn(parentBlockRoot);
    manager.onBlockImported(parentBlock, false);
    verify(gossipValidationHelper, times(2)).getShufflingDependentRoot(parentBlockRoot, slot);
    assertThat(pool.size()).isEqualTo(1);

    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(bid.getGasLimit()));
    final SignedExecutionPayloadEnvelope payload = mock(SignedExecutionPayloadEnvelope.class);
    when(payload.getBeaconBlockRoot()).thenReturn(parentBlockRoot);
    manager.onExecutionPayloadImported(payload, false);
    assertThat(pool.size()).isZero();
    verify(gossipValidationHelper, times(3)).getShufflingDependentRoot(parentBlockRoot, slot);
  }

  @TestTemplate
  void shouldAccept() {
    try (final LogCaptor logCaptor =
        LogCaptor.forClass(ExecutionPayloadBidGossipValidator.class, Level.TRACE)) {
      assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
          .isCompletedWithValue(ACCEPT);
      assertThat(logCaptor.getTraceLogs().getFirst())
          .isEqualTo(
              "ExecutionPayloadBid Gossip Validation Result: ACCEPT, context: "
                  + formatBidContext(bid));
    }
  }

  @TestTemplate
  void shouldReject_whenExecutionPaymentIsNonZero() {
    final SignedExecutionPayloadBid bidWithPayment =
        dataStructureUtil.randomSignedExecutionPayloadBid(UInt64.ONE);
    when(gossipValidationHelper.isSlotCurrentOrNext(bidWithPayment.getMessage().getSlot()))
        .thenReturn(true);
    assertThatSafeFuture(bidValidator.validate(bidWithPayment, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                bidWithPayment,
                "execution payment should be 0 but was %s",
                bidWithPayment.getMessage().getExecutionPayment()));
  }

  @TestTemplate
  void shouldIgnoreOutOfTimeBidBeforeRejectingExecutionPayment() {
    final SignedExecutionPayloadBid bidWithPayment =
        dataStructureUtil.randomSignedExecutionPayloadBid(UInt64.ONE);
    final UInt64 bidSlot = bidWithPayment.getMessage().getSlot();
    when(gossipValidationHelper.isSlotCurrentOrNext(bidSlot)).thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(bidWithPayment, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidWithPayment, "must be for current or next slot but was for slot %s", bidSlot));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIgnore_whenSlotIsNotCurrentOrNext() {
    when(gossipValidationHelper.isSlotCurrentOrNext(slot)).thenReturn(false);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(signedBid, "must be for current or next slot but was for slot %s", slot));
  }

  @TestTemplate
  void shouldIgnore_whenReceivedBeforePreviousSlotPayloadAttestationDeadline() {
    assumeTrue(!(bid instanceof ExecutionPayloadBidHeze));
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(slot, RECEIVED_AT))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "received before the payload attestation deadline of the previous slot"));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldJudgeBidTimingByArrivalTimestamp() {
    assumeTrue(!(bid instanceof ExecutionPayloadBidHeze));
    final UInt64 earlyArrival = UInt64.valueOf(1_000);
    final UInt64 onTimeArrival = UInt64.valueOf(2_000);
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(slot, earlyArrival))
        .thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(signedBid, earlyArrival))
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "received before the payload attestation deadline of the previous slot"));
    assertThatSafeFuture(bidValidator.validate(signedBid, onTimeArrival))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreEarlyBidBeforeRejectingExecutionPayment() {
    assumeTrue(!(bid instanceof ExecutionPayloadBidHeze));
    final SignedExecutionPayloadBid bidWithPayment =
        dataStructureUtil.randomSignedExecutionPayloadBid(UInt64.ONE);
    final UInt64 bidSlot = bidWithPayment.getMessage().getSlot();
    when(gossipValidationHelper.isSlotCurrentOrNext(bidSlot)).thenReturn(true);
    when(gossipValidationHelper.isPreviousSlotPayloadAttestationDeadlineReached(
            bidSlot, RECEIVED_AT))
        .thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(bidWithPayment, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidWithPayment,
                "received before the payload attestation deadline of the previous slot"));
  }

  @TestTemplate
  void shouldIgnore_whenBidSlotIsPastParentProposerLookahead() {
    final UInt64 parentBlockSlot = slot.decrement();
    when(gossipValidationHelper.isWithinParentProposerLookahead(slot, parentBlockSlot))
        .thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(signedBid, "bid's slot is past the parent's proposer lookahead"));
  }

  @TestTemplate
  void shouldReject_whenBlobKzgCommitmentCountExceedsLimit() {
    final int maxBlobsPerBlock = 0;
    when(spec.getMaxBlobsPerBlockAtSlot(slot)).thenReturn(Optional.of(maxBlobsPerBlock));
    final SignedExecutionPayloadBid bidWithTooManyBlobCommitments =
        signedBidWithBlobKzgCommitments(maxBlobsPerBlock + 1);

    assertThatSafeFuture(bidValidator.validate(bidWithTooManyBlobCommitments, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                bidWithTooManyBlobCommitments,
                "has %s blob kzg commitments which exceeds the maximum of %s for the slot",
                maxBlobsPerBlock + 1,
                maxBlobsPerBlock));
  }

  @TestTemplate
  void shouldReject_whenBuilderIndexIsOutOfRange() {
    final UInt64 invalidBuilderIndex = UInt64.valueOf(8);
    final SignedExecutionPayloadBid bidWithInvalidBuilderIndex =
        signedBidForParent(parentBlockHash, parentBlockRoot, invalidBuilderIndex, bid.getValue());

    assertThatSafeFuture(bidValidator.validate(bidWithInvalidBuilderIndex, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                bidWithInvalidBuilderIndex,
                "builder index %s is out of range for the %s builders in the state",
                invalidBuilderIndex,
                8));
  }

  @TestTemplate
  void shouldReject_whenBuilderIsNotPayloadBuilder() {
    final BeaconState stateWithNonPayloadBuilder =
        stateWithBuilderVersion(PAYLOAD_BUILDER_VERSION + 1);
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(stateWithNonPayloadBuilder)));
    when(gossipValidationHelper.isActiveBuilder(builderIndex, stateWithNonPayloadBuilder, slot))
        .thenReturn(true);
    when(gossipValidationHelper.getRandaoMixForCurrentEpoch(stateWithNonPayloadBuilder, slot))
        .thenReturn(bid.getPrevRandao());

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                signedBid,
                "builder index %s has version %s but only payload builder version %s may bid",
                builderIndex,
                PAYLOAD_BUILDER_VERSION + 1,
                PAYLOAD_BUILDER_VERSION));
  }

  @TestTemplate
  void shouldSaveForFuture_whenProposerPreferencesNotSeen() {
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid, "no proposer preferences available; saving for future processing"));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldSaveForFuture_whenShufflingDependentRootIsUnavailable() {
    when(gossipValidationHelper.getShufflingDependentRoot(parentBlockRoot, slot))
        .thenReturn(Optional.empty());

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid,
                "shuffling dependent root is unavailable; saving for future processing"));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldSaveForFuture_whenPreferencesDoNotMatchShufflingDependentRoot() {
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.empty());

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid, "no proposer preferences available; saving for future processing"));
  }

  @TestTemplate
  void shouldIgnore_whenFeeRecipientDoesNotMatchProposerPreferences() {
    final ProposerPreferences mismatchedPreferences = mock(ProposerPreferences.class);
    when(mismatchedPreferences.getValidatorIndex()).thenReturn(PROPOSER_INDEX);
    when(mismatchedPreferences.getFeeRecipient()).thenReturn(dataStructureUtil.randomEth1Address());
    when(mismatchedPreferences.getTargetGasLimit()).thenReturn(bid.getGasLimit());
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.of(mismatchedPreferences));

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "fee recipient %s does not match proposer preferences fee recipient %s",
                bid.getFeeRecipient(),
                mismatchedPreferences.getFeeRecipient()));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIgnore_whenGasLimitIsNotCompatibleWithTargetGasLimit() {
    final UInt64 parentGasLimit = UInt64.valueOf(60_000_000);
    final UInt64 bidGasLimit = UInt64.valueOf(59_999_999);
    final UInt64 targetGasLimit = UInt64.valueOf(60_000_001);
    final SignedExecutionPayloadBid bidWithGasLimit = signedBidWithGasLimit(bidGasLimit);
    mockProposerPreferences(bidWithGasLimit, targetGasLimit);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(parentGasLimit));

    assertThatSafeFuture(bidValidator.validate(bidWithGasLimit, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidWithGasLimit,
                "gas limit %s is not compatible with parent gas limit %s and proposer preferences target gas limit %s",
                bidWithGasLimit.getMessage().getGasLimit(),
                parentGasLimit,
                targetGasLimit));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldAccept_whenTargetGasLimitExceedsAllowedIncreaseAndBidUsesMaximumAllowedGasLimit() {
    final UInt64 parentGasLimit = UInt64.valueOf(60_000_000);
    final UInt64 bidGasLimit = UInt64.valueOf(60_058_592);
    final UInt64 targetGasLimit = UInt64.valueOf(100_000_000);
    final SignedExecutionPayloadBid bidWithGasLimit = signedBidWithGasLimit(bidGasLimit);
    mockProposerPreferences(bidWithGasLimit, targetGasLimit);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(parentGasLimit));

    assertThatSafeFuture(bidValidator.validate(bidWithGasLimit, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnore_whenTargetGasLimitExceedsAllowedIncreaseAndBidGasLimitIsTooHigh() {
    final UInt64 parentGasLimit = UInt64.valueOf(60_000_000);
    final UInt64 bidGasLimit = UInt64.valueOf(60_058_593);
    final UInt64 targetGasLimit = UInt64.valueOf(100_000_000);
    final SignedExecutionPayloadBid bidWithGasLimit = signedBidWithGasLimit(bidGasLimit);
    mockProposerPreferences(bidWithGasLimit, targetGasLimit);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(parentGasLimit));

    assertThatSafeFuture(bidValidator.validate(bidWithGasLimit, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidWithGasLimit,
                "gas limit %s is not compatible with parent gas limit %s and proposer preferences target gas limit %s",
                bidGasLimit,
                parentGasLimit,
                targetGasLimit));
  }

  @TestTemplate
  void shouldAccept_whenTargetGasLimitExceedsAllowedDecreaseAndBidUsesMinimumAllowedGasLimit() {
    final UInt64 parentGasLimit = UInt64.valueOf(60_000_000);
    final UInt64 bidGasLimit = UInt64.valueOf(59_941_408);
    final UInt64 targetGasLimit = UInt64.valueOf(30_000_000);
    final SignedExecutionPayloadBid bidWithGasLimit = signedBidWithGasLimit(bidGasLimit);
    mockProposerPreferences(bidWithGasLimit, targetGasLimit);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.of(parentGasLimit));

    assertThatSafeFuture(bidValidator.validate(bidWithGasLimit, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldSaveForFuture_whenParentGasLimitIsUnavailable() {
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.empty());

    final InternalValidationResult expectedResult =
        saveBidForFuture(
            signedBid,
            "parent execution payload gas limit is unavailable for parent block hash %s; saving for future processing",
            parentBlockHash);
    try (final LogCaptor logCaptor =
        LogCaptor.forClass(ExecutionPayloadBidGossipValidator.class, Level.TRACE)) {
      assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
          .isCompletedWithValue(expectedResult);
      assertThat(logCaptor.getTraceLogs().getFirst())
          .isEqualTo(formatBidValidationLog(expectedResult));
    }
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIgnore_whenBuilderBidLimitReached() {
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
    // A higher bid from the same builder for the same slot and parent, so only the bid limit check
    // can trigger
    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, bid.getValue().times(2));
    mockBidValidation(higherBid);
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                higherBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                slot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldStopGossipValidationAtBidLimit() {
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, bid.getValue().times(2));
    mockBidValidation(higherBid);
    clearInvocations(gossipValidationHelper);

    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    verify(gossipValidationHelper, never())
        .isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
  }

  @TestTemplate
  void shouldStopGossipValidationAtMinimumIncrement() {
    final SignedExecutionPayloadBid first = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(first);
    assertThatSafeFuture(bidValidator.validate(first, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    clearInvocations(gossipValidationHelper);

    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIdentifyHigherLocalCandidatesBeyondBuilderBidLimit() {

    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    for (final long value : new long[] {20_000, 30_000}) {
      final SignedExecutionPayloadBid improvingBid =
          bidFromBuilder(builderIndex, UInt64.valueOf(value));
      mockBidValidation(improvingBid);
      assertLocalCandidateIsValid(improvingBid);
    }
  }

  @TestTemplate
  void shouldIdentifySubPercentageLocalCandidates() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(3));

    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    for (final long value : new long[] {10_001, 10_002}) {
      final SignedExecutionPayloadBid improvingBid =
          bidFromBuilder(builderIndex, UInt64.valueOf(value));
      mockBidValidation(improvingBid);
      assertLocalCandidateIsValid(improvingBid);
    }
  }

  @TestTemplate
  void shouldIgnoreEqualOrLowerBidsWithoutLocalValidation() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    for (final long value : new long[] {10_000, 9_999}) {
      final SignedExecutionPayloadBid nonImprovingBid =
          bidFromBuilder(builderIndex, UInt64.valueOf(value));
      mockBidValidation(nonImprovingBid);
      assertThatSafeFuture(bidValidator.validateForGossip(nonImprovingBid, RECEIVED_AT))
          .isCompletedWithValueMatching(
              result ->
                  result.gossipValidationResult().isIgnore() && !result.requiresLocalValidation());
    }

    final SignedExecutionPayloadBid improvingBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(improvingBid);
    assertLocalCandidateIsValid(improvingBid);
  }

  @TestTemplate
  void shouldIgnoreInvalidSignatureBeyondBidLimitAndFailLocalValidation() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(20_000));
    mockBidValidation(higherBid);
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validateForGossip(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(true);
    assertLocalCandidateIsValid(higherBid);
  }

  @TestTemplate
  void shouldIgnoreInvalidRandaoBelowMinimumIncrementAndFailLocalValidation() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    when(gossipValidationHelper.getRandaoMixForCurrentEpoch(postState, slot))
        .thenReturn(dataStructureUtil.randomBytes32());
    assertThatSafeFuture(bidValidator.validateForGossip(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);

    mockBidValidation(higherBid);
    assertLocalCandidateIsValid(higherBid);
    final SignedExecutionPayloadBid gossipEligible =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_100));
    mockBidValidation(gossipEligible);
    assertThatSafeFuture(bidValidator.validate(gossipEligible, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreInactiveBuilderBelowMinimumIncrementAndFailLocalValidation() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    when(gossipValidationHelper.isActiveBuilder(builderIndex, postState, slot)).thenReturn(false);
    assertThatSafeFuture(bidValidator.validateForGossip(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
  }

  @TestTemplate
  void shouldIgnoreInvalidSignatureBelowMinimumIncrementAndFailLocalValidation() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validateForGossip(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isReject);
  }

  @TestTemplate
  void shouldIgnoreUnaffordableLocalCandidate() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    when(gossipValidationHelper.builderHasEnoughBalanceForBid(
            UInt64.valueOf(10_001), builderIndex, postState, slot))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validateForGossip(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(ignoreBid(higherBid, "value exceeds the builder's excess balance"));

    when(gossipValidationHelper.builderHasEnoughBalanceForBid(
            UInt64.valueOf(10_001), builderIndex, postState, slot))
        .thenReturn(true);
    assertLocalCandidateIsValid(higherBid);
  }

  @TestTemplate
  void shouldAcceptBidsUpToBuilderBidLimit() {
    // A builder with a bid limit of 3 may submit 3 bids for the same slot and parent
    final UInt64 bidLimit = UInt64.valueOf(3);
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(bidLimit);

    for (int i = 1; i <= bidLimit.intValue(); i++) {
      final SignedExecutionPayloadBid bidWithinLimit =
          bidFromBuilder(builderIndex, UInt64.valueOf(10_000L * i));
      mockBidValidation(bidWithinLimit);
      assertThatSafeFuture(bidValidator.validate(bidWithinLimit, RECEIVED_AT))
          .isCompletedWithValue(ACCEPT);
    }

    // A higher bid past the limit is ignored, so only the bid limit check can trigger
    final SignedExecutionPayloadBid extraBid = bidFromBuilder(builderIndex, UInt64.valueOf(50_000));
    mockBidValidation(extraBid);
    assertThatSafeFuture(bidValidator.validate(extraBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                extraBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                bidLimit,
                slot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldIgnore_whenBuilderBidLimitIsZero() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.ZERO);

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ZERO,
                slot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldAcceptBidsFromSameBuilderForDifferentParentBlockRoots() {
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid bidForDifferentParent =
        signedBidForParent(
            parentBlockHash, dataStructureUtil.randomBytes32(), builderIndex, bid.getValue());
    mockBidValidation(bidForDifferentParent);

    assertThatSafeFuture(bidValidator.validate(bidForDifferentParent, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldAcceptBidsFromSameBuilderForDifferentParentBlockHashes() {
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid bidForDifferentParent =
        signedBidForParent(
            dataStructureUtil.randomBytes32(), parentBlockRoot, builderIndex, bid.getValue());
    mockBidValidation(bidForDifferentParent);

    assertThatSafeFuture(bidValidator.validate(bidForDifferentParent, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldTrackHighestBidsSeparatelyForDifferentParentBlockRoots() {
    final UInt64 bidValue = UInt64.valueOf(1_000_000_000);
    final SignedExecutionPayloadBid firstBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, bidValue);
    final SignedExecutionPayloadBid bidForDifferentParentRoot =
        signedBidForParent(
            parentBlockHash, dataStructureUtil.randomBytes32(), builderIndex.plus(1), bidValue);
    mockBidValidation(firstBid);
    mockBidValidation(bidForDifferentParentRoot);

    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
    assertThatSafeFuture(bidValidator.validate(bidForDifferentParentRoot, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldNotCacheHigherBidIfInvalid() {
    final UInt64 lowerValue = UInt64.valueOf(10_000);
    final SignedExecutionPayloadBid lowerValueBid = bidFromBuilder(builderIndex, lowerValue);

    mockBidValidation(lowerValueBid);
    assertThatSafeFuture(bidValidator.validate(lowerValueBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    final UInt64 differentBuilderIndex = builderIndex.plus(1);
    final UInt64 higherValue =
        lowerValue.plus(lowerValue.times(2 * MIN_BID_INCREMENT_PERCENTAGE).dividedBy(100));
    final SignedExecutionPayloadBid higherValueInvalidBid =
        bidFromBuilder(differentBuilderIndex, higherValue);

    mockBidValidation(higherValueInvalidBid);
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), eq(higherValueInvalidBid.getMessage().getBuilderIndex()), any(), any()))
        .thenReturn(false);

    assertThatSafeFuture(bidValidator.validate(higherValueInvalidBid, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(higherValueInvalidBid, "invalid execution payload bid signature"));

    final UInt64 intermediateValue =
        lowerValue.times(200 + (3 * MIN_BID_INCREMENT_PERCENTAGE)).dividedBy(200);
    final UInt64 intermediateBidBuilderIndex = builderIndex.plus(2);
    final SignedExecutionPayloadBid intermediateValueValidBid =
        bidFromBuilder(intermediateBidBuilderIndex, intermediateValue);

    mockBidValidation(intermediateValueValidBid);
    assertThatSafeFuture(bidValidator.validate(intermediateValueValidBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldSaveForFuture_whenParentExecutionContextIsUnknown() {
    when(gossipValidationHelper.getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash))
        .thenReturn(Optional.empty());
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid,
                "parent execution payload gas limit is unavailable for parent block hash %s; saving for future processing",
                parentBlockHash));
  }

  @TestTemplate
  void shouldIgnore_whenBidIsNotCompatibleWithHead() {
    when(gossipValidationHelper.isBidCompatibleWithHead(bid)).thenReturn(false);

    final String expectedMessage =
        formatBidMessage(
            signedBid,
            "is not compatible with the current head branch (parent block hash %s, parent block root %s)",
            parentBlockHash,
            parentBlockRoot);
    try (final LogCaptor logCaptor =
        LogCaptor.forClass(ExecutionPayloadBidGossipValidator.class, Level.TRACE)) {
      assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
          .isCompletedWithValue(ignore(expectedMessage));
      assertThat(logCaptor.getTraceLogs().getFirst())
          .isEqualTo(formatBidValidationLog(ignore(expectedMessage)));
    }
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIgnoreBidsForDistinctPreviousEpochRootsWithoutRequestingState(
      final TestSpecInvocationContextProvider.SpecContext specContext) {
    final Spec testSpec = specContext.getSpec();
    final UInt64 bidSlot = testSpec.computeStartSlotAtEpoch(UInt64.valueOf(2));
    final UInt64 previousEpochStartSlot = testSpec.computeStartSlotAtEpoch(UInt64.ONE);
    final int slotsPerEpoch = testSpec.getSlotsPerEpoch(bidSlot);
    when(gossipValidationHelper.isBidCompatibleWithHead(any())).thenReturn(false);
    when(gossipValidationHelper.getParentStateInBlockEpoch(any(), any(), any()))
        .thenReturn(new SafeFuture<>());

    for (int rootIndex = 0; rootIndex < 32; rootIndex++) {
      final Bytes32 previousEpochRoot = dataStructureUtil.randomBytes32();
      final SignedExecutionPayloadBid offHeadBid =
          signedBidForParent(
              parentBlockHash, previousEpochRoot, bidSlot, builderIndex, bid.getValue());
      mockBidValidation(offHeadBid);
      when(gossipValidationHelper.getSlotForBlockRoot(previousEpochRoot))
          .thenReturn(Optional.of(previousEpochStartSlot.plus(rootIndex % slotsPerEpoch)));

      assertThatSafeFuture(bidValidator.validate(offHeadBid, RECEIVED_AT))
          .isCompletedWithValue(
              ignoreBid(
                  offHeadBid,
                  "is not compatible with the current head branch (parent block hash %s, parent block root %s)",
                  parentBlockHash,
                  previousEpochRoot));
    }

    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
    verify(gossipValidationHelper, never())
        .isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
  }

  @TestTemplate
  void shouldIgnore_whenHeadChangesWhileRetrievingState() {
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);

    final SafeFuture<InternalValidationResult> result =
        bidValidator.validate(signedBid, RECEIVED_AT);

    assertThat(result).isNotDone();
    when(gossipValidationHelper.isBidCompatibleWithHead(bid)).thenReturn(false);
    stateFuture.complete(Optional.of(postState));

    assertThatSafeFuture(result)
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "is not compatible with the current head branch (parent block hash %s, parent block root %s)",
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldSaveForFuture_whenParentBlockIsNotAvailable() {
    when(gossipValidationHelper.getSlotForBlockRoot(parentBlockRoot)).thenReturn(Optional.empty());
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid,
                "parent block with root %s is unknown; saving for future processing",
                parentBlockRoot));
    verify(gossipValidationHelper, never()).getShufflingDependentRoot(any(), any());
  }

  @TestTemplate
  void shouldReject_whenBidSlotIsNotGreaterThanParentBlockSlot() {
    when(gossipValidationHelper.getSlotForBlockRoot(parentBlockRoot)).thenReturn(Optional.of(slot));

    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(signedBid, "slot %s is not greater than parent block slot %s", slot, slot));
  }

  @TestTemplate
  void shouldReject_whenBlockHashEqualsParentBlockHash() {
    final SignedExecutionPayloadBid bidWithMatchingBlockHashes =
        signedBidWithBlockHash(parentBlockHash);

    assertThatSafeFuture(bidValidator.validate(bidWithMatchingBlockHashes, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(bidWithMatchingBlockHashes, "block hash and parent block hash are the same"));
  }

  @TestTemplate
  void shouldSaveForFuture_whenStateIsUnavailable() {
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                signedBid,
                "state for parent block root %s at slot %s is unavailable; saving for future processing",
                parentBlockRoot,
                slot.decrement()));
  }

  @TestTemplate
  void shouldReject_whenPrevRandaoIsIncorrect() {
    final Bytes32 incorrectRandaoMix = dataStructureUtil.randomBytes32();
    when(gossipValidationHelper.getRandaoMixForCurrentEpoch(postState, slot))
        .thenReturn(incorrectRandaoMix);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                signedBid,
                "prev randao %s does not match expected RANDAO mix %s",
                bid.getPrevRandao(),
                incorrectRandaoMix));
  }

  @TestTemplate
  void shouldReject_whenBuilderIndexIsInvalid() {
    when(gossipValidationHelper.isActiveBuilder(builderIndex, postState, slot)).thenReturn(false);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(
            rejectBid(
                signedBid, "builder index %s is not valid, active, and non-slashed", builderIndex));
  }

  @TestTemplate
  void shouldIgnore_whenBuilderHasInsufficientBalance() {
    final UInt64 bidValue = UInt64.valueOf(1_000_000_000);
    final SignedExecutionPayloadBid insufficientBalanceBid = bidFromBuilder(builderIndex, bidValue);
    mockBidValidation(insufficientBalanceBid, builderIndex, bidValue);
    when(gossipValidationHelper.builderHasEnoughBalanceForBid(
            bidValue, builderIndex, postState, slot))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validate(insufficientBalanceBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(insufficientBalanceBid, "value exceeds the builder's excess balance"));
  }

  @TestTemplate
  void shouldIgnore_whenParentPayloadMayExitBuilder() {
    final SignedExecutionPayloadBid bidBuildingOnLatestPayload = bidBuildingOnLatestPayload();
    final Builder builder = getBuilder(builderIndex);
    final BuilderExitRequest matchingExit =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(builder.getExecutionAddress(), builder.getPublicKey());
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.of(parentEnvelopeWithExits(matchingExit)));
    mockBidValidation(bidBuildingOnLatestPayload);

    assertThatSafeFuture(bidValidator.validate(bidBuildingOnLatestPayload, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidBuildingOnLatestPayload, "parent payload may exit builder %s", builderIndex));
  }

  @TestTemplate
  void shouldIgnoreLocalCandidates_whenParentPayloadMayExitBuilder() {
    final SignedExecutionPayloadBid first =
        signedBidForParent(
            getLatestPayloadBlockHash(), parentBlockRoot, builderIndex, UInt64.valueOf(10_000));
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.of(parentEnvelopeWithExits()));
    mockBidValidation(first);
    assertThatSafeFuture(bidValidator.validate(first, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
    final Builder builder = getBuilder(builderIndex);
    final BuilderExitRequest matchingExit =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(builder.getExecutionAddress(), builder.getPublicKey());
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.of(parentEnvelopeWithExits(matchingExit)));

    // The first candidate misses the minimum increment; the second exceeds the builder's quota.
    for (final long value : new long[] {10_001, 20_000}) {
      when(gossipValidationHelper.getBuilderBidLimit(any(), any(), any()))
          .thenReturn(UInt64.valueOf(value == 10_001 ? 2 : 1));
      final SignedExecutionPayloadBid candidate =
          signedBidForParent(
              getLatestPayloadBlockHash(), parentBlockRoot, builderIndex, UInt64.valueOf(value));
      mockBidValidation(candidate);
      clearInvocations(gossipValidationHelper);

      assertThatSafeFuture(bidValidator.validateForGossip(candidate, RECEIVED_AT))
          .isCompletedWithValueMatching(
              result ->
                  result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
      verify(gossipValidationHelper, never()).getRecentlyImportedExecutionPayload(any());

      assertThatSafeFuture(localBidValidator.validate(candidate, RECEIVED_AT))
          .isCompletedWithValue(
              ignoreBid(candidate, "parent payload may exit builder %s", builderIndex));
    }
  }

  @TestTemplate
  void shouldAccept_whenParentPayloadExitDoesNotMatchBothBuilderFields() {
    final SignedExecutionPayloadBid bidBuildingOnLatestPayload = bidBuildingOnLatestPayload();
    final Builder builder = getBuilder(builderIndex);
    final Builder otherBuilder = getBuilder(builderIndex.increment());
    assertThat(otherBuilder.getPublicKey()).isNotEqualTo(builder.getPublicKey());
    assertThat(otherBuilder.getExecutionAddress()).isNotEqualTo(builder.getExecutionAddress());
    final BuilderExitRequest matchingAddressOnly =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(builder.getExecutionAddress(), otherBuilder.getPublicKey());
    final BuilderExitRequest matchingPublicKeyOnly =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(otherBuilder.getExecutionAddress(), builder.getPublicKey());
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(
            Optional.of(parentEnvelopeWithExits(matchingAddressOnly, matchingPublicKeyOnly)));
    mockBidValidation(bidBuildingOnLatestPayload);

    assertThatSafeFuture(bidValidator.validate(bidBuildingOnLatestPayload, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldAccept_whenBidDoesNotBuildOnLatestPayload() {
    final Bytes32 latestPayloadBlockHash = getLatestPayloadBlockHash();
    final Bytes32 differentParentBlockHash =
        latestPayloadBlockHash.equals(Bytes32.ZERO) ? Bytes32.fromHexString("0x01") : Bytes32.ZERO;
    final SignedExecutionPayloadBid bidBuildingOnDifferentPayload =
        signedBidForParent(differentParentBlockHash, parentBlockRoot, builderIndex, bid.getValue());
    final Builder builder = getBuilder(builderIndex);
    final BuilderExitRequest matchingExit =
        schemaDefinitions
            .getBuilderExitRequestSchema()
            .create(builder.getExecutionAddress(), builder.getPublicKey());
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.of(parentEnvelopeWithExits(matchingExit)));
    mockBidValidation(bidBuildingOnDifferentPayload);

    assertThatSafeFuture(bidValidator.validate(bidBuildingOnDifferentPayload, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldSaveForFuture_whenRequiredParentPayloadIsUnavailable() {
    final SignedExecutionPayloadBid bidBuildingOnLatestPayload = bidBuildingOnLatestPayload();
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.empty());
    mockBidValidation(bidBuildingOnLatestPayload);

    assertThatSafeFuture(bidValidator.validate(bidBuildingOnLatestPayload, RECEIVED_AT))
        .isCompletedWithValue(
            saveBidForFuture(
                bidBuildingOnLatestPayload,
                "parent execution payload is unavailable. Saving for future processing"));
  }

  @TestTemplate
  void shouldAccept_whenParentPayloadIsUnavailableForPreGloasParent() {
    final SignedExecutionPayloadBid bidBuildingOnLatestPayload = bidBuildingOnLatestPayload();
    when(spec.isExecutionPayloadEnvelopeAvailableAtSlot(slot.decrement())).thenReturn(false);
    when(gossipValidationHelper.getRecentlyImportedExecutionPayload(parentBlockRoot))
        .thenReturn(Optional.empty());
    mockBidValidation(bidBuildingOnLatestPayload);

    assertThatSafeFuture(bidValidator.validate(bidBuildingOnLatestPayload, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldReject_whenSignatureIsInvalid() {
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(false);
    final InternalValidationResult expectedResult =
        rejectBid(signedBid, "invalid execution payload bid signature");
    try (final LogCaptor logCaptor =
        LogCaptor.forClass(ExecutionPayloadBidGossipValidator.class, Level.TRACE)) {
      assertThatSafeFuture(bidValidator.validateForGossip(signedBid, RECEIVED_AT))
          .isCompletedWithValue(new ValidationResult(expectedResult, false));
      assertThat(logCaptor.getTraceLogs().getFirst())
          .isEqualTo(formatBidValidationLog(expectedResult));
    }
  }

  @TestTemplate
  void shouldIgnoreSeenBid() {
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
    verify(gossipValidationHelper).getGasLimitForExecutionPayload(parentBlockRoot, parentBlockHash);
    verify(gossipValidationHelper).getParentStateInBlockEpoch(any(), any(), any());
    verify(gossipValidationHelper)
        .isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
    clearInvocations(gossipValidationHelper);

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, bid.getValue().times(2));
    mockBidValidation(higherBid);
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                higherBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                slot,
                parentBlockHash,
                parentBlockRoot));
    verify(gossipValidationHelper, never())
        .builderHasEnoughBalanceForBid(any(), any(), any(), any());
    verify(gossipValidationHelper, never())
        .isSignatureValidWithRespectToBuilderIndex(any(), any(), any(), any());
  }

  @TestTemplate
  void shouldNotMarkAsSeenIfValidationFails() {
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(false);
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(rejectBid(signedBid, "invalid execution payload bid signature"));

    // Fix the signature mock and try again
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenReturn(true);

    // It should be accepted now, not ignored
    assertThatSafeFuture(bidValidator.validate(signedBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreBidWhenBuilderAddedDuringValidation() {
    // Create an incomplete future that we control
    final SafeFuture<Optional<BeaconState>> slowStateFuture = new SafeFuture<>();

    // Mock the first bid's validation to use the slow future
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(slowStateFuture);

    // Start validating the first bid (it will wait on slowStateFuture)
    final SafeFuture<InternalValidationResult> firstBidResult =
        bidValidator.validate(signedBid, RECEIVED_AT);

    // Reset the mock to return completed future for subsequent calls
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(postState)));

    // Validate and complete a second, lower bid from the same builder while first is in flight, so
    // the first bid still beats it and only the bid limit check can trigger
    final SignedExecutionPayloadBid secondBid =
        bidFromBuilder(builderIndex, bid.getValue().dividedBy(2));
    mockBidValidation(secondBid);
    final SafeFuture<InternalValidationResult> secondBidResult =
        bidValidator.validate(secondBid, RECEIVED_AT);

    // Wait for second bid to fully complete and use up the builder's bid limit
    assertThatSafeFuture(secondBidResult).isCompletedWithValue(ACCEPT);
    secondBidResult.join();

    // Now complete the first bid's validation
    slowStateFuture.complete(Optional.of(postState));

    // First bid should be ignored because the second bid used up the builder's bid limit
    assertThatSafeFuture(firstBidResult)
        .isCompletedWithValue(
            ignoreBid(
                signedBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                slot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldNotOverwriteHigherBidAcceptedWhileRetrievingState() {
    final SignedExecutionPayloadBid lowerBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(lowerBid);
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);

    final SafeFuture<InternalValidationResult> lowerBidResult =
        bidValidator.validate(lowerBid, RECEIVED_AT);
    assertThat(lowerBidResult).isNotDone();

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex.plus(1), UInt64.valueOf(11_000));
    mockBidValidation(higherBid);
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    stateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(lowerBidResult)
        .isCompletedWithValue(
            ignoreBid(
                lowerBid,
                "value is not higher than current highest of %s ETH",
                gweiToEth(UInt64.valueOf(11_000))));

    final SignedExecutionPayloadBid intermediateBid =
        bidFromBuilder(builderIndex.plus(2), UInt64.valueOf(11_050));
    mockBidValidation(intermediateBid);
    clearInvocations(gossipValidationHelper);
    assertThatSafeFuture(bidValidator.validate(intermediateBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                intermediateBid,
                "does not meet minimum increment threshold (%s%%); current highest is %s ETH and minimum required is %s ETH",
                MIN_BID_INCREMENT_PERCENTAGE,
                gweiToEth(UInt64.valueOf(11_000)),
                gweiToEth(UInt64.valueOf(11_110))));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());

    final SignedExecutionPayloadBid winningFollowUp =
        bidFromBuilder(builderIndex, UInt64.valueOf(12_000));
    mockBidValidation(winningFollowUp);
    assertThatSafeFuture(bidValidator.validate(winningFollowUp, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldNotUpdateHighestBidForConcurrentDuplicate() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    final SafeFuture<Optional<BeaconState>> firstStateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(firstStateFuture);
    final SafeFuture<InternalValidationResult> firstBidResult =
        bidValidator.validate(firstBid, RECEIVED_AT);
    assertThat(firstBidResult).isNotDone();

    final SignedExecutionPayloadBid duplicateBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(12_000));
    mockBidValidation(duplicateBid);
    final SafeFuture<Optional<BeaconState>> duplicateStateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(duplicateStateFuture);
    final SafeFuture<InternalValidationResult> duplicateBidResult =
        bidValidator.validate(duplicateBid, RECEIVED_AT);
    assertThat(duplicateBidResult).isNotDone();

    firstStateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(firstBidResult).isCompletedWithValue(ACCEPT);
    duplicateStateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(duplicateBidResult)
        .isCompletedWithValue(
            ignoreBid(
                duplicateBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                slot,
                parentBlockHash,
                parentBlockRoot));

    final SignedExecutionPayloadBid qualifyingBid =
        bidFromBuilder(builderIndex.plus(1), UInt64.valueOf(10_100));
    mockBidValidation(qualifyingBid);
    assertThatSafeFuture(bidValidator.validate(qualifyingBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnoreBidWhenBidLimitIsReachedAfterEarlyLimitCheck() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(20_000));
    final SignedExecutionPayloadBid secondBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    mockBidValidation(secondBid);

    // The signature check runs after the early bid limit check, so validating the second bid from
    // inside the first bid's signature check uses up the limit between the two limit checks
    final AtomicBoolean secondBidStarted = new AtomicBoolean(false);
    final AtomicReference<SafeFuture<InternalValidationResult>> secondBidResult =
        new AtomicReference<>();
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenAnswer(
            __ -> {
              if (secondBidStarted.compareAndSet(false, true)) {
                secondBidResult.set(bidValidator.validate(secondBid, RECEIVED_AT));
              }
              return true;
            });

    final SafeFuture<InternalValidationResult> firstBidResult =
        bidValidator.validate(firstBid, RECEIVED_AT);

    assertThatSafeFuture(secondBidResult.get()).isCompletedWithValue(ACCEPT);
    assertThatSafeFuture(firstBidResult)
        .isCompletedWithValue(
            ignoreBid(
                firstBid,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                slot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldIdentifyLocalCandidateWhenLimitReachedDuringGossipValidation() {
    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(higherBid);
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);
    final SafeFuture<ValidationResult> higherBidResult =
        bidValidator.validateForGossip(higherBid, RECEIVED_AT);
    assertThat(higherBidResult).isNotDone();

    final SignedExecutionPayloadBid lowerBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(lowerBid);
    assertThatSafeFuture(bidValidator.validate(lowerBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    stateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(higherBidResult)
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
  }

  @TestTemplate
  void shouldIdentifySubPercentageLocalCandidateAfterConcurrentGossipUpdate() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid inFlightBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_201));
    mockBidValidation(inFlightBid);
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);
    final SafeFuture<ValidationResult> inFlightResult =
        bidValidator.validateForGossip(inFlightBid, RECEIVED_AT);
    assertThat(inFlightResult).isNotDone();

    final SignedExecutionPayloadBid concurrentBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_200));
    mockBidValidation(concurrentBid);
    assertThatSafeFuture(bidValidator.validate(concurrentBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    stateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(inFlightResult)
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());

    final SignedExecutionPayloadBid thresholdBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_302));
    mockBidValidation(thresholdBid);
    assertThatSafeFuture(bidValidator.validate(thresholdBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldNotIdentifyLocalCandidateBelowHigherGossipBidAcceptedConcurrently() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(3));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid lowerBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_150));
    mockBidValidation(lowerBid);
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);
    final SafeFuture<ValidationResult> lowerBidResult =
        bidValidator.validateForGossip(lowerBid, RECEIVED_AT);
    assertThat(lowerBidResult).isNotDone();

    final SignedExecutionPayloadBid higherBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_200));
    mockBidValidation(higherBid);
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    stateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(lowerBidResult)
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && !result.requiresLocalValidation());
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValueMatching(InternalValidationResult::isIgnore);

    final SignedExecutionPayloadBid followUpBid =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_400));
    mockBidValidation(followUpBid);
    assertThatSafeFuture(bidValidator.validate(followUpBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldKeepSubIncrementBidLocalOnlyWhenHighestBidIsEvictedDuringValidation() {
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SignedExecutionPayloadBid localOnly =
        bidFromBuilder(builderIndex, UInt64.valueOf(10_001));
    mockBidValidation(localOnly);
    final SafeFuture<Optional<BeaconState>> stateFuture = new SafeFuture<>();
    when(gossipValidationHelper.getParentStateInBlockEpoch(slot.decrement(), parentBlockRoot, slot))
        .thenReturn(stateFuture);
    assertThatSafeFuture(bidValidator.validateForGossip(localOnly, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    final SafeFuture<InternalValidationResult> localResult =
        localBidValidator.validate(localOnly, RECEIVED_AT);
    assertThat(localResult).isNotDone();

    for (int i = 0; i < HIGHEST_BID_SET_SIZE; i++) {
      final SignedExecutionPayloadBid otherParentBid =
          signedBidForParent(
              dataStructureUtil.randomBytes32(),
              dataStructureUtil.randomBytes32(),
              builderIndex,
              UInt64.valueOf(20_000));
      mockBidValidation(otherParentBid);
      assertThatSafeFuture(bidValidator.validate(otherParentBid, RECEIVED_AT))
          .isCompletedWithValue(ACCEPT);
    }

    stateFuture.complete(Optional.of(postState));
    assertThatSafeFuture(localResult).isCompletedWithValue(ACCEPT);
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldKeepOverLimitBidLocalOnlyWhenCountIsEvictedDuringValidation() {
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.valueOf(10_000));
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    final SpecVersion specVersion = mock(SpecVersion.class);
    final MiscHelpers miscHelpers = mock(MiscHelpers.class);
    when(miscHelpers.computeSigningRoot(any(Bytes.class), any(Bytes32.class)))
        .thenReturn(dataStructureUtil.randomBytes32());
    when(specVersion.miscHelpers()).thenReturn(miscHelpers);
    when(spec.atSlot(any())).thenReturn(specVersion);
    final SignedExecutionPayloadBid localOnly =
        bidFromBuilder(builderIndex, UInt64.valueOf(20_000));
    mockBidValidation(localOnly);
    final AtomicBoolean evicted = new AtomicBoolean(false);
    when(gossipValidationHelper.isSignatureValidWithRespectToBuilderIndex(
            any(), any(), any(), any()))
        .thenAnswer(
            __ -> {
              if (evicted.compareAndSet(false, true)) {
                for (int i = 1; i <= MAX_SLOTS_TO_TRACK_BUILDERS_BIDS; i++) {
                  final SignedExecutionPayloadBid otherSlotBid =
                      signedBidForParent(
                          parentBlockHash,
                          parentBlockRoot,
                          slot.plus(i),
                          builderIndex,
                          UInt64.valueOf(30_000));
                  mockBidValidation(otherSlotBid);
                  assertThatSafeFuture(bidValidator.validate(otherSlotBid, RECEIVED_AT))
                      .isCompletedWithValue(ACCEPT);
                }
              }
              return true;
            });

    assertLocalCandidateIsValid(localOnly);
    assertThat(evicted).isTrue();
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldEvictOldestSlotAfterMaxSlotsTracked() {
    final UInt64 startSlot = UInt64.valueOf(100);
    final UInt64 sameBuilder = builderIndex;
    final SpecVersion specVersion = mock(SpecVersion.class);
    final MiscHelpers miscHelpers = mock(MiscHelpers.class);
    when(miscHelpers.computeSigningRoot(any(Bytes.class), any(Bytes32.class)))
        .thenReturn(Bytes32.random());
    when(specVersion.miscHelpers()).thenReturn(miscHelpers);
    when(spec.atSlot(any())).thenReturn(specVersion);

    // Submit bids for MAX_SLOTS_TO_TRACK_BUILDERS_BIDS + 1 slots to fill the cache and evict oldest
    // entries
    for (int i = 0; i < MAX_SLOTS_TO_TRACK_BUILDERS_BIDS + 1; i++) {
      final UInt64 bidValue = UInt64.valueOf(1000 + i);
      final SignedExecutionPayloadBid bid =
          signedBidForParent(
              parentBlockHash, parentBlockRoot, startSlot.plus(i), sameBuilder, bidValue);
      mockBidValidation(bid, sameBuilder, bidValue);
      assertThatSafeFuture(bidValidator.validate(bid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
    }

    // Submit another bid for slot 100 which has been evicted and should be accepted
    final SignedExecutionPayloadBid bidForEvictedSlot =
        signedBidForParent(
            parentBlockHash, parentBlockRoot, startSlot, sameBuilder, UInt64.valueOf(2000));
    mockBidValidation(bidForEvictedSlot, sameBuilder, UInt64.valueOf(2000));
    assertThatSafeFuture(bidValidator.validate(bidForEvictedSlot, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);

    // Submit another bid for most recent slot which is still in cache and should be ignored
    final UInt64 cachedSlot = startSlot.plus(MAX_SLOTS_TO_TRACK_BUILDERS_BIDS);
    final SignedExecutionPayloadBid bidForCachedSlot =
        signedBidForParent(
            parentBlockHash, parentBlockRoot, cachedSlot, sameBuilder, UInt64.valueOf(3000));
    mockBidValidation(bidForCachedSlot, sameBuilder, UInt64.valueOf(3000));
    assertThatSafeFuture(bidValidator.validate(bidForCachedSlot, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                bidForCachedSlot,
                "builder has reached its bid limit of %s for slot %s, parent block hash %s and parent block root %s",
                UInt64.ONE,
                cachedSlot,
                parentBlockHash,
                parentBlockRoot));
  }

  @TestTemplate
  void shouldAccept_whenBidMeetsMinimumIncrementThreshold() {
    // First bid with known value
    final UInt64 firstBidValue = UInt64.valueOf(10000);
    final SignedExecutionPayloadBid firstBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, firstBidValue);
    mockBidValidation(firstBid, builderIndex, firstBidValue);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    // Second bid at exactly MIN_BID_INCREMENT_PERCENTAGE higher
    final UInt64 secondBidValue =
        firstBidValue.times(100 + MIN_BID_INCREMENT_PERCENTAGE).dividedBy(100);
    final UInt64 differentBuilderIndex = builderIndex.plus(1);
    final SignedExecutionPayloadBid secondBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, differentBuilderIndex, secondBidValue);

    mockBidValidation(secondBid, differentBuilderIndex, secondBidValue);
    assertThatSafeFuture(bidValidator.validate(secondBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldIgnore_whenBidBelowMinimumIncrementThreshold() {
    // First bid with known value
    final UInt64 firstBidValue = UInt64.valueOf(1_000_000_000);
    final SignedExecutionPayloadBid firstBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, firstBidValue);
    mockBidValidation(firstBid, builderIndex, firstBidValue);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    // Second bid at half the threshold percentage (below MIN_BID_INCREMENT_PERCENTAGE threshold)
    final UInt64 secondBidValue =
        firstBidValue.times(200 + MIN_BID_INCREMENT_PERCENTAGE).dividedBy(200);
    final UInt64 differentBuilderIndex = builderIndex.plus(1);
    final SignedExecutionPayloadBid secondBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, differentBuilderIndex, secondBidValue);

    final UInt64 minIncrement = firstBidValue.times(MIN_BID_INCREMENT_PERCENTAGE).dividedBy(100);
    final UInt64 minRequiredBid = firstBidValue.plus(minIncrement);

    mockBidValidation(secondBid, differentBuilderIndex, secondBidValue);
    clearInvocations(gossipValidationHelper);
    assertThatSafeFuture(bidValidator.validate(secondBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                secondBid,
                "does not meet minimum increment threshold (%s%%); current highest is %s ETH and minimum required is %s ETH",
                MIN_BID_INCREMENT_PERCENTAGE,
                gweiToEth(firstBidValue),
                gweiToEth(minRequiredBid)));
    verify(gossipValidationHelper, never()).getParentStateInBlockEpoch(any(), any(), any());
  }

  @TestTemplate
  void shouldIgnore_whenBidEqualsZeroValueHighestBid() {
    // Allow more than one bid from the builder, so only the highest bid check can trigger
    when(gossipValidationHelper.getBuilderBidLimit(builderIndex, postState, slot))
        .thenReturn(UInt64.valueOf(2));
    final SignedExecutionPayloadBid firstBid = bidFromBuilder(builderIndex, UInt64.ZERO);
    mockBidValidation(firstBid);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    // The percentage increment of a 0 highest bid is 0, but a bid must still be strictly higher
    final SignedExecutionPayloadBid equalBid = bidFromBuilder(builderIndex, UInt64.ZERO);
    mockBidValidation(equalBid);
    assertThatSafeFuture(bidValidator.validate(equalBid, RECEIVED_AT))
        .isCompletedWithValue(
            ignoreBid(
                equalBid,
                "value is not higher than current highest of %s ETH",
                gweiToEth(UInt64.ZERO)));

    final SignedExecutionPayloadBid higherBid = bidFromBuilder(builderIndex, UInt64.ONE);
    mockBidValidation(higherBid);
    assertThatSafeFuture(bidValidator.validate(higherBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  @TestTemplate
  void shouldAccept_whenBidWellAboveMinimumIncrementThreshold() {
    // First bid with known value
    final UInt64 firstBidValue = UInt64.valueOf(10000);
    final SignedExecutionPayloadBid firstBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, firstBidValue);
    mockBidValidation(firstBid, builderIndex, firstBidValue);
    assertThatSafeFuture(bidValidator.validate(firstBid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);

    // Second bid at 5x the threshold percentage (well above MIN_BID_INCREMENT_PERCENTAGE threshold)
    final UInt64 secondBidValue =
        firstBidValue.times(100 + (5 * MIN_BID_INCREMENT_PERCENTAGE)).dividedBy(100);
    final UInt64 differentBuilderIndex = builderIndex.plus(1);
    final SignedExecutionPayloadBid secondBid =
        signedBidForParent(parentBlockHash, parentBlockRoot, differentBuilderIndex, secondBidValue);

    mockBidValidation(secondBid, differentBuilderIndex, secondBidValue);
    assertThatSafeFuture(bidValidator.validate(secondBid, RECEIVED_AT))
        .isCompletedWithValue(ACCEPT);
  }

  private void mockBidValidation(
      final SignedExecutionPayloadBid bid, final UInt64 builderIndex, final UInt64 bidValue) {
    final ExecutionPayloadBid message = bid.getMessage();
    final UInt64 slot = message.getSlot();
    mockInclusionListContext(message, spec.atSlot(slot));
    final ProposerPreferences matchingPreferences = mock(ProposerPreferences.class);
    when(matchingPreferences.getValidatorIndex()).thenReturn(PROPOSER_INDEX);
    when(matchingPreferences.getFeeRecipient()).thenReturn(message.getFeeRecipient());
    when(matchingPreferences.getTargetGasLimit()).thenReturn(message.getGasLimit());
    when(gossipValidationHelper.getShufflingDependentRoot(message.getParentBlockRoot(), slot))
        .thenReturn(Optional.of(dependentRoot));
    when(proposerPreferencesManager.getProposerPreferences(slot, dependentRoot))
        .thenReturn(Optional.of(matchingPreferences));
    when(gossipValidationHelper.isSlotCurrentOrNext(slot)).thenReturn(true);
    when(gossipValidationHelper.getGasLimitForExecutionPayload(
            message.getParentBlockRoot(), message.getParentBlockHash()))
        .thenReturn(Optional.of(message.getGasLimit()));
    when(gossipValidationHelper.getSlotForBlockRoot(message.getParentBlockRoot()))
        .thenReturn(Optional.of(slot.decrement()));
    when(gossipValidationHelper.getParentStateInBlockEpoch(
            slot.decrement(), message.getParentBlockRoot(), slot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(postState)));
    when(gossipValidationHelper.isActiveBuilder(builderIndex, postState, slot)).thenReturn(true);
    when(gossipValidationHelper.getRandaoMixForCurrentEpoch(postState, slot))
        .thenReturn(message.getPrevRandao());
    when(gossipValidationHelper.builderHasEnoughBalanceForBid(
            bidValue, builderIndex, postState, slot))
        .thenReturn(true);
  }

  private void mockInclusionListContext(
      final ExecutionPayloadBid message, final SpecVersion specVersion) {
    if (message instanceof ExecutionPayloadBidHeze hezeBid) {
      final InclusionListUtil inclusionListUtil = mock(InclusionListUtil.class);
      when(inclusionListUtil.isInclusionListBitsInclusive(any(), any())).thenCallRealMethod();
      when(inclusionListUtil.getInclusionListCommittee(postState, message.getSlot().decrement()))
          .thenReturn(
              new IntArrayList(
                  IntStream.range(0, hezeBid.getInclusionListBits().size()).toArray()));
      when(specVersion.getInclusionListUtil()).thenReturn(Optional.of(inclusionListUtil));
      when(gossipValidationHelper.getInclusionListKey(
              message.getParentBlockRoot(), postState, message.getSlot()))
          .thenReturn(new SlotAndBlockRoot(message.getSlot().decrement(), dependentRoot));
    }
  }

  @FormatMethod
  private InternalValidationResult rejectBid(
      final SignedExecutionPayloadBid signedBid,
      final String descriptionTemplate,
      final Object... args) {
    return reject("%s", formatBidMessage(signedBid, descriptionTemplate, args));
  }

  @FormatMethod
  private InternalValidationResult ignoreBid(
      final SignedExecutionPayloadBid signedBid,
      final String descriptionTemplate,
      final Object... args) {
    return ignore(formatBidMessage(signedBid, descriptionTemplate, args));
  }

  @FormatMethod
  private InternalValidationResult saveBidForFuture(
      final SignedExecutionPayloadBid signedBid,
      final String descriptionTemplate,
      final Object... args) {
    return saveForFuture(formatBidMessage(signedBid, descriptionTemplate, args));
  }

  @FormatMethod
  private String formatBidMessage(
      final SignedExecutionPayloadBid signedBid,
      final String descriptionTemplate,
      final Object... args) {
    return String.format(
        "%s: %s",
        formatBidContext(signedBid.getMessage()), String.format(descriptionTemplate, args));
  }

  private String formatBidContext(final ExecutionPayloadBid executionPayloadBid) {
    return String.format(
        "Execution payload bid (builder index %s, slot %s, value %s ETH)",
        executionPayloadBid.getBuilderIndex(),
        executionPayloadBid.getSlot(),
        gweiToEth(executionPayloadBid.getValue()));
  }

  private String formatBidValidationLog(final InternalValidationResult validationResult) {
    return String.format(
        "ExecutionPayloadBid Gossip Validation Result: %s, reason: %s",
        validationResult.code(), validationResult.getDescription().orElseThrow());
  }

  private void mockBidValidation(final SignedExecutionPayloadBid bid) {
    mockBidValidation(bid, bid.getMessage().getBuilderIndex(), bid.getMessage().getValue());
  }

  private void assertLocalCandidateIsValid(final SignedExecutionPayloadBid bid) {
    assertThatSafeFuture(bidValidator.validateForGossip(bid, RECEIVED_AT))
        .isCompletedWithValueMatching(
            result ->
                result.gossipValidationResult().isIgnore() && result.requiresLocalValidation());
    assertThatSafeFuture(localBidValidator.validate(bid, RECEIVED_AT)).isCompletedWithValue(ACCEPT);
  }

  private SignedExecutionPayloadBid bidFromBuilder(
      final UInt64 builderIndex, final UInt64 bidValue) {
    return signedBidForParent(parentBlockHash, parentBlockRoot, builderIndex, bidValue);
  }

  private SignedExecutionPayloadBid signedBidWithGasLimit(final UInt64 gasLimit) {
    final ExecutionPayloadBid bidWithGasLimit =
        bid.getSchema()
            .create(
                bid.getParentBlockHash(),
                bid.getParentBlockRoot(),
                bid.getBlockHash(),
                bid.getPrevRandao(),
                bid.getFeeRecipient(),
                gasLimit,
                bid.getBuilderIndex(),
                bid.getSlot(),
                bid.getValue(),
                bid.getExecutionPayment(),
                bid.getBlobKzgCommitments(),
                bid.getExecutionRequestsRoot());
    return dataStructureUtil.randomSignedExecutionPayloadBid(bidWithGasLimit);
  }

  private SignedExecutionPayloadBid signedBidWithBlockHash(final Bytes32 blockHash) {
    final ExecutionPayloadBid bidWithBlockHash =
        bid.getSchema()
            .create(
                bid.getParentBlockHash(),
                bid.getParentBlockRoot(),
                blockHash,
                bid.getPrevRandao(),
                bid.getFeeRecipient(),
                bid.getGasLimit(),
                bid.getBuilderIndex(),
                bid.getSlot(),
                bid.getValue(),
                bid.getExecutionPayment(),
                bid.getBlobKzgCommitments(),
                bid.getExecutionRequestsRoot());
    return dataStructureUtil.randomSignedExecutionPayloadBid(bidWithBlockHash);
  }

  private SignedExecutionPayloadBid signedBidWithBlobKzgCommitments(
      final int blobKzgCommitmentsCount) {
    final var bidBlobKzgCommitments =
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .getBlobKzgCommitmentsSchema()
            .createFromElements(
                dataStructureUtil.randomBlobKzgCommitments(blobKzgCommitmentsCount).asList());
    final ExecutionPayloadBid bidWithBlobKzgCommitments =
        bid.getSchema()
            .create(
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
                bidBlobKzgCommitments,
                bid.getExecutionRequestsRoot());
    return dataStructureUtil.randomSignedExecutionPayloadBid(bidWithBlobKzgCommitments);
  }

  private SignedExecutionPayloadBid signedBidForParent(
      final Bytes32 parentHash,
      final Bytes32 parentRoot,
      final UInt64 builderIndex,
      final UInt64 value) {
    return signedBidForParent(parentHash, parentRoot, bid.getSlot(), builderIndex, value);
  }

  private SignedExecutionPayloadBid signedBidForParent(
      final Bytes32 parentHash,
      final Bytes32 parentRoot,
      final UInt64 slot,
      final UInt64 builderIndex,
      final UInt64 value) {
    final ExecutionPayloadBid bidForParent =
        bid.getSchema()
            .create(
                parentHash,
                parentRoot,
                bid.getBlockHash(),
                bid.getPrevRandao(),
                bid.getFeeRecipient(),
                bid.getGasLimit(),
                builderIndex,
                slot,
                value,
                bid.getExecutionPayment(),
                bid.getBlobKzgCommitments(),
                bid.getExecutionRequestsRoot());
    return dataStructureUtil.randomSignedExecutionPayloadBid(bidForParent);
  }

  private BeaconState stateWithBuilderVersion(final int builderVersion) {
    return postState.updated(
        mutableState -> {
          final SszMutableList<Builder> builders =
              MutableBeaconStateGloas.required(mutableState).getBuilders();
          builders.set(
              builderIndex.intValue(),
              dataStructureUtil.builderBuilder().version(builderVersion).build());
        });
  }

  private void mockProposerPreferences(
      final SignedExecutionPayloadBid signedBid, final UInt64 targetGasLimit) {
    final ProposerPreferences proposerPreferences = mock(ProposerPreferences.class);
    when(proposerPreferences.getValidatorIndex()).thenReturn(PROPOSER_INDEX);
    when(proposerPreferences.getFeeRecipient())
        .thenReturn(signedBid.getMessage().getFeeRecipient());
    when(proposerPreferences.getTargetGasLimit()).thenReturn(targetGasLimit);
    when(proposerPreferencesManager.getProposerPreferences(
            signedBid.getMessage().getSlot(), dependentRoot))
        .thenReturn(Optional.of(proposerPreferences));
  }

  private SignedExecutionPayloadBid bidBuildingOnLatestPayload() {
    return signedBidForParent(
        getLatestPayloadBlockHash(), parentBlockRoot, builderIndex, bid.getValue());
  }

  private Bytes32 getLatestPayloadBlockHash() {
    return BeaconStateGloas.required(postState).getLatestExecutionPayloadBid().getBlockHash();
  }

  private Builder getBuilder(final UInt64 index) {
    return BeaconStateGloas.required(postState).getBuilders().get(index.intValue());
  }

  private SignedExecutionPayloadEnvelope parentEnvelopeWithExits(
      final BuilderExitRequest... builderExits) {
    final SignedExecutionPayloadEnvelope randomEnvelope =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(slot.longValue());
    final ExecutionPayloadEnvelope message = randomEnvelope.getMessage();
    final ExecutionRequestsGloas executionRequests =
        ExecutionRequestsGloas.required(
            dataStructureUtil
                .randomExecutionRequestsBuilder(slot)
                .builderExits(() -> List.of(builderExits))
                .build());
    final ExecutionPayloadEnvelope parentEnvelope =
        schemaDefinitions
            .getExecutionPayloadEnvelopeSchema()
            .create(
                message.getPayload(),
                executionRequests,
                message.getBuilderIndex(),
                parentBlockRoot,
                message.getParentBeaconBlockRoot());
    return schemaDefinitions
        .getSignedExecutionPayloadEnvelopeSchema()
        .create(parentEnvelope, randomEnvelope.getSignature());
  }
}
