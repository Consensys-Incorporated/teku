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

package tech.pegasys.teku.spec.datastructures.state.versions.pq;

import java.util.List;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema4;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;

public class AttestingSetSchema
    extends ContainerSchema4<AttestingSet, SszUInt64, SszUInt64List, SszUInt64List, SszUInt64> {

  public AttestingSetSchema(final SpecConfigPq specConfig) {
    this(SszProgressiveUInt64ListSchema.create(specConfig.getAttestingSetLimit()));
  }

  private AttestingSetSchema(final SszProgressiveUInt64ListSchema indicesSchema) {
    super(
        "AttestingSet",
        namedSchema("epoch", SszPrimitiveSchemas.UINT64_SCHEMA),
        namedSchema("core", indicesSchema),
        namedSchema("orbit", indicesSchema),
        namedSchema("orbit_candidate_count", SszPrimitiveSchemas.UINT64_SCHEMA));
  }

  /** The spec's {@code AttestingSetIndices}, of at most {@code ATTESTING_SET_LIMIT} indices. */
  public SszUInt64ListSchema<?> getIndicesSchema() {
    return (SszUInt64ListSchema<?>) getFieldSchema1();
  }

  public AttestingSet create(
      final UInt64 epoch,
      final List<UInt64> core,
      final List<UInt64> orbit,
      final UInt64 orbitCandidateCount) {
    return new AttestingSet(
        this,
        epoch,
        getIndicesSchema().of(core),
        getIndicesSchema().of(orbit),
        orbitCandidateCount);
  }

  @Override
  public AttestingSet createFromBackingNode(final TreeNode node) {
    return new AttestingSet(this, node);
  }
}
