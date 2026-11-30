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
import tech.pegasys.teku.infrastructure.ssz.containers.Container2;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

public class OmissionClaim extends Container2<OmissionClaim, SszBytes32, SszUInt64> {
  OmissionClaim(
      final OmissionClaimSchema schema,
      final Bytes32 transactionHash,
      final UInt64 evaluationIndex) {
    super(schema, SszBytes32.of(transactionHash), SszUInt64.of(evaluationIndex));
  }

  OmissionClaim(final OmissionClaimSchema schema, final TreeNode backingNode) {
    super(schema, backingNode);
  }

  public Bytes32 getTransactionHash() {
    return getField0().get();
  }

  public UInt64 getEvaluationIndex() {
    return getField1().get();
  }

  @Override
  public OmissionClaimSchema getSchema() {
    return (OmissionClaimSchema) super.getSchema();
  }
}
