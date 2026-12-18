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
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;

/** Limit each indexed attestation in an attester slashing independently from Gloas. */
public enum AttesterSlashingLimit {
  ENABLED,
  DISABLED;

  public static final int MAX_ATTESTER_SLASHING_INDICES = 1;
  public static final String LIMIT_EXCEEDED =
      "Attester slashing exceeds the per-attestation index limit of "
          + MAX_ATTESTER_SLASHING_INDICES;

  private static boolean isGloasOrLater(final SpecVersion version) {
    return version.getMilestone().isGreaterThanOrEqualTo(SpecMilestone.GLOAS);
  }

  private static boolean isOversized(final AttesterSlashing slashing) {
    return slashing.getAttestation1().getAttestingIndices().size() > MAX_ATTESTER_SLASHING_INDICES
        || slashing.getAttestation2().getAttestingIndices().size() > MAX_ATTESTER_SLASHING_INDICES;
  }

  boolean exceedsLimit(final SpecVersion version, final AttesterSlashing slashing) {
    return this == ENABLED && isGloasOrLater(version) && isOversized(slashing);
  }

  public boolean exceedsLimit(final Spec spec, final SignedBeaconBlock block) {
    return this == ENABLED
        && isGloasOrLater(spec.atSlot(block.getSlot()))
        && block.getMessage().getBody().getAttesterSlashings().stream()
            .anyMatch(AttesterSlashingLimit::isOversized);
  }
}
