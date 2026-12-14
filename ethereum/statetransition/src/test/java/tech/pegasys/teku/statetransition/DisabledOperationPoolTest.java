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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.statetransition.validation.ValidationResultCode;

class DisabledOperationPoolTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final OperationPool<SignedVoluntaryExit> pool =
      new DisabledOperationPool<>("Voluntary exits are not supported on PQ");

  @Test
  void refusesEveryOperationWithItsReason() {
    final SignedVoluntaryExit exit = dataStructureUtil.randomSignedVoluntaryExit();

    assertThat(pool.addLocal(exit)).isCompletedWithValueMatching(this::isTheReason);
    assertThat(pool.addRemote(exit, Optional.empty()))
        .isCompletedWithValueMatching(this::isTheReason);
    assertThat(pool.getAll()).isEmpty();
    assertThat(pool.size()).isZero();
  }

  @Test
  void keepsNothingAddedFromBlocks() {
    pool.addAll(
        SszListSchema.create(SignedVoluntaryExit.SSZ_SCHEMA, 16)
            .of(dataStructureUtil.randomSignedVoluntaryExit()));

    assertThat(pool.getAll()).isEmpty();
  }

  @Test
  void givesNoBlockAnyOperation() {
    final BeaconState state = dataStructureUtil.randomBeaconState();

    assertThatThrownBy(() -> pool.getItemsForBlock(state, 16))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Voluntary exits are not supported on PQ");
  }

  private boolean isTheReason(final InternalValidationResult result) {
    return result.code() == ValidationResultCode.REJECT
        && result.getDescription().orElseThrow().equals("Voluntary exits are not supported on PQ");
  }
}
