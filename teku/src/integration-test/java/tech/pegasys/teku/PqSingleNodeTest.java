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

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.Waiter;

/**
 * One PQ node with all 64 interop validators, on the minimal preset, signing with real XMSS keys:
 * it justifies and finalizes, and after a restart every validator signs on from its stored leaf
 * counter (plan M3). Takes about two minutes, at {@link PqNodeProcess#SLOT_DURATION_MS}.
 */
class PqSingleNodeTest {

  // Time for the node to start; its keys build in under a second over the test's ranges
  private static final long GENESIS_DELAY_SECONDS = 20;
  private static final int FINALITY_TIMEOUT_MINUTES = 3;
  private static final int RESTART_TIMEOUT_MINUTES = 2;

  // Kept when a test fails, for the nodes' logs
  @TempDir(cleanup = CleanupMode.ON_SUCCESS)
  Path tempDir;

  private PqNodeProcess node;

  @AfterEach
  void tearDown() throws InterruptedException {
    if (node != null) {
      node.stop();
    }
  }

  @Test
  void finalizesAndSignsOnFromItsLeafCountersAfterARestart() throws Exception {
    node =
        new PqNodeProcess(
            tempDir,
            Instant.now().getEpochSecond() + GENESIS_DELAY_SECONDS,
            0,
            PqNodeProcess.VALIDATOR_COUNT,
            List.of());

    node.start("first-run.log");
    Waiter.waitFor(
        () -> assertThat(node.checkpointEpoch("finalized")).isGreaterThanOrEqualTo(2),
        FINALITY_TIMEOUT_MINUTES,
        TimeUnit.MINUTES);
    final long justifiedBeforeRestart = node.checkpointEpoch("current_justified");
    node.stop();

    final Map<Path, Long> countersBeforeRestart = node.leafCounters();
    assertThat(countersBeforeRestart).hasSize(PqNodeProcess.VALIDATOR_COUNT);
    // Leaf 0 signs the registration: every validator has signed since
    assertThat(countersBeforeRestart.values()).allMatch(nextLeaf -> nextLeaf > 1);

    node.start("second-run.log");
    Waiter.waitFor(
        () -> {
          final Map<Path, Long> counters = node.leafCounters();
          assertThat(counters.keySet()).isEqualTo(countersBeforeRestart.keySet());
          counters.forEach(
              (path, nextLeaf) ->
                  assertThat(nextLeaf).isGreaterThan(countersBeforeRestart.get(path)));
          // The chain takes what they signed with their new leaves
          assertThat(node.checkpointEpoch("current_justified"))
              .isGreaterThan(justifiedBeforeRestart);
        },
        RESTART_TIMEOUT_MINUTES,
        TimeUnit.MINUTES);
  }
}
