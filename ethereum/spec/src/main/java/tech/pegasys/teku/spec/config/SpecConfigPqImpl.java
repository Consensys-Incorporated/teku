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
  private final int maxAttesterSlashingSignaturesPerBlock;
  private final int maxAttesterSlashingsIzar;
  private final UInt64 maxEffectiveBalanceIzar;
  private final int maxVoluntaryExitRequestsPerPayload;
  private final int maxSetSweepThresholdRequestsPerPayload;
  private final int maxValidatorPreregistrationRequestsPerPayload;
  private final int maxBuilderPreregistrationRequestsPerPayload;
  private final int preregistrationsLimit;
  private final int preregistrationExpiryEpochs;
  private final int maxValidatorPqRegistrationRequestsPerPayload;
  private final int maxBuilderPqRegistrationRequestsPerPayload;
  private final int unregisteredValidatorWithdrawabilityDelay;
  private final int coreSize;
  private final int orbitSize;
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
      final int maxAttesterSlashingSignaturesPerBlock,
      final int maxAttesterSlashingsIzar,
      final UInt64 maxEffectiveBalanceIzar,
      final int maxVoluntaryExitRequestsPerPayload,
      final int maxSetSweepThresholdRequestsPerPayload,
      final int maxValidatorPreregistrationRequestsPerPayload,
      final int maxBuilderPreregistrationRequestsPerPayload,
      final int preregistrationsLimit,
      final int preregistrationExpiryEpochs,
      final int maxValidatorPqRegistrationRequestsPerPayload,
      final int maxBuilderPqRegistrationRequestsPerPayload,
      final int unregisteredValidatorWithdrawabilityDelay,
      final int coreSize,
      final int orbitSize,
      final int attestationSubnetCountIzar,
      final int subnetsPerNodeIzar) {
    super(specConfig);
    this.ptcSizeIzar = ptcSizeIzar;
    this.attestingSetEpochs = attestingSetEpochs;
    this.attestingSetLimit = attestingSetLimit;
    this.maxOrbitAttestationSignaturesPerBlock = maxOrbitAttestationSignaturesPerBlock;
    this.maxAttestationsIzar = maxAttestationsIzar;
    this.maxAttestationSignaturesPerBlock = maxAttestationSignaturesPerBlock;
    this.maxAttesterSlashingSignaturesPerBlock = maxAttesterSlashingSignaturesPerBlock;
    this.maxAttesterSlashingsIzar = maxAttesterSlashingsIzar;
    this.maxEffectiveBalanceIzar = maxEffectiveBalanceIzar;
    this.maxVoluntaryExitRequestsPerPayload = maxVoluntaryExitRequestsPerPayload;
    this.maxSetSweepThresholdRequestsPerPayload = maxSetSweepThresholdRequestsPerPayload;
    this.maxValidatorPreregistrationRequestsPerPayload =
        maxValidatorPreregistrationRequestsPerPayload;
    this.maxBuilderPreregistrationRequestsPerPayload = maxBuilderPreregistrationRequestsPerPayload;
    this.preregistrationsLimit = preregistrationsLimit;
    this.preregistrationExpiryEpochs = preregistrationExpiryEpochs;
    this.maxValidatorPqRegistrationRequestsPerPayload =
        maxValidatorPqRegistrationRequestsPerPayload;
    this.maxBuilderPqRegistrationRequestsPerPayload = maxBuilderPqRegistrationRequestsPerPayload;
    this.unregisteredValidatorWithdrawabilityDelay = unregisteredValidatorWithdrawabilityDelay;
    this.coreSize = coreSize;
    this.orbitSize = orbitSize;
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
  public int getMaxAttesterSlashingSignaturesPerBlock() {
    return maxAttesterSlashingSignaturesPerBlock;
  }

  @Override
  public int getMaxAttesterSlashingsIzar() {
    return maxAttesterSlashingsIzar;
  }

  @Override
  public UInt64 getMaxEffectiveBalanceIzar() {
    return maxEffectiveBalanceIzar;
  }

  @Override
  public int getMaxVoluntaryExitRequestsPerPayload() {
    return maxVoluntaryExitRequestsPerPayload;
  }

  @Override
  public int getMaxSetSweepThresholdRequestsPerPayload() {
    return maxSetSweepThresholdRequestsPerPayload;
  }

  @Override
  public int getMaxValidatorPreregistrationRequestsPerPayload() {
    return maxValidatorPreregistrationRequestsPerPayload;
  }

  @Override
  public int getMaxBuilderPreregistrationRequestsPerPayload() {
    return maxBuilderPreregistrationRequestsPerPayload;
  }

  @Override
  public int getPreregistrationsLimit() {
    return preregistrationsLimit;
  }

  @Override
  public int getPreregistrationExpiryEpochs() {
    return preregistrationExpiryEpochs;
  }

  @Override
  public int getMaxValidatorPqRegistrationRequestsPerPayload() {
    return maxValidatorPqRegistrationRequestsPerPayload;
  }

  @Override
  public int getMaxBuilderPqRegistrationRequestsPerPayload() {
    return maxBuilderPqRegistrationRequestsPerPayload;
  }

  @Override
  public int getUnregisteredValidatorWithdrawabilityDelay() {
    return unregisteredValidatorWithdrawabilityDelay;
  }

  @Override
  public int getCoreSize() {
    return coreSize;
  }

  @Override
  public int getOrbitSize() {
    return orbitSize;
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
        && maxAttesterSlashingSignaturesPerBlock == that.maxAttesterSlashingSignaturesPerBlock
        && maxAttesterSlashingsIzar == that.maxAttesterSlashingsIzar
        && maxEffectiveBalanceIzar.equals(that.maxEffectiveBalanceIzar)
        && maxVoluntaryExitRequestsPerPayload == that.maxVoluntaryExitRequestsPerPayload
        && maxSetSweepThresholdRequestsPerPayload == that.maxSetSweepThresholdRequestsPerPayload
        && maxValidatorPreregistrationRequestsPerPayload
            == that.maxValidatorPreregistrationRequestsPerPayload
        && maxBuilderPreregistrationRequestsPerPayload
            == that.maxBuilderPreregistrationRequestsPerPayload
        && preregistrationsLimit == that.preregistrationsLimit
        && preregistrationExpiryEpochs == that.preregistrationExpiryEpochs
        && maxValidatorPqRegistrationRequestsPerPayload
            == that.maxValidatorPqRegistrationRequestsPerPayload
        && maxBuilderPqRegistrationRequestsPerPayload
            == that.maxBuilderPqRegistrationRequestsPerPayload
        && unregisteredValidatorWithdrawabilityDelay
            == that.unregisteredValidatorWithdrawabilityDelay
        && coreSize == that.coreSize
        && orbitSize == that.orbitSize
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
        maxAttesterSlashingSignaturesPerBlock,
        maxAttesterSlashingsIzar,
        maxEffectiveBalanceIzar,
        maxVoluntaryExitRequestsPerPayload,
        maxSetSweepThresholdRequestsPerPayload,
        maxValidatorPreregistrationRequestsPerPayload,
        maxBuilderPreregistrationRequestsPerPayload,
        preregistrationsLimit,
        preregistrationExpiryEpochs,
        maxValidatorPqRegistrationRequestsPerPayload,
        maxBuilderPqRegistrationRequestsPerPayload,
        unregisteredValidatorWithdrawabilityDelay,
        coreSize,
        orbitSize,
        attestationSubnetCountIzar,
        subnetsPerNodeIzar);
  }
}
