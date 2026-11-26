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

package tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;

/**
 * What an aggregator signs under fast proof broadcast: the {@code AggregateAndProof} of PQ with the
 * root of the chunked proof in place of the proof. One signature thus commits to the aggregate and
 * to every chunk of its proof.
 */
public class AggregateHeader
    extends Container3<AggregateHeader, SszUInt64, AttestationPq, SszBytes32> {

  public static class AggregateHeaderSchema
      extends ContainerSchema3<AggregateHeader, SszUInt64, AttestationPq, SszBytes32> {

    public AggregateHeaderSchema(final AttestationPqSchema attestationSchema) {
      super(
          "AggregateHeader",
          namedSchema("aggregator_index", SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema("aggregate", attestationSchema),
          namedSchema("proof_chunks_root", SszPrimitiveSchemas.BYTES32_SCHEMA));
    }

    public AggregateHeader create(
        final UInt64 aggregatorIndex,
        final AttestationPq aggregate,
        final Bytes32 proofChunksRoot) {
      return new AggregateHeader(
          this, SszUInt64.of(aggregatorIndex), aggregate, SszBytes32.of(proofChunksRoot));
    }

    @Override
    public AggregateHeader createFromBackingNode(final TreeNode node) {
      return new AggregateHeader(this, node);
    }
  }

  private AggregateHeader(final AggregateHeaderSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private AggregateHeader(
      final AggregateHeaderSchema schema,
      final SszUInt64 aggregatorIndex,
      final AttestationPq aggregate,
      final SszBytes32 proofChunksRoot) {
    super(schema, aggregatorIndex, aggregate, proofChunksRoot);
  }

  public UInt64 getAggregatorIndex() {
    return getField0().get();
  }

  public AttestationPq getAggregate() {
    return getField1();
  }

  public Bytes32 getProofChunksRoot() {
    return getField2().get();
  }

  @Override
  public AggregateHeaderSchema getSchema() {
    return (AggregateHeaderSchema) super.getSchema();
  }
}
