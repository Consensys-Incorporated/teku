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

package tech.pegasys.teku.reference.altair.light_client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.opentest4j.TestAbortedException;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.reference.TestDataUtils;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigLoader;
import tech.pegasys.teku.spec.config.YamlConfigReader;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientBootstrap;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientUpdate;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.statetransition.lightclient.LightClientServerService;
import tech.pegasys.teku.statetransition.lightclient.LightClientUpdateStore;
import tech.pegasys.teku.storage.api.LightClientUpdateChannel;
import tech.pegasys.teku.storage.api.ReorgContext;

/**
 * Replays a chain against {@link LightClientServerService}, sending it the events it receives from
 * block import and fork choice in production, and checks the light client data it collected.
 */
public class LightClientDataCollectionTestExecutor implements TestExecutor {

  private final List<String> testsToSkip;

  public LightClientDataCollectionTestExecutor(final String... testsToSkip) {
    this.testsToSkip = List.of(testsToSkip);
  }

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    if (testsToSkip.contains(testDefinition.getTestName())) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " has been ignored");
    }

    final Spec spec = createSpec(testDefinition);
    final BeaconState initialState =
        TestDataUtils.loadSsz(
            testDefinition, "initial_state.ssz_snappy", spec::deserializeBeaconState);
    final Step[] steps = TestDataUtils.loadYaml(testDefinition, "steps.yaml", Step[].class);

    final Chain chain = new Chain(testDefinition, spec, initialState);
    for (int i = 0; i < steps.length; i++) {
      final Step step = steps[i];
      if (step.newBlock != null) {
        chain.importBlock(step.newBlock);
      } else if (step.newHead != null) {
        chain.updateHead(Bytes32.fromHexString(step.newHead.headBlockRoot));
        chain.check("step " + i, step.newHead.checks);
      } else {
        throw new UnsupportedOperationException("Unsupported step " + i);
      }
    }
  }

  /** The chain may cross several forks, so all the forks scheduled by the config are needed. */
  private static Spec createSpec(final TestDefinition testDefinition) throws IOException {
    try (final InputStream in =
        Files.newInputStream(testDefinition.getTestDirectory().resolve("config.yaml"))) {
      return SpecFactory.create(
          SpecConfigLoader.loadConfig(
              testDefinition.getConfigName(), __ -> {}, new YamlConfigReader().readValues(in)));
    }
  }

  private static class Chain implements LightClientUpdateChannel {
    private final TestDefinition testDefinition;
    private final Spec spec;
    private final Map<Bytes32, SignedBeaconBlock> blocks = new HashMap<>();
    private final Map<Bytes32, BeaconState> states = new HashMap<>();
    private final Map<Bytes32, LightClientBootstrap> bootstraps = new HashMap<>();
    private final LightClientUpdateStore store;
    private final LightClientServerService service;

    private SignedBeaconBlock head;
    private Checkpoint finalizedCheckpoint;
    private Optional<SignedBeaconBlock> blockToNotify = Optional.empty();

    Chain(final TestDefinition testDefinition, final Spec spec, final BeaconState initialState) {
      this.testDefinition = testDefinition;
      this.spec = spec;
      this.store = new LightClientUpdateStore(spec, this);
      final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);
      this.service =
          new LightClientServerService(
              spec,
              store,
              root -> SafeFuture.completedFuture(Optional.ofNullable(blocks.get(root))),
              root -> SafeFuture.completedFuture(Optional.ofNullable(states.get(root))),
              this::isCanonical,
              new StubAsyncRunner(timeProvider),
              timeProvider);

      head =
          SignedBeaconBlock.create(
              spec, BeaconBlock.fromGenesisState(spec, initialState), BLSSignature.empty());
      assertThat(head.getRoot())
          .isEqualTo(BeaconBlockHeader.fromState(initialState).hashTreeRoot());
      blocks.put(head.getRoot(), head);
      states.put(head.getRoot(), initialState);
      finalizedCheckpoint = initialState.getFinalizedCheckpoint();
      service.onNewFinalizedCheckpoint(
          new Checkpoint(spec.computeEpochAtSlot(head.getSlot()), head.getRoot()), false);
    }

    void importBlock(final ForkedObject blockFile) throws StateTransitionException {
      // The previous block didn't become the head
      notifyBlockImported();

      final SignedBeaconBlock block =
          TestDataUtils.loadSsz(
              testDefinition, blockFile.fileName(), spec::deserializeSignedBeaconBlock);
      final BeaconState postState =
          spec.processBlock(
              states.get(block.getParentRoot()),
              block,
              BLSSignatureVerifier.NOOP,
              Optional.empty());
      blocks.put(block.getRoot(), block);
      states.put(block.getRoot(), postState);
      blockToNotify = Optional.of(block);
    }

    /**
     * In production a block that becomes the head does so while being imported, so the head is
     * already updated when the import is notified. Hence the notification is delayed until the
     * vector tells whether the block becomes the head.
     */
    private void notifyBlockImported() {
      blockToNotify.ifPresent(block -> service.onBlockImported(block, false));
      blockToNotify = Optional.empty();
    }

    void updateHead(final Bytes32 newHeadRoot) {
      final SignedBeaconBlock oldHead = head;
      head = blocks.get(newHeadRoot);
      final BeaconState headState = states.get(newHeadRoot);

      service.chainHeadUpdated(
          head.getSlot(),
          head.getStateRoot(),
          newHeadRoot,
          false,
          false,
          Bytes32.ZERO,
          Bytes32.ZERO,
          Optional.empty(),
          createReorgContext(oldHead));
      notifyBlockImported();

      if (headState
          .getFinalizedCheckpoint()
          .getEpoch()
          .isGreaterThan(finalizedCheckpoint.getEpoch())) {
        finalizedCheckpoint = headState.getFinalizedCheckpoint();
        service.onNewFinalizedCheckpoint(finalizedCheckpoint, false);
      }
    }

    private Optional<ReorgContext> createReorgContext(final SignedBeaconBlock oldHead) {
      if (isCanonical(oldHead.getSlot(), oldHead.getRoot())) {
        return ReorgContext.empty();
      }
      SignedBeaconBlock commonAncestor = oldHead;
      while (!isCanonical(commonAncestor.getSlot(), commonAncestor.getRoot())) {
        commonAncestor = blocks.get(commonAncestor.getParentRoot());
      }
      return ReorgContext.of(
          oldHead.getRoot(),
          oldHead.getSlot(),
          oldHead.getStateRoot(),
          commonAncestor.getSlot(),
          commonAncestor.getRoot());
    }

    private boolean isCanonical(final UInt64 slot, final Bytes32 blockRoot) {
      SignedBeaconBlock block = head;
      while (block.getSlot().isGreaterThan(slot)) {
        block = blocks.get(block.getParentRoot());
      }
      return block.getRoot().equals(blockRoot);
    }

    void check(final String description, final Checks checks) {
      assertThat(finalizedCheckpoint)
          .describedAs("%s: latest finalized checkpoint", description)
          .isEqualTo(
              new Checkpoint(
                  UInt64.valueOf(checks.latestFinalizedCheckpoint.epoch),
                  Bytes32.fromHexString(checks.latestFinalizedCheckpoint.root)));

      for (final BootstrapCheck check : checks.bootstraps) {
        assertMatches(
            description + ": bootstrap for block " + check.blockRoot,
            Optional.ofNullable(bootstraps.get(Bytes32.fromHexString(check.blockRoot))),
            check.bootstrap);
      }
      assertThat(bootstraps.keySet())
          .describedAs("%s: blocks with a bootstrap", description)
          .isSubsetOf(
              checks.bootstraps.stream()
                  .map(check -> Bytes32.fromHexString(check.blockRoot))
                  .toList());

      for (final BestUpdateCheck check : checks.bestUpdates) {
        assertMatches(
            description + ": best update for period " + check.period,
            store.getBestUpdatesInRange(UInt64.valueOf(check.period), 1).stream().findFirst(),
            check.update);
      }
      assertMatches(
          description + ": latest finality update",
          store.getLatestFinalityUpdate(),
          checks.latestFinalityUpdate);
      assertMatches(
          description + ": latest optimistic update",
          store.getLatestOptimisticUpdate(),
          checks.latestOptimisticUpdate);
    }

    private void assertMatches(
        final String description,
        final Optional<? extends SszData> actual,
        final ForkedObject expected) {
      if (expected == null) {
        assertThat(actual).describedAs(description).isEmpty();
        return;
      }
      assertThat(actual).describedAs(description).isPresent();
      assertThat((SszData) actual.orElseThrow())
          .describedAs(description)
          .isEqualTo(
              TestDataUtils.loadSsz(
                  testDefinition, expected.fileName(), actual.orElseThrow().getSchema()));
    }

    @Override
    public SafeFuture<Void> onNewLightClientBootstrap(final LightClientBootstrap bootstrap) {
      bootstraps.put(bootstrap.getLightClientHeader().getBeacon().hashTreeRoot(), bootstrap);
      return SafeFuture.COMPLETE;
    }

    @Override
    public SafeFuture<Void> onNewBestLightClientUpdate(
        final UInt64 period, final LightClientUpdate update, final Bytes32 signatureBlockRoot) {
      return SafeFuture.COMPLETE;
    }

    @Override
    public SafeFuture<Void> onRemoveBestLightClientUpdates(final Collection<UInt64> periods) {
      return SafeFuture.COMPLETE;
    }

    @Override
    public SafeFuture<Void> onPruneBestLightClientUpdatesBefore(final UInt64 period) {
      return SafeFuture.COMPLETE;
    }
  }

  private static class Step {
    @JsonProperty("new_block")
    private ForkedObject newBlock;

    @JsonProperty("new_head")
    private NewHead newHead;
  }

  private static class NewHead {
    @JsonProperty(value = "head_block_root", required = true)
    private String headBlockRoot;

    @JsonProperty(value = "checks", required = true)
    private Checks checks;
  }

  private static class Checks {
    @JsonProperty(value = "latest_finalized_checkpoint", required = true)
    private CheckpointCheck latestFinalizedCheckpoint;

    @JsonProperty(value = "bootstraps", required = true)
    private List<BootstrapCheck> bootstraps;

    @JsonProperty(value = "best_updates", required = true)
    private List<BestUpdateCheck> bestUpdates;

    @JsonProperty("latest_finality_update")
    private ForkedObject latestFinalityUpdate;

    @JsonProperty("latest_optimistic_update")
    private ForkedObject latestOptimisticUpdate;
  }

  private static class CheckpointCheck {
    @JsonProperty(value = "epoch", required = true)
    private long epoch;

    @JsonProperty(value = "root", required = true)
    private String root;
  }

  private static class BootstrapCheck {
    @JsonProperty(value = "block_root", required = true)
    private String blockRoot;

    @JsonProperty("bootstrap")
    private ForkedObject bootstrap;
  }

  private static class BestUpdateCheck {
    @JsonProperty(value = "period", required = true)
    private long period;

    @JsonProperty("update")
    private ForkedObject update;
  }

  @JsonIgnoreProperties("fork_digest")
  private static class ForkedObject {
    @JsonProperty(value = "data", required = true)
    private String data;

    String fileName() {
      return data + ".ssz_snappy";
    }
  }
}
