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
import tech.pegasys.teku.spec.config.SpecConfigAndParent;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.config.SpecConfigPqImpl;

public class PqBuilder extends BaseForkBuilder
    implements ForkConfigBuilder<SpecConfigHeze, SpecConfigPq> {

  private Integer ptcSizePq;
  private Integer attestingSetEpochs;
  private Integer attestingSetLimit;
  private Integer maxOrbitAttestationSignaturesPerBlock;
  private Integer maxAttestationsPq;
  private Integer maxAttestationSignaturesPerBlock;
  private Integer maxAttesterSlashingSignaturesPerBlock;
  private Integer maxAttesterSlashingsPq;
  private Integer maxVoluntaryExitRequestsPerPayload;
  private Integer maxValidatorPreregistrationRequestsPerPayload;
  private Integer maxBuilderPreregistrationRequestsPerPayload;
  private Integer preregistrationsLimit;
  private Integer preregistrationExpiryEpochs;
  private Integer maxValidatorPqRegistrationRequestsPerPayload;
  private Integer maxBuilderPqRegistrationRequestsPerPayload;
  private Integer unregisteredValidatorWithdrawabilityDelay;
  private Integer coreSize;
  private Integer orbitSize;
  private Integer attestationSubnetCountPq;
  private Integer subnetsPerNodePq;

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
            subnetsPerNodePq),
        specConfigAndParent);
  }

  public PqBuilder ptcSizePq(final Integer ptcSizePq) {
    checkNotNull(ptcSizePq);
    this.ptcSizePq = ptcSizePq;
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

  public PqBuilder maxAttestationsPq(final Integer maxAttestationsPq) {
    checkNotNull(maxAttestationsPq);
    this.maxAttestationsPq = maxAttestationsPq;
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

  public PqBuilder maxAttesterSlashingsPq(final Integer maxAttesterSlashingsPq) {
    checkNotNull(maxAttesterSlashingsPq);
    this.maxAttesterSlashingsPq = maxAttesterSlashingsPq;
    return this;
  }

  public PqBuilder maxVoluntaryExitRequestsPerPayload(
      final Integer maxVoluntaryExitRequestsPerPayload) {
    checkNotNull(maxVoluntaryExitRequestsPerPayload);
    this.maxVoluntaryExitRequestsPerPayload = maxVoluntaryExitRequestsPerPayload;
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

  public PqBuilder attestationSubnetCountPq(final Integer attestationSubnetCountPq) {
    checkNotNull(attestationSubnetCountPq);
    this.attestationSubnetCountPq = attestationSubnetCountPq;
    return this;
  }

  public PqBuilder subnetsPerNodePq(final Integer subnetsPerNodePq) {
    checkNotNull(subnetsPerNodePq);
    this.subnetsPerNodePq = subnetsPerNodePq;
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
        ptcSizePq <= parent.getPayloadTimelinessCommitteeSize(),
        "PTC_SIZE_PQ (%s) must not exceed PTC_SIZE (%s)",
        ptcSizePq,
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
    constants.put("ptcSizePq", ptcSizePq);
    constants.put("attestingSetEpochs", attestingSetEpochs);
    constants.put("attestingSetLimit", attestingSetLimit);
    constants.put("maxOrbitAttestationSignaturesPerBlock", maxOrbitAttestationSignaturesPerBlock);
    constants.put("maxAttestationsPq", maxAttestationsPq);
    constants.put("maxAttestationSignaturesPerBlock", maxAttestationSignaturesPerBlock);
    constants.put("maxAttesterSlashingSignaturesPerBlock", maxAttesterSlashingSignaturesPerBlock);
    constants.put("maxAttesterSlashingsPq", maxAttesterSlashingsPq);
    constants.put("maxVoluntaryExitRequestsPerPayload", maxVoluntaryExitRequestsPerPayload);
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
    constants.put("attestationSubnetCountPq", attestationSubnetCountPq);
    constants.put("subnetsPerNodePq", subnetsPerNodePq);
    return constants;
  }

  @Override
  public void addOverridableItemsToRawConfig(final BiConsumer<String, Object> rawConfig) {}
}
