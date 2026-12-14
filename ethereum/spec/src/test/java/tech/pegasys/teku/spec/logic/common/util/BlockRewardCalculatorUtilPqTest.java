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

package tech.pegasys.teku.spec.logic.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.common.util.BlockRewardCalculatorUtil.BlockRewardData;

class BlockRewardCalculatorUtilPqTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final int VALIDATOR_COUNT = 64;

  private static ChainBuilder chainBuilder;
  private static List<SignedBlockAndState> chain;

  private final BlockRewardCalculatorUtil calculator = new BlockRewardCalculatorUtil(SPEC);

  @BeforeAll
  static void buildChain() {
    chainBuilder =
        ChainBuilder.create(
            SPEC, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT));
    chainBuilder.generateGenesis();
    chain = chainBuilder.finalizeCurrentChain(Optional.empty());
  }

  @Test
  void rewardsAPqBlockWithoutASyncAggregate() throws Exception {
    final SignedBlockAndState blockAndState = blockWithAttestations();
    final BeaconBlock block = blockAndState.getBlock().getMessage();
    final BeaconState parentState =
        chainBuilder.getBlockAndState(block.getParentRoot()).orElseThrow().getState();

    final BlockRewardData reward = calculator.getBlockRewardData(block, parentState);

    assertThat(reward.proposerIndex()).isEqualTo(block.getProposerIndex());
    assertThat(reward.syncAggregate()).isZero();
    assertThat(reward.attestations()).isPositive();
    // The block's only reward is for its attestations, so it is the proposer's gain
    final BeaconState preState = SPEC.processSlots(parentState, block.getSlot());
    final int proposer = block.getProposerIndex().intValue();
    assertThat(
            blockAndState
                .getState()
                .getBalances()
                .getElement(proposer)
                .minus(preState.getBalances().getElement(proposer)))
        .isEqualTo(UInt64.valueOf(reward.getTotal()));
  }

  private static SignedBlockAndState blockWithAttestations() {
    return chain.stream()
        .filter(b -> !b.getBlock().getMessage().getBody().getAttestations().isEmpty())
        .findFirst()
        .orElseThrow();
  }
}
