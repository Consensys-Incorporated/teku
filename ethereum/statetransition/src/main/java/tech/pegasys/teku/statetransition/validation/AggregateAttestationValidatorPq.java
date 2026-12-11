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

import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;
import static tech.pegasys.teku.spec.config.Constants.VALID_AGGREGATE_SET_SIZE;
import static tech.pegasys.teku.spec.config.Constants.VALID_ATTESTATION_DATA_SET_SIZE;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_AGGREGATE_AND_PROOF;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.ignore;
import static tech.pegasys.teku.statetransition.validation.InternalValidationResult.reject;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntConsumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.LimitedSet;
import tech.pegasys.teku.infrastructure.ssz.Merkleizable;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SignedAggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.ProofChunks;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.common.util.AttestationUtil.SlotInclusionGossipValidationResult;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.util.SeenAggregatesCache;
import tech.pegasys.teku.statetransition.validation.AggregateAttestationValidator.DataHashAndCommitteeIndex;

/**
 * Gossip validation of PQ aggregates (validate_beacon_aggregate_and_proof_gossip). A PQ aggregate
 * has no signature and no selection proof: its aggregator must be in the aggregation committee,
 * signs the AggregateAndProof with XMSS, and proves the attesters' signatures with the aggregate's
 * STARK proof.
 *
 * <p>The PQ checks run against the attestation's state first. The aggregate is then marked as a
 * verified indexed attestation and goes through {@link AttestationValidator}'s checks shared with
 * single attestations (epoch, target and finalized ancestry, payload status), which don't verify it
 * again.
 *
 * <p>Under fast proof broadcast an aggregate arrives in chunks, and the aggregator signs an {@link
 * AggregateHeader} that holds the root of the chunks in place of the proof. Validation then comes
 * in two parts: {@link #validateHeader} when the first chunk brings the header, which is what lets
 * a node forward chunks before it holds the proof, and {@link #validateCompleted} once every chunk
 * is in. {@link #validate} remains the whole of it, for an aggregate that arrives in one piece from
 * this node's validator client.
 *
 * <p>Both parts check the aggregate against the head state, as EIP-8529 has it, and not against the
 * state of the block it votes for: a node may not have imported that block yet. A completed
 * aggregate of such a block is then verified and kept for when the block is imported
 * (SAVE_FOR_FUTURE), as gossip keeps an attestation of a block not seen yet.
 */
public class AggregateAttestationValidatorPq {

  // Checks that only run once the aggregate is verified: the signature is already known valid
  private static final AsyncBLSSignatureVerifier ALREADY_VERIFIED =
      AsyncBLSSignatureVerifier.wrap(BLSSignatureVerifier.NOOP);

  private final Set<AggregatorIndexAndEpoch> receivedAggregatorIndexAndEpochs =
      LimitedSet.createSynchronizedLRU(VALID_AGGREGATE_SET_SIZE);
  private final SeenAggregatesCache<DataHashAndCommitteeIndex> seenAggregationBits =
      new SeenAggregatesCache<>(VALID_ATTESTATION_DATA_SET_SIZE);
  private final Spec spec;
  private final AttestationValidator attestationValidator;
  private final GossipValidationHelper gossipValidationHelper;
  private final boolean waggleAggregatesEnabled;

  /** What is left to check of the aggregator's signature. */
  private enum SignatureCheck {
    /** The signature is over the {@code AggregateAndProof}, as in the PQ fork. */
    OVER_AGGREGATE_AND_PROOF,
    /** The signature is over the {@link AggregateHeader}, as under fast proof broadcast. */
    OVER_HEADER,
    /** {@link #validateHeader} verified it when the header arrived. */
    ALREADY_VERIFIED
  }

  /**
   * @param waggleAggregatesEnabled fast proof broadcast is on: aggregators sign the header
   */
  public AggregateAttestationValidatorPq(
      final Spec spec,
      final AttestationValidator attestationValidator,
      final GossipValidationHelper gossipValidationHelper,
      final boolean waggleAggregatesEnabled) {
    this.spec = spec;
    this.attestationValidator = attestationValidator;
    this.gossipValidationHelper = gossipValidationHelper;
    this.waggleAggregatesEnabled = waggleAggregatesEnabled;
  }

  /**
   * Validates {@code signedAggregate}. On acceptance, {@code attestation} (built from the
   * aggregate) holds the verified indexed attestation and the aggregate's proof.
   */
  public SafeFuture<InternalValidationResult> validate(
      final SignedAggregateAndProofPq signedAggregate, final ValidatableAttestation attestation) {
    return validate(
        signedAggregate,
        attestation,
        waggleAggregatesEnabled
            ? SignatureCheck.OVER_HEADER
            : SignatureCheck.OVER_AGGREGATE_AND_PROOF);
  }

  /**
   * Fast proof broadcast: validates an aggregate once all its chunks are in. Its header passed
   * {@link #validateHeader} and the caller checked that the reassembled proof has the header's
   * {@code proof_chunks_root}, so the signature is not verified again. This is where the proof is
   * verified, and where the aggregate is marked as seen.
   *
   * @param signedAggregate the header's fields and signature, with the reassembled proof
   */
  public SafeFuture<InternalValidationResult> validateCompleted(
      final SignedAggregateAndProofPq signedAggregate, final ValidatableAttestation attestation) {
    return validate(signedAggregate, attestation, SignatureCheck.ALREADY_VERIFIED);
  }

  /**
   * Whether a valid aggregate with the attestation data and committee of {@code aggregate} was seen
   * whose aggregation bits include all of its own, so that the gossip validation would ignore it.
   * Only aggregates that passed every check count. It marks nothing as seen, and is safe to call
   * from any thread.
   */
  public boolean isSupersetKnown(final AttestationPq aggregate) {
    return seenAggregationBits.isAlreadySeen(
        DataHashAndCommitteeIndex.from(aggregate), aggregate.getAggregationBits());
  }

  /**
   * Fast proof broadcast: what can be checked of an aggregate with its header alone, before any of
   * its proof is trusted: that it is well formed, and signed by one of its committee's aggregators.
   * Nothing is marked as seen: that waits for {@link #validateCompleted}.
   */
  public SafeFuture<InternalValidationResult> validateHeader(
      final SignedAggregateHeader signedHeader) {
    final AggregateHeader header = signedHeader.getMessage();
    final AttestationPq aggregate = header.getAggregate();
    final AttestationData data = aggregate.getData();

    // [REJECT] Exactly one committee is specified by the committee bits
    if (aggregate.getCommitteeBitsRequired().getBitCount() != 1) {
      return completedFuture(reject("Aggregate committee bits must specify exactly one committee"));
    }
    // [REJECT] The data index is 0 or 1
    if (data.getIndex().isGreaterThan(UInt64.ONE)) {
      return completedFuture(reject("Attestation data index must be 0 or 1"));
    }
    if (!isTargetEpochOfSlot(data)) {
      return completedFuture(reject("Attestation epoch does not match target epoch"));
    }
    final Optional<InternalValidationResult> outsideSlotWindow = checkSlotWindow(aggregate);
    if (outsideSlotWindow.isPresent()) {
      return completedFuture(outsideSlotWindow.get());
    }
    return gossipValidationHelper
        .getHeadStateAtEpoch(data.getTarget().getEpoch())
        .thenApply(
            maybeState -> {
              if (maybeState.isEmpty()) {
                return ignore("No state to validate the aggregate header against");
              }
              final BeaconState state = maybeState.get();
              final InternalValidationResult result =
                  validateAggregator(
                      state, header.getAggregatorIndex(), aggregate, committeeSize -> {});
              if (!result.isAccept()) {
                return result;
              }
              // [REJECT] The aggregator signature is valid, with the header as the signed message
              return isAggregatorSignatureValid(
                      state, header, header.getAggregatorIndex(), data, signedHeader.getSignature())
                  ? InternalValidationResult.ACCEPT
                  : reject("Aggregator signature is invalid");
            });
  }

  private SafeFuture<InternalValidationResult> validate(
      final SignedAggregateAndProofPq signedAggregate,
      final ValidatableAttestation attestation,
      final SignatureCheck signatureCheck) {
    final AggregateAndProofPq aggregateAndProof = signedAggregate.getMessage();
    final AttestationPq aggregate = aggregateAndProof.getAggregate();
    final AttestationData data = aggregate.getData();

    // [REJECT] Exactly one committee is specified by the committee bits
    if (aggregate.getCommitteeBitsRequired().getBitCount() != 1) {
      return completedFuture(reject("Aggregate committee bits must specify exactly one committee"));
    }
    if (!isTargetEpochOfSlot(data)) {
      return completedFuture(reject("Attestation epoch does not match target epoch"));
    }
    final Optional<InternalValidationResult> outsideSlotWindow = checkSlotWindow(aggregate);
    if (outsideSlotWindow.isPresent()) {
      return completedFuture(outsideSlotWindow.get());
    }

    // [IGNORE] A valid aggregate with a superset of aggregation bits has not already been seen
    final DataHashAndCommitteeIndex dataKey = DataHashAndCommitteeIndex.from(aggregate);
    final SszBitlist aggregationBits = aggregate.getAggregationBits();
    if (seenAggregationBits.isAlreadySeen(dataKey, aggregationBits)) {
      return completedFuture(ignore("Ignoring duplicate aggregate based on aggregation bits"));
    }
    // [IGNORE] This is the first valid aggregate for this epoch and aggregator
    final AggregatorIndexAndEpoch aggregatorIndexAndEpoch =
        new AggregatorIndexAndEpoch(
            aggregateAndProof.getAggregatorIndex(), data.getTarget().getEpoch());
    if (receivedAggregatorIndexAndEpochs.contains(aggregatorIndexAndEpoch)) {
      return completedFuture(ignore("Ignoring duplicate aggregate"));
    }

    // Past the cheap gates: the state checks and cryptography follow
    PqMeasurement.aggregateValidationStarted(signedAggregate);
    // A completed aggregate is checked against the state its header was checked against
    final SafeFuture<Optional<BeaconState>> stateToValidate =
        signatureCheck == SignatureCheck.ALREADY_VERIFIED
            ? gossipValidationHelper.getHeadStateAtEpoch(data.getTarget().getEpoch())
            : gossipValidationHelper.getStateForAttestationValidation(data);
    return stateToValidate
        .thenCompose(
            maybeState -> {
              if (maybeState.isEmpty()) {
                PqMeasurement.aggregateStateMissing(signedAggregate);
                return completedFuture(ignore("No state to validate the aggregate against"));
              }
              final InternalValidationResult pqResult =
                  validateAgainstState(
                      signedAggregate, attestation, maybeState.get(), signatureCheck);
              if (!pqResult.isAccept()) {
                return completedFuture(pqResult);
              }
              return attestationValidator
                  .singleOrAggregateAttestationChecks(
                      ALREADY_VERIFIED, attestation, OptionalInt.empty())
                  .thenApply(InternalValidationResultWithState::getResult);
            })
        .thenApply(
            result -> {
              if (!result.isAccept()) {
                return result;
              }
              // Mark as seen only once fully validated, so a concurrent duplicate is ignored
              if (!receivedAggregatorIndexAndEpochs.add(aggregatorIndexAndEpoch)) {
                return ignore("Ignoring duplicate aggregate");
              }
              if (!seenAggregationBits.add(dataKey, aggregationBits)) {
                return ignore("Ignoring duplicate aggregate based on aggregation bits");
              }
              attestation.setAcceptedAsGossip();
              return result;
            });
  }

  private InternalValidationResult validateAgainstState(
      final SignedAggregateAndProofPq signedAggregate,
      final ValidatableAttestation attestation,
      final BeaconState state,
      final SignatureCheck signatureCheck) {
    final AggregateAndProofPq aggregateAndProof = signedAggregate.getMessage();
    final AttestationPq aggregate = aggregateAndProof.getAggregate();
    final AttestationData data = aggregate.getData();
    final AttestationUtilPq attestationUtil =
        (AttestationUtilPq) spec.atSlot(data.getSlot()).getAttestationUtil();

    final InternalValidationResult aggregatorResult =
        validateAggregator(
            state,
            aggregateAndProof.getAggregatorIndex(),
            aggregate,
            committeeSize -> PqMeasurement.aggregateCommittee(signedAggregate, committeeSize));
    if (!aggregatorResult.isAccept()) {
      return aggregatorResult;
    }
    // [REJECT] The aggregator signature is valid
    final Bytes proof = aggregateAndProof.getProof();
    final boolean signatureValid =
        switch (signatureCheck) {
          case OVER_AGGREGATE_AND_PROOF ->
              isAggregatorSignatureValid(
                  state,
                  aggregateAndProof,
                  aggregateAndProof.getAggregatorIndex(),
                  data,
                  signedAggregate.getSignature());
          // The header is rebuilt from the proof, so a valid signature also shows that this is
          // the proof the aggregator committed to
          case OVER_HEADER ->
              isAggregatorSignatureValid(
                  state,
                  SchemaDefinitionsPq.required(spec.atSlot(data.getSlot()).getSchemaDefinitions())
                      .getPqAttestationSchemas()
                      .getProofBroadcastSchemas()
                      .getAggregateHeaderSchema()
                      .create(
                          aggregateAndProof.getAggregatorIndex(),
                          aggregate,
                          ProofChunks.computeProofChunksRoot(proof)),
                  aggregateAndProof.getAggregatorIndex(),
                  data,
                  signedAggregate.getSignature());
          case ALREADY_VERIFIED -> true;
        };
    if (!signatureValid) {
      return reject("Aggregator signature is invalid");
    }
    // [REJECT] The aggregate stark is valid
    if (!PqMeasurement.timeAggregateProofVerification(
        signedAggregate,
        () -> attestationUtil.isValidAggregateProof(state, aggregate, proof).isSuccessful())) {
      return reject("Aggregate proof is invalid");
    }
    attestation.setAggregateProof(proof);
    attestation.setIndexedAttestation(attestationUtil.getIndexedAttestation(state, aggregate));
    attestation.saveCommitteeShufflingSeedAndCommitteesSize(state);
    attestation.setValidIndexedAttestation();
    return InternalValidationResult.ACCEPT;
  }

  /**
   * [IGNORE] Not from a future slot beyond the clock disparity, and of the current or previous
   * epoch. Checked before any state is selected, as the state follows the slot. One about to start
   * is inside: it is verified and kept for its slot (SAVE_FOR_FUTURE) by the checks shared with
   * single attestations.
   */
  private Optional<InternalValidationResult> checkSlotWindow(final AttestationPq aggregate) {
    final UInt64 slot = aggregate.getData().getSlot();
    return spec.atSlot(slot)
        .getAttestationUtil()
        .performSlotInclusionGossipValidation(
            aggregate,
            gossipValidationHelper.getGenesisTime(),
            gossipValidationHelper.getCurrentTimeMillis())
        .filter(result -> result == SlotInclusionGossipValidationResult.IGNORE)
        .map(
            __ ->
                gossipValidationHelper.isSlotFromFuture(slot)
                    ? ignore("Aggregate is from a future slot")
                    : ignore("Aggregate is not from the current or previous epoch"));
  }

  /**
   * [REJECT] The aggregate attestation's epoch matches its target. Checked before any state is
   * selected: the state is chosen by the target epoch, and a target far ahead would have the node
   * advance a state that far.
   */
  private boolean isTargetEpochOfSlot(final AttestationData data) {
    return data.getTarget().getEpoch().equals(spec.computeEpochAtSlot(data.getSlot()));
  }

  /**
   * The checks of the aggregator against {@code state}. A state that cannot tell the committees of
   * the slot, as the head state of an epoch that started less than the clock disparity ago for an
   * aggregate of two epochs back, says nothing about the aggregate: it is ignored.
   */
  private InternalValidationResult validateAggregator(
      final BeaconState state,
      final UInt64 aggregatorIndex,
      final AttestationPq aggregate,
      final IntConsumer committeeSize) {
    try {
      return checkAggregator(state, aggregatorIndex, aggregate, committeeSize);
    } catch (final IllegalArgumentException e) {
      return ignore(
          "The state cannot tell the committees of slot %s: %s",
          aggregate.getData().getSlot(), e.getMessage());
    }
  }

  /**
   * The checks on an aggregate and its aggregator that need neither signature nor proof, once its
   * target epoch is known to be the epoch of its slot.
   *
   * @param committeeSize told the size of the aggregate's committee once it is read
   */
  private InternalValidationResult checkAggregator(
      final BeaconState state,
      final UInt64 aggregatorIndex,
      final AttestationPq aggregate,
      final IntConsumer committeeSize) {
    final AttestationData data = aggregate.getData();
    final UInt64 committeeIndex = aggregate.getFirstCommitteeIndex();
    final AttestationUtilPq attestationUtil =
        (AttestationUtilPq) spec.atSlot(data.getSlot()).getAttestationUtil();

    // [REJECT] The committee index is within the expected range
    if (committeeIndex.isGreaterThanOrEqualTo(
        spec.getCommitteeCountPerSlot(state, data.getTarget().getEpoch()))) {
      return reject("Committee index %s is out of range", committeeIndex);
    }
    // [REJECT] The number of aggregation bits matches the committee size
    final IntList committee = spec.getBeaconCommittee(state, data.getSlot(), committeeIndex);
    committeeSize.accept(committee.size());
    if (aggregate.getAggregationBits().size() != committee.size()) {
      return reject(
          "Aggregation bits length %s does not match committee size %s",
          aggregate.getAggregationBits().size(), committee.size());
    }
    // [REJECT] The aggregate attestation has participants
    if (aggregate.getAggregationBits().getBitCount() < 1) {
      return reject("Aggregate has no participants");
    }
    // [REJECT] The validator is one of the committee's aggregators
    if (!attestationUtil.isAggregator(state, data.getSlot(), committeeIndex, aggregatorIndex)) {
      return reject("Validator is not selected as aggregator");
    }
    return InternalValidationResult.ACCEPT;
  }

  /** Whether the aggregator signed {@code message} at its aggregate leaf of the slot. */
  private boolean isAggregatorSignatureValid(
      final BeaconState state,
      final Merkleizable message,
      final UInt64 aggregatorIndex,
      final AttestationData data,
      final Bytes signature) {
    final Bytes32 domain =
        spec.getDomain(
            Domain.AGGREGATE_AND_PROOF,
            data.getTarget().getEpoch(),
            state.getFork(),
            state.getGenesisValidatorsRoot());
    return gossipValidationHelper.isXmssSignatureValidWithRespectToValidatorIndex(
        spec.atSlot(data.getSlot()).miscHelpers().computeSigningRoot(message, domain),
        aggregatorIndex,
        gossipValidationHelper.computeXmssLeafIndex(
            data.getSlot(), LEAF_OFFSET_AGGREGATE_AND_PROOF),
        signature,
        state);
  }

  private record AggregatorIndexAndEpoch(UInt64 aggregatorIndex, UInt64 epoch) {}
}
