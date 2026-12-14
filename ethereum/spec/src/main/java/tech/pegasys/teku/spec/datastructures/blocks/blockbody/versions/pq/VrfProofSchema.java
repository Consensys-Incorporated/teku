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

package tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.impl.SszVectorImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.xmss.Vrf;

/**
 * The spec's {@code VRFProof}: {@code Vector[Bytes36, VRF_TREE_DEPTH + 1]}, the slot's VRF secret
 * followed by its sibling at each level of the VRF tree.
 */
public class VrfProofSchema
    extends AbstractSszVectorSchema<SszByteVector, SszVector<SszByteVector>> {

  public static final VrfProofSchema INSTANCE = new VrfProofSchema();

  private VrfProofSchema() {
    super(SszByteVectorSchema.create(Vrf.NODE_SIZE), Vrf.PROOF_LENGTH);
  }

  public SszVector<SszByteVector> create(final List<Bytes> nodes) {
    final SszByteVectorSchema<?> nodeSchema = (SszByteVectorSchema<?>) getElementSchema();
    return createFromElements(nodes.stream().map(nodeSchema::fromBytes).toList());
  }

  @Override
  public SszVector<SszByteVector> createFromBackingNode(final TreeNode node) {
    return new SszVectorImpl<>(this, node);
  }
}
