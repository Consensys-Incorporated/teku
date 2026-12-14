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

package tech.pegasys.teku.spec.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;

/** A PQ chain built with the spec's test keys: VRF reveals and XMSS signatures throughout. */
class ChainBuilderPqTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final int VALIDATOR_COUNT = 64;

  private static ChainBuilder chainBuilder;
  private static List<SignedBlockAndState> chain;

  @BeforeAll
  static void buildChain() {
    chainBuilder =
        ChainBuilder.create(
            SPEC, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT));
    chainBuilder.generateGenesis();
    // Asserts the chain finalizes
    chain = chainBuilder.finalizeCurrentChain(Optional.empty());
  }

  @Test
  void startsFromTheSpecsTestGenesis() {
    assertThat(chainBuilder.getGenesis().getState().getGenesisValidatorsRoot())
        .isEqualTo(
            PqTestGenesis.createGenesisState(SPEC, VALIDATOR_COUNT).getGenesisValidatorsRoot());
  }

  @Test
  void justifiesAndFinalizesWithEveryValidatorAttesting() {
    final BeaconState head = chainBuilder.getLatestBlockAndState().getState();
    assertThat(head.getFinalizedCheckpoint().getEpoch()).isGreaterThanOrEqualTo(UInt64.valueOf(2));
    assertThat(head.getCurrentJustifiedCheckpoint().getEpoch())
        .isGreaterThan(head.getFinalizedCheckpoint().getEpoch());
  }

  @Test
  void blocksPassTheStateTransitionWithEverySignatureChecked() throws StateTransitionException {
    BeaconState state = chainBuilder.getGenesis().getState();
    for (final SignedBlockAndState blockAndState : chain) {
      state =
          SPEC.processBlock(
              state, blockAndState.getBlock(), BLSSignatureVerifier.SIMPLE, Optional.empty());
      assertThat(state.hashTreeRoot()).isEqualTo(blockAndState.getState().hashTreeRoot());
    }
  }

  @Test
  void refusesABlockSignedWithAnotherKey() {
    final SignedBlockAndState first = chain.getFirst();
    final BeaconBlock block = first.getBlock().getMessage();
    final int otherValidator = (block.getProposerIndex().intValue() + 1) % VALIDATOR_COUNT;
    final SignedBeaconBlock wronglySigned =
        SignedBeaconBlock.create(
            SPEC,
            block,
            PqTestKeys.sign(
                otherValidator,
                new SigningRootUtil(SPEC)
                    .signingRootForSignBlock(block, first.getState().getForkInfo())));

    assertThatThrownBy(
            () ->
                SPEC.processBlock(
                    chainBuilder.getGenesis().getState(),
                    wronglySigned,
                    BLSSignatureVerifier.SIMPLE,
                    Optional.empty()))
        .isInstanceOf(StateTransitionException.class);
  }

  @Test
  void blocksCarryOneSignaturePerAttester() {
    final BeaconBlockBodyPq body =
        BeaconBlockBodyPq.required(chain.getLast().getBlock().getMessage().getBody());
    assertThat(body.getAttestations()).isNotEmpty();
    for (final Attestation attestation : body.getAttestations()) {
      assertThat(attestation.getXmssSignatures())
          .hasSize(attestation.getAggregationBits().getBitCount());
    }
  }
}
