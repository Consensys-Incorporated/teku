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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.networks.Eth2Network;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.storage.client.RecentChainData;

class MilestoneAttestationPoolTest {
  private final Spec spec =
      TestSpecFactory.create(
          SpecMilestone.IZAR,
          Eth2Network.MINIMAL,
          builder -> builder.hezeForkEpoch(UInt64.ZERO).izarForkEpoch(UInt64.ONE));
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final UInt64 izarSlot = spec.computeStartSlotAtEpoch(UInt64.ONE);
  private final UInt64 hezeSlot = izarSlot.minus(1);

  private final AggregatingAttestationPool hezePool = mock(AggregatingAttestationPool.class);
  private final AggregatingAttestationPool izarPool = mock(AggregatingAttestationPool.class);
  private final MilestoneAttestationPool pool =
      new MilestoneAttestationPool(
          spec,
          mock(RecentChainData.class),
          new NoOpMetricsSystem(),
          __ -> hezePool,
          __ -> izarPool);

  @Test
  void addsAnAttestationToThePoolOfItsSlot() {
    final ValidatableAttestation hezeAttestation = attestationAt(hezeSlot);
    final ValidatableAttestation izarAttestation = attestationAt(izarSlot);

    pool.add(hezeAttestation);
    pool.add(izarAttestation);

    verify(hezePool).add(hezeAttestation);
    verify(izarPool).add(izarAttestation);
    verify(hezePool, never()).add(izarAttestation);
  }

  @Test
  @SuppressWarnings("unchecked")
  void takesTheAttestationsOfABlockFromThePoolOfItsSlot() {
    final BeaconState state = mock(BeaconState.class);
    when(state.getSlot()).thenReturn(izarSlot);
    final AttestationForkChecker forkChecker = mock(AttestationForkChecker.class);
    final SszList<AttesterSlashing> slashings = mock(SszList.class);

    pool.getAttestationsForBlock(state, forkChecker, slashings);

    verify(izarPool).getAttestationsForBlock(state, forkChecker, slashings);
    verify(hezePool, never()).getAttestationsForBlock(state, forkChecker, slashings);
  }

  @Test
  void countsTheAttestationsOfBothPools() {
    when(hezePool.getSize()).thenReturn(3);
    when(izarPool.getSize()).thenReturn(4);

    assertThat(pool.getSize()).isEqualTo(7);
  }

  private ValidatableAttestation attestationAt(final UInt64 slot) {
    final ValidatableAttestation attestation = mock(ValidatableAttestation.class);
    when(attestation.getData()).thenReturn(dataStructureUtil.randomAttestationData(slot));
    return attestation;
  }
}
