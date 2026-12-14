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

package tech.pegasys.teku.reference.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static tech.pegasys.teku.reference.TestDataUtils.loadStateFromSsz;

import java.nio.file.Files;
import java.util.List;
import java.util.stream.IntStream;
import org.opentest4j.TestAbortedException;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingFunction;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.reference.common.epoch_processing.EpochOperation;
import tech.pegasys.teku.reference.common.epoch_processing.EpochProcessingExecutor;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;

/**
 * Runs PQ's epoch processing on {@link PqLogic}: one step from {@code pre} to {@code post}, and the
 * whole epoch from {@code pre_epoch} to {@code post_epoch}. Step F7 of docs/pq-fast/pq-fast-plan.md
 * makes this logic the spec's, and the common executor takes over.
 *
 * <p>A case without {@code pre} checks the spec's own functions and ships no state for a client to
 * check.
 */
public class PqEpochProcessingTestExecutor implements TestExecutor {

  private static final String PRE_STATE_FILE = "pre.ssz_snappy";
  private static final String POST_STATE_FILE = "post.ssz_snappy";
  private static final String PRE_EPOCH_STATE_FILE = "pre_epoch.ssz_snappy";
  private static final String POST_EPOCH_STATE_FILE = "post_epoch.ssz_snappy";

  private final EpochOperation operation;

  public PqEpochProcessingTestExecutor(final EpochOperation operation) {
    this.operation = operation;
  }

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    if (!Files.exists(testDefinition.getTestDirectory().resolve(PRE_STATE_FILE))) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " ships no state: it checks the spec only");
    }
    // Some vectors schedule PQ after genesis but start their state on it
    final PqLogic logic = PqLogic.create(testDefinition.getSpec().forMilestone(SpecMilestone.PQ));
    final EpochProcessingExecutor executor =
        new EpochProcessingExecutor(logic.epochProcessor(), logic.validatorStatusFactory());
    assertAll(
        () ->
            assertTransition(
                testDefinition,
                PRE_STATE_FILE,
                POST_STATE_FILE,
                preState -> preState.updated(state -> executor.executeOperation(operation, state))),
        () -> {
          if (Files.exists(testDefinition.getTestDirectory().resolve(PRE_EPOCH_STATE_FILE))) {
            assertTransition(
                testDefinition,
                PRE_EPOCH_STATE_FILE,
                POST_EPOCH_STATE_FILE,
                logic.epochProcessor()::processEpoch);
          }
        });
  }

  /** Expects the transition to fail when the post state file is absent, as the vectors do. */
  private static void assertTransition(
      final TestDefinition testDefinition,
      final String preStateFileName,
      final String postStateFileName,
      final ExceptionThrowingFunction<BeaconState, BeaconState> transition)
      throws Throwable {
    final BeaconState preState = loadStateFromSsz(testDefinition, preStateFileName);
    if (!Files.exists(testDefinition.getTestDirectory().resolve(postStateFileName))) {
      assertThatThrownBy(() -> transition.apply(preState))
          .describedAs("%s -> exception", preStateFileName)
          .isInstanceOfAny(
              IllegalArgumentException.class,
              IllegalStateException.class,
              ArithmeticException.class,
              StateTransitionException.class,
              EpochProcessingException.class);
      return;
    }
    final BeaconState expectedPostState = loadStateFromSsz(testDefinition, postStateFileName);
    final BeaconState actualPostState = transition.apply(preState);
    // Only name the differing fields: whole states are too large to render
    final List<String> differingFields =
        IntStream.range(0, expectedPostState.size())
            .filter(
                i ->
                    !actualPostState
                        .get(i)
                        .hashTreeRoot()
                        .equals(expectedPostState.get(i).hashTreeRoot()))
            .mapToObj(i -> expectedPostState.getSchema().getFieldNames().get(i))
            .toList();
    assertThat(differingFields)
        .describedAs("%s -> %s: differing state fields", preStateFileName, postStateFileName)
        .isEmpty();
  }
}
