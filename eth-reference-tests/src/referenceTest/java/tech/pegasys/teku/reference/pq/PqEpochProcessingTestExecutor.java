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
import static tech.pegasys.teku.reference.TestDataUtils.loadStateFromSsz;

import java.nio.file.Files;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import org.opentest4j.TestAbortedException;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;

/**
 * Runs one step of PQ's epoch processing on {@link PqLogic}, from {@code pre} to {@code post}.
 *
 * <p>The full epoch check from {@code pre_epoch} to {@code post_epoch} waits for step F7 of
 * docs/pq-fast/pq-fast-plan.md, which gives PQ its epoch processor. A case without {@code pre}
 * checks the spec's own functions and ships no state for a client to check.
 */
public class PqEpochProcessingTestExecutor implements TestExecutor {

  private static final String PRE_STATE_FILE = "pre.ssz_snappy";
  private static final String POST_STATE_FILE = "post.ssz_snappy";

  private final BiConsumer<PqLogic, MutableBeaconStatePq> step;

  public PqEpochProcessingTestExecutor(final BiConsumer<PqLogic, MutableBeaconStatePq> step) {
    this.step = step;
  }

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    if (!Files.exists(testDefinition.getTestDirectory().resolve(PRE_STATE_FILE))) {
      throw new TestAbortedException(
          "Test " + testDefinition.getDisplayName() + " ships no state: it checks the spec only");
    }
    final PqLogic logic = PqLogic.create(testDefinition.getSpec().getGenesisSpec());
    final BeaconStatePq preState =
        BeaconStatePq.required(loadStateFromSsz(testDefinition, PRE_STATE_FILE));
    if (!Files.exists(testDefinition.getTestDirectory().resolve(POST_STATE_FILE))) {
      assertThatThrownBy(() -> preState.updatedPq(state -> step.accept(logic, state)))
          .describedAs("pre -> exception")
          .isInstanceOfAny(
              IllegalArgumentException.class,
              IllegalStateException.class,
              ArithmeticException.class,
              StateTransitionException.class,
              EpochProcessingException.class);
      return;
    }
    final BeaconState expectedPostState = loadStateFromSsz(testDefinition, POST_STATE_FILE);
    final BeaconState actualPostState = preState.updatedPq(state -> step.accept(logic, state));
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
    assertThat(differingFields).describedAs("pre -> post: differing state fields").isEmpty();
  }
}
