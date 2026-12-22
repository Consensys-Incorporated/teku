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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.xmss.XmssPublicKey;

class BeaconStateSchemaPqTest {

  private static final XmssPublicKey KEY = XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x11, 40));
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x22, 40);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final BeaconStateSchemaPq schema =
      BeaconStateSchemaPq.create(
          config, spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry());

  /** The spec's slots, gaps left out: 8-10, 22-23, 28 and 46-47. */
  private static final Map<Integer, String> SLOTS = new LinkedHashMap<>();

  static {
    final List<String> names =
        List.of(
            "genesis_time",
            "genesis_validators_root",
            "slot",
            "fork",
            "latest_block_header",
            "block_roots",
            "state_roots",
            "historical_roots",
            "validators",
            "balances",
            "randao_mixes",
            "slashings",
            "previous_epoch_participation",
            "current_epoch_participation",
            "justification_bits",
            "previous_justified_checkpoint",
            "current_justified_checkpoint",
            "finalized_checkpoint",
            "inactivity_scores",
            "latest_block_hash",
            "next_withdrawal_index",
            "next_withdrawal_validator_index",
            "historical_summaries",
            "deposit_balance_to_consume",
            "exit_balance_to_consume",
            "earliest_exit_epoch",
            "consolidation_balance_to_consume",
            "earliest_consolidation_epoch",
            "pending_deposits",
            "pending_partial_withdrawals",
            "pending_consolidations",
            "proposer_lookahead",
            "builders",
            "next_withdrawal_builder_index",
            "execution_payload_availability",
            "builder_pending_payments",
            "builder_pending_withdrawals",
            "latest_execution_payload_bid",
            "payload_expected_withdrawals",
            "ptc_window",
            "validator_preregistrations",
            "builder_preregistrations",
            "attesting_sets",
            "core_entry_balance");
    final List<Integer> gaps = List.of(8, 9, 10, 22, 23, 28, 46, 47);
    int slot = 0;
    for (final String name : names) {
      while (gaps.contains(slot)) {
        slot++;
      }
      SLOTS.put(slot++, name);
    }
  }

  @Test
  void putsEveryFieldInItsSpecSlot() {
    assertThat(SLOTS).hasSize(44).containsEntry(51, "core_entry_balance");
    assertThat(schema.getFieldNames()).containsExactlyElementsOf(SLOTS.values());
    SLOTS.forEach(
        (slot, name) ->
            assertThat(schema.getTreePosition(schema.getFieldIndex(name))).isEqualTo(slot));

    final boolean[] activeFields = schema.getActiveFields();
    assertThat(activeFields).hasSize(BeaconStateSchemaPq.WIDTH);
    for (int slot = 0; slot < activeFields.length; slot++) {
      assertThat(activeFields[slot]).isEqualTo(SLOTS.containsKey(slot));
    }
  }

  @Test
  void holdsTheXmssKeyedRegistriesAndThePqPtcWindow() {
    assertThat(schema.getValidatorsSchema().getElementSchema()).isEqualTo(ValidatorPq.SSZ_SCHEMA);
    assertThat(schema.getBuildersSchema().getElementSchema()).isEqualTo(BuilderPq.SSZ_SCHEMA);
    assertThat(schema.getPtcWindowSchema().getPayloadTimelinessCommitteeSchema().getLength())
        .isEqualTo(config.getPtcSizeIzar());
    assertThat(schema.getAttestingSetsSchema().getLength())
        .isEqualTo(config.getAttestingSetEpochs());
    // the Gloas helpers reach the same schemas
    assertThat(BeaconStateSchemaGloas.required(schema).getBuildersSchema())
        .isSameAs(schema.getBuildersSchema());
  }

  @Test
  void roundTripsAPopulatedState() {
    final AttestingSet attestingSet =
        schema
            .getAttestingSetsSchema()
            .getAttestingSetSchema()
            .create(
                UInt64.valueOf(1),
                List.of(UInt64.ZERO),
                List.of(UInt64.valueOf(1)),
                UInt64.valueOf(2));
    final BeaconStatePq state =
        schema
            .createEmpty()
            .updatedPq(
                mutable -> {
                  mutable.setSlot(UInt64.valueOf(9));
                  mutable
                      .getValidators()
                      .append(
                          new ValidatorPq(
                              0,
                              KEY,
                              VRF_ROOT,
                              Eth1Address.ZERO,
                              UInt64.valueOf(32_000_000_000L),
                              UInt64.valueOf(32_000_000_000L),
                              false,
                              UInt64.ZERO,
                              UInt64.ZERO,
                              UInt64.MAX_VALUE,
                              UInt64.MAX_VALUE));
                  mutable
                      .getValidatorPreregistrations()
                      .append(
                          new ValidatorPreregistration(
                              KEY, Bytes32.ZERO, VRF_ROOT, UInt64.valueOf(5)));
                  mutable
                      .getBuilderPreregistrations()
                      .append(new BuilderPreregistration(KEY, Bytes32.ZERO, UInt64.valueOf(6)));
                  mutable.getAttestingSets().set(1, attestingSet);
                  mutable.setCoreEntryBalance(UInt64.valueOf(1234));
                });

    assertThat(state.getSlot()).isEqualTo(UInt64.valueOf(9));
    assertThat(state.getValidators().get(0).getXmssPublicKey()).isEqualTo(KEY);
    assertThat(state.getValidatorPreregistrations().get(0).getExpiryEpoch())
        .isEqualTo(UInt64.valueOf(5));
    assertThat(state.getBuilderPreregistrations().get(0).getExpiryEpoch())
        .isEqualTo(UInt64.valueOf(6));
    assertThat(state.getAttestingSets().get(1)).isEqualTo(attestingSet);
    assertThat(state.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(1234));

    final BeaconStatePq decoded = (BeaconStatePq) schema.sszDeserialize(state.sszSerialize());
    assertThat(decoded).isEqualTo(state);
    assertThat(decoded.hashTreeRoot()).isEqualTo(state.hashTreeRoot());
    assertThat(schema.createFromBackingNode(state.getBackingNode())).isEqualTo(state);
    assertThat(state.toString()).contains("core_entry_balance=1234");
    assertThat(state.toString()).doesNotContain("eth1_data");
  }

  @Test
  void removedFieldsThrow() {
    final BeaconStatePq state = schema.createEmpty();
    final MutableBeaconStatePq mutable = state.createWritableCopy();

    assertThatThrownBy(state::getEth1Data).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::getEth1DataVotes).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::getEth1DepositIndex)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::getDepositRequestsStartIndex)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::getCurrentSyncCommittee)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::getNextSyncCommittee)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(mutable::getEth1DataVotes).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setEth1DepositIndex(UInt64.ZERO))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setDepositRequestsStartIndex(UInt64.ZERO))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setEth1Data(new Eth1Data()))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setEth1DataVotes(null))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setCurrentSyncCommittee(null))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> mutable.setNextSyncCommittee(null))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::createCurrentSyncCommitteeProof)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(state::createNextSyncCommitteeProof)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(mutable.toString()).contains("attesting_sets");
  }

  @Test
  void settersReplaceEachPqField() {
    final ValidatorPreregistration validatorPreregistration =
        new ValidatorPreregistration(KEY, Bytes32.ZERO, VRF_ROOT, UInt64.valueOf(5));
    final BuilderPreregistration builderPreregistration =
        new BuilderPreregistration(KEY, Bytes32.ZERO, UInt64.valueOf(6));
    final SszVector<AttestingSet> attestingSets =
        schema
            .getAttestingSetsSchema()
            .createFromElements(
                Collections.nCopies(
                    config.getAttestingSetEpochs(),
                    schema
                        .getAttestingSetsSchema()
                        .getAttestingSetSchema()
                        .create(UInt64.valueOf(3), List.of(), List.of(), UInt64.ONE)));

    final BeaconStatePq state =
        schema
            .createEmpty()
            .updatedPq(
                mutable -> {
                  mutable.setValidatorPreregistrations(
                      schema.getValidatorPreregistrationsSchema().of(validatorPreregistration));
                  mutable.setBuilderPreregistrations(
                      schema.getBuilderPreregistrationsSchema().of(builderPreregistration));
                  mutable.setAttestingSets(attestingSets);
                  mutable.setCoreEntryBalance(UInt64.valueOf(77));
                });

    assertThat(state.getValidatorPreregistrations().asList())
        .containsExactly(validatorPreregistration);
    assertThat(state.getBuilderPreregistrations().asList()).containsExactly(builderPreregistration);
    assertThat(state.getAttestingSets()).isEqualTo(attestingSets);
    assertThat(state.getCoreEntryBalance()).isEqualTo(UInt64.valueOf(77));
  }

  @Test
  void convertsBetweenVersions() {
    final BeaconStatePq state = schema.createEmpty();

    assertThat(state.toVersionPq()).contains(state);
    assertThat(state.toVersionGloas()).contains(state);
    assertThat(BeaconStatePq.required(state)).isSameAs(state);
    assertThat(state.createWritableCopy().toMutableVersionPq()).isPresent();
    assertThat(BeaconStateSchemaPq.required(schema)).isSameAs(schema);
  }
}
