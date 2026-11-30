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

package tech.pegasys.teku.spec.datastructures.epbs.versions.gloas;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.EXECUTION_PAYLOAD_HEADER_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.EXECUTION_REQUESTS_SCHEMA;
import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.OMISSION_CLAIMS_SCHEMA;

import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.ProgressiveSchemaUtils;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadHeader;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

public class BlindedExecutionPayloadEnvelopeSchema
    extends AbstractSszContainerSchema<BlindedExecutionPayloadEnvelope> {

  public BlindedExecutionPayloadEnvelopeSchema(final SchemaRegistry schemaRegistry) {
    this("BlindedExecutionPayloadEnvelope", schemaRegistry, false);
  }

  public BlindedExecutionPayloadEnvelopeSchema(
      final String name, final SchemaRegistry schemaRegistry, final boolean withOmissionClaims) {
    this(name, getFields(schemaRegistry, withOmissionClaims));
  }

  private BlindedExecutionPayloadEnvelopeSchema(
      final String name, final List<NamedSchema<?>> fields) {
    super(name, ProgressiveSchemaUtils.allActive(fields.size()), fields);
  }

  private static List<NamedSchema<?>> getFields(
      final SchemaRegistry schemaRegistry, final boolean withOmissionClaims) {
    final List<NamedSchema<?>> fields =
        new ArrayList<>(
            List.of(
                namedSchema(
                    "payload_header",
                    SszSchema.as(
                        ExecutionPayloadHeader.class,
                        schemaRegistry.get(EXECUTION_PAYLOAD_HEADER_SCHEMA))),
                namedSchema(
                    "execution_requests",
                    SszSchema.as(
                        ExecutionRequests.class, schemaRegistry.get(EXECUTION_REQUESTS_SCHEMA))),
                namedSchema("builder_index", SszPrimitiveSchemas.UINT64_SCHEMA),
                namedSchema("beacon_block_root", SszPrimitiveSchemas.BYTES32_SCHEMA),
                namedSchema("parent_beacon_block_root", SszPrimitiveSchemas.BYTES32_SCHEMA)));
    if (withOmissionClaims) {
      fields.add(namedSchema("omission_claims", schemaRegistry.get(OMISSION_CLAIMS_SCHEMA)));
    }
    return fields;
  }

  public BlindedExecutionPayloadEnvelope create(
      final ExecutionPayloadHeader payloadHeader,
      final ExecutionRequests executionRequests,
      final UInt64 builderIndex,
      final Bytes32 beaconBlockRoot,
      final Bytes32 parentBeaconBlockRoot) {
    if (getFieldIndex("omission_claims") >= 0) {
      return create(
          payloadHeader,
          executionRequests,
          builderIndex,
          beaconBlockRoot,
          parentBeaconBlockRoot,
          getOmissionClaimsSchema().getDefault());
    }
    return new BlindedExecutionPayloadEnvelope(
        this,
        payloadHeader,
        executionRequests,
        SszUInt64.of(builderIndex),
        SszBytes32.of(beaconBlockRoot),
        SszBytes32.of(parentBeaconBlockRoot));
  }

  public BlindedExecutionPayloadEnvelope create(
      final ExecutionPayloadHeader payloadHeader,
      final ExecutionRequests executionRequests,
      final UInt64 builderIndex,
      final Bytes32 beaconBlockRoot,
      final Bytes32 parentBeaconBlockRoot,
      final SszList<OmissionClaim> omissionClaims) {
    checkArgument(getFieldIndex("omission_claims") >= 0, "Omission claims require Heze");
    return new BlindedExecutionPayloadEnvelope(
        this,
        payloadHeader,
        executionRequests,
        SszUInt64.of(builderIndex),
        SszBytes32.of(beaconBlockRoot),
        SszBytes32.of(parentBeaconBlockRoot),
        omissionClaims);
  }

  @SuppressWarnings("unchecked")
  private SszListSchema<OmissionClaim, ?> getOmissionClaimsSchema() {
    return (SszListSchema<OmissionClaim, ?>) getChildSchema(getFieldIndex("omission_claims"));
  }

  @Override
  public BlindedExecutionPayloadEnvelope createFromBackingNode(final TreeNode node) {
    return new BlindedExecutionPayloadEnvelope(this, node);
  }
}
