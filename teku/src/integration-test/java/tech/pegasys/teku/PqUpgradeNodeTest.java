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
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.Waiter;

/**
 * One node with all 64 interop validators upgrades from Gloas through Heze to Izar (orb-devnet-1's
 * path): the validators register their PQ keys in Heze, sign with BLS until Izar and with XMSS from
 * it, and the chain finalizes the upgrade epoch. Takes about two minutes, at {@link
 * PqNodeProcess#SLOT_DURATION_MS}.
 */
class PqUpgradeNodeTest {

  private static final long GENESIS_DELAY_SECONDS = 20;
  // Fork choice advances the justified checkpoint through the upgrade, so the registrations of
  // Heze's first slots (epoch 1) must be final in its state: epoch 2 is final in epoch 4's
  private static final long IZAR_FORK_EPOCH = 5;
  private static final int FINALITY_TIMEOUT_MINUTES = 4;

  // Kept when a test fails, for the node's log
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
  void upgradesToIzarAndFinalizesItsFirstEpoch() throws Exception {
    node =
        PqNodeProcess.upgradingToIzar(
            tempDir, Instant.now().getEpochSecond() + GENESIS_DELAY_SECONDS, IZAR_FORK_EPOCH);

    node.start("node.log");
    Waiter.waitFor(
        () -> assertThat(node.checkpointEpoch("finalized")).isGreaterThanOrEqualTo(IZAR_FORK_EPOCH),
        FINALITY_TIMEOUT_MINUTES,
        TimeUnit.MINUTES);

    assertThat(node.getData("/eth/v1/beacon/states/head/fork").get("epoch").asLong())
        .isEqualTo(IZAR_FORK_EPOCH);
    // A validator without a final registration would be exiting
    final JsonNode validators = node.getData("/eth/v1/beacon/states/head/validators");
    assertThat(validators).hasSize(PqNodeProcess.VALIDATOR_COUNT);
    validators.forEach(
        validator -> assertThat(validator.get("status").asText()).isEqualTo("active_ongoing"));
  }
}
