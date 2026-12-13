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

package tech.pegasys.teku.spec.datastructures.type;

import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.impl.SszByteVectorSchemaImpl;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.constants.PqConstants;

public class SszXmssSignatureSchema extends SszByteVectorSchemaImpl<SszXmssSignature> {

  public static final SszXmssSignatureSchema INSTANCE = new SszXmssSignatureSchema();

  private SszXmssSignatureSchema() {
    super(SszPrimitiveSchemas.BYTE_SCHEMA, PqConstants.XMSS_SIGNATURE_SIZE);
  }

  @Override
  public SszXmssSignature createFromBackingNode(final TreeNode node) {
    return new SszXmssSignature(node);
  }
}
