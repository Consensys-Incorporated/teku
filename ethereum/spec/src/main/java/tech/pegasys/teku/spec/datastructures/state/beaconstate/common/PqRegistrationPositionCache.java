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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.common;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;

public class PqRegistrationPositionCache<K, R extends SszData> {

  public static <K, R extends SszData> PqRegistrationPositionCache<K, R> createNoOp(
      final Function<BeaconState, SszList<R>> registrationsGetter,
      final Function<R, K> keyExtractor) {
    return new PqRegistrationPositionCache<>(registrationsGetter, keyExtractor) {
      @Override
      public synchronized void setPositions(final Map<K, Integer> positions) {}

      @Override
      public synchronized PqRegistrationPositionCache<K, R> copy() {
        return this;
      }
    };
  }

  private final Function<BeaconState, SszList<R>> registrationsGetter;
  private final Function<R, K> keyExtractor;
  private Map<K, Integer> positions;
  private boolean initialized;

  /** Selectors must be stateless to avoid retaining a state or registration list. */
  public PqRegistrationPositionCache(
      final Function<BeaconState, SszList<R>> registrationsGetter,
      final Function<R, K> keyExtractor) {
    this(registrationsGetter, keyExtractor, Map.of(), false);
  }

  private PqRegistrationPositionCache(
      final Function<BeaconState, SszList<R>> registrationsGetter,
      final Function<R, K> keyExtractor,
      final Map<K, Integer> positions,
      final boolean initialized) {
    this.registrationsGetter = registrationsGetter;
    this.keyExtractor = keyExtractor;
    this.positions = positions;
    this.initialized = initialized;
  }

  public synchronized Optional<Integer> getPosition(final BeaconState state, final K key) {
    if (initialized) {
      return Optional.ofNullable(positions.get(key));
    }
    final SszList<R> registrations = registrationsGetter.apply(state);
    final Map<K, Integer> index = new HashMap<>();
    for (int i = 0; i < registrations.size(); i++) {
      index.put(keyExtractor.apply(registrations.get(i)), i);
    }
    setPositions(index);
    return Optional.ofNullable(index.get(key));
  }

  public synchronized void setPositions(final Map<K, Integer> positions) {
    this.positions = Map.copyOf(positions);
    initialized = true;
  }

  public synchronized void invalidate() {
    positions = Map.of();
    initialized = false;
  }

  public synchronized PqRegistrationPositionCache<K, R> copy() {
    return new PqRegistrationPositionCache<>(
        registrationsGetter, keyExtractor, positions, initialized);
  }
}
