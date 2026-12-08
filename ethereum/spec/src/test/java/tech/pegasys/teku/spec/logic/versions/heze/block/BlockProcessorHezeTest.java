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

package tech.pegasys.teku.spec.logic.versions.heze.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BlockProcessorHezeTest {
  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void processAndValidateBlock_shouldNotReadRemovedDeposits() {
    final BeaconState state = dataStructureUtil.randomBeaconState();
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock();
    final BlockProcessor blockProcessor = spec.getGenesisSpec().getBlockProcessor();

    try (final LogCaptor logCaptor = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      // The random BLS to execution changes fail pre-processing validation, after the retry that
      // would apply the block's deposits
      assertThatThrownBy(
              () ->
                  blockProcessor.processAndValidateBlock(
                      block,
                      state,
                      IndexedAttestationCache.NOOP,
                      BLSSignatureVerifier.NOOP,
                      Optional.empty()))
          .isInstanceOf(StateTransitionException.class);
      assertThat(logCaptor.getErrorLogs()).isEmpty();
    }
  }
}
