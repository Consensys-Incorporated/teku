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

package tech.pegasys.teku.storage.server.kvstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.storage.server.kvstore.StateDiffStableRead.readAtStableCheckpoint;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffVerificationException;

class StateDiffStableReadTest {

  private static final String DESCRIPTION = "hot state of block 0x01";
  private static final Optional<Checkpoint> CHECKPOINT_1 = checkpoint(1);
  private static final Optional<Checkpoint> CHECKPOINT_2 = checkpoint(2);
  private static final Optional<Checkpoint> CHECKPOINT_3 = checkpoint(3);

  @Test
  void returnsTheResultWhenTheCheckpointDidNotMove() {
    final ScriptedCheckpoints checkpoints = new ScriptedCheckpoints(CHECKPOINT_1, CHECKPOINT_1);
    final ScriptedAttempt attempt = new ScriptedAttempt(results("state"));

    assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).contains("state");

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void looksAtTheCheckpointAgainAfterASuccessfulRead() {
    // The checkpoint moved while the first attempt read: its state may pair values of two views
    final ScriptedCheckpoints checkpoints =
        new ScriptedCheckpoints(CHECKPOINT_1, CHECKPOINT_2, CHECKPOINT_2, CHECKPOINT_2);
    final ScriptedAttempt attempt = new ScriptedAttempt(results("torn", "state"));

    assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).contains("state");

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1, CHECKPOINT_2);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void retriesWhenTheCheckpointMovedAndReturnsTheLaterResult() {
    final ScriptedCheckpoints checkpoints =
        new ScriptedCheckpoints(
            CHECKPOINT_1, CHECKPOINT_2, CHECKPOINT_2, CHECKPOINT_3, CHECKPOINT_3, CHECKPOINT_3);
    final ScriptedAttempt attempt = new ScriptedAttempt(results("first", "second", "third"));

    assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).contains("third");

    // Each attempt is given its own fresh look, not the look that ended the previous one
    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1, CHECKPOINT_2, CHECKPOINT_3);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void repeatsAnEmptyResultWhenTheCheckpointMoved() {
    final ScriptedCheckpoints checkpoints =
        new ScriptedCheckpoints(CHECKPOINT_1, CHECKPOINT_2, CHECKPOINT_2, CHECKPOINT_2);
    final ScriptedAttempt attempt =
        new ScriptedAttempt(List.of(__ -> Optional.empty(), __ -> Optional.of("state")));

    assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).contains("state");

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1, CHECKPOINT_2);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void rethrowsAFailureSeenUnderAnUnmovedCheckpoint() {
    final ScriptedCheckpoints checkpoints = new ScriptedCheckpoints(CHECKPOINT_1, CHECKPOINT_1);
    final StateDiffVerificationException failure = new StateDiffVerificationException("Broken");
    final ScriptedAttempt attempt =
        new ScriptedAttempt(
            List.of(
                __ -> {
                  throw failure;
                }));

    assertThatThrownBy(() -> readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt))
        .isSameAs(failure);

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void dropsAFailureSeenWhileTheCheckpointMoved() {
    final ScriptedCheckpoints checkpoints =
        new ScriptedCheckpoints(CHECKPOINT_1, CHECKPOINT_2, CHECKPOINT_2, CHECKPOINT_2);
    final ScriptedAttempt attempt =
        new ScriptedAttempt(
            List.of(
                __ -> {
                  throw new StateDiffVerificationException("Deleted by the finalization");
                },
                __ -> Optional.of("state")));

    assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).contains("state");

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1, CHECKPOINT_2);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void answersEmptyAfterNineAttemptsThatAllMoved() {
    // Every look sees a later checkpoint than the one before it
    final List<Optional<Checkpoint>> looks = new ArrayList<>();
    for (int epoch = 1; epoch <= 2 * (StateDiffStableRead.MAX_RETRIES + 1); epoch++) {
      looks.add(checkpoint(epoch));
    }
    final ScriptedCheckpoints checkpoints = new ScriptedCheckpoints(looks);
    final List<Function<Optional<Checkpoint>, Optional<String>>> results = new ArrayList<>();
    for (int i = 0; i <= StateDiffStableRead.MAX_RETRIES; i++) {
      results.add(__ -> Optional.of("state"));
    }
    final ScriptedAttempt attempt = new ScriptedAttempt(results);

    try (final LogCaptor logCaptor = LogCaptor.forClass(StateDiffStableRead.class)) {
      assertThat(readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt)).isEmpty();
      // The warning names what was read
      assertThat(logCaptor.getWarnLogs()).singleElement().asString().contains(DESCRIPTION);
    }

    assertThat(StateDiffStableRead.MAX_RETRIES).isEqualTo(8);
    assertThat(attempt.givenCheckpoints).hasSize(9);
    checkpoints.assertAllLooksTaken();
  }

  @Test
  void propagatesAnyOtherExceptionAtOnce() {
    final ScriptedCheckpoints checkpoints = new ScriptedCheckpoints(CHECKPOINT_1);
    final IllegalStateException failure = new IllegalStateException("Storage closed");
    final ScriptedAttempt attempt =
        new ScriptedAttempt(
            List.of(
                __ -> {
                  throw failure;
                }));

    assertThatThrownBy(() -> readAtStableCheckpoint(() -> DESCRIPTION, checkpoints, attempt))
        .isSameAs(failure);

    assertThat(attempt.givenCheckpoints).containsExactly(CHECKPOINT_1);
    checkpoints.assertAllLooksTaken();
  }

  private static Optional<Checkpoint> checkpoint(final long epoch) {
    return Optional.of(
        new Checkpoint(UInt64.valueOf(epoch), Bytes32.fromHexStringLenient("0x" + epoch)));
  }

  private static List<Function<Optional<Checkpoint>, Optional<String>>> results(
      final String... states) {
    return Arrays.stream(states)
        .<Function<Optional<Checkpoint>, Optional<String>>>map(state -> __ -> Optional.of(state))
        .toList();
  }

  /** Answers each look at the finalized checkpoint from a script, and fails past its end. */
  private static class ScriptedCheckpoints implements Supplier<Optional<Checkpoint>> {
    private final Deque<Optional<Checkpoint>> looks;

    @SafeVarargs
    private ScriptedCheckpoints(final Optional<Checkpoint>... looks) {
      this(Arrays.asList(looks));
    }

    private ScriptedCheckpoints(final List<Optional<Checkpoint>> looks) {
      this.looks = new ArrayDeque<>(looks);
    }

    @Override
    public Optional<Checkpoint> get() {
      assertThat(looks).describedAs("a look at the checkpoint beyond the script").isNotEmpty();
      return looks.removeFirst();
    }

    private void assertAllLooksTaken() {
      assertThat(looks).describedAs("looks at the checkpoint not taken").isEmpty();
    }
  }

  /** Runs the scripted attempts in order, recording the checkpoint each is given. */
  private static class ScriptedAttempt implements Function<Optional<Checkpoint>, Optional<String>> {
    private final Deque<Function<Optional<Checkpoint>, Optional<String>>> attempts;
    private final List<Optional<Checkpoint>> givenCheckpoints = new ArrayList<>();

    private ScriptedAttempt(final List<Function<Optional<Checkpoint>, Optional<String>>> attempts) {
      this.attempts = new ArrayDeque<>(attempts);
    }

    @Override
    public Optional<String> apply(final Optional<Checkpoint> checkpoint) {
      assertThat(attempts).describedAs("an attempt beyond the script").isNotEmpty();
      givenCheckpoints.add(checkpoint);
      return attempts.removeFirst().apply(checkpoint);
    }
  }
}
