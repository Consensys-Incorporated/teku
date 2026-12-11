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

package tech.pegasys.teku;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;

class AbstractNodeTest {

  @Test
  void stopServicesThenMetrics_shouldWaitForServicesBeyondMetricsTimeout() {
    final SafeFuture<Void> servicesStopped = new SafeFuture<>();
    final AtomicBoolean metricsStopStartedAfterServices = new AtomicBoolean(false);

    AbstractNode.stopServicesThenMetrics(
        () -> {
          CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS)
              .execute(() -> servicesStopped.complete(null));
          return servicesStopped;
        },
        Duration.ofSeconds(10),
        () -> {
          metricsStopStartedAfterServices.set(servicesStopped.isDone());
          return SafeFuture.COMPLETE;
        },
        Duration.ofMillis(100));

    assertThat(servicesStopped).isCompleted();
    assertThat(metricsStopStartedAfterServices).isTrue();
  }

  @Test
  void stopServicesThenMetrics_shouldStopMetricsWhenServicesTimeOut() {
    final AtomicBoolean metricsStopStarted = new AtomicBoolean(false);

    AbstractNode.stopServicesThenMetrics(
        SafeFuture::new,
        Duration.ofMillis(100),
        () -> {
          metricsStopStarted.set(true);
          return SafeFuture.COMPLETE;
        },
        Duration.ofSeconds(10));

    assertThat(metricsStopStarted).isTrue();
  }

  @Test
  void stopServicesThenMetrics_shouldReturnWhenMetricsTimeOut() {
    final AtomicBoolean servicesStopStarted = new AtomicBoolean(false);

    AbstractNode.stopServicesThenMetrics(
        () -> {
          servicesStopStarted.set(true);
          return SafeFuture.COMPLETE;
        },
        Duration.ofSeconds(10),
        SafeFuture::new,
        Duration.ofMillis(100));

    assertThat(servicesStopStarted).isTrue();
  }
}
