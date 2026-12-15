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

package tech.pegasys.teku.statetransition.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurementMetrics;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * The PQ pool keeps single attestations by data and never aggregates them; blocks get them in the
 * guide's order of priority (validator.md, Attestations). A minimal genesis of 64 validators has
 * two committees of four in each slot, and SLOTS_PER_EPOCH 8 makes integer_squareroot 2 the last
 * inclusion delay timely for the source flag.
 */
class SingleAttestationPoolPqTest {
  private static final int VALIDATOR_COUNT = 64;
  private static final UInt64 COMMITTEE_0 = UInt64.ZERO;
  private static final UInt64 COMMITTEE_1 = UInt64.ONE;

  private final Spec spec = specWithoutXmss(__ -> {});
  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final SingleAttestationPoolPq pool = createPool(spec);

  @Test
  void keepsTheFirstSingleAttestationOfEachAttesterForEachData() {
    final BeaconState state = stateAtSlot(spec, 2);
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> committee = fakeSingles(state, data, COMMITTEE_0, 0);
    committee.forEach(this::add);
    final SingleAttestation repeat = withSignature(committee.get(0), fakeSignature(2000));
    add(repeat);

    assertThat(pool.getSize()).isEqualTo(committee.size());
    assertThat(pool.getSingleAttestationsByPriority(state)).containsExactlyElementsOf(committee);
  }

  @Test
  void dropsSingleAttestationsWhoseTargetIsOlderThanThePreviousEpoch() {
    final BeaconState state = stateAtSlot(spec, 17);
    for (final long slot : List.of(7L, 8L, 16L)) {
      fakeSingles(state, attestationData(state, UInt64.valueOf(slot), UInt64.ZERO), COMMITTEE_0, 0)
          .forEach(this::add);
    }
    assertThat(pool.getSize()).isEqualTo(12);

    // At epoch 1, the previous epoch is 0: everything stays
    pool.onSlot(UInt64.valueOf(15));
    assertThat(pool.getSize()).isEqualTo(12);
    // At epoch 2, targets in epoch 0 go
    pool.onSlot(UInt64.valueOf(16));
    assertThat(pool.getSize()).isEqualTo(8);
    assertThat(pool.getAttestations(Optional.of(UInt64.valueOf(7)), Optional.empty())).isEmpty();
    // At epoch 3, targets in epoch 1 go
    pool.onSlot(UInt64.valueOf(24));
    assertThat(pool.getSize()).isEqualTo(4);
  }

  @Test
  void dropsTheOldestSlotsBeyondTheMaximumSize() {
    final SingleAttestationPoolPq smallPool =
        new SingleAttestationPoolPq(spec, recentChainData, new StubMetricsSystem(), 6);
    final BeaconState state = stateAtSlot(spec, 3);
    for (final long slot : List.of(1L, 2L)) {
      fakeSingles(state, attestationData(state, UInt64.valueOf(slot), UInt64.ZERO), COMMITTEE_0, 0)
          .forEach(single -> smallPool.add(ValidatableAttestation.from(spec, single)));
    }

    assertThat(smallPool.getSize()).isEqualTo(4);
    assertThat(smallPool.getSingleAttestationsByPriority(state))
        .allMatch(single -> single.getData().getSlot().equals(UInt64.valueOf(2)));
  }

  @Test
  void leavesOutSingleAttestationsThatEarnNoNewFlag() {
    final BeaconState state = stateAtSlot(spec, 2);
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> committee = fakeSingles(state, data, COMMITTEE_0, 0);
    // The first two attesters already have this data's flags in the block's state
    final BeaconState credited =
        process(
            state,
            attestationUtil(spec)
                .computeBlockAttestations(
                    stateAtSlot(spec, 1), committee.subList(0, 2), List.of()));
    // The third votes twice, for data that differ only in the head root: both earn the
    // same flags, so only the first counts
    final AttestationData otherHead =
        new AttestationData(
            data.getSlot(),
            data.getIndex(),
            Bytes32.repeat((byte) 0x01),
            data.getSource(),
            data.getTarget());
    committee.forEach(this::add);
    final SingleAttestation thirdOtherHead =
        singleAttestation(
            COMMITTEE_0, committee.get(2).getValidatorIndexRequired(), otherHead, fakeSignature(9));
    final SingleAttestation fourthOtherHead =
        singleAttestation(
            COMMITTEE_0,
            committee.get(3).getValidatorIndexRequired(),
            otherHead,
            fakeSignature(10));
    add(thirdOtherHead);
    add(fourthOtherHead);

    final List<SingleAttestation> ordered = pool.getSingleAttestationsByPriority(credited);

    assertThat(ordered).containsExactly(committee.get(2), committee.get(3));
  }

  @Test
  void ordersByThePriorityOfTheGuide() {
    // Block at slot 12 (epoch 1): slot 11 is the previous slot, slot 10 is still timely for the
    // source flag, slots 8 and 9 have their target in the current epoch, 5 and 6 in the previous
    final BeaconState state = stateAtSlot(spec, 12);
    final List<SingleAttestation> slot8 = singlesAt(state, 8, COMMITTEE_0);
    final List<SingleAttestation> slot5 = singlesAt(state, 5, COMMITTEE_0);
    final List<SingleAttestation> slot10 = singlesAt(state, 10, COMMITTEE_0);
    final List<SingleAttestation> slot6 = singlesAt(state, 6, COMMITTEE_0);
    final List<SingleAttestation> slot9 = singlesAt(state, 9, COMMITTEE_0);
    // In slot 11, a vote for an empty payload from one attester comes before one for a full
    // payload from three
    final AttestationData slot11Empty = attestationData(state, UInt64.valueOf(11), UInt64.ZERO);
    final AttestationData slot11Full = attestationData(state, UInt64.valueOf(11), UInt64.ONE);
    final List<SingleAttestation> committee11 = fakeSingles(state, slot11Empty, COMMITTEE_0, 0);
    final SingleAttestation slot11EmptyVote = committee11.get(0);
    final List<SingleAttestation> slot11FullVotes =
        fakeSingles(state, slot11Full, COMMITTEE_1, 100).subList(0, 3);
    Stream.of(slot8, slot5, slot10, List.of(slot11EmptyVote), slot6, slot11FullVotes, slot9)
        .flatMap(List::stream)
        .forEach(this::add);

    final List<SingleAttestation> ordered = pool.getSingleAttestationsByPriority(state);

    assertThat(ordered)
        .containsExactlyElementsOf(
            concat(slot11FullVotes, List.of(slot11EmptyVote), slot10, slot5, slot6, slot8, slot9));
  }

  @Test
  void leavesOutDataThatTheBlockCannotInclude() {
    final BeaconState state = stateAtSlot(spec, 2);
    // From the block's own slot, and with a target that is not its slot's epoch
    final AttestationData sameSlot = attestationData(state, UInt64.valueOf(2), UInt64.ZERO);
    final AttestationData wrongTarget =
        new AttestationData(
            UInt64.ONE,
            UInt64.ZERO,
            spec.getBlockRootAtSlot(state, UInt64.ZERO),
            state.getCurrentJustifiedCheckpoint(),
            new Checkpoint(UInt64.ONE, Bytes32.ZERO));
    fakeSingles(state, sameSlot, COMMITTEE_0, 0).forEach(this::add);
    fakeSingles(state, wrongTarget, COMMITTEE_0, 0).forEach(this::add);

    assertThat(pool.getSingleAttestationsByPriority(state)).isEmpty();
  }

  @Test
  void leavesOutAVoteForItsOwnSlotsBlockWhoseIndexIsNotZero() {
    // Slot 0 holds the genesis block, so a vote at slot 0 is for its own slot's block, which
    // get_attestation_participation_flag_indices refuses with index 1
    final BeaconState state = stateAtSlot(spec, 1);
    fakeSingles(state, attestationData(state, UInt64.ZERO, UInt64.ONE), COMMITTEE_0, 0)
        .forEach(this::add);
    final List<SingleAttestation> valid =
        fakeSingles(state, attestationData(state, UInt64.ZERO, UInt64.ZERO), COMMITTEE_1, 0);
    valid.forEach(this::add);

    assertThat(pool.getSingleAttestationsByPriority(state)).containsExactlyElementsOf(valid);
  }

  @Test
  void packsBlockAttestationsWithinTheSignaturesTheAttesterSlashingsLeave() {
    final Spec limitedSpec = specWithoutXmss(maxSignatures(6));
    final SingleAttestationPoolPq limitedPool = createPool(limitedSpec);
    final BeaconState state = stateAtSlot(limitedSpec, 2);
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> singles =
        concat(fakeSingles(state, data, COMMITTEE_0, 0), fakeSingles(state, data, COMMITTEE_1, 0));
    singles.forEach(single -> limitedPool.add(ValidatableAttestation.from(limitedSpec, single)));

    final SszList<Attestation> attestations =
        limitedPool.getAttestationsForBlock(
            state,
            List.of(
                new DataStructureUtil(limitedSpec)
                    .randomAttesterSlashing(singles.get(0).getValidatorIndexRequired())));

    assertThat(attestations).hasSize(1);
    assertThat(attestations.get(0).getAggregationBits().getBitCount()).isEqualTo(4);
    assertThat(attestations.get(0).getXmssSignatures())
        .containsExactlyInAnyOrderElementsOf(
            singles.subList(0, 4).stream().map(SingleAttestation::getXmssSignature).toList());
    assertThat(limitedPool.getAttestationsForBlock(state, new AttestationForkChecker(spec, state)))
        .hasSize(1)
        .allMatch(attestation -> attestation.getAggregationBits().getBitCount() == 6);
  }

  @Test
  void reportsItsPackingToTheOrbitTelemetryEvents() {
    final Spec limitedSpec = specWithoutXmss(maxSignatures(6));
    final SingleAttestationPoolPq limitedPool = createPool(limitedSpec);
    final BeaconState state = stateAtSlot(limitedSpec, 2);
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> singles =
        concat(fakeSingles(state, data, COMMITTEE_0, 0), fakeSingles(state, data, COMMITTEE_1, 0));
    singles.forEach(single -> limitedPool.add(ValidatableAttestation.from(limitedSpec, single)));
    final List<TelemetryEvent> records = new ArrayList<>();
    OrbitMeasurement.start(
        new OrbitMeasurement.Context(
            new ClMeasurement.Context(
                state.getGenesisValidatorsRoot(),
                state.getGenesisTime(),
                Duration.ofSeconds(6),
                "test"),
            Bytes4.fromHexString("0x01020304"),
            new OrbitMeasurement.SignatureLimits(6, 128, 128, XmssConstants.SIGNATURE_SIZE)),
        limitedSpec,
        recordingEvents(records),
        ClMeasurementMetrics.NOOP);
    try {
      final OrbitMeasurement.Attempt attempt = OrbitMeasurement.proposalAttempt(state.getSlot());
      attempt.prepared(Bytes32.ZERO, () -> UInt64.ZERO);

      limitedPool.getAttestationsForBlock(
          state,
          List.of(
              new DataStructureUtil(limitedSpec)
                  .randomAttesterSlashing(singles.get(0).getValidatorIndexRequired())));
      attempt.failed();

      @SuppressWarnings("unchecked")
      final Map<String, Object> packing =
          (Map<String, Object>) ((Map<String, Object>) records.getLast().data()).get("packing");
      assertThat(packing).containsEntry("outcome", "completed").containsEntry("ordinary_limit", 4L);
      // the budget of four was spent before the fifth single attestation was examined
      assertThat(counts(packing.get("eligible"))).isEqualTo(4);
      assertThat(((Map<?, ?>) packing.get("eligible")).get("scope")).isEqualTo("examined");
      assertThat(counts(packing.get("selected"))).isEqualTo(4);
      assertThat(((Map<?, ?>) packing.get("attester_slashing")).get("selected")).isEqualTo(2L);
      assertThat(packing.get("selection_cut")).isInstanceOf(Map.class);
    } finally {
      OrbitMeasurement.stop();
    }
  }

  private static long counts(final Object coreAndOrbit) {
    final Map<?, ?> counts = (Map<?, ?>) coreAndOrbit;
    return (Long) counts.get("core") + (Long) counts.get("orbit");
  }

  private static TelemetryEvents recordingEvents(final List<TelemetryEvent> records) {
    final AtomicLong nanos = new AtomicLong();
    return new TelemetryEvents() {
      @Override
      public boolean isEnabled(final String family) {
        return family.equals(OrbitMeasurement.FAMILY);
      }

      @Override
      public TimePoint now() {
        final long now = nanos.incrementAndGet();
        return new TimePoint("44444444-4444-4444-8444-444444444444", now, now);
      }

      @Override
      public void publishContext(final TelemetryEvent context) {
        records.add(context);
      }

      @Override
      public void emit(final TelemetryEvent event) {
        records.add(event);
      }

      @Override
      public void close() {}
    };
  }

  @Test
  void neverAggregates() {
    final BeaconState state = stateAtSlot(spec, 2);
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> committee = fakeSingles(state, data, COMMITTEE_0, 0);
    for (final SingleAttestation single : committee) {
      final ValidatableAttestation attestation =
          ValidatableAttestation.fromNetwork(spec, single, 0);
      attestation.convertToAggregatedFormatFromSingleAttestation(
          attestationUtil(spec).convertSingleAttestationToAggregated(state, single));
      pool.add(attestation);
    }

    assertThat(pool.createAggregateFor(data.hashTreeRoot(), Optional.of(COMMITTEE_0))).isEmpty();
    final List<Attestation> pooled = pool.getAttestations(Optional.empty(), Optional.empty());
    assertThat(pooled).hasSize(committee.size());
    assertThat(pooled)
        .allMatch(attestation -> attestation.getAggregationBits().getBitCount() == 1)
        .allMatch(attestation -> attestation.getXmssSignatures().size() == 1);
    assertThat(pool.getAttestations(Optional.empty(), Optional.of(COMMITTEE_1))).isEmpty();
  }

  @Test
  void splitsAnAttestationOfSeveralAttestersIntoSingleAttestations() {
    final BeaconState state = stateAtSlot(spec, 2);
    when(recentChainData.getCurrentEpoch()).thenReturn(Optional.of(UInt64.ZERO));
    when(recentChainData.getBestState()).thenReturn(Optional.of(SafeFuture.completedFuture(state)));
    final AttestationData data = attestationData(state, UInt64.ONE, UInt64.ZERO);
    final List<SingleAttestation> singles =
        concat(
            fakeSingles(state, data, COMMITTEE_1, 0).subList(1, 3),
            fakeSingles(state, data, COMMITTEE_0, 0).subList(0, 2));
    final Attestation attestation =
        attestationUtil(spec).computeAttestationFromGroup(state, singles);

    pool.add(ValidatableAttestation.from(spec, attestation));

    assertThat(pool.getSize()).isEqualTo(4);
    assertThat(pool.getSingleAttestationsByPriority(state))
        .containsExactlyInAnyOrderElementsOf(singles);
  }

  private SingleAttestationPoolPq createPool(final Spec poolSpec) {
    return new SingleAttestationPoolPq(poolSpec, recentChainData, new StubMetricsSystem(), 1000);
  }

  private void add(final SingleAttestation single) {
    pool.add(ValidatableAttestation.from(spec, single));
  }

  private static Spec specWithoutXmss(final Consumer<SpecConfigBuilder> adapter) {
    return TestSpecFactory.createMinimalPq(
        builder -> {
          builder.xmssSignatureVerifier(XmssSignatureVerifier.NOOP);
          adapter.accept(builder);
        });
  }

  private static Consumer<SpecConfigBuilder> maxSignatures(final int maxSignatures) {
    return builder -> builder.pqBuilder(pq -> pq.maxAttestationSignaturesPerBlock(maxSignatures));
  }

  private BeaconState stateAtSlot(final Spec stateSpec, final long slot) {
    try {
      return stateSpec.processSlots(
          PqTestGenesis.createGenesisState(stateSpec, VALIDATOR_COUNT), UInt64.valueOf(slot));
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static AttestationUtilPq attestationUtil(final Spec spec) {
    return AttestationUtilPq.required(spec.getGenesisSpec().getAttestationUtil());
  }

  /** build_attestation_data on a chain with no block after genesis. */
  private AttestationData attestationData(
      final BeaconState state, final UInt64 slot, final UInt64 index) {
    final Bytes32 genesisRoot = spec.getBlockRootAtSlot(state, UInt64.ZERO);
    final UInt64 epoch = spec.computeEpochAtSlot(slot);
    final Checkpoint source =
        epoch.equals(spec.getCurrentEpoch(state))
            ? state.getCurrentJustifiedCheckpoint()
            : state.getPreviousJustifiedCheckpoint();
    return new AttestationData(
        slot, index, genesisRoot, source, new Checkpoint(epoch, genesisRoot));
  }

  private List<SingleAttestation> singlesAt(
      final BeaconState state, final long slot, final UInt64 committeeIndex) {
    return fakeSingles(
        state, attestationData(state, UInt64.valueOf(slot), UInt64.ZERO), committeeIndex, 0);
  }

  private List<SingleAttestation> fakeSingles(
      final BeaconState state,
      final AttestationData data,
      final UInt64 committeeIndex,
      final int tagOffset) {
    final IntList committee = spec.getBeaconCommittee(state, data.getSlot(), committeeIndex);
    return committee
        .intStream()
        .mapToObj(
            index ->
                singleAttestation(
                    committeeIndex,
                    UInt64.valueOf(index),
                    data,
                    fakeSignature(tagOffset + index + 1)))
        .toList();
  }

  private SingleAttestation singleAttestation(
      final UInt64 committeeIndex,
      final UInt64 attesterIndex,
      final AttestationData data,
      final XmssSignature signature) {
    return SchemaDefinitionsElectra.required(spec.getGenesisSchemaDefinitions())
        .getSingleAttestationSchema()
        .create(committeeIndex, attesterIndex, data, signature);
  }

  private SingleAttestation withSignature(
      final SingleAttestation single, final XmssSignature signature) {
    return singleAttestation(
        single.getFirstCommitteeIndex(),
        single.getValidatorIndexRequired(),
        single.getData(),
        signature);
  }

  private static XmssSignature fakeSignature(final int tag) {
    final Bytes tagBytes = Bytes.ofUnsignedInt(tag, ByteOrder.LITTLE_ENDIAN);
    final byte[] bytes = new byte[XmssConstants.SIGNATURE_SIZE];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = tagBytes.get(i % tagBytes.size());
    }
    return XmssSignature.fromBytes(Bytes.wrap(bytes));
  }

  /** process_attestation of each attestation in the state, as a block at its slot would. */
  private BeaconState process(final BeaconState state, final List<Attestation> attestations) {
    try {
      return state.updated(
          mutable ->
              spec.getBlockProcessor(state.getSlot())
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

  @SafeVarargs
  private static <T> List<T> concat(final List<? extends T>... lists) {
    final List<T> result = new ArrayList<>();
    for (final List<? extends T> list : lists) {
      result.addAll(list);
    }
    return result;
  }
}
