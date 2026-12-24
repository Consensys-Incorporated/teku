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

package tech.pegasys.teku.spec.logic.versions.pq.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * A {@code SingleAttestation} is valid when its attester is in its committee and its leanXMSS
 * signature verifies (validate_beacon_attestation_gossip). A block includes it only if its data
 * also meets the conditions of attestation processing (is_valid_single_attestation_for_block).
 */
class AttestationUtilPqTest {
  private static final UInt64 SLOT = UInt64.ONE;
  private static final UInt64 COMMITTEE_INDEX = UInt64.ZERO;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final BeaconState state = PqTestGenesis.createGenesisState(spec, 64);
  private final AsyncBLSSignatureVerifier blsSignatureVerifier =
      mock(AsyncBLSSignatureVerifier.class);
  private final Bytes32 blockRoot = Bytes32.fromHexStringLenient("0xb10c");
  private final AttestationData data =
      new AttestationData(
          SLOT,
          COMMITTEE_INDEX,
          blockRoot,
          new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
          new Checkpoint(UInt64.ZERO, blockRoot));
  private final IntList committee = spec.getBeaconCommittee(state, SLOT, COMMITTEE_INDEX);

  @Test
  void aValidSingleAttestationBecomesTheAttestationOfItsOneAttester() {
    final int position = committee.size() - 1;
    final int attester = committee.getInt(position);
    final SingleAttestation singleAttestation = singleAttestation(attester, attester);
    final ValidatableAttestation attestation =
        ValidatableAttestation.fromNetwork(spec, singleAttestation, 0);

    assertThat(validate(attestation).isSuccessful()).isTrue();

    verifyNoInteractions(blsSignatureVerifier);
    assertThat(attestation.isValidIndexedAttestation()).isTrue();
    assertThat(attestation.getIndexedAttestation().orElseThrow().attestingIndices())
        .containsExactly(UInt64.valueOf(attester));
    final Attestation aggregated = attestation.getAttestation();
    assertThat(aggregated.isSingleAttestation()).isFalse();
    assertThat(aggregated.getData()).isEqualTo(data);
    assertThat(aggregated.getAggregationBits().size()).isEqualTo(committee.size());
    assertThat(aggregated.getAggregationBits().streamAllSetBits().boxed().toList())
        .containsExactly(position);
    assertThat(aggregated.getCommitteeBitsRequired().streamAllSetBits().boxed().toList())
        .containsExactly(0);
    assertThat(aggregated.getXmssSignatures())
        .containsExactly(singleAttestation.getXmssSignature());
  }

  @Test
  void anAttesterOutsideTheCommitteeIsInvalid() {
    final int outsider =
        IntStream.range(0, 64)
            .filter(index -> !committee.contains(index))
            .findFirst()
            .orElseThrow();
    final ValidatableAttestation attestation =
        ValidatableAttestation.fromNetwork(spec, singleAttestation(outsider, outsider), 0);

    final AttestationProcessingResult result = validate(attestation);

    assertThat(result.isSuccessful()).isFalse();
    assertThat(result.getInvalidReason()).contains("is not a member of committee");
    assertThat(attestation.isValidIndexedAttestation()).isFalse();
  }

  @Test
  void aSignatureOfAnotherKeyIsInvalid() {
    final int attester = committee.getInt(0);
    final ValidatableAttestation attestation =
        ValidatableAttestation.fromNetwork(spec, singleAttestation(attester, attester + 1), 0);

    final AttestationProcessingResult result = validate(attestation);

    assertThat(result.isSuccessful()).isFalse();
    assertThat(attestation.getAttestation().isSingleAttestation()).isTrue();
  }

  @Test
  void convertsASingleAttestationForItsCommittee() {
    final int attester = committee.getInt(0);
    final SingleAttestation singleAttestation = singleAttestation(attester, attester);

    final Attestation aggregated =
        spec.atSlot(SLOT)
            .getAttestationUtil()
            .convertSingleAttestationToAggregated(state, singleAttestation);

    assertThat(aggregated.getAggregationBits().streamAllSetBits().boxed().toList())
        .containsExactly(0);
    assertThat(aggregated.getXmssSignatures())
        .isEqualTo(List.of(singleAttestation.getXmssSignature()));
  }

  @Test
  void aBlockIncludesASingleAttestationThatAttestationProcessingAccepts() throws Exception {
    final BeaconState blockState = spec.processSlots(state, UInt64.valueOf(2));

    assertThat(isValidForBlock(blockState, data)).isTrue();
  }

  @Test
  void aBlockDoesNotIncludeASingleAttestationOfItsOwnSlot() throws Exception {
    final BeaconState blockState = spec.processSlots(state, SLOT);

    assertThat(isValidForBlock(blockState, data)).isFalse();
  }

  @Test
  void aBlockDoesNotIncludeASingleAttestationWithAnotherSource() throws Exception {
    final BeaconState blockState = spec.processSlots(state, UInt64.valueOf(2));
    final AttestationData otherSource =
        new AttestationData(
            SLOT,
            COMMITTEE_INDEX,
            blockRoot,
            new Checkpoint(UInt64.ZERO, blockRoot),
            new Checkpoint(UInt64.ZERO, blockRoot));

    assertThat(isValidForBlock(blockState, otherSource)).isFalse();
  }

  @Test
  void aBlockDoesNotIncludeASingleAttestationWhoseTargetIsNotTheEpochOfItsSlot() throws Exception {
    final BeaconState blockState = spec.processSlots(state, UInt64.valueOf(2));
    final AttestationData nextEpochTarget =
        new AttestationData(
            SLOT,
            COMMITTEE_INDEX,
            blockRoot,
            new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
            new Checkpoint(UInt64.ONE, blockRoot));

    assertThat(isValidForBlock(blockState, nextEpochTarget)).isFalse();
  }

  @Test
  void aBlockDoesNotIncludeASingleAttestationOlderThanThePreviousEpoch() throws Exception {
    final BeaconState blockState =
        spec.processSlots(state, spec.computeStartSlotAtEpoch(UInt64.valueOf(2)));

    assertThat(isValidForBlock(blockState, data)).isFalse();
  }

  @Test
  void aBlockDoesNotIncludeASingleAttestationWithAnIndexOfTwo() throws Exception {
    final BeaconState blockState = spec.processSlots(state, UInt64.valueOf(2));

    assertThat(isValidForBlock(blockState, withIndex(data, UInt64.valueOf(2)))).isFalse();
  }

  @Test
  void aSameSlotSingleAttestationMustHaveIndexZero() throws Exception {
    final BeaconState blockState = spec.processSlots(state, UInt64.valueOf(2));
    // Every attestation of slot 0 is for the block of its slot
    final AttestationData sameSlot =
        new AttestationData(
            UInt64.ZERO,
            COMMITTEE_INDEX,
            blockRoot,
            new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
            new Checkpoint(UInt64.ZERO, blockRoot));

    assertThat(isValidForBlock(blockState, sameSlot)).isTrue();
    assertThat(isValidForBlock(blockState, withIndex(sameSlot, UInt64.ONE))).isFalse();
    // Index 1 is allowed for an attestation that is not for the block of its slot
    assertThat(isValidForBlock(blockState, withIndex(data, UInt64.ONE))).isTrue();
  }

  private boolean isValidForBlock(final BeaconState blockState, final AttestationData data) {
    // Committees of epoch 0, from the genesis state
    final int attester = spec.getBeaconCommittee(state, data.getSlot(), COMMITTEE_INDEX).getInt(0);
    return AttestationUtilPq.required(spec.atSlot(blockState.getSlot()).getAttestationUtil())
        .isValidSingleAttestationForBlock(
            blockState, singleAttestation(data, attester, blockState));
  }

  private static AttestationData withIndex(final AttestationData data, final UInt64 index) {
    return new AttestationData(
        data.getSlot(), index, data.getBeaconBlockRoot(), data.getSource(), data.getTarget());
  }

  private AttestationProcessingResult validate(final ValidatableAttestation attestation) {
    return safeJoin(
        spec.atSlot(SLOT)
            .getAttestationUtil()
            .isValidIndexedAttestationAsync(
                state.getFork(), state, attestation, blsSignatureVerifier));
  }

  private SingleAttestation singleAttestation(final int attester, final int signer) {
    final Bytes signingRoot =
        new SigningRootUtil(spec).signingRootForSignAttestationData(data, state.getForkInfo());
    final XmssSignature signature = PqTestKeys.sign(signer, signingRoot);
    return SchemaDefinitionsElectra.required(spec.atSlot(SLOT).getSchemaDefinitions())
        .getSingleAttestationSchema()
        .create(COMMITTEE_INDEX, UInt64.valueOf(attester), data, signature);
  }

  private SingleAttestation singleAttestation(
      final AttestationData data, final int attester, final BeaconState signingState) {
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignAttestationData(data, signingState.getForkInfo());
    return SchemaDefinitionsElectra.required(spec.atSlot(SLOT).getSchemaDefinitions())
        .getSingleAttestationSchema()
        .create(
            COMMITTEE_INDEX,
            UInt64.valueOf(attester),
            data,
            PqTestKeys.sign(attester, signingRoot));
  }
}
