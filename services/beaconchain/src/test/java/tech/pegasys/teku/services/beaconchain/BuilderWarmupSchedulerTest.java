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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.builder.rest.StakedBuilderClient;
import tech.pegasys.teku.builder.rest.StakedBuilderClientProvider;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;

class BuilderWarmupSchedulerTest {
  private static final String BUILDER_A = "http://builder-a";
  private static final String BUILDER_B = "http://builder-b";
  private static final UInt64 GENESIS_TIME = UInt64.valueOf(1_000);

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(1_000);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(timeProvider);
  private final StakedBuilderClientProvider clientProvider =
      mock(StakedBuilderClientProvider.class);
  private final StakedBuilderClient builderAClient = mock(StakedBuilderClient.class);
  private final StakedBuilderClient builderBClient = mock(StakedBuilderClient.class);
  private BuilderWarmupScheduler scheduler;

  @BeforeEach
  void setUp() {
    when(clientProvider.getClient(BUILDER_A)).thenReturn(builderAClient);
    when(clientProvider.getClient(BUILDER_B)).thenReturn(builderBClient);
    when(builderAClient.status()).thenReturn(SafeFuture.COMPLETE);
    when(builderBClient.status()).thenReturn(SafeFuture.COMPLETE);
    scheduler =
        new BuilderWarmupScheduler(spec, asyncRunner, timeProvider, clientProvider, GENESIS_TIME);
  }

  @Test
  void doesNotWarmBeforeTheScheduledTimeAndWarmsAtExactlyTwoSecondsBeforeSlot() {
    final UInt64 slot = UInt64.ONE;
    final long warmupTime = warmupTime(slot);

    scheduler.onBuilderWarmup(slot, List.of(BUILDER_A));
    timeProvider.advanceTimeByMillis(warmupTime - timeProvider.getTimeInMillis().longValue() - 1);
    asyncRunner.executeDueActions();
    verifyNoInteractions(builderAClient);

    timeProvider.advanceTimeByMillis(1);
    asyncRunner.executeDueActions();
    verify(builderAClient).status();
  }

  @Test
  void warmsEveryBuilderAndDeduplicatesDuplicateEvents() {
    final UInt64 slot = UInt64.ONE;
    scheduler.onBuilderWarmup(slot, List.of(BUILDER_A, BUILDER_B));
    scheduler.onBuilderWarmup(slot, List.of(BUILDER_A, BUILDER_B));

    advanceToWarmup(slot);
    verify(builderAClient).status();
    verify(builderBClient).status();
  }

  @Test
  void warmsTheSameBuilderIndependentlyForDifferentSlots() {
    scheduler.onBuilderWarmup(UInt64.ONE, List.of(BUILDER_A));
    scheduler.onBuilderWarmup(UInt64.valueOf(2), List.of(BUILDER_A));

    advanceToWarmup(UInt64.ONE);
    verify(builderAClient).status();
    timeProvider.advanceTimeBySeconds(12);
    asyncRunner.executeDueActions();
    verify(builderAClient, times(2)).status();
  }

  @Test
  void newlyAddedBuilderIsWarmedForAnExistingSlot() {
    final UInt64 slot = UInt64.ONE;
    scheduler.onBuilderWarmup(slot, List.of(BUILDER_A));
    scheduler.onBuilderWarmup(slot, List.of(BUILDER_A, BUILDER_B));

    advanceToWarmup(slot);
    verify(builderAClient).status();
    verify(builderBClient).status();
  }

  @Test
  void emptyBuilderListDoesNotScheduleAnything() {
    scheduler.onBuilderWarmup(UInt64.ONE, List.of());
    asyncRunner.executeDueActionsRepeatedly();
    verifyNoInteractions(clientProvider);
  }

  @Test
  void failedWarmupIsIgnored() {
    when(builderAClient.status())
        .thenReturn(SafeFuture.failedFuture(new RuntimeException("offline")));
    scheduler.onBuilderWarmup(UInt64.ONE, List.of(BUILDER_A));

    advanceToWarmup(UInt64.ONE);
    verify(builderAClient).status();
  }

  @Test
  void lateEventsAreSkipped() {
    timeProvider.advanceTimeByMillis(
        warmupTime(UInt64.ONE) - timeProvider.getTimeInMillis().longValue());
    scheduler.onBuilderWarmup(UInt64.ONE, List.of(BUILDER_A));
    asyncRunner.executeDueActionsRepeatedly();

    verifyNoInteractions(builderAClient);
  }

  @Test
  void shutdownPreventsPendingWarmups() {
    scheduler.onBuilderWarmup(UInt64.ONE, List.of(BUILDER_A));
    scheduler.stop();
    advanceToWarmup(UInt64.ONE);

    verifyNoInteractions(builderAClient);
  }

  private long warmupTime(final UInt64 slot) {
    return spec.computeTimeMillisAtSlot(slot, GENESIS_TIME.times(1_000)).longValue() - 2_000;
  }

  private void advanceToWarmup(final UInt64 slot) {
    timeProvider.advanceTimeByMillis(warmupTime(slot) - timeProvider.getTimeInMillis().longValue());
    asyncRunner.executeDueActions();
  }
}
