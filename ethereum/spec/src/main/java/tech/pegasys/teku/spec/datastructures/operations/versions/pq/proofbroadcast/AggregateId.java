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

/**
 * Names one aggregate on the Waggle topic: its slot, its aggregator and the root of its {@link
 * AggregateHeader}. 48 bytes serialized. The header root keeps apart the aggregates of a faulty
 * aggregator that signed two headers for one slot.
 */
public class AggregateId extends Container3<AggregateId, SszUInt64, SszUInt64, SszBytes32> {

  public static class AggregateIdSchema
      extends ContainerSchema3<AggregateId, SszUInt64, SszUInt64, SszBytes32> {

    public static final AggregateIdSchema INSTANCE = new AggregateIdSchema();

    private AggregateIdSchema() {
      super(
          "AggregateID",
          namedSchema("slot", SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema("aggregator_index", SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema("header_root", SszPrimitiveSchemas.BYTES32_SCHEMA));
    }

    public AggregateId create(
        final UInt64 slot, final UInt64 aggregatorIndex, final Bytes32 headerRoot) {
      return new AggregateId(
          this, SszUInt64.of(slot), SszUInt64.of(aggregatorIndex), SszBytes32.of(headerRoot));
    }

    /** The id of the aggregate with this header. */
    public AggregateId of(final AggregateHeader header) {
      return create(
          header.getAggregate().getData().getSlot(),
          header.getAggregatorIndex(),
          header.hashTreeRoot());
    }

    @Override
    public AggregateId createFromBackingNode(final TreeNode node) {
      return new AggregateId(this, node);
    }
  }

  private AggregateId(final AggregateIdSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  private AggregateId(
      final AggregateIdSchema schema,
      final SszUInt64 slot,
      final SszUInt64 aggregatorIndex,
      final SszBytes32 headerRoot) {
    super(schema, slot, aggregatorIndex, headerRoot);
  }

  public UInt64 getSlot() {
    return getField0().get();
  }

  public UInt64 getAggregatorIndex() {
    return getField1().get();
  }

  public Bytes32 getHeaderRoot() {
    return getField2().get();
  }

  @Override
  public AggregateIdSchema getSchema() {
    return (AggregateIdSchema) super.getSchema();
  }
}
