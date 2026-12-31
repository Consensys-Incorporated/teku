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

import static com.google.common.base.Preconditions.checkArgument;

import java.util.List;
import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.containers.Container9;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;

/**
 * Izar's {@code ExecutionRequests}. Deposits of validators and builders come from the EIP-8394
 * contract in the last two lists. Requests of the contracts before it stay in {@link #getDeposits}
 * and {@link #getBuilderDeposits}, and are not processed.
 */
public class ExecutionRequestsPq
    extends Container9<
        ExecutionRequestsPq,
        SszList<DepositRequest>,
        SszList<WithdrawalRequest>,
        SszList<ConsolidationRequest>,
        SszList<BuilderDepositRequest>,
        SszList<BuilderExitRequest>,
        SszList<ValidatorPqRegistrationRequest>,
        SszList<BuilderPqRegistrationRequest>,
        SszList<ValidatorDepositRequest>,
        SszList<BuilderDepositRequestPq>>
    implements ExecutionRequests {

  public static ExecutionRequestsPq required(final ExecutionRequests executionRequests) {
    checkArgument(
        executionRequests instanceof ExecutionRequestsPq,
        "Expected ExecutionRequestsPq but was %s",
        executionRequests.getClass());
    return (ExecutionRequestsPq) executionRequests;
  }

  ExecutionRequestsPq(
      final ExecutionRequestsSchemaPq schema,
      final List<DepositRequest> deposits,
      final List<WithdrawalRequest> withdrawals,
      final List<ConsolidationRequest> consolidations,
      final List<BuilderDepositRequest> builderDeposits,
      final List<BuilderExitRequest> builderExits,
      final List<ValidatorPqRegistrationRequest> validatorPqRegistrations,
      final List<BuilderPqRegistrationRequest> builderPqRegistrations,
      final List<ValidatorDepositRequest> validatorDeposits,
      final List<BuilderDepositRequestPq> builderDepositsPq) {
    super(
        schema,
        schema.getDepositRequestsSchema().createFromElements(deposits),
        schema.getWithdrawalRequestsSchema().createFromElements(withdrawals),
        schema.getConsolidationRequestsSchema().createFromElements(consolidations),
        schema.getBuilderDepositRequestsSchema().createFromElements(builderDeposits),
        schema.getBuilderExitRequestsSchema().createFromElements(builderExits),
        schema
            .getValidatorPqRegistrationRequestsSchema()
            .createFromElements(validatorPqRegistrations),
        schema.getBuilderPqRegistrationRequestsSchema().createFromElements(builderPqRegistrations),
        schema.getValidatorDepositRequestsSchema().createFromElements(validatorDeposits),
        schema.getBuilderDepositRequestsPqSchema().createFromElements(builderDepositsPq));
  }

  ExecutionRequestsPq(final ExecutionRequestsSchemaPq type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  @Override
  public List<DepositRequest> getDeposits() {
    return getField0().asList();
  }

  @Override
  public List<WithdrawalRequest> getWithdrawals() {
    return getField1().asList();
  }

  @Override
  public List<ConsolidationRequest> getConsolidations() {
    return getField2().asList();
  }

  /**
   * Izar's {@code legacy_builder_deposits}, the requests that earlier forks call builder deposits.
   */
  @Override
  public List<BuilderDepositRequest> getBuilderDeposits() {
    return getField3().asList();
  }

  @Override
  public List<BuilderExitRequest> getBuilderExits() {
    return getField4().asList();
  }

  @Override
  public List<ValidatorPqRegistrationRequest> getValidatorPqRegistrations() {
    return getField5().asList();
  }

  @Override
  public List<BuilderPqRegistrationRequest> getBuilderPqRegistrations() {
    return getField6().asList();
  }

  public List<ValidatorDepositRequest> getValidatorDeposits() {
    return getField7().asList();
  }

  /** Izar's {@code builder_deposits}. */
  public List<BuilderDepositRequestPq> getBuilderDepositsPq() {
    return getField8().asList();
  }

  @Override
  public Optional<ExecutionRequestsPq> toVersionPq() {
    return Optional.of(this);
  }

  @Override
  public ExecutionRequestsSchemaPq getSchema() {
    return (ExecutionRequestsSchemaPq) super.getSchema();
  }
}
