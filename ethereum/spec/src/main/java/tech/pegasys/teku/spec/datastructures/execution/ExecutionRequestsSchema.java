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

package tech.pegasys.teku.spec.datastructures.execution;

import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;

public interface ExecutionRequestsSchema<T extends ExecutionRequests>
    extends SszContainerSchema<T> {

  SszListSchema<DepositRequest, ?> getDepositRequestsSchema();

  SszListSchema<WithdrawalRequest, ?> getWithdrawalRequestsSchema();

  SszListSchema<ConsolidationRequest, ?> getConsolidationRequestsSchema();

  default SszListSchema<BuilderDepositRequest, ?> getBuilderDepositRequestsSchema() {
    throw new UnsupportedOperationException(
        "Builder deposit requests are not supported by " + getClass().getSimpleName());
  }

  default SszListSchema<BuilderExitRequest, ?> getBuilderExitRequestsSchema() {
    throw new UnsupportedOperationException(
        "Builder exit requests are not supported by " + getClass().getSimpleName());
  }

  default SszListSchema<ValidatorPqRegistrationRequest, ?>
      getValidatorPqRegistrationRequestsSchema() {
    throw new UnsupportedOperationException(
        "Validator PQ registration requests are not supported by " + getClass().getSimpleName());
  }

  default SszListSchema<BuilderPqRegistrationRequest, ?> getBuilderPqRegistrationRequestsSchema() {
    throw new UnsupportedOperationException(
        "Builder PQ registration requests are not supported by " + getClass().getSimpleName());
  }

  ExecutionRequestsBuilder createBuilder();
}
