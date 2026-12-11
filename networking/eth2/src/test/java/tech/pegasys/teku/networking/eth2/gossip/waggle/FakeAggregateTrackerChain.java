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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.SignedAggregateHeader;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

/** Every aggregator is eligible and every header and aggregate valid, unless a test says not. */
class FakeAggregateTrackerChain implements AggregateTrackerChain {
  static final Bytes4 FORK_DIGEST = Bytes4.fromHexString("0x01020304");

  record Imported(SignedAggregateHeader signedHeader, Bytes proof) {}

  private final Map<UInt64, Boolean> eligibility = new HashMap<>();
  private final List<SignedAggregateHeader> headersChecked = new ArrayList<>();
  private final List<Imported> imported = new ArrayList<>();
  private final List<AttestationPq> validAggregates = new ArrayList<>();
  private Function<SignedAggregateHeader, SafeFuture<InternalValidationResult>> headerCheck =
      __ -> SafeFuture.completedFuture(InternalValidationResult.ACCEPT);
  private InternalValidationResult importResult = InternalValidationResult.ACCEPT;
  private Optional<SafeFuture<InternalValidationResult>> pendingImport = Optional.empty();
  private Optional<RuntimeException> importFailure = Optional.empty();
  private Bytes4 forkDigest = FORK_DIGEST;
  private final List<UInt64> statesPrepared = new ArrayList<>();
  private Function<UInt64, SafeFuture<Void>> statePreparation = __ -> SafeFuture.COMPLETE;

  void setStatePreparation(final Function<UInt64, SafeFuture<Void>> statePreparation) {
    this.statePreparation = statePreparation;
  }

  /** The epochs a state was asked to be prepared for, in order. */
  List<UInt64> getStatesPrepared() {
    return statesPrepared;
  }

  void setEligible(final UInt64 aggregatorIndex, final boolean value) {
    eligibility.put(aggregatorIndex, value);
  }

  void setHeaderCheck(
      final Function<SignedAggregateHeader, SafeFuture<InternalValidationResult>> headerCheck) {
    this.headerCheck = headerCheck;
  }

  void setImportResult(final InternalValidationResult importResult) {
    this.importResult = importResult;
  }

  /** The imports from now on end when the test completes {@code pendingImport}. */
  void setPendingImport(final SafeFuture<InternalValidationResult> pendingImport) {
    this.pendingImport = Optional.of(pendingImport);
  }

  /** The imports from now on fail outright. */
  void failImportsWith(final RuntimeException importFailure) {
    this.importFailure = Optional.of(importFailure);
  }

  void setForkDigest(final Bytes4 forkDigest) {
    this.forkDigest = forkDigest;
  }

  /** A valid aggregate the chain knows, as the validation of a local aggregate makes it known. */
  void addValidAggregate(final AttestationPq aggregate) {
    validAggregates.add(aggregate);
  }

  List<SignedAggregateHeader> getHeadersChecked() {
    return headersChecked;
  }

  List<Imported> getImported() {
    return imported;
  }

  @Override
  public boolean isEligibleAggregator(final UInt64 slot, final UInt64 aggregatorIndex) {
    return eligibility.getOrDefault(aggregatorIndex, true);
  }

  @Override
  public SafeFuture<Void> prepareState(final UInt64 epoch) {
    statesPrepared.add(epoch);
    return statePreparation.apply(epoch);
  }

  @Override
  public Bytes4 getForkDigest(final UInt64 epoch) {
    return forkDigest;
  }

  /** As the gossip validation tells: by the aggregates imported as valid and those added. */
  @Override
  public boolean isSupersetKnown(final AttestationPq aggregate) {
    return validAggregates.stream()
        .anyMatch(
            valid ->
                valid.getData().equals(aggregate.getData())
                    && valid.getCommitteeBitsRequired().equals(aggregate.getCommitteeBitsRequired())
                    && valid.getAggregationBits().isSuperSetOf(aggregate.getAggregationBits()));
  }

  @Override
  public SafeFuture<InternalValidationResult> validateHeader(
      final SignedAggregateHeader signedHeader) {
    headersChecked.add(signedHeader);
    return headerCheck.apply(signedHeader);
  }

  @Override
  public SafeFuture<InternalValidationResult> importAggregate(
      final SignedAggregateHeader signedHeader,
      final Bytes proof,
      final PqMeasurement.WaggleTracking tracking) {
    if (importFailure.isPresent()) {
      throw importFailure.get();
    }
    tracking.received();
    imported.add(new Imported(signedHeader, proof));
    if (importResult.isAccept()) {
      validAggregates.add(signedHeader.getMessage().getAggregate());
    }
    return pendingImport.orElseGet(() -> SafeFuture.completedFuture(importResult));
  }
}
