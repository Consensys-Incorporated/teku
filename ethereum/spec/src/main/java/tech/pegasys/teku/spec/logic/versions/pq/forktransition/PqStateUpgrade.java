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

package tech.pegasys.teku.spec.logic.versions.pq.forktransition;

import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.logic.common.forktransition.StateUpgrade;

/**
 * PQ starts at genesis only for now. The spec's upgrade reads the spec's Heze state (no eth1
 * fields, the PQ registrations of EIP-8483), which Teku's Heze does not have yet, so it refuses
 * rather than build a PQ state from fields that do not match.
 */
public class PqStateUpgrade implements StateUpgrade<BeaconStatePq> {

  @Override
  public BeaconStatePq upgrade(final BeaconState preState) {
    throw new UnsupportedOperationException(
        "PQ starts at genesis only: the upgrade from Heze is not supported yet");
  }
}
