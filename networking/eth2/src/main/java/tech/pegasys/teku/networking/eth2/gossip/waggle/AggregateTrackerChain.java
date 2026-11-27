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

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * What the {@link AggregateTracker} needs to know of the chain, and where it hands aggregates over.
 * The synchronous methods are called on the tracker's event thread and must be cheap.
 */
public interface AggregateTrackerChain {

  enum AggregatorEligibility {
    /** In the aggregation committee of one of the committees of the slot. */
    ELIGIBLE,
    /** In none of them: the sender of a message about its aggregate is penalised. */
    INELIGIBLE,
    /** Cannot be told, as when the head state does not cover the slot: the message is dropped. */
    UNKNOWN
  }

  AggregatorEligibility checkAggregator(UInt64 slot, UInt64 aggregatorIndex);

  /** The fork digest of the epoch, to tell whether an aggregate belongs on the tracker's topic. */
  Bytes4 getForkDigest(UInt64 epoch);

  /**
   * The checks of a header that arrived with a valid chunk, as {@code validateHeader} of the PQ
   * aggregate validation. A reject penalises the peer that sent it; an ignore does not.
   */
  SafeFuture<InternalValidationResult> validateHeader(SignedAggregateHeader signedHeader);

  /**
   * An aggregate whose every chunk arrived, with the proof reassembled from them, for the rest of
   * the checks and import. A reject makes the aggregate invalid; no peer is penalised for it.
   */
  SafeFuture<InternalValidationResult> importAggregate(
      SignedAggregateHeader signedHeader, Bytes proof);
}
