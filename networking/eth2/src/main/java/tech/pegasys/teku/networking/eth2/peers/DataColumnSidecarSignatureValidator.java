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

package tech.pegasys.teku.networking.eth2.peers;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.collections.cache.LRUCache;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.statetransition.datacolumns.retriever.DataColumnReqResp.DasProposerKeyUnavailableException;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData.BlockProposerSigningContext;

public class DataColumnSidecarSignatureValidator {
  private final Spec spec;
  private final RecentChainData recentChainData;
  private final LRUCache<CacheKey, Boolean> cachedSignatureValidationResults;

  public DataColumnSidecarSignatureValidator(
      final Spec spec, final RecentChainData recentChainData) {
    this.spec = spec;
    this.recentChainData = recentChainData;

    // Sync downloads columns for multiple blocks in parallel.
    this.cachedSignatureValidationResults = LRUCache.create(100);
  }

  public SafeFuture<Boolean> validateSignature(final DataColumnSidecar sidecar) {
    final Optional<SignedBeaconBlockHeader> maybeSignedBlockHeader =
        sidecar.getMaybeSignedBlockHeader();
    if (maybeSignedBlockHeader.isEmpty()) {
      return SafeFuture.completedFuture(true);
    }

    final SignedBeaconBlockHeader signedBlockHeader = maybeSignedBlockHeader.get();
    final Optional<BlockProposerSigningContext> maybeContext =
        recentChainData.getBlockProposerSigningContext(
            signedBlockHeader.getMessage().getRoot(),
            signedBlockHeader.getMessage().getProposerIndex());
    if (maybeContext.isEmpty()) {
      return SafeFuture.failedFuture(new DasProposerKeyUnavailableException());
    }

    return SafeFuture.of(
        () ->
            cachedSignatureValidationResults.get(
                new CacheKey(signedBlockHeader.hashTreeRoot(), maybeContext.get()),
                key -> verifySignature(signedBlockHeader, key.context())));
  }

  private boolean verifySignature(
      final SignedBeaconBlockHeader signedBlockHeader, final BlockProposerSigningContext context) {
    final UInt64 epoch = spec.computeEpochAtSlot(signedBlockHeader.getMessage().getSlot());
    final Fork fork = spec.getForkSchedule().getFork(epoch);
    final Bytes32 domain =
        spec.getDomain(Domain.BEACON_PROPOSER, epoch, fork, context.genesisValidatorsRoot());
    final Bytes signingRoot = spec.computeSigningRoot(signedBlockHeader.getMessage(), domain);
    return spec.getSpecConfig(epoch)
        .getBLSSignatureVerifier()
        .verify(context.publicKey(), signingRoot, signedBlockHeader.getSignature());
  }

  private record CacheKey(Bytes32 signedHeaderRoot, BlockProposerSigningContext context) {}
}
