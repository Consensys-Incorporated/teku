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

package tech.pegasys.teku.spec.datastructures.execution.versions.heze;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema2;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

public class OmissionClaimSchema extends ContainerSchema2<OmissionClaim, SszBytes32, SszUInt64> {
  public OmissionClaimSchema() {
    super(
        "OmissionClaim",
        namedSchema("transaction_hash", SszPrimitiveSchemas.BYTES32_SCHEMA),
        namedSchema("evaluation_index", SszPrimitiveSchemas.UINT64_SCHEMA));
  }

  public OmissionClaim create(final Bytes32 transactionHash, final UInt64 evaluationIndex) {
    return new OmissionClaim(this, transactionHash, evaluationIndex);
  }

  @Override
  public OmissionClaim createFromBackingNode(final TreeNode node) {
    return new OmissionClaim(this, node);
  }
}
