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
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.BUILDER_DEPOSITS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.BUILDER_EXITS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.BUILDER_PQ_REGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.BUILDER_PREREGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.CONSOLIDATIONS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.DEPOSITS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.SWEEP_THRESHOLDS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.VALIDATOR_PQ_REGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.VALIDATOR_PREREGISTRATIONS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.VOLUNTARY_EXITS;
import static tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsFieldsPq.WITHDRAWALS;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.BUILDER_DEPOSIT_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.BUILDER_EXIT_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.BUILDER_PQ_REGISTRATION_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.CONSOLIDATION_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.DEPOSIT_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.VALIDATOR_PQ_REGISTRATION_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.WITHDRAWAL_REQUESTS_SCHEMA;

import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.SszContainer;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema11;
import tech.pegasys.teku.infrastructure.ssz.schema.ProgressiveSchemaUtils;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszContainerSchema.NamedSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.ConsolidationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.DepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.electra.WithdrawalRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderDepositRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.BuilderExitRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

/**
 * Izar's {@code ExecutionRequests}: a progressive container of eleven request lists. The fields
 * keep the positions they have in the spec's {@code ExecutionRequests}, and a request's type is the
 * index of its field, which {@link #decodeRequests} and {@link #encodeRequests} rely on.
 */
public class ExecutionRequestsSchemaPq
    extends ContainerSchema11<
        ExecutionRequestsPq,
        SszList<DepositRequest>,
        SszList<WithdrawalRequest>,
        SszList<ConsolidationRequest>,
        SszList<BuilderDepositRequest>,
        SszList<BuilderExitRequest>,
        SszList<ValidatorPqRegistrationRequest>,
        SszList<BuilderPqRegistrationRequest>,
        SszList<ValidatorPreregistrationRequest>,
        SszList<BuilderPreregistrationRequest>,
        SszList<VoluntaryExitRequest>,
        SszList<SetSweepThresholdRequest>>
    implements ExecutionRequestsSchema<ExecutionRequestsPq> {

  private static final int FIELD_COUNT = ExecutionRequestsFieldsPq.values().length;
  private static final boolean[] ACTIVE_FIELDS = ProgressiveSchemaUtils.allActive(FIELD_COUNT);

  /** The fields of Heze's {@code ExecutionRequests}, which PQ's first fields are. */
  private static final int PRE_FORK_FIELD_COUNT = 7;

  private final SszContainerSchema<SszContainer> preForkSchema;

  public static ExecutionRequestsSchemaPq required(final ExecutionRequestsSchema<?> schema) {
    checkArgument(
        schema instanceof ExecutionRequestsSchemaPq,
        "Expected a ExecutionRequestsSchemaPq but was %s",
        schema.getClass());
    return (ExecutionRequestsSchemaPq) schema;
  }

  public ExecutionRequestsSchemaPq(
      final SchemaRegistry schemaRegistry, final String containerName) {
    this(schemaRegistry, SpecConfigPq.required(schemaRegistry.getSpecConfig()), containerName);
  }

  @SuppressWarnings("unchecked")
  private ExecutionRequestsSchemaPq(
      final SchemaRegistry schemaRegistry,
      final SpecConfigPq specConfig,
      final String containerName) {
    super(
        containerName,
        ACTIVE_FIELDS,
        namedSchema(
            DEPOSITS,
            (SszListSchema<DepositRequest, SszList<DepositRequest>>)
                schemaRegistry.get(DEPOSIT_REQUESTS_SCHEMA)),
        namedSchema(
            WITHDRAWALS,
            (SszListSchema<WithdrawalRequest, SszList<WithdrawalRequest>>)
                schemaRegistry.get(WITHDRAWAL_REQUESTS_SCHEMA)),
        namedSchema(
            CONSOLIDATIONS,
            (SszListSchema<ConsolidationRequest, SszList<ConsolidationRequest>>)
                schemaRegistry.get(CONSOLIDATION_REQUESTS_SCHEMA)),
        namedSchema(
            BUILDER_DEPOSITS,
            (SszListSchema<BuilderDepositRequest, SszList<BuilderDepositRequest>>)
                schemaRegistry.get(BUILDER_DEPOSIT_REQUESTS_SCHEMA)),
        namedSchema(
            BUILDER_EXITS,
            (SszListSchema<BuilderExitRequest, SszList<BuilderExitRequest>>)
                schemaRegistry.get(BUILDER_EXIT_REQUESTS_SCHEMA)),
        namedSchema(
            VALIDATOR_PQ_REGISTRATIONS,
            (SszListSchema<ValidatorPqRegistrationRequest, SszList<ValidatorPqRegistrationRequest>>)
                schemaRegistry.get(VALIDATOR_PQ_REGISTRATION_REQUESTS_SCHEMA)),
        namedSchema(
            BUILDER_PQ_REGISTRATIONS,
            (SszListSchema<BuilderPqRegistrationRequest, SszList<BuilderPqRegistrationRequest>>)
                schemaRegistry.get(BUILDER_PQ_REGISTRATION_REQUESTS_SCHEMA)),
        namedSchema(
            VALIDATOR_PREREGISTRATIONS,
            SszProgressiveListSchema.create(
                ValidatorPreregistrationRequest.SSZ_SCHEMA,
                specConfig.getMaxValidatorPreregistrationRequestsPerPayload())),
        namedSchema(
            BUILDER_PREREGISTRATIONS,
            SszProgressiveListSchema.create(
                BuilderPreregistrationRequest.SSZ_SCHEMA,
                specConfig.getMaxBuilderPreregistrationRequestsPerPayload())),
        namedSchema(
            VOLUNTARY_EXITS,
            SszProgressiveListSchema.create(
                VoluntaryExitRequest.SSZ_SCHEMA,
                specConfig.getMaxVoluntaryExitRequestsPerPayload())),
        namedSchema(
            SWEEP_THRESHOLDS,
            SszProgressiveListSchema.create(
                SetSweepThresholdRequest.SSZ_SCHEMA,
                specConfig.getMaxSetSweepThresholdRequestsPerPayload())));
    final List<NamedSchema<?>> preForkFields = new ArrayList<>(PRE_FORK_FIELD_COUNT);
    for (int i = 0; i < PRE_FORK_FIELD_COUNT; i++) {
      preForkFields.add(NamedSchema.of(getFieldNames().get(i), getChildSchema(i)));
    }
    this.preForkSchema =
        SszContainerSchema.createProgressive(
            "HezeExecutionRequests",
            ProgressiveSchemaUtils.allActive(PRE_FORK_FIELD_COUNT),
            preForkFields);
  }

  /**
   * The spec's {@code compute_pre_fork_execution_requests_root}: the root of the requests as Heze's
   * {@code ExecutionRequests}, the progressive container of the first seven fields. The bid of a
   * full parent from before the upgrade commits to it.
   */
  public Bytes32 computePreForkRoot(final ExecutionRequestsPq requests) {
    final List<SszData> fields = new ArrayList<>(PRE_FORK_FIELD_COUNT);
    for (int i = 0; i < PRE_FORK_FIELD_COUNT; i++) {
      fields.add(requests.get(i));
    }
    return preForkSchema.createTreeFromFieldValues(fields).hashTreeRoot();
  }

  /**
   * Heze's requests of a full parent from before the upgrade as Izar's, with no preregistration,
   * voluntary exit or sweep threshold requests.
   */
  public ExecutionRequestsPq fromPreFork(final ExecutionRequests requests) {
    return createBuilder()
        .deposits(requests.getDeposits())
        .withdrawals(requests.getWithdrawals())
        .consolidations(requests.getConsolidations())
        .builderDeposits(requests::getBuilderDeposits)
        .builderExits(requests::getBuilderExits)
        .validatorPqRegistrations(requests::getValidatorPqRegistrations)
        .builderPqRegistrations(requests::getBuilderPqRegistrations)
        .build();
  }

  /** The requests with no entries, the spec's {@code ExecutionRequests()}. */
  public ExecutionRequestsPq empty() {
    return createBuilder().build();
  }

  @Override
  public ExecutionRequestsPq createFromBackingNode(final TreeNode node) {
    return new ExecutionRequestsPq(this, node);
  }

  @Override
  public ExecutionRequestsBuilderPq createBuilder() {
    return new ExecutionRequestsBuilderPq(this);
  }

  /**
   * The spec's {@code get_execution_requests}: the requests in the list the execution layer
   * returns, each its type byte followed by the SSZ of its list.
   *
   * @throws IllegalArgumentException if a type is unknown, its data is empty or the types are not
   *     in strictly ascending order
   */
  public ExecutionRequestsPq decodeRequests(final List<Bytes> executionRequests) {
    final List<SszData> fields = new ArrayList<>(FIELD_COUNT);
    for (int i = 0; i < FIELD_COUNT; i++) {
      fields.add(getChildSchema(i).getDefault());
    }
    int previousRequestType = -1;
    for (final Bytes request : executionRequests) {
      if (request.isEmpty()) {
        throw new IllegalArgumentException("Execution request data must not be empty");
      }
      final int requestType = Byte.toUnsignedInt(request.get(0));
      if (requestType >= FIELD_COUNT) {
        throw new IllegalArgumentException("Invalid execution request type: " + requestType);
      }
      if (requestType <= previousRequestType) {
        throw new IllegalArgumentException(
            "Execution requests are not in strictly ascending order");
      }
      final Bytes requestData = request.slice(1);
      if (requestData.isEmpty()) {
        throw new IllegalArgumentException("Empty data for request type " + requestType);
      }
      fields.set(requestType, getChildSchema(requestType).sszDeserialize(requestData));
      previousRequestType = requestType;
    }
    return createFromFieldValues(fields);
  }

  /**
   * The spec's {@code get_execution_requests_list}: each non-empty request list as its type byte
   * followed by its SSZ, in type order.
   */
  public List<Bytes> encodeRequests(final ExecutionRequestsPq executionRequests) {
    final List<Bytes> encoded = new ArrayList<>();
    for (int requestType = 0; requestType < FIELD_COUNT; requestType++) {
      final SszList<?> requests = (SszList<?>) executionRequests.get(requestType);
      if (!requests.isEmpty()) {
        encoded.add(Bytes.concatenate(Bytes.of(requestType), requests.sszSerialize()));
      }
    }
    return encoded;
  }

  @Override
  @SuppressWarnings("unchecked")
  public SszListSchema<DepositRequest, ?> getDepositRequestsSchema() {
    return (SszListSchema<DepositRequest, ?>) getChildSchema(getFieldIndex(DEPOSITS));
  }

  @Override
  @SuppressWarnings("unchecked")
  public SszListSchema<WithdrawalRequest, ?> getWithdrawalRequestsSchema() {
    return (SszListSchema<WithdrawalRequest, ?>) getChildSchema(getFieldIndex(WITHDRAWALS));
  }

  @Override
  @SuppressWarnings("unchecked")
  public SszListSchema<ConsolidationRequest, ?> getConsolidationRequestsSchema() {
    return (SszListSchema<ConsolidationRequest, ?>) getChildSchema(getFieldIndex(CONSOLIDATIONS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<BuilderDepositRequest, ?> getBuilderDepositRequestsSchema() {
    return (SszListSchema<BuilderDepositRequest, ?>)
        getChildSchema(getFieldIndex(BUILDER_DEPOSITS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<BuilderExitRequest, ?> getBuilderExitRequestsSchema() {
    return (SszListSchema<BuilderExitRequest, ?>) getChildSchema(getFieldIndex(BUILDER_EXITS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<ValidatorPqRegistrationRequest, ?>
      getValidatorPqRegistrationRequestsSchema() {
    return (SszListSchema<ValidatorPqRegistrationRequest, ?>)
        getChildSchema(getFieldIndex(VALIDATOR_PQ_REGISTRATIONS));
  }

  @SuppressWarnings("unchecked")
  @Override
  public SszListSchema<BuilderPqRegistrationRequest, ?> getBuilderPqRegistrationRequestsSchema() {
    return (SszListSchema<BuilderPqRegistrationRequest, ?>)
        getChildSchema(getFieldIndex(BUILDER_PQ_REGISTRATIONS));
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<ValidatorPreregistrationRequest, ?>
      getValidatorPreregistrationRequestsSchema() {
    return (SszListSchema<ValidatorPreregistrationRequest, ?>)
        getChildSchema(getFieldIndex(VALIDATOR_PREREGISTRATIONS));
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<BuilderPreregistrationRequest, ?> getBuilderPreregistrationRequestsSchema() {
    return (SszListSchema<BuilderPreregistrationRequest, ?>)
        getChildSchema(getFieldIndex(BUILDER_PREREGISTRATIONS));
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<VoluntaryExitRequest, ?> getVoluntaryExitRequestsSchema() {
    return (SszListSchema<VoluntaryExitRequest, ?>) getChildSchema(getFieldIndex(VOLUNTARY_EXITS));
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<SetSweepThresholdRequest, ?> getSweepThresholdRequestsSchema() {
    return (SszListSchema<SetSweepThresholdRequest, ?>)
        getChildSchema(getFieldIndex(SWEEP_THRESHOLDS));
  }
}
