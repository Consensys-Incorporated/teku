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

package tech.pegasys.teku.statetransition.lightclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.api.LightClientUpdateChannel;

/** PQ has no sync committees, so the light client server has nothing to serve for its blocks. */
class LightClientServerServicePqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);
  private final LightClientUpdateChannel channel = mock(LightClientUpdateChannel.class);
  private final LightClientUpdateStore store = new LightClientUpdateStore(spec, channel);
  private final LightClientServerService service =
      new LightClientServerService(
          spec,
          store,
          root -> fail("should not look up blocks"),
          root -> fail("should not look up states"),
          (slot, root) -> fail("should not check canonical blocks"),
          new StubAsyncRunner(timeProvider),
          timeProvider);

  @Test
  void onNewFinalizedCheckpoint_shouldIgnoreCheckpointWithoutSyncCommittees() {
    // Used to throw "Fork at slot 16 does not support sync committees" on every finalization
    service.onNewFinalizedCheckpoint(
        new Checkpoint(UInt64.valueOf(2), dataStructureUtil.randomBytes32()), false);
    service.onNewFinalizedCheckpoint(
        new Checkpoint(UInt64.ZERO, dataStructureUtil.randomBytes32()), false);

    verifyNoInteractions(channel);
    assertThat(store.getLatestFinalityUpdate()).isEmpty();
  }

  @Test
  void onBlockImported_shouldIgnoreBlockWithoutSyncCommittees() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(UInt64.valueOf(16));

    service.onBlockImported(block, false);

    verifyNoInteractions(channel);
    assertThat(store.getLatestOptimisticUpdate()).isEmpty();
  }
}
