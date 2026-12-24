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

package tech.pegasys.teku.spec.logic.versions.pq.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** Izar's request rules that no vector at {@code pq-orbit} 9954c20c covers. */
class ExecutionRequestsProcessorPqTest {
  private static final long ETH = 1_000_000_000L;
  // Validators may consolidate from genesis
  private static final Spec SPEC =
      TestSpecFactory.createMinimalPq(builder -> builder.shardCommitteePeriod(UInt64.ZERO));
  private static BeaconStatePq genesis;

  private final SpecVersion izar = SPEC.forMilestone(SpecMilestone.IZAR);
  private final ExecutionRequestsProcessorPq processor =
      (ExecutionRequestsProcessorPq) izar.getExecutionRequestsProcessor().orElseThrow();

  @BeforeAll
  static void createGenesis() {
    genesis = BeaconStatePq.required(PqTestGenesis.createGenesisState(SPEC, 64));
  }

  @Test
  void aConsolidationFillsTheTargetToOneIncrementAboveItsMaximum() {
    // The target's maximum is 32 ETH and its balance 32 ETH
    final BeaconState fits = genesis.updated(state -> state.getBalances().setElement(0, eth(1)));
    final BeaconState overflows =
        genesis.updated(state -> state.getBalances().setElement(0, eth(1).plus(1)));

    final BeaconStatePq post = consolidate(fits);
    assertThat(post.getPendingConsolidations()).hasSize(1);
    assertThat(post.getPendingConsolidations().get(0).getSourceIndex()).isZero();
    assertThat(post.getPendingConsolidations().get(0).getTargetIndex()).isEqualTo(1);
    assertThat(post.getValidators().get(0).getExitEpoch()).isNotEqualTo(FAR_FUTURE_EPOCH);

    assertThat(consolidate(overflows)).isEqualTo(overflows);
    assertThat(consolidate(genesis)).isEqualTo(genesis);
  }

  @Test
  void aConsolidationNeedsNoCompoundingTarget() {
    final BeaconState higherMaximum =
        genesis.updated(
            state -> state.getValidators().update(1, v -> v.withMaxEffectiveBalance(eth(2_048))));

    assertThat(consolidate(higherMaximum).getPendingConsolidations()).hasSize(1);
  }

  private BeaconStatePq consolidate(final BeaconState state) {
    final ConsolidationRequest request =
        SchemaDefinitionsPq.required(izar.getSchemaDefinitions())
            .getConsolidationRequestSchema()
            .create(PqTestGenesis.getExecutionAddress(0), requestKey(0), requestKey(1));
    return BeaconStatePq.required(
        state.updated(
            mutable -> processor.processConsolidationRequests(mutable, List.of(request))));
  }

  private static XmssPublicKey key(final int index) {
    return genesis.getValidators().get(index).getXmssPublicKey();
  }

  private static BLSPublicKey requestKey(final int index) {
    return BLSPublicKey.fromBytesCompressed(
        Bytes48.wrap(Bytes.concatenate(XMSS_DEPOSIT_PREFIX, key(index).toBytes())));
  }

  private static UInt64 eth(final long amount) {
    return UInt64.valueOf(amount * ETH);
  }
}
