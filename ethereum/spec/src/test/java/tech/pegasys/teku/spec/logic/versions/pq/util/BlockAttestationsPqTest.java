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

import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.altair.BeaconStateAltair;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * The spec's {@code test_block_attestations} (validator.md, compute_block_attestations) on a
 * minimal genesis of 64 validators: two committees of four in each slot.
 */
class BlockAttestationsPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final UInt64 COMMITTEE_0 = UInt64.ZERO;
  private static final UInt64 COMMITTEE_1 = UInt64.ONE;

  /**
   * Single attestations received out of order, from two committees, with two votes that differ only
   * in their index and a later repeat with another signature, make one attestation per data, in the
   * order each data was first seen, whose bits follow committee order and whose signatures are the
   * first of each attester, in the order of the indices. The attestations are valid in a block,
   * which credits every attester.
   */
  @Test
  void fromSingleAttestations() {
    final Spec spec = specWithoutXmss(__ -> {});
    final BeaconState state = stateAtSlot(spec, 1);
    final UInt64 slot = state.getSlot();
    assertThat(spec.getCommitteeCountPerSlot(state, UInt64.ZERO)).isEqualTo(UInt64.valueOf(2));
    final AttestationData head = attestationData(spec, state, slot, UInt64.ZERO);
    final AttestationData otherIndex = attestationData(spec, state, slot, UInt64.ONE);
    final List<SingleAttestation> committee0 = fakeSingles(spec, state, head, COMMITTEE_0, 0);
    final List<SingleAttestation> committee1 = fakeSingles(spec, state, head, COMMITTEE_1, 0);
    final List<SingleAttestation> other =
        fakeSingles(spec, state, otherIndex, COMMITTEE_1, 1000).subList(0, 1);
    final SingleAttestation repeat = withSignature(spec, committee1.get(1), fakeSignature(2000));
    final List<SingleAttestation> singles =
        concat(
            committee1.subList(1, committee1.size()), other, reversed(committee0), List.of(repeat));

    final List<Attestation> attestations =
        attestationUtil(spec).computeBlockAttestations(state, singles, List.of());

    assertThat(attestations).extracting(Attestation::getData).containsExactly(head, otherIndex);
    final Attestation first = attestations.get(0);
    final Attestation second = attestations.get(1);
    assertThat(first.getCommitteeIndicesRequired()).containsExactly(COMMITTEE_0, COMMITTEE_1);
    assertThat(bits(first.getAggregationBits()))
        .isEqualTo(
            concat(
                Collections.nCopies(committee0.size(), true),
                List.of(false),
                Collections.nCopies(committee1.size() - 1, true)));
    assertThat(first.getXmssSignatures())
        .isEqualTo(orderedSignatures(concat(committee0, committee1.subList(1, committee1.size()))));
    assertThat(second.getCommitteeIndicesRequired()).containsExactly(COMMITTEE_1);
    assertThat(bits(second.getAggregationBits()))
        .isEqualTo(concat(List.of(true), Collections.nCopies(committee1.size() - 1, false)));
    assertThat(second.getXmssSignatures()).isEqualTo(orderedSignatures(other));

    final BeaconState postState = includeInNextSlot(spec, state, attestations);
    for (final SingleAttestation single :
        concat(committee0, committee1.subList(1, committee1.size()), other)) {
      assertThat(currentParticipation(postState, single)).isNotZero();
    }
  }

  /**
   * Single attestations beyond the signature limit are left out, as are those whose data would need
   * an attestation beyond the attestation limit, while later ones with data already included still
   * fit. A repeat takes no room, reaching the signature limit leaves no empty attestation, and no
   * single attestations make no attestations.
   */
  @Test
  void stopAtLimits() {
    final Spec threeSignaturesOneAttestation = specWithoutXmss(limits(3, 1));
    final BeaconState state = stateAtSlot(threeSignaturesOneAttestation, 1);
    final UInt64 slot = state.getSlot();
    final AttestationData head =
        attestationData(threeSignaturesOneAttestation, state, slot, UInt64.ZERO);
    final AttestationData otherHead =
        new AttestationData(
            head.getSlot(),
            head.getIndex(),
            Bytes32.repeat((byte) 0x01),
            head.getSource(),
            head.getTarget());
    final List<SingleAttestation> committee =
        fakeSingles(threeSignaturesOneAttestation, state, head, COMMITTEE_0, 0);
    final List<SingleAttestation> other =
        fakeSingles(threeSignaturesOneAttestation, state, otherHead, COMMITTEE_0, 1000);
    assertThat(committee).hasSizeGreaterThanOrEqualTo(4);
    final SingleAttestation repeat =
        withSignature(threeSignaturesOneAttestation, committee.get(0), fakeSignature(2000));

    List<Attestation> attestations =
        attestationUtil(threeSignaturesOneAttestation)
            .computeBlockAttestations(
                state,
                concat(
                    committee.subList(0, 1),
                    other.subList(0, 1),
                    List.of(repeat),
                    committee.subList(1, committee.size())),
                List.of());
    assertThat(attestations).hasSize(1);
    assertThat(attestations.get(0).getData()).isEqualTo(head);
    assertThat(bits(attestations.get(0).getAggregationBits()))
        .isEqualTo(
            concat(Collections.nCopies(3, true), Collections.nCopies(committee.size() - 3, false)));
    assertThat(attestations.get(0).getXmssSignatures())
        .isEqualTo(orderedSignatures(committee.subList(0, 3)));

    final Spec twoSignaturesTwoAttestations = specWithoutXmss(limits(2, 2));
    attestations =
        attestationUtil(twoSignaturesTwoAttestations)
            .computeBlockAttestations(
                state, concat(committee.subList(0, 2), other.subList(0, 1)), List.of());
    assertThat(attestations).extracting(Attestation::getData).containsExactly(head);
    assertThat(attestations.get(0).getXmssSignatures())
        .isEqualTo(orderedSignatures(committee.subList(0, 2)));

    assertThat(
            attestationUtil(threeSignaturesOneAttestation)
                .computeBlockAttestations(state, List.of(), List.of()))
        .isEmpty();
  }

  /**
   * A single attestation whose attester is not in its committee, or whose committee index is out of
   * range, is skipped: it takes no room and does not keep out the attester's valid single
   * attestation that follows.
   */
  @Test
  void skipAttesterOutsideCommittee() {
    final Spec spec = specWithoutXmss(limits(2, 1));
    final BeaconState state = stateAtSlot(spec, 1);
    final UInt64 slot = state.getSlot();
    final UInt64 committeesPerSlot = spec.getCommitteeCountPerSlot(state, UInt64.ZERO);
    assertThat(committeesPerSlot).isEqualTo(UInt64.valueOf(2));
    final AttestationData head = attestationData(spec, state, slot, UInt64.ZERO);
    final List<SingleAttestation> committee = fakeSingles(spec, state, head, COMMITTEE_0, 0);
    final SingleAttestation wrongCommittee =
        singleAttestation(
            spec,
            COMMITTEE_1,
            committee.get(0).getValidatorIndexRequired(),
            head,
            committee.get(0).getXmssSignature());
    // A committee index one past the last of the slot reaches into the next slot's first
    // committee, so take an attester from there
    final int nextAttester = spec.getBeaconCommittee(state, slot.plus(1), COMMITTEE_0).getInt(0);
    final SingleAttestation outOfRange =
        singleAttestation(
            spec, committeesPerSlot, UInt64.valueOf(nextAttester), head, fakeSignature(3000));

    final List<Attestation> attestations =
        attestationUtil(spec)
            .computeBlockAttestations(
                state, concat(List.of(wrongCommittee, outOfRange), committee), List.of());

    assertThat(attestations).hasSize(1);
    assertThat(attestations.get(0).getCommitteeIndicesRequired()).containsExactly(COMMITTEE_0);
    assertThat(bits(attestations.get(0).getAggregationBits()))
        .isEqualTo(
            concat(Collections.nCopies(2, true), Collections.nCopies(committee.size() - 2, false)));
    assertThat(attestations.get(0).getXmssSignatures())
        .isEqualTo(orderedSignatures(committee.subList(0, 2)));
  }

  /**
   * A single attestation whose signature does not verify against its attester's public key in the
   * state, as when another branch gave the attester another key, is skipped and takes no room. The
   * attestation made of the others is valid.
   */
  @Test
  void skipSignatureOfOtherKey() {
    final Spec spec = TestSpecFactory.createMinimalPq(limits(2, 1));
    final BeaconState state = stateAtSlot(spec, 1);
    final AttestationData head = attestationData(spec, state, state.getSlot(), UInt64.ZERO);
    final IntList members = spec.getBeaconCommittee(state, head.getSlot(), COMMITTEE_0);
    assertThat(members.size()).isGreaterThanOrEqualTo(3);
    final List<SingleAttestation> committee =
        IntStream.range(0, 3)
            .mapToObj(position -> signedSingle(spec, state, head, members.getInt(position)))
            .toList();
    final SingleAttestation otherKey =
        withSignature(spec, committee.get(0), committee.get(2).getXmssSignature());

    final List<Attestation> attestations =
        attestationUtil(spec)
            .computeBlockAttestations(
                state, concat(List.of(otherKey), committee.subList(1, 3)), List.of());

    assertThat(attestations).hasSize(1);
    final Attestation attestation = attestations.get(0);
    assertThat(bits(attestation.getAggregationBits()))
        .isEqualTo(
            concat(List.of(false, true, true), Collections.nCopies(members.size() - 3, false)));
    assertThat(attestation.getXmssSignatures())
        .isEqualTo(orderedSignatures(committee.subList(1, 3)));

    final BeaconState postState = includeInNextSlot(spec, state, attestations);
    for (final SingleAttestation single : committee.subList(1, 3)) {
      assertThat(currentParticipation(postState, single)).isNotZero();
    }
  }

  /**
   * With more includable single attestations than a block can carry, and one attester slashing of
   * one shared index, the attestations fill only the signatures the slashing leaves. The spec's
   * test reaches the limit with 1,024 validators; here the limit is lowered to 32 instead.
   */
  @Test
  void leaveRoomForAttesterSlashing() {
    final int maxSignatures = 32;
    final Spec spec = specWithoutXmss(limits(maxSignatures, 16));
    final BeaconState state = stateAtSlot(spec, 8);
    final List<SingleAttestation> singles = new ArrayList<>();
    for (int slot = 0; slot < 8; slot++) {
      final AttestationData data = attestationData(spec, state, UInt64.valueOf(slot), UInt64.ZERO);
      for (final UInt64 committeeIndex : List.of(COMMITTEE_0, COMMITTEE_1)) {
        singles.addAll(fakeSingles(spec, state, data, committeeIndex, singles.size()));
      }
    }
    assertThat(singles).hasSize(VALIDATOR_COUNT);
    final AttesterSlashing attesterSlashing =
        new DataStructureUtil(spec)
            .randomAttesterSlashing(singles.get(0).getValidatorIndexRequired());

    final List<Attestation> attestations =
        attestationUtil(spec).computeBlockAttestations(state, singles, List.of(attesterSlashing));

    // The slashing's two signatures and the attestations' fill the block
    final long attestationSignatures =
        attestations.stream()
            .mapToLong(attestation -> attestation.getAggregationBits().getBitCount())
            .sum();
    assertThat(attestationSignatures + 2).isEqualTo(maxSignatures);
    assertThat(
            attestations.stream()
                .mapToLong(attestation -> attestation.getXmssSignatures().size())
                .sum())
        .isEqualTo(attestationSignatures);

    final BeaconState postState = includeInNextSlot(spec, state, attestations);
    final BeaconStateAltair postStateAltair = BeaconStateAltair.required(postState);
    final long credited =
        singles.stream()
            .filter(
                single ->
                    postStateAltair
                            .getPreviousEpochParticipation()
                            .get(single.getValidatorIndexRequired().intValue())
                            .get()
                        != 0)
            .count();
    assertThat(credited).isEqualTo(maxSignatures - 2);
  }

  private static Spec specWithoutXmss(final Consumer<SpecConfigBuilder> adapter) {
    return TestSpecFactory.createMinimalPq(
        builder -> {
          builder.xmssSignatureVerifier(XmssSignatureVerifier.NOOP);
          adapter.accept(builder);
        });
  }

  private static Consumer<SpecConfigBuilder> limits(
      final int maxSignatures, final int maxAttestations) {
    return builder ->
        builder.pqBuilder(
            pq ->
                pq.maxAttestationSignaturesPerBlock(maxSignatures)
                    .maxAttestationsIzar(maxAttestations));
  }

  private static BeaconState stateAtSlot(final Spec spec, final long slot) {
    try {
      return spec.processSlots(
          PqTestGenesis.createGenesisState(spec, VALIDATOR_COUNT), UInt64.valueOf(slot));
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static AttestationUtilPq attestationUtil(final Spec spec) {
    return (AttestationUtilPq) spec.getGenesisSpec().getAttestationUtil();
  }

  /** build_attestation_data on a chain with no block after genesis. */
  private static AttestationData attestationData(
      final Spec spec, final BeaconState state, final UInt64 slot, final UInt64 index) {
    final Bytes32 genesisRoot = spec.getBlockRootAtSlot(state, UInt64.ZERO);
    return new AttestationData(
        slot,
        index,
        genesisRoot,
        state.getCurrentJustifiedCheckpoint(),
        new Checkpoint(spec.computeEpochAtSlot(slot), genesisRoot));
  }

  /**
   * The single attestation of each member of a committee for {@code data}, in committee order, each
   * with its own fake signature.
   */
  private static List<SingleAttestation> fakeSingles(
      final Spec spec,
      final BeaconState state,
      final AttestationData data,
      final UInt64 committeeIndex,
      final int tagOffset) {
    return spec.getBeaconCommittee(state, data.getSlot(), committeeIndex)
        .intStream()
        .mapToObj(
            index ->
                singleAttestation(
                    spec,
                    committeeIndex,
                    UInt64.valueOf(index),
                    data,
                    fakeSignature(tagOffset + index + 1)))
        .toList();
  }

  private static SingleAttestation signedSingle(
      final Spec spec, final BeaconState state, final AttestationData data, final int attester) {
    final Bytes signingRoot =
        new SigningRootUtil(spec).signingRootForSignAttestationData(data, state.getForkInfo());
    return singleAttestation(
        spec, COMMITTEE_0, UInt64.valueOf(attester), data, PqTestKeys.sign(attester, signingRoot));
  }

  private static SingleAttestation singleAttestation(
      final Spec spec,
      final UInt64 committeeIndex,
      final UInt64 attesterIndex,
      final AttestationData data,
      final XmssSignature signature) {
    return SchemaDefinitionsElectra.required(spec.getGenesisSchemaDefinitions())
        .getSingleAttestationSchema()
        .create(committeeIndex, attesterIndex, data, signature);
  }

  private static SingleAttestation withSignature(
      final Spec spec, final SingleAttestation single, final XmssSignature signature) {
    return singleAttestation(
        spec,
        single.getFirstCommitteeIndex(),
        single.getValidatorIndexRequired(),
        single.getData(),
        signature);
  }

  /** A signature distinct for each {@code tag}, for tests where every signature verifies. */
  private static XmssSignature fakeSignature(final int tag) {
    final Bytes tagBytes = Bytes.ofUnsignedInt(tag, ByteOrder.LITTLE_ENDIAN);
    final byte[] bytes = new byte[XmssConstants.SIGNATURE_SIZE];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = tagBytes.get(i % tagBytes.size());
    }
    return XmssSignature.fromBytes(Bytes.wrap(bytes));
  }

  private static List<XmssSignature> orderedSignatures(final List<SingleAttestation> singles) {
    return singles.stream()
        .sorted(Comparator.comparing(SingleAttestation::getValidatorIndexRequired))
        .map(SingleAttestation::getXmssSignature)
        .toList();
  }

  private static List<Boolean> bits(final SszBitlist bitlist) {
    return IntStream.range(0, bitlist.size()).mapToObj(bitlist::getBit).toList();
  }

  /** process_attestation of each attestation in a state at the next slot, as a block would. */
  private static BeaconState includeInNextSlot(
      final Spec spec, final BeaconState state, final List<Attestation> attestations) {
    try {
      final BeaconState nextSlot = spec.processSlots(state, state.getSlot().plus(1));
      return nextSlot.updated(
          mutable ->
              spec.getBlockProcessor(nextSlot.getSlot())
                  .processAttestations(
                      mutable,
                      spec.getGenesisSchemaDefinitions()
                          .getBeaconBlockBodySchema()
                          .getAttestationsSchema()
                          .createFromElements(attestations),
                      BLSSignatureVerifier.SIMPLE));
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static int currentParticipation(final BeaconState state, final SingleAttestation single) {
    return BeaconStateAltair.required(state)
        .getCurrentEpochParticipation()
        .get(single.getValidatorIndexRequired().intValue())
        .get();
  }

  @SafeVarargs
  private static <T> List<T> concat(final List<? extends T>... lists) {
    return Stream.of(lists).<T>flatMap(List::stream).toList();
  }

  private static <T> List<T> reversed(final List<T> list) {
    final List<T> copy = new ArrayList<>(list);
    Collections.reverse(copy);
    return copy;
  }
}
