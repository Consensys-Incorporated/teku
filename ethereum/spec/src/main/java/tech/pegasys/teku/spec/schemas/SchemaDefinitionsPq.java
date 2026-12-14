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

package tech.pegasys.teku.spec.schemas;

import static com.google.common.base.Preconditions.checkArgument;

import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodyBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyBuilderPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodySchemaPq;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.ExecutionRequestsSchemaPq;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

/**
 * PQ's schemas: the registry's PQ creators give the PQ state, block body, XMSS-signed containers,
 * attestations and execution requests; the rest are Heze's.
 */
public class SchemaDefinitionsPq extends SchemaDefinitionsHeze {

  /**
   * The spec keeps Gloas's {@code Deposits} type with a limit of 0, although PQ's block body has no
   * deposits field.
   */
  private static final SszListSchema<Deposit, ?> DEPOSITS_SCHEMA =
      SszProgressiveListSchema.create(Deposit.SSZ_SCHEMA, 0);

  public SchemaDefinitionsPq(final SchemaRegistry schemaRegistry) {
    super(schemaRegistry);
  }

  public static SchemaDefinitionsPq required(final SchemaDefinitions schemaDefinitions) {
    checkArgument(
        schemaDefinitions instanceof SchemaDefinitionsPq,
        "Expected definitions of type %s but got %s",
        SchemaDefinitionsPq.class,
        schemaDefinitions.getClass());
    return (SchemaDefinitionsPq) schemaDefinitions;
  }

  public BeaconStateSchemaPq getBeaconStateSchemaPq() {
    return BeaconStateSchemaPq.required(getBeaconStateSchema());
  }

  public ExecutionRequestsSchemaPq getExecutionRequestsSchemaPq() {
    return (ExecutionRequestsSchemaPq) getExecutionRequestsSchema();
  }

  public AttestingSetSchema getAttestingSetSchema() {
    return getBeaconStateSchemaPq().getAttestingSetsSchema().getAttestingSetSchema();
  }

  /**
   * PQ's own builder: Gloas's would accept the PQ body schema, which is a Gloas body schema, and
   * build a Gloas body with it.
   */
  @Override
  public BeaconBlockBodyBuilder createBeaconBlockBodyBuilder() {
    return new BeaconBlockBodyBuilderPq((BeaconBlockBodySchemaPq) getBeaconBlockBodySchema());
  }

  @Override
  public SszListSchema<Deposit, ?> getDepositsSchema() {
    return DEPOSITS_SCHEMA;
  }

  @Override
  public Optional<SchemaDefinitionsPq> toVersionPq() {
    return Optional.of(this);
  }
}
