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
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

class XmssValidatorIndexCacheTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final BeaconStateSchemaPq schema =
      BeaconStateSchemaPq.create(
          SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig()),
          spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry());

  @Test
  void findsAndCachesEveryScannedIndex() {
    final XmssValidatorIndexCache cache = new XmssValidatorIndexCache();
    final BeaconStatePq state = stateWith(5);

    assertThat(cache.getValidatorIndex(state, key(2))).contains(2);
    assertThat(cache.getLastCachedIndex()).isEqualTo(2);
    assertThat(cache.getValidatorIndex(state, key(9))).isEmpty();
    assertThat(cache.getLastCachedIndex()).isEqualTo(4);
    assertThat(cache.getValidatorIndex(state, key(4))).contains(4);
  }

  @Test
  void aCachedIndexPastTheRegistryIsNotReturned() {
    final XmssValidatorIndexCache cache = new XmssValidatorIndexCache();
    assertThat(cache.getValidatorIndex(stateWith(5), key(4))).contains(4);
    // A state with a shorter registry shares the cache
    assertThat(cache.getValidatorIndex(stateWith(3), key(4))).isEmpty();
  }

  @Test
  void findsValidatorsAddedAfterAScan() {
    final XmssValidatorIndexCache cache = new XmssValidatorIndexCache();
    assertThat(cache.getValidatorIndex(stateWith(3), key(4))).isEmpty();
    assertThat(cache.getValidatorIndex(stateWith(6), key(4))).contains(4);
  }

  @Test
  void aCachedIndexHoldingAnotherKeyIsNotReturned() {
    final XmssValidatorIndexCache cache = new XmssValidatorIndexCache();
    // Two forks add different validators at index 3; the first caches key 30 there
    final BeaconStatePq forkA = stateWithKeys(List.of(0, 1, 2, 30));
    final BeaconStatePq forkB = stateWithKeys(List.of(0, 1, 2, 31, 30));
    assertThat(cache.getValidatorIndex(forkA, key(30))).contains(3);
    assertThat(cache.getValidatorIndex(forkB, key(30))).contains(4);
    assertThat(cache.getValidatorIndex(forkB, key(32))).isEmpty();
    assertThat(cache.getValidatorIndex(stateWithKeys(List.of(0, 1, 2, 31)), key(30))).isEmpty();
  }

  @Test
  void noOpInstanceAlwaysScans() {
    final BeaconStatePq state = stateWith(4);
    assertThat(XmssValidatorIndexCache.NO_OP_INSTANCE.getValidatorIndex(state, key(3))).contains(3);
    assertThat(XmssValidatorIndexCache.NO_OP_INSTANCE.getValidatorIndex(state, key(1))).contains(1);
    assertThat(XmssValidatorIndexCache.NO_OP_INSTANCE.getLastCachedIndex()).isEqualTo(-1);
  }

  private BeaconStatePq stateWith(final int validatorCount) {
    return stateWithKeys(IntStream.range(0, validatorCount).boxed().toList());
  }

  private BeaconStatePq stateWithKeys(final List<Integer> keys) {
    return schema
        .createEmpty()
        .updatedPq(
            state -> {
              for (final int keyId : keys) {
                state
                    .getValidators()
                    .append(
                        new ValidatorPq(
                            0,
                            key(keyId),
                            Bytes.wrap(new byte[40]),
                            Eth1Address.ZERO,
                            UInt64.valueOf(32_000_000_000L),
                            UInt64.ZERO,
                            false,
                            UInt64.ZERO,
                            UInt64.ZERO,
                            FAR_FUTURE_EPOCH,
                            FAR_FUTURE_EPOCH));
              }
            });
  }

  private static XmssPublicKey key(final int index) {
    return XmssPublicKey.fromBytes(Bytes.repeat((byte) (index + 1), 40));
  }
}
