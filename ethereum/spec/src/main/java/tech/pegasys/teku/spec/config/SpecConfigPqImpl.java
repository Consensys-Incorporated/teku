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

package tech.pegasys.teku.spec.config;

import java.util.Objects;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.SpecMilestone;

public class SpecConfigPqImpl extends DelegatingSpecConfigHeze implements SpecConfigPq {

  private final int ptcSizeIzar;
  private final int attestingSetEpochs;
  private final int attestingSetLimit;
  private final int maxOrbitAttestationSignaturesPerBlock;
  private final int maxAttestationsIzar;
  private final int maxAttestationSignaturesPerBlock;
  private final int maxLegacyBuilderDepositRequestsPerPayload;
  private final int maxValidatorDepositRequestsPerPayload;
  private final int maxPendingDepositsPerEpochIzar;
  private final UInt64 maxEffectiveBalanceIzar;
  private final int unregisteredValidatorWithdrawabilityDelay;
  private final UInt64 activationChurnLimitQuotientIzar;
  private final int coreSize;
  private final int coreSizeMax;
  private final int coreSizeCycleEpochs;
  private final int coreSizeHoldEpochs;
  private final int orbitSize;
  private final UInt64 coreEntryChurnLimitQuotient;
  private final int attestationSubnetCountIzar;
  private final int subnetsPerNodeIzar;

  public SpecConfigPqImpl(
      final SpecConfigHeze specConfig,
      final int ptcSizeIzar,
      final int attestingSetEpochs,
      final int attestingSetLimit,
      final int maxOrbitAttestationSignaturesPerBlock,
      final int maxAttestationsIzar,
      final int maxAttestationSignaturesPerBlock,
      final int maxLegacyBuilderDepositRequestsPerPayload,
      final int maxValidatorDepositRequestsPerPayload,
      final int maxPendingDepositsPerEpochIzar,
      final UInt64 maxEffectiveBalanceIzar,
      final int unregisteredValidatorWithdrawabilityDelay,
      final UInt64 activationChurnLimitQuotientIzar,
      final int coreSize,
      final int coreSizeMax,
      final int coreSizeCycleEpochs,
      final int coreSizeHoldEpochs,
      final int orbitSize,
      final UInt64 coreEntryChurnLimitQuotient,
      final int attestationSubnetCountIzar,
      final int subnetsPerNodeIzar) {
    super(specConfig);
    this.ptcSizeIzar = ptcSizeIzar;
    this.attestingSetEpochs = attestingSetEpochs;
    this.attestingSetLimit = attestingSetLimit;
    this.maxOrbitAttestationSignaturesPerBlock = maxOrbitAttestationSignaturesPerBlock;
    this.maxAttestationsIzar = maxAttestationsIzar;
    this.maxAttestationSignaturesPerBlock = maxAttestationSignaturesPerBlock;
    this.maxLegacyBuilderDepositRequestsPerPayload = maxLegacyBuilderDepositRequestsPerPayload;
    this.maxValidatorDepositRequestsPerPayload = maxValidatorDepositRequestsPerPayload;
    this.maxPendingDepositsPerEpochIzar = maxPendingDepositsPerEpochIzar;
    this.maxEffectiveBalanceIzar = maxEffectiveBalanceIzar;
    this.unregisteredValidatorWithdrawabilityDelay = unregisteredValidatorWithdrawabilityDelay;
    this.activationChurnLimitQuotientIzar = activationChurnLimitQuotientIzar;
    this.coreSize = coreSize;
    this.coreSizeMax = coreSizeMax;
    this.coreSizeCycleEpochs = coreSizeCycleEpochs;
    this.coreSizeHoldEpochs = coreSizeHoldEpochs;
    this.orbitSize = orbitSize;
    this.coreEntryChurnLimitQuotient = coreEntryChurnLimitQuotient;
    this.attestationSubnetCountIzar = attestationSubnetCountIzar;
    this.subnetsPerNodeIzar = subnetsPerNodeIzar;
  }

  @Override
  public SpecMilestone getMilestone() {
    return SpecMilestone.IZAR;
  }

  @Override
  public int getPtcSizeIzar() {
    return ptcSizeIzar;
  }

  @Override
  public int getAttestingSetEpochs() {
    return attestingSetEpochs;
  }

  @Override
  public int getAttestingSetLimit() {
    return attestingSetLimit;
  }

  @Override
  public int getMaxOrbitAttestationSignaturesPerBlock() {
    return maxOrbitAttestationSignaturesPerBlock;
  }

  @Override
  public int getMaxAttestationsIzar() {
    return maxAttestationsIzar;
  }

  @Override
  public int getMaxAttestationSignaturesPerBlock() {
    return maxAttestationSignaturesPerBlock;
  }

  @Override
  public int getMaxLegacyBuilderDepositRequestsPerPayload() {
    return maxLegacyBuilderDepositRequestsPerPayload;
  }

  @Override
  public int getMaxValidatorDepositRequestsPerPayload() {
    return maxValidatorDepositRequestsPerPayload;
  }

  @Override
  public int getMaxPendingDepositsPerEpochIzar() {
    return maxPendingDepositsPerEpochIzar;
  }

  @Override
  public UInt64 getMaxEffectiveBalanceIzar() {
    return maxEffectiveBalanceIzar;
  }

  @Override
  public int getUnregisteredValidatorWithdrawabilityDelay() {
    return unregisteredValidatorWithdrawabilityDelay;
  }

  @Override
  public UInt64 getActivationChurnLimitQuotientIzar() {
    return activationChurnLimitQuotientIzar;
  }

  @Override
  public int getCoreSize() {
    return coreSize;
  }

  @Override
  public int getCoreSizeMax() {
    return coreSizeMax;
  }

  @Override
  public int getCoreSizeCycleEpochs() {
    return coreSizeCycleEpochs;
  }

  @Override
  public int getCoreSizeHoldEpochs() {
    return coreSizeHoldEpochs;
  }

  @Override
  public int getOrbitSize() {
    return orbitSize;
  }

  @Override
  public UInt64 getCoreEntryChurnLimitQuotient() {
    return coreEntryChurnLimitQuotient;
  }

  @Override
  public int getAttestationSubnetCountIzar() {
    return attestationSubnetCountIzar;
  }

  @Override
  public int getSubnetsPerNodeIzar() {
    return subnetsPerNodeIzar;
  }

  @Override
  public Optional<SpecConfigPq> toVersionPq() {
    return Optional.of(this);
  }

  @Override
  public boolean equals(final Object o) {
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    if (!super.equals(o)) {
      return false;
    }
    final SpecConfigPqImpl that = (SpecConfigPqImpl) o;
    return ptcSizeIzar == that.ptcSizeIzar
        && attestingSetEpochs == that.attestingSetEpochs
        && attestingSetLimit == that.attestingSetLimit
        && maxOrbitAttestationSignaturesPerBlock == that.maxOrbitAttestationSignaturesPerBlock
        && maxAttestationsIzar == that.maxAttestationsIzar
        && maxAttestationSignaturesPerBlock == that.maxAttestationSignaturesPerBlock
        && maxLegacyBuilderDepositRequestsPerPayload
            == that.maxLegacyBuilderDepositRequestsPerPayload
        && maxValidatorDepositRequestsPerPayload == that.maxValidatorDepositRequestsPerPayload
        && maxPendingDepositsPerEpochIzar == that.maxPendingDepositsPerEpochIzar
        && maxEffectiveBalanceIzar.equals(that.maxEffectiveBalanceIzar)
        && unregisteredValidatorWithdrawabilityDelay
            == that.unregisteredValidatorWithdrawabilityDelay
        && activationChurnLimitQuotientIzar.equals(that.activationChurnLimitQuotientIzar)
        && coreSize == that.coreSize
        && coreSizeMax == that.coreSizeMax
        && coreSizeCycleEpochs == that.coreSizeCycleEpochs
        && coreSizeHoldEpochs == that.coreSizeHoldEpochs
        && orbitSize == that.orbitSize
        && coreEntryChurnLimitQuotient.equals(that.coreEntryChurnLimitQuotient)
        && attestationSubnetCountIzar == that.attestationSubnetCountIzar
        && subnetsPerNodeIzar == that.subnetsPerNodeIzar;
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        super.hashCode(),
        ptcSizeIzar,
        attestingSetEpochs,
        attestingSetLimit,
        maxOrbitAttestationSignaturesPerBlock,
        maxAttestationsIzar,
        maxAttestationSignaturesPerBlock,
        maxLegacyBuilderDepositRequestsPerPayload,
        maxValidatorDepositRequestsPerPayload,
        maxPendingDepositsPerEpochIzar,
        maxEffectiveBalanceIzar,
        unregisteredValidatorWithdrawabilityDelay,
        activationChurnLimitQuotientIzar,
        coreSize,
        coreSizeMax,
        coreSizeCycleEpochs,
        coreSizeHoldEpochs,
        orbitSize,
        coreEntryChurnLimitQuotient,
        attestationSubnetCountIzar,
        subnetsPerNodeIzar);
  }
}
