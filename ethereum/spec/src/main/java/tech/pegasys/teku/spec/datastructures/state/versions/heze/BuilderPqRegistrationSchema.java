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

package tech.pegasys.teku.spec.datastructures.state.versions.heze;

import static com.google.common.base.Preconditions.checkArgument;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.BuilderPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKeySchema;

public class BuilderPqRegistrationSchema
    extends ContainerSchema3<BuilderPqRegistration, SszPublicKey, SszByteVector, SszUInt64> {

  public BuilderPqRegistrationSchema() {
    super(
        "BuilderPQRegistration",
        namedSchema("builder_pubkey", SszPublicKeySchema.INSTANCE),
        namedSchema(
            "pq_data", SszByteVectorSchema.create(BuilderPqRegistrationRequestSchema.PQ_DATA_SIZE)),
        namedSchema("slot", SszPrimitiveSchemas.UINT64_SCHEMA));
  }

  public BuilderPqRegistration create(
      final BLSPublicKey builderPubkey, final Bytes pqData, final UInt64 slot) {
    checkArgument(
        pqData.size() == BuilderPqRegistrationRequestSchema.PQ_DATA_SIZE,
        "pq_data must be %s bytes",
        BuilderPqRegistrationRequestSchema.PQ_DATA_SIZE);
    return new BuilderPqRegistration(this, builderPubkey, pqData, slot);
  }

  @Override
  public BuilderPqRegistration createFromBackingNode(final TreeNode node) {
    return new BuilderPqRegistration(this, node);
  }
}
