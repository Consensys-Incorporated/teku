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

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.Waiter;

/**
 * Two PQ nodes, each with half of the 64 interop validators, on the minimal preset (plan M4).
 * Neither has the two thirds to justify alone, so they finalize only by taking each other's blocks,
 * payloads and XMSS-signed attestations over gossip. Then a third node, with no validators, starts
 * from their finalized state by checkpoint sync (plan O5). Most of the test is the wait for the
 * first finality, about a minute at {@link PqNodeProcess#SLOT_DURATION_MS}.
 */
class PqTwoNodesTest {

  // Time for both nodes to start; their keys build in under a second over the test's ranges
  private static final long GENESIS_DELAY_SECONDS = 20;
  private static final int FINALITY_TIMEOUT_MINUTES = 3;
  private static final int CHECKPOINT_SYNC_TIMEOUT_MINUTES = 2;
  private static final int HALF = PqNodeProcess.VALIDATOR_COUNT / 2;

  // Kept when a test fails, for the nodes' logs
  @TempDir(cleanup = CleanupMode.ON_SUCCESS)
  Path tempDir;

  private PqNodeProcess nodeA;
  private PqNodeProcess nodeB;
  private PqNodeProcess nodeC;

  @AfterEach
  void tearDown() throws InterruptedException {
    for (final PqNodeProcess node : new PqNodeProcess[] {nodeC, nodeB, nodeA}) {
      if (node != null) {
        node.stop();
      }
    }
  }

  @Test
  void finalizeTogetherThenAThirdNodeStartsFromTheFinalizedState() throws Exception {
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

    checkpointSyncAThirdNode(genesisTime, nodeAAddress);
  }

  /**
   * Node C starts from A's finalized state through A's Beacon API, two epochs behind the clock. It
   * syncs past its anchor and fills in the blocks and envelopes before it, which A serves.
   */
  private void checkpointSyncAThirdNode(final long genesisTime, final String nodeAAddress)
      throws Exception {
    final long anchorSlot = nodeA.checkpointEpoch("finalized") * PqNodeProcess.SLOTS_PER_EPOCH;
    final String firstBlockRoot = firstBlockRoot(nodeA);
    nodeC =
        new PqNodeProcess(
            tempDir.resolve("c"),
            genesisTime,
            0,
            0,
            List.of(
                "--checkpoint-sync-url=" + nodeA.restApiUrl(),
                "--p2p-static-peers=" + nodeAAddress));
    nodeC.start("c.log");

    Waiter.waitFor(
        () -> {
          assertThat(nodeC.log("c.log")).contains("Loaded initial state at epoch");
          final JsonNode syncing = nodeC.getData("/eth/v1/node/syncing");
          assertThat(syncing.get("is_syncing").asBoolean()).isFalse();
          assertThat(syncing.get("head_slot").asLong()).isGreaterThan(anchorSlot);
          assertThat(nodeC.getDataIfFound("/eth/v1/beacon/blocks/" + firstBlockRoot + "/root"))
              .isPresent();
        },
        CHECKPOINT_SYNC_TIMEOUT_MINUTES,
        TimeUnit.MINUTES);
    // Nothing read an attesting set the anchor state does not hold while it was C's head
    assertThat(nodeC.log("c.log")).doesNotContain("holds no attesting set");
    // A served C's backfill the envelopes it keeps blinded, with its execution layer's bodies
    assertThat(nodeA.log("a.log")).doesNotContain("Failed to process execution payload envelopes");
  }

  /** The root of the chain's first block after genesis, by the node. */
  private static String firstBlockRoot(final PqNodeProcess node) throws Exception {
    for (int slot = 1; slot < 64; slot++) {
      final Optional<JsonNode> root =
          node.getDataIfFound("/eth/v1/beacon/blocks/" + slot + "/root");
      if (root.isPresent()) {
        return root.get().get("root").asText();
      }
    }
    throw new AssertionError("No block in the first 64 slots");
  }

  private static String waitForAddress(final PqNodeProcess node) {
    final String[] address = new String[1];
    Waiter.waitFor(() -> address[0] = node.loopbackMultiaddr(), 2, TimeUnit.MINUTES);
    return address[0];
  }
}
