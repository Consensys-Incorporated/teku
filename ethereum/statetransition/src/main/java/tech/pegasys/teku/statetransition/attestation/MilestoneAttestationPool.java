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

package tech.pegasys.teku.statetransition.attestation;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * The pool of a network that upgrades to Izar: attestations of a slot before Izar go to {@code
 * preIzarPool}, those of an Izar slot to {@code izarPool}. A block takes only those of its own
 * milestone.
 */
public class MilestoneAttestationPool extends AggregatingAttestationPool {
  private final AggregatingAttestationPool preIzarPool;
  private final AggregatingAttestationPool izarPool;

  public MilestoneAttestationPool(
      final Spec spec,
      final RecentChainData recentChainData,
      final MetricsSystem metricsSystem,
      final Function<MetricsSystem, AggregatingAttestationPool> preIzarPoolFactory,
      final Function<MetricsSystem, AggregatingAttestationPool> izarPoolFactory) {
    super(spec, recentChainData);
    // Both pools would register the same size gauge, so this one reports their sum
    final MetricsSystem noOpMetricsSystem = new NoOpMetricsSystem();
    this.preIzarPool = preIzarPoolFactory.apply(noOpMetricsSystem);
    this.izarPool = izarPoolFactory.apply(noOpMetricsSystem);
    metricsSystem.createIntegerGauge(
        TekuMetricCategory.BEACON,
        "attestation_pool_size",
        "The number of attestations available to be included in proposed blocks",
        this::getSize);
  }

  private AggregatingAttestationPool poolAt(final UInt64 slot) {
    return spec.atSlot(slot).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR)
        ? izarPool
        : preIzarPool;
  }

  @Override
  public int getSize() {
    return preIzarPool.getSize() + izarPool.getSize();
  }

  @Override
  public void add(final ValidatableAttestation attestation) {
    poolAt(attestation.getData().getSlot()).add(attestation);
  }

  @Override
  public SszList<Attestation> getAttestationsForBlock(
      final BeaconState stateAtBlockSlot, final AttestationForkChecker forkChecker) {
    return poolAt(stateAtBlockSlot.getSlot())
        .getAttestationsForBlock(stateAtBlockSlot, forkChecker);
  }

  @Override
  public SszList<Attestation> getAttestationsForBlock(
      final BeaconState stateAtBlockSlot,
      final AttestationForkChecker forkChecker,
      final SszList<AttesterSlashing> attesterSlashings) {
    return poolAt(stateAtBlockSlot.getSlot())
        .getAttestationsForBlock(stateAtBlockSlot, forkChecker, attesterSlashings);
  }

  /** Izar attestations are not aggregated. */
  @Override
  public Optional<Attestation> createAggregateFor(
      final Bytes32 attestationHashTreeRoot, final Optional<UInt64> committeeIndex) {
    return preIzarPool.createAggregateFor(attestationHashTreeRoot, committeeIndex);
  }

  @Override
  public List<Attestation> getAttestations(
      final Optional<UInt64> maybeSlot, final Optional<UInt64> maybeCommitteeIndex) {
    return maybeSlot
        .map(slot -> poolAt(slot).getAttestations(maybeSlot, maybeCommitteeIndex))
        .orElseGet(
            () ->
                Stream.concat(
                        preIzarPool.getAttestations(maybeSlot, maybeCommitteeIndex).stream(),
                        izarPool.getAttestations(maybeSlot, maybeCommitteeIndex).stream())
                    .toList());
  }

  @Override
  public void onAttestationsIncludedInBlock(
      final UInt64 slot, final Iterable<Attestation> attestations) {
    poolAt(slot).onAttestationsIncludedInBlock(slot, attestations);
  }

  @Override
  public void onReorg(final UInt64 commonAncestorSlot) {
    preIzarPool.onReorg(commonAncestorSlot);
    izarPool.onReorg(commonAncestorSlot);
  }

  @Override
  public void onSlot(final UInt64 slot) {
    preIzarPool.onSlot(slot);
    izarPool.onSlot(slot);
  }
}
