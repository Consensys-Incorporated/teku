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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.client.ChainHead;
import tech.pegasys.teku.storage.client.RecentChainData;

class GossipValidationHelperIzarTest {
  private static final UInt64 IZAR_FORK_EPOCH = UInt64.valueOf(2);

  private final Spec spec =
      TestSpecFactory.create(
          SpecMilestone.IZAR,
          Eth2Network.MINIMAL,
          builder -> builder.izarForkEpoch(IZAR_FORK_EPOCH));
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final ChainHead chainHead = mock(ChainHead.class);
  private final Bytes32 headRoot = Bytes32.fromHexString("0x01");
  private final GossipValidationHelper helper =
      new GossipValidationHelper(
          spec, StubTimeProvider.withTimeInSeconds(0), recentChainData, new NoOpMetricsSystem());

  @Test
  void processesAHeadFromBeforeTheUpgradeThroughIt() {
    final BeaconState hezeState = new DataStructureUtil(spec).randomBeaconState();
    final BeaconState izarState =
        new DataStructureUtil(TestSpecFactory.createMinimalPq()).randomBeaconState();
    givenHead(hezeState);
    when(recentChainData.retrieveCheckpointState(new Checkpoint(IZAR_FORK_EPOCH, headRoot)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(izarState)));

    assertThat(helper.getIzarHeadState()).isCompletedWithValue(Optional.of(izarState));
  }

  @Test
  void keepsAHeadFromIzar() {
    final BeaconState izarState =
        new DataStructureUtil(TestSpecFactory.createMinimalPq()).randomBeaconState();
    givenHead(izarState);

    assertThat(helper.getIzarHeadState()).isCompletedWithValue(Optional.of(izarState));
    verify(recentChainData, never()).retrieveCheckpointState(any());
  }

  @Test
  void rejectsABlsSignatureFromAnIzarBuilder() {
    final DataStructureUtil izarDataStructureUtil =
        new DataStructureUtil(TestSpecFactory.createMinimalPq());
    final BeaconState izarState = izarDataStructureUtil.stateBuilderPq(10, 1, 10).build();

    assertThat(
            helper.isSignatureValidWithRespectToBuilderIndex(
                izarDataStructureUtil.randomBytes32(),
                UInt64.ZERO,
                izarDataStructureUtil.randomSignature(),
                izarState))
        .isFalse();
  }

  private void givenHead(final BeaconState state) {
    when(recentChainData.getChainHead()).thenReturn(Optional.of(chainHead));
    when(chainHead.getRoot()).thenReturn(headRoot);
    when(chainHead.getState()).thenReturn(SafeFuture.completedFuture(state));
  }
}
