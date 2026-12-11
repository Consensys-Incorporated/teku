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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_AGGREGATE_AND_PROOF;

import it.unimi.dsi.fastutil.ints.IntList;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.Merkleizable;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.blocks.StateAndBlockSummary;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofBroadcastSchemas;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.generator.PqTestKeys;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.versions.pq.crypto.XmssSignatureVerifier;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurementMetrics;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;
import tech.pegasys.teku.xmss.XmssConstants;

/** Gossip validation of PQ aggregates (validate_beacon_aggregate_and_proof_gossip). */
class AggregateAttestationValidatorPqTest {

  private static final UInt64 PQ_FORK_EPOCH = UInt64.ONE;
  private static final UInt64 COMMITTEE_INDEX = UInt64.ZERO;

  /** The messages signatures were verified over, in order. */
  private final List<Bytes32> verifiedMessages = new ArrayList<>();

  /** Accepts a stub signature that carries the expected leaf, and records what it was over. */
  private final XmssSignatureVerifier leafCheckingVerifier =
      (publicKey, leafIndex, message, signature) -> {
        verifiedMessages.add(message);
        return XmssSignatureVerifier.getLeafIndex(signature).equals(leafIndex);
      };

  private final Spec spec = TestSpecFactory.createMinimalWithPqForkEpoch(PQ_FORK_EPOCH);
  private StorageSystem storageSystem;
  private GossipValidationHelper gossipValidationHelper;
  private AttestationValidator attestationValidator;
  private AggregateAttestationValidatorPq validator;
  private AggregateAttestationValidatorPq waggleValidator;
  private StateAndBlockSummary head;

  @BeforeEach
  void setUp() {
    // The aggregate proof is the spec's concatenation stand-in, which accepts every proof while
    // XMSS verification is disabled, as in the spec's own tests
    XmssConstants.disableXmssVerification();
    storageSystem = InMemoryStorageSystemBuilder.buildDefault(spec);
    storageSystem.chainUpdater().initializeGenesis();
    storageSystem
        .chainUpdater()
        .updateBestBlock(
            storageSystem
                .chainUpdater()
                .advanceChain(spec.computeStartSlotAtEpoch(PQ_FORK_EPOCH).plus(1)));
    head = storageSystem.getChainHead();
    storageSystem.chainUpdater().setCurrentSlot(head.getSlot().plus(1));
    gossipValidationHelper =
        new GossipValidationHelper(
            spec,
            storageSystem.recentChainData(),
            storageSystem.getMetricsSystem(),
            leafCheckingVerifier);
    attestationValidator =
        new AttestationValidator(
            spec,
            AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.NOOP),
            gossipValidationHelper,
            Map.of());
    validator =
        new AggregateAttestationValidatorPq(
            spec, attestationValidator, gossipValidationHelper, false);
    waggleValidator =
        new AggregateAttestationValidatorPq(
            spec, attestationValidator, gossipValidationHelper, true);
  }

  @AfterEach
  void tearDown() {
    XmssConstants.enableXmssVerification();
  }

  @Test
  void acceptsAnAggregateFromAnAggregator() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    final ValidatableAttestation attestation = validatable(signed);

    assertThat(safeJoin(validator.validate(signed, attestation)).isAccept()).isTrue();
    // Fork choice and the pool take it as verified, with its proof
    assertThat(attestation.isValidIndexedAttestation()).isTrue();
    assertThat(attestation.getAggregateProof()).contains(signed.getMessage().getProof());
  }

  @Test
  void rejectsAValidatorOutsideTheAggregationCommittee() {
    final IntList aggregators = aggregationCommittee();
    final int outsider =
        IntStream.range(0, head.getState().getValidators().size())
            .filter(index -> !aggregators.contains(index))
            .findFirst()
            .orElseThrow();
    final SignedAggregateAndProofPq signed = signedAggregate(outsider, aggregatorLeaf());

    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isReject()).isTrue();
  }

  @Test
  void rejectsAnAggregatorSignatureAtAnotherLeaf() {
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf().plus(1));

    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isReject()).isTrue();
  }

  @Test
  void ignoresASecondAggregateFromTheSameAggregatorAndEpoch() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isAccept()).isTrue();

    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isIgnore()).isTrue();
  }

  @Test
  void recordsTheValidationStartOnlyPastTheCheapGates() {
    final List<TelemetryEvent> records = new ArrayList<>();
    PqMeasurement.start(
        new PqMeasurement.Context(
            "minimal",
            Bytes32.ZERO,
            UInt64.ZERO,
            Duration.ofSeconds(6),
            "test",
            Optional.empty(),
            Optional.empty(),
            Optional.empty()),
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return true;
          }

          @Override
          public TimePoint now() {
            return new TimePoint(
                "11111111-1111-4111-8111-111111111111",
                System.currentTimeMillis() * 1_000_000L,
                System.nanoTime());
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
        },
        PqMeasurementMetrics.NOOP);
    try {
      final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
      final PqMeasurement.AggregateAttempt first =
          PqMeasurement.aggregateReceived("topic", Bytes.of(1));
      first.submitted();
      first.dispatched();
      first.decoded(signed, vote(signed), new PqMeasurement.Sizes(1, 1, 1));
      first.validated(
          safeJoin(validator.validate(signed, validatable(signed))).isAccept()
              ? "accepted"
              : "rejected");
      // The same aggregate again, which the cheap gates ignore as a duplicate
      final SignedAggregateAndProofPq duplicate = signedAggregate(aggregator(), aggregatorLeaf());
      final PqMeasurement.AggregateAttempt second =
          PqMeasurement.aggregateReceived("topic", Bytes.of(2));
      second.submitted();
      second.dispatched();
      second.decoded(duplicate, vote(duplicate), new PqMeasurement.Sizes(1, 1, 1));
      assertThat(safeJoin(validator.validate(duplicate, validatable(duplicate))).isIgnore())
          .isTrue();
      second.validated("ignored");
    } finally {
      // Gives up on the accepted aggregate's pool insertion, recording it too
      PqMeasurement.stop();
    }

    final List<Map<String, Object>> processed =
        records.stream()
            .filter(record -> record.name().equals("pq.aggregate_processed"))
            .map(record -> (Map<String, Object>) new LinkedHashMap<String, Object>(record.data()))
            .toList();
    assertThat(processed).hasSize(2);
    final Map<String, Object> duplicate = processed.get(0);
    assertThat(duplicate)
        .containsEntry("started", Map.of("missing", "not_reached"))
        .containsEntry("decision_stage", "precheck")
        .containsEntry("reason", "duplicate");
    final Map<String, Object> accepted = processed.get(1);
    assertThat(accepted)
        .containsEntry("outcome", "accepted")
        .containsEntry("decision_stage", "validation")
        .containsEntry("pool_outcome", "unknown")
        .containsEntry("usable", Map.of("missing", "not_exposed"));
    assertThat(((Map<?, ?>) accepted.get("closed")).get("cause")).isEqualTo("interrupted");
    assertThat(accepted.get("started").toString()).contains("unix_ns", "mono_ns");
    assertThat(accepted).containsKey("proof_verify_ns");
    assertThat(duplicate).doesNotContainKey("proof_verify_ns");
    // Only validation past the cheap gates reads the committee
    assertThat(((Map<?, ?>) duplicate.get("vote")).get("committee"))
        .isEqualTo(Map.of("missing", "not_checked"));
    // An accepted aggregate's bitlist is as long as its committee
    final Map<?, ?> acceptedVote = (Map<?, ?>) accepted.get("vote");
    assertThat(acceptedVote.get("committee"))
        .isEqualTo(
            Map.of(
                "members",
                ((Map<?, ?>) acceptedVote.get("aggregation_bits")).get("bit_length"),
                "state_root",
                Map.of("missing", "not_exposed")));
  }

  private static PqMeasurement.Vote vote(final SignedAggregateAndProofPq signed) {
    return PqMeasurement.Vote.of(signed.getMessage().getAggregate());
  }

  @Test
  void anAggregateSignedInTheForksOwnWayIsVerifiedOverTheAggregateAndProof() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());

    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isAccept()).isTrue();

    assertThat(verifiedMessages).containsExactly(signingRoot(signed.getMessage()));
  }

  @Test
  void underFastProofBroadcastAnAggregateIsVerifiedOverItsHeader() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    final ValidatableAttestation attestation = validatable(signed);

    assertThat(safeJoin(waggleValidator.validate(signed, attestation)).isAccept()).isTrue();

    // The header is rebuilt from the proof, so the signature also vouches for the proof
    assertThat(verifiedMessages).containsExactly(signingRoot(header(signed).getMessage()));
    assertThat(attestation.isValidIndexedAttestation()).isTrue();
    assertThat(attestation.getAggregateProof()).contains(signed.getMessage().getProof());
  }

  @Test
  void aHeaderFromAnAggregatorIsAcceptedOnItsOwnAndMarksNothingAsSeen() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    final SignedAggregateHeader signedHeader = header(signed);

    assertThat(safeJoin(waggleValidator.validateHeader(signedHeader)).isAccept()).isTrue();
    assertThat(verifiedMessages).containsExactly(signingRoot(signedHeader.getMessage()));

    // The same header again, as a second peer's first chunk would bring it, is not a duplicate
    assertThat(safeJoin(waggleValidator.validateHeader(signedHeader)).isAccept()).isTrue();
  }

  @Test
  void aHeaderFromOutsideTheAggregationCommitteeIsRejected() {
    final IntList aggregators = aggregationCommittee();
    final int outsider =
        IntStream.range(0, head.getState().getValidators().size())
            .filter(index -> !aggregators.contains(index))
            .findFirst()
            .orElseThrow();

    assertThat(
            safeJoin(
                    waggleValidator.validateHeader(
                        header(signedAggregate(outsider, aggregatorLeaf()))))
                .isReject())
        .isTrue();
    // Rejected before its signature is looked at
    assertThat(verifiedMessages).isEmpty();
  }

  @Test
  void aHeaderSignedAtAnotherLeafIsRejected() {
    assertThat(
            safeJoin(
                    waggleValidator.validateHeader(
                        header(signedAggregate(aggregator(), aggregatorLeaf().plus(1)))))
                .isReject())
        .isTrue();
  }

  @Test
  void aCompletedAggregateIsNotVerifiedAgainAndIsThenSeen() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    assertThat(safeJoin(waggleValidator.validateHeader(header(signed))).isAccept()).isTrue();
    verifiedMessages.clear();
    final ValidatableAttestation attestation = validatable(signed);

    assertThat(safeJoin(waggleValidator.validateCompleted(signed, attestation)).isAccept())
        .isTrue();

    assertThat(verifiedMessages).isEmpty();
    assertThat(attestation.isValidIndexedAttestation()).isTrue();
    assertThat(attestation.getAggregateProof()).contains(signed.getMessage().getProof());
    // Now it is seen: the same aggregate, whole or completed again, is ignored
    assertThat(safeJoin(waggleValidator.validateCompleted(signed, validatable(signed))).isIgnore())
        .isTrue();
    assertThat(safeJoin(waggleValidator.validate(signed, validatable(signed))).isIgnore()).isTrue();
  }

  @Test
  void aSupersetIsKnownOnlyOnceAnAggregateIncludingEveryAttesterIsFullyValidated() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    final AttestationPq aggregate = signed.getMessage().getAggregate();
    // The committee of the minimal spec's head has a single member, so the subset has none
    final AttestationPq subset = withAttesters(aggregate);

    // A header that passed is not enough
    assertThat(safeJoin(waggleValidator.validateHeader(header(signed))).isAccept()).isTrue();
    assertThat(waggleValidator.isSupersetKnown(aggregate)).isFalse();
    assertThat(waggleValidator.isSupersetKnown(subset)).isFalse();

    assertThat(safeJoin(waggleValidator.validateCompleted(signed, validatable(signed))).isAccept())
        .isTrue();

    assertThat(waggleValidator.isSupersetKnown(aggregate)).isTrue();
    assertThat(waggleValidator.isSupersetKnown(subset)).isTrue();
  }

  @Test
  void aSupersetIsNotKnownOfAnAggregateWithOtherDataOrAnotherCommittee() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    final AttestationPq aggregate = signed.getMessage().getAggregate();
    assertThat(safeJoin(validator.validate(signed, validatable(signed))).isAccept()).isTrue();
    final AttestationPq otherData =
        signedAggregate(aggregator(), aggregatorLeaf(), farFutureTarget())
            .getMessage()
            .getAggregate();
    final AttestationPqSchema attestationSchema = pqAttestationSchemas().getAttestationSchema();
    final AttestationPq otherCommittee =
        attestationSchema.create(
            aggregate.getAggregationBits(),
            aggregate.getData(),
            attestationSchema
                .getCommitteeBitsSchema()
                .orElseThrow()
                .ofBits(COMMITTEE_INDEX.intValue() + 1));

    assertThat(validator.isSupersetKnown(aggregate)).isTrue();
    assertThat(validator.isSupersetKnown(otherData)).isFalse();
    assertThat(validator.isSupersetKnown(otherCommittee)).isFalse();
  }

  @Test
  void aHeaderWhoseTargetIsNotTheEpochOfItsSlotIsRejectedBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), farFutureTarget());

    assertThat(safeJoin(checked.validateHeader(header(signed))).isReject()).isTrue();

    // A peer could otherwise have the node advance a state to an epoch of its choosing
    verify(helper, never()).getHeadStateAtEpoch(any());
    verify(helper, never()).getStateForAttestationValidation(any());
  }

  @Test
  void aCompletedAggregateWhoseTargetIsNotTheEpochOfItsSlotIsRejectedBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), farFutureTarget());

    assertThat(safeJoin(checked.validateCompleted(signed, validatable(signed))).isReject())
        .isTrue();

    verify(helper, never()).getHeadStateAtEpoch(any());
    verify(helper, never()).getStateForAttestationValidation(any());
  }

  @Test
  void anAggregateWhoseTargetIsNotTheEpochOfItsSlotIsRejectedBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, false);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), farFutureTarget());

    assertThat(safeJoin(checked.validate(signed, validatable(signed))).isReject()).isTrue();

    verify(helper, never()).getStateForAttestationValidation(any());
  }

  @Test
  void anAggregateOfASlotFarAheadIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, false);
    // Slot and target moved ahead together, on the head block
    final UInt64 farSlot = head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), atSlot(farSlot));

    final InternalValidationResult result = safeJoin(checked.validate(signed, validatable(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    assertThat(result.getDescription()).hasValueSatisfying(d -> assertThat(d).contains("future"));
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @Test
  void aCompletedAggregateOfASlotFarAheadIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final UInt64 farSlot = head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), atSlot(farSlot));

    final InternalValidationResult result =
        safeJoin(checked.validateCompleted(signed, validatable(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @Test
  void aCompletedAggregateOfASlotFarBehindIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    storageSystem
        .chainUpdater()
        .setCurrentSlot(head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L));

    final InternalValidationResult result =
        safeJoin(checked.validateCompleted(signed, validatable(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    assertThat(result.getDescription())
        .hasValueSatisfying(d -> assertThat(d).contains("current or previous epoch"));
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void anAggregateSlotsEarlyIsSavedForItsSlot(final int slotsEarly) {
    // The clock is a slot past the head
    final UInt64 slot = head.getSlot().plus(1 + slotsEarly);
    final IntList aggregators =
        ((BeaconStateAccessorsPq) spec.atSlot(slot).beaconStateAccessors())
            .getAggregationCommittee(head.getState(), slot, COMMITTEE_INDEX);
    final SignedAggregateAndProofPq signed =
        signedAggregate(
            aggregators.getInt(0),
            gossipValidationHelper.computeXmssLeafIndex(slot, LEAF_OFFSET_AGGREGATE_AND_PROOF),
            atSlot(slot));

    final InternalValidationResult whole =
        safeJoin(validator.validate(signed, validatable(signed)));
    final InternalValidationResult completed =
        safeJoin(waggleValidator.validateCompleted(signed, validatable(signed)));

    assertThat(whole.isSaveForFuture()).describedAs(whole.toString()).isTrue();
    assertThat(completed.isSaveForFuture()).describedAs(completed.toString()).isTrue();
  }

  @Test
  void anAggregateOfASlotFarBehindIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, false);
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    storageSystem
        .chainUpdater()
        .setCurrentSlot(head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L));

    final InternalValidationResult result = safeJoin(checked.validate(signed, validatable(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @Test
  void aHeaderOfASlotFarAheadIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final UInt64 farSlot = head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L);
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), atSlot(farSlot));

    final InternalValidationResult result = safeJoin(checked.validateHeader(header(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @Test
  void aHeaderOfASlotFarBehindIsIgnoredBeforeAnyStateIsSelected() {
    final GossipValidationHelper helper = spy(gossipValidationHelper);
    final AggregateAttestationValidatorPq checked =
        new AggregateAttestationValidatorPq(spec, attestationValidator, helper, true);
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    storageSystem
        .chainUpdater()
        .setCurrentSlot(head.getSlot().plus(spec.getSlotsPerEpoch(head.getSlot()) * 1_000L));

    final InternalValidationResult result = safeJoin(checked.validateHeader(header(signed)));

    assertThat(result.isIgnore()).describedAs(result.toString()).isTrue();
    verify(helper, never()).getStateForAttestationValidation(any());
    verify(helper, never()).getHeadStateAtEpoch(any());
  }

  @Test
  void anAggregateOfTwoEpochsBackIsIgnoredWhenTheHeadStateCannotTellItsCommittees() {
    final SignedAggregateAndProofPq signed = signedAggregate(aggregator(), aggregatorLeaf());
    // The head moved two epochs on, and the clock is within its disparity of the epoch's start
    final UInt64 epoch = spec.computeEpochAtSlot(head.getSlot()).plus(2);
    final UInt64 epochStart = spec.computeStartSlotAtEpoch(epoch);
    storageSystem
        .chainUpdater()
        .updateBestBlock(storageSystem.chainUpdater().advanceChain(epochStart));
    storageSystem
        .chainUpdater()
        .setTimeMillis(
            spec.computeTimeMillisAtSlot(
                    epochStart, storageSystem.recentChainData().getGenesisTimeMillis())
                .plus(100));

    final SafeFuture<InternalValidationResult> header =
        waggleValidator.validateHeader(header(signed));
    final SafeFuture<InternalValidationResult> completed =
        waggleValidator.validateCompleted(signed, validatable(signed));

    assertThat(safeJoin(header).isIgnore()).describedAs(safeJoin(header).toString()).isTrue();
    assertThat(safeJoin(completed).isIgnore()).describedAs(safeJoin(completed).toString()).isTrue();
  }

  @Test
  void aHeaderIsCheckedAgainstTheHeadStateThoughTheBlockItVotesForIsNotImportedYet() {
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), votingForAnUnknownBlock());

    assertThat(safeJoin(waggleValidator.validateHeader(header(signed))).isAccept()).isTrue();
  }

  @Test
  void aCompletedAggregateVotingForABlockNotImportedYetIsVerifiedAndDeferred() {
    final SignedAggregateAndProofPq signed =
        signedAggregate(aggregator(), aggregatorLeaf(), votingForAnUnknownBlock());
    final ValidatableAttestation attestation = validatable(signed);

    final InternalValidationResult result =
        safeJoin(waggleValidator.validateCompleted(signed, attestation));

    // Kept for when the block is imported, as gossip keeps an attestation of an unknown block
    assertThat(result.isSaveForFuture()).describedAs(result.toString()).isTrue();
    assertThat(attestation.isValidIndexedAttestation()).isTrue();
    assertThat(attestation.getAggregateProof()).contains(signed.getMessage().getProof());
  }

  /** The attestation data of the head, voting for a block this node has not seen. */
  private AttestationData votingForAnUnknownBlock() {
    final AttestationData data = attestationData();
    return new AttestationData(
        data.getSlot(),
        data.getIndex(),
        Bytes32.fromHexString("0x1234"),
        data.getSource(),
        data.getTarget());
  }

  /** The attestation data of the head, moved to {@code slot} and the target to its epoch. */
  private AttestationData atSlot(final UInt64 slot) {
    final AttestationData data = attestationData();
    return new AttestationData(
        slot,
        data.getIndex(),
        data.getBeaconBlockRoot(),
        data.getSource(),
        new Checkpoint(spec.computeEpochAtSlot(slot), head.getRoot()));
  }

  /** The attestation data of the head, with a target far in the future on the head block. */
  private AttestationData farFutureTarget() {
    final AttestationData data = attestationData();
    return new AttestationData(
        data.getSlot(),
        data.getIndex(),
        data.getBeaconBlockRoot(),
        data.getSource(),
        new Checkpoint(data.getTarget().getEpoch().plus(1_000), head.getRoot()));
  }

  private AttestationData attestationData() {
    return spec.getGenericAttestationData(head.getSlot(), head.getState(), head, COMMITTEE_INDEX);
  }

  private SignedAggregateHeader header(final SignedAggregateAndProofPq signed) {
    final ProofBroadcastSchemas schemas =
        SchemaDefinitionsPq.required(spec.atSlot(head.getSlot()).getSchemaDefinitions())
            .getPqAttestationSchemas()
            .getProofBroadcastSchemas();
    final AggregateAndProofPq aggregateAndProof = signed.getMessage();
    return schemas
        .getSignedAggregateHeaderSchema()
        .create(
            schemas
                .getAggregateHeaderSchema()
                .create(
                    aggregateAndProof.getAggregatorIndex(),
                    aggregateAndProof.getAggregate(),
                    ProofChunks.computeProofChunksRoot(aggregateAndProof.getProof())),
            signed.getSignature());
  }

  private Bytes32 signingRoot(final Merkleizable message) {
    return Bytes32.wrap(
        spec.atSlot(head.getSlot())
            .miscHelpers()
            .computeSigningRoot(
                message,
                spec.getDomain(
                    Domain.AGGREGATE_AND_PROOF,
                    spec.computeEpochAtSlot(head.getSlot()),
                    head.getState().getFork(),
                    head.getState().getGenesisValidatorsRoot())));
  }

  private SignedAggregateAndProofPq signedAggregate(final int aggregator, final UInt64 leaf) {
    return signedAggregate(aggregator, leaf, attestationData());
  }

  private SignedAggregateAndProofPq signedAggregate(
      final int aggregator, final UInt64 leaf, final AttestationData data) {
    final int committeeSize =
        spec.getBeaconCommittee(head.getState(), head.getSlot(), COMMITTEE_INDEX).size();
    final AttestationPqSchema attestationSchema = pqAttestationSchemas().getAttestationSchema();
    final AttestationPq aggregate =
        attestationSchema.create(
            attestationSchema
                .getAggregationBitsSchema()
                .ofBits(committeeSize, IntStream.range(0, committeeSize).toArray()),
            data,
            attestationSchema
                .getCommitteeBitsSchema()
                .orElseThrow()
                .ofBits(COMMITTEE_INDEX.intValue()));
    return signedAggregate(aggregator, leaf, aggregate);
  }

  private SignedAggregateAndProofPq signedAggregate(
      final int aggregator, final UInt64 leaf, final AttestationPq aggregate) {
    final PqAttestationSchemas schemas = pqAttestationSchemas();
    return schemas
        .getSignedAggregateAndProofSchema()
        .create(
            schemas
                .getAggregateAndProofSchema()
                .create(UInt64.valueOf(aggregator), aggregate, Bytes.EMPTY),
            PqTestKeys.stubSignature(leaf).getBytes());
  }

  /** {@code aggregate} with only the attesters at {@code positions} in its committee. */
  private AttestationPq withAttesters(final AttestationPq aggregate, final int... positions) {
    final AttestationPqSchema attestationSchema = pqAttestationSchemas().getAttestationSchema();
    return attestationSchema.create(
        attestationSchema
            .getAggregationBitsSchema()
            .ofBits(aggregate.getAggregationBits().size(), positions),
        aggregate.getData(),
        aggregate.getCommitteeBitsRequired());
  }

  private PqAttestationSchemas pqAttestationSchemas() {
    return SchemaDefinitionsPq.required(spec.atSlot(head.getSlot()).getSchemaDefinitions())
        .getPqAttestationSchemas();
  }

  private ValidatableAttestation validatable(final SignedAggregateAndProofPq signed) {
    return ValidatableAttestation.from(spec, signed.getMessage().getAggregate());
  }

  private IntList aggregationCommittee() {
    return ((BeaconStateAccessorsPq) spec.atSlot(head.getSlot()).beaconStateAccessors())
        .getAggregationCommittee(head.getState(), head.getSlot(), COMMITTEE_INDEX);
  }

  private int aggregator() {
    return aggregationCommittee().getInt(0);
  }

  private UInt64 aggregatorLeaf() {
    return gossipValidationHelper.computeXmssLeafIndex(
        head.getSlot(), LEAF_OFFSET_AGGREGATE_AND_PROOF);
  }
}
