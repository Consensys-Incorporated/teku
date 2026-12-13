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

package tech.pegasys.teku.spec.datastructures.operations.versions.pq;

import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.ATTESTING_INDICES_SCHEMA;

import tech.pegasys.teku.infrastructure.ssz.schema.ProgressiveSchemaUtils;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

/**
 * PQ's indexed attestation: a progressive container of width 3, as Gloas's, with the leanXMSS
 * signatures of its attesters in index order.
 */
public class IndexedAttestationPqSchema extends IndexedAttestationSchema {

  private static final boolean[] ACTIVE_FIELDS = ProgressiveSchemaUtils.allActive(3);

  public IndexedAttestationPqSchema(
      final String containerName,
      final SchemaRegistry schemaRegistry,
      final SpecConfig specConfig) {
    super(
        containerName,
        ACTIVE_FIELDS,
        namedSchema("attesting_indices", schemaRegistry.get(ATTESTING_INDICES_SCHEMA)),
        namedSchema("data", AttestationData.SSZ_SCHEMA),
        namedSchema("signature", AttestationPqSchema.xmssSignaturesSchema(specConfig)));
  }
}
