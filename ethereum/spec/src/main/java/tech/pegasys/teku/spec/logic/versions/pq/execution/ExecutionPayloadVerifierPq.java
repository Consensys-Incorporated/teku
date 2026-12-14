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

package tech.pegasys.teku.spec.logic.versions.pq.execution;

import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.execution.ExecutionPayloadVerifierGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.XmssVerifiers;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** Gloas's envelope checks, with the envelope signed by leanXMSS (EIP-8530). */
public class ExecutionPayloadVerifierPq extends ExecutionPayloadVerifierGloas {

  private final SpecConfigPq specConfig;
  private final MiscHelpersPq miscHelpers;
  private final BeaconStateAccessorsPq beaconStateAccessors;

  public ExecutionPayloadVerifierPq(
      final SpecConfigPq specConfig,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final ExecutionRequestsDataCodec executionRequestsDataCodec) {
    super(miscHelpers, beaconStateAccessors, executionRequestsDataCodec);
    this.specConfig = specConfig;
    this.miscHelpers = miscHelpers;
    this.beaconStateAccessors = beaconStateAccessors;
  }

  // verify_execution_payload_envelope_signature
  @Override
  protected boolean verifyExecutionPayloadEnvelopeSignature(
      final BeaconState state,
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final BLSSignatureVerifier signatureVerifier,
      final UInt64 signatureSlot) {
    final UInt64 builderIndex = signedEnvelope.getMessage().getBuilderIndex();
    final XmssPublicKey publicKey;
    if (builderIndex.equals(BUILDER_INDEX_SELF_BUILD)) {
      final int validatorIndex = state.getLatestBlockHeader().getProposerIndex().intValue();
      publicKey = state.getValidators().get(validatorIndex).getXmssPublicKey();
    } else {
      final BeaconStateGloas stateGloas = BeaconStateGloas.required(state);
      if (builderIndex.isGreaterThanOrEqualTo(stateGloas.getBuilders().size())) {
        // An unknown builder can't have signed the envelope
        return false;
      }
      publicKey = stateGloas.getBuilders().get(builderIndex.intValue()).getXmssPublicKey();
    }
    final Bytes32 domain =
        beaconStateAccessors.getDomain(
            state.getForkInfo(),
            Domain.BEACON_BUILDER,
            miscHelpers.computeEpochAtSlot(signatureSlot));
    final Bytes signingRoot = miscHelpers.computeSigningRoot(signedEnvelope.getMessage(), domain);
    return XmssVerifiers.forBlsVerifier(specConfig, signatureVerifier)
        .verify(publicKey, signingRoot, signedEnvelope.getXmssSignature());
  }
}
