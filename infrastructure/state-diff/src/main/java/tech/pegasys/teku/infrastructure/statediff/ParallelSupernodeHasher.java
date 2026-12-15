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

package tech.pegasys.teku.infrastructure.statediff;

import static com.google.common.base.Preconditions.checkArgument;

import com.google.common.collect.Lists;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Semaphore;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;

/**
 * Computes the roots of supernodes on part of the common pool, for one caller at a time. Meant for
 * the supernodes a chain of diffs rebuilt, see {@link
 * TreeDiffApplier.ChainApplication#rebuiltSupernodes()}: they have no root until one is computed
 * from their content, and a root check of the result would hash them one after the other.
 *
 * <p>The supernodes are hashed in chunks. One chunk is one task, so no more threads than chunks
 * hash at a time and the rest of the common pool is left to its other users. A call made while
 * another is hashing does nothing: its supernodes are hashed by whoever first asks their roots.
 *
 * <p>The bound holds among the callers of one hasher, each hasher having its own permit. Whoever
 * reconstructs states holds one for as long as it does, shared by all its reconstructions: a hasher
 * made for each reconstruction bounds nothing.
 */
public final class ParallelSupernodeHasher {

  /** Fewer supernodes than this are not worth a parallel stream. */
  static final int DEFAULT_THRESHOLD = 64;

  private final int threshold;
  private final int chunks;
  private final Semaphore permit;

  /**
   * @param threshold the supernodes from which a call hashes them; fewer are left as they are
   * @param chunks the most chunks they are hashed in, which is the most threads hashing at a time
   */
  public ParallelSupernodeHasher(final int threshold, final int chunks) {
    this(threshold, chunks, new Semaphore(1));
  }

  ParallelSupernodeHasher(final int threshold, final int chunks, final Semaphore permit) {
    checkArgument(threshold >= 1, "Threshold must be at least 1: %s", threshold);
    checkArgument(chunks >= 1, "Chunks must be at least 1: %s", chunks);
    this.threshold = threshold;
    this.chunks = chunks;
    this.permit = permit;
  }

  /**
   * Creates a hasher that uses half the threads the common pool gives a parallel stream, the
   * calling thread among them, and at least two. On a common pool of one worker the two are the
   * caller and that worker, which is the whole of it. Each call creates a hasher with a permit of
   * its own: create one and share it, see the class comment.
   */
  public static ParallelSupernodeHasher createOnHalfTheCommonPool() {
    return new ParallelSupernodeHasher(
        DEFAULT_THRESHOLD, Math.max(2, (ForkJoinPool.getCommonPoolParallelism() + 1) / 2));
  }

  /**
   * Computes the roots of {@code supernodes}, unless they are fewer than the threshold or another
   * call is hashing.
   */
  public void hash(final Collection<SszSuperNode> supernodes) {
    if (supernodes.size() < threshold || !permit.tryAcquire()) {
      return;
    }
    try {
      final List<SszSuperNode> nodes = List.copyOf(supernodes);
      final int chunkSize = Math.ceilDiv(nodes.size(), chunks);
      // A lambda, not a method reference: resolving the reference needs the Sha256 overload's
      // parameter type, which this module does not depend on
      Lists.partition(nodes, chunkSize).parallelStream()
          .forEach(chunk -> chunk.forEach(node -> node.hashTreeRoot()));
    } finally {
      permit.release();
    }
  }
}
