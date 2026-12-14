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

package tech.pegasys.teku.spec.generator;

import com.google.common.base.Preconditions;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLS;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.bls.BLSTestUtil;
import tech.pegasys.teku.infrastructure.async.SyncAsyncRunner;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockSummary;
import tech.pegasys.teku.spec.datastructures.blocks.StateAndBlockSummary;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.Committee;
import tech.pegasys.teku.spec.datastructures.state.CommitteeAssignment;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.logic.common.util.EpochAttestationSchedule;
import tech.pegasys.teku.spec.logic.common.util.SlotAttestationSchedule;
import tech.pegasys.teku.spec.signatures.LocalSigner;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.XmssSignature;

public class AttestationGenerator {
  private final Spec spec;
  private final List<BLSKeyPair> validatorKeys;
  private final BLSKeyPair randomKeyPair = BLSTestUtil.randomKeyPair(12345);

  public AttestationGenerator(final Spec spec, final List<BLSKeyPair> validatorKeys) {
    this.spec = spec;
    this.validatorKeys = validatorKeys;
  }

  public static int getSingleAttesterIndex(final Attestation attestation) {
    return attestation.getAggregationBits().streamAllSetBits().findFirst().orElse(-1);
  }

  public static AttestationData diffSlotAttestationData(
      final UInt64 slot, final AttestationData data) {
    return new AttestationData(
        slot, data.getIndex(), data.getBeaconBlockRoot(), data.getSource(), data.getTarget());
  }

  /**
   * Groups passed attestations by their {@link
   * tech.pegasys.teku.spec.datastructures.operations.AttestationData} and aggregates attestations
   * in every group to a single {@link Attestation}
   *
   * @return a list of aggregated {@link Attestation}s with distinct {@link
   *     tech.pegasys.teku.spec.datastructures.operations.AttestationData}
   */
  public static List<Attestation> groupAndAggregateAttestations(
      final List<Attestation> srcAttestations) {
    Collection<List<Attestation>> groupedAtt =
        srcAttestations.stream().collect(Collectors.groupingBy(Attestation::getData)).values();
    return groupedAtt.stream()
        .map(AttestationGenerator::aggregateAttestations)
        .collect(Collectors.toList());
  }

  private static Attestation aggregateAttestations(final List<Attestation> srcAttestations) {
    Preconditions.checkArgument(!srcAttestations.isEmpty(), "Expected at least one attestation");

    final AttestationSchema<? extends Attestation> attestationSchema =
        srcAttestations.get(0).getSchema();
    final int targetBitlistSize =
        srcAttestations.stream().mapToInt(a -> a.getAggregationBits().size()).max().getAsInt();
    final SszBitlist targetBitlist =
        srcAttestations.stream()
            .map(Attestation::getAggregationBits)
            .reduce(
                attestationSchema.getAggregationBitsSchema().ofBits(targetBitlistSize),
                SszBitlist::or,
                SszBitlist::or);
    final BLSSignature targetSig =
        BLS.aggregate(
            srcAttestations.stream()
                .map(attestation -> attestation.getAggregateSignature())
                .collect(Collectors.toList()));

    return attestationSchema.create(
        targetBitlist,
        srcAttestations.get(0).getData(),
        targetSig,
        () -> srcAttestations.get(0).getCommitteeBitsRequired());
  }

  public Attestation validAttestation(final StateAndBlockSummary blockAndState) {
    return validAttestation(blockAndState, blockAndState.getSlot());
  }

  public Attestation validAttestation(final StateAndBlockSummary blockAndState, final UInt64 slot) {
    return createAttestation(blockAndState, true, slot);
  }

  public Attestation attestationWithInvalidSignature(final StateAndBlockSummary blockAndState) {
    return createAttestation(blockAndState, false, blockAndState.getSlot());
  }

  private Attestation createAttestation(
      final StateAndBlockSummary blockAndState,
      final boolean withValidSignature,
      final UInt64 slot) {
    UInt64 assignedSlot = slot;

    Optional<Attestation> attestation = Optional.empty();
    while (attestation.isEmpty()) {
      Stream<Attestation> attestations =
          withValidSignature
              ? streamAttestations(blockAndState, assignedSlot)
              : streamInvalidAttestations(blockAndState, assignedSlot);
      attestation = attestations.findFirst();
      assignedSlot = assignedSlot.plus(UInt64.ONE);
    }

    return attestation.orElseThrow();
  }

  public List<Attestation> getAttestationsForSlot(final StateAndBlockSummary blockAndState) {
    return getAttestationsForSlot(blockAndState, blockAndState.getSlot());
  }

  public List<Attestation> getAttestationsForSlot(
      final StateAndBlockSummary blockAndState, final UInt64 slot) {

    return streamAttestations(blockAndState, slot).collect(Collectors.toList());
  }

  public List<Attestation> getAttestationsForSlot(
      final StateAndBlockSummary blockAndState,
      final UInt64 slot,
      final EpochAttestationSchedule epochCommitteeAssignments) {

    return streamAttestations(blockAndState, slot, epochCommitteeAssignments)
        .collect(Collectors.toList());
  }

  /**
   * Streams attestations for validators assigned to attest at {@code assignedSlot}, using the given
   * {@code headBlockAndState} as the calculated chain head.
   *
   * @param headBlockAndState The chain head to attest to
   * @param assignedSlot The assigned slot for which to produce attestations
   * @return A stream of valid attestations to produce at the assigned slot
   */
  public Stream<Attestation> streamAttestations(
      final StateAndBlockSummary headBlockAndState, final UInt64 assignedSlot) {
    return AttestationIterator.create(spec, headBlockAndState, assignedSlot, validatorKeys)
        .toStream();
  }

  public Stream<Attestation> streamAttestations(
      final StateAndBlockSummary headBlockAndState,
      final UInt64 assignedSlot,
      final EpochAttestationSchedule epochCommitteeAssignments) {
    return AttestationIterator.create(
            spec, headBlockAndState, assignedSlot, epochCommitteeAssignments, validatorKeys)
        .toStream();
  }

  /**
   * Streams invalid attestations for validators assigned to attest at {@code assignedSlot}, using
   * the given {@code headBlockAndState} as the calculated chain head.
   *
   * @param headBlockAndState The chain head to attest to
   * @param assignedSlot The assigned slot for which to produce attestations
   * @return A stream of invalid attestations produced at the assigned slot
   */
  private Stream<Attestation> streamInvalidAttestations(
      final StateAndBlockSummary headBlockAndState, final UInt64 assignedSlot) {
    return AttestationIterator.createWithInvalidSignatures(
            spec, headBlockAndState, assignedSlot, validatorKeys, randomKeyPair)
        .toStream();
  }

  /**
   * PQ's on-chain attestations of every validator assigned to attest at {@code assignedSlot}, with
   * {@code headBlockAndState} as the head: a single attestation covering each non-empty committee
   * of the slot, with each attester's XMSS signature in the order of the attesting indices, as the
   * spec's compute_on_chain_aggregate for PQ (helpers/attestations.py) builds it. The signatures
   * are the spec's test keys ({@link PqTestKeys}).
   */
  public Stream<Attestation> streamOnChainAttestationsPq(
      final StateAndBlockSummary headBlockAndState, final UInt64 assignedSlot) {
    final BeaconState headState = processSlots(spec, headBlockAndState.getState(), assignedSlot);
    final UInt64 epoch = spec.computeEpochAtSlot(assignedSlot);
    final AttestationPqSchema attestationSchema =
        (AttestationPqSchema)
            (AttestationSchema<?>)
                spec.atSlot(assignedSlot).getSchemaDefinitions().getAttestationSchema();
    final AttestationData attestationData =
        spec.getGenericAttestationData(assignedSlot, headState, headBlockAndState, UInt64.ZERO);
    final IntList committeeIndices = new IntArrayList();
    final IntList attesters = new IntArrayList();
    final int committeeCount = spec.getCommitteeCountPerSlot(headState, epoch).intValue();
    for (int committeeIndex = 0; committeeIndex < committeeCount; committeeIndex++) {
      final IntList committee =
          spec.getBeaconCommittee(headState, assignedSlot, UInt64.valueOf(committeeIndex));
      if (!committee.isEmpty()) {
        committeeIndices.add(committeeIndex);
        attesters.addAll(committee);
      }
    }
    if (attesters.isEmpty()) {
      return Stream.empty();
    }
    final Bytes signingRoot =
        new SigningRootUtil(spec)
            .signingRootForSignAttestationData(attestationData, headState.getForkInfo());
    final List<XmssSignature> signatures =
        attesters
            .intStream()
            .sorted()
            .mapToObj(validatorIndex -> PqTestKeys.sign(validatorIndex, signingRoot))
            .toList();
    return Stream.of(
        attestationSchema.create(
            attestationSchema
                .getAggregationBitsSchema()
                .ofBits(attesters.size(), IntStream.range(0, attesters.size()).toArray()),
            attestationData,
            signatures,
            attestationSchema
                .getCommitteeBitsSchema()
                .orElseThrow()
                .ofBits(committeeIndices.toIntArray())));
  }

  private static BeaconState processSlots(
      final Spec spec, final BeaconState state, final UInt64 slot) {
    if (state.getSlot().equals(slot)) {
      return state;
    }
    try {
      return spec.processSlots(state, slot);
    } catch (EpochProcessingException | SlotProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Iterates through valid attestations with the supplied head block, produced at the given
   * assigned slot.
   */
  private static class AttestationIterator implements Iterator<Attestation> {
    private final Spec spec;
    // The latest block being attested to
    private final BeaconBlockSummary headBlock;
    // The latest state processed through to the current slot
    private final BeaconState headState;
    // The assigned slot to generate attestations for
    private final UInt64 assignedSlot;
    // The epoch containing the assigned slot
    private final UInt64 assignedSlotEpoch;
    // Validator keys
    private final List<BLSKeyPair> validatorKeys;
    private final Function<Integer, BLSKeyPair> validatorKeySupplier;
    private final boolean validSignatures;

    private Optional<Attestation> nextAttestation = Optional.empty();
    private int currentValidatorIndex = 0;

    private final Optional<SlotAttestationSchedule> maybeSlotAttestationSchedule;

    private AttestationIterator(
        final Spec spec,
        final StateAndBlockSummary headBlockAndState,
        final UInt64 assignedSlot,
        final List<BLSKeyPair> validatorKeys,
        final Function<Integer, BLSKeyPair> validatorKeySupplier,
        final boolean validSignatures,
        final Optional<SlotAttestationSchedule> maybeSlotAttestationSchedule) {
      this.spec = spec;
      this.headBlock = headBlockAndState;
      this.headState = processSlots(spec, headBlockAndState.getState(), assignedSlot);
      this.validatorKeys = validatorKeys;
      this.assignedSlot = assignedSlot;
      this.assignedSlotEpoch = spec.computeEpochAtSlot(assignedSlot);
      this.validatorKeySupplier = validatorKeySupplier;
      this.validSignatures = validSignatures;
      this.maybeSlotAttestationSchedule = maybeSlotAttestationSchedule;
      generateNextAttestation();
    }

    public static AttestationIterator create(
        final Spec spec,
        final StateAndBlockSummary headBlockAndState,
        final UInt64 assignedSlot,
        final EpochAttestationSchedule epochCommitteeAssignments,
        final List<BLSKeyPair> validatorKeys) {
      return new AttestationIterator(
          spec,
          headBlockAndState,
          assignedSlot,
          validatorKeys,
          validatorKeys::get,
          true,
          Optional.of(epochCommitteeAssignments.atSlot(assignedSlot)));
    }

    public static AttestationIterator create(
        final Spec spec,
        final StateAndBlockSummary headBlockAndState,
        final UInt64 assignedSlot,
        final List<BLSKeyPair> validatorKeys) {
      return new AttestationIterator(
          spec,
          headBlockAndState,
          assignedSlot,
          validatorKeys,
          validatorKeys::get,
          true,
          Optional.empty());
    }

    public static AttestationIterator createWithInvalidSignatures(
        final Spec spec,
        final StateAndBlockSummary headBlockAndState,
        final UInt64 assignedSlot,
        final List<BLSKeyPair> validatorKeys,
        final BLSKeyPair invalidKeyPair) {
      return new AttestationIterator(
          spec,
          headBlockAndState,
          assignedSlot,
          validatorKeys,
          __ -> invalidKeyPair,
          false,
          Optional.empty());
    }

    public Stream<Attestation> toStream() {
      final Spliterator<Attestation> split =
          Spliterators.spliteratorUnknownSize(
              this, Spliterator.IMMUTABLE | Spliterator.DISTINCT | Spliterator.NONNULL);

      return StreamSupport.stream(split, false);
    }

    @Override
    public boolean hasNext() {
      return nextAttestation.isPresent();
    }

    @Override
    public Attestation next() {
      if (nextAttestation.isEmpty()) {
        throw new NoSuchElementException();
      }
      final Attestation attestation = nextAttestation.get();
      generateNextAttestation();
      return attestation;
    }

    private void generateNextAttestation() {
      nextAttestation = Optional.empty();

      if (maybeSlotAttestationSchedule.isPresent()) {
        generateNextAttestationFromSchedule();
        return;
      }

      int lastProcessedValidatorIndex = currentValidatorIndex;
      for (int validatorIndex = currentValidatorIndex;
          validatorIndex < validatorKeys.size();
          validatorIndex++) {
        lastProcessedValidatorIndex = validatorIndex;
        final Optional<CommitteeAssignment> maybeAssignment =
            spec.getCommitteeAssignment(headState, assignedSlotEpoch, validatorIndex);

        if (maybeAssignment.isEmpty()) {
          continue;
        }

        final CommitteeAssignment assignment = maybeAssignment.get();
        if (!assignment.slot().equals(assignedSlot)) {
          continue;
        }

        final IntList committeeIndices = assignment.committee();
        final UInt64 committeeIndex = assignment.committeeIndex();
        final Committee committee = new Committee(committeeIndex, committeeIndices);
        final int indexIntoCommittee = committeeIndices.indexOf(validatorIndex);
        final AttestationData genericAttestationData =
            spec.getGenericAttestationData(assignedSlot, headState, headBlock, committeeIndex);
        final BLSKeyPair validatorKeyPair = validatorKeySupplier.apply(validatorIndex);
        nextAttestation =
            Optional.of(
                createAttestation(
                    headState,
                    validatorKeyPair,
                    validatorIndex,
                    indexIntoCommittee,
                    committee,
                    genericAttestationData,
                    committeeIndex));
        break;
      }

      currentValidatorIndex = lastProcessedValidatorIndex + 1;
    }

    private void generateNextAttestationFromSchedule() {
      final SlotAttestationSchedule schedule = maybeSlotAttestationSchedule.orElseThrow();
      if (schedule.isDone()) {
        nextAttestation = Optional.empty();
      } else {
        final UInt64 currentCommitteeIndex = schedule.getCurrentCommittee();
        final IntList indices = schedule.getCommittee(currentCommitteeIndex);
        final Integer indexIntoCommittee = schedule.getIndexIntoCommittee();
        final Integer validatorIndex = indices.getInt(indexIntoCommittee);
        final Committee currentCommittee = new Committee(currentCommitteeIndex, indices);
        final BLSKeyPair validatorKeyPair = validatorKeySupplier.apply(validatorIndex);
        final AttestationData genericAttestationData =
            spec.getGenericAttestationData(
                assignedSlot, headState, headBlock, currentCommitteeIndex);
        nextAttestation =
            Optional.of(
                createAttestation(
                    headState,
                    validatorKeyPair,
                    validatorIndex,
                    indexIntoCommittee,
                    currentCommittee,
                    genericAttestationData,
                    currentCommittee.getIndex()));
        schedule.next();
      }
    }

    private Attestation createAttestation(
        final BeaconState state,
        final BLSKeyPair attesterKeyPair,
        final int validatorIndex,
        final int indexIntoCommittee,
        final Committee committee,
        final AttestationData attestationData,
        final UInt64 committeeIndex) {
      final int committeeSize = committee.getCommitteeSize();
      final AttestationSchema<?> attestationSchema =
          spec.atSlot(attestationData.getSlot()).getSchemaDefinitions().getAttestationSchema();
      final SszBitlist aggregationBitfield =
          getAggregationBits(attestationSchema, committeeSize, indexIntoCommittee);

      if (attestationSchema instanceof AttestationPqSchema attestationSchemaPq) {
        // Signed with the attester's test XMSS key, or for an invalid signature the next one's
        final Bytes signingRoot =
            new SigningRootUtil(spec)
                .signingRootForSignAttestationData(attestationData, state.getForkInfo());
        final int signerIndex = validSignatures ? validatorIndex : validatorIndex + 1;
        return attestationSchemaPq.create(
            aggregationBitfield,
            attestationData,
            List.of(PqTestKeys.sign(signerIndex, signingRoot)),
            getCommitteeBitsSupplier(attestationSchema, committeeIndex).get());
      }

      final BLSSignature signature =
          new LocalSigner(spec, attesterKeyPair, SyncAsyncRunner.SYNC_RUNNER)
              .signAttestationData(attestationData, state.getForkInfo())
              .join();
      return attestationSchema.create(
          aggregationBitfield,
          attestationData,
          signature,
          getCommitteeBitsSupplier(attestationSchema, committeeIndex));
    }

    private SszBitlist getAggregationBits(
        final AttestationSchema<?> attestationSchema,
        final int committeeSize,
        final int indexIntoCommittee) {
      // Create aggregation bitfield
      return attestationSchema.getAggregationBitsSchema().ofBits(committeeSize, indexIntoCommittee);
    }

    private Supplier<SszBitvector> getCommitteeBitsSupplier(
        final AttestationSchema<?> attestationSchema, final UInt64 committeeIndex) {
      return () ->
          attestationSchema
              .getCommitteeBitsSchema()
              .orElseThrow()
              .ofBits(committeeIndex.intValue());
    }
  }
}
