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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq;

import static tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields.ATTESTING_SETS;
import static tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields.BUILDER_PREREGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields.CORE_ENTRY_BALANCE;
import static tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields.VALIDATOR_PREREGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq.removedInPq;

import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.ssz.SszMutableVector;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.state.SyncCommittee;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;

public interface MutableBeaconStatePq extends MutableBeaconStateGloas, BeaconStatePq {
  static MutableBeaconStatePq required(final MutableBeaconState state) {
    return state
        .toMutableVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected a PQ state but got: " + state.getClass().getSimpleName()));
  }

  @Override
  BeaconStatePq commitChanges();

  @Override
  default Optional<MutableBeaconStatePq> toMutableVersionPq() {
    return Optional.of(this);
  }

  @Override
  default SszMutableList<ValidatorPreregistration> getValidatorPreregistrations() {
    final int index = getSchema().getFieldIndex(VALIDATOR_PREREGISTRATIONS);
    return getAnyByRef(index);
  }

  default void setValidatorPreregistrations(
      final SszList<ValidatorPreregistration> validatorPreregistrations) {
    final int index = getSchema().getFieldIndex(VALIDATOR_PREREGISTRATIONS);
    set(index, validatorPreregistrations);
  }

  @Override
  default SszMutableList<BuilderPreregistration> getBuilderPreregistrations() {
    final int index = getSchema().getFieldIndex(BUILDER_PREREGISTRATIONS);
    return getAnyByRef(index);
  }

  default void setBuilderPreregistrations(
      final SszList<BuilderPreregistration> builderPreregistrations) {
    final int index = getSchema().getFieldIndex(BUILDER_PREREGISTRATIONS);
    set(index, builderPreregistrations);
  }

  @Override
  default SszMutableVector<AttestingSet> getAttestingSets() {
    final int index = getSchema().getFieldIndex(ATTESTING_SETS);
    return getAnyByRef(index);
  }

  default void setAttestingSets(final SszVector<AttestingSet> attestingSets) {
    final int index = getSchema().getFieldIndex(ATTESTING_SETS);
    set(index, attestingSets);
  }

  default void setCoreEntryBalance(final UInt64 coreEntryBalance) {
    final int index = getSchema().getFieldIndex(CORE_ENTRY_BALANCE);
    set(index, SszUInt64.of(coreEntryBalance));
  }

  // Removed in PQ: the eth1 fields (EIP-8015)
  @Override
  default void setEth1Data(final Eth1Data eth1Data) {
    throw removedInPq("eth1_data");
  }

  @Override
  default SszMutableList<Eth1Data> getEth1DataVotes() {
    throw removedInPq("eth1_data_votes");
  }

  @Override
  default void setEth1DataVotes(final SszList<Eth1Data> eth1DataList) {
    throw removedInPq("eth1_data_votes");
  }

  @Override
  default void setEth1DepositIndex(final UInt64 eth1DepositIndex) {
    throw removedInPq("eth1_deposit_index");
  }

  @Override
  default void setDepositRequestsStartIndex(final UInt64 depositRequestsStartIndex) {
    throw removedInPq("deposit_requests_start_index");
  }

  // Removed in PQ: the sync committees (EIP-8530)
  @Override
  default void setCurrentSyncCommittee(final SyncCommittee currentSyncCommittee) {
    throw removedInPq("current_sync_committee");
  }

  @Override
  default void setNextSyncCommittee(final SyncCommittee nextSyncCommittee) {
    throw removedInPq("next_sync_committee");
  }
}
