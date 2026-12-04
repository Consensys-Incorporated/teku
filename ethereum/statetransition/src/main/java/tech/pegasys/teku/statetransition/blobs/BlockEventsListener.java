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

package tech.pegasys.teku.statetransition.blobs;

import java.util.Optional;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SlotAndBlockRoot;

public interface BlockEventsListener {
  BlockEventsListener NOOP =
      new BlockEventsListener() {
        @Override
        public void onNewBlock(
            final SignedBeaconBlock block, final Optional<RemoteOrigin> remoteOrigin) {}

        @Override
        public void removeAllForBlock(final SlotAndBlockRoot slotAndBlockRoot) {}

        @Override
        public void removeBlock(final SignedBeaconBlock block) {}

        @Override
        public void enableBlockImportOnCompletion(final SignedBeaconBlock block) {}
      };

  void onNewBlock(SignedBeaconBlock block, Optional<RemoteOrigin> remoteOrigin);

  void removeAllForBlock(SlotAndBlockRoot slotAndBlockRoot);

  /**
   * Stops tracking this signed block, if it's the one tracked for its root, and keeps everything
   * else tracked for the root. Other signed copies of the block share the root: a correctly signed
   * copy can still be fetched and use what was already collected for it.
   */
  void removeBlock(SignedBeaconBlock block);

  default void onBlockImported(final SignedBeaconBlock block) {
    removeAllForBlock(block.getSlotAndBlockRoot());
  }

  void enableBlockImportOnCompletion(SignedBeaconBlock block);
}
