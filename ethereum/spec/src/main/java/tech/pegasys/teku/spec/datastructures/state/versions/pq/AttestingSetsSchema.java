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

import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.impl.SszVectorImpl;
import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfigPq;

/**
 * The spec's {@code AttestingSets}: the attesting sets of the previous, current and next epochs, at
 * the position of the epoch modulo {@code ATTESTING_SET_EPOCHS}.
 */
public class AttestingSetsSchema
    extends AbstractSszVectorSchema<AttestingSet, SszVector<AttestingSet>> {

  public AttestingSetsSchema(final SpecConfigPq specConfig) {
    super(new AttestingSetSchema(specConfig), specConfig.getAttestingSetEpochs());
  }

  public AttestingSetSchema getAttestingSetSchema() {
    return (AttestingSetSchema) getElementSchema();
  }

  @Override
  public SszVector<AttestingSet> createFromBackingNode(final TreeNode node) {
    return new SszVectorImpl<>(this, node);
  }
}
