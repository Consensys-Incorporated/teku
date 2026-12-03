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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.collections.cache.Cache;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

public class ValidatorIndexCacheTest {
  final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createDefault());
  final BeaconState state = dataStructureUtil.randomBeaconState();
  final BLSPublicKey missingPublicKey = dataStructureUtil.randomPublicKey();

  @SuppressWarnings("unchecked")
  final Cache<BLSPublicKey, Integer> cache = mock(Cache.class);

  @Test
  public void shouldNotScanStateIfAlreadyHaveValidators() {
    final ValidatorIndexCache validatorIndexCache =
        new ValidatorIndexCache(cache, state.getValidators().size());

    when(cache.getCached(missingPublicKey)).thenReturn(Optional.empty());
    final Optional<Integer> index = validatorIndexCache.getValidatorIndex(state, missingPublicKey);

    verify(cache).getCached(missingPublicKey);
    verify(cache, never()).invalidateWithNewValue(any(), any());
    assertThat(index).isEmpty();
  }

  @Test
  public void shouldScanNewValidatorsInSuppliedState() {
    final ValidatorIndexCache validatorIndexCache =
        new ValidatorIndexCache(cache, state.getValidators().size() - 5);

    when(cache.getCached(missingPublicKey)).thenReturn(Optional.empty());
    final Optional<Integer> index = validatorIndexCache.getValidatorIndex(state, missingPublicKey);
    verify(cache).getCached(missingPublicKey);
    verify(cache, times(4)).invalidateWithNewValue(any(), any());
    assertThat(index).isEmpty();
  }

  @Test
  public void shouldGetAllValidatorKeysCachedIfMissingKeyPassed() {
    final ValidatorIndexCache validatorIndexCache = new ValidatorIndexCache();
    final Optional<Integer> index = validatorIndexCache.getValidatorIndex(state, missingPublicKey);
    assertThat(index).isEmpty();
    assertThat(validatorIndexCache.getValidatorIndices().size())
        .isEqualTo(state.getValidators().size());
  }

  @Test
  public void shouldPopulateCacheItemsFromState() {
    final ValidatorIndexCache validatorIndexCache = new ValidatorIndexCache();
    final BLSPublicKey foundKey =
        BLSPublicKey.fromBytesCompressed(state.getValidators().get(10).getPubkeyBytes());

    final Optional<Integer> index = validatorIndexCache.getValidatorIndex(state, foundKey);
    assertThat(index.get()).isEqualTo(10);
    assertThat(validatorIndexCache.getLastCachedIndex()).isEqualTo(10);
    assertThat(validatorIndexCache.getValidatorIndices().size()).isEqualTo(11);
  }

  @Test
  public void shouldFindValidatorsBeyondSmallerStateAfterMissingKeyScan() {
    final ValidatorIndexCache validatorIndexCache = new ValidatorIndexCache();
    final SszList<Validator> validators = state.getValidators();
    final int lastIndex = validators.size() - 1;
    final BeaconState smallerState =
        state.updated(
            mutableState ->
                mutableState.setValidators(
                    validators
                        .getSchema()
                        .createFromElements(validators.asList().subList(0, lastIndex - 1))));

    // The last validator of the larger state is cached by index, as `getValidatorPubKey` does
    validatorIndexCache.invalidateWithNewValue(publicKeyAt(lastIndex), lastIndex);
    assertThat(validatorIndexCache.getValidatorIndex(smallerState, missingPublicKey)).isEmpty();

    // The scan of the smaller state stopped before this validator, so it is still found
    assertThat(validatorIndexCache.getValidatorIndex(state, publicKeyAt(lastIndex - 1)))
        .contains(lastIndex - 1);
  }

  private BLSPublicKey publicKeyAt(final int index) {
    return BLSPublicKey.fromBytesCompressed(state.getValidators().get(index).getPubkeyBytes());
  }

  @Test
  public void shouldFilterItemsBeyondStateIndex() {
    final ValidatorIndexCache validatorIndexCache = new ValidatorIndexCache();
    validatorIndexCache.invalidateWithNewValue(missingPublicKey, 100);
    final Optional<Integer> index = validatorIndexCache.getValidatorIndex(state, missingPublicKey);

    assertThat(index).isEmpty();
    // state didn't get scanned, because we had the index but it was out of bounds
    assertThat(validatorIndexCache.getLastCachedIndex()).isEqualTo(-1);
    assertThat(validatorIndexCache.getValidatorIndices().size()).isEqualTo(1);
  }

  @Test
  public void shouldAdvanceLastCachedIndexWhenScannedKeysWereAlreadyCached() {
    final ValidatorIndexCache validatorIndexCache = new ValidatorIndexCache();
    final SszList<Validator> validators = state.getValidators();
    for (int i = 0; i < validators.size(); i++) {
      validatorIndexCache.invalidateWithNewValue(validators.get(i).getPublicKey(), i);
    }

    assertThat(validatorIndexCache.getValidatorIndex(state, missingPublicKey)).isEmpty();
    assertThat(validatorIndexCache.getLastCachedIndex()).isEqualTo(validators.size() - 1);
  }

  @Test
  public void shouldKeepScanningStateWithNoOpInstance() {
    final ValidatorIndexCache validatorIndexCache = ValidatorIndexCache.NO_OP_INSTANCE;

    assertThat(validatorIndexCache.getValidatorIndex(state, missingPublicKey)).isEmpty();
    assertThat(validatorIndexCache.getLastCachedIndex()).isEqualTo(-1);
    assertThat(validatorIndexCache.getValidatorIndex(state, publicKeyAt(0))).contains(0);
  }
}
