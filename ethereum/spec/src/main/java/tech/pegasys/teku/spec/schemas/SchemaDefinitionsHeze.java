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
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.BUILDER_PQ_REGISTRATION_REQUEST_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.BUILDER_PQ_REGISTRATION_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.VALIDATOR_PQ_REGISTRATION_REQUEST_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.VALIDATOR_PQ_REGISTRATION_SCHEMA;

import java.util.Optional;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodyBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.heze.BeaconBlockBodyBuilderHeze;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.heze.BeaconBlockBodySchemaHezeImpl;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionRequestsSchemaGloas;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistrationSchema;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistrationSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

public class SchemaDefinitionsHeze extends SchemaDefinitionsGloas {

  private final ValidatorPqRegistrationRequestSchema validatorPqRegistrationRequestSchema;
  private final BuilderPqRegistrationRequestSchema builderPqRegistrationRequestSchema;
  private final ValidatorPqRegistrationSchema validatorPqRegistrationSchema;
  private final BuilderPqRegistrationSchema builderPqRegistrationSchema;
  private final ExecutionRequestsSchemaGloas preForkExecutionRequestsSchema;

  public SchemaDefinitionsHeze(final SchemaRegistry schemaRegistry) {
    super(schemaRegistry);
    this.validatorPqRegistrationRequestSchema =
        schemaRegistry.get(VALIDATOR_PQ_REGISTRATION_REQUEST_SCHEMA);
    this.builderPqRegistrationRequestSchema =
        schemaRegistry.get(BUILDER_PQ_REGISTRATION_REQUEST_SCHEMA);
    this.validatorPqRegistrationSchema = schemaRegistry.get(VALIDATOR_PQ_REGISTRATION_SCHEMA);
    this.builderPqRegistrationSchema = schemaRegistry.get(BUILDER_PQ_REGISTRATION_SCHEMA);
    this.preForkExecutionRequestsSchema =
        new ExecutionRequestsSchemaGloas(schemaRegistry, "ExecutionRequestsGloas");
  }

  public static SchemaDefinitionsHeze required(final SchemaDefinitions schemaDefinitions) {
    checkArgument(
        schemaDefinitions instanceof SchemaDefinitionsHeze,
        "Expected definitions of type %s but got %s",
        SchemaDefinitionsHeze.class,
        schemaDefinitions.getClass());
    return (SchemaDefinitionsHeze) schemaDefinitions;
  }

  @Override
  public BeaconBlockBodyBuilder createBeaconBlockBodyBuilder() {
    return new BeaconBlockBodyBuilderHeze(
        (BeaconBlockBodySchemaHezeImpl) getBeaconBlockBodySchema());
  }

  public ValidatorPqRegistrationRequestSchema getValidatorPqRegistrationRequestSchema() {
    return validatorPqRegistrationRequestSchema;
  }

  public BuilderPqRegistrationRequestSchema getBuilderPqRegistrationRequestSchema() {
    return builderPqRegistrationRequestSchema;
  }

  public ValidatorPqRegistrationSchema getValidatorPqRegistrationSchema() {
    return validatorPqRegistrationSchema;
  }

  public BuilderPqRegistrationSchema getBuilderPqRegistrationSchema() {
    return builderPqRegistrationSchema;
  }

  /**
   * The Gloas ExecutionRequests type. A FULL pre-Heze parent committed to requests of this type in
   * its bid, so BlockProcessorHeze checks that parent's requests against it.
   */
  public ExecutionRequestsSchemaGloas getPreForkExecutionRequestsSchema() {
    return preForkExecutionRequestsSchema;
  }

  @Override
  public Optional<SchemaDefinitionsHeze> toVersionHeze() {
    return Optional.of(this);
  }
}
