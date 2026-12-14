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

package tech.pegasys.teku.validator.client.signer;

import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BlockContainer;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockContainer;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;

/** PQ validator.md, get_block_signature: the block is signed with the proposer's XMSS key. */
public class BlockContainerSignerPq implements BlockContainerSigner {

  private final Spec spec;

  public BlockContainerSignerPq(final Spec spec) {
    this.spec = spec;
  }

  @Override
  public SafeFuture<SignedBlockContainer> sign(
      final BlockContainer unsignedBlockContainer,
      final Validator validator,
      final ForkInfo forkInfo) {
    final BeaconBlock unsignedBlock = unsignedBlockContainer.getBlock();
    return SafeFuture.of(
            () ->
                validator
                    .getPqKeys()
                    .map(PqValidatorKeys::xmssSigner)
                    .orElseThrow(
                        () ->
                            new IllegalStateException(
                                "Validator "
                                    + validator.getPublicKey()
                                    + " has no PQ keys to sign blocks with")))
        .thenCompose(xmssSigner -> xmssSigner.signBlock(unsignedBlock, forkInfo))
        .thenApply(
            signature ->
                spec.atSlot(unsignedBlock.getSlot())
                    .getSchemaDefinitions()
                    .getSignedBeaconBlockSchema()
                    .create(unsignedBlock, signature));
  }
}
