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
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.Waiter;

/**
 * Two PQ nodes, each with half of the 64 interop validators, on the minimal preset (plan M4).
 * Neither has the two thirds to justify alone, so they finalize only by taking each other's blocks,
 * payloads and XMSS-signed attestations over gossip. Takes about five minutes.
 */
class PqTwoNodesTest {

  private static final long GENESIS_DELAY_SECONDS = 60;
  private static final int FINALITY_TIMEOUT_MINUTES = 7;
  private static final int HALF = PqNodeProcess.VALIDATOR_COUNT / 2;

  // Kept when a test fails, for the nodes' logs
  @TempDir(cleanup = CleanupMode.ON_SUCCESS)
  Path tempDir;

  private PqNodeProcess nodeA;
  private PqNodeProcess nodeB;

  @AfterEach
  void tearDown() throws InterruptedException {
    if (nodeB != null) {
      nodeB.stop();
    }
    if (nodeA != null) {
      nodeA.stop();
    }
  }

  @Test
  void finalizeTogether() throws Exception {
    final long genesisTime = Instant.now().getEpochSecond() + GENESIS_DELAY_SECONDS;
    nodeA = new PqNodeProcess(tempDir.resolve("a"), genesisTime, 0, HALF, List.of());
    nodeA.start("a.log");
    final String nodeAAddress = waitForAddress(nodeA);

    nodeB =
        new PqNodeProcess(
            tempDir.resolve("b"),
            genesisTime,
            HALF,
            HALF,
            List.of("--p2p-static-peers=" + nodeAAddress));
    nodeB.start("b.log");

    Waiter.waitFor(
        () -> {
          assertThat(nodeA.checkpointEpoch("finalized")).isGreaterThanOrEqualTo(2);
          assertThat(nodeB.checkpointEpoch("finalized")).isGreaterThanOrEqualTo(2);
          assertThat(nodeA.checkpointEpoch("finalized"))
              .isEqualTo(nodeB.checkpointEpoch("finalized"));
          assertThat(nodeA.finalizedRoot()).isEqualTo(nodeB.finalizedRoot());
        },
        FINALITY_TIMEOUT_MINUTES,
        TimeUnit.MINUTES);
  }

  private static String waitForAddress(final PqNodeProcess node) {
    final String[] address = new String[1];
    Waiter.waitFor(() -> address[0] = node.loopbackMultiaddr(), 2, TimeUnit.MINUTES);
    return address[0];
  }
}
