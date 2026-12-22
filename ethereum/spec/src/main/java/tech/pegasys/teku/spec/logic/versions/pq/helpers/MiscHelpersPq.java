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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.LEGACY_DEPOSIT_PUBKEY_DOMAIN;
import static tech.pegasys.teku.spec.constants.PqConstants.LEGACY_VRF_ROOT_DOMAIN;
import static tech.pegasys.teku.spec.constants.PqConstants.LEGACY_XMSS_PUBKEY_DOMAIN;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_NODE_SIZE;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;
import static tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq.isLegacyPubkey;

import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.Merkleizable;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

public class MiscHelpersPq extends MiscHelpersGloas {
  // leanXMSS signs 40-byte messages: a signing root is padded with zero bytes to that size
  private static final Bytes SIGNING_ROOT_PADDING = Bytes.wrap(new byte[8]);
  // a legacy key or root is a keccak256 digest padded with zero bytes to 40
  private static final Bytes KECCAK_PADDING = Bytes.wrap(new byte[8]);

  private final SpecConfigPq specConfigPq;

  public static MiscHelpersPq required(final MiscHelpers miscHelpers) {
    return miscHelpers
        .toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected PQ misc helpers but got: " + miscHelpers.getClass().getSimpleName()));
  }

  public MiscHelpersPq(
      final SpecConfigPq specConfig,
      final PredicatesPq predicates,
      final SchemaDefinitionsPq schemaDefinitions) {
    super(specConfig, predicates, schemaDefinitions);
    this.specConfigPq = specConfig;
  }

  /** compute_signing_root: the root of the signing data, padded to the 40 bytes leanXMSS signs. */
  @Override
  public Bytes computeSigningRoot(final Merkleizable object, final Bytes32 domain) {
    return padSigningRoot(super.computeSigningRoot(object, domain));
  }

  @Override
  public Bytes computeSigningRoot(final UInt64 number, final Bytes32 domain) {
    return padSigningRoot(super.computeSigningRoot(number, domain));
  }

  public static Bytes padSigningRoot(final Bytes signingRoot) {
    if (signingRoot.size() != Bytes32.SIZE) {
      throw new IllegalArgumentException(
          "Expected a 32-byte signing root but got " + signingRoot.size() + " bytes");
    }
    return Bytes.concatenate(signingRoot, SIGNING_ROOT_PADDING);
  }

  /**
   * get_validator_from_deposit: an Izar validator, keyed by its XMSS key and VRF root. Bytes 1 and
   * 2 of the credentials request a sweep threshold in increments; one out of range is the maximum.
   */
  public ValidatorPq getValidatorFromDeposit(
      final XmssPublicKey pubkey,
      final Bytes vrfRoot,
      final Bytes32 withdrawalCredentials,
      final UInt64 amount) {
    final UInt64 requestedThreshold =
        specConfigPq
            .getEffectiveBalanceIncrement()
            .times(withdrawalCredentials.slice(1, 2).toInt(ByteOrder.LITTLE_ENDIAN));
    final UInt64 sweepThreshold =
        requestedThreshold.isLessThan(specConfigPq.getMinActivationBalance())
                || requestedThreshold.isGreaterThan(specConfigPq.getMaxEffectiveBalanceIzar())
            ? specConfigPq.getMaxEffectiveBalanceIzar()
            : requestedThreshold;
    return new ValidatorPq(
        0,
        pubkey,
        vrfRoot,
        Eth1Address.fromBytes(withdrawalCredentials.slice(12)),
        sweepThreshold,
        amount
            .minusMinZero(amount.mod(specConfigPq.getEffectiveBalanceIncrement()))
            .min(sweepThreshold),
        false,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH);
  }

  /** An Izar validator has no BLS key: see the XMSS-keyed overload. */
  @Override
  public Validator getValidatorFromDeposit(
      final BLSPublicKey pubkey, final Bytes32 withdrawalCredentials, final UInt64 amount) {
    throw new UnsupportedOperationException("An Izar validator is created from an XMSS key");
  }

  /** Izar's validator carries its own {@code max_effective_balance}. */
  @Override
  public UInt64 getMaxEffectiveBalance(final Validator validator) {
    return validator.getMaxEffectiveBalance();
  }

  /** compute_balance_weighted_selection selects with certainty at MAX_EFFECTIVE_BALANCE_IZAR. */
  @Override
  protected UInt64 getMaxEffectiveBalanceForSelection() {
    return specConfigPq.getMaxEffectiveBalanceIzar();
  }

  /** compute_legacy_xmss_pubkey: the XMSS key derived from a BLS key. */
  public static XmssPublicKey computeLegacyXmssPubkey(final Bytes pubkey) {
    return XmssPublicKey.fromBytes(keccak256To40(pubkey, LEGACY_XMSS_PUBKEY_DOMAIN));
  }

  /** compute_legacy_vrf_root: the VRF root derived from a BLS key. */
  public static Bytes computeLegacyVrfRoot(final Bytes pubkey) {
    return keccak256To40(pubkey, LEGACY_VRF_ROOT_DOMAIN);
  }

  /**
   * compute_deposit_pubkey: the XMSS key that a deposit naming {@code pubkey} with {@code
   * withdrawalCredentials} is for. A legacy key is bound to the withdrawal credentials, so an
   * earlier deposit with other credentials cannot take it.
   */
  public static XmssPublicKey computeDepositPubkey(
      final Bytes pubkey, final Bytes32 withdrawalCredentials) {
    if (isLegacyPubkey(pubkey)) {
      return XmssPublicKey.fromBytes(
          keccak256To40(pubkey, withdrawalCredentials, LEGACY_DEPOSIT_PUBKEY_DOMAIN));
    }
    return XmssPublicKey.fromBytes(pubkey.slice(XMSS_DEPOSIT_PREFIX.size()));
  }

  // keccak256(data) + Bytes8()
  private static Bytes keccak256To40(final Bytes... data) {
    return Bytes.concatenate(Hash.keccak256(Bytes.concatenate(data)), KECCAK_PADDING);
  }

  /** The XMSS key after the prefix of a request's key: {@code XMSSPubkey(pubkey[8:])}. */
  public static XmssPublicKey computeRequestXmssPubkey(final Bytes pubkey) {
    return XmssPublicKey.fromBytes(pubkey.slice(XMSS_DEPOSIT_PREFIX.size()));
  }

  /** compute_deposit_vrf_root: the VRF root of the validator that {@code deposit} creates. */
  public static Bytes computeDepositVrfRoot(final PendingDeposit deposit) {
    final Bytes pubkey = deposit.getPublicKeyBytes();
    if (isLegacyPubkey(pubkey)) {
      return computeLegacyVrfRoot(pubkey);
    }
    return deposit.getSignatureBytes().slice(0, VRF_NODE_SIZE);
  }

  /** is_pending_validator: whether a pending deposit for {@code pubkey} is in the queue. */
  public boolean isPendingValidator(
      final List<PendingDeposit> pendingDeposits, final XmssPublicKey pubkey) {
    return pendingDeposits.stream()
        .anyMatch(
            deposit ->
                computeDepositPubkey(
                        deposit.getPublicKeyBytes(), deposit.getWithdrawalCredentials())
                    .equals(pubkey));
  }

  /** SUBNETS_PER_NODE_IZAR (compute_subscribed_subnets) */
  @Override
  public int getSubnetsPerNode() {
    return specConfigPq.getSubnetsPerNodeIzar();
  }

  /** ATTESTATION_SUBNET_COUNT_IZAR (compute_subscribed_subnet) */
  @Override
  protected int getAttestationSubnetCount() {
    return specConfigPq.getAttestationSubnetCountIzar();
  }

  /** compute_attestation_subnet_prefix_bits: from {@code ATTESTATION_SUBNET_COUNT_IZAR}. */
  @Override
  protected int getAttestationSubnetPrefixBits() {
    return SpecConfigBuilder.computeAttestationSubnetPrefixBits(
        specConfigPq.getAttestationSubnetCountIzar(), specConfigPq.getAttestationSubnetExtraBits());
  }

  /** Izar moves the sync committee's weight to the source and head flags. */
  @Override
  public List<UInt64> getParticipationFlagWeights() {
    return PqConstants.PARTICIPATION_FLAG_WEIGHTS_IZAR;
  }

  @Override
  public Optional<MiscHelpersPq> toVersionPq() {
    return Optional.of(this);
  }
}
