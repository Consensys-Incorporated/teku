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

import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.containers.Container4;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * The validators that attest in an epoch: the core, in core rank order (best first) as of the last
 * update that ranked it, and the orbit, sorted by validator index and drawn from {@link
 * #getOrbitCandidateCount()} candidates.
 */
public class AttestingSet
    extends Container4<AttestingSet, SszUInt64, SszUInt64List, SszUInt64List, SszUInt64> {

  AttestingSet(final AttestingSetSchema schema, final TreeNode backingNode) {
    super(schema, backingNode);
  }

  AttestingSet(
      final AttestingSetSchema schema,
      final UInt64 epoch,
      final SszUInt64List core,
      final SszUInt64List orbit,
      final UInt64 orbitCandidateCount) {
    super(schema, SszUInt64.of(epoch), core, orbit, SszUInt64.of(orbitCandidateCount));
  }

  public UInt64 getEpoch() {
    return getField0().get();
  }

  public SszUInt64List getCore() {
    return getField1();
  }

  public SszUInt64List getOrbit() {
    return getField2();
  }

  public UInt64 getOrbitCandidateCount() {
    return getField3().get();
  }

  @Override
  public AttestingSetSchema getSchema() {
    return (AttestingSetSchema) super.getSchema();
  }
}
