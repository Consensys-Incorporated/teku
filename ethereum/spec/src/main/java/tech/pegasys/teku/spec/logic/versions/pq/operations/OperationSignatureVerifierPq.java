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

package tech.pegasys.teku.spec.logic.versions.pq.operations;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.logic.common.util.AsyncBLSSignatureVerifier;
import tech.pegasys.teku.spec.logic.versions.gloas.operations.OperationSignatureVerifierGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.XmssVerifiers;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * PQ's operation signatures, all leanXMSS (EIP-8530). Proposer slashings and bids are signed by one
 * key each. A PQ block carries no voluntary exits or BLS changes, so none verify.
 */
public class OperationSignatureVerifierPq extends OperationSignatureVerifierGloas {

  private final SpecConfigPq specConfig;
  private final MiscHelpersPq miscHelpersPq;

  public OperationSignatureVerifierPq(
      final SpecConfigPq specConfig,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final PredicatesPq predicates) {
    super(miscHelpers, beaconStateAccessors, predicates);
    this.specConfig = specConfig;
    this.miscHelpersPq = miscHelpers;
  }

  // process_proposer_slashing, its signature checks
  @Override
  public boolean verifyProposerSlashingSignature(
      final Fork fork,
      final BeaconState state,
      final ProposerSlashing proposerSlashing,
      final BLSSignatureVerifier signatureVerifier) {
    // a BLS-signed slashing from before the upgrade, which no PQ block can carry
    if (!proposerSlashing.getHeader1().isXmssSigned()
        || !proposerSlashing.getHeader2().isXmssSigned()) {
      return false;
    }
    final UInt64 proposerIndex = proposerSlashing.getHeader1().getMessage().getProposerIndex();
    if (proposerIndex.isGreaterThanOrEqualTo(state.getValidators().size())) {
      return false;
    }
    final XmssPublicKey publicKey =
        state.getValidators().get(proposerIndex.intValue()).getXmssPublicKey();
    final XmssSignatureVerifier xmssVerifier =
        XmssVerifiers.forBlsVerifier(specConfig, signatureVerifier);
    return isValidHeaderSignature(
            fork, state, publicKey, proposerSlashing.getHeader1(), xmssVerifier)
        && isValidHeaderSignature(
            fork, state, publicKey, proposerSlashing.getHeader2(), xmssVerifier);
  }

  private boolean isValidHeaderSignature(
      final Fork fork,
      final BeaconState state,
      final XmssPublicKey publicKey,
      final SignedBeaconBlockHeader signedHeader,
      final XmssSignatureVerifier xmssVerifier) {
    final Bytes32 domain =
        beaconStateAccessors.getDomain(
            Domain.BEACON_PROPOSER,
            miscHelpersPq.computeEpochAtSlot(signedHeader.getMessage().getSlot()),
            fork,
            state.getGenesisValidatorsRoot());
    final Bytes signingRoot = miscHelpersPq.computeSigningRoot(signedHeader.getMessage(), domain);
    return xmssVerifier.verify(publicKey, signingRoot, signedHeader.getXmssSignature());
  }

  // verify_execution_payload_bid_signature
  @Override
  public boolean verifyExecutionPayloadBidSignature(
      final BeaconState state,
      final SignedExecutionPayloadBid signedBid,
      final BLSSignatureVerifier signatureVerifier) {
    final UInt64 builderIndex = signedBid.getMessage().getBuilderIndex();
    final BeaconStateGloas stateGloas = BeaconStateGloas.required(state);
    if (builderIndex.isGreaterThanOrEqualTo(stateGloas.getBuilders().size())) {
      return false;
    }
    final XmssPublicKey publicKey =
        stateGloas.getBuilders().get(builderIndex.intValue()).getXmssPublicKey();
    final Bytes32 domain =
        beaconStateAccessors.getDomain(
            state.getForkInfo(),
            Domain.BEACON_BUILDER,
            miscHelpersPq.computeEpochAtSlot(state.getSlot()));
    final Bytes signingRoot = miscHelpersPq.computeSigningRoot(signedBid.getMessage(), domain);
    return XmssVerifiers.forBlsVerifier(specConfig, signatureVerifier)
        .verify(publicKey, signingRoot, signedBid.getXmssSignature());
  }

  @Override
  public boolean verifyVoluntaryExitSignature(
      final BeaconState state,
      final SignedVoluntaryExit signedExit,
      final BLSSignatureVerifier signatureVerifier) {
    return false;
  }

  @Override
  public boolean verifyBlsToExecutionChangeSignature(
      final BeaconState state,
      final SignedBlsToExecutionChange signedBlsToExecutionChange,
      final BLSSignatureVerifier signatureVerifier) {
    return false;
  }

  @Override
  public SafeFuture<Boolean> verifyBlsToExecutionChangeSignatureAsync(
      final BeaconState state,
      final SignedBlsToExecutionChange signedBlsToExecutionChange,
      final AsyncBLSSignatureVerifier signatureVerifier) {
    return SafeFuture.completedFuture(false);
  }
}
