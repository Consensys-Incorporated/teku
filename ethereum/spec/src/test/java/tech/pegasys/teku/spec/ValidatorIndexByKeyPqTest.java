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

package tech.pegasys.teku.spec;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/** A PQ registry holds XMSS keys only: validators are found by those, and none by a BLS key. */
class ValidatorIndexByKeyPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BeaconState state = dataStructureUtil.randomBeaconState(8);

  @Test
  void findsAValidatorByItsXmssKey() {
    for (int index = 0; index < state.getValidators().size(); index++) {
      assertThat(
              spec.getValidatorIndexByXmssKey(
                  state, state.getValidators().get(index).getXmssPublicKey()))
          .contains(index);
    }
    assertThat(spec.getValidatorIndexByXmssKey(state, dataStructureUtil.randomXmssPublicKey()))
        .isEmpty();
  }

  @Test
  void findsNoValidatorByABlsKey() {
    assertThat(spec.getValidatorIndex(state, dataStructureUtil.randomPublicKey())).isEmpty();
  }

  @Test
  void findsNoValidatorByAnXmssKeyBeforePq() {
    final Spec gloasSpec = TestSpecFactory.createMinimalGloas();
    final DataStructureUtil gloasData = new DataStructureUtil(gloasSpec);

    assertThat(
            gloasSpec.getValidatorIndexByXmssKey(
                gloasData.randomBeaconState(8), dataStructureUtil.randomXmssPublicKey()))
        .isEmpty();
  }
}
