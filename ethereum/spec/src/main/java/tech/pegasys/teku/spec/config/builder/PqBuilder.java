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

package tech.pegasys.teku.spec.config.builder;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigAndParent;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.config.SpecConfigPqImpl;

public class PqBuilder extends BaseForkBuilder
    implements ForkConfigBuilder<SpecConfigHeze, SpecConfigPq> {

  private Integer ptcSizeIzar;
  private Integer attestingSetEpochs;
  private Integer attestingSetLimit;
  private Integer maxOrbitAttestationSignaturesPerBlock;
  private Integer maxAttestationsIzar;
  private Integer maxAttestationSignaturesPerBlock;
  private Integer maxAttesterSlashingSignaturesPerBlock;
  private Integer maxAttesterSlashingsIzar;
  private UInt64 maxEffectiveBalanceIzar;
  private Integer maxVoluntaryExitRequestsPerPayload;
  private Integer maxSetSweepThresholdRequestsPerPayload;
  private Integer maxValidatorPreregistrationRequestsPerPayload;
  private Integer maxBuilderPreregistrationRequestsPerPayload;
  private Integer preregistrationsLimit;
  private Integer preregistrationExpiryEpochs;
  private Integer maxValidatorPqRegistrationRequestsPerPayload;
  private Integer maxBuilderPqRegistrationRequestsPerPayload;
  private Integer unregisteredValidatorWithdrawabilityDelay;
  private Integer coreSize;
  private Integer orbitSize;
  private Integer attestationSubnetCountIzar;
  private Integer subnetsPerNodeIzar;

  PqBuilder() {}

  @Override
  public SpecConfigAndParent<SpecConfigPq> build(
      final SpecConfigAndParent<SpecConfigHeze> specConfigAndParent) {
    if (!getForkEpoch().equals(FAR_FUTURE_EPOCH)) {
      checkInvariants(specConfigAndParent.specConfig());
    }
    return SpecConfigAndParent.of(
        new SpecConfigPqImpl(
            specConfigAndParent.specConfig(),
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
            subnetsPerNodeIzar),
        specConfigAndParent);
  }

  public PqBuilder ptcSizeIzar(final Integer ptcSizeIzar) {
    checkNotNull(ptcSizeIzar);
    this.ptcSizeIzar = ptcSizeIzar;
    return this;
  }

  public PqBuilder attestingSetEpochs(final Integer attestingSetEpochs) {
    checkNotNull(attestingSetEpochs);
    this.attestingSetEpochs = attestingSetEpochs;
    return this;
  }

  public PqBuilder attestingSetLimit(final Integer attestingSetLimit) {
    checkNotNull(attestingSetLimit);
    this.attestingSetLimit = attestingSetLimit;
    return this;
  }

  public PqBuilder maxOrbitAttestationSignaturesPerBlock(
      final Integer maxOrbitAttestationSignaturesPerBlock) {
    checkNotNull(maxOrbitAttestationSignaturesPerBlock);
    this.maxOrbitAttestationSignaturesPerBlock = maxOrbitAttestationSignaturesPerBlock;
    return this;
  }

  public PqBuilder maxAttestationsIzar(final Integer maxAttestationsIzar) {
    checkNotNull(maxAttestationsIzar);
    this.maxAttestationsIzar = maxAttestationsIzar;
    return this;
  }

  public PqBuilder maxAttestationSignaturesPerBlock(
      final Integer maxAttestationSignaturesPerBlock) {
    checkNotNull(maxAttestationSignaturesPerBlock);
    this.maxAttestationSignaturesPerBlock = maxAttestationSignaturesPerBlock;
    return this;
  }

  public PqBuilder maxAttesterSlashingSignaturesPerBlock(
      final Integer maxAttesterSlashingSignaturesPerBlock) {
    checkNotNull(maxAttesterSlashingSignaturesPerBlock);
    this.maxAttesterSlashingSignaturesPerBlock = maxAttesterSlashingSignaturesPerBlock;
    return this;
  }

  public PqBuilder maxAttesterSlashingsIzar(final Integer maxAttesterSlashingsIzar) {
    checkNotNull(maxAttesterSlashingsIzar);
    this.maxAttesterSlashingsIzar = maxAttesterSlashingsIzar;
    return this;
  }

  public PqBuilder maxEffectiveBalanceIzar(final UInt64 maxEffectiveBalanceIzar) {
    checkNotNull(maxEffectiveBalanceIzar);
    this.maxEffectiveBalanceIzar = maxEffectiveBalanceIzar;
    return this;
  }

  public PqBuilder maxVoluntaryExitRequestsPerPayload(
      final Integer maxVoluntaryExitRequestsPerPayload) {
    checkNotNull(maxVoluntaryExitRequestsPerPayload);
    this.maxVoluntaryExitRequestsPerPayload = maxVoluntaryExitRequestsPerPayload;
    return this;
  }

  public PqBuilder maxSetSweepThresholdRequestsPerPayload(
      final Integer maxSetSweepThresholdRequestsPerPayload) {
    checkNotNull(maxSetSweepThresholdRequestsPerPayload);
    this.maxSetSweepThresholdRequestsPerPayload = maxSetSweepThresholdRequestsPerPayload;
    return this;
  }

  public PqBuilder maxValidatorPreregistrationRequestsPerPayload(
      final Integer maxValidatorPreregistrationRequestsPerPayload) {
    checkNotNull(maxValidatorPreregistrationRequestsPerPayload);
    this.maxValidatorPreregistrationRequestsPerPayload =
        maxValidatorPreregistrationRequestsPerPayload;
    return this;
  }

  public PqBuilder maxBuilderPreregistrationRequestsPerPayload(
      final Integer maxBuilderPreregistrationRequestsPerPayload) {
    checkNotNull(maxBuilderPreregistrationRequestsPerPayload);
    this.maxBuilderPreregistrationRequestsPerPayload = maxBuilderPreregistrationRequestsPerPayload;
    return this;
  }

  public PqBuilder preregistrationsLimit(final Integer preregistrationsLimit) {
    checkNotNull(preregistrationsLimit);
    this.preregistrationsLimit = preregistrationsLimit;
    return this;
  }

  public PqBuilder preregistrationExpiryEpochs(final Integer preregistrationExpiryEpochs) {
    checkNotNull(preregistrationExpiryEpochs);
    this.preregistrationExpiryEpochs = preregistrationExpiryEpochs;
    return this;
  }

  public PqBuilder maxValidatorPqRegistrationRequestsPerPayload(
      final Integer maxValidatorPqRegistrationRequestsPerPayload) {
    checkNotNull(maxValidatorPqRegistrationRequestsPerPayload);
    this.maxValidatorPqRegistrationRequestsPerPayload =
        maxValidatorPqRegistrationRequestsPerPayload;
    return this;
  }

  public PqBuilder maxBuilderPqRegistrationRequestsPerPayload(
      final Integer maxBuilderPqRegistrationRequestsPerPayload) {
    checkNotNull(maxBuilderPqRegistrationRequestsPerPayload);
    this.maxBuilderPqRegistrationRequestsPerPayload = maxBuilderPqRegistrationRequestsPerPayload;
    return this;
  }

  public PqBuilder unregisteredValidatorWithdrawabilityDelay(
      final Integer unregisteredValidatorWithdrawabilityDelay) {
    checkNotNull(unregisteredValidatorWithdrawabilityDelay);
    this.unregisteredValidatorWithdrawabilityDelay = unregisteredValidatorWithdrawabilityDelay;
    return this;
  }

  public PqBuilder coreSize(final Integer coreSize) {
    checkNotNull(coreSize);
    this.coreSize = coreSize;
    return this;
  }

  public PqBuilder orbitSize(final Integer orbitSize) {
    checkNotNull(orbitSize);
    this.orbitSize = orbitSize;
    return this;
  }

  public PqBuilder attestationSubnetCountIzar(final Integer attestationSubnetCountIzar) {
    checkNotNull(attestationSubnetCountIzar);
    this.attestationSubnetCountIzar = attestationSubnetCountIzar;
    return this;
  }

  public PqBuilder subnetsPerNodeIzar(final Integer subnetsPerNodeIzar) {
    checkNotNull(subnetsPerNodeIzar);
    this.subnetsPerNodeIzar = subnetsPerNodeIzar;
    return this;
  }

  // The spec's invariants for a network that schedules PQ
  private void checkInvariants(final SpecConfigHeze parent) {
    checkArgument(
        coreSize + orbitSize <= attestingSetLimit,
        "CORE_SIZE + ORBIT_SIZE (%s) must not exceed ATTESTING_SET_LIMIT (%s)",
        coreSize + orbitSize,
        attestingSetLimit);
    checkArgument(
        ptcSizeIzar <= parent.getPayloadTimelinessCommitteeSize(),
        "PTC_SIZE_IZAR (%s) must not exceed PTC_SIZE (%s)",
        ptcSizeIzar,
        parent.getPayloadTimelinessCommitteeSize());
  }

  @Override
  public void validate() {
    defaultValuesIfRequired(this);
    validateConstants();
  }

  @Override
  public Map<String, Object> getValidationMap() {
    final Map<String, Object> constants = new HashMap<>();
    constants.put("ptcSizeIzar", ptcSizeIzar);
    constants.put("attestingSetEpochs", attestingSetEpochs);
    constants.put("attestingSetLimit", attestingSetLimit);
    constants.put("maxOrbitAttestationSignaturesPerBlock", maxOrbitAttestationSignaturesPerBlock);
    constants.put("maxAttestationsIzar", maxAttestationsIzar);
    constants.put("maxAttestationSignaturesPerBlock", maxAttestationSignaturesPerBlock);
    constants.put("maxAttesterSlashingSignaturesPerBlock", maxAttesterSlashingSignaturesPerBlock);
    constants.put("maxAttesterSlashingsIzar", maxAttesterSlashingsIzar);
    constants.put("maxEffectiveBalanceIzar", maxEffectiveBalanceIzar);
    constants.put("maxVoluntaryExitRequestsPerPayload", maxVoluntaryExitRequestsPerPayload);
    constants.put("maxSetSweepThresholdRequestsPerPayload", maxSetSweepThresholdRequestsPerPayload);
    constants.put(
        "maxValidatorPreregistrationRequestsPerPayload",
        maxValidatorPreregistrationRequestsPerPayload);
    constants.put(
        "maxBuilderPreregistrationRequestsPerPayload", maxBuilderPreregistrationRequestsPerPayload);
    constants.put("preregistrationsLimit", preregistrationsLimit);
    constants.put("preregistrationExpiryEpochs", preregistrationExpiryEpochs);
    constants.put(
        "maxValidatorPqRegistrationRequestsPerPayload",
        maxValidatorPqRegistrationRequestsPerPayload);
    constants.put(
        "maxBuilderPqRegistrationRequestsPerPayload", maxBuilderPqRegistrationRequestsPerPayload);
    constants.put(
        "unregisteredValidatorWithdrawabilityDelay", unregisteredValidatorWithdrawabilityDelay);
    constants.put("coreSize", coreSize);
    constants.put("orbitSize", orbitSize);
    constants.put("attestationSubnetCountIzar", attestationSubnetCountIzar);
    constants.put("subnetsPerNodeIzar", subnetsPerNodeIzar);
    return constants;
  }

  @Override
  public void addOverridableItemsToRawConfig(final BiConsumer<String, Object> rawConfig) {}
}
