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
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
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
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * The spec's {@code test_block_attestations_stop_at_orbit_limit} and {@code
 * test_invalid_block_over_orbit_limit} (validator.md, group_single_attestations; beacon-chain.md,
 * process_operations): the single attestations of committee 0 of slot 1, the first three of
 * validators moved from the core to the orbit, which leaves the committees as they are.
 */
class OrbitAttestationLimitPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final int ORBIT_MEMBERS = 3;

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

  private static Spec spec(final int maxOrbitSignatures) {
    return TestSpecFactory.createMinimalPq(
        builder ->
            builder
                .xmssSignatureVerifier(XmssSignatureVerifier.NOOP)
                .pqBuilder(pq -> pq.maxOrbitAttestationSignaturesPerBlock(maxOrbitSignatures)));
  }

  /** The state at slot 1 with the first three members of committee 0 moved to the orbit. */
  private static BeaconState stateWithOrbit(final Spec spec) throws Exception {
    final BeaconState state =
        spec.processSlots(PqTestGenesis.createGenesisState(spec, VALIDATOR_COUNT), UInt64.ONE);
    final List<UInt64> orbit =
        spec.getBeaconCommittee(state, state.getSlot(), UInt64.ZERO)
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
    assertThat(spec.getBeaconCommittee(withOrbit, withOrbit.getSlot(), UInt64.ZERO).toIntArray())
        .containsExactly(spec.getBeaconCommittee(state, state.getSlot(), UInt64.ZERO).toIntArray());
    return withOrbit;
  }

  /** The fake single attestations of committee 0 for the head at slot 1, in committee order. */
  private static List<SingleAttestation> committeeSingles(
      final Spec spec, final BeaconState state) {
    final Bytes32 genesisRoot = spec.getBlockRootAtSlot(state, UInt64.ZERO);
    final AttestationData data =
        new AttestationData(
            state.getSlot(),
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

  /** process_operations of {@code body} in a block at the slot after {@code state}'s. */
  private static BeaconState processOperations(
      final Spec spec, final BeaconState state, final BeaconBlockBodyPq body) throws Exception {
    final BeaconState nextSlot = spec.processSlots(state, state.getSlot().plus(1));
    final Supplier<ValidatorExitContext> noExits =
        () -> {
          throw new UnsupportedOperationException("The block has no slashings");
        };
    return nextSlot.updated(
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
