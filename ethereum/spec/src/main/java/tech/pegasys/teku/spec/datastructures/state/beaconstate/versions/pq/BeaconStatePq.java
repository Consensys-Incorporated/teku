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

import com.google.common.base.MoreObjects;
import java.util.List;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBytes32Vector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.state.SyncCommittee;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;

/**
 * The PQ state. The eth1 fields, the sync committees and {@code deposit_requests_start_index} are
 * gone from it, so their accessors throw rather than read a field that is not there.
 */
public interface BeaconStatePq extends BeaconStateGloas {
  static BeaconStatePq required(final BeaconState state) {
    return state
        .toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected a PQ state but got: " + state.getClass().getSimpleName()));
  }

  static UnsupportedOperationException removedInPq(final String field) {
    return new UnsupportedOperationException("The PQ state has no " + field);
  }

  /** Every field of the state by name, since the inherited description reads removed fields. */
  static String describe(final BeaconStatePq state) {
    final MoreObjects.ToStringHelper stringBuilder = MoreObjects.toStringHelper(state);
    final List<String> fieldNames = state.getSchema().getFieldNames();
    for (int i = 0; i < fieldNames.size(); i++) {
      stringBuilder.add(fieldNames.get(i), state.get(i));
    }
    return stringBuilder.toString();
  }

  @Override
  MutableBeaconStatePq createWritableCopy();

  default <E1 extends Exception, E2 extends Exception, E3 extends Exception>
      BeaconStatePq updatedPq(final Mutator<MutableBeaconStatePq, E1, E2, E3> mutator)
          throws E1, E2, E3 {
    final MutableBeaconStatePq writableCopy = createWritableCopy();
    mutator.mutate(writableCopy);
    return writableCopy.commitChanges();
  }

  @Override
  default Optional<BeaconStatePq> toVersionPq() {
    return Optional.of(this);
  }

  default SszList<ValidatorPreregistration> getValidatorPreregistrations() {
    final int index = getSchema().getFieldIndex(VALIDATOR_PREREGISTRATIONS);
    return getAny(index);
  }

  default SszList<BuilderPreregistration> getBuilderPreregistrations() {
    final int index = getSchema().getFieldIndex(BUILDER_PREREGISTRATIONS);
    return getAny(index);
  }

  default SszVector<AttestingSet> getAttestingSets() {
    final int index = getSchema().getFieldIndex(ATTESTING_SETS);
    return getAny(index);
  }

  default UInt64 getCoreEntryBalance() {
    final int index = getSchema().getFieldIndex(CORE_ENTRY_BALANCE);
    return ((SszUInt64) getAny(index)).get();
  }

  // Removed in PQ: the eth1 fields (EIP-8015)
  @Override
  default Eth1Data getEth1Data() {
    throw removedInPq("eth1_data");
  }

  @Override
  default SszList<Eth1Data> getEth1DataVotes() {
    throw removedInPq("eth1_data_votes");
  }

  @Override
  default UInt64 getEth1DepositIndex() {
    throw removedInPq("eth1_deposit_index");
  }

  @Override
  default UInt64 getDepositRequestsStartIndex() {
    throw removedInPq("deposit_requests_start_index");
  }

  // Removed in PQ: the sync committees (EIP-8530)
  @Override
  default SyncCommittee getCurrentSyncCommittee() {
    throw removedInPq("current_sync_committee");
  }

  @Override
  default SyncCommittee getNextSyncCommittee() {
    throw removedInPq("next_sync_committee");
  }

  @Override
  default SszBytes32Vector createCurrentSyncCommitteeProof() {
    throw removedInPq("current_sync_committee");
  }

  @Override
  default SszBytes32Vector createNextSyncCommitteeProof() {
    throw removedInPq("next_sync_committee");
  }
}
