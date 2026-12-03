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

package tech.pegasys.teku.validator.client.loader;

import static java.nio.charset.StandardCharsets.US_ASCII;

import java.net.URL;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSecretKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.builder.ValidatorRegistration;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderRequestAuth;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AggregateAndProof;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.VoluntaryExit;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.ContributionAndProof;
import tech.pegasys.teku.spec.datastructures.operations.versions.altair.SyncAggregatorSelectionData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.Signer;

/**
 * The BLS signer of a validator that has only post-quantum keys, such as one loaded from an
 * ERC-8519 keystore. It has no BLS key, so every BLS signature it is asked for fails; its PQ duties
 * sign with its {@link tech.pegasys.teku.spec.signatures.xmss.XmssSigner}.
 *
 * <p>The validator client still identifies validators by BLS public key. A validator with only PQ
 * keys gets a stand-in one, {@link #standInPublicKey}, derived from its leanXMSS public key, which
 * names it in logs, slashing protection and the key manager. Its index is found by its leanXMSS
 * key. The stand-in's secret key can be computed by anyone, so it must never sign.
 */
public class XmssOnlySigner implements Signer {

  private static final Bytes STAND_IN_DOMAIN =
      Bytes.wrap("teku-xmss-only-validator-identity".getBytes(US_ASCII));

  private final Bytes32 xmssPublicKey;

  public XmssOnlySigner(final Bytes32 xmssPublicKey) {
    this.xmssPublicKey = xmssPublicKey;
  }

  /**
   * The stand-in BLS public key of the validator with {@code xmssPublicKey}: the public key of
   * {@code sha256(domain ‖ xmssPublicKey ‖ counter)}, for the first counter giving a valid secret
   * key. Distinct leanXMSS keys get distinct stand-ins, and none is the key of a real BLS
   * validator.
   */
  public static BLSPublicKey standInPublicKey(final Bytes32 xmssPublicKey) {
    for (int counter = 0; ; counter++) {
      final Bytes32 candidate =
          Hash.sha256(STAND_IN_DOMAIN, xmssPublicKey, Bytes.of((byte) counter));
      try {
        return BLSSecretKey.fromBytes(candidate).toPublicKey();
      } catch (final IllegalArgumentException e) {
        // Not below the curve order (about half of all hashes): try the next counter
      }
    }
  }

  private <T> SafeFuture<T> noBlsKey(final String operation) {
    return SafeFuture.failedFuture(
        new UnsupportedOperationException(
            String.format(
                "Unable to %s: the validator with leanXMSS key %s has no BLS key",
                operation, xmssPublicKey)));
  }

  @Override
  public void delete() {}

  @Override
  public SafeFuture<BLSSignature> createRandaoReveal(final UInt64 epoch, final ForkInfo forkInfo) {
    return noBlsKey("create a BLS RANDAO reveal");
  }

  @Override
  public SafeFuture<BLSSignature> signBlock(final BeaconBlock block, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign a block");
  }

  @Override
  public SafeFuture<BLSSignature> signAttestationData(
      final AttestationData attestationData, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign attestation data");
  }

  @Override
  public SafeFuture<BLSSignature> signAggregationSlot(final UInt64 slot, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign an aggregation slot");
  }

  @Override
  public SafeFuture<BLSSignature> signAggregateAndProof(
      final AggregateAndProof aggregateAndProof, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign an aggregate and proof");
  }

  @Override
  public SafeFuture<BLSSignature> signVoluntaryExit(
      final VoluntaryExit voluntaryExit, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign a voluntary exit");
  }

  @Override
  public SafeFuture<BLSSignature> signSyncCommitteeMessage(
      final UInt64 slot, final Bytes32 beaconBlockRoot, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign a sync committee message");
  }

  @Override
  public SafeFuture<BLSSignature> signSyncCommitteeSelectionProof(
      final SyncAggregatorSelectionData selectionData, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign a sync committee selection proof");
  }

  @Override
  public SafeFuture<BLSSignature> signContributionAndProof(
      final ContributionAndProof contributionAndProof, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign a contribution and proof");
  }

  @Override
  public SafeFuture<BLSSignature> signValidatorRegistration(
      final ValidatorRegistration validatorRegistration) {
    return noBlsKey("BLS sign a validator registration");
  }

  @Override
  public SafeFuture<BLSSignature> signExecutionPayloadBid(
      final ExecutionPayloadBid bid, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign an execution payload bid");
  }

  @Override
  public SafeFuture<BLSSignature> signExecutionPayloadEnvelope(
      final ExecutionPayloadEnvelope envelope, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign an execution payload envelope");
  }

  @Override
  public SafeFuture<BLSSignature> signPayloadAttestationData(
      final PayloadAttestationData payloadAttestationData, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign payload attestation data");
  }

  @Override
  public SafeFuture<BLSSignature> signProposerPreferences(
      final ProposerPreferences proposerPreferences, final ForkInfo forkInfo) {
    return noBlsKey("BLS sign proposer preferences");
  }

  @Override
  public SafeFuture<BLSSignature> signBuilderRequestAuth(
      final BuilderRequestAuth builderRequestAuth) {
    return noBlsKey("BLS sign a builder request");
  }

  @Override
  public Optional<URL> getSigningServiceUrl() {
    return Optional.empty();
  }
}
