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

import java.util.Optional;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

public interface SpecConfigPq extends SpecConfigHeze, NetworkingSpecConfigPq {

  static SpecConfigPq required(final SpecConfig specConfig) {
    return specConfig
        .toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected PQ spec config but got: " + specConfig.getClass().getSimpleName()));
  }

  // Preset: misc
  int getPtcSizeIzar();

  int getAttestingSetEpochs();

  int getAttestingSetLimit();

  // Preset: gwei values
  UInt64 getMaxEffectiveBalanceIzar();

  // Preset: max operations per block
  int getMaxAttestationsIzar();

  int getMaxAttestationSignaturesPerBlock();

  int getMaxOrbitAttestationSignaturesPerBlock();

  // Preset: execution requests
  int getMaxLegacyBuilderDepositRequestsPerPayload();

  int getMaxValidatorDepositRequestsPerPayload();

  // Preset: pending deposits processing
  int getMaxPendingDepositsPerEpochIzar();

  // Config
  int getUnregisteredValidatorWithdrawabilityDelay();

  UInt64 getActivationChurnLimitQuotientIzar();

  int getCoreSize();

  int getCoreSizeMax();

  int getCoreSizeCycleEpochs();

  int getCoreSizeHoldEpochs();

  int getOrbitSize();

  UInt64 getCoreEntryChurnLimitQuotient();

  @Override
  default Optional<SpecConfigPq> toVersionPq() {
    return Optional.of(this);
  }
}
