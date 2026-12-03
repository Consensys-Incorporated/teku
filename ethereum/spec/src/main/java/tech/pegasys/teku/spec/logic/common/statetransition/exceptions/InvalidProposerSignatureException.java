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

package tech.pegasys.teku.spec.logic.common.statetransition.exceptions;

/**
 * The proposer signature of a block is invalid.
 *
 * <p>The block root does not commit to the proposer signature, so this failure is about this signed
 * copy only: another copy of the same block with a valid signature may still be valid.
 */
public class InvalidProposerSignatureException extends StateTransitionException {

  public InvalidProposerSignatureException(final String message) {
    super(message);
  }
}
