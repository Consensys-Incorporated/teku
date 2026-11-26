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

package tech.pegasys.teku.spec.signatures;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * Adds slashing protection to an {@link XmssSigner}, as {@link SlashingProtectedSigner} does for
 * BLS.
 *
 * <p>The XMSS signer refuses a second message at a used leaf, which stops double votes and double
 * proposals. A surround vote uses a different leaf, so blocks and attestations also check the
 * {@link SlashingProtector} before signing.
 */
public class SlashingProtectedXmssSigner implements XmssSigner {

  private final BLSPublicKey validatorPublicKey;
  private final SlashingProtector slashingProtector;
  private final XmssSigner delegate;

  public SlashingProtectedXmssSigner(
      final BLSPublicKey validatorPublicKey,
      final SlashingProtector slashingProtector,
      final XmssSigner delegate) {
    this.validatorPublicKey = validatorPublicKey;
    this.slashingProtector = slashingProtector;
    this.delegate = delegate;
  }

  @Override
  public XmssPublicKey getPublicKey() {
    return delegate.getPublicKey();
  }

  @Override
  public SafeFuture<XmssSignature> signBlock(final BeaconBlock block, final ForkInfo forkInfo) {
    return slashingProtector
        .maySignBlock(validatorPublicKey, forkInfo.getGenesisValidatorsRoot(), block.getSlot())
        .thenAccept(verifySigningAllowed(slashableBlockMessage(block)))
        .thenCompose(__ -> delegate.signBlock(block, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAttestationData(
      final AttestationData attestationData, final ForkInfo forkInfo) {
    return slashingProtector
        .maySignAttestation(
            validatorPublicKey,
            forkInfo.getGenesisValidatorsRoot(),
            attestationData.getSource().getEpoch(),
            attestationData.getTarget().getEpoch())
        .thenAccept(verifySigningAllowed(slashableAttestationMessage(attestationData)))
        .thenCompose(__ -> delegate.signAttestationData(attestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAggregateAndProof(
      final AggregateAndProofPq aggregateAndProof, final ForkInfo forkInfo) {
    return delegate.signAggregateAndProof(aggregateAndProof, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signAggregateHeader(
      final AggregateHeader aggregateHeader, final ForkInfo forkInfo) {
    return delegate.signAggregateHeader(aggregateHeader, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signPayloadAttestationData(
      final PayloadAttestationData payloadAttestationData, final ForkInfo forkInfo) {
    return delegate.signPayloadAttestationData(payloadAttestationData, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signProposerPreferences(
      final ProposerPreferences preferences, final ForkInfo forkInfo) {
    return delegate.signProposerPreferences(preferences, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signExecutionPayloadEnvelope(
      final ExecutionPayloadEnvelope envelope, final ForkInfo forkInfo) {
    return delegate.signExecutionPayloadEnvelope(envelope, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signAtReservedLeaf(final Bytes32 signingRoot) {
    return delegate.signAtReservedLeaf(signingRoot);
  }

  @Override
  public SafeFuture<Integer> prepareForSlot(final UInt64 slot) {
    return delegate.prepareForSlot(slot);
  }

  @Override
  public SafeFuture<List<Bytes32>> computeVrfProof(final UInt64 slot) {
    return delegate.computeVrfProof(slot);
  }

  @Override
  public void delete() {
    // The record is shared with the validator's BLS signer, which evicts it. Evicting here could
    // let a BLS signing still in flight keep an old copy, so validator removal deletes this signer
    // first and the BLS signer after it.
    delegate.delete();
  }

  private Supplier<String> slashableBlockMessage(final BeaconBlock block) {
    return () ->
        "Refusing to sign block at slot "
            + block.getSlot()
            + " as it may violate a slashing condition";
  }

  private Supplier<String> slashableAttestationMessage(final AttestationData attestationData) {
    return () ->
        "Refusing to sign attestation at slot "
            + attestationData.getSlot()
            + " with source epoch "
            + attestationData.getSource().getEpoch()
            + " and target epoch "
            + attestationData.getTarget().getEpoch()
            + " because it may violate a slashing condition";
  }

  private Consumer<Boolean> verifySigningAllowed(final Supplier<String> messageSupplier) {
    return maySign -> {
      if (!maySign) {
        throw new SlashableConditionException(messageSupplier.get());
      }
    };
  }
}
