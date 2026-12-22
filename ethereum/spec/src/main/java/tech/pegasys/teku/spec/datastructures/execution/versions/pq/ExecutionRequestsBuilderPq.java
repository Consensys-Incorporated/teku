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

package tech.pegasys.teku.spec.datastructures.execution.versions.pq;

import java.util.List;
import java.util.function.Supplier;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsBuilder;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;

public class ExecutionRequestsBuilderPq implements ExecutionRequestsBuilder {

  private final ExecutionRequestsSchemaPq executionRequestsSchema;

  private List<DepositRequest> deposits = List.of();
  private List<WithdrawalRequest> withdrawals = List.of();
  private List<ConsolidationRequest> consolidations = List.of();
  private List<BuilderDepositRequest> builderDeposits = List.of();
  private List<BuilderExitRequest> builderExits = List.of();
  private List<ValidatorPqRegistrationRequest> validatorPqRegistrations = List.of();
  private List<BuilderPqRegistrationRequest> builderPqRegistrations = List.of();
  private List<ValidatorPreregistrationRequest> validatorPreregistrations = List.of();
  private List<BuilderPreregistrationRequest> builderPreregistrations = List.of();
  private List<VoluntaryExitRequest> voluntaryExits = List.of();
  private List<SetSweepThresholdRequest> sweepThresholds = List.of();

  public ExecutionRequestsBuilderPq(final ExecutionRequestsSchemaPq executionRequestsSchema) {
    this.executionRequestsSchema = executionRequestsSchema;
  }

  @Override
  public ExecutionRequestsBuilderPq deposits(final List<DepositRequest> deposits) {
    this.deposits = deposits;
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq withdrawals(final List<WithdrawalRequest> withdrawals) {
    this.withdrawals = withdrawals;
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq consolidations(
      final List<ConsolidationRequest> consolidations) {
    this.consolidations = consolidations;
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq builderDeposits(
      final Supplier<List<BuilderDepositRequest>> builderDeposits) {
    this.builderDeposits = builderDeposits.get();
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq builderExits(
      final Supplier<List<BuilderExitRequest>> builderExits) {
    this.builderExits = builderExits.get();
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq validatorPqRegistrations(
      final Supplier<List<ValidatorPqRegistrationRequest>> validatorPqRegistrations) {
    this.validatorPqRegistrations = validatorPqRegistrations.get();
    return this;
  }

  @Override
  public ExecutionRequestsBuilderPq builderPqRegistrations(
      final Supplier<List<BuilderPqRegistrationRequest>> builderPqRegistrations) {
    this.builderPqRegistrations = builderPqRegistrations.get();
    return this;
  }

  public ExecutionRequestsBuilderPq validatorPreregistrations(
      final List<ValidatorPreregistrationRequest> validatorPreregistrations) {
    this.validatorPreregistrations = validatorPreregistrations;
    return this;
  }

  public ExecutionRequestsBuilderPq builderPreregistrations(
      final List<BuilderPreregistrationRequest> builderPreregistrations) {
    this.builderPreregistrations = builderPreregistrations;
    return this;
  }

  public ExecutionRequestsBuilderPq voluntaryExits(
      final List<VoluntaryExitRequest> voluntaryExits) {
    this.voluntaryExits = voluntaryExits;
    return this;
  }

  public ExecutionRequestsBuilderPq sweepThresholds(
      final List<SetSweepThresholdRequest> sweepThresholds) {
    this.sweepThresholds = sweepThresholds;
    return this;
  }

  @Override
  public ExecutionRequestsPq build() {
    return new ExecutionRequestsPq(
        executionRequestsSchema,
        deposits,
        withdrawals,
        consolidations,
        builderDeposits,
        builderExits,
        validatorPqRegistrations,
        builderPqRegistrations,
        validatorPreregistrations,
        builderPreregistrations,
        voluntaryExits,
        sweepThresholds);
  }
}
