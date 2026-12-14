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

import com.google.common.annotations.VisibleForTesting;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import tech.pegasys.teku.infrastructure.collections.cache.Cache;
import tech.pegasys.teku.infrastructure.collections.cache.LRUCache;
import tech.pegasys.teku.infrastructure.collections.cache.NoOpCache;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Validator indices by XMSS key, as {@link ValidatorIndexCache} keeps them by BLS key. A validator
 * keeps its index for good, so one instance is shared by every copy of a state's caches.
 */
public class XmssValidatorIndexCache {
  private static final int INDEX_NONE = -1;
  public static final XmssValidatorIndexCache NO_OP_INSTANCE =
      new XmssValidatorIndexCache(NoOpCache.getNoOpCache(), INDEX_NONE);

  private final Cache<XmssPublicKey, Integer> validatorIndices;
  private final AtomicInteger lastCachedIndex;

  @VisibleForTesting
  XmssValidatorIndexCache(
      final Cache<XmssPublicKey, Integer> validatorIndices, final int lastCachedIndex) {
    this.validatorIndices = validatorIndices;
    this.lastCachedIndex = new AtomicInteger(lastCachedIndex);
  }

  public XmssValidatorIndexCache() {
    this(LRUCache.create(Integer.MAX_VALUE - 1), INDEX_NONE);
  }

  public Optional<Integer> getValidatorIndex(
      final BeaconState state, final XmssPublicKey publicKey) {
    final SszList<Validator> validators = state.getValidators();
    final Optional<Integer> validatorIndex = validatorIndices.getCached(publicKey);
    if (validatorIndex.isPresent()) {
      // The cache is shared by the states of every fork since a common ancestor, which may have
      // added different validators at the same index, so a cached index counts only if this
      // state holds the key there
      final int index = validatorIndex.get();
      if (index < validators.size() && validators.get(index).getXmssPublicKey().equals(publicKey)) {
        return validatorIndex;
      }
      return scanState(validators, publicKey);
    }
    return findIndexFromState(validators, publicKey);
  }

  private static Optional<Integer> scanState(
      final SszList<Validator> validators, final XmssPublicKey publicKey) {
    for (int i = 0; i < validators.size(); i++) {
      if (validators.get(i).getXmssPublicKey().equals(publicKey)) {
        return Optional.of(i);
      }
    }
    return Optional.empty();
  }

  public void invalidateWithNewValue(final XmssPublicKey publicKey, final int updatedIndex) {
    validatorIndices.invalidateWithNewValue(publicKey, updatedIndex);
  }

  @VisibleForTesting
  int getLastCachedIndex() {
    return lastCachedIndex.get();
  }

  private Optional<Integer> findIndexFromState(
      final SszList<Validator> validators, final XmssPublicKey publicKey) {
    for (int i = Math.max(lastCachedIndex.get() + 1, 0); i < validators.size(); i++) {
      final XmssPublicKey key = validators.get(i).getXmssPublicKey();
      validatorIndices.invalidateWithNewValue(key, i);
      if (key.equals(publicKey)) {
        updateLastIndex(i);
        return Optional.of(i);
      }
    }
    // Every index of this state is now cached. The no-op instance caches nothing, so it must keep
    // scanning.
    if (!(validatorIndices instanceof NoOpCache)) {
      updateLastIndex(validators.size() - 1);
    }
    return Optional.empty();
  }

  private void updateLastIndex(final int index) {
    if (!(validatorIndices instanceof NoOpCache)) {
      lastCachedIndex.updateAndGet(current -> Math.max(current, index));
    }
  }
}
