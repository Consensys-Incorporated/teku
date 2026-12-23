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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.ACCEPT;
import static tech.pegasys.teku.statetransition.validation.ValidationResultCode.IGNORE;

import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.StateAndBlockSummary;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;

public class ElectraAttestationValidatorTest extends DenebAttestationValidatorTest {

  @Override
  public Spec createSpec(final Consumer<SpecConfigBuilder> configAdapter) {
    return TestSpecFactory.createMinimalElectra(configAdapter);
  }

  @Test
  public void shouldRejectAggregateForMultipleCommittees() {
    final Attestation attestation =
        attestationGenerator.validAttestation(storageSystem.getChainHead());

    final Attestation wrongAttestation =
        spec.getGenesisSchemaDefinitions()
            .getAttestationSchema()
            .create(
                attestation.getAggregationBits(),
                attestation.getData(),
                attestation.getAggregateSignature(),
                () -> attestation.getSchema().getCommitteeBitsSchema().orElseThrow().ofBits(1, 3));

    // Sanity check
    assertThat(wrongAttestation.getCommitteeBitsRequired().getBitCount()).isGreaterThan(1);

    assertThat(validate(wrongAttestation))
        .isEqualTo(
            InternalValidationResult.reject(
                "Rejecting attestation because committee bits count is not 1"));
  }

  @Test
  public void shouldRejectAggregateWithMoreAggregationBitsThanMaxCommitteeSizeBeforeDeferring() {
    final int maxValidatorsPerCommittee =
        spec.getGenesisSpecConfig().getMaxValidatorsPerCommittee();
    // Fits the SSZ limit of the type, which covers every committee of the slot
    assertThat(attestationSchema.getAggregationBitsSchema().getMaxLength())
        .isGreaterThan(maxValidatorsPerCommittee);

    final Attestation attestation =
        attestationForUnknownBlockAndTarget(maxValidatorsPerCommittee + 1);

    assertThat(validate(attestation))
        .isEqualTo(
            InternalValidationResult.reject(
                "Aggregation bits size %s is greater than MAX_VALIDATORS_PER_COMMITTEE",
                maxValidatorsPerCommittee + 1));
  }

  @Test
  public void shouldDeferAggregateWithMaxCommitteeSizeAggregationBitsForUnknownBlock() {
    final int maxValidatorsPerCommittee =
        spec.getGenesisSpecConfig().getMaxValidatorsPerCommittee();

    final Attestation attestation = attestationForUnknownBlockAndTarget(maxValidatorsPerCommittee);

    assertThat(validate(attestation)).isEqualTo(InternalValidationResult.SAVE_FOR_FUTURE);
  }

  private Attestation attestationForUnknownBlockAndTarget(final int aggregationBitsSize) {
    final StateAndBlockSummary unknownBlock = chainBuilder.generateBlockAtSlot(ONE).toUnsigned();
    chainUpdater.setCurrentSlot(ONE);
    final Attestation attestation = attestationGenerator.validAttestation(unknownBlock);
    final AttestationData data = attestation.getData();
    return attestationSchema.create(
        attestationSchema.getAggregationBitsSchema().ofBits(aggregationBitsSize, 0),
        new AttestationData(
            data.getSlot(),
            data.getIndex(),
            data.getBeaconBlockRoot(),
            data.getSource(),
            new Checkpoint(data.getTarget().getEpoch(), Bytes32.random())),
        attestation.getAggregateSignature(),
        attestation::getCommitteeBitsRequired);
  }

  @Test
  public void shouldRejectAggregateWithAttestationDataIndexNonZero() {
    final Attestation attestation =
        attestationGenerator.validAttestation(storageSystem.getChainHead());

    final AttestationData correctAttestationData = attestation.getData();

    final AttestationData nonZeroIndexData =
        new AttestationData(
            correctAttestationData.getSlot(),
            UInt64.ONE,
            correctAttestationData.getBeaconBlockRoot(),
            correctAttestationData.getSource(),
            correctAttestationData.getTarget());

    final Attestation wrongAttestation =
        spec.getGenesisSchemaDefinitions()
            .getAttestationSchema()
            .create(
                attestation.getAggregationBits(),
                nonZeroIndexData,
                attestation.getAggregateSignature(),
                attestation::getCommitteeBitsRequired);

    // Sanity check
    assertThat(wrongAttestation.getData().getIndex()).isNotEqualTo(UInt64.ZERO);

    assertThat(validate(wrongAttestation))
        .isEqualTo(
            InternalValidationResult.reject(
                "Attestation data index must be 0 for Electra, but was %s.",
                wrongAttestation.getData().getIndex()));
  }

  @Test
  public void shouldRejectSingleAttestationWithAttestationDataIndexNonZero() {
    final Attestation attestation =
        attestationGenerator.validAttestation(storageSystem.getChainHead());

    final AttestationData correctAttestationData = attestation.getData();

    final AttestationData nonZeroIndexData =
        new AttestationData(
            correctAttestationData.getSlot(),
            UInt64.ONE,
            correctAttestationData.getBeaconBlockRoot(),
            correctAttestationData.getSource(),
            correctAttestationData.getTarget());

    final Attestation wrongAttestation =
        spec.getGenesisSchemaDefinitions()
            .toVersionElectra()
            .orElseThrow()
            .getSingleAttestationSchema()
            .create(UInt64.ONE, UInt64.ONE, nonZeroIndexData, attestation.getAggregateSignature());

    // Sanity check
    assertThat(wrongAttestation.getData().getIndex()).isNotEqualTo(UInt64.ZERO);

    assertThat(validate(wrongAttestation))
        .isEqualTo(
            InternalValidationResult.reject(
                "Attestation data index must be 0 for Electra, but was %s.",
                wrongAttestation.getData().getIndex()));
  }

  @Test
  public void shouldIgnoreDuplicateSingleAttestationBeforeOtherGossipChecks() {
    final Attestation legacyAttestation =
        attestationGenerator.validAttestation(storageSystem.getChainHead());
    final BeaconState state = safeJoin(recentChainData.getBestState().orElseThrow());
    final UInt64 attesterIndex = spec.getAttestingIndices(state, legacyAttestation).get(0);

    final Attestation singleAttestation =
        spec.getGenesisSchemaDefinitions()
            .toVersionElectra()
            .orElseThrow()
            .getSingleAttestationSchema()
            .create(
                legacyAttestation.getFirstCommitteeIndex(),
                attesterIndex,
                legacyAttestation.getData(),
                legacyAttestation.getAggregateSignature());

    // First SingleAttestation from this validator/target epoch is accepted and recorded as seen.
    assertThat(validate(singleAttestation).code()).isEqualTo(ACCEPT);

    // A second SingleAttestation for the same validator/target epoch, but with a non-zero data
    // index that would otherwise REJECT, must still be IGNORE: for SingleAttestation the
    // duplicate check is the very first thing validated, ahead of every other check.
    final AttestationData nonZeroIndexData =
        new AttestationData(
            legacyAttestation.getData().getSlot(),
            UInt64.ONE,
            legacyAttestation.getData().getBeaconBlockRoot(),
            legacyAttestation.getData().getSource(),
            legacyAttestation.getData().getTarget());
    final Attestation duplicateWithInvalidDataIndex =
        spec.getGenesisSchemaDefinitions()
            .toVersionElectra()
            .orElseThrow()
            .getSingleAttestationSchema()
            .create(
                legacyAttestation.getFirstCommitteeIndex(),
                attesterIndex,
                nonZeroIndexData,
                legacyAttestation.getAggregateSignature());

    assertThat(validate(duplicateWithInvalidDataIndex).code()).isEqualTo(IGNORE);
  }
}
