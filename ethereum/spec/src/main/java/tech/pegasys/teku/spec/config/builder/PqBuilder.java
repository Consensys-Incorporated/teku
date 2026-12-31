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
  private Integer maxLegacyBuilderDepositRequestsPerPayload;
  private Integer maxValidatorDepositRequestsPerPayload;
  private Integer maxPendingDepositsPerEpochIzar;
  private UInt64 maxEffectiveBalanceIzar;
  private Integer unregisteredValidatorWithdrawabilityDelay;
  private UInt64 activationChurnLimitQuotientIzar;
  private Integer coreSize;
  private Integer coreSizeMax;
  private Integer coreSizeCycleEpochs;
  private Integer coreSizeHoldEpochs;
  private Integer orbitSize;
  private UInt64 coreEntryChurnLimitQuotient;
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

  public PqBuilder maxLegacyBuilderDepositRequestsPerPayload(
      final Integer maxLegacyBuilderDepositRequestsPerPayload) {
    checkNotNull(maxLegacyBuilderDepositRequestsPerPayload);
    this.maxLegacyBuilderDepositRequestsPerPayload = maxLegacyBuilderDepositRequestsPerPayload;
    return this;
  }

  public PqBuilder maxValidatorDepositRequestsPerPayload(
      final Integer maxValidatorDepositRequestsPerPayload) {
    checkNotNull(maxValidatorDepositRequestsPerPayload);
    this.maxValidatorDepositRequestsPerPayload = maxValidatorDepositRequestsPerPayload;
    return this;
  }

  public PqBuilder maxPendingDepositsPerEpochIzar(final Integer maxPendingDepositsPerEpochIzar) {
    checkNotNull(maxPendingDepositsPerEpochIzar);
    this.maxPendingDepositsPerEpochIzar = maxPendingDepositsPerEpochIzar;
    return this;
  }

  public PqBuilder maxEffectiveBalanceIzar(final UInt64 maxEffectiveBalanceIzar) {
    checkNotNull(maxEffectiveBalanceIzar);
    this.maxEffectiveBalanceIzar = maxEffectiveBalanceIzar;
    return this;
  }

  public PqBuilder unregisteredValidatorWithdrawabilityDelay(
      final Integer unregisteredValidatorWithdrawabilityDelay) {
    checkNotNull(unregisteredValidatorWithdrawabilityDelay);
    this.unregisteredValidatorWithdrawabilityDelay = unregisteredValidatorWithdrawabilityDelay;
    return this;
  }

  public PqBuilder activationChurnLimitQuotientIzar(final UInt64 activationChurnLimitQuotientIzar) {
    checkNotNull(activationChurnLimitQuotientIzar);
    this.activationChurnLimitQuotientIzar = activationChurnLimitQuotientIzar;
    return this;
  }

  public PqBuilder coreSize(final Integer coreSize) {
    checkNotNull(coreSize);
    this.coreSize = coreSize;
    return this;
  }

  public PqBuilder coreSizeMax(final Integer coreSizeMax) {
    checkNotNull(coreSizeMax);
    this.coreSizeMax = coreSizeMax;
    return this;
  }

  public PqBuilder coreSizeCycleEpochs(final Integer coreSizeCycleEpochs) {
    checkNotNull(coreSizeCycleEpochs);
    this.coreSizeCycleEpochs = coreSizeCycleEpochs;
    return this;
  }

  public PqBuilder coreSizeHoldEpochs(final Integer coreSizeHoldEpochs) {
    checkNotNull(coreSizeHoldEpochs);
    this.coreSizeHoldEpochs = coreSizeHoldEpochs;
    return this;
  }

  public PqBuilder orbitSize(final Integer orbitSize) {
    checkNotNull(orbitSize);
    this.orbitSize = orbitSize;
    return this;
  }

  public PqBuilder coreEntryChurnLimitQuotient(final UInt64 coreEntryChurnLimitQuotient) {
    checkNotNull(coreEntryChurnLimitQuotient);
    this.coreEntryChurnLimitQuotient = coreEntryChurnLimitQuotient;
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
        coreSizeCycleEpochs >= 1,
        "CORE_SIZE_CYCLE_EPOCHS (%s) must be at least 1",
        coreSizeCycleEpochs);
    checkArgument(
        coreSizeHoldEpochs >= 1,
        "CORE_SIZE_HOLD_EPOCHS (%s) must be at least 1",
        coreSizeHoldEpochs);
    final boolean coreSizeCycles = coreSizeCycleEpochs > 1;
    if (coreSizeCycles) {
      checkArgument(
          coreSize <= coreSizeMax,
          "CORE_SIZE (%s) must not exceed CORE_SIZE_MAX (%s)",
          coreSize,
          coreSizeMax);
      checkArgument(
          coreSize % parent.getSlotsPerEpoch() == 0 && coreSizeMax % parent.getSlotsPerEpoch() == 0,
          "CORE_SIZE (%s) and CORE_SIZE_MAX (%s) must be multiples of SLOTS_PER_EPOCH (%s)",
          coreSize,
          coreSizeMax,
          parent.getSlotsPerEpoch());
    }
    final int largestCoreSize = coreSizeCycles ? coreSizeMax : coreSize;
    checkArgument(
        largestCoreSize + orbitSize <= attestingSetLimit,
        "The largest core and ORBIT_SIZE (%s) must not exceed ATTESTING_SET_LIMIT (%s)",
        largestCoreSize + orbitSize,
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
    constants.put(
        "maxLegacyBuilderDepositRequestsPerPayload", maxLegacyBuilderDepositRequestsPerPayload);
    constants.put("maxValidatorDepositRequestsPerPayload", maxValidatorDepositRequestsPerPayload);
    constants.put("maxPendingDepositsPerEpochIzar", maxPendingDepositsPerEpochIzar);
    constants.put("maxEffectiveBalanceIzar", maxEffectiveBalanceIzar);
    constants.put(
        "unregisteredValidatorWithdrawabilityDelay", unregisteredValidatorWithdrawabilityDelay);
    constants.put("activationChurnLimitQuotientIzar", activationChurnLimitQuotientIzar);
    constants.put("coreSize", coreSize);
    constants.put("coreSizeMax", coreSizeMax);
    constants.put("coreSizeCycleEpochs", coreSizeCycleEpochs);
    constants.put("coreSizeHoldEpochs", coreSizeHoldEpochs);
    constants.put("orbitSize", orbitSize);
    constants.put("coreEntryChurnLimitQuotient", coreEntryChurnLimitQuotient);
    constants.put("attestationSubnetCountIzar", attestationSubnetCountIzar);
    constants.put("subnetsPerNodeIzar", subnetsPerNodeIzar);
    return constants;
  }

  @Override
  public void addOverridableItemsToRawConfig(final BiConsumer<String, Object> rawConfig) {}
}
