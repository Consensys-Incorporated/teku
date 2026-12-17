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
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.FinalizedUpdater;
import tech.pegasys.teku.storage.server.kvstore.dataaccess.KvStoreCombinedDao.HotUpdater;

/**
 * Reads and writes of hot states and the finalized anchor.
 *
 * <p>Deletes are not part of this interface: full states are deleted directly through the DAO.
 */
interface HotStateStorage {
  Optional<BeaconState> getLatestAvailableFinalizedState(UInt64 maxSlot);

  Optional<BeaconState> getLatestFinalizedState();

  Optional<BeaconState> getHotState(Bytes32 root);

  void writeLatestFinalizedState(HotUpdater updater, BeaconState state);

  void writeHotStates(HotUpdater updater, StorageUpdate update);

  void addFinalizedState(FinalizedUpdater updater, Bytes32 root, BeaconState state);
}
