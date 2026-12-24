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

package tech.pegasys.teku.spec.logic.versions.pq.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodySchemaPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.altair.BeaconStateAltair;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetsSchema;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators.ValidatorExitContext;
import tech.pegasys.teku.spec.logic.common.statetransition.blockvalidator.BlockValidationResult;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq.BlockAttestations;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq.SingleAttestationGrouping;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * The spec's {@code test_block_attestations_stop_at_orbit_limit} and {@code
 * test_invalid_block_over_orbit_limit} (validator.md, group_single_attestations; beacon-chain.md,
 * process_operations): the single attestations of committee 0 of slot 1, the first three of
 * validators moved from the core to the orbit, which leaves the committees as they are, packed in a
 * block of slot 2. Also the counts and the attestation signature phase the Orbit telemetry events
 * observe.
 */
class OrbitAttestationLimitPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final int ORBIT_MEMBERS = 3;
  private static final UInt64 ATTESTATION_SLOT = UInt64.ONE;

  /**
   * Once the block holds {@code MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK} signatures of the
   * orbit, a further single attestation of the orbit is skipped, and those of the core that follow
   * still fit. The attestation is valid in a block.
   */
  @Test
  void packingStopsAtTheOrbitLimit() throws Exception {
    final Spec spec = spec(2);
    final BeaconState state = stateWithOrbit(spec);
    final List<SingleAttestation> committee = committeeSingles(spec, state);

    final List<Attestation> attestations =
        attestationUtil(spec).computeBlockAttestations(state, committee, List.of());

    assertThat(attestations).hasSize(1);
    final List<Boolean> bits =
        IntStream.range(0, attestations.get(0).getAggregationBits().size())
            .mapToObj(attestations.get(0).getAggregationBits()::getBit)
            .toList();
    assertThat(bits.subList(0, ORBIT_MEMBERS)).containsExactly(true, true, false);
    assertThat(bits.subList(ORBIT_MEMBERS, bits.size())).doesNotContain(false);
    final BeaconBlockBodyPq body = body(spec, attestations);
    assertThat(blockProcessor(spec).getOrbitAttestationSignatureCount(state, body)).isEqualTo(2);

    final BeaconStateAltair postState =
        BeaconStateAltair.required(processOperations(spec, state, body));
    for (int position = 0; position < committee.size(); position++) {
      final int attester = committee.get(position).getValidatorIndexRequired().intValue();
      final int flags = postState.getCurrentEpochParticipation().get(attester).get();
      if (position == 2) {
        assertThat(flags).isZero();
      } else {
        assertThat(flags).isNotZero();
      }
    }
  }

  /**
   * A block whose attestations carry one more signature of the orbit than {@code
   * MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK} is invalid, though it is within {@code
   * MAX_ATTESTATION_SIGNATURES_PER_BLOCK}.
   */
  @Test
  void blockOverTheOrbitLimitIsInvalid() throws Exception {
    final Spec unlimited = spec(16);
    final BeaconState state = stateWithOrbit(unlimited);
    final List<Attestation> attestations =
        attestationUtil(unlimited)
            .computeBlockAttestations(state, committeeSingles(unlimited, state), List.of());
    final BeaconBlockBodyPq body = body(unlimited, attestations);
    assertThat(blockProcessor(unlimited).getOrbitAttestationSignatureCount(state, body))
        .isEqualTo(ORBIT_MEMBERS);
    processOperations(unlimited, state, body);

    final Spec limited = spec(2);
    assertThatThrownBy(() -> processOperations(limited, state, body))
        .isInstanceOf(BlockProcessingException.class)
        .hasMessageContaining("too many orbit attestation signatures");
  }

  /**
   * The counts the Orbit telemetry events report: every valid single attestation is eligible,
   * including the orbit one the orbit limit leaves out, and the selected signatures are split by
   * role.
   */
  @Test
  void countsEligibleAndSelectedSignaturesByRole() throws Exception {
    final Spec spec = spec(2);
    final BeaconState state = stateWithOrbit(spec);
    final List<SingleAttestation> committee = committeeSingles(spec, state);

    final BlockAttestations packed =
        attestationUtil(spec).computeBlockAttestationsCounted(state, committee, List.of());

    final SingleAttestationGrouping grouping = packed.grouping();
    assertThat(grouping.eligibleOrbit()).isEqualTo(ORBIT_MEMBERS);
    assertThat(grouping.eligibleCore()).isEqualTo(committee.size() - ORBIT_MEMBERS);
    assertThat(grouping.selectedOrbit()).isEqualTo(2);
    assertThat(grouping.selectedCore()).isEqualTo(committee.size() - ORBIT_MEMBERS);
    assertThat(grouping.examinedAll()).isTrue();
    assertThat(packed.attesterSlashingSignatures()).isZero();
    assertThat(packed.signatureBudget())
        .isEqualTo(
            spec.getGenesisSpecConfig()
                .toVersionPq()
                .orElseThrow()
                .getMaxAttestationSignaturesPerBlock());
    assertThat(packed.attestations())
        .isEqualTo(attestationUtil(spec).computeBlockAttestations(state, committee, List.of()));
  }

  /** Single attestations after the signature budget is spent are not examined. */
  @Test
  void stopsExaminingAtTheSignatureBudget() throws Exception {
    final Spec spec =
        TestSpecFactory.createMinimalPq(
            builder ->
                builder
                    .xmssSignatureVerifier(XmssSignatureVerifier.NOOP)
                    .pqBuilder(pq -> pq.maxAttestationSignaturesPerBlock(2)));
    final BeaconState state = stateWithOrbit(spec);

    final SingleAttestationGrouping grouping =
        attestationUtil(spec)
            .computeBlockAttestationsCounted(state, committeeSingles(spec, state), List.of())
            .grouping();

    // the first two of the committee are of the orbit
    assertThat(grouping.eligibleOrbit()).isEqualTo(2);
    assertThat(grouping.eligibleCore()).isZero();
    assertThat(grouping.selectedOrbit()).isEqualTo(2);
    assertThat(grouping.selectedCore()).isZero();
    assertThat(grouping.examinedAll()).isFalse();
  }

  /** An observer is told about the phase and each position whose verification begins. */
  @Test
  void observesTheAttestationSignaturePhase() throws Exception {
    final Spec spec = spec(16);
    final BeaconState state = stateWithOrbit(spec);
    final List<Attestation> attestations =
        attestationUtil(spec)
            .computeBlockAttestations(state, committeeSingles(spec, state), List.of());
    final RecordingObserver observer = new RecordingObserver();

    final BlockValidationResult result =
        AttestationSignaturePhase.observe(
            observer, () -> verifyAttestationSignatures(spec, state, attestations));

    final int signatures = attestations.get(0).getXmssSignatures().size();
    assertThat(result.isValid()).isTrue();
    assertThat(observer.calls)
        .containsExactly("started", "verify x" + signatures, "valid " + signatures);
    // no observer, no calls
    assertThat(verifyAttestationSignatures(spec, state, attestations).isValid()).isTrue();
    assertThat(observer.calls).hasSize(3);
  }

  /** An invalid signature ends the phase with the positions verified so far. */
  @Test
  void observesAnInvalidAttestationSignature() throws Exception {
    final AtomicReference<XmssSignature> invalid = new AtomicReference<>();
    final Spec spec =
        TestSpecFactory.createMinimalPq(
            builder ->
                builder.xmssSignatureVerifier(
                    (publicKey, message, signature) -> !signature.equals(invalid.get())));
    final BeaconState state = stateWithOrbit(spec);
    final List<SingleAttestation> committee = committeeSingles(spec, state);
    final List<Attestation> attestations =
        attestationUtil(spec).computeBlockAttestations(state, committee, List.of());
    // after packing, which checks each single attestation's signature
    invalid.set(committee.get(2).getXmssSignature());
    final List<XmssSignature> signatures = attestations.get(0).getXmssSignatures();
    final RecordingObserver observer = new RecordingObserver();

    final BlockValidationResult result =
        AttestationSignaturePhase.observe(
            observer, () -> verifyAttestationSignatures(spec, state, attestations));

    assertThat(result.isValid()).isFalse();
    assertThat(observer.calls)
        .containsExactly(
            "started", "verify x" + (signatures.indexOf(invalid.get()) + 1), "invalid");
  }

  private static BlockValidationResult verifyAttestationSignatures(
      final Spec spec, final BeaconState state, final List<Attestation> attestations) {
    final SszList<Attestation> body =
        spec.getGenesisSchemaDefinitions()
            .getBeaconBlockBodySchema()
            .getAttestationsSchema()
            .createFromElements(attestations);
    return blockProcessor(spec)
        .verifyAttestationSignatures(
            state,
            body,
            BLSSignatureVerifier.SIMPLE,
            attestation -> attestationUtil(spec).getIndexedAttestation(state, attestation));
  }

  /** The observer calls, with consecutive verifications run together. */
  private static class RecordingObserver implements AttestationSignaturePhase.Observer {
    private final List<String> calls = new ArrayList<>();
    private int verifications;

    @Override
    public void phaseStarted() {
      calls.add("started");
    }

    @Override
    public void verificationStarted() {
      verifications++;
    }

    @Override
    public void phaseFinished(final boolean valid, final OptionalLong inputSignatures) {
      calls.add("verify x" + verifications);
      calls.add(
          valid
              ? "valid " + inputSignatures.orElseThrow()
              : "invalid" + inputSignatures(inputSignatures));
    }

    private static String inputSignatures(final OptionalLong inputSignatures) {
      return inputSignatures.isPresent() ? " " + inputSignatures.getAsLong() : "";
    }

    @Override
    public void phaseFailed(final RuntimeException error) {
      calls.add("failed");
    }
  }

  private static Spec spec(final int maxOrbitSignatures) {
    return TestSpecFactory.createMinimalPq(
        builder ->
            builder
                .xmssSignatureVerifier(XmssSignatureVerifier.NOOP)
                .pqBuilder(pq -> pq.maxOrbitAttestationSignaturesPerBlock(maxOrbitSignatures)));
  }

  /**
   * The state of the block, at the slot after {@link #ATTESTATION_SLOT}, with the first three
   * members of committee 0 of that slot moved to the orbit.
   */
  private static BeaconState stateWithOrbit(final Spec spec) throws Exception {
    final BeaconState state =
        spec.processSlots(
            PqTestGenesis.createGenesisState(spec, VALIDATOR_COUNT), ATTESTATION_SLOT.plus(1));
    final List<UInt64> orbit =
        spec.getBeaconCommittee(state, ATTESTATION_SLOT, UInt64.ZERO)
            .intStream()
            .limit(ORBIT_MEMBERS)
            .sorted()
            .mapToObj(UInt64::valueOf)
            .toList();
    final UInt64 epoch = spec.getCurrentEpoch(state);
    final BeaconState withOrbit =
        state.updated(
            mutable -> {
              final AttestingSetsSchema schema =
                  BeaconStateSchemaPq.required(mutable.getBeaconStateSchema())
                      .getAttestingSetsSchema();
              final int position = epoch.mod(schema.getLength()).intValue();
              final AttestingSet attestingSet =
                  MutableBeaconStatePq.required(mutable).getAttestingSets().get(position);
              MutableBeaconStatePq.required(mutable)
                  .getAttestingSets()
                  .set(
                      position,
                      schema
                          .getAttestingSetSchema()
                          .create(
                              epoch,
                              attestingSet.getCore().asListUnboxed().stream()
                                  .filter(index -> !orbit.contains(index))
                                  .toList(),
                              orbit,
                              UInt64.valueOf(7)));
            });
    assertThat(spec.getBeaconCommittee(withOrbit, ATTESTATION_SLOT, UInt64.ZERO).toIntArray())
        .containsExactly(
            spec.getBeaconCommittee(state, ATTESTATION_SLOT, UInt64.ZERO).toIntArray());
    return withOrbit;
  }

  /** The fake single attestations of committee 0 for the head at slot 1, in committee order. */
  private static List<SingleAttestation> committeeSingles(
      final Spec spec, final BeaconState state) {
    final Bytes32 genesisRoot = spec.getBlockRootAtSlot(state, UInt64.ZERO);
    final AttestationData data =
        new AttestationData(
            ATTESTATION_SLOT,
            UInt64.ZERO,
            genesisRoot,
            state.getCurrentJustifiedCheckpoint(),
            new Checkpoint(spec.getCurrentEpoch(state), genesisRoot));
    final List<SingleAttestation> singles =
        spec.getBeaconCommittee(state, data.getSlot(), UInt64.ZERO)
            .intStream()
            .mapToObj(
                index ->
                    SchemaDefinitionsElectra.required(spec.getGenesisSchemaDefinitions())
                        .getSingleAttestationSchema()
                        .create(UInt64.ZERO, UInt64.valueOf(index), data, fakeSignature(index + 1)))
            .toList();
    assertThat(singles).hasSizeGreaterThan(ORBIT_MEMBERS);
    return singles;
  }

  /** A signature distinct for each {@code tag}, for a spec where every signature verifies. */
  private static XmssSignature fakeSignature(final int tag) {
    final Bytes tagBytes = Bytes.ofUnsignedInt(tag, ByteOrder.LITTLE_ENDIAN);
    final byte[] bytes = new byte[XmssConstants.SIGNATURE_SIZE];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = tagBytes.get(i % tagBytes.size());
    }
    return XmssSignature.fromBytes(Bytes.wrap(bytes));
  }

  private static BeaconBlockBodyPq body(final Spec spec, final List<Attestation> attestations) {
    final BeaconBlockBodySchemaPq bodySchema =
        (BeaconBlockBodySchemaPq) spec.getGenesisSchemaDefinitions().getBeaconBlockBodySchema();
    final BeaconBlockBodyPq body = mock(BeaconBlockBodyPq.class);
    when(body.toVersionPq()).thenReturn(Optional.of(body));
    when(body.getAttestations())
        .thenReturn(bodySchema.getAttestationsSchema().createFromElements(attestations));
    when(body.getAttesterSlashings())
        .thenReturn(bodySchema.getAttesterSlashingsSchema().getDefault());
    when(body.getProposerSlashings())
        .thenReturn(bodySchema.getProposerSlashingsSchema().getDefault());
    return body;
  }

  /** process_operations of {@code body} in a block at {@code state}'s slot. */
  private static BeaconState processOperations(
      final Spec spec, final BeaconState state, final BeaconBlockBodyPq body) throws Exception {
    final Supplier<ValidatorExitContext> noExits =
        () -> {
          throw new UnsupportedOperationException("The block has no slashings");
        };
    return state.updated(
        mutable ->
            blockProcessor(spec)
                .processOperationsNoValidation(
                    mutable, body, IndexedAttestationCache.NOOP, noExits, UInt64.ZERO));
  }

  private static BlockProcessorPq blockProcessor(final Spec spec) {
    return (BlockProcessorPq) spec.getGenesisSpec().getBlockProcessor();
  }

  private static AttestationUtilPq attestationUtil(final Spec spec) {
    return AttestationUtilPq.required(spec.getGenesisSpec().getAttestationUtil());
  }
}
