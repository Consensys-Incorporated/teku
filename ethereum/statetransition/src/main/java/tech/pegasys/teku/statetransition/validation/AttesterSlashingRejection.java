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

import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfigFulu;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;

/**
 * Disables attester slashings from ATTESTER_SLASHINGS_DISABLED_EPOCH until Izar (EIP-8560): a block
 * that contains an attester slashing is invalid, and attester slashings outside blocks are ignored.
 * A network that does not set the epoch never disables them.
 */
public enum AttesterSlashingRejection {
  ENABLED,
  DISABLED;

  public static final String BLOCK_REJECTED =
      "Block contains an attester slashing (disabled by EIP-8560)";
  public static final String SLASHING_IGNORED = "Attester slashings are disabled (EIP-8560)";
  public static final String SLASHING_REJECTED =
      "Attester slashings are disabled (EIP-8560) and are not accepted";

  /** Whether attester slashings are disabled at the given slot. */
  public boolean appliesAt(final Spec spec, final UInt64 slot) {
    if (this == DISABLED) {
      return false;
    }
    final SpecVersion specVersion = spec.atSlot(slot);
    return supportsDisabling(specVersion.getMilestone())
        && specVersion
            .miscHelpers()
            .computeEpochAtSlot(slot)
            .isGreaterThanOrEqualTo(
                SpecConfigFulu.required(specVersion.getConfig())
                    .getAttesterSlashingsDisabledEpoch());
  }

  /** Whether the block is invalid because it contains an attester slashing. */
  public boolean rejectsBlock(final Spec spec, final SignedBeaconBlock block) {
    return !block.getMessage().getBody().getAttesterSlashings().isEmpty()
        && appliesAt(spec, block.getSlot());
  }

  // The rule ends at Izar, where EIP-8530 replaces the BLS signatures of validators. The switch
  // is exhaustive so that adding a milestone fails to compile until it is classified here.
  private static boolean supportsDisabling(final SpecMilestone milestone) {
    return switch (milestone) {
      case PHASE0, ALTAIR, BELLATRIX, CAPELLA, DENEB, ELECTRA -> false;
      case FULU, GLOAS, HEZE -> true;
    };
  }
}
