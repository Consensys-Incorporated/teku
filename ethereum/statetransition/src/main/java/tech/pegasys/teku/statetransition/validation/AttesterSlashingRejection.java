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

package tech.pegasys.teku.statetransition.validation;

import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;

/**
 * Disables attester slashings from Gloas until Izar (EIP-8560): a block that contains an attester
 * slashing is invalid, and attester slashings outside blocks are ignored.
 */
public enum AttesterSlashingRejection {
  ENABLED,
  DISABLED;

  public static final String BLOCK_REJECTED =
      "Block contains an attester slashing (disabled from Gloas by EIP-8560)";
  public static final String SLASHING_IGNORED =
      "Attester slashings are disabled from Gloas (EIP-8560)";

  /** Whether attester slashings are disabled at the given milestone. */
  public boolean appliesTo(final SpecMilestone milestone) {
    return this == ENABLED && isDisabledAt(milestone);
  }

  /** Whether the block is invalid because it contains an attester slashing. */
  public boolean rejectsBlock(final Spec spec, final SignedBeaconBlock block) {
    return !block.getMessage().getBody().getAttesterSlashings().isEmpty()
        && appliesTo(spec.atSlot(block.getSlot()).getMilestone());
  }

  // The rule ends at Izar, where EIP-8530 replaces the BLS signatures of validators. The switch
  // is exhaustive so that adding a milestone fails to compile until it is classified here.
  private static boolean isDisabledAt(final SpecMilestone milestone) {
    return switch (milestone) {
      case PHASE0, ALTAIR, BELLATRIX, CAPELLA, DENEB, ELECTRA, FULU -> false;
      case GLOAS, HEZE -> true;
      case IZAR -> false;
    };
  }
}
