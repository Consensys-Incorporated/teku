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

package tech.pegasys.teku.services.beaconchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.state.AnchorPoint;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StorageUpdateChannel;
import tech.pegasys.teku.storage.api.WeakSubjectivityState;
import tech.pegasys.teku.storage.api.WeakSubjectivityUpdate;
import tech.pegasys.teku.weaksubjectivity.WeakSubjectivityCalculator;
import tech.pegasys.teku.weaksubjectivity.config.WeakSubjectivityConfig;

public class WeakSubjectivityInitializerTest {

  private final StorageQueryChannel queryChannel = mock(StorageQueryChannel.class);
  private final StorageUpdateChannel updateChannel = mock(StorageUpdateChannel.class);
  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final WeakSubjectivityConfig defaultConfig =
      WeakSubjectivityConfig.builder().specProvider(spec).build();
  private final WeakSubjectivityInitializer initializer = new WeakSubjectivityInitializer();
  private final Spec izarSpec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
  private final UInt64 firstIzarSlot = izarSpec.computeStartSlotAtEpoch(UInt64.ONE);

  @BeforeEach
  public void setup() {
    when(updateChannel.onWeakSubjectivityUpdate(any())).thenReturn(SafeFuture.COMPLETE);
  }

  @Test
  public void finalizeAndStoreConfig_nothingStored_noNewArgs() {
    // Nothing is stored
    when(queryChannel.getWeakSubjectivityState())
        .thenReturn(SafeFuture.completedFuture(WeakSubjectivityState.empty()));

    final SafeFuture<WeakSubjectivityConfig> result =
        initializer.finalizeAndStoreConfig(defaultConfig, queryChannel, updateChannel);

    assertThat(result).isCompleted();
    verify(queryChannel).getWeakSubjectivityState();
    verify(updateChannel, never()).onWeakSubjectivityUpdate(any());
    assertThat(safeJoin(result)).isEqualTo(defaultConfig);
  }

  @Test
  public void finalizeAndStoreConfig_nothingStored_withNewArgs() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final Checkpoint cliCheckpoint = dataStructureUtil.randomCheckpoint();
    final WeakSubjectivityConfig cliConfig =
        WeakSubjectivityConfig.builder()
            .specProvider(spec)
            .weakSubjectivityCheckpoint(cliCheckpoint)
            .build();

    // Nothing is stored
    when(queryChannel.getWeakSubjectivityState())
        .thenReturn(SafeFuture.completedFuture(WeakSubjectivityState.empty()));

    final SafeFuture<WeakSubjectivityConfig> result =
        initializer.finalizeAndStoreConfig(cliConfig, queryChannel, updateChannel);

    assertThat(result).isCompleted();
    verify(queryChannel).getWeakSubjectivityState();
    verify(updateChannel)
        .onWeakSubjectivityUpdate(
            WeakSubjectivityUpdate.setWeakSubjectivityCheckpoint(cliCheckpoint));
    assertThat(safeJoin(result)).isEqualTo(cliConfig);
  }

  @Test
  public void finalizeAndStoreConfig_withStoredCheckpoint_noNewArgs() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

    // Setup storage
    final Checkpoint storedCheckpoint = dataStructureUtil.randomCheckpoint();
    final WeakSubjectivityState storedState =
        WeakSubjectivityState.create(Optional.of(storedCheckpoint));
    when(queryChannel.getWeakSubjectivityState())
        .thenReturn(SafeFuture.completedFuture(storedState));

    final SafeFuture<WeakSubjectivityConfig> result =
        initializer.finalizeAndStoreConfig(defaultConfig, queryChannel, updateChannel);

    assertThat(result).isCompleted();
    verify(queryChannel).getWeakSubjectivityState();
    verify(updateChannel, never()).onWeakSubjectivityUpdate(any());
    assertThat(safeJoin(result))
        .isEqualTo(WeakSubjectivityConfig.builder(storedState).specProvider(spec).build());
  }

  @Test
  public void finalizeAndStoreConfig_withStoredCheckpoint_withNewDistinctArgs() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final Checkpoint cliCheckpoint = dataStructureUtil.randomCheckpoint();
    final WeakSubjectivityConfig cliConfig =
        WeakSubjectivityConfig.builder()
            .specProvider(spec)
            .weakSubjectivityCheckpoint(cliCheckpoint)
            .suppressWSPeriodChecksUntilEpoch(UInt64.valueOf(123))
            .build();

    // Setup storage
    final Checkpoint storedCheckpoint = dataStructureUtil.randomCheckpoint();
    final WeakSubjectivityState storedState =
        WeakSubjectivityState.create(Optional.of(storedCheckpoint));
    when(queryChannel.getWeakSubjectivityState())
        .thenReturn(SafeFuture.completedFuture(storedState));

    final SafeFuture<WeakSubjectivityConfig> result =
        initializer.finalizeAndStoreConfig(cliConfig, queryChannel, updateChannel);

    assertThat(result).isCompleted();
    verify(queryChannel).getWeakSubjectivityState();
    verify(updateChannel)
        .onWeakSubjectivityUpdate(
            WeakSubjectivityUpdate.setWeakSubjectivityCheckpoint(cliCheckpoint));
    assertThat(safeJoin(result)).isEqualTo(cliConfig);
  }

  @Test
  public void finalizeAndStoreConfig_withStoredCheckpoint_withConsistentCLIArgs() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final Checkpoint cliCheckpoint = dataStructureUtil.randomCheckpoint();
    final WeakSubjectivityConfig cliConfig =
        WeakSubjectivityConfig.builder()
            .specProvider(spec)
            .weakSubjectivityCheckpoint(cliCheckpoint)
            .build();

    // Setup storage
    final WeakSubjectivityState storedState =
        WeakSubjectivityState.create(Optional.of(cliCheckpoint));
    when(queryChannel.getWeakSubjectivityState())
        .thenReturn(SafeFuture.completedFuture(storedState));

    final SafeFuture<WeakSubjectivityConfig> result =
        initializer.finalizeAndStoreConfig(cliConfig, queryChannel, updateChannel);

    assertThat(result).isCompleted();
    verify(queryChannel).getWeakSubjectivityState();
    verify(updateChannel, never()).onWeakSubjectivityUpdate(any());
    assertThat(safeJoin(result)).isEqualTo(cliConfig);
  }

  @Test
  public void validateInitialAnchor_forGenesisAtGenesisSlot() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(UInt64.ZERO, spec.fork(UInt64.ZERO));

    // Should not throw
    initializer.validateInitialAnchor(anchor, UInt64.ZERO, spec, Optional.empty());
  }

  @Test
  public void validateInitialAnchor_forGenesisAfterGenesisSlot() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(UInt64.ZERO, spec.fork(UInt64.ZERO));

    // Should not throw
    initializer.validateInitialAnchor(anchor, UInt64.valueOf(10), spec, Optional.empty());
  }

  @Test
  public void validateInitialAnchor_shouldRejectGloasGenesisCommittingToItsOwnPayload() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    // The layout of Gloas genesis states written by earlier Teku versions: the genesis block is
    // FULL and used to rely on a synthetic genesis payload that no longer exists
    final AnchorPoint anchor = gloasAnchor(gloasSpec, UInt64.ZERO, true);

    assertThatThrownBy(
            () ->
                initializer.validateInitialAnchor(anchor, UInt64.ZERO, gloasSpec, Optional.empty()))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("Regenerate the genesis state");
  }

  @Test
  public void validateInitialAnchor_shouldAcceptACheckpointStateOnPq() {
    final Spec pqSpec = TestSpecFactory.createMinimalPq();
    final ChainBuilder chainBuilder = ChainBuilder.create(pqSpec);
    final SignedBlockAndState genesis = chainBuilder.generateGenesis();
    final SignedBlockAndState checkpoint =
        chainBuilder.generateBlockAtSlot(pqSpec.computeStartSlotAtEpoch(UInt64.ONE));
    final UInt64 currentSlot = pqSpec.computeStartSlotAtEpoch(UInt64.valueOf(4));
    // Checks the anchor against PQ's weak subjectivity period, on the core's stake
    final Optional<WeakSubjectivityCalculator> wsCalculator =
        Optional.of(WeakSubjectivityCalculator.create(pqSpec));

    assertThatCode(
            () ->
                initializer.validateInitialAnchor(
                    AnchorPoint.fromInitialBlockAndState(pqSpec, checkpoint),
                    currentSlot,
                    pqSpec,
                    wsCalculator))
        .doesNotThrowAnyException();
    assertThatCode(
            () ->
                initializer.validateInitialAnchor(
                    AnchorPoint.fromGenesisState(pqSpec, genesis.getState()),
                    currentSlot,
                    pqSpec,
                    wsCalculator))
        .doesNotThrowAnyException();
  }

  @Test
  public void validateInitialAnchor_shouldAcceptTheStateOfTheLastBlockBeforeIzar() {
    final ChainBuilder chainBuilder = createChainUpgradingToIzar();
    final BeaconState hezeState =
        chainBuilder.generateBlockAtSlot(firstIzarSlot.minus(1)).getState();
    final AnchorPoint anchor = AnchorPoint.fromInitialState(izarSpec, hezeState);

    // The anchor is the first Izar checkpoint, though its state is from Heze
    assertThat(anchor.getEpochStartSlot()).isEqualTo(firstIzarSlot);
    assertThat(hezeState.toVersionPq()).isEmpty();
    assertThatCode(() -> validateAnchorOnIzarSpec(anchor)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  public void validateInitialAnchor_shouldRejectAStateUpgradedToIzarAfterItsLatestBlock(
      final int emptyIzarEpochs) throws Exception {
    final ChainBuilder chainBuilder = createChainUpgradingToIzar();
    final UInt64 lastHezeSlot = firstIzarSlot.minus(1);
    final SignedBlockAndState block = chainBuilder.generateBlockAtSlot(lastHezeSlot);
    final UInt64 stateSlot =
        firstIzarSlot.plus(izarSpec.getSlotsPerEpoch(firstIzarSlot) * emptyIzarEpochs);
    final AnchorPoint anchor =
        AnchorPoint.fromInitialState(izarSpec, izarSpec.processSlots(block.getState(), stateSlot));

    assertThatThrownBy(() -> validateAnchorOnIzarSpec(anchor))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("state at slot " + stateSlot)
        .hasMessageContaining("block at slot " + lastHezeSlot)
        .hasMessageContaining(block.getStateRoot().toHexString());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  public void validateInitialAnchor_shouldAcceptAStateWhoseLatestBlockIsFromIzar(
      final int emptyIzarEpochs) throws Exception {
    final ChainBuilder chainBuilder = createChainUpgradingToIzar();
    final BeaconState postState = chainBuilder.generateBlockAtSlot(firstIzarSlot).getState();
    final BeaconState state =
        emptyIzarEpochs == 0
            ? postState
            : izarSpec.processSlots(
                postState, firstIzarSlot.plus(izarSpec.getSlotsPerEpoch(firstIzarSlot)));
    final AnchorPoint anchor = AnchorPoint.fromInitialState(izarSpec, state);

    assertThatCode(() -> validateAnchorOnIzarSpec(anchor)).doesNotThrowAnyException();
  }

  private ChainBuilder createChainUpgradingToIzar() {
    final ChainBuilder chainBuilder = ChainBuilder.create(izarSpec);
    chainBuilder.initializeGenesis(
        PqTestGenesis.createHezeGenesisStateWithPqRegistrations(
            izarSpec, chainBuilder.getValidatorKeys()));
    return chainBuilder;
  }

  private void validateAnchorOnIzarSpec(final AnchorPoint anchor) {
    initializer.validateInitialAnchor(
        anchor,
        izarSpec.computeStartSlotAtEpoch(anchor.getEpoch().plus(3)),
        izarSpec,
        Optional.of(WeakSubjectivityCalculator.create(izarSpec)));
  }

  @Test
  public void validateGloasGenesisAnchor_shouldAcceptEmptyGenesis() {
    final AnchorPoint anchor =
        gloasAnchor(TestSpecFactory.createMinimalGloas(), UInt64.ZERO, false);

    assertThatCode(() -> initializer.validateGloasGenesisAnchor(anchor)).doesNotThrowAnyException();
  }

  @Test
  public void validateGloasGenesisAnchor_shouldIgnoreAnchorsAfterGenesis() {
    // A checkpoint or finalized anchor whose block is FULL is the normal case
    final AnchorPoint anchor = gloasAnchor(TestSpecFactory.createMinimalGloas(), UInt64.ONE, true);

    assertThatCode(() -> initializer.validateGloasGenesisAnchor(anchor)).doesNotThrowAnyException();
  }

  @Test
  public void validateGloasGenesisAnchor_shouldIgnorePreGloasGenesis() {
    final AnchorPoint anchor =
        new DataStructureUtil(spec).randomAnchorPoint(UInt64.ZERO, spec.fork(UInt64.ZERO));

    assertThatCode(() -> initializer.validateGloasGenesisAnchor(anchor)).doesNotThrowAnyException();
  }

  private AnchorPoint gloasAnchor(
      final Spec gloasSpec, final UInt64 epoch, final boolean blockCommitsToItsOwnPayload) {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(gloasSpec);
    final AnchorPoint anchor = dataStructureUtil.randomAnchorPoint(epoch, gloasSpec.fork(epoch));
    final BeaconStateGloas state = BeaconStateGloas.required(anchor.getState());
    final Bytes32 latestBlockHash =
        blockCommitsToItsOwnPayload
            ? state.getLatestExecutionPayloadBid().getBlockHash()
            : dataStructureUtil.randomBytes32();
    // latest_block_hash is not part of the block header, so the anchor stays consistent
    final BeaconState anchorState =
        state.updated(
            mutable ->
                MutableBeaconStateGloas.required(mutable).setLatestBlockHash(latestBlockHash));
    return AnchorPoint.create(
        gloasSpec, anchor.getCheckpoint(), anchorState, anchor.getSignedBeaconBlock());
  }

  @Test
  public void validateInitialAnchor_forInitialStateFromFuture() {
    final UInt64 currentEpoch = UInt64.valueOf(10);
    final UInt64 currentSlot = spec.computeStartSlotAtEpoch(currentEpoch);

    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(currentEpoch.plus(1), spec.fork(currentEpoch));

    assertThatThrownBy(
            () -> initializer.validateInitialAnchor(anchor, currentSlot, spec, Optional.empty()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(
            "The provided initial state appears to be from a future slot ("
                + anchor.getBlockSlot()
                + ").");
  }

  @Test
  public void validateInitialAnchor_forEpochTooRecentToBeFinal() {
    final UInt64 currentEpoch = UInt64.valueOf(10);
    final UInt64 currentSlot = spec.computeStartSlotAtEpoch(currentEpoch).plus(1);

    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(currentEpoch.minus(1), spec.fork(currentEpoch));

    assertThatThrownBy(
            () -> initializer.validateInitialAnchor(anchor, currentSlot, spec, Optional.empty()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(
            "The provided initial state is too recent. Please check that the initial state corresponds to a finalized"
                + " checkpoint.");
  }

  @Test
  public void validateInitialAnchor_atMostRecentPotentiallyFinalizedEpoch() {
    final UInt64 currentEpoch = UInt64.valueOf(10);
    final UInt64 currentSlot = spec.computeStartSlotAtEpoch(currentEpoch);

    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 anchorEpoch = currentEpoch.minus(2);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(anchorEpoch, spec.fork(currentEpoch));

    // Should not throw
    initializer.validateInitialAnchor(anchor, currentSlot, spec, Optional.empty());
  }

  @Test
  public void validateInitialAnchor_withSubjectivityCheck_withinSubjectivityPeriod_shouldSucceed() {
    final UInt64 currentEpoch = UInt64.valueOf(10);
    final UInt64 currentSlot = spec.computeStartSlotAtEpoch(currentEpoch);

    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 anchorEpoch = currentEpoch.minus(2);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(anchorEpoch, spec.fork(currentEpoch));

    final WeakSubjectivityCalculator wsCalculator = mock(WeakSubjectivityCalculator.class);
    doReturn(true).when(wsCalculator).isWithinWeakSubjectivityPeriod(any(), eq(currentSlot));

    // Should not throw
    initializer.validateInitialAnchor(anchor, currentSlot, spec, Optional.of(wsCalculator));
  }

  @Test
  public void validateInitialAnchor_withSubjectivityCheck_outOfWeakSubjectivityPeriod_ShouldFail() {
    final UInt64 currentEpoch = UInt64.valueOf(10);
    final UInt64 currentSlot = spec.computeStartSlotAtEpoch(currentEpoch);

    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 anchorEpoch = currentEpoch.minus(2);
    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(anchorEpoch, spec.fork(currentEpoch));

    final WeakSubjectivityCalculator wsCalculator = mock(WeakSubjectivityCalculator.class);
    doReturn(false).when(wsCalculator).isWithinWeakSubjectivityPeriod(any(), eq(currentSlot));

    assertThatThrownBy(
            () ->
                initializer.validateInitialAnchor(
                    anchor, currentSlot, spec, Optional.of(wsCalculator)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Cannot sync outside of weak subjectivity period");
  }

  @Test
  public void
      validateInitialAnchor_withoutSubjectivityCheck_outOfWeakSubjectivityPeriod_shouldSucceed() {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

    // Huge distance between anchor epoch and current epoch - is definitely outside weak
    // subjectivity period
    final UInt64 anchorEpoch = UInt64.ZERO;
    final UInt64 currentEpoch = UInt64.valueOf(1_000_000L);

    final AnchorPoint anchor =
        dataStructureUtil.randomAnchorPoint(anchorEpoch, spec.fork(anchorEpoch));

    // Should not throw because weak subjectivity calculator is empty so rule is not enforced
    initializer.validateInitialAnchor(
        anchor, spec.computeStartSlotAtEpoch(currentEpoch), spec, Optional.empty());
  }

  @Test
  public void validateAnchorIsWithinWeakSubjectivityPeriod_withEmptySlots()
      throws SlotProcessingException, EpochProcessingException {
    final UInt64 startSlotAtBoundary = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();
    // Skip blocks until next checkpoint
    final SignedBlockAndState blockAndState =
        chainBuilder.generateNextBlock(startSlotAtBoundary.intValue());
    final AnchorPoint anchorPoint = AnchorPoint.fromInitialBlockAndState(spec, blockAndState);

    final Spec specSpy = spy(spec);
    initializer.validateAnchorIsWithinWeakSubjectivityPeriod(
        anchorPoint, startSlotAtBoundary, specSpy, createWSCalculator());

    // Verify we are rolling the state forward until the next checkpoint boundary
    verify(specSpy).processSlots(any(), eq(anchorPoint.getCheckpoint().getEpochStartSlot(spec)));
  }

  @Test
  public void validateAnchorIsWithinWeakSubjectivityPeriod_noEmptySlots()
      throws SlotProcessingException, EpochProcessingException {
    final UInt64 startSlotAtBoundary = spec.computeStartSlotAtEpoch(UInt64.ONE);
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    // Generate blocks until next checkpoint
    SignedBlockAndState blockAndState = chainBuilder.generateGenesis();
    for (int i = 0; i < spec.getSlotsPerEpoch(UInt64.ZERO); i++) {
      blockAndState = chainBuilder.generateNextBlock();
    }
    final AnchorPoint anchorPoint = AnchorPoint.fromInitialBlockAndState(spec, blockAndState);

    final Spec specSpy = spy(spec);
    initializer.validateAnchorIsWithinWeakSubjectivityPeriod(
        anchorPoint, startSlotAtBoundary, specSpy, createWSCalculator());

    // Verify we did not need to roll forward any slots
    verify(specSpy, times(0)).processSlots(any(), any());
  }

  private WeakSubjectivityCalculator createWSCalculator() {
    return WeakSubjectivityCalculator.create(spec);
  }
}
