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

import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.AttestationProcessingResult;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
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

  public AttestationUtilPq(
      final SpecConfigPq specConfig,
      final SchemaDefinitionsPq schemaDefinitions,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final MiscHelpersPq miscHelpers) {
    super(specConfig, schemaDefinitions, beaconStateAccessors, miscHelpers);
    this.specConfigPq = specConfig;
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
