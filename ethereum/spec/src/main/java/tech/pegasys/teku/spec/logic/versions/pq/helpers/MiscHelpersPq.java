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
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.Merkleizable;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.config.builder.SpecConfigBuilder;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.helpers.MiscHelpers;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;

public class MiscHelpersPq extends MiscHelpersGloas {
  // leanXMSS signs 40-byte messages: a signing root is padded with zero bytes to that size
  private static final Bytes SIGNING_ROOT_PADDING = Bytes.wrap(new byte[8]);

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
   * get_validator_from_deposit: an Izar validator, keyed by its XMSS key and VRF root. A requested
   * maximum effective balance out of range is the maximum, any other is rounded down to increments.
   */
  public ValidatorPq getValidatorFromDeposit(final PendingValidatorDeposit deposit) {
    final UInt64 increment = specConfigPq.getEffectiveBalanceIncrement();
    final UInt64 requestedMaximum = deposit.getMaxEffectiveBalance();
    final UInt64 maxEffectiveBalance =
        requestedMaximum.isLessThan(specConfigPq.getMinActivationBalance())
                || requestedMaximum.isGreaterThan(specConfigPq.getMaxEffectiveBalanceIzar())
            ? specConfigPq.getMaxEffectiveBalanceIzar()
            : requestedMaximum.minus(requestedMaximum.mod(increment));
    final UInt64 amount = deposit.getAmount();
    return new ValidatorPq(
        PQ_VALIDATOR_VERSION,
        deposit.getPubkey(),
        deposit.getVrfRoot(),
        deposit.getExecutionAddress(),
        maxEffectiveBalance,
        amount.minus(amount.mod(increment)).min(maxEffectiveBalance),
        false,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH,
        FAR_FUTURE_EPOCH);
  }

  /**
   * compute_core_size: the size of the core of {@code epoch}. It is CORE_SIZE, or with a size cycle
   * grows from CORE_SIZE to CORE_SIZE_MAX in CORE_SIZE_CYCLE_EPOCHS sizes, each kept for
   * CORE_SIZE_HOLD_EPOCHS epochs, and starts again.
   */
  public int computeCoreSize(final UInt64 epoch) {
    final int coreSize = specConfigPq.getCoreSize();
    final int sizesPerCycle = specConfigPq.getCoreSizeCycleEpochs();
    if (sizesPerCycle == 1) {
      return coreSize;
    }
    final int slotsPerEpoch = specConfigPq.getSlotsPerEpoch();
    final int phase =
        epoch.dividedBy(specConfigPq.getCoreSizeHoldEpochs()).mod(sizesPerCycle).intValue();
    final int spanPerSlot = (specConfigPq.getCoreSizeMax() - coreSize) / slotsPerEpoch;
    final int extraPerSlot = spanPerSlot * phase / (sizesPerCycle - 1);
    return coreSize + extraPerSlot * slotsPerEpoch;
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

  /** compute_legacy_xmss_pubkey: the first 40 bytes of a BLS key as an XMSS key. */
  public static XmssPublicKey computeLegacyXmssPubkey(final Bytes pubkey) {
    return XmssPublicKey.fromBytes(pubkey.slice(0, XmssConstants.PUBLIC_KEY_SIZE));
  }

  /** The XMSS key after the prefix of a request's key: {@code XMSSPubkey(pubkey[8:])}. */
  public static XmssPublicKey computeRequestXmssPubkey(final Bytes pubkey) {
    return XmssPublicKey.fromBytes(pubkey.slice(XMSS_DEPOSIT_PREFIX.size()));
  }

  /**
   * Non-spec function. Returns the 48 bytes that name an XMSS key where a BLS key fits, as in a
   * request: {@code Bytes48(XMSS_DEPOSIT_PREFIX + pubkey)}.
   */
  public static Bytes48 computeRequestPubkey(final XmssPublicKey pubkey) {
    return Bytes48.wrap(Bytes.concatenate(XMSS_DEPOSIT_PREFIX, pubkey.toBytes()));
  }

  /** SUBNETS_PER_NODE_IZAR (compute_subscribed_subnets) */
  @Override
  public int getSubnetsPerNode() {
    return specConfigPq.getSubnetsPerNodeIzar();
  }

  /** ATTESTATION_SUBNET_COUNT_IZAR (compute_subscribed_subnet) */
  @Override
  public int getAttestationSubnetCount() {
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
