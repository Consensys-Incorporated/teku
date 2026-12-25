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

package tech.pegasys.teku.validator.coordinator.publisher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.SAVE_FOR_FUTURE;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.DataColumnSidecarGossipChannel;
import tech.pegasys.teku.networking.eth2.gossip.ExecutionPayloadGossipChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;
import tech.pegasys.teku.spec.logic.common.statetransition.results.ExecutionPayloadImportResult;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.execution.DefaultExecutionPayloadManager;
import tech.pegasys.teku.statetransition.execution.ReceivedExecutionPayloadEventsChannel;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.ExecutionPayloadGossipValidator;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.store.UpdatableStore;
import tech.pegasys.teku.validator.api.PublishSignedExecutionPayloadResult;
import tech.pegasys.teku.validator.coordinator.ExecutionPayloadFactory;

/**
 * An envelope submitted through the API, with the real {@link DefaultExecutionPayloadManager}
 * behind the publisher. The gossip validator is stubbed to defer the envelope until its block is
 * imported, which is its rule for an unknown block.
 */
class ExecutionPayloadPublisherGloasIntegrationTest {

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(timeProvider);

  private final ExecutionPayloadGossipValidator executionPayloadGossipValidator =
      mock(ExecutionPayloadGossipValidator.class);
  private final ForkChoice forkChoice = mock(ForkChoice.class);
  private final ExecutionLayerChannel executionLayer = mock(ExecutionLayerChannel.class);
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final UpdatableStore store = mock(UpdatableStore.class);
  private final ExecutionPayloadFactory executionPayloadFactory =
      mock(ExecutionPayloadFactory.class);
  private final ExecutionPayloadGossipChannel executionPayloadGossipChannel =
      mock(ExecutionPayloadGossipChannel.class);
  private final DataColumnSidecarGossipChannel dataColumnSidecarGossipChannel =
      mock(DataColumnSidecarGossipChannel.class);

  private final DefaultExecutionPayloadManager executionPayloadManager =
      new DefaultExecutionPayloadManager(
          spec,
          timeProvider,
          asyncRunner,
          executionPayloadGossipValidator,
          forkChoice,
          executionLayer,
          mock(ReceivedExecutionPayloadEventsChannel.class),
          recentChainData,
          new PoolFactory(new StubMetricsSystem()).createPendingPoolForExecutionPayloads(spec),
          new HashSet<>());

  private final ExecutionPayloadPublisherGloas executionPayloadPublisher =
      new ExecutionPayloadPublisherGloas(
          executionPayloadFactory,
          executionPayloadGossipChannel,
          dataColumnSidecarGossipChannel,
          executionPayloadManager,
          recentChainData);

  private final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(42);
  private final SignedExecutionPayloadEnvelope signedExecutionPayload =
      dataStructureUtil.randomSignedExecutionPayloadEnvelopeForBlock(block);
  private final Bytes32 blockRoot = block.getRoot();
  private final List<DataColumnSidecar> dataColumnSidecars =
      List.of(dataStructureUtil.randomDataColumnSidecar());
  private final AtomicBoolean blockImported = new AtomicBoolean(false);

  @BeforeEach
  void setUp() {
    when(recentChainData.getGenesisTimeMillis()).thenReturn(UInt64.ZERO);
    when(recentChainData.getStore()).thenReturn(store);
    when(store.getTimeInMillis()).thenReturn(UInt64.ZERO);
    when(recentChainData.containsBlock(blockRoot)).thenAnswer(__ -> blockImported.get());
    when(executionPayloadGossipValidator.validate(eq(signedExecutionPayload), any()))
        .thenAnswer(
            __ -> SafeFuture.completedFuture(blockImported.get() ? ACCEPT : SAVE_FOR_FUTURE));
    when(executionPayloadFactory.createDataColumnSidecars(signedExecutionPayload))
        .thenReturn(SafeFuture.completedFuture(dataColumnSidecars));
    when(executionPayloadGossipChannel.publishExecutionPayload(signedExecutionPayload))
        .thenReturn(SafeFuture.COMPLETE);
    when(forkChoice.onExecutionPayloadEnvelope(
            eq(signedExecutionPayload), eq(executionLayer), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                ExecutionPayloadImportResult.successful(signedExecutionPayload)));
    executionPayloadManager.onSlot(block.getSlot());
  }

  @Test
  void shouldPublishEnvelopeAndColumnsOnlyWhenSubmittedAgainOnceTheBlockIsImported() {
    // submitted before its block is imported
    assertThatSafeFuture(
            executionPayloadPublisher.publishSignedExecutionPayload(signedExecutionPayload))
        .isCompletedWithValue(
            PublishSignedExecutionPayloadResult.rejected(blockRoot, "Failed broadcast validation"));
    verifyNoInteractions(executionPayloadGossipChannel, dataColumnSidecarGossipChannel);

    // the block arrives: the rejected envelope wasn't kept, so it is neither imported nor
    // published without its columns
    blockImported.set(true);
    executionPayloadManager.onBlockImported(block, false);
    asyncRunner.executeDueActionsRepeatedly();
    verifyNoInteractions(executionPayloadGossipChannel, dataColumnSidecarGossipChannel, forkChoice);

    // submitted again: published together with its columns, and imported
    final SafeFuture<PublishSignedExecutionPayloadResult> result =
        executionPayloadPublisher.publishSignedExecutionPayload(signedExecutionPayload);
    asyncRunner.executeDueActionsRepeatedly();
    assertThatSafeFuture(result)
        .isCompletedWithValue(PublishSignedExecutionPayloadResult.success(blockRoot));
    verify(executionPayloadGossipChannel).publishExecutionPayload(signedExecutionPayload);
    verify(dataColumnSidecarGossipChannel)
        .publishDataColumnSidecars(dataColumnSidecars, RemoteOrigin.LOCAL_PROPOSAL);
    verify(forkChoice)
        .onExecutionPayloadEnvelope(eq(signedExecutionPayload), eq(executionLayer), any());
  }
}
