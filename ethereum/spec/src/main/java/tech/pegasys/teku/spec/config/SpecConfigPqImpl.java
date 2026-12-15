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
import tech.pegasys.teku.spec.SpecMilestone;

public class SpecConfigPqImpl extends DelegatingSpecConfigHeze implements SpecConfigPq {

  private final int ptcSizePq;
  private final int attestingSetEpochs;
  private final int attestingSetLimit;
  private final int maxOrbitAttestationSignaturesPerBlock;
  private final int maxAttestationsPq;
  private final int maxAttestationSignaturesPerBlock;
  private final int maxAttesterSlashingSignaturesPerBlock;
  private final int maxAttesterSlashingsPq;
  private final int maxVoluntaryExitRequestsPerPayload;
  private final int maxValidatorPreregistrationRequestsPerPayload;
  private final int maxBuilderPreregistrationRequestsPerPayload;
  private final int preregistrationsLimit;
  private final int preregistrationExpiryEpochs;
  private final int maxValidatorPqRegistrationRequestsPerPayload;
  private final int maxBuilderPqRegistrationRequestsPerPayload;
  private final int unregisteredValidatorWithdrawabilityDelay;
  private final int coreSize;
  private final int orbitSize;
  private final int attestationSubnetCountPq;
  private final int subnetsPerNodePq;

  public SpecConfigPqImpl(
      final SpecConfigHeze specConfig,
      final int ptcSizePq,
      final int attestingSetEpochs,
      final int attestingSetLimit,
      final int maxOrbitAttestationSignaturesPerBlock,
      final int maxAttestationsPq,
      final int maxAttestationSignaturesPerBlock,
      final int maxAttesterSlashingSignaturesPerBlock,
      final int maxAttesterSlashingsPq,
      final int maxVoluntaryExitRequestsPerPayload,
      final int maxValidatorPreregistrationRequestsPerPayload,
      final int maxBuilderPreregistrationRequestsPerPayload,
      final int preregistrationsLimit,
      final int preregistrationExpiryEpochs,
      final int maxValidatorPqRegistrationRequestsPerPayload,
      final int maxBuilderPqRegistrationRequestsPerPayload,
      final int unregisteredValidatorWithdrawabilityDelay,
      final int coreSize,
      final int orbitSize,
      final int attestationSubnetCountPq,
      final int subnetsPerNodePq) {
    super(specConfig);
    this.ptcSizePq = ptcSizePq;
    this.attestingSetEpochs = attestingSetEpochs;
    this.attestingSetLimit = attestingSetLimit;
    this.maxOrbitAttestationSignaturesPerBlock = maxOrbitAttestationSignaturesPerBlock;
    this.maxAttestationsPq = maxAttestationsPq;
    this.maxAttestationSignaturesPerBlock = maxAttestationSignaturesPerBlock;
    this.maxAttesterSlashingSignaturesPerBlock = maxAttesterSlashingSignaturesPerBlock;
    this.maxAttesterSlashingsPq = maxAttesterSlashingsPq;
    this.maxVoluntaryExitRequestsPerPayload = maxVoluntaryExitRequestsPerPayload;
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
    this.attestationSubnetCountPq = attestationSubnetCountPq;
    this.subnetsPerNodePq = subnetsPerNodePq;
  }

  @Override
  public SpecMilestone getMilestone() {
    return SpecMilestone.PQ;
  }

  @Override
  public int getPtcSizePq() {
    return ptcSizePq;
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
  public int getMaxAttestationsPq() {
    return maxAttestationsPq;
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
  public int getMaxAttesterSlashingsPq() {
    return maxAttesterSlashingsPq;
  }

  @Override
  public int getMaxVoluntaryExitRequestsPerPayload() {
    return maxVoluntaryExitRequestsPerPayload;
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
  public int getAttestationSubnetCountPq() {
    return attestationSubnetCountPq;
  }

  @Override
  public int getSubnetsPerNodePq() {
    return subnetsPerNodePq;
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
    return ptcSizePq == that.ptcSizePq
        && attestingSetEpochs == that.attestingSetEpochs
        && attestingSetLimit == that.attestingSetLimit
        && maxOrbitAttestationSignaturesPerBlock == that.maxOrbitAttestationSignaturesPerBlock
        && maxAttestationsPq == that.maxAttestationsPq
        && maxAttestationSignaturesPerBlock == that.maxAttestationSignaturesPerBlock
        && maxAttesterSlashingSignaturesPerBlock == that.maxAttesterSlashingSignaturesPerBlock
        && maxAttesterSlashingsPq == that.maxAttesterSlashingsPq
        && maxVoluntaryExitRequestsPerPayload == that.maxVoluntaryExitRequestsPerPayload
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
        && attestationSubnetCountPq == that.attestationSubnetCountPq
        && subnetsPerNodePq == that.subnetsPerNodePq;
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        super.hashCode(),
        ptcSizePq,
        attestingSetEpochs,
        attestingSetLimit,
        maxOrbitAttestationSignaturesPerBlock,
        maxAttestationsPq,
        maxAttestationSignaturesPerBlock,
        maxAttesterSlashingSignaturesPerBlock,
        maxAttesterSlashingsPq,
        maxVoluntaryExitRequestsPerPayload,
        maxValidatorPreregistrationRequestsPerPayload,
        maxBuilderPreregistrationRequestsPerPayload,
        preregistrationsLimit,
        preregistrationExpiryEpochs,
        maxValidatorPqRegistrationRequestsPerPayload,
        maxBuilderPqRegistrationRequestsPerPayload,
        unregisteredValidatorWithdrawabilityDelay,
        coreSize,
        orbitSize,
        attestationSubnetCountPq,
        subnetsPerNodePq);
  }
}
