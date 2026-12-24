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

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult;
import tech.pegasys.teku.spec.logic.common.operations.validation.AttestationDataValidator;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.common.util.AttestationUtil;
import tech.pegasys.teku.spec.logic.versions.gloas.util.AttestationUtilGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * PQ's attestations carry one leanXMSS signature for each attester, in the order of their validator
 * indices (EIP-8530). An indexed attestation keeps its indices sorted, so that each signature
 * stands next to its signer's index.
 */
public class AttestationUtilPq extends AttestationUtilGloas {

  private final SpecConfigPq specConfigPq;
  private final SchemaDefinitionsPq schemaDefinitionsPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;
  private final AttestationDataValidator attestationDataValidator;

  public AttestationUtilPq(
      final SpecConfigPq specConfig,
      final SchemaDefinitionsPq schemaDefinitions,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final MiscHelpersPq miscHelpers,
      final AttestationDataValidator attestationDataValidator) {
    super(specConfig, schemaDefinitions, beaconStateAccessors, miscHelpers);
    this.specConfigPq = specConfig;
    this.schemaDefinitionsPq = schemaDefinitions;
    this.beaconStateAccessorsPq = beaconStateAccessors;
    this.attestationDataValidator = attestationDataValidator;
  }

  public static AttestationUtilPq required(final AttestationUtil attestationUtil) {
    checkArgument(
        attestationUtil instanceof AttestationUtilPq,
        "Expected the PQ attestation util but got %s",
        attestationUtil.getClass().getSimpleName());
    return (AttestationUtilPq) attestationUtil;
  }

  // get_indexed_attestation
  @Override
  public IndexedAttestationLight getIndexedAttestation(
      final BeaconState state, final Attestation attestation) {
    if (attestation.isSingleAttestation()) {
      final SingleAttestation singleAttestation = attestation.toSingleAttestationRequired();
      return IndexedAttestationLight.xmssSigned(
          List.of(singleAttestation.getValidatorIndexRequired()),
          singleAttestation.getData(),
          List.of(singleAttestation.getXmssSignature()));
    }
    return IndexedAttestationLight.xmssSigned(
        getAttestingIndices(state, attestation).stream().sorted().toList(),
        attestation.getData(),
        attestation.getXmssSignatures());
  }

  /**
   * A {@code SingleAttestation} from gossip is valid if its attester is in its committee and its
   * XMSS signature verifies (validate_beacon_attestation_gossip, is_valid_single_attestation_for_
   * block). It is then kept in the aggregated form of one attester, with its one signature.
   * Aggregated attestations take the common path, which verifies each attester's signature.
   */
  @Override
  public SafeFuture<AttestationProcessingResult> isValidIndexedAttestationAsync(
      final Fork fork,
      final BeaconState state,
      final ValidatableAttestation attestation,
      final AsyncBLSSignatureVerifier signatureVerifier) {
    if (!attestation.getAttestation().isSingleAttestation()) {
      return super.isValidIndexedAttestationAsync(fork, state, attestation, signatureVerifier);
    }
    final SingleAttestation singleAttestation =
        attestation.getAttestation().toSingleAttestationRequired();
    final IntList committee =
        beaconStateAccessors.getBeaconCommittee(
            state,
            singleAttestation.getData().getSlot(),
            singleAttestation.getFirstCommitteeIndex());
    final UInt64 attesterIndex = singleAttestation.getValidatorIndexRequired();
    final int committeePosition =
        attesterIndex.isLessThan(Integer.MAX_VALUE)
            ? committee.indexOf(attesterIndex.intValue())
            : -1;
    if (committeePosition < 0) {
      return completedFuture(
          AttestationProcessingResult.invalid(
              "Attester "
                  + attesterIndex
                  + " is not a member of committee "
                  + singleAttestation.getFirstCommitteeIndex()));
    }
    final IndexedAttestationLight indexedAttestation =
        getIndexedAttestation(state, singleAttestation);
    final AttestationProcessingResult result =
        isValidIndexedAttestation(
            fork, state, indexedAttestation, specConfigPq.getXmssSignatureVerifier());
    if (result.isSuccessful()) {
      attestation.convertToAggregatedFormatFromSingleAttestation(
          toAggregatedForm(singleAttestation, committee.size(), committeePosition));
      attestation.saveCommitteeShufflingSeedAndCommitteesSize(state);
      attestation.setIndexedAttestation(indexedAttestation);
      attestation.setValidIndexedAttestation();
    }
    return completedFuture(result);
  }

  @Override
  public Attestation convertSingleAttestationToAggregated(
      final BeaconState state, final SingleAttestation singleAttestation) {
    final IntList committee =
        beaconStateAccessors.getBeaconCommittee(
            state,
            singleAttestation.getData().getSlot(),
            singleAttestation.getFirstCommitteeIndex());
    final int committeePosition =
        committee.indexOf(singleAttestation.getValidatorIndexRequired().intValue());
    checkArgument(
        committeePosition >= 0,
        "Validator index %s is not part of the committee %s",
        singleAttestation.getValidatorIndexRequired(),
        singleAttestation.getFirstCommitteeIndex());
    return toAggregatedForm(singleAttestation, committee.size(), committeePosition);
  }

  /** compute_attestation_from_group for a group of one. */
  private AttestationPq toAggregatedForm(
      final SingleAttestation singleAttestation,
      final int committeeSize,
      final int committeePosition) {
    final AttestationPqSchema schema =
        (AttestationPqSchema) (AttestationSchema<?>) schemaDefinitionsPq.getAttestationSchema();
    return schema.create(
        schema.getAggregationBitsSchema().ofBits(committeeSize, committeePosition),
        singleAttestation.getData(),
        List.of(singleAttestation.getXmssSignature()),
        schema
            .getCommitteeBitsSchema()
            .orElseThrow()
            .ofBits(singleAttestation.getFirstCommitteeIndex().intValue()));
  }

  /**
   * is_valid_single_attestation_for_block: a block on {@code state} can include {@code
   * singleAttestation}. Its data meets the conditions of attestation processing, its attester is in
   * its committee in {@code state}, and its signature verifies against its public key in {@code
   * state}.
   */
  public boolean isValidSingleAttestationForBlock(
      final BeaconState state, final SingleAttestation singleAttestation) {
    final AttestationData data = singleAttestation.getData();
    if (attestationDataValidator.validate(state.getFork(), state, data).isPresent()) {
      return false;
    }
    if (beaconStateAccessorsPq.isAttestationSameSlot(state, data) && !data.getIndex().isZero()) {
      return false;
    }
    final UInt64 committeeIndex = singleAttestation.getFirstCommitteeIndex();
    final UInt64 attesterIndex = singleAttestation.getValidatorIndexRequired();
    if (committeeIndex.isGreaterThanOrEqualTo(
        beaconStateAccessors.getCommitteeCountPerSlot(state, data.getTarget().getEpoch()))) {
      return false;
    }
    if (!attesterIndex.isLessThan(Integer.MAX_VALUE)
        || !beaconStateAccessors
            .getBeaconCommittee(state, data.getSlot(), committeeIndex)
            .contains(attesterIndex.intValue())) {
      return false;
    }
    final Bytes32 domain =
        beaconStateAccessors.getDomain(
            Domain.BEACON_ATTESTER,
            data.getTarget().getEpoch(),
            state.getFork(),
            state.getGenesisValidatorsRoot());
    return specConfigPq
        .getXmssSignatureVerifier()
        .verify(
            state.getValidators().get(attesterIndex.intValue()).getXmssPublicKey(),
            miscHelpers.computeSigningRoot(data, domain),
            singleAttestation.getXmssSignature());
  }

  /**
   * group_single_attestations: the valid {@code singleAttestations} grouped by data, in order of
   * the first single attestation with each data, keeping the first single attestation of each
   * attester for each data, within {@code signatureBudget} signatures, {@code
   * MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK} of them of the orbit, and {@code
   * MAX_ATTESTATIONS_IZAR} attestations.
   */
  public List<List<SingleAttestation>> groupSingleAttestations(
      final BeaconState state,
      final List<SingleAttestation> singleAttestations,
      final long signatureBudget) {
    return groupSingleAttestationsCounted(state, singleAttestations, signatureBudget).groups();
  }

  /**
   * As {@link #groupSingleAttestations}, with the counts it keeps as it goes. A single attestation
   * is eligible once it passes is_valid_single_attestation_for_block, whether or not the orbit,
   * attestation or signature limits then leave it out; the pool supplies one single attestation per
   * attester and data, so the duplicate check leaves none out. Single attestations after the
   * signature budget is spent are not examined.
   */
  public SingleAttestationGrouping groupSingleAttestationsCounted(
      final BeaconState state,
      final List<SingleAttestation> singleAttestations,
      final long signatureBudget) {
    final Map<Bytes32, List<SingleAttestation>> groups = new LinkedHashMap<>();
    final Map<Bytes32, Set<UInt64>> attesters = new HashMap<>();
    final Map<UInt64, IntSet> orbitByEpoch = new HashMap<>();
    final int maxOrbitSignatures = specConfigPq.getMaxOrbitAttestationSignaturesPerBlock();
    long signatureCount = 0;
    long orbitSignatureCount = 0;
    long eligibleCore = 0;
    long eligibleOrbit = 0;
    boolean examinedAll = true;
    for (final SingleAttestation singleAttestation : singleAttestations) {
      if (signatureCount == signatureBudget) {
        examinedAll = false;
        break;
      }
      if (!isValidSingleAttestationForBlock(state, singleAttestation)) {
        continue;
      }
      final UInt64 epoch = miscHelpers.computeEpochAtSlot(singleAttestation.getData().getSlot());
      final boolean isOrbit =
          orbitByEpoch
              .computeIfAbsent(epoch, e -> beaconStateAccessorsPq.getOrbitIndices(state, e))
              .contains(singleAttestation.getValidatorIndexRequired().intValue());
      if (isOrbit) {
        eligibleOrbit++;
      } else {
        eligibleCore++;
      }
      if (isOrbit && orbitSignatureCount == maxOrbitSignatures) {
        continue;
      }
      final Bytes32 dataRoot = singleAttestation.getData().hashTreeRoot();
      if (!groups.containsKey(dataRoot)) {
        if (groups.size() == specConfigPq.getMaxAttestationsIzar()) {
          continue;
        }
        groups.put(dataRoot, new ArrayList<>());
        attesters.put(dataRoot, new HashSet<>());
      }
      if (attesters.get(dataRoot).add(singleAttestation.getValidatorIndexRequired())) {
        groups.get(dataRoot).add(singleAttestation);
        signatureCount++;
        if (isOrbit) {
          orbitSignatureCount++;
        }
      }
    }
    return new SingleAttestationGrouping(
        List.copyOf(groups.values()),
        eligibleCore,
        eligibleOrbit,
        examinedAll,
        signatureCount - orbitSignatureCount,
        orbitSignatureCount);
  }

  /**
   * compute_attestation_from_group: the attestation that {@code group}, single attestations with
   * the same data from distinct attesters, makes up. Its bits follow committee order across the
   * committees in increasing order, and its signatures the order of the attester indices.
   */
  public Attestation computeAttestationFromGroup(
      final BeaconState state, final List<SingleAttestation> group) {
    final AttestationData data = group.getFirst().getData();
    final List<UInt64> committeeIndices =
        group.stream().map(SingleAttestation::getFirstCommitteeIndex).distinct().sorted().toList();
    final Set<Integer> attesterIndices =
        group.stream()
            .map(single -> single.getValidatorIndexRequired().intValue())
            .collect(Collectors.toSet());

    final IntList setBits = new IntArrayList();
    int bitCount = 0;
    for (final UInt64 committeeIndex : committeeIndices) {
      final IntList committee =
          beaconStateAccessors.getBeaconCommittee(state, data.getSlot(), committeeIndex);
      for (int position = 0; position < committee.size(); position++) {
        if (attesterIndices.contains(committee.getInt(position))) {
          setBits.add(bitCount + position);
        }
      }
      bitCount += committee.size();
    }

    final List<XmssSignature> signatures =
        group.stream()
            .sorted(Comparator.comparing(SingleAttestation::getValidatorIndexRequired))
            .map(SingleAttestation::getXmssSignature)
            .toList();

    final AttestationPqSchema schema =
        (AttestationPqSchema) (AttestationSchema<?>) schemaDefinitionsPq.getAttestationSchema();
    return schema.create(
        schema.getAggregationBitsSchema().ofBits(bitCount, setBits.toIntArray()),
        data,
        signatures,
        schema
            .getCommitteeBitsSchema()
            .orElseThrow()
            .ofBits(committeeIndices.stream().mapToInt(UInt64::intValue).toArray()));
  }

  /**
   * compute_block_attestations: the attestations that {@code singleAttestations} make up, in order
   * of the first single attestation with each data, within the signatures that {@code
   * attesterSlashings}, the block's attester slashings, leave.
   */
  public List<Attestation> computeBlockAttestations(
      final BeaconState state,
      final List<SingleAttestation> singleAttestations,
      final Iterable<AttesterSlashing> attesterSlashings) {
    return computeBlockAttestationsCounted(state, singleAttestations, attesterSlashings)
        .attestations();
  }

  /** As {@link #computeBlockAttestations}, with the budget it packed within and its counts. */
  public BlockAttestations computeBlockAttestationsCounted(
      final BeaconState state,
      final List<SingleAttestation> singleAttestations,
      final Iterable<AttesterSlashing> attesterSlashings) {
    final long slashingSignatureCount =
        BeaconStateAccessorsPq.getAttesterSlashingSignatureCount(attesterSlashings);
    checkArgument(
        slashingSignatureCount <= specConfigPq.getMaxAttestationSignaturesPerBlock(),
        "Attester slashings carry %s signatures, more than a block holds",
        slashingSignatureCount);
    final long signatureBudget =
        specConfigPq.getMaxAttestationSignaturesPerBlock() - slashingSignatureCount;
    final SingleAttestationGrouping grouping =
        groupSingleAttestationsCounted(state, singleAttestations, signatureBudget);
    final List<Attestation> attestations =
        grouping.groups().stream().map(group -> computeAttestationFromGroup(state, group)).toList();
    return new BlockAttestations(attestations, grouping, slashingSignatureCount, signatureBudget);
  }

  /**
   * What group_single_attestations kept, and its counts: single attestations it found eligible and
   * the signatures it selected, each split into core and orbit by the target epoch's orbit, and
   * whether it examined every single attestation it was given.
   */
  public record SingleAttestationGrouping(
      List<List<SingleAttestation>> groups,
      long eligibleCore,
      long eligibleOrbit,
      boolean examinedAll,
      long selectedCore,
      long selectedOrbit) {}

  /**
   * compute_block_attestations' attestations, the grouping they came from, the signatures the
   * block's attester slashings carry and the signature budget they left.
   */
  public record BlockAttestations(
      List<Attestation> attestations,
      SingleAttestationGrouping grouping,
      long attesterSlashingSignatures,
      long signatureBudget) {}

  /**
   * The attester slashings that {@code indices}, indices that both attestations of {@code
   * attesterSlashing} share, make up, in index order, with at most {@code maxIndices} indices each
   * (validator.md, Attester slashings). Each attesting index carries its own signature, so any
   * subset of the shared indices is itself a valid attester slashing.
   */
  public List<AttesterSlashing> splitAttesterSlashing(
      final AttesterSlashing attesterSlashing,
      final Collection<UInt64> indices,
      final int maxIndices) {
    checkArgument(maxIndices > 0, "An attester slashing needs room for one index");
    final Set<UInt64> sharedIndices = attesterSlashing.getIntersectingValidatorIndices();
    checkArgument(
        sharedIndices.containsAll(indices),
        "Indices %s are not all shared by both attestations",
        indices);
    final List<UInt64> sortedIndices = indices.stream().distinct().sorted().toList();
    final List<AttesterSlashing> slashings = new ArrayList<>();
    for (int start = 0; start < sortedIndices.size(); start += maxIndices) {
      final List<UInt64> part =
          sortedIndices.subList(start, Math.min(start + maxIndices, sortedIndices.size()));
      slashings.add(
          schemaDefinitionsPq
              .getAttesterSlashingSchema()
              .create(
                  keepIndices(attesterSlashing.getAttestation1(), part),
                  keepIndices(attesterSlashing.getAttestation2(), part)));
    }
    return slashings;
  }

  /** The indexed attestation of {@code indices}, each with its own signature. */
  private IndexedAttestation keepIndices(
      final IndexedAttestation indexedAttestation, final List<UInt64> indices) {
    final List<UInt64> attestingIndices = indexedAttestation.getAttestingIndices().asListUnboxed();
    final List<XmssSignature> signatures = indexedAttestation.getXmssSignatures();
    final Map<UInt64, XmssSignature> signatureByIndex = new HashMap<>();
    for (int i = 0; i < attestingIndices.size(); i++) {
      signatureByIndex.put(attestingIndices.get(i), signatures.get(i));
    }
    final IndexedAttestationSchema schema = indexedAttestation.getSchema();
    return schema.create(
        schema.getAttestingIndicesSchema().of(indices),
        indexedAttestation.getData(),
        indices.stream().map(signatureByIndex::get).toList());
  }

  @Override
  public AttestationProcessingResult isValidIndexedAttestation(
      final Fork fork,
      final BeaconState state,
      final IndexedAttestationLight indexedAttestation,
      final BLSSignatureVerifier signatureVerifier) {
    return isValidIndexedAttestation(
        fork,
        state,
        indexedAttestation,
        XmssVerifiers.forBlsVerifier(specConfigPq, signatureVerifier));
  }

  @Override
  public SafeFuture<AttestationProcessingResult> isValidIndexedAttestationAsync(
      final Fork fork,
      final BeaconState state,
      final IndexedAttestationLight indexedAttestation,
      final AsyncBLSSignatureVerifier signatureVerifier) {
    return completedFuture(
        isValidIndexedAttestation(
            fork, state, indexedAttestation, specConfigPq.getXmssSignatureVerifier()));
  }

  // is_valid_indexed_attestation
  public AttestationProcessingResult isValidIndexedAttestation(
      final Fork fork,
      final BeaconState state,
      final IndexedAttestationLight indexedAttestation,
      final XmssSignatureVerifier xmssVerifier) {
    final List<UInt64> indices = indexedAttestation.attestingIndices();
    if (indices.isEmpty()) {
      return AttestationProcessingResult.invalid("Attesting indices must not be empty");
    }
    for (int i = 1; i < indices.size(); i++) {
      if (indices.get(i).isLessThanOrEqualTo(indices.get(i - 1))) {
        return AttestationProcessingResult.invalid("Attesting indices are not sorted and unique");
      }
    }
    final List<XmssSignature> signatures = indexedAttestation.xmssSignatures();
    if (signatures.size() != indices.size()) {
      return AttestationProcessingResult.invalid(
          "Expected one signature for each of "
              + indices.size()
              + " attesters but got "
              + signatures.size());
    }
    if (indices.getLast().isGreaterThanOrEqualTo(state.getValidators().size())) {
      return AttestationProcessingResult.invalid(
          "Attesting indices include non-existent validator");
    }
    final AttestationData data = indexedAttestation.data();
    final Bytes32 domain =
        beaconStateAccessors.getDomain(
            Domain.BEACON_ATTESTER,
            data.getTarget().getEpoch(),
            fork,
            state.getGenesisValidatorsRoot());
    final Bytes signingRoot = miscHelpers.computeSigningRoot(data, domain);
    for (int i = 0; i < indices.size(); i++) {
      if (!xmssVerifier.verify(
          state.getValidators().get(indices.get(i).intValue()).getXmssPublicKey(),
          signingRoot,
          signatures.get(i))) {
        return AttestationProcessingResult.invalid("Signature is invalid");
      }
    }
    return AttestationProcessingResult.SUCCESSFUL;
  }
}
