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

import static tech.pegasys.teku.infrastructure.time.TimeUtilities.secondsToMillis;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import tech.pegasys.teku.builder.rest.StakedBuilderClientProvider;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.validator.api.BuilderWarmupChannel;

/** Schedules Gloas builder status calls before the slot's bid request window opens. */
final class BuilderWarmupScheduler implements BuilderWarmupChannel {
  private static final UInt64 WARMUP_OFFSET_MILLIS = UInt64.valueOf(2_000);

  private record WarmupKey(UInt64 slot, String url) {}

  private final Spec spec;
  private final AsyncRunner asyncRunner;
  private final TimeProvider timeProvider;
  private final StakedBuilderClientProvider clientProvider;
  private final UInt64 genesisTimeMillis;
  private final Set<WarmupKey> scheduled = ConcurrentHashMap.newKeySet();
  private volatile boolean stopped;

  BuilderWarmupScheduler(
      final Spec spec,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider,
      final StakedBuilderClientProvider clientProvider,
      final UInt64 genesisTime) {
    this.spec = spec;
    this.asyncRunner = asyncRunner;
    this.timeProvider = timeProvider;
    this.clientProvider = clientProvider;
    this.genesisTimeMillis = secondsToMillis(genesisTime);
  }

  @Override
  public void onBuilderWarmup(final UInt64 slot, final List<String> builderUrls) {
    if (stopped || builderUrls.isEmpty()) {
      return;
    }
    final UInt64 warmupTime =
        spec.computeTimeMillisAtSlot(slot, genesisTimeMillis).minusMinZero(WARMUP_OFFSET_MILLIS);
    final UInt64 now = timeProvider.getTimeInMillis();
    if (warmupTime.isLessThanOrEqualTo(now)) {
      return;
    }
    builderUrls.stream()
        .distinct()
        .map(url -> new WarmupKey(slot, url))
        .filter(scheduled::add)
        .forEach(key -> schedule(key, warmupTime.minus(now).longValue()));
  }

  private void schedule(final WarmupKey key, final long delayMillis) {
    try {
      asyncRunner
          .runAfterDelay(
              () -> {
                if (stopped) {
                  scheduled.remove(key);
                  return SafeFuture.COMPLETE;
                }
                return clientProvider
                    .getClient(key.url())
                    .status()
                    .handle((_, _) -> (Void) null)
                    .alwaysRun(() -> scheduled.remove(key));
              },
              Duration.ofMillis(delayMillis))
          .finish(_ -> scheduled.remove(key));
    } catch (final Throwable throwable) {
      scheduled.remove(key);
    }
  }

  void stop() {
    stopped = true;
    scheduled.clear();
  }
}
