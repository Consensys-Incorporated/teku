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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze;

import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;

/**
 * Heze removes {@code eth1_data}, {@code eth1_data_votes}, {@code eth1_deposit_index} and {@code
 * deposit_requests_start_index} (EIP-8015). Their legacy accessors throw when called.
 */
public interface BeaconStateHeze extends BeaconStateGloas {

  @Override
  default Eth1Data getEth1Data() {
    throw new UnsupportedOperationException("eth1_data field was removed in Heze");
  }

  @Override
  default SszList<Eth1Data> getEth1DataVotes() {
    throw new UnsupportedOperationException("eth1_data_votes field was removed in Heze");
  }

  @Override
  default UInt64 getEth1DepositIndex() {
    throw new UnsupportedOperationException("eth1_deposit_index field was removed in Heze");
  }

  @Override
  default UInt64 getDepositRequestsStartIndex() {
    throw new UnsupportedOperationException(
        "deposit_requests_start_index field was removed in Heze");
  }

  @Override
  MutableBeaconStateHeze createWritableCopy();
}
