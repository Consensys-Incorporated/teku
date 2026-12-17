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

package tech.pegasys.teku.storage.server.kvstore;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.api.StorageUpdate;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.FinalizedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;

/** Stores each selected hot state and the finalized anchor in full. */
class FullHotStateStorage implements HotStateStorage {
  private final KvStoreCombinedDao dao;

  FullHotStateStorage(final KvStoreCombinedDao dao) {
    this.dao = dao;
  }

  @Override
  public Optional<BeaconState> getLatestAvailableFinalizedState(final UInt64 maxSlot) {
    return dao.getLatestAvailableFinalizedState(maxSlot);
  }

  @Override
  public Optional<BeaconState> getLatestFinalizedState() {
    return dao.getLatestFinalizedState();
  }

  @Override
  public Optional<BeaconState> getHotState(final Bytes32 root) {
    return dao.getHotState(root);
  }

  @Override
  public void writeLatestFinalizedState(final HotUpdater updater, final BeaconState state) {
    updater.setLatestFinalizedState(state);
  }

  @Override
  public void writeHotStates(final HotUpdater updater, final StorageUpdate update) {
    updater.addHotStates(update.getHotStates());
  }

  @Override
  public void addFinalizedState(
      final FinalizedUpdater updater, final Bytes32 root, final BeaconState state) {
    updater.addFinalizedState(root, state);
  }
}
