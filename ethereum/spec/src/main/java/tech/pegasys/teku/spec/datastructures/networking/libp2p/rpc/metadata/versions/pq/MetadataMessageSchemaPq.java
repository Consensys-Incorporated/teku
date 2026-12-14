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

package tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.versions.pq;

import java.util.Optional;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitvectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.NetworkingSpecConfig;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessageSchema;

/**
 * The PQ MetaData (p2p-interface.md, "MetaData"): {@code syncnets} is removed, because sync
 * committees are removed. {@code attnets} keeps its length of {@code ATTESTATION_SUBNET_COUNT}
 * bits.
 */
public class MetadataMessageSchemaPq
    extends ContainerSchema3<MetadataMessagePq, SszUInt64, SszBitvector, SszUInt64>
    implements MetadataMessageSchema<MetadataMessagePq> {

  public MetadataMessageSchemaPq(final NetworkingSpecConfig networkingSpecConfig) {
    super(
        "MetadataMessage",
        namedSchema("seq_number", SszPrimitiveSchemas.UINT64_SCHEMA),
        namedSchema(
            "attnets", SszBitvectorSchema.create(networkingSpecConfig.getAttestationSubnetCount())),
        namedSchema("custody_group_count", SszPrimitiveSchemas.UINT64_SCHEMA));
  }

  /** {@code syncnets} is ignored: the PQ MetaData has no sync committee subnets. */
  @Override
  public MetadataMessagePq create(
      final UInt64 seqNumber,
      final Iterable<Integer> attnets,
      final Iterable<Integer> syncnets,
      final Optional<UInt64> custodyGroupCount) {
    return new MetadataMessagePq(
        this, seqNumber, getAttnetsSchema().ofBits(attnets), custodyGroupCount.orElse(UInt64.ZERO));
  }

  @Override
  public MetadataMessagePq createDefault() {
    return new MetadataMessagePq(this);
  }

  @Override
  public MetadataMessagePq createFromBackingNode(final TreeNode node) {
    return new MetadataMessagePq(this, node);
  }

  private SszBitvectorSchema<SszBitvector> getAttnetsSchema() {
    return (SszBitvectorSchema<SszBitvector>) getFieldSchema1();
  }
}
