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

package tech.pegasys.teku.statetransition;

import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszCollection;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * The pool of an operation that a network does not have, such as voluntary exits and BLS-change
 * messages on a PQ network. It refuses every operation it is given and holds none, so no block asks
 * it for any.
 */
public class DisabledOperationPool<T extends SszData> implements OperationPool<T> {

  private final String reason;

  public DisabledOperationPool(final String reason) {
    this.reason = reason;
  }

  @Override
  public void subscribeOperationAdded(final OperationAddedSubscriber<T> subscriber) {}

  @Override
  public SszList<T> getItemsForBlock(
      final BeaconState stateAtBlockSlot, final int maxItemsForBlock) {
    throw new IllegalStateException(reason);
  }

  @Override
  public SszList<T> getItemsForBlock(
      final BeaconState stateAtBlockSlot,
      final int maxItemsForBlock,
      final Predicate<T> filter,
      final Consumer<T> includedItemConsumer) {
    throw new IllegalStateException(reason);
  }

  @Override
  public SafeFuture<InternalValidationResult> addLocal(final T item) {
    return SafeFuture.completedFuture(InternalValidationResult.reject("%s", reason));
  }

  @Override
  public SafeFuture<InternalValidationResult> addRemote(
      final T item, final Optional<UInt64> arrivalTimestamp) {
    return SafeFuture.completedFuture(InternalValidationResult.reject("%s", reason));
  }

  @Override
  public void addAll(final SszCollection<T> items) {}

  @Override
  public void removeAll(final SszCollection<T> items) {}

  @Override
  public Set<T> getAll() {
    return Set.of();
  }

  @Override
  public int size() {
    return 0;
  }
}
