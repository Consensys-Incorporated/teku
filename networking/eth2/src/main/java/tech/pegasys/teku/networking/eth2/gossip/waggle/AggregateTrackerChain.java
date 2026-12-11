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
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/**
 * What the {@link AggregateTracker} needs to know of the chain, and where it hands aggregates over.
 * The synchronous methods are called on the tracker's event thread and must be cheap.
 */
public interface AggregateTrackerChain {

  /**
   * Whether the validator is in the aggregation committee of one of the committees of the slot.
   * False also when that cannot be told, as when the head state does not cover the slot.
   */
  boolean isEligibleAggregator(UInt64 slot, UInt64 aggregatorIndex);

  /**
   * Makes the state {@link #isEligibleAggregator} reads for the slots of {@code epoch}, if the head
   * state does not cover them: {@link #isEligibleAggregator} never makes one. Called from the
   * tracker's clock ahead of the epoch, and not while the state it last asked for is being made.
   */
  SafeFuture<Void> prepareState(UInt64 epoch);

  /**
   * Whether a valid aggregate with the attestation data and committee of {@code aggregate} is known
   * whose attesters include all of its own, so that the gossip validation would ignore it: its
   * chunks need not be requested (EIP-8529).
   */
  boolean isSupersetKnown(AttestationPq aggregate);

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
   *
   * @param tracking the measurement of its reception, which is complete once the aggregate is
   *     rebuilt from the header and the proof
   */
  SafeFuture<InternalValidationResult> importAggregate(
      SignedAggregateHeader signedHeader, Bytes proof, PqMeasurement.WaggleTracking tracking);
}
