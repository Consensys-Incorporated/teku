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

package tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch;

import java.util.Objects;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.logic.common.statetransition.epoch.status.TotalBalances;

/**
 * PQ's totals. The active totals are the attesting sets' balances, as {@code
 * get_total_active_balance} gives them. Justification weighs the core's target votes against the
 * current epoch's core.
 */
public class TotalBalancesPq extends TotalBalances {
  private final UInt64 effectiveBalanceIncrement;
  private final UInt64 currentEpochCore;
  private final UInt64 previousEpochCoreTargetAttesters;
  private final UInt64 currentEpochCoreTargetAttesters;

  public TotalBalancesPq(
      final SpecConfig specConfig,
      final UInt64 currentEpochActiveValidators,
      final UInt64 previousEpochActiveValidators,
      final UInt64 currentEpochSourceAttesters,
      final UInt64 currentEpochTargetAttesters,
      final UInt64 currentEpochHeadAttesters,
      final UInt64 previousEpochSourceAttesters,
      final UInt64 previousEpochTargetAttesters,
      final UInt64 previousEpochHeadAttesters,
      final UInt64 currentEpochCore,
      final UInt64 previousEpochCoreTargetAttesters,
      final UInt64 currentEpochCoreTargetAttesters) {
    super(
        specConfig,
        currentEpochActiveValidators,
        previousEpochActiveValidators,
        currentEpochSourceAttesters,
        currentEpochTargetAttesters,
        currentEpochHeadAttesters,
        previousEpochSourceAttesters,
        previousEpochTargetAttesters,
        previousEpochHeadAttesters);
    this.effectiveBalanceIncrement = specConfig.getEffectiveBalanceIncrement();
    this.currentEpochCore = currentEpochCore;
    this.previousEpochCoreTargetAttesters = previousEpochCoreTargetAttesters;
    this.currentEpochCoreTargetAttesters = currentEpochCoreTargetAttesters;
  }

  /** get_total_core_balance */
  public UInt64 getCurrentEpochCore() {
    return currentEpochCore.max(effectiveBalanceIncrement);
  }

  @Override
  public UInt64 getJustificationTotalBalance() {
    return getCurrentEpochCore();
  }

  @Override
  public UInt64 getPreviousEpochJustificationTargetAttesters() {
    return previousEpochCoreTargetAttesters.max(effectiveBalanceIncrement);
  }

  @Override
  public UInt64 getCurrentEpochJustificationTargetAttesters() {
    return currentEpochCoreTargetAttesters.max(effectiveBalanceIncrement);
  }

  @Override
  public boolean equals(final Object o) {
    if (!super.equals(o)) {
      return false;
    }
    final TotalBalancesPq that = (TotalBalancesPq) o;
    return Objects.equals(currentEpochCore, that.currentEpochCore)
        && Objects.equals(previousEpochCoreTargetAttesters, that.previousEpochCoreTargetAttesters)
        && Objects.equals(currentEpochCoreTargetAttesters, that.currentEpochCoreTargetAttesters);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        super.hashCode(),
        currentEpochCore,
        previousEpochCoreTargetAttesters,
        currentEpochCoreTargetAttesters);
  }
}
