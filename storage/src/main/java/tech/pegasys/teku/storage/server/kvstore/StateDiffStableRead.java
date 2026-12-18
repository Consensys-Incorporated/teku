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

import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff.StateDiffVerificationException;

/**
 * A read of state diff DAG nodes that answers only when the finalized checkpoint did not move while
 * it read, so from a view no finalization changed.
 *
 * <p>Queries run alongside storage updates, and rebuilding a state takes many lookups, so a
 * finalization can delete nodes in the middle of a read. This is normal on a healthy database; a
 * hot state stored in full is one lookup and has no such race.
 *
 * <p>On a running node, node data is deleted only in a transaction that moves the finalized
 * checkpoint. So a read made between two equal looks at the checkpoint saw what is stored, and its
 * failure is real. A read across a move is made again at once, since that finalization has already
 * committed.
 *
 * <p>A lock would make finalizations wait for reads, and {@link KvStoreAccessor} offers no snapshot
 * to read from.
 */
final class StateDiffStableRead {
  private static final Logger LOG = LogManager.getLogger();

  /** How many times a read is made again after its first attempt saw the checkpoint move. */
  static final int MAX_RETRIES = 8;

  private StateDiffStableRead() {}

  /**
   * Runs attempt between two looks at the finalized checkpoint. Unmoved: returns its result or
   * rethrows its StateDiffVerificationException. Moved: runs it again, at most MAX_RETRIES more
   * times, then returns empty.
   *
   * <p>Each run is given the checkpoint of its own first look. Any other exception of the attempt
   * propagates at once.
   *
   * @param description what is read, for the warning logged when every attempt saw a move, such as
   *     {@code "hot state of block <root>"}
   */
  static <T> Optional<T> readAtStableCheckpoint(
      final Supplier<String> description,
      final Supplier<Optional<Checkpoint>> finalizedCheckpoint,
      final Function<Optional<Checkpoint>, Optional<T>> attempt) {
    for (int retries = 0; retries <= MAX_RETRIES; retries++) {
      final Optional<Checkpoint> before = finalizedCheckpoint.get();
      final Optional<T> result;
      try {
        result = attempt.apply(before);
      } catch (final StateDiffVerificationException e) {
        if (before.equals(finalizedCheckpoint.get())) {
          throw e;
        }
        continue;
      }
      if (before.equals(finalizedCheckpoint.get())) {
        return result;
      }
    }
    LOG.warn(
        "The finalized checkpoint moved during each of {} attempts to read the {} from state diff"
            + " storage: answering no state",
        MAX_RETRIES + 1,
        description.get());
    return Optional.empty();
  }
}
