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

import java.util.Locale;
import tech.pegasys.teku.infrastructure.ssz.schema.SszFieldName;

/**
 * The fields of Izar's {@code ExecutionRequests}, in order: a request's type is its field index.
 */
public enum ExecutionRequestsFieldsPq implements SszFieldName {
  DEPOSITS,
  WITHDRAWALS,
  CONSOLIDATIONS,
  BUILDER_DEPOSITS,
  BUILDER_EXITS,
  VALIDATOR_PQ_REGISTRATIONS,
  BUILDER_PQ_REGISTRATIONS,
  VALIDATOR_PREREGISTRATIONS,
  BUILDER_PREREGISTRATIONS,
  VOLUNTARY_EXITS,
  SWEEP_THRESHOLDS;

  private final String sszFieldName;

  ExecutionRequestsFieldsPq() {
    this.sszFieldName = name().toLowerCase(Locale.ROOT);
  }

  @Override
  public String getSszFieldName() {
    return sszFieldName;
  }
}
