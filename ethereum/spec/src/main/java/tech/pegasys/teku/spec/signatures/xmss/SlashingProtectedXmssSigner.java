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

package tech.pegasys.teku.spec.signatures.xmss;

import java.util.function.Consumer;
import java.util.function.Supplier;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.SlashableConditionException;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * Checks blocks and attestations against the validator's slashing protection record before the XMSS
 * key signs them, so that no leaf is spent on a message that must not be signed.
 *
 * <p>The record is the one of the validator's BLS key, which the validator client knows it by: a
 * devnet validator's XMSS key comes from its BLS secret key, and Teku's slashing protection
 * interchange names its records by BLS key.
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
        .thenAccept(
            verifySigningAllowed(
                () ->
                    "Refusing to sign block at slot "
                        + block.getSlot()
                        + " as it may violate a slashing condition"))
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
        .thenAccept(
            verifySigningAllowed(
                () ->
                    "Refusing to sign attestation at slot "
                        + attestationData.getSlot()
                        + " with source epoch "
                        + attestationData.getSource().getEpoch()
                        + " and target epoch "
                        + attestationData.getTarget().getEpoch()
                        + " because it may violate a slashing condition"))
        .thenCompose(__ -> delegate.signAttestationData(attestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signPayloadAttestationData(
      final PayloadAttestationData payloadAttestationData, final ForkInfo forkInfo) {
    return delegate.signPayloadAttestationData(payloadAttestationData, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signProposerPreferences(
      final ProposerPreferences proposerPreferences, final ForkInfo forkInfo) {
    return delegate.signProposerPreferences(proposerPreferences, forkInfo);
  }

  @Override
  public SafeFuture<XmssSignature> signExecutionPayloadEnvelope(
      final ExecutionPayloadEnvelope envelope, final ForkInfo forkInfo) {
    return delegate.signExecutionPayloadEnvelope(envelope, forkInfo);
  }

  private static Consumer<Boolean> verifySigningAllowed(final Supplier<String> message) {
    return maySign -> {
      if (!maySign) {
        throw new SlashableConditionException(message.get());
      }
    };
  }
}
