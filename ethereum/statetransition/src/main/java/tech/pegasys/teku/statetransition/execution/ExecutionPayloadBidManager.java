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

package tech.pegasys.teku.statetransition.execution;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderConfig;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderEntry;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.GetPayloadResponse;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.statetransition.OperationAddedSubscriber;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

public interface ExecutionPayloadBidManager {

  enum RemoteBidOrigin {
    P2P,
    BUILDER
  }

  ExecutionPayloadBidManager NOOP =
      new ExecutionPayloadBidManager() {

        @Override
        public SafeFuture<InternalValidationResult> validateAndAddBid(
            final SignedExecutionPayloadBid signedBid,
            final RemoteBidOrigin remoteBidOrigin,
            final Optional<UInt64> arrivalTimestamp) {
          return SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
        }

        @Override
        public void subscribeOperationAdded(
            final OperationAddedSubscriber<SignedExecutionPayloadBid> subscriber) {}

        @Override
        public SafeFuture<BidForBlock> getBidForBlock(
            final Bytes32 parentRoot,
            final Bytes32 parentBlockHash,
            final BeaconState state,
            final SafeFuture<GetPayloadResponse> getPayloadResponseFuture,
            final BuilderConfig builderConfig,
            final BlockProductionPerformance blockProductionPerformance) {
          return SafeFuture.completedFuture(null);
        }
      };

  default SafeFuture<InternalValidationResult> validateAndAddBid(
      final SignedExecutionPayloadBid signedBid, final RemoteBidOrigin remoteBidOrigin) {
    return validateAndAddBid(signedBid, remoteBidOrigin, Optional.empty());
  }

  /**
   * @param arrivalTimestamp the time the bid was received, when known
   */
  SafeFuture<InternalValidationResult> validateAndAddBid(
      SignedExecutionPayloadBid signedBid,
      RemoteBidOrigin remoteBidOrigin,
      Optional<UInt64> arrivalTimestamp);

  void subscribeOperationAdded(OperationAddedSubscriber<SignedExecutionPayloadBid> subscriber);

  /**
   * Selects the bid for a block being produced.
   *
   * @param state the state process_execution_payload_bid runs on for the block, i.e. the block slot
   *     state with the parent payload (when building on it) and withdrawals applied, see {@link
   *     tech.pegasys.teku.spec.Spec#getStateForExecutionPayloadBidProcessing}. Builder API bids are
   *     validated against it, so a bid whose builder the parent payload exits is not selected.
   */
  SafeFuture<BidForBlock> getBidForBlock(
      Bytes32 parentRoot,
      Bytes32 parentBlockHash,
      BeaconState state,
      SafeFuture<GetPayloadResponse> getPayloadResponseFuture,
      BuilderConfig builderConfig,
      BlockProductionPerformance blockProductionPerformance);

  record LocalBid(
      SignedExecutionPayloadBid bid, UInt256 valueInWei, boolean shouldOverrideBuilder) {}

  // can represent both P2P bids and Builder API bids
  record RemoteBid(
      SignedExecutionPayloadBid bid,
      UInt64 valueInGwei,
      // if Builder API was used for retrieving the bid, this value would be present
      Optional<BuilderEntry> builderEntry) {

    public UInt64 builderIndex() {
      return bid.getMessage().getBuilderIndex();
    }

    public UInt64 builderBoostFactor(final BuilderConfig builderConfig) {
      // if Builder API is used, use the configured builder_boost_factor
      return builderEntry
          .map(BuilderEntry::getBuilderBoostFactor)
          // fallback to top-level builder_boost_factor (applies to P2P bids)
          .orElse(builderConfig.getBuilderBoostFactor());
    }
  }

  // The best bid determined for the block proposal after evaluating local bids, P2P bids, and
  // Builder API bids
  record BidForBlock(
      SignedExecutionPayloadBid bid, UInt256 valueInWei, Optional<String> builderUrl) {}
}
