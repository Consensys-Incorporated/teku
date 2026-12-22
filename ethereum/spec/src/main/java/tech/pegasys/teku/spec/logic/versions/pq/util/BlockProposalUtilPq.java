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

package tech.pegasys.teku.spec.logic.versions.pq.util;

import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.versions.fulu.util.BlockProposalUtilFulu;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;

/**
 * upgrade_to_izar draws the proposers of its epoch again, so they come from the upgraded state and
 * depend on the chain up to the epoch before, as before Fulu (validator.md, Validator assignments).
 */
public class BlockProposalUtilPq extends BlockProposalUtilFulu {
  private final UInt64 izarForkEpoch;

  public BlockProposalUtilPq(
      final SchemaDefinitions schemaDefinitions,
      final BlockProcessor blockProcessor,
      final UInt64 izarForkEpoch) {
    super(schemaDefinitions, blockProcessor, izarForkEpoch);
    this.izarForkEpoch = izarForkEpoch;
  }

  @Override
  public UInt64 getStateSlotForProposerDuties(
      final Spec spec, final UInt64 stateEpoch, final UInt64 dutiesEpoch) {
    if (dutiesEpoch.equals(izarForkEpoch)) {
      return spec.computeStartSlotAtEpoch(dutiesEpoch);
    }
    return super.getStateSlotForProposerDuties(spec, stateEpoch, dutiesEpoch);
  }
}
