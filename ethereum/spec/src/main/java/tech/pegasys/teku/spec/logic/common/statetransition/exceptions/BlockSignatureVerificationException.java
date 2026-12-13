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
 * The proposer signature of a block did not verify. It is not part of the block root, so this does
 * not prove that the block with that root is invalid.
 */
public class BlockSignatureVerificationException extends StateTransitionException {

  public BlockSignatureVerificationException(final String message) {
    super(message);
  }
}
