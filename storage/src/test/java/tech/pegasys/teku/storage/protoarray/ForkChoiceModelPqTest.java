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

package tech.pegasys.teku.storage.protoarray;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;

class ForkChoiceModelPqTest {

  /** Minimal: PTC_SIZE_IZAR 8 and PROPOSER_SCORE_BOOST 40, so the margin must exceed 3. */
  @Test
  void votesInFavorMustExceedThoseAgainstByTheBoostShareOfThePtc() {
    final ForkChoiceModelPq model = createModel(TestSpecFactory.createMinimalPq());

    assertThat(model.hasPayloadVoteMargin(4, 0)).isTrue();
    assertThat(model.hasPayloadVoteMargin(5, 1)).isTrue();
    assertThat(model.hasPayloadVoteMargin(8, 0)).isTrue();
    assertThat(model.hasPayloadVoteMargin(3, 0)).isFalse();
    assertThat(model.hasPayloadVoteMargin(5, 2)).isFalse();
    assertThat(model.hasPayloadVoteMargin(5, 3)).isFalse();
    assertThat(model.hasPayloadVoteMargin(0, 0)).isFalse();
  }

  /** Mainnet: PTC_SIZE_IZAR 32, so the margin must exceed 12. */
  @Test
  void theMarginScalesWithThePqPtc() {
    final ForkChoiceModelPq model = createModel(TestSpecFactory.createMainnetPq());

    assertThat(model.hasPayloadVoteMargin(13, 0)).isTrue();
    assertThat(model.hasPayloadVoteMargin(22, 10)).isFalse();
    assertThat(model.hasPayloadVoteMargin(23, 10)).isTrue();
  }

  @Test
  void pqBlocksUseThePqModel() {
    assertThat(new ForkChoiceModelFactory(TestSpecFactory.createMinimalPq()).forSlot(UInt64.ZERO))
        .isInstanceOf(ForkChoiceModelPq.class);
    assertThat(
            new ForkChoiceModelFactory(TestSpecFactory.createMinimalGloas()).forSlot(UInt64.ZERO))
        .isInstanceOf(ForkChoiceModelGloas.class)
        .isNotInstanceOf(ForkChoiceModelPq.class);
  }

  private static ForkChoiceModelPq createModel(final Spec spec) {
    return new ForkChoiceModelPq(
        SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig()));
  }
}
