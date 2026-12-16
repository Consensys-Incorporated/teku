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

package tech.pegasys.teku.storage.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.store.HotStatePersistencePolicy.TransactionView;

class HotStatePersistencePolicyTest {

  // Minimal spec: 8 slots per epoch
  private final Spec spec = TestSpecFactory.createMinimalDeneb();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Bytes32 root = Bytes32.fromHexString("0x01");
  private final Bytes32 parentRoot = Bytes32.fromHexString("0x02");

  private final HotStatePersistencePolicy everySecondEpoch =
      HotStatePersistencePolicy.everyNthEpoch(spec, 2);

  @Test
  void everyNthEpoch_persistedBaseIsFirstBlockOfEveryNthEpoch() {
    assertThat(everySecondEpoch.getPersistedBase(slot(16), root, parentRoot, parentAt(15)))
        .contains(new SlotAndBlockRoot(slot(16), root));
    // After an empty first slot, still the first block of the epoch
    assertThat(everySecondEpoch.getPersistedBase(slot(18), root, parentRoot, parentAt(13)))
        .contains(new SlotAndBlockRoot(slot(18), root));
    // Epoch 1 is not a second epoch
    assertThat(everySecondEpoch.getPersistedBase(slot(8), root, parentRoot, parentAt(7))).isEmpty();
    assertThat(everySecondEpoch.getPersistedBase(slot(17), root, parentRoot, parentAt(16)))
        .isEmpty();
    assertThat(everySecondEpoch.getPersistedBase(slot(16), root, parentRoot, unknownParent()))
        .isEmpty();
    assertThat(everySecondEpoch.getReplayToleranceInEpochs()).isEqualTo(2);
  }

  @Test
  void everyNthEpoch_selectsOnlyFirstBlocksOfEveryNthEpoch() {
    final SignedBlockAndState firstSlot = dataStructureUtil.randomSignedBlockAndState(16);
    final SignedBlockAndState secondSlot = dataStructureUtil.randomSignedBlockAndState(17);
    final SignedBlockAndState afterEmptyFirstSlot = dataStructureUtil.randomSignedBlockAndState(18);
    final SignedBlockAndState unknownParent = dataStructureUtil.randomSignedBlockAndState(16);
    // Epoch 1 is not a second epoch
    final SignedBlockAndState otherEpoch = dataStructureUtil.randomSignedBlockAndState(8);
    final Map<Bytes32, UInt64> parentSlots =
        Map.of(
            firstSlot.getParentRoot(), slot(15),
            secondSlot.getParentRoot(), slot(16),
            afterEmptyFirstSlot.getParentRoot(), slot(13),
            otherEpoch.getParentRoot(), slot(7));

    final TransactionView transaction =
        transactionWith(
            List.of(firstSlot, secondSlot, afterEmptyFirstSlot, unknownParent, otherEpoch),
            blockRoot -> Optional.ofNullable(parentSlots.get(blockRoot)));

    assertThat(everySecondEpoch.selectStatesToPersist(transaction))
        .containsOnly(
            entry(firstSlot.getRoot(), firstSlot.getState()),
            entry(afterEmptyFirstSlot.getRoot(), afterEmptyFirstSlot.getState()));
  }

  @Test
  void everyNthEpoch_zeroPersistsNothing() {
    final HotStatePersistencePolicy never = HotStatePersistencePolicy.everyNthEpoch(spec, 0);

    final Function<Bytes32, Optional<UInt64>> noLookup =
        __ -> {
          throw new AssertionError("Parent looked up with persistence disabled");
        };
    final SignedBlockAndState block = dataStructureUtil.randomSignedBlockAndState(16);

    assertThat(never.getPersistedBase(slot(16), root, parentRoot, noLookup)).isEmpty();
    assertThat(never.selectStatesToPersist(transactionWith(List.of(block), noLookup))).isEmpty();
    assertThat(never.getReplayToleranceInEpochs()).isZero();

    // The same block has its state persisted when persistence is enabled
    assertThat(
            everySecondEpoch.selectStatesToPersist(
                transactionWith(List.of(block), __ -> Optional.of(slot(15)))))
        .containsOnly(entry(block.getRoot(), block.getState()));
  }

  private static TransactionView transactionWith(
      final List<SignedBlockAndState> blocks, final Function<Bytes32, Optional<UInt64>> blockSlot) {
    return new TransactionView() {
      @Override
      public Collection<SignedBlockAndState> blocks() {
        return blocks;
      }

      @Override
      public Optional<UInt64> blockSlot(final Bytes32 root) {
        return blockSlot.apply(root);
      }
    };
  }

  private static UInt64 slot(final long slot) {
    return UInt64.valueOf(slot);
  }

  private Function<Bytes32, Optional<UInt64>> parentAt(final long slot) {
    return blockRoot -> blockRoot.equals(parentRoot) ? Optional.of(slot(slot)) : Optional.empty();
  }

  private static Function<Bytes32, Optional<UInt64>> unknownParent() {
    return __ -> Optional.empty();
  }
}
