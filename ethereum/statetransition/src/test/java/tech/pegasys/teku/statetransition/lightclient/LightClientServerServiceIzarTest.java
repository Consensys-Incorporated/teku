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

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class LightClientServerServiceIzarTest {
  private static final UInt64 IZAR_FORK_EPOCH = UInt64.ONE;

  private final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(IZAR_FORK_EPOCH);
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInMillis(0);

  @SuppressWarnings("unchecked")
  private final Function<Bytes32, SafeFuture<Optional<SignedBeaconBlock>>> retrieveBlockByRoot =
      mock(Function.class);

  @SuppressWarnings("unchecked")
  private final Function<Bytes32, SafeFuture<Optional<BeaconState>>> retrieveStateByRoot =
      mock(Function.class);

  @SuppressWarnings("unchecked")
  private final BiPredicate<UInt64, Bytes32> isCanonicalBlock = mock(BiPredicate.class);

  private final LightClientServerService service =
      new LightClientServerService(
          spec,
          new LightClientUpdateStore(spec),
          retrieveBlockByRoot,
          retrieveStateByRoot,
          isCanonicalBlock,
          new StubAsyncRunner(timeProvider),
          timeProvider);

  @Test
  void ignoresACheckpointFinalizedInIzar() {
    final Checkpoint checkpoint =
        new Checkpoint(IZAR_FORK_EPOCH, dataStructureUtil.randomBytes32());

    assertThatNoException().isThrownBy(() -> service.onNewFinalizedCheckpoint(checkpoint, false));
    verifyNoInteractions(retrieveBlockByRoot, retrieveStateByRoot, isCanonicalBlock);
  }

  @Test
  void ignoresAnImportedIzarBlock() {
    final SignedBeaconBlock block =
        dataStructureUtil.randomSignedBeaconBlock(spec.computeStartSlotAtEpoch(IZAR_FORK_EPOCH));

    service.onBlockImported(block, false);

    verifyNoInteractions(retrieveBlockByRoot, retrieveStateByRoot, isCanonicalBlock);
  }
}
