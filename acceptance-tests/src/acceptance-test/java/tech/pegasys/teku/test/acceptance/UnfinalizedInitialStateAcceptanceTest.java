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

package tech.pegasys.teku.test.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.time.TimeUtilities.secondsToMillis;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.test.acceptance.dsl.AcceptanceTestBase;
import tech.pegasys.teku.test.acceptance.dsl.GenesisGenerator.InitialStateData;
import tech.pegasys.teku.test.acceptance.dsl.TekuBeaconNode;
import tech.pegasys.teku.test.acceptance.dsl.TekuNodeConfigBuilder;

public class UnfinalizedInitialStateAcceptanceTest extends AcceptanceTestBase {

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldSyncFromUnfinalizedInitialState(final SpecMilestone milestone) throws Exception {
    final TekuBeaconNode primaryNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone).withSubscribeAllCustodySubnetsEnabled().build());
    primaryNode.start();
    final UInt64 genesisTime = primaryNode.getGenesisTime();
    final Spec spec = primaryNode.getSpec();

    // the epoch 1 state is not finalized while epoch 2 is running
    final UInt64 initialStateSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
    waitForSlot(spec, genesisTime, spec.computeStartSlotAtEpoch(UInt64.valueOf(2)));

    final TekuBeaconNode lateJoiningNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone)
                .withGenesisTime(genesisTime.intValue())
                .withPeers(primaryNode)
                .withInteropValidators(0, 0)
                .withInitialStateUrl(
                    primaryNode.getBeaconRestApiUrl()
                        + "/eth/v2/debug/beacon/states/"
                        + initialStateSlot)
                .withUnfinalizedInitialStateEnabled()
                .build());
    lateJoiningNode.start();

    lateJoiningNode.waitForLogMessageContaining("is too recent to be finalized");
    lateJoiningNode.waitUntilInSyncWith(primaryNode);

    // keeps following the chain once it finalizes past the initial state
    lateJoiningNode.waitFor(
        () ->
            assertThat(lateJoiningNode.getFinalizedBlock().getSlot())
                .isGreaterThan(initialStateSlot),
        5,
        TimeUnit.MINUTES);
    lateJoiningNode.waitUntilInSyncWith(primaryNode);
  }

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"FULU", "GLOAS"})
  void shouldRestartNetworkFromUnfinalizedInitialState(final SpecMilestone milestone)
      throws Exception {
    final TekuBeaconNode originalNode =
        createTekuBeaconNode(createConfigBuilder(milestone).build());
    originalNode.start();
    final UInt64 genesisTime = originalNode.getGenesisTime();
    final Spec spec = originalNode.getSpec();

    // its checkpoint epoch is the next one, which leaves the most time to start before it passes
    final UInt64 initialStateSlot = spec.computeStartSlotAtEpoch(UInt64.ONE).increment();
    // the initial state has to be from a past slot
    waitForSlot(spec, genesisTime, initialStateSlot.increment());
    // fetched once, the head of the original node may still change
    final InitialStateData initialState =
        new InitialStateData(originalNode.waitForStateAtSlot(initialStateSlot));

    final TekuBeaconNode firstNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone)
                .withGenesisTime(genesisTime.intValue())
                .withInteropValidators(0, 32)
                .withInitialState(initialState)
                .withUnfinalizedInitialStateEnabled()
                .withSubscribeAllCustodySubnetsEnabled()
                // no blocks until the other node is connected
                .withStartupTargetPeerCount(1)
                .build());
    final TekuBeaconNode secondNode =
        createTekuBeaconNode(
            createConfigBuilder(milestone)
                .withGenesisTime(genesisTime.intValue())
                .withPeers(firstNode)
                .withInteropValidators(32, 32)
                .withInitialState(initialState)
                .withUnfinalizedInitialStateEnabled()
                .withSubscribeAllCustodySubnetsEnabled()
                .withStartupTargetPeerCount(1)
                .build());
    startTogether(firstNode, secondNode);
    originalNode.stop();

    firstNode.waitForLogMessageContaining("is too recent to be finalized");
    secondNode.waitForLogMessageContaining("is too recent to be finalized");

    // finalizing takes the validators of both nodes
    secondNode.waitFor(
        () -> assertThat(secondNode.getFinalizedBlock().getSlot()).isGreaterThan(initialStateSlot),
        5,
        TimeUnit.MINUTES);
    secondNode.waitUntilInSyncWith(firstNode);
  }

  // Waiter polls up to 5 seconds apart, which is more than a slot takes
  private void waitForSlot(final Spec spec, final UInt64 genesisTime, final UInt64 slot)
      throws InterruptedException {
    final UInt64 slotStartMillis = spec.computeTimeMillisAtSlot(slot, secondsToMillis(genesisTime));
    final long millisToWait = slotStartMillis.longValue() - System.currentTimeMillis();
    if (millisToWait > 0) {
      Thread.sleep(millisToWait);
    }
  }

  // one after the other, the first node would run alone for several slots
  private void startTogether(final TekuBeaconNode... nodes) throws Exception {
    try (final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final List<Callable<Void>> starts =
          Stream.of(nodes)
              .<Callable<Void>>map(
                  node ->
                      () -> {
                        node.start();
                        return null;
                      })
              .toList();
      for (final Future<Void> start : executor.invokeAll(starts)) {
        start.get();
      }
    }
  }

  private TekuNodeConfigBuilder createConfigBuilder(final SpecMilestone milestone)
      throws Exception {
    final TekuNodeConfigBuilder configBuilder =
        TekuNodeConfigBuilder.createBeaconNode()
            .withNetwork("swift")
            .withRealNetwork()
            .withAltairEpoch(UInt64.ZERO)
            .withBellatrixEpoch(UInt64.ZERO)
            .withCapellaEpoch(UInt64.ZERO)
            .withDenebEpoch(UInt64.ZERO)
            .withElectraEpoch(UInt64.ZERO)
            .withFuluEpoch(UInt64.ZERO)
            .withTerminalBlockHash(DEFAULT_EL_GENESIS_HASH, 0)
            .withStubExecutionEngine()
            .withValidatorProposerDefaultFeeRecipient("0xFE3B557E8Fb62b89F4916B721be55cEb828dBd73");
    if (milestone.isGreaterThanOrEqualTo(SpecMilestone.GLOAS)) {
      configBuilder.withGloasEpoch(UInt64.ZERO);
    }
    return configBuilder;
  }
}
