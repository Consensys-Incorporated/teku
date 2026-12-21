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

import java.util.Optional;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;

public class BlockValidator {

  private final BlockGossipValidator blockGossipValidator;

  public BlockValidator(final BlockGossipValidator blockGossipValidator) {
    this.blockGossipValidator = blockGossipValidator;
  }

  public SafeFuture<InternalValidationResult> validateGossip(final SignedBeaconBlock block) {
    return blockGossipValidator.validate(block, true);
  }

  /** See {@link BlockGossipValidator#validateBeforeComputingBlockRoot(SignedBeaconBlock)} */
  public SafeFuture<Optional<InternalValidationResult>> validateGossipBeforeComputingBlockRoot(
      final SignedBeaconBlock block) {
    return blockGossipValidator.validateBeforeComputingBlockRoot(block);
  }

  /** See {@link BlockGossipValidator#validateProposerSignature(SignedBeaconBlock)} */
  public SafeFuture<InternalValidationResult> validateProposerSignature(
      final SignedBeaconBlock block) {
    return blockGossipValidator.validateProposerSignature(block);
  }

  public BlockBroadcastValidator initiateBroadcastValidation(
      final SignedBeaconBlock block, final BroadcastValidationLevel validationLevel) {
    return BlockBroadcastValidator.create(block, blockGossipValidator, validationLevel);
  }
}
